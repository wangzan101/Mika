package com.wangzan101.mika.peers

import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.pairing.BootstrapPayload
import com.wangzan101.mika.peer.pairing.LanEndpoint
import com.wangzan101.mika.peer.pairing.TransportChoice
import com.wangzan101.mika.peer.pairing.parseIpv4
import com.wangzan101.mika.peers.net.Discovery
import com.wangzan101.mika.peers.net.DiscoveryListener
import com.wangzan101.mika.peers.net.DiscoveryTxt
import com.wangzan101.mika.peers.net.FoundService
import com.wangzan101.mika.peers.net.ServiceAd
import com.wangzan101.mika.peers.pairing.PairingSession
import com.wangzan101.mika.peers.store.FilePeerStore
import com.wangzan101.mika.peers.store.PresenceKeys
import com.wangzan101.mika.settings.AesGcmKeyCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import javax.crypto.spec.SecretKeySpec

class PeerNodeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loopback = InetAddress.getLoopbackAddress()
    private val nodes = mutableListOf<PeerNode>()

    @After
    fun tearDown() {
        nodes.forEach { it.stop() }
        scope.cancel()
    }

    /** 内存里的「局域网发现」：所有节点共享，广播即时送达每个监听者。[resolve] 决定一条广播被解析成什么地址。 */
    private class Hub(
        private val resolve: (ServiceAd) -> FoundService = { FoundService(it.name, InetAddress.getLoopbackAddress(), it.port, it.txt) },
    ) {
        private val ads = LinkedHashMap<String, ServiceAd>()
        private val listeners = mutableListOf<DiscoveryListener>()

        @Synchronized fun register(ad: ServiceAd) {
            ads[ad.name] = ad
            listeners.toList().forEach { it.found(found(ad)) }
        }

        @Synchronized fun unregister(name: String) {
            if (ads.remove(name) != null) listeners.toList().forEach { it.lost(name) }
        }

        @Synchronized fun listen(l: DiscoveryListener) {
            listeners += l
            ads.values.toList().forEach { l.found(found(it)) }
        }

        @Synchronized fun stop(l: DiscoveryListener) { listeners -= l }

        /** 模拟系统重新发现：把现有的广播再送一遍。 */
        @Synchronized fun replay() {
            listeners.toList().forEach { l -> ads.values.toList().forEach { l.found(found(it)) } }
        }

        private fun found(ad: ServiceAd) = resolve(ad)
    }

    private class HubDiscovery(private val hub: Hub) : Discovery {
        private var listener: DiscoveryListener? = null
        override fun register(ad: ServiceAd) = hub.register(ad)
        override fun unregister(name: String) = hub.unregister(name)
        override fun startDiscovery(listener: DiscoveryListener) {
            this.listener?.let(hub::stop)
            this.listener = listener
            hub.listen(listener)
        }
        override fun stopDiscovery() {
            listener?.let(hub::stop)
            listener = null
        }
    }

    private class Peer(val identity: Identity, val store: FilePeerStore, val node: PeerNode)

    private fun peer(name: String, hub: Hub): Peer {
        val dir = File(tmp.root, name)
        val identity = Identity.generate()
        val store = FilePeerStore(dir, chiefPersona = { "简介" }, defaultNickname = { name })
        val keys = PresenceKeys(File(dir, "presence-v1.bin"), AesGcmKeyCipher { SecretKeySpec(ByteArray(32) { 1 }, "AES") })
        val node = PeerNode(identity, store, keys, HubDiscovery(hub), scope, bindAddress = loopback)
        nodes += node
        return Peer(identity, store, node)
    }

    private suspend fun PeerNode.session(): PairingSession = withTimeout(5_000) { pairing.first { it != null }!! }

    private suspend fun PairingSession.done() = withTimeout(5_000) { state.first { it is PairingSession.State.Done } } as PairingSession.State.Done

    @Test
    fun `附近配对、成为好友并连上；断开后靠在线标签重连；删好友后认不出`() = runBlocking<Unit> {
        withTimeout(30_000) {
            val hub = Hub()
            val a = peer("Alice", hub)
            val b = peer("Bob", hub)
            a.node.start(); b.node.start()
            a.node.enterPairingMode(); b.node.enterPairingMode()

            val bob = a.node.nearby.first { it.isNotEmpty() }.single()
            assertEquals("Bob", bob.nickname)
            assertTrue(a.node.pairWith(bob))

            val sa = a.node.session()
            val sb = b.node.session()
            val codeA = (sa.state.value as PairingSession.State.Confirm).sas
            val codeB = (sb.state.value as PairingSession.State.Confirm).sas
            assertEquals(codeA, codeB)
            assertEquals("Bob", (sa.state.value as PairingSession.State.Confirm).peerName)
            assertEquals("Alice", (sb.state.value as PairingSession.State.Confirm).peerName)

            sa.confirm(true)
            sb.confirm(true)
            assertEquals(b.identity.id, sa.done().contact.identityId)
            assertEquals(a.identity.id, sb.done().contact.identityId)
            assertNotNull(a.store.contactById(b.identity.id)?.presenceKey)

            // 拨号的一方在宽限期后连成日常链路
            a.node.online.first { b.identity.id in it }
            b.node.online.first { a.identity.id in it }
            a.node.leavePairingMode(); b.node.leavePairingMode()

            // 断开后：系统重新发现到对方的匿名在线广播 → 认出 → 重连
            a.node.links.closeAll(com.wangzan101.mika.peers.net.CloseReason.Local)
            a.node.online.first { it.isEmpty() }
            b.node.online.first { it.isEmpty() }
            hub.replay()
            a.node.online.first { b.identity.id in it }
            b.node.online.first { a.identity.id in it }

            // 删好友：对方收到 bye 断开；本机换了在线标签密钥，对方再也认不出、不会再连上来
            a.node.unfriend(b.identity.id)
            b.node.online.first { it.isEmpty() }
            assertTrue(a.store.listContacts().isEmpty())
            hub.replay()
            delay(1_500)
            assertFalse(a.identity.id in b.node.online.value)
            assertTrue(a.node.online.value.isEmpty())
        }
    }

    @Test
    fun `对方从解析到的另一个地址连进来：安全码页照样认出昵称`() = runBlocking<Unit> {
        withTimeout(30_000) {
            // Alice 的配对实例解析出两个地址：列表里拨号用的 IPv6，和她实际连过来的回环地址（真机上常见：一方经 IPv6 拨号）
            val v6 = InetAddress.getByName("fd00::1")
            val hub = Hub { ad ->
                if (ad.txt[DiscoveryTxt.NICKNAME] == "Alice") FoundService(ad.name, v6, ad.port, ad.txt, listOf(v6, loopback))
                else FoundService(ad.name, loopback, ad.port, ad.txt)
            }
            val a = peer("Alice", hub)
            val b = peer("Bob", hub)
            a.node.start(); b.node.start()
            a.node.enterPairingMode(); b.node.enterPairingMode()
            b.node.nearby.first { list -> list.any { it.nickname == "Alice" } }

            val bob = a.node.nearby.first { it.isNotEmpty() }.single()
            assertTrue(a.node.pairWith(bob))
            assertEquals("Alice", (b.node.session().state.value as PairingSession.State.Confirm).peerName)
        }
    }

    @Test
    fun `对方没打开附近页：配对被拒`() = runBlocking<Unit> {
        withTimeout(10_000) {
            val hub = Hub()
            val a = peer("Alice", hub)
            val b = peer("Bob", hub)
            a.node.start(); b.node.start()
            b.node.enterPairingMode()
            val bob = withTimeout(5_000) { a.node.run { enterPairingMode(); nearby.first { it.isNotEmpty() }.single() } }
            b.node.leavePairingMode()
            assertFalse(a.node.pairWith(bob))
            assertTrue(a.store.listContacts().isEmpty())
        }
    }

    @Test
    fun `NFC 引导：按传输方案一方拨号，配对上下文对得上才接受，两边安全码相同`() = runBlocking<Unit> {
        withTimeout(15_000) {
            val hub = Hub()
            val a = peer("Alice", hub)
            val b = peer("Bob", hub)
            a.node.start(); b.node.start()
            val loop = parseIpv4("127.0.0.1")!!
            val pa = BootstrapPayload(a.identity.publicKey, ByteArray(16) { 1 }, "Alice", listOf(LanEndpoint(loop, 8, a.node.port)))
            val pb = BootstrapPayload(b.identity.publicKey, ByteArray(16) { 2 }, "Bob", listOf(LanEndpoint(loop, 8, b.node.port)))
            val planA = TransportChoice.choose(pa, pb)
            val planB = TransportChoice.choose(pb, pa)
            // 两端同时按各自的方案行动（服务端先登记期望，客户端再拨）
            val server = if ((planA as com.wangzan101.mika.peer.pairing.TransportPlan.Lan).server) a to (pa to pb) else b to (pb to pa)
            val client = if (server.first === a) b to (pb to pa) else a to (pa to pb)
            assertTrue(server.first.node.pairWithBootstrap(server.second.first, server.second.second, if (server.first === a) planA else planB))
            assertTrue(client.first.node.pairWithBootstrap(client.second.first, client.second.second, if (client.first === a) planA else planB))

            val sa = a.node.session()
            val sb = b.node.session()
            assertEquals((sa.state.value as PairingSession.State.Confirm).sas, (sb.state.value as PairingSession.State.Confirm).sas)
            assertEquals("Bob", (sa.state.value as PairingSession.State.Confirm).peerName)
            sa.confirm(true)
            sb.confirm(true)
            assertEquals("nfc", sa.done().contact.pairedVia)
            assertEquals("nfc", sb.done().contact.pairedVia)
        }
    }

    @Test
    fun `NFC 上下文对不上：服务端不接受`() = runBlocking<Unit> {
        withTimeout(10_000) {
            val hub = Hub()
            val a = peer("Alice", hub)
            val b = peer("Bob", hub)
            a.node.start(); b.node.start()
            val loop = parseIpv4("127.0.0.1")!!
            val pa = BootstrapPayload(a.identity.publicKey, ByteArray(16) { 1 }, "Alice", listOf(LanEndpoint(loop, 8, a.node.port)))
            val pb = BootstrapPayload(b.identity.publicKey, ByteArray(16) { 2 }, "Bob", listOf(LanEndpoint(loop, 8, b.node.port)))
            // b 期待的是另一次碰一碰（随机数不同）
            val other = BootstrapPayload(a.identity.publicKey, ByteArray(16) { 9 }, "Alice", pa.lan)
            b.node.pairWithBootstrap(pb, other, com.wangzan101.mika.peer.pairing.TransportPlan.Lan(server = true, connectTo = null))
            val dial = async {
                a.node.pairWithBootstrap(pa, pb, com.wangzan101.mika.peer.pairing.TransportPlan.Lan(server = false, connectTo = pb.lan.single()))
            }
            assertFalse(dial.await())
            assertTrue(b.store.listContacts().isEmpty())
        }
    }
}
