package com.wangzan101.mika.peers.net

import com.wangzan101.mika.peer.crypto.HandshakeResult
import com.wangzan101.mika.peer.crypto.SecureChannel
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.identity.PublicIdentity
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.FrameCodec
import com.wangzan101.mika.peer.wire.FrameTooLarge
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.Nack
import com.wangzan101.mika.peer.wire.RecentIds
import com.wangzan101.mika.peer.wire.WireException
import com.wangzan101.mika.peer.wire.WireJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 链路为什么关了。日志与界面只用它，不带任何内容。 */
enum class CloseReason {
    /** 本机主动关（退出、停服务）。 */
    Local,
    /** 对端正常断开。 */
    Remote,
    /** 心跳连续无应答。 */
    Timeout,
    /** 解密失败、帧超长等：对端不按协议来，立即断开。 */
    ProtocolError,
    /** 同一好友出现第二条链路，这条被裁掉。 */
    Duplicate,
    /** 对端发来 bye（删好友、退出）。 */
    Bye,
    /** 其它网络错误。 */
    Io,
    ;

    companion object {
        fun of(t: Throwable): CloseReason = when (t) {
            is EOFException -> Remote
            is SocketTimeoutException -> Timeout
            is GeneralSecurityException, is FrameTooLarge, is IllegalArgumentException -> ProtocolError
            is IOException -> Io
            else -> ProtocolError
        }
    }
}

/** 链路已关时发送抛它。 */
class LinkClosedException : IOException("link closed")

/** 心跳：每 [intervalMs] 发一次 ping，等 [timeoutMs]；连续 [maxMisses] 次无应答就断开。 */
data class Heartbeat(val intervalMs: Long = 30_000, val timeoutMs: Long = 10_000, val maxMisses: Int = 2)

/**
 * 与一位好友之间认证过的加密链路。读循环只做：读帧 → 解密 → 解信封 → 唤醒等回应的请求 → 答 ping → 去重，
 * 然后把业务消息放进收件箱；另一个协程按到达顺序逐条交给 [onMessage]。这样处理器慢了也不耽误读——
 * 对端断开、心跳、回应都能及时收到。收件箱有上限，处理不过来时读循环暂停，靠 TCP 反压对端。发送串行。
 *
 * 处理器约定（[onMessage]）：正常返回 → 需要 ack 的类型自动回 ack；抛 [WireException] → 回 `nack{code}`
 * （未知类型用 [Nack.UNSUPPORTED]）；抛其它异常 → 回 `nack{internal}`；都不断链。
 * 解密失败、帧超长等协议错误则立即断开。ping / pong / ack / nack 在读循环里处理，不交给 [onMessage]。
 */
