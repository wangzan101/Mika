package com.wangzan101.mika.peers.net

import com.wangzan101.mika.core.remote.RemoteAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * 好友连接的监听端口（系统分配）。只收两端都是私有地址的连接（与电脑连接同一条规则），公网来的当场关掉、不回任何字节。
 * 同时进行中的握手最多 [maxPending] 个；同一来源地址握手连续失败 [FailureCooldown.MAX_FAILURES] 次冷却一分钟。
 * 握手成功之后的链路不占名额（每位好友只有一条，由 [LinkRegistry] 管）。
 */
class PeerServer(
    private val scope: CoroutineScope,
    /** 在 IO 线程上跑：做响应方握手；返回 true 表示握手成功（链路由它接管），false / 抛出表示失败（连接已关）。 */
    private val onAccepted: suspend (PeerSocket) -> Boolean,
    private val addressFilter: (InetAddress) -> Boolean = RemoteAccess::privateAddress,
    private val maxPending: Int = 8,
    private val cooldown: FailureCooldown = FailureCooldown(),
) {
    private var server: ServerSocket? = null
    private var loop: Job? = null
    private val pending = Semaphore(maxPending)

    val port: Int get() = server?.localPort ?: -1

    /** 绑定端口并开始收连接；返回端口号。[bind] 为 null 时监听所有地址。 */
    @Synchronized
    fun start(bind: InetAddress? = null): Int {
        server?.let { return it.localPort }
        val s = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bind, 0))
        }
        server = s
        loop = scope.launch(Dispatchers.IO) {
            while (isActive && !s.isClosed) {
                val client = try {
                    runInterruptible { s.accept() }
                } catch (_: Exception) {
                    break
                }
                admit(client)
            }
        }
        return s.localPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        loop?.cancel()
        loop = null
    }

    private fun admit(client: Socket) {
        val remote = client.inetAddress
        val allowed = addressFilter(client.localAddress) && addressFilter(remote) && !cooldown.blocked(remote)
        if (!allowed || !pending.tryAcquire()) {
            runCatching { client.close() }
            return
        }
        scope.launch(Dispatchers.IO) {
            val ok = try {
                client.tcpNoDelay = true
                onAccepted(PeerSocket(client))
            } catch (_: Exception) {
                false
            } finally {
                pending.release()
            }
            if (ok) cooldown.succeeded(remote) else {
                cooldown.failed(remote)
                runCatching { client.close() }
            }
        }
    }
}

/** 按来源地址统计握手失败：连续失败太多次就冷却一段时间。 */
class FailureCooldown(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailures: Int = MAX_FAILURES,
    private val cooldownMs: Long = 60_000,
) {
    private class Entry(var failures: Int, var until: Long)

    private val entries = HashMap<InetAddress, Entry>()

    @Synchronized
    fun blocked(address: InetAddress): Boolean {
        val e = entries[address] ?: return false
        if (e.until == 0L) return false
        if (clock() >= e.until) {
            entries.remove(address)
            return false
        }
        return true
    }

    @Synchronized
    fun failed(address: InetAddress) {
        val e = entries.getOrPut(address) { Entry(0, 0) }
        e.failures++
        if (e.failures >= maxFailures) {
            e.until = clock() + cooldownMs
            e.failures = 0
        }
        if (entries.size > 256) entries.keys.firstOrNull()?.let(entries::remove)
    }

    @Synchronized
    fun succeeded(address: InetAddress) {
        entries.remove(address)
    }

    companion object {
        const val MAX_FAILURES = 5
    }
}
