package com.wangzan101.mika.peers

import com.wangzan101.mika.core.remote.RemoteAccess
import com.wangzan101.mika.peer.crypto.HandshakeResult
import com.wangzan101.mika.peer.crypto.Initiator
import com.wangzan101.mika.peer.crypto.Purpose
import com.wangzan101.mika.peer.crypto.Responder
import com.wangzan101.mika.peer.grant.GrantContext
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.identity.PublicIdentity
import com.wangzan101.mika.peer.pairing.BootstrapPayload
import com.wangzan101.mika.peer.pairing.PairingContext
import com.wangzan101.mika.peer.pairing.TransportPlan
import com.wangzan101.mika.peer.presence.PresenceTag
import com.wangzan101.mika.peer.wire.Bye
import com.wangzan101.mika.peer.wire.Card
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.Nack
import com.wangzan101.mika.peer.wire.WireException
import com.wangzan101.mika.peer.wire.WireJson
import com.wangzan101.mika.peers.net.CloseReason
import com.wangzan101.mika.peers.net.Discovery
import com.wangzan101.mika.peers.net.DiscoveryListener
import com.wangzan101.mika.peers.net.DiscoveryTxt
import com.wangzan101.mika.peers.net.FoundService
import com.wangzan101.mika.peers.net.HandshakeIo
import com.wangzan101.mika.peers.net.Heartbeat
import com.wangzan101.mika.peers.net.LinkRegistry
import com.wangzan101.mika.peers.net.PeerLink
import com.wangzan101.mika.peers.net.PeerServer
import com.wangzan101.mika.peers.net.PeerSocket
import com.wangzan101.mika.peers.net.ServiceAd
import com.wangzan101.mika.peers.pairing.Cards
import com.wangzan101.mika.peers.pairing.PairingSession
import com.wangzan101.mika.peers.store.FilePeerStore
import com.wangzan101.mika.peers.store.PresenceKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.net.SocketFactory

/**
 * 「加好友 › 附近」列表里的一项：一台正开着同一页面的 Mika。拨号用 [host]；对方连进来时按 [addresses]（解析到的全部地址）
 * 认出是谁，用来在安全码页上显示它的昵称。
 */
data class NearbyDevice(
    val serviceName: String,
    val nickname: String,
    val host: InetAddress,
    val port: Int,
    val addresses: List<InetAddress> = listOf(host),
)

/**
 * 好友功能的网络核心：一个监听端口、两种连接——
 * - **配对**（握手 `PAIR`）：只在「附近」页打开期间（或刚碰过一碰、上下文对得上）才接受，同一时刻只配对一位；
 *   握手后交给 [PairingSession] 比对安全码、交换名片；
 * - **日常连接**（握手 `LINK`）：只接受好友名单里的身份；每位好友一条链路（[LinkRegistry]），连上后双方互发名片。
 * 在线：常驻广播匿名在线实例（[PresenceTag]，每 15 分钟换随机数、标签与服务名）；发现到别人的实例就用各好友的
 * 在线标签密钥逐一比对，认出且没有链路就拨号。
 *
 * 不碰安卓 API：发现由 [Discovery] 提供，网络由调用方指定，JVM 单测里两个节点直接经本机回环对跑。
 */
