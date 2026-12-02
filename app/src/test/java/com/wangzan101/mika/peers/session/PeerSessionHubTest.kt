package com.wangzan101.mika.peers.session

import com.wangzan101.mika.core.cap.phone.PHONE
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.session.EndReason
import com.wangzan101.mika.peer.session.SessionDirection
import com.wangzan101.mika.peer.session.SessionState
import com.wangzan101.mika.peer.wire.ChatIn
import com.wangzan101.mika.peer.wire.ChatOut
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.SessionDecision
import com.wangzan101.mika.peer.wire.SessionEnd
import com.wangzan101.mika.peer.wire.SessionLease
import com.wangzan101.mika.peer.wire.SessionRequest
import com.wangzan101.mika.peer.wire.WireJson
import com.wangzan101.mika.peers.store.FilePeerStore
import com.wangzan101.mika.settings.ModelChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PeerSessionHubTest {
    @get:Rule val tmp = TemporaryFolder()

    private val friend = Identity.generate().id
    private var now = 1_000_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private class FakeEnv : PeerSessionHub.Env {
        val sent = mutableListOf<Pair<IdentityId, Envelope>>()
        val started = mutableListOf<Triple<ChannelPeer, String, String>>()
        val stopped = mutableListOf<ChannelPeer>()
        val conversations = mutableListOf<Pair<String, ModelChoice?>>()
        var accepting = true
        var online = true
        var answers = false
        override suspend fun send(friend: IdentityId, e: Envelope): Boolean { sent += friend to e; return online }
        override fun online(friend: IdentityId) = online
        override fun accepting() = accepting
        override fun language() = "zh-CN"
        override fun isolatedWeb() = false
        override fun newConversation(title: String, model: ModelChoice?): String {
            conversations += title to model
            return "conv-${conversations.size}"
        }
        override fun startTask(peer: ChannelPeer, msgId: String, text: String) { started += Triple(peer, msgId, text) }
        override fun stopThread(peer: ChannelPeer) { stopped += peer }
        override suspend fun answer(conversationId: String, askId: String, text: String) = answers
        override fun changed(sessions: List<com.wangzan101.mika.peer.session.PeerSession>) = Unit

        inline fun <reified T> last(type: String, serializer: kotlinx.serialization.KSerializer<T>): T =
            WireJson.body(sent.last { it.second.t == type }.second, serializer)
        fun count(type: String) = sent.count { it.second.t == type }
    }

    private val env = FakeEnv()
    private lateinit var store: FilePeerStore
    private lateinit var hub: PeerSessionHub
    private lateinit var helper: AgentProfile

    private fun setUp() {
        val dir = tmp.newFolder()
        store = FilePeerStore(dir, chiefPersona = { "简介" }, defaultNickname = { "Owner" }, clock = { now })
        helper = AgentProfile(AgentId("helper"), "助手", "帮忙看看", "你是好友的助手", listOf(CapabilityTags.APP_OPERATE, CapabilityTags.WEB_BROWSE), createdAtMillis = 1, updatedAtMillis = 1)
        store.saveAgent(helper)
        store.upsertContact(Contact(identityId = friend, displayName = "Bob", addedAtMillis = 1,
            agents = listOf(AgentRef(AgentId("their"), "他的助手", "简介"))))
        hub = PeerSessionHub(store, dir, env, scope, clock = { now })
    }

    private suspend fun request(sid: String = "s1", agent: String = "helper", text: String = "帮我看下备忘录", model: String = SessionRequest.MODEL_OWNER) =
        hub.onMessage(friend, WireJson.envelope(MessageTypes.SESSION_REQUEST, SessionRequest.serializer(), SessionRequest(sid, agent, text, "en", model)))

    private suspend fun chatIn(msgId: String, text: String, sid: String = "s1", replyToAsk: String? = null) =
        hub.onMessage(friend, WireJson.envelope(MessageTypes.CHAT_IN, ChatIn.serializer(), ChatIn(sid, msgId, text, replyToAsk)))

    @Test
    fun `主人侧：请求待批准，批准后建会话对话、回决定、首条消息开跑，权限按授权现算`() = runBlocking<Unit> {
        setUp()
        request()
        val pending = hub.existing("s1")!!
        assertEquals(SessionState.PENDING_APPROVAL, pending.state)
        assertEquals("帮我看下备忘录", pending.firstMessage)
        assertTrue(env.started.isEmpty())

        assertTrue(hub.approve("s1", GrantLevel.READ, setOf("com.example.notes"), network = false, leaseMs = 60 * 60_000L))
        val active = hub.existing("s1")!!
        assertEquals(SessionState.ACTIVE, active.state)
        assertEquals("conv-1", active.conversationId)
        assertEquals("Bob · 助手", env.conversations.single().first)

        val decision = env.last(MessageTypes.SESSION_DECISION, SessionDecision.serializer())
        assertTrue(decision.approved)
        assertEquals("READ", decision.level)
        assertEquals(listOf("com.example.notes"), decision.apps)
        assertEquals(now + 60 * 60_000L, decision.leaseEndsAt)

        val (peer, _, text) = env.started.single()
        assertEquals(PeerChannel.ID, peer.channelId)
        assertEquals(friend.value, peer.peerId)
        assertEquals("conv-1", peer.threadId)
        assertEquals("帮我看下备忘录", text)

        val ctx = hub.runContext("conv-1")!!
        assertEquals(GrantLevel.READ, ctx.level)
        assertEquals("Bob", ctx.friendName)
        assertEquals("Owner", ctx.ownerName)
        assertEquals("en", ctx.lang)
        assertEquals(setOf("com.example.notes"), ctx.policy.allowedApps)
        assertEquals(setOf(PHONE), ctx.policy.capabilities)   // 没联网 → 没有网页；不能隔离网页配置 → 也不会有
        assertTrue(Verb.Tap in ctx.policy.deniedVerbs)
        assertEquals(GrantLevel.READ, store.activeGrantFor(AgentId("helper"), friend)!!.level)
    }

    @Test
    fun `同一个 agent 一次一件：做着的时候来的排队并告诉排第几，做完放出下一件`() = runBlocking<Unit> {
        setUp()
        request()
        hub.approve("s1", GrantLevel.SCOPED_WRITE, emptySet(), network = false, leaseMs = 3_600_000L)
        chatIn("m2", "第二件")
        chatIn("m3", "第三件")
        assertEquals(1, env.started.size)
        val queued = env.sent.map { it.second }.filter { it.t == MessageTypes.CHAT_OUT }
            .map { WireJson.body(it, ChatOut.serializer()) }.filter { it.kind == ChatOut.KIND_QUEUED }
        assertEquals(listOf(1, 2), queued.map { it.position })

        hub.runEnded("conv-1")
        assertEquals(listOf("帮我看下备忘录", "第二件"), env.started.map { it.third })
        hub.runEnded("conv-1")
        assertEquals("第三件", env.started.last().third)
        // 重复的消息编号不会再排一件
        chatIn("m3", "第三件")
        hub.runEnded("conv-1")
        assertEquals(3, env.started.size)
    }

    @Test
    fun `回答提问：对得上就交给运行，不再排成新任务`() = runBlocking<Unit> {
        setUp()
        request()
        hub.approve("s1", GrantLevel.READ, emptySet(), false, 3_600_000L)
        env.answers = true
        chatIn("m2", "是第二个文件夹", replyToAsk = "ask-1")
        assertEquals(1, env.started.size)
    }

    @Test
    fun `拒绝的几种：agent 不存在、Mika 暂停了、要用发起方的模型`() = runBlocking<Unit> {
        setUp()
        request(sid = "a", agent = "nope")
        assertEquals(SessionDecision.AGENT_NOT_FOUND, env.last(MessageTypes.SESSION_DECISION, SessionDecision.serializer()).reason)
        request(sid = "b", model = SessionRequest.MODEL_CALLER)
        assertEquals(SessionDecision.CALLER_MODEL_NOT_ALLOWED, env.last(MessageTypes.SESSION_DECISION, SessionDecision.serializer()).reason)
        env.accepting = false
        request(sid = "c")
        assertEquals(SessionDecision.PAUSED, env.last(MessageTypes.SESSION_DECISION, SessionDecision.serializer()).reason)
        assertTrue(hub.sessions.value.isEmpty())
    }

    @Test
    fun `主人拒绝：发起方收到 denied；已决定过的请求重发再回一次决定`() = runBlocking<Unit> {
        setUp()
        request()
        hub.deny("s1")
        val d = env.last(MessageTypes.SESSION_DECISION, SessionDecision.serializer())
        assertFalse(d.approved)
        assertEquals(SessionDecision.DENIED, d.reason)
        request()
        assertEquals(2, env.count(MessageTypes.SESSION_DECISION))
    }

    @Test
    fun `撤销授权：会话立即结束，正在做的停掉，此后拿不到运行上下文`() = runBlocking<Unit> {
        setUp()
        request()
        hub.approve("s1", GrantLevel.READ, emptySet(), false, 3_600_000L)
        chatIn("m2", "第二件")
        store.revokeGrants(now) { it.friendId == friend }
        hub.onGrantsChanged()
        assertEquals(EndReason.GRANT_REVOKED, hub.existing("s1")!!.endReason)
        assertEquals("conv-1", env.stopped.single().threadId)
        assertEquals(EndReason.GRANT_REVOKED.wire, env.last(MessageTypes.SESSION_END, SessionEnd.serializer()).reason)
        assertNull(hub.runContext("conv-1"))
        // 结束后再来的消息：再告诉一次会话已结束，不排任务
        chatIn("m3", "还在吗")
        assertEquals(2, env.count(MessageTypes.SESSION_END))
        assertEquals(1, env.started.size)
    }

    @Test
    fun `租约：快到期提醒一次，到期结束；空闲太久也结束`() = runBlocking<Unit> {
        setUp()
        request()
        hub.approve("s1", GrantLevel.READ, emptySet(), false, 30 * 60_000L)
        // 首条任务一直在做：不算空闲（空闲超时另测）
        now += 26 * 60_000L
        hub.tick()
        assertTrue(env.last(MessageTypes.SESSION_LEASE, SessionLease.serializer()).warning)
        hub.tick()
        assertEquals(1, env.count(MessageTypes.SESSION_LEASE))
        // 延长后不立刻到期
        assertTrue(hub.extend("s1", 30 * 60_000L))
        now += 10 * 60_000L
        hub.tick()
        assertEquals(SessionState.ACTIVE, hub.existing("s1")!!.state)
        now += 60 * 60_000L
        hub.tick()
        assertEquals(EndReason.LEASE_EXPIRED, hub.existing("s1")!!.endReason)

        request(sid = "s2")
        hub.approve("s2", GrantLevel.READ, emptySet(), false, 4 * 3_600_000L)
        hub.runEnded("conv-2")
        now += PeerSessionHub.IDLE_MS + 1
        hub.tick()
        assertEquals(EndReason.IDLE_TIMEOUT, hub.existing("s2")!!.endReason)
    }

    @Test
    fun `等批准太久：过期并告诉发起方`() = runBlocking<Unit> {
        setUp()
        request()
        now += PeerSessionHub.PENDING_MS + 1
        hub.tick()
        assertEquals(EndReason.EXPIRED, hub.existing("s1")!!.endReason)
        assertFalse(env.last(MessageTypes.SESSION_DECISION, SessionDecision.serializer()).approved)
    }

    @Test
    fun `交给好友的内容：结果与提问照发，付款确认和接管不外发`() = runBlocking<Unit> {
        setUp()
        request()
        hub.approve("s1", GrantLevel.READ, emptySet(), false, 3_600_000L)
        val peer = ChannelPeer(PeerChannel.ID, friend.value, "conv-1")
        assertEquals(SendOutcome.Delivered, hub.deliver(peer, Delivery.Result("r1", "conv-1", "找到了三条\n\n备忘录")))
        val out = env.last(MessageTypes.CHAT_OUT, ChatOut.serializer())
        assertEquals(ChatOut.KIND_RESULT, out.kind)
        assertEquals("找到了三条\n\n备忘录", out.text)
        assertEquals(SendOutcome.Delivered, hub.deliver(peer, Delivery.Ask("q1", "conv-1", "ask-1", Delivery.Ask.Kind.Input, "哪一个？")))
        assertEquals(SendOutcome.Failed, hub.deliver(peer, Delivery.Ask("q2", "conv-1", "ask-2", Delivery.Ask.Kind.Confirm, "付款吗")))
        assertEquals(SendOutcome.Failed, hub.deliver(peer, Delivery.Ask("q3", "conv-1", "ask-3", Delivery.Ask.Kind.Takeover, "接手")))
        assertEquals(SendOutcome.Failed, hub.deliver(ChannelPeer(PeerChannel.ID, friend.value, "other"), Delivery.Notice("n", "other", "x")))
    }

    @Test
    fun `发起方：发起、被批准、收结果（重发去重）、接着说、对方结束`() = runBlocking<Unit> {
        setUp()
        val r = hub.startOutgoing(friend, "their", "他的助手", "帮我订个会议室") as PeerSessionHub.StartResult.Started
        val req = env.last(MessageTypes.SESSION_REQUEST, SessionRequest.serializer())
        assertEquals(r.sid, req.sid)
        assertEquals("their", req.agentId)
        assertEquals("zh-CN", req.lang)
        assertEquals(SessionDirection.OUTGOING, hub.existing(r.sid)!!.direction)

        hub.onMessage(friend, WireJson.envelope(MessageTypes.SESSION_DECISION, SessionDecision.serializer(),
            SessionDecision(r.sid, true, level = "SCOPED_WRITE", apps = listOf("a"), leaseEndsAt = now + 3_600_000L)))
        assertEquals(SessionState.ACTIVE, hub.existing(r.sid)!!.state)
        assertEquals("SCOPED_WRITE", hub.existing(r.sid)!!.level)

        val result = WireJson.envelope(MessageTypes.CHAT_OUT, ChatOut.serializer(), ChatOut(r.sid, "result:1", ChatOut.KIND_RESULT, "订好了"))
        hub.onMessage(friend, result)
        hub.onMessage(friend, result)
        val outs = hub.chats.entries(r.sid).value.filterIsInstance<PeerChatStore.Entry.Out>()
        assertEquals(listOf("订好了"), outs.map { it.text })

        assertTrue(hub.say(r.sid, "再订一个下午的"))
        assertEquals("再订一个下午的", env.last(MessageTypes.CHAT_IN, ChatIn.serializer()).text)

        hub.onMessage(friend, WireJson.envelope(MessageTypes.SESSION_END, SessionEnd.serializer(), SessionEnd(r.sid, EndReason.LEASE_EXPIRED.wire)))
        assertEquals(EndReason.LEASE_EXPIRED, hub.existing(r.sid)!!.endReason)
        assertFalse(hub.say(r.sid, "还在吗"))
    }

    @Test
    fun `发起方：对方不在线就不发起；陌生人发来的决定不认`() = runBlocking<Unit> {
        setUp()
        env.online = false
        assertEquals(PeerSessionHub.StartResult.Offline, hub.startOutgoing(friend, "their", "他的助手", "在吗"))
        env.online = true
        val r = hub.startOutgoing(friend, "their", "他的助手", "在吗") as PeerSessionHub.StartResult.Started
        val stranger = Identity.generate().id
        hub.onMessage(stranger, WireJson.envelope(MessageTypes.SESSION_DECISION, SessionDecision.serializer(), SessionDecision(r.sid, true)))
        assertEquals(SessionState.PENDING_APPROVAL, hub.existing(r.sid)!!.state)
        assertNotNull(hub.existing(r.sid))
    }

    @Test
    fun `删好友：两个方向的会话都结束，不再发消息`() = runBlocking<Unit> {
        setUp()
        request()
        hub.approve("s1", GrantLevel.READ, emptySet(), false, 3_600_000L)
        hub.onUnfriend(friend)
        assertEquals(EndReason.UNFRIENDED, hub.existing("s1")!!.endReason)
        // 链路随即断开：不再发会话结束、移出队列之类的消息
        assertEquals(0, env.count(MessageTypes.SESSION_END))
        assertTrue(env.sent.none { it.second.t == MessageTypes.CHAT_OUT && WireJson.body(it.second, ChatOut.serializer()).kind == ChatOut.KIND_REMOVED })
        assertEquals("conv-1", env.stopped.single().threadId)
    }
}
