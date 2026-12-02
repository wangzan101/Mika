package com.wangzan101.mika.peer.contact

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.wire.GrantView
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
    /** 对方的原始 Ed25519 公钥（base64url，见 PublicIdentity.encoded）；配对时由握手验证，[identityId] 由它派生。 */
    val publicKey: String? = null,
    /** 双方核对安全码一致的时间（不存安全码本身）。 */
    val verifiedAtMillis: Long? = null,
    /** 怎么加的好友：`nfc` / `lan`。 */
    val pairedVia: String? = null,
    /** 对方的在线标签密钥（32 字节，base64url）：认出对方的匿名广播用；随名片更新。 */
    val presenceKey: String? = null,
    val agents: List<AgentRef> = emptyList(),
    val addedAtMillis: Long,
    /** 对方给我的授权（随对方名片更新，只供显示；真正的权限以对方手机上的为准）。 */
    val grantsToMe: List<GrantView> = emptyList(),
)

/** 好友 agent 的名片快照：只含公开信息。能力只有标签，按本机语言显示。 */
@Serializable
data class AgentRef(
    val agentId: AgentId,
    val displayName: String,
    val persona: String,
    val capabilities: List<String> = emptyList(),
)