class PeerNode(
    private val identity: Identity,
    private val store: FilePeerStore,
    private val presenceKeys: PresenceKeys,
    private val discovery: Discovery,
    private val scope: CoroutineScope,
    /** 监听哪个地址；null = 所有地址。测试里绑本机回环。 */
    private val bindAddress: InetAddress? = null,
    private val addressFilter: (InetAddress) -> Boolean = RemoteAccess::privateAddress,
    private val heartbeat: Heartbeat = Heartbeat(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    /** 这个地址是不是本机的（系统可能在重名时给本机的广播改名，按名字认不出时靠地址 + 端口认）。 */
    private val isLocal: (InetAddress) -> Boolean = { runCatching { java.net.NetworkInterface.getByInetAddress(it) != null }.getOrDefault(false) },
    /** 会话类消息（session.*、chat.*、run.*、agent.status）交给会话中心；返回 false 表示不认识。 */
    private val sessionMessages: (suspend (IdentityId, Envelope) -> Boolean)? = null,
) {
    val links = LinkRegistry<PeerLink>(identity.id)

    /** 在线的好友 = 有链路的好友。 */
    val online: StateFlow<Set<IdentityId>> get() = links.online

    private val _nearby = MutableStateFlow<List<NearbyDevice>>(emptyList())
    val nearby: StateFlow<List<NearbyDevice>> = _nearby.asStateFlow()

    private val _pairingsStarted = MutableStateFlow(0)
    /** 已开始的配对次数（握手完成即加一）：界面据此判断「碰完之后对方到底连上来没有」。 */
    val pairingsStarted: StateFlow<Int> = _pairingsStarted.asStateFlow()

    private val _pairing = MutableStateFlow<PairingSession?>(null)
    /** 当前（或刚结束的）配对；界面据此显示安全码页，看完调 [dismissPairing]。 */
    val pairing: StateFlow<PairingSession?> = _pairing.asStateFlow()

    private var server: PeerServer? = null
    private var presenceAd: ServiceAd? = null
    private var pairingAd: ServiceAd? = null
    private var rotation: Job? = null

    @Volatile
    private var pairingMode = false

    @Volatile
    private var nfc: NfcExpectation? = null

    private val lastDial = ConcurrentHashMap<IdentityId, Long>()

    /** 发现到的配对实例一直记着（发现是持续的，系统不会为「刚打开附近页」再报一遍），只在附近页打开时公开成 [nearby]。 */
    private val pairAds = ConcurrentHashMap<String, NearbyDevice>()

    val port: Int get() = server?.port ?: -1
    val running: Boolean get() = server != null

    private val _runningState = MutableStateFlow(false)
    /** 给界面看的「在不在运行」（[start] 完成后才为 true）。 */
    val runningState: StateFlow<Boolean> = _runningState.asStateFlow()

    /** 本机身份公钥（放进 NFC 引导包）。 */
    val publicKey: ByteArray get() = identity.publicKey

    /** 本机昵称（放进 NFC 引导包）。 */
    val nickname: String get() = store.profile.value.nickname

    /** 起监听、广播在线实例、开始发现。重复调用无副作用。 */
    @Synchronized
    fun start() {
        if (server != null) return
        val s = PeerServer(scope, onAccepted = { accept(it) }, addressFilter = addressFilter)
        s.start(bindAddress)
        server = s
        advertisePresence()
        rotation = scope.launch {
            while (isActive) {
                delay(PresenceTag.EPOCH_MS)
                advertisePresence()
            }
        }
        discovery.startDiscovery(listener)
        _runningState.value = true
    }

    /** 停广播、停发现、断开所有链路与进行中的配对、关监听。 */
    @Synchronized
    fun stop() {
        val s = server ?: return
        _runningState.value = false
        discovery.stopDiscovery()
        presenceAd?.let { discovery.unregister(it.name) }
        presenceAd = null
        leavePairingMode()
        rotation?.cancel()
        rotation = null
        links.closeAll(CloseReason.Local)
        s.stop()
        server = null
    }

    // ---- 配对 ----

    /** 「附近」页打开：广播配对实例（带昵称），列出别人的配对实例，并接受局域网配对。 */
    @Synchronized
    fun enterPairingMode() {
        check(server != null) { "先 start()" }
        pairingMode = true
        publishNearby()
        if (pairingAd == null) {
            val nickname = store.profile.value.nickname.take(DiscoveryTxt.MAX_NICKNAME)
            val ad = ServiceAd(
                "mika-p-" + hex(4),
                port,
                mapOf(DiscoveryTxt.VERSION to "1", DiscoveryTxt.MODE to DiscoveryTxt.MODE_PAIR, DiscoveryTxt.NICKNAME to nickname),
            )
            pairingAd = ad
            discovery.register(ad)
        }
    }

    @Synchronized
    fun leavePairingMode() {
        pairingMode = false
        nfc = null
        pairingAd?.let { discovery.unregister(it.name) }
        pairingAd = null
        publishNearby()
    }

    private fun publishNearby() {
        _nearby.value = if (pairingMode) pairAds.values.sortedBy { it.nickname } else emptyList()
    }

    /** 点了「附近」里的一项：拨号、握手（局域网配对没有带外公钥，首次信任，靠安全码发现中间人）。 */
    suspend fun pairWith(device: NearbyDevice, socketFactory: SocketFactory? = null): Boolean =
        pairOut(device.host, device.port, ctx = null, expectedPeer = null, via = VIA_LAN, hint = device.nickname, socketFactory = socketFactory)

    /**
     * NFC 碰一碰交换完引导包之后：记下配对上下文与对方公钥（之后进来的配对连接必须对得上），按传输方案连接或等待。
     * 需要连入对方热点时由调用方先连上那个网络，再把它的 [SocketFactory] 传进来。
     */
    suspend fun pairWithBootstrap(me: BootstrapPayload, peer: BootstrapPayload, plan: TransportPlan, socketFactory: SocketFactory? = null): Boolean {
        val ctx = PairingContext.of(me, peer)
        val expected = PublicIdentity(peer.publicKey)
        nfc = NfcExpectation(ctx, expected, peer.nickname)
        return when (plan) {
            is TransportPlan.Lan -> {
                val target = plan.connectTo ?: return true // 本方是服务端：等对方连进来（accept 里按上下文核对）
                pairOut(InetAddress.getByName(target.host()), target.port, ctx, expected, VIA_NFC, peer.nickname, socketFactory)
            }
            is TransportPlan.JoinHotspot -> pairOut(
                InetAddress.getByName(plan.endpoint.host()), plan.endpoint.port, ctx, expected, VIA_NFC, peer.nickname, socketFactory,
            )
            TransportPlan.HostHotspot -> true
            TransportPlan.NeedHotspot -> false
        }
    }

    /** 界面看完配对结果（成功或失败）后清掉。 */
    fun dismissPairing() {
        val current = _pairing.value ?: return
        if (current.state.value !is PairingSession.State.Confirm) _pairing.compareAndSet(current, null)
    }

    private suspend fun pairOut(
        host: InetAddress,
        port: Int,
        ctx: ByteArray?,
        expectedPeer: PublicIdentity?,
        via: String,
        hint: String?,
        socketFactory: SocketFactory?,
    ): Boolean = withContext(Dispatchers.IO) {
        if (pairingBusy()) return@withContext false
        val ps = try {
            PeerSocket.connect(host, port, socketFactory)
        } catch (_: Exception) {
            return@withContext false
        }
        try {
            val initiator = Initiator(identity, Purpose.PAIR, ctx, random) { peer -> expectedPeer == null || peer == expectedPeer }
            val result = HandshakeIo.initiate(ps, initiator)
            beginPairing(result, ps, initiatedByMe = true, via = via, hint = hint, redial = { connectFriend(result.peer.id, host, port, socketFactory) })
            true
        } catch (_: Exception) {
            ps.close()
            false
        }
    }

    private fun pairingBusy(): Boolean = _pairing.value?.state?.value is PairingSession.State.Confirm

    private fun pairingAllowed(ctx: ByteArray?, peer: PublicIdentity): Boolean {
        if (pairingBusy()) return false
        if (ctx == null) return pairingMode
        val expected = nfc ?: return false
        return expected.ctx.contentEquals(ctx) && expected.peer == peer
    }

    private fun beginPairing(
        result: HandshakeResult,
        ps: PeerSocket,
        initiatedByMe: Boolean,
        via: String,
        hint: String?,
        redial: (suspend () -> Boolean)?,
    ) {
        lateinit var session: PairingSession
        val link = PeerLink.from(
            result, initiatedByMe, ps, scope,
            onMessage = { _, e -> session.onMessage(e) },
            onClosed = { _, _ -> scope.launch { session.onLinkClosed() } },
            heartbeat = heartbeat,
        )
        session = PairingSession(
            peer = result.peer,
            sas = result.sas,
            peerHint = hint,
            via = via,
            link = { link.send(it) },
            myCard = { myCard(result.peer.id) },
            contacts = { store.listContacts() },
            save = { store.upsertContact(it) },
            clock = clock,
        )
        _pairing.value = session
        _pairingsStarted.value += 1
        link.start()
        scope.launch {
            val ended = withTimeoutOrNull(PairingSession.CONFIRM_TIMEOUT_MS) { session.state.first { it !is PairingSession.State.Confirm } }
            if (ended == null) session.onTimeout()
            val end = session.state.first { it !is PairingSession.State.Confirm }
            delay(PairingSession.CLOSE_GRACE_MS)
            link.close(CloseReason.Local)
            if (end is PairingSession.State.Done) {
                nfc = null
                // 拨号的一方知道对方的监听端口：配对完立即连成日常链路；另一方等对方连进来，或靠在线发现
                if (redial != null) runCatching { redial() }
            }
        }
    }

    // ---- 日常连接 ----

    /** 拨号连一位好友；成功并登记了链路返回 true。 */
    suspend fun connectFriend(friend: IdentityId, host: InetAddress, port: Int, socketFactory: SocketFactory? = null): Boolean =
        withContext(Dispatchers.IO) {
            if (store.contactById(friend) == null) return@withContext false
            val ps = try {
                PeerSocket.connect(host, port, socketFactory)
            } catch (_: Exception) {
                return@withContext false
            }
            try {
                val result = HandshakeIo.initiate(ps, Initiator(identity, Purpose.LINK, null, random) { it.id == friend })
                openLink(result, ps, initiatedByMe = true)
            } catch (_: Exception) {
                ps.close()
                false
            }
        }

    private fun openLink(result: HandshakeResult, ps: PeerSocket, initiatedByMe: Boolean): Boolean {
        val link = PeerLink.from(result, initiatedByMe, ps, scope, ::onLinkMessage, { l, _ -> links.onClosed(l) }, heartbeat)
        if (!links.register(link)) return false
        // 登记之后再核对一次好友关系：与 [unfriend]「先删联系人、再关链路」配合，
        // 删好友时正在进行的握手不会留下一条通往已删好友的链路（两边总有一方看得到对方的改动）
        if (store.contactById(result.peer.id) == null) {
            link.close(CloseReason.Local)
            return false
        }
        link.start()
        scope.launch { runCatching { link.send(cardEnvelope(link.peerId)) } }   // 每次连上都交换名片（昵称、agent、在线标签密钥、给对方的授权可能变了）
        return true
    }

    private suspend fun onLinkMessage(link: PeerLink, e: Envelope) {
        when (e.t) {
            MessageTypes.CARD -> {
                val card = WireJson.body(e, Card.serializer())
                // 原子地「还在才更新」：删好友时恰好到达的名片不会把好友写回来
                store.updateContact(link.peerId) { existing -> Cards.toContact(link.peer, card, clock(), pairedVia = null, existing = existing) }
            }
            MessageTypes.CARD_GET -> link.send(cardEnvelope(link.peerId, re = e.id))
            MessageTypes.BYE -> link.close(CloseReason.Bye)
            else -> if (sessionMessages?.invoke(link.peerId, e) != true) throw WireException(Nack.UNSUPPORTED)
        }
    }

    /** 本机 agent 增删改、改昵称、改了给好友的授权之后：把新名片推给在线的好友（每位好友的名片带各自的授权副本）。 */
    fun pushCard() {
        links.all().forEach { link -> scope.launch { runCatching { link.send(cardEnvelope(link.peerId)) } } }
    }

    /**
     * 删好友：撤销给他的全部授权、断开并告诉对方、删联系人，再换本机在线标签密钥（重新广播，并随名片发给其余在线好友），
     * 被删的一方此后再也认不出本机。
     */
    suspend fun unfriend(friend: IdentityId) {
        val now = clock()
        store.revokeGrants(now) { it.friendId == friend }
        // 先删联系人、再关链路（见 openLink 里的再次核对）
        store.deleteContact(friend)
        links.get(friend)?.let { link ->
            runCatching { link.send(WireJson.envelope(MessageTypes.BYE, Bye.serializer(), Bye(Bye.UNFRIEND))) }
            link.close(CloseReason.Local)
        }
        presenceKeys.rotate()
        synchronized(this) { if (server != null) advertisePresence() }
        pushCard()
    }

    // ---- 在线 ----

    private val listener = object : DiscoveryListener {
        override fun found(service: FoundService) = onFound(service)
        override fun lost(name: String) {
            if (pairAds.remove(name) != null) publishNearby()
        }
    }

    private fun onFound(s: FoundService) {
        if (s.txt[DiscoveryTxt.VERSION] != "1") return
        if (s.name == presenceAd?.name || s.name == pairingAd?.name) return
        if (s.port == port && isLocal(s.host)) return
        if (s.txt[DiscoveryTxt.MODE] == DiscoveryTxt.MODE_PAIR) {
            val nickname = PeerText.clean(s.txt[DiscoveryTxt.NICKNAME].orEmpty(), PeerText.MAX_NAME).ifBlank { s.name }
            pairAds[s.name] = NearbyDevice(s.name, nickname, s.host, s.port, s.addresses)
            publishNearby()
            return
        }
        val nonce = b64(s.txt[DiscoveryTxt.NONCE]) ?: return
        val tag = b64(s.txt[DiscoveryTxt.TAG]) ?: return
        val now = clock()
        val friend = store.listContacts().firstOrNull { c ->
            val key = b64(c.presenceKey) ?: return@firstOrNull false
            key.size == PresenceTag.KEY_BYTES && PresenceTag.matches(key, now, nonce, tag)
        } ?: return
        if (links.get(friend.identityId) != null) return
        val last = lastDial[friend.identityId]
        if (last != null && now - last < REDIAL_MS) return
        lastDial[friend.identityId] = now
        scope.launch { connectFriend(friend.identityId, s.host, s.port) }
    }

    @Synchronized
    private fun advertisePresence() {
        presenceAd?.let { discovery.unregister(it.name) }
        val nonce = ByteArray(PresenceTag.NONCE_BYTES).also(random::nextBytes)
        val tag = PresenceTag.tag(presenceKeys.current(), PresenceTag.epoch(clock()), nonce)
        val ad = ServiceAd(
            "mika-" + hex(4),
            port,
            mapOf(DiscoveryTxt.VERSION to "1", DiscoveryTxt.NONCE to enc(nonce), DiscoveryTxt.TAG to enc(tag)),
        )
        presenceAd = ad
        discovery.register(ad)
    }

    // ---- 工具 ----

    /** 给 [friend] 的名片：公开资料 + 「你在我这里的授权」副本（只给单聊授权）。 */
    private fun myCard(friend: IdentityId?): Card = Cards.mine(
        store.profile.value.nickname, store.listAgents(), presenceKeys.current(),
        yourGrants = friend?.let { f ->
            store.listGrants().filter { it.active && it.friendId == f && it.context == GrantContext.DIRECT }.map { it.view() }
        }.orEmpty(),
    )

    private fun cardEnvelope(friend: IdentityId?, re: String? = null): Envelope =
        WireJson.envelope(MessageTypes.CARD, Card.serializer(), myCard(friend), re = re)

    private fun hex(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private class NfcExpectation(val ctx: ByteArray, val peer: PublicIdentity, val nickname: String?)

    private fun accept(ps: PeerSocket): Boolean {
        val responder = Responder(identity, random) { purpose, ctx, peer ->
            when (purpose) {
                Purpose.LINK -> store.contactById(peer.id) != null
                Purpose.PAIR -> pairingAllowed(ctx, peer)
            }
        }
        val result = HandshakeIo.respond(ps, responder)
        when (result.purpose) {
            Purpose.LINK -> openLink(result, ps, initiatedByMe = false)
            Purpose.PAIR -> {
                val viaNfc = nfc?.peer == result.peer
                // 对方可能从 IPv6 地址连进来，而列表里拨号用的是 IPv4：按解析到的全部地址认
                val remote = ps.remoteAddress
                val hint = if (viaNfc) nfc?.nickname else pairAds.values.firstOrNull { remote != null && remote in it.addresses }?.nickname
                beginPairing(result, ps, initiatedByMe = false, via = if (viaNfc) VIA_NFC else VIA_LAN, hint = hint, redial = null)
            }
        }
        return true
    }

    companion object {
        const val VIA_LAN = "lan"
        const val VIA_NFC = "nfc"
        /** 同一位好友两次拨号至少隔这么久（失败时不刷连接）。 */
        const val REDIAL_MS = 10_000L

        private val b64Enc = Base64.getUrlEncoder().withoutPadding()
        private fun enc(b: ByteArray): String = b64Enc.encodeToString(b)
        private fun b64(text: String?): ByteArray? = text?.let { runCatching { Base64.getUrlDecoder().decode(it) }.getOrNull() }
    }
}
