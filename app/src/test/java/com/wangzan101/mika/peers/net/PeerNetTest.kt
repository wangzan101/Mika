package com.wangzan101.mika.peers.net

import com.wangzan101.mika.peer.crypto.HandshakeException
import com.wangzan101.mika.peer.crypto.Initiator
import com.wangzan101.mika.peer.crypto.Purpose
import com.wangzan101.mika.peer.crypto.Responder
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.Nack
import com.wangzan101.mika.peer.wire.PairConfirm
import com.wangzan101.mika.peer.wire.WireException
import com.wangzan101.mika.peer.wire.WireJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

class PeerNetTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loopback = InetAddress.getLoopbackAddress()
    private val servers = mutableListOf<PeerServer>()

    @After
    fun tearDown() {
        servers.forEach { it.stop() }
        scope.cancel()
    }

    private class Node(val identity: Identity = Identity.generate()) {
        val received = Channel<Envelope>(Channel.UNLIMITED)
        val closed = CompletableDeferred<CloseReason>()
        var handler: suspend (PeerLink, Envelope) -> Unit = { _, e -> received.send(e) }
    }

    private fun link(node: Node, ps: PeerSocket, result: com.wangzan101.mika.peer.crypto.HandshakeResult, initiatedByMe: Boolean, heartbeat: Heartbeat) =
        PeerLink.from(result, initiatedByMe, ps, scope, { l, e -> node.handler(l, e) }, { _, reason -> node.closed.complete(reason) }, heartbeat)

    /** 起 b 的监听，a 拨号做日常连接握手；返回两端的链路（b 端是否 start 由 [startB] 决定）。 */
    private suspend fun connect(
        a: Node,
        b: Node,
        heartbeatA: Heartbeat = Heartbeat(),
        heartbeatB: Heartbeat = Heartbeat(),
        startB: Boolean = true,
        acceptAtB: Boolean = true,
        filter: (InetAddress) -> Boolean = { true },
    ): Pair<PeerLink, PeerLink> {
        val bLink = CompletableDeferred<PeerLink>()
        val server = PeerServer(scope, onAccepted = { ps ->
            val result = HandshakeIo.respond(ps, Responder(b.identity, SecureRandom()) { _, _, peer -> acceptAtB && peer.id == a.identity.id })
            val l = link(b, ps, result, initiatedByMe = false, heartbeat = heartbeatB)
            if (startB) l.start()
            bLink.complete(l)
            true
        }, addressFilter = filter).also { servers += it }
        val port = server.start(loopback)
        val ps = withContext(Dispatchers.IO) { PeerSocket.connect(loopback, port) }
        val result = withContext(Dispatchers.IO) {
            HandshakeIo.initiate(ps, Initiator(a.identity, Purpose.LINK, null, SecureRandom()) { it.id == b.identity.id })
        }
        val aLink = link(a, ps, result, initiatedByMe = true, heartbeat = heartbeatA).also { it.start() }
        return aLink to withTimeout(5_000) { bLink.await() }
    }

    @Test
    fun `握手后双向收发，需要 ack 的类型自动回 ack`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            val (aLink, bLink) = connect(a, b)
            assertEquals(b.identity.id, aLink.peerId)
            assertEquals(a.identity.id, bLink.peerId)
            assertEquals(aLink.connectionId, bLink.connectionId)

            val confirm = WireJson.envelope(MessageTypes.PAIR_CONFIRM, PairConfirm.serializer(), PairConfirm(true))
            val reply = aLink.request(confirm)
            assertEquals(MessageTypes.ACK, reply?.t)
            assertEquals(confirm.id, reply?.re)
            assertEquals(confirm, b.received.receive())

            bLink.send(WireJson.bare(MessageTypes.CARD_GET))
            assertEquals(MessageTypes.CARD_GET, a.received.receive().t)
        }
    }

    @Test
    fun `重复编号只处理一次，第二次只补 ack`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            val handled = AtomicInteger()
            b.handler = { _, _ -> handled.incrementAndGet() }
            val (aLink, _) = connect(a, b)
            val e = WireJson.envelope(MessageTypes.PAIR_CONFIRM, PairConfirm.serializer(), PairConfirm(true))
            assertEquals(MessageTypes.ACK, aLink.request(e)?.t)
            assertEquals(MessageTypes.ACK, aLink.request(e)?.t)
            assertEquals(1, handled.get())
        }
    }

    @Test
    fun `处理器不认识的类型回 nack，不断链`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            b.handler = { _, e -> if (e.t == "future.thing") throw WireException(Nack.UNSUPPORTED) }
            val (aLink, _) = connect(a, b)
            val reply = aLink.request(WireJson.bare("future.thing"))
            assertEquals(MessageTypes.NACK, reply?.t)
            assertEquals(Nack(Nack.UNSUPPORTED), WireJson.body(reply!!, Nack.serializer()))
            assertTrue(aLink.isOpen)
            assertEquals(MessageTypes.PONG, aLink.request(WireJson.bare(MessageTypes.PING))?.t)
        }
    }

    @Test
    fun `陌生人：响应方不接受就断开，发起方拿不到 M4`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            val failed = try {
                connect(a, b, acceptAtB = false)
                false
            } catch (_: IOException) {
                true
            } catch (_: HandshakeException) {
                true
            }
            assertTrue(failed)
        }
    }

    @Test
    fun `来源地址被过滤：连接当场关掉`() = runBlocking {
        withTimeout(10_000) {
            val failed = try {
                connect(Node(), Node(), filter = { false })
                false
            } catch (_: IOException) {
                true
            }
            assertTrue(failed)
        }
    }

    @Test
    fun `对端不再应答心跳：连续两次无应答后断开`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            val fast = Heartbeat(intervalMs = 50, timeoutMs = 50, maxMisses = 2)
            val (aLink, _) = connect(a, b, heartbeatA = fast, startB = false)
            assertEquals(CloseReason.Timeout, a.closed.await())
            assertFalse(aLink.isOpen)
        }
    }

    @Test
    fun `收到解不开的帧：按协议错误断开`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            val bSocket = CompletableDeferred<PeerSocket>()
            val server = PeerServer(scope, onAccepted = { ps ->
                HandshakeIo.respond(ps, Responder(b.identity, SecureRandom()) { _, _, _ -> true })
                bSocket.complete(ps)
                true
            }).also { servers += it }
            val port = server.start(loopback)
            val ps = withContext(Dispatchers.IO) { PeerSocket.connect(loopback, port) }
            val result = withContext(Dispatchers.IO) {
                HandshakeIo.initiate(ps, Initiator(a.identity, Purpose.LINK, null, SecureRandom()) { true })
            }
            link(a, ps, result, initiatedByMe = true, heartbeat = Heartbeat()).start()
            withContext(Dispatchers.IO) { bSocket.await().writeFrame(ByteArray(40) { 1 }) }
            assertEquals(CloseReason.ProtocolError, a.closed.await())
        }
    }

    @Test
    fun `关闭时等待中的请求立即返回，对端看到断开`() = runBlocking {
        withTimeout(10_000) {
            val a = Node()
            val b = Node()
            b.handler = { _, _ -> delay(60_000) }   // 故意不回应
            val (aLink, _) = connect(a, b)
            val pending = async { aLink.request(WireJson.bare("slow.thing"), timeoutMs = 60_000) }
            delay(100)
            aLink.close(CloseReason.Local)
            assertNull(pending.await())
            assertEquals(CloseReason.Local, a.closed.await())
            assertEquals(CloseReason.Remote, b.closed.await())
        }
    }

    @Test
    fun `链路关闭后发送抛 LinkClosedException`() = runBlocking {
        withTimeout(10_000) {
            val (aLink, _) = connect(Node(), Node())
            aLink.close(CloseReason.Local)
            val thrown = try {
                aLink.send(WireJson.bare(MessageTypes.PING))
                false
            } catch (_: LinkClosedException) {
                true
            }
            assertTrue(thrown)
        }
    }
}
