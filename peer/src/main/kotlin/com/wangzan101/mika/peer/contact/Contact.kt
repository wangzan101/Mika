package com.wangzan101.mika.peer.contact

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import kotlinx.serialization.Serializable

/**
 * 通讯录条目 = 一个好友身份（人）。名片带对方 agent 的公开快照；
 * system prompt、模型选择与 Key 不进名片。
 */
@Serializable
data class Contact(
    val identityId: IdentityId,
    val displayName: String,
    val note: String? = null,
    /** 对方的原始 Ed25519 公钥（base64url，见 PublicIdentity.encoded）；P1 配对后写入，[identityId] 必须由它派生。 */
    val publicKey: String? = null,
    /** 安全码：配对时双方确认后写入（P1）。 */
    val verifiedCode: String? = null,
    val agents: List<AgentRef> = emptyList(),
    val addedAtMillis: Long,
)

/** 好友 agent 的名片快照：只含公开信息。能力只有标签，按本机语言显示。 */
@Serializable
data class AgentRef(
    val agentId: AgentId,
    val displayName: String,
    val persona: String,
    val capabilities: List<String> = emptyList(),
)
