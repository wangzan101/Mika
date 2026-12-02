package com.wangzan101.mika.peers.session

import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.GrantScope
import com.wangzan101.mika.peer.grant.PeerAccessResolver
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.session.AgentTaskQueue
import com.wangzan101.mika.peer.session.EndReason
import com.wangzan101.mika.peer.session.PeerSession
import com.wangzan101.mika.peer.session.SessionDirection
import com.wangzan101.mika.peer.session.SessionState
import com.wangzan101.mika.peer.wire.AgentStatusBody
import com.wangzan101.mika.peer.wire.ChatIn
import com.wangzan101.mika.peer.wire.ChatOut
import com.wangzan101.mika.peer.wire.ChatStop
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.RunStep
import com.wangzan101.mika.peer.wire.RunStream
import com.wangzan101.mika.peer.wire.SessionDecision
import com.wangzan101.mika.peer.wire.SessionEnd
import com.wangzan101.mika.peer.wire.SessionLease
import com.wangzan101.mika.peer.wire.SessionRequest
import com.wangzan101.mika.peer.wire.WireException
import com.wangzan101.mika.peer.wire.Nack
import com.wangzan101.mika.peer.wire.WireJson
import com.wangzan101.mika.peers.PeerText
import com.wangzan101.mika.peers.run.PeerRunPolicy
import com.wangzan101.mika.peers.store.FilePeerStore
import com.wangzan101.mika.peers.toChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 会话中心，两个方向都在这里：
 * - **主人**（INCOMING，agent 在本机执行）：受理请求 → 主人在确认页批准（定等级、App、联网与租约）→ 新建会话对话 →
 *   每条消息成为该 agent 队列里的一件任务（[AgentTaskQueue]：每个 agent 一次一件），轮到时交给任务服务；
 *   租约到期、空闲超时、撤销授权、删好友、暂停都立即结束。[runContext] 给运行装配现算权限。
 * - **发起方**（OUTGOING）：发起、收结果与提问、看过程、接着说、停止、结束；记录存在 [chats]。
 *
 * 不碰安卓 API：收发、建对话、起任务、通知都经 [Env]，JVM 单测里换成假的。
 */
