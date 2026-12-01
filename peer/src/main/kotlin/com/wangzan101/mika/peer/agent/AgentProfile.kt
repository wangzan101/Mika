package com.wangzan101.mika.peer.agent
import kotlinx.serialization.Serializable

import com.wangzan101.mika.peer.identity.IdentityId
import java.util.UUID

/**
 * 一个 agent = 身份之下的独立「用户」：自己的人格、前置 system prompt、
 * 能力清单与模型配置，对外独立授权、独立审计。
 */
@Serializable
data class AgentProfile(
    val agentId: AgentId,
    val ownerId: IdentityId,
    val displayName: String,
    /** 人格简介：名片公开部分。 */
    val persona: String,
    /** 前置 system prompt：私有，不随名片公开。 */
    val systemPrompt: String,
    val capabilities: List<Capability>,
    val modelConfig: ModelConfig,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
) {
    init {
        require(displayName.isNotBlank()) { "displayName 不能为空" }
        require(persona.isNotBlank()) { "persona（人格简介）不能为空" }
        require(systemPrompt.isNotBlank()) { "systemPrompt 不能为空" }
    }
}

@Serializable
data class AgentId(val value: String = UUID.randomUUID().toString())

/** 能力标签 + 一句话描述；名片展示与授权白名单的依据。 */
@Serializable
data class Capability(val tag: String, val description: String)

/**
 * 模型服务商与 key 引用：key 本体存本机密钥存储，这里只存引用。
 * 远程调用时发起方可选「用对方的 key」——key 永不跨手机，见设计文档「模型路由」。
 */
@Serializable
data class ModelConfig(
    val provider: String,
    val model: String,
    val apiKeyRef: String,
)
