package com.wangzan101.mika.peer.wire

import kotlinx.serialization.Serializable

/**
 * 消息类型目录（设计见 implementation.md §4.2）。P1 用到的是链路维护与配对的几种；
 * 会话、中转、群聊的类型在对应阶段加正文定义。
 */
object MessageTypes {
    const val PING = "ping"
    const val PONG = "pong"
    const val ACK = "ack"
    const val NACK = "nack"
    const val BYE = "bye"
    const val CARD_GET = "card.get"
    const val CARD = "card"
    const val PAIR_CONFIRM = "pair.confirm"

    // ---- 会话（P2）----
    /** 发起方 → 主人：请用某个 agent，附首条消息。 */
    const val SESSION_REQUEST = "session.request"
    /** 主人 → 发起方：批准（带等级、范围、租约截止）或拒绝（带原因）。 */
    const val SESSION_DECISION = "session.decision"
    /** 任一方 → 对方：会话结束（带原因）。 */
    const val SESSION_END = "session.end"
    /** 主人 → 发起方：租约截止时间变了（延长），或快到期了。 */
    const val SESSION_LEASE = "session.lease"
    /** 发起方 → 主人：会话里的一条消息（成为 agent 的下一件任务，或回答它的提问）。 */
    const val CHAT_IN = "chat.in"
    /** 主人 → 发起方：结果、提问、进度、通知、排队位置。 */
    const val CHAT_OUT = "chat.out"
    /** 发起方 → 主人：停掉正在做的这件（会话不结束）。 */
    const val CHAT_STOP = "chat.stop"
    /** 主人 → 发起方：运行的一步（不要 ack，丢了无妨）。 */
    const val RUN_STEP = "run.step"
    /** 主人 → 发起方：用意 / 进度说明与流出的文字（节流，不要 ack）。 */
    const val RUN_STREAM = "run.stream"
    /** 主人 → 有授权的好友：某个 agent 空闲 / 繁忙、排队几件（不要 ack）。 */
    const val AGENT_STATUS = "agent.status"

    /** 收方处理完要回 ack 的类型（会话与群消息在 P2、P4 加入）。 */
    private val ACKED = setOf(PAIR_CONFIRM, CARD, CHAT_STOP)
    private val ACKED_PREFIXES = listOf("session.", "chat.in", "chat.out", "group.msg")

    fun needsAck(t: String): Boolean = t in ACKED || ACKED_PREFIXES.any { t.startsWith(it) }
}

/** `nack` 的正文。 */
@Serializable
data class Nack(val code: String) {
    companion object {
        const val UNSUPPORTED = "unsupported"
        const val BAD_ENVELOPE = "bad_envelope"
        const val BAD_REQUEST = "bad_request"
        const val INTERNAL = "internal"
    }
}

/** `bye`：主动断开前说一声（删好友、退出）。 */
@Serializable
data class Bye(val reason: String) {
    companion object {
        const val UNFRIEND = "unfriend"
        const val QUIT = "quit"
        const val DUPLICATE = "duplicate"
    }
}

/** `pair.confirm`：本方用户对安全码点了「一致」（true）或「不一致」（false）。 */
@Serializable
data class PairConfirm(val ok: Boolean)

/**
 * `card`：名片。只含公开内容——昵称、各 agent 的名字 / 人格简介 / 能力标签、在线标签密钥、功能声明；
 * `yourGrants` 是「你在我这里的授权」副本（P2 起填写，仅供展示）。
 */
@Serializable
data class Card(
    val name: String,
    val agents: List<CardAgent> = emptyList(),
    /** 在线标签密钥（32 字节，base64url）：好友据此认出本机的匿名广播。 */
    val presenceKey: String,
    /** 支持的功能，如 `session/1`；发送方只发对方声明支持的类型。 */
    val features: List<String> = emptyList(),
    val yourGrants: List<GrantView> = emptyList(),
)

@Serializable
data class CardAgent(val id: String, val name: String, val persona: String, val caps: List<String> = emptyList())

/** 名片里「你在我这里的授权」的一条（P2）。 */
@Serializable
data class GrantView(
    val agentId: String,
    val level: String,
    val apps: List<String>? = null,
    val network: Boolean = false,
    val callerModel: Boolean = false,
)

