package com.wangzan101.mika.peer.contact
import kotlinx.serialization.Serializable

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.Capability
import com.wangzan101.mika.peer.identity.IdentityId

/**
 * 通讯录条目 = 一个好友身份（人）。名片带对方 agent 的公开快照；
 * system prompt、模型配置、apikey 不进名片。
 */
@Serializable
data class Contact(
    val identityId: IdentityId,
    val displayName: String,
    val note: String? = null,
    /** 对方公钥（keyset JSON，无私钥）；P1 配对完成后写入。 */
    val publicKeysetJson: String? = null,
    /** 安全码：配对时双方确认后写入（P1）。 */
    val verifiedCode: String? = null,
    val agents: List<AgentRef> = emptyList(),
    val addedAtMillis: Long,
)

/** 好友 agent 的名片快照：只含公开信息。 */
@Serializable
data class AgentRef(
    val agentId: AgentId,
    val displayName: String,
    val persona: String,
    val capabilities: List<Capability>,
)
