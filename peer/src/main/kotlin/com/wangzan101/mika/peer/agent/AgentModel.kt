package com.wangzan101.mika.peer.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * agent 用哪个模型。`:peer` 不认识 App 的模型设置，只存不透明的引用：
 * 解析与「引用的配置已删除时改用主模型」都在 app 侧。agent 档案里不存任何 Key。
 */
@Serializable
sealed interface AgentModel {
    /** 跟随 App 主模型（主管「Mika」固定是它）。 */
    @Serializable
    @SerialName("app")
    data object FollowApp : AgentModel

    /** 模型设置里的一条模型配置。 */
    @Serializable
    @SerialName("model")
    data class Config(val configId: String) : AgentModel

    /** 模型设置里的一个模型组。 */
    @Serializable
    @SerialName("group")
    data class Group(val groupId: String) : AgentModel
}