class PeerSessionHub(
    private val store: FilePeerStore,
    private val dir: File,
    private val env: Env,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Env {
        /** 发给好友（链路在才发得出）；发不出返回 false。 */
        suspend fun send(friend: IdentityId, e: Envelope): Boolean
        fun online(friend: IdentityId): Boolean
        /** Mika 暂停了 / 好友功能关了：不受理新请求。 */
        fun accepting(): Boolean
        /** 本机界面语言（发起时告诉对方，运行按它回复）。 */
        fun language(): String
        /** 能不能给好友运行一套独立的网页配置（不带主人的登录）。 */
        fun isolatedWeb(): Boolean
        /** 新建会话对话：标题、模型覆盖（null = 跟随 App）；返回对话编号。 */
        fun newConversation(title: String, model: ModelChoice?): String
        /** 交给任务服务（来源记成好友，会话核对在运行开局时做）。 */
        fun startTask(peer: ChannelPeer, msgId: String, text: String)
        /** 停掉这个会话对话里正在跑和排着的任务。 */
        fun stopThread(peer: ChannelPeer)
        /** 回答这个对话里正在等的提问；对得上返回 true。 */
        suspend fun answer(conversationId: String, askId: String, text: String): Boolean
        /** 会话列表变了：更新「有人在用」的常驻通知、确认通知等。 */
        fun changed(sessions: List<PeerSession>)
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val sessionsFile = File(dir, "sessions-v1.json")
    private val queueFile = File(dir, "queue-v1.json")
    private val sessionSerializer = ListSerializer(PeerSession.serializer())
    private val taskSerializer = ListSerializer(AgentTaskQueue.Task.serializer())

    private val _sessions = MutableStateFlow(readSessions())
    val sessions: StateFlow<List<PeerSession>> = _sessions.asStateFlow()

    val chats = PeerChatStore(File(dir, "chats"))

    private val queue = AgentTaskQueue()

    /** 会话对话 → 正在跑的那件任务。 */
    private val running = ConcurrentHashMap<String, String>()

    /** 发起方：会话的实时过程（步骤与流式文字，只在内存里）。 */
    private val live = ConcurrentHashMap<String, MutableStateFlow<PeerLive>>()

    /** 发起方：好友的各 agent 忙不忙（来自对方推送）。 */
    private val _agentStatus = MutableStateFlow<Map<Pair<IdentityId, String>, AgentStatusBody>>(emptyMap())
    val agentStatus: StateFlow<Map<Pair<IdentityId, String>, AgentStatusBody>> = _agentStatus.asStateFlow()

    /** 进程起来时：队列从文件恢复（重启前在跑的算中断），各会话按截止时间续算；之后每 30 秒查一次租约与超时。 */
    fun start() {
        val saved = runCatching {
            queueFile.takeIf { it.isFile }?.let { json.decodeFromString(taskSerializer, it.readText()) }
        }.getOrNull().orEmpty()
        apply(queue.restore(saved))
        scope.launch {
            while (isActive) {
                delay(TICK_MS)
                runCatching { tick() }
            }
        }
    }

    // ================= 收到的消息（PeerNode 在链路上收到会话类消息时调） =================

    /** 只处理会话类消息；返回 false 表示不是这里的。 */
    suspend fun onMessage(friend: IdentityId, e: Envelope): Boolean {
        when (e.t) {
            MessageTypes.SESSION_REQUEST -> onRequest(friend, WireJson.body(e, SessionRequest.serializer()))
            MessageTypes.SESSION_DECISION -> onDecision(friend, WireJson.body(e, SessionDecision.serializer()))
            MessageTypes.SESSION_END -> onEnd(friend, WireJson.body(e, SessionEnd.serializer()))
            MessageTypes.SESSION_LEASE -> onLease(friend, WireJson.body(e, SessionLease.serializer()))
            MessageTypes.CHAT_IN -> onChatIn(friend, WireJson.body(e, ChatIn.serializer()))
            MessageTypes.CHAT_OUT -> onChatOut(friend, WireJson.body(e, ChatOut.serializer()))
            MessageTypes.CHAT_STOP -> onChatStop(friend, WireJson.body(e, ChatStop.serializer()))
            MessageTypes.RUN_STEP -> onRunStep(friend, WireJson.body(e, RunStep.serializer()))
            MessageTypes.RUN_STREAM -> onRunStream(friend, WireJson.body(e, RunStream.serializer()))
            MessageTypes.AGENT_STATUS -> onAgentStatus(friend, WireJson.body(e, AgentStatusBody.serializer()))
            else -> return false
        }
        return true
    }

    // ================= 主人侧 =================

    private suspend fun onRequest(friend: IdentityId, req: SessionRequest) {
        if (req.sid.isBlank() || req.sid.length > 80) throw WireException(Nack.BAD_REQUEST)
        existing(req.sid)?.let { s ->
            // 对方重发了同一个请求：已经决定过的再回一次决定
            if (s.friendId == friend && s.direction == SessionDirection.INCOMING && s.state != SessionState.PENDING_APPROVAL) sendDecision(s)
            return
        }
        suspend fun refuse(reason: String) {
            send(friend, MessageTypes.SESSION_DECISION, SessionDecision.serializer(), SessionDecision(req.sid, false, reason))
        }
        if (store.contactById(friend) == null) return
        if (!env.accepting()) {
            refuse(SessionDecision.PAUSED)
            return
        }
        val agent = store.agentById(AgentId(req.agentId)) ?: run {
            refuse(SessionDecision.AGENT_NOT_FOUND)
            return
        }
        // 用发起方自己的模型（中转）在 P3；在那之前一律按「不允许」回
        if (req.model != SessionRequest.MODEL_OWNER) {
            refuse(SessionDecision.CALLER_MODEL_NOT_ALLOWED)
            return
        }
        val now = clock()
        val session = PeerSession(
            sid = req.sid, friendId = friend, agentId = agent.agentId, direction = SessionDirection.INCOMING,
            lang = req.lang.take(16), state = SessionState.PENDING_APPROVAL,
            firstMessage = PeerText.clean(req.text, PeerText.MAX_MESSAGE), requestedAt = now, agentName = agent.displayName,
        )
        // 同一位好友对同一个 agent 只留一个没结束的会话：新请求替掉还在等确认的旧请求，已在进行的照旧
        sessionsOf(friend).filter { it.direction == SessionDirection.INCOMING && it.agentId == agent.agentId && it.state == SessionState.PENDING_APPROVAL }
            .forEach { end(it.sid, EndReason.EXPIRED) }
        if (sessionsOf(friend).any { it.direction == SessionDirection.INCOMING && it.agentId == agent.agentId && it.active }) {
            refuse(SessionDecision.UNAVAILABLE)
            return
        }
        put(session)
    }

    /**
     * 主人在确认页批准：可以收紧等级、App 与联网（确认页只给当前授权或更窄的选项），选租约时长。
     * 写授权（与现有的不同才换一条，旧条留痕）→ 新建会话对话 → 回决定 → 首条消息进该 agent 的队列。
     */
    suspend fun approve(sid: String, level: GrantLevel, apps: Set<String>?, network: Boolean, leaseMs: Long): Boolean {
        val s = existing(sid)?.takeIf { it.direction == SessionDirection.INCOMING && it.state == SessionState.PENDING_APPROVAL } ?: return false
        val agent = store.agentById(s.agentId) ?: run { end(sid, EndReason.AGENT_DELETED); return false }
        val contact = store.contactById(s.friendId) ?: run { end(sid, EndReason.UNFRIENDED); return false }
        val now = clock()
        val scopeApps = if (level == GrantLevel.FULL) apps else apps.orEmpty()
        val current = store.activeGrantFor(s.agentId, s.friendId)
        val grant = if (current != null && current.level == level && current.scope.apps == scopeApps && current.scope.network == network) current
        else Grant(
            friendId = s.friendId, agentId = s.agentId, level = level,
            scope = (current?.scope ?: GrantScope()).copy(apps = scopeApps, network = network),
            createdAtMillis = now,
        ).also { store.putGrant(it, now) }
        val lease = leaseMs.coerceIn(MIN_LEASE_MS, MAX_LEASE_MS)
        val conversation = env.newConversation("${contact.displayName} · ${agent.displayName}", agent.model.toChoice())
        val active = s.copy(
            state = SessionState.ACTIVE, conversationId = conversation, grantId = grant.grantId, startedAt = now,
            leaseEndsAt = now + lease, lastActivityAt = now, agentName = agent.displayName,
            level = level.name, apps = scopeApps?.sorted(), network = network,
        )
        put(active)
        sendDecision(active)
        submit(active, "first-${active.sid}", active.firstMessage)
        return true
    }

    /** 主人拒绝。 */
    suspend fun deny(sid: String) {
        end(sid, EndReason.DENIED)
    }

    /** 主人延长租约（自开始算最长 24 小时）。 */
    suspend fun extend(sid: String, extraMs: Long): Boolean {
        val s = existing(sid)?.takeIf { it.direction == SessionDirection.INCOMING && it.active } ?: return false
        val start = s.startedAt ?: return false
        val next = minOf((s.leaseEndsAt ?: clock()) + extraMs, start + MAX_LEASE_MS)
        val updated = s.copy(leaseEndsAt = next, leaseWarned = false)
        put(updated)
        send(s.friendId, MessageTypes.SESSION_LEASE, SessionLease.serializer(), SessionLease(sid, next))
        return true
    }

    private suspend fun onChatIn(friend: IdentityId, msg: ChatIn) {
        val s = existing(msg.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.INCOMING } ?: return
        if (!s.active) {
            // 会话已结束而对方没收到：再告诉一次，对方据此收尾
            if (s.ended) send(friend, MessageTypes.SESSION_END, SessionEnd.serializer(), SessionEnd(s.sid, (s.endReason ?: EndReason.OWNER_ENDED).wire))
            return
        }
        put(s.copy(lastActivityAt = clock()))
        val text = PeerText.clean(msg.text, PeerText.MAX_MESSAGE)
        if (text.isBlank()) return
        val conversation = s.conversationId ?: return
        if (msg.replyToAsk != null && env.answer(conversation, msg.replyToAsk!!, text)) return
        submit(s, msg.msgId, text)
    }

    private suspend fun onChatStop(friend: IdentityId, stop: ChatStop) {
        val s = existing(stop.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.INCOMING && it.active } ?: return
        // 只停正在做的这件；排着的照常轮到
        s.conversationId?.let { env.stopThread(peerOf(s, it)) }
    }

    private fun submit(s: PeerSession, msgId: String, text: String) {
        val task = AgentTaskQueue.Task(
            taskId = "${s.sid}:$msgId".take(160), agentId = s.agentId, requester = s.friendId,
            msgId = msgId.take(80), text = text, enqueuedAt = clock(), sid = s.sid,
        )
        apply(queue.submit(task))
    }

    /** 任务服务里这个会话对话的一次运行收尾了（成功、失败、取消都算）：放出这个 agent 的下一件。 */
    fun runEnded(conversationId: String) {
        val taskId = running.remove(conversationId) ?: return
        _sessions.value.firstOrNull { it.conversationId == conversationId }?.let { put(it.copy(lastActivityAt = clock())) }
        apply(queue.finished(taskId))
    }

    /** 运行开局时现算：会话进行中、授权有效、agent 与好友都还在，才给。 */
    fun runContext(conversationId: String): PeerRunContext? {
        val s = _sessions.value.firstOrNull { it.conversationId == conversationId && it.direction == SessionDirection.INCOMING && it.active } ?: return null
        val agent = store.agentById(s.agentId) ?: return null
        val contact = store.contactById(s.friendId) ?: return null
        val grant = store.activeGrantFor(s.agentId, s.friendId) ?: return null
        val access = PeerAccessResolver.resolve(agent, grant) ?: return null
        return PeerRunContext(
            sessionId = s.sid, friendId = s.friendId, friendName = contact.displayName, ownerName = store.profile.value.nickname,
            agentId = agent.agentId, agentName = agent.displayName, isChief = agent.isChief,
            systemPrompt = if (agent.isChief) "" else agent.systemPrompt, lang = s.lang, level = grant.level,
            policy = PeerRunPolicy.of(access, env.isolatedWeb()),
        )
    }

    /** 好友会话对话里的运行要交给好友的内容（结果、提问、进度、通知）：经链路发出。 */
    suspend fun deliver(peer: ChannelPeer, delivery: Delivery): SendOutcome {
        val s = _sessions.value.firstOrNull { it.conversationId == peer.threadId && it.direction == SessionDirection.INCOMING }
            ?: return SendOutcome.Failed
        val body = when (delivery) {
            is Delivery.Result -> ChatOut(s.sid, delivery.id, ChatOut.KIND_RESULT, PeerText.cleanBlock(delivery.text), title = delivery.title)
            is Delivery.Notice -> ChatOut(s.sid, delivery.id, ChatOut.KIND_NOTICE, PeerText.cleanBlock(delivery.text))
            is Delivery.Progress -> ChatOut(s.sid, delivery.id, ChatOut.KIND_PROGRESS, PeerText.cleanBlock(delivery.text))
            // 只外发要好友回答的提问；确认（付款）、接管都只属于主人
            is Delivery.Ask -> if (delivery.kind == Delivery.Ask.Kind.Input) ChatOut(s.sid, delivery.id, ChatOut.KIND_ASK, PeerText.cleanBlock(delivery.text), askId = delivery.askId)
                else return SendOutcome.Failed
            is Delivery.Image -> return SendOutcome.Failed
        }
        return if (send(s.friendId, MessageTypes.CHAT_OUT, ChatOut.serializer(), body)) SendOutcome.Delivered else SendOutcome.Failed
    }

    /** 主人侧：一次好友运行的过程转给发起方（[PeerRunStream] 调）。 */
    fun sendProgress(conversationId: String, e: Envelope) {
        val s = _sessions.value.firstOrNull { it.conversationId == conversationId && it.direction == SessionDirection.INCOMING && it.active } ?: return
        scope.launch { env.send(s.friendId, e) }
    }

    fun sessionIdOf(conversationId: String): String? =
        _sessions.value.firstOrNull { it.conversationId == conversationId && it.direction == SessionDirection.INCOMING }?.sid

    /** 执行队列的结果：开始一件、告诉发起方排第几、被移除、agent 忙闲。 */
    private fun apply(effects: List<AgentTaskQueue.Effect>) {
        for (effect in effects) when (effect) {
            is AgentTaskQueue.Effect.Start -> {
                val s = effect.task.sid?.let(::existing)
                val conversation = s?.conversationId
                if (s == null || !s.active || conversation == null) {
                    // 会话已不在：这件不做，放出下一件
                    scope.launch { apply(queue.finished(effect.task.taskId)) }
                    continue
                }
                running[conversation] = effect.task.taskId
                scope.launch { send(s.friendId, MessageTypes.CHAT_OUT, ChatOut.serializer(), ChatOut(s.sid, "started:${effect.task.taskId}", ChatOut.KIND_STARTED, "")) }
                env.startTask(peerOf(s, conversation), effect.task.msgId, effect.task.text)
            }
            is AgentTaskQueue.Effect.Position -> {
                val s = effect.task.sid?.let(::existing) ?: continue
                scope.launch {
                    send(s.friendId, MessageTypes.CHAT_OUT, ChatOut.serializer(),
                        ChatOut(s.sid, "queued:${effect.task.taskId}:${effect.position}", ChatOut.KIND_QUEUED, "", position = effect.position))
                }
            }
            is AgentTaskQueue.Effect.Removed -> {
                val s = effect.task.sid?.let(::existing) ?: continue
                if (s.active) scope.launch {
                    send(s.friendId, MessageTypes.CHAT_OUT, ChatOut.serializer(),
                        ChatOut(s.sid, "removed:${effect.task.taskId}", ChatOut.KIND_REMOVED, effect.reason))
                }
            }
            is AgentTaskQueue.Effect.AgentStatus -> {
                val body = AgentStatusBody(effect.agentId.value, effect.busy, effect.waiting)
                // 推给对这个 agent 有有效授权、此刻在线的好友
                store.listGrants().filter { it.active && it.agentId == effect.agentId }.map { it.friendId }.distinct()
                    .filter(env::online)
                    .forEach { f -> scope.launch { send(f, MessageTypes.AGENT_STATUS, AgentStatusBody.serializer(), body) } }
            }
        }
        saveQueue()
    }

    // ================= 发起方 =================

    sealed interface StartResult {
        data class Started(val sid: String) : StartResult
        data object Offline : StartResult
        data object Unsupported : StartResult
    }

    /** 发起会话：对方得在线（离线待发留到以后）。 */
    suspend fun startOutgoing(friend: IdentityId, agentId: String, agentName: String, text: String): StartResult {
        if (!env.online(friend)) return StartResult.Offline
        val contact = store.contactById(friend) ?: return StartResult.Offline
        if (contact.agents.none { it.agentId.value == agentId }) return StartResult.Unsupported
        val now = clock()
        val clean = PeerText.clean(text, PeerText.MAX_MESSAGE)
        val s = PeerSession(
            sid = UUID.randomUUID().toString(), friendId = friend, agentId = AgentId(agentId), direction = SessionDirection.OUTGOING,
            lang = env.language(), state = SessionState.PENDING_APPROVAL, firstMessage = clean, requestedAt = now, agentName = agentName,
        )
        put(s)
        chats.append(s.sid, PeerChatStore.Entry.Mine(now, "first-${s.sid}", clean))
        val sent = send(friend, MessageTypes.SESSION_REQUEST, SessionRequest.serializer(), SessionRequest(s.sid, agentId, clean, s.lang))
        if (!sent) {
            put(s.end(EndReason.LINK_LOST, clock()))
            chats.append(s.sid, PeerChatStore.Entry.Status(clock(), STATUS_ENDED, EndReason.LINK_LOST.wire))
            return StartResult.Offline
        }
        return StartResult.Started(s.sid)
    }

    /** 会话里接着说（或回答对方 agent 的提问）。 */
    suspend fun say(sid: String, text: String, replyToAsk: String? = null): Boolean {
        val s = existing(sid)?.takeIf { it.direction == SessionDirection.OUTGOING && it.active } ?: return false
        val clean = PeerText.clean(text, PeerText.MAX_MESSAGE).takeIf { it.isNotBlank() } ?: return false
        val msgId = UUID.randomUUID().toString()
        chats.append(sid, PeerChatStore.Entry.Mine(clock(), msgId, clean))
        val ok = send(s.friendId, MessageTypes.CHAT_IN, ChatIn.serializer(), ChatIn(sid, msgId, clean, replyToAsk))
        if (!ok) chats.append(sid, PeerChatStore.Entry.Status(clock(), STATUS_NOT_SENT))
        return ok
    }

    /** 停掉对方正在做的这件（会话不结束）。 */
    suspend fun stopCurrent(sid: String) {
        val s = existing(sid)?.takeIf { it.direction == SessionDirection.OUTGOING && it.active } ?: return
        send(s.friendId, MessageTypes.CHAT_STOP, ChatStop.serializer(), ChatStop(sid))
    }

    fun live(sid: String): StateFlow<PeerLive> = live.getOrPut(sid) { MutableStateFlow(PeerLive()) }.asStateFlow()

    private fun onDecision(friend: IdentityId, d: SessionDecision) {
        val s = existing(d.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.OUTGOING && it.state == SessionState.PENDING_APPROVAL } ?: return
        val now = clock()
        if (d.approved) {
            put(s.copy(state = SessionState.ACTIVE, startedAt = now, leaseEndsAt = d.leaseEndsAt, level = d.level, apps = d.apps, network = d.network, lastActivityAt = now))
            chats.append(s.sid, PeerChatStore.Entry.Status(now, STATUS_APPROVED, d.level))
        } else {
            val reason = if (d.reason == SessionDecision.DENIED) EndReason.DENIED else EndReason.EXPIRED
            put(s.end(reason, now))
            chats.append(s.sid, PeerChatStore.Entry.Status(now, STATUS_DECLINED, d.reason))
        }
    }

    private fun onChatOut(friend: IdentityId, out: ChatOut) {
        val s = existing(out.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.OUTGOING } ?: return
        val now = clock()
        when (out.kind) {
            ChatOut.KIND_QUEUED -> chats.append(s.sid, PeerChatStore.Entry.Status(now, STATUS_QUEUED, out.position?.toString()))
            ChatOut.KIND_STARTED -> {
                liveFlow(s.sid).value = PeerLive(working = true)
                chats.append(s.sid, PeerChatStore.Entry.Status(now, STATUS_STARTED))
            }
            ChatOut.KIND_REMOVED -> chats.append(s.sid, PeerChatStore.Entry.Status(now, STATUS_REMOVED, out.text.take(40)))
            else -> {
                if (out.kind == ChatOut.KIND_RESULT) liveFlow(s.sid).value = PeerLive()
                chats.append(s.sid, PeerChatStore.Entry.Out(now, out.deliveryId.take(160), out.kind.take(16),
                    PeerText.cleanBlock(out.text), out.title?.let { PeerText.clean(it, PeerText.MAX_NAME) }, out.askId?.take(80)))
            }
        }
        put(s.copy(lastActivityAt = now))
    }

    private fun onRunStep(friend: IdentityId, step: RunStep) {
        val s = existing(step.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.OUTGOING && it.active } ?: return
        val f = liveFlow(s.sid)
        val line = PeerLive.Step(step.step, PeerText.clean(step.label, 80), step.target?.let { PeerText.clean(it, 120) }, step.ok)
        f.value = f.value.copy(working = true, steps = (f.value.steps.filterNot { it.step == step.step } + line).takeLast(PeerLive.MAX_STEPS))
    }

    private fun onRunStream(friend: IdentityId, stream: RunStream) {
        val s = existing(stream.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.OUTGOING && it.active } ?: return
        val f = liveFlow(s.sid)
        f.value = f.value.copy(working = true, intent = stream.intent?.let { PeerText.clean(it, 200) },
            preview = stream.preview?.let { PeerText.cleanBlock(it).takeLast(PeerLive.MAX_PREVIEW) })
    }

    private fun onAgentStatus(friend: IdentityId, body: AgentStatusBody) {
        _agentStatus.value = _agentStatus.value + ((friend to body.agentId) to body)
    }

    private fun onLease(friend: IdentityId, lease: SessionLease) {
        val s = existing(lease.sid)?.takeIf { it.friendId == friend && it.direction == SessionDirection.OUTGOING && it.active } ?: return
        put(s.copy(leaseEndsAt = lease.endsAt))
        chats.append(s.sid, PeerChatStore.Entry.Status(clock(), if (lease.warning) STATUS_LEASE_WARNING else STATUS_LEASE_EXTENDED, lease.endsAt.toString()))
    }

    private suspend fun onEnd(friend: IdentityId, end: SessionEnd) {
        val s = existing(end.sid)?.takeIf { it.friendId == friend } ?: return
        if (s.ended) return
        when (s.direction) {
            // 发起方说不用了：停掉、移出队列，不再回 session.end
            SessionDirection.INCOMING -> end(s.sid, EndReason.CALLER_ENDED, tell = false)
            SessionDirection.OUTGOING -> {
                val reason = EndReason.fromWire(end.reason)
                put(s.end(reason, clock()))
                liveFlow(s.sid).value = PeerLive()
                chats.append(s.sid, PeerChatStore.Entry.Status(clock(), STATUS_ENDED, reason.wire))
            }
        }
    }

    // ================= 结束与计时 =================

    /** 结束一个会话（两个方向通用）：只做一次。主人侧移出排队、停掉在跑的；[tell] 时告诉对方。 */
    suspend fun end(sid: String, reason: EndReason, tell: Boolean = true) {
        val s = existing(sid) ?: return
        if (s.ended) return
        val now = clock()
        put(s.end(reason, now))
        when (s.direction) {
            SessionDirection.INCOMING -> {
                apply(queue.removeWhere(reason.wire) { it.sid == sid })
                s.conversationId?.let { c -> if (running.containsKey(c)) env.stopThread(peerOf(s, c)) }
                if (tell) {
                    if (s.state == SessionState.PENDING_APPROVAL) {
                        val r = if (reason == EndReason.DENIED) SessionDecision.DENIED else reason.wire
                        send(s.friendId, MessageTypes.SESSION_DECISION, SessionDecision.serializer(), SessionDecision(sid, false, r))
                    } else {
                        send(s.friendId, MessageTypes.SESSION_END, SessionEnd.serializer(), SessionEnd(sid, reason.wire))
                    }
                }
            }
            SessionDirection.OUTGOING -> {
                liveFlow(sid).value = PeerLive()
                chats.append(sid, PeerChatStore.Entry.Status(now, STATUS_ENDED, reason.wire))
                if (tell) send(s.friendId, MessageTypes.SESSION_END, SessionEnd.serializer(), SessionEnd(sid, reason.wire))
            }
        }
    }

    /** 删好友：两个方向的会话都结束（不再发消息：链路随即断开）。 */
    suspend fun onUnfriend(friend: IdentityId) {
        sessionsOf(friend).filter { !it.ended }.forEach { end(it.sid, EndReason.UNFRIENDED, tell = false) }
    }

    /** 暂停 Mika / 关掉好友功能：主人侧的会话全部结束。 */
    suspend fun endAllIncoming(reason: EndReason) {
        _sessions.value.filter { it.direction == SessionDirection.INCOMING && !it.ended }.forEach { end(it.sid, reason) }
    }

    /** 授权被撤销或收紧后：用到它的会话立即结束（好友重新发起即按新授权）。 */
    suspend fun onGrantsChanged() {
        for (s in _sessions.value.filter { it.direction == SessionDirection.INCOMING && it.active }) {
            val grant = store.activeGrantFor(s.agentId, s.friendId)
            if (grant == null || grant.grantId != s.grantId) end(s.sid, EndReason.GRANT_REVOKED)
        }
    }

    internal suspend fun tick() {
        val now = clock()
        for (s in _sessions.value.filter { !it.ended }) {
            when {
                s.direction == SessionDirection.OUTGOING -> {
                    // 发起方：等确认太久就当作没有回音
                    if (s.state == SessionState.PENDING_APPROVAL && now - s.requestedAt > PENDING_MS + 60_000) {
                        put(s.end(EndReason.EXPIRED, now))
                        chats.append(s.sid, PeerChatStore.Entry.Status(now, STATUS_ENDED, EndReason.EXPIRED.wire))
                    }
                }
                s.state == SessionState.PENDING_APPROVAL -> if (now - s.requestedAt > PENDING_MS) end(s.sid, EndReason.EXPIRED)
                store.contactById(s.friendId) == null -> end(s.sid, EndReason.UNFRIENDED, tell = false)
                store.agentById(s.agentId) == null -> end(s.sid, EndReason.AGENT_DELETED)
                store.activeGrantFor(s.agentId, s.friendId)?.grantId != s.grantId -> end(s.sid, EndReason.GRANT_REVOKED)
                now >= (s.leaseEndsAt ?: Long.MAX_VALUE) -> end(s.sid, EndReason.LEASE_EXPIRED)
                !s.leaseWarned && (s.leaseEndsAt ?: Long.MAX_VALUE) - now <= LEASE_WARNING_MS -> {
                    put(s.copy(leaseWarned = true))
                    send(s.friendId, MessageTypes.SESSION_LEASE, SessionLease.serializer(), SessionLease(s.sid, s.leaseEndsAt!!, warning = true))
                }
                idle(s, now) -> end(s.sid, EndReason.IDLE_TIMEOUT)
            }
        }
    }

    private fun idle(s: PeerSession, now: Long): Boolean {
        val c = s.conversationId ?: return false
        if (running.containsKey(c) || queue.snapshot().any { it.sid == s.sid }) return false
        return now - (s.lastActivityAt ?: s.startedAt ?: now) > IDLE_MS
    }

    // ================= 存取 =================

    fun existing(sid: String): PeerSession? = _sessions.value.firstOrNull { it.sid == sid }

    fun sessionsOf(friend: IdentityId): List<PeerSession> = _sessions.value.filter { it.friendId == friend }

    private fun liveFlow(sid: String): MutableStateFlow<PeerLive> = live.getOrPut(sid) { MutableStateFlow(PeerLive()) }

    @Synchronized
    private fun put(s: PeerSession) {
        val others = _sessions.value.filterNot { it.sid == s.sid }
        // 结束了的只留最近的若干条
        val ended = (others + s).filter { it.ended }.sortedByDescending { it.endedAt ?: 0 }.drop(MAX_ENDED).map { it.sid }.toSet()
        val next = (others + s).filterNot { it.sid in ended }
        dir.mkdirs()
        runCatching { AtomicFiles.write(sessionsFile, json.encodeToString(sessionSerializer, next), durable = true) }
        _sessions.value = next
        env.changed(next)
    }

    private fun readSessions(): List<PeerSession> = runCatching {
        sessionsFile.takeIf { it.isFile }?.let { json.decodeFromString(sessionSerializer, it.readText()) }
    }.getOrNull().orEmpty()

    @Synchronized
    private fun saveQueue() {
        dir.mkdirs()
        runCatching { AtomicFiles.write(queueFile, json.encodeToString(taskSerializer, queue.snapshot()), durable = true) }
    }

    private fun peerOf(s: PeerSession, conversation: String) = ChannelPeer(PeerChannel.ID, s.friendId.value, conversation)

    private suspend fun sendDecision(s: PeerSession) {
        val d = if (s.active) SessionDecision(s.sid, true, level = s.level, apps = s.apps, network = s.network, leaseEndsAt = s.leaseEndsAt)
        else SessionDecision(s.sid, false, if (s.endReason == EndReason.DENIED) SessionDecision.DENIED else s.endReason?.wire)
        send(s.friendId, MessageTypes.SESSION_DECISION, SessionDecision.serializer(), d)
    }

    private suspend fun <T> send(friend: IdentityId, type: String, serializer: kotlinx.serialization.KSerializer<T>, body: T): Boolean =
        runCatching { env.send(friend, WireJson.envelope(type, serializer, body)) }.getOrDefault(false)

    companion object {
        const val TICK_MS = 30_000L
        const val PENDING_MS = 30 * 60_000L
        const val IDLE_MS = 15 * 60_000L
        const val LEASE_WARNING_MS = 5 * 60_000L
        const val MIN_LEASE_MS = 10 * 60_000L
        const val MAX_LEASE_MS = 24 * 60 * 60_000L
        const val DEFAULT_LEASE_MS = 2 * 60 * 60_000L
        const val MAX_ENDED = 50

        const val STATUS_APPROVED = "approved"
        const val STATUS_DECLINED = "declined"
        const val STATUS_QUEUED = "queued"
        const val STATUS_STARTED = "started"
        const val STATUS_REMOVED = "removed"
        const val STATUS_ENDED = "ended"
        const val STATUS_LEASE_WARNING = "lease_warning"
        const val STATUS_LEASE_EXTENDED = "lease_extended"
        const val STATUS_NOT_SENT = "not_sent"
    }
}

/** 发起方看到的实时过程：在做吗、最近几步、这一步的用意、流出的文字。 */
data class PeerLive(
    val working: Boolean = false,
    val steps: List<Step> = emptyList(),
    val intent: String? = null,
    val preview: String? = null,
) {
    data class Step(val step: Int, val label: String, val target: String?, val ok: Boolean)

    companion object {
        const val MAX_STEPS = 30
        const val MAX_PREVIEW = 4_000
    }
}
