package com.wangzan101.mika.peer.session

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import kotlinx.serialization.Serializable

/** 本机是这次会话的主人（agent 在本机执行），还是发起方（用好友的 agent）。 */
@Serializable
enum class SessionDirection { INCOMING, OUTGOING }

@Serializable
enum class SessionState { PENDING_APPROVAL, ACTIVE, ENDED }

/** 会话为什么结束。线上用小写名字（[wire]）。 */
@Serializable
enum class EndReason {
    CALLER_ENDED, OWNER_ENDED, LEASE_EXPIRED, IDLE_TIMEOUT, GRANT_REVOKED, UNFRIENDED, AGENT_DELETED,
    OWNER_PAUSED, LINK_LOST, DENIED, EXPIRED;

    val wire: String get() = name.lowercase()

    companion object {
        /** 认不出的原因（新版本加的）按「主人结束」显示。 */
        fun fromWire(s: String?): EndReason = entries.firstOrNull { it.wire == s } ?: OWNER_ENDED
    }
}

/**
 * 一次会话：一位好友用主人的一个 agent，主人批准后在租约内多轮对话，不再逐条确认。
 * 两边各存一份元数据（不存聊天正文：主人那边的正文在会话对话里，发起方的在聊天记录里）。
 */
@Serializable
data class PeerSession(
    val sid: String,
    val friendId: IdentityId,
    val agentId: AgentId,
    val direction: SessionDirection,
    /** 发起方的界面语言：运行按它回复。 */
    val lang: String,
    val state: SessionState,
    /** 请求时的首条消息（主人在确认页上看；批准后成为第一件任务）。 */
    val firstMessage: String,
    val requestedAt: Long,
    /** agent 的名字（发起方显示用；主人那边以本机档案为准）。 */
    val agentName: String? = null,
    /** 主人那边：批准后新建的会话对话。 */
    val conversationId: String? = null,
    val grantId: String? = null,
    val startedAt: Long? = null,
    /** 主人在确认页选的租约截止时间；延长即改它。 */
    val leaseEndsAt: Long? = null,
    val leaseWarned: Boolean = false,
    val lastActivityAt: Long? = null,
    val endReason: EndReason? = null,
    val endedAt: Long? = null,
    /** 批准时定下的等级与范围（发起方显示用）。 */
    val level: String? = null,
    val apps: List<String>? = null,
    val network: Boolean = false,
) {
    val active: Boolean get() = state == SessionState.ACTIVE
    val ended: Boolean get() = state == SessionState.ENDED

    fun end(reason: EndReason, now: Long): PeerSession =
        if (ended) this else copy(state = SessionState.ENDED, endReason = reason, endedAt = now)
}