class PeerLink(
    val peer: PublicIdentity,
    override val initiatedByMe: Boolean,
    val connectionId: String,
    private val socket: PeerSocket,
    private val channel: SecureChannel,
    scope: CoroutineScope,
    private val onMessage: suspend (PeerLink, Envelope) -> Unit,
    private val onClosed: (PeerLink, CloseReason) -> Unit,
    private val heartbeat: Heartbeat = Heartbeat(),
    clock: () -> Long = System::currentTimeMillis,
) : RegisteredLink {
    override val peerId: IdentityId get() = peer.id

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val linkScope = CoroutineScope(scope.coroutineContext + job + Dispatchers.IO)
    private val writeLock = Mutex()
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Envelope>>()
    private val seen = RecentIds(clock = clock)
    private val closed = AtomicBoolean(false)
    private val inbox = Channel<Envelope>(INBOX_CAPACITY)

    @Volatile
    var closeReason: CloseReason? = null
        private set

    val isOpen: Boolean get() = !closed.get()

    fun start() {
        linkScope.launch { readLoop() }
        linkScope.launch { processLoop() }
        linkScope.launch { heartbeatLoop() }
    }

    /** 发一条；链路已关或写失败抛 [LinkClosedException]（写失败同时关链路）。 */
    suspend fun send(e: Envelope) {
        if (closed.get()) throw LinkClosedException()
        val frame = WireJson.encode(e)
        writeLock.withLock {
            if (closed.get()) throw LinkClosedException()
            try {
                withContext(Dispatchers.IO) { socket.writeFrame(channel.seal(frame)) }
            } catch (t: IOException) {
                close(CloseReason.of(t))
                throw LinkClosedException()
            }
        }
    }

    /** 发出并等回应（ack、nack 或 re 指向它的任何消息）；超时或链路关闭返回 null，调用方按「结果不明」处理。 */
    suspend fun request(e: Envelope, timeoutMs: Long = 5_000): Envelope? {
        val waiter = CompletableDeferred<Envelope>()
        waiters[e.id] = waiter
        return try {
            send(e)
            withTimeoutOrNull(timeoutMs) { waiter.await() }
        } catch (_: LinkClosedException) {
            null
        } catch (_: CancellationException) {
            if (closed.get()) null else throw CancellationException("request cancelled")
        } finally {
            waiters.remove(e.id)
        }
    }

    /** 只关一次：关连接、唤醒所有等待者、取消协程、回调 [onClosed]。 */
    override fun close(reason: CloseReason) {
        if (!closed.compareAndSet(false, true)) return
        closeReason = reason
        socket.close()
        waiters.values.forEach { it.cancel() }
        waiters.clear()
        inbox.close()
        job.cancel()
        onClosed(this, reason)
    }

    private suspend fun readLoop() {
        try {
            while (linkScope.isActive && !closed.get()) {
                val frame = runInterruptible { socket.readFrame(FrameCodec.MAX_FRAME) }
                val envelope = try {
                    WireJson.decode(channel.open(frame))
                } catch (_: WireException) {
                    continue   // 认证通过但信封坏了：没有编号可回 nack，丢掉这一帧
                }
                route(envelope)
            }
        } catch (c: CancellationException) {
            if (!closed.get()) close(CloseReason.Local)
        } catch (t: Throwable) {
            close(CloseReason.of(t))
        }
    }

    /** 读循环里：回应唤醒等待者，ping 当场回 pong，去重后把业务消息放进收件箱。 */
    private suspend fun route(e: Envelope) {
        e.re?.let { re -> waiters.remove(re)?.complete(e) }
        when (e.t) {
            MessageTypes.PING -> {
                send(WireJson.bare(MessageTypes.PONG, re = e.id))
                return
            }
            MessageTypes.PONG, MessageTypes.ACK, MessageTypes.NACK -> return
        }
        if (!seen.add(e.id)) {
            // 对端重发了处理过的消息（上次的 ack 可能丢了）：只补一个 ack
            if (MessageTypes.needsAck(e.t)) send(WireJson.ack(e))
            return
        }
        inbox.send(e)
    }

    /** 收件箱：按到达顺序逐条处理，处理完回 ack / nack。 */
    private suspend fun processLoop() {
        for (e in inbox) {
            val reply = try {
                onMessage(this, e)
                if (MessageTypes.needsAck(e.t)) WireJson.ack(e) else null
            } catch (c: CancellationException) {
                throw c
            } catch (w: WireException) {
                WireJson.nack(e, w.code)
            } catch (_: Throwable) {
                WireJson.nack(e, Nack.INTERNAL)
            }
            if (reply != null) {
                try {
                    send(reply)
                } catch (_: LinkClosedException) {
                    return
                }
            }
        }
    }

    private suspend fun heartbeatLoop() {
        var misses = 0
        while (linkScope.isActive && !closed.get()) {
            delay(heartbeat.intervalMs)
            val pong = request(WireJson.bare(MessageTypes.PING), heartbeat.timeoutMs)
            if (closed.get()) return
            if (pong == null) {
                if (++misses >= heartbeat.maxMisses) {
                    close(CloseReason.Timeout)
                    return
                }
            } else {
                misses = 0
            }
        }
    }

    companion object {
        /** 收件箱容量：处理不过来时读循环暂停，靠 TCP 反压对端。 */
        const val INBOX_CAPACITY = 64

        /** 握手成功后建链路（还没开始读，调用方登记后再 [start]）。 */
        fun from(
            result: HandshakeResult,
            initiatedByMe: Boolean,
            socket: PeerSocket,
            scope: CoroutineScope,
            onMessage: suspend (PeerLink, Envelope) -> Unit,
            onClosed: (PeerLink, CloseReason) -> Unit,
            heartbeat: Heartbeat = Heartbeat(),
        ) = PeerLink(result.peer, initiatedByMe, result.connectionId, socket, result.channel(), scope, onMessage, onClosed, heartbeat)
    }
}
