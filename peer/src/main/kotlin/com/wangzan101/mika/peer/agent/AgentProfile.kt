package com.wangzan101.mika.peer.agent

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * 一个 agent = 本机身份之下的独立「用户」：自己的人格、前置 system prompt、能力标签与模型选择，
 * 对外独立授权、独立审计。本机的 agent 一律属于本机身份，所以档案里不另记归属。
 */
@Serializable
data class AgentProfile(
    val agentId: AgentId,
    val displayName: String,
    /** 人格简介：名片公开部分。 */
    val persona: String,
    /** 前置 system prompt：私有，不随名片公开。主管「Mika」不存实际内容（见 [ChiefAgent]）。 */
    val systemPrompt: String,
    /** 能力标签（见 [CapabilityTags]）；显示文字由各端按自己的语言给出。 */
    val capabilities: List<String>,
    /** 用哪个模型；不存任何 Key。 */
    val model: AgentModel = AgentModel.FollowApp,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
) {
    init {
        require(displayName.isNotBlank()) { "displayName 不能为空" }
        require(persona.isNotBlank()) { "persona（人格简介）不能为空" }
        require(systemPrompt.isNotBlank()) { "systemPrompt 不能为空" }
    }

    val isChief: Boolean get() = agentId == AgentId.CHIEF
}

/** agent ID：随机 UUID，删除后不复用；主管「Mika」固定为 [CHIEF]。 */
@Serializable
data class AgentId(val value: String = UUID.randomUUID().toString()) {
    companion object {
        val CHIEF = AgentId("chief-mika")
    }
}
