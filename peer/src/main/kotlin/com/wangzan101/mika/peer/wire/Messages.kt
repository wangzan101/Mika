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

    /** 收方处理完要回 ack 的类型（会话与群消息在 P2、P4 加入）。 */
    private val ACKED = setOf(PAIR_CONFIRM, CARD)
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

/** 本版本支持的功能声明。 */
object Features {
    const val PAIR_V1 = "pair/1"
    val CURRENT: List<String> = listOf(PAIR_V1)
}