/** `session.request`：发起方请用主人的某个 agent。文字一律当纯文本，收方清洗后再用。 */
@Serializable
data class SessionRequest(
    val sid: String,
    val agentId: String,
    val text: String,
    /** 发起方的界面语言：主人那边运行时按它回复。 */
    val lang: String,
    /** [MODEL_OWNER]：用主人的模型；[MODEL_CALLER]：用发起方自己的模型（中转，P3，需主人在授权里打开）。 */
    val model: String = MODEL_OWNER,
) {
    companion object {
        const val MODEL_OWNER = "owner"
        const val MODEL_CALLER = "caller"
    }
}

/** `session.decision`：批准时带主人定下的等级、App 范围、联网与租约截止；拒绝时带 [reason]。 */
@Serializable
data class SessionDecision(
    val sid: String,
    val approved: Boolean,
    val reason: String? = null,
    val level: String? = null,
    val apps: List<String>? = null,
    val network: Boolean = false,
    val leaseEndsAt: Long? = null,
) {
    companion object {
        const val DENIED = "denied"
        const val AGENT_NOT_FOUND = "agent_not_found"
        const val NO_GRANT = "no_grant"
        const val CALLER_MODEL_NOT_ALLOWED = "caller_model_not_allowed"
        const val PAUSED = "paused"
        const val UNAVAILABLE = "unavailable"
    }
}

/** `session.end`：[reason] 取 `EndReason` 的线上名字（小写）。 */
@Serializable
data class SessionEnd(val sid: String, val reason: String)

/** `session.lease`：租约截止时间（延长后的），[warning] 为 true 时是「快到期了」的提醒。 */
@Serializable
data class SessionLease(val sid: String, val endsAt: Long, val warning: Boolean = false)

/** `chat.in`：发起方在会话里说的一句；[replyToAsk] 不为空时是回答 agent 的那次提问。 */
@Serializable
data class ChatIn(val sid: String, val msgId: String, val text: String, val replyToAsk: String? = null)

/** `chat.out`：主人那边交给发起方的内容；[deliveryId] 去重（重发安全）。 */
@Serializable
data class ChatOut(
    val sid: String,
    val deliveryId: String,
    val kind: String,
    val text: String,
    val title: String? = null,
    val askId: String? = null,
    /** [KIND_QUEUED] 时的排位（1 = 下一个）。 */
    val position: Int? = null,
) {
    companion object {
        const val KIND_RESULT = "result"
        const val KIND_ASK = "ask"
        const val KIND_PROGRESS = "progress"
        const val KIND_NOTICE = "notice"
        const val KIND_QUEUED = "queued"
        /** 这件被移出队列（[text] 是原因编码，收方按自己的语言显示）。 */
        const val KIND_REMOVED = "removed"
        /** 收到了，开始做（[text] 为空）。 */
        const val KIND_STARTED = "started"
    }
}

/** `chat.stop`：停掉会话里正在做的这件。 */
@Serializable
data class ChatStop(val sid: String)

/** `run.step`：运行实际做的一步（标签、目标、页面标题都已清洗；不含截图与原始结果）。 */
@Serializable
data class RunStep(
    val sid: String,
    val taskId: String,
    val step: Int,
    val label: String,
    val target: String? = null,
    val title: String? = null,
    val ok: Boolean = true,
)

/** `run.stream`：这一步的用意 / 进度说明与模型流出的可见文字（节流后只发变化）。 */
@Serializable
data class RunStream(
    val sid: String,
    val taskId: String,
    val step: Int,
    val intent: String? = null,
    val preview: String? = null,
)

/** `agent.status`：某个 agent 是否在忙、排着几件。 */
@Serializable
data class AgentStatusBody(val agentId: String, val busy: Boolean, val waiting: Int)

/** 本版本支持的功能声明。 */
object Features {
    const val PAIR_V1 = "pair/1"
    /** 会话（用好友的 agent 办事）：session.*、chat.*、run.*、agent.status。 */
    const val SESSION_V1 = "session/1"
    val CURRENT: List<String> = listOf(PAIR_V1, SESSION_V1)
}
