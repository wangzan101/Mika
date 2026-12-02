package com.wangzan101.mika.peers

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.settings.ModelChoice

/**
 * 能力标签的显示：档案与名片里只存标签（[CapabilityTags]），这里按本机界面语言给出文字。
 * 目录外的标签（对方新版本加的、旧数据里的）原样显示。
 */
object AgentCapabilities {
    /** 创建 / 编辑 agent 时可勾选的标签，顺序即界面顺序。 */
    val catalog: List<String> = CapabilityTags.ALL

    private val labels = mapOf(
        CapabilityTags.APP_OPERATE to R.string.peer_cap_app_operate,
        CapabilityTags.WEB_BROWSE to R.string.peer_cap_web_browse,
        CapabilityTags.FILES_MANAGE to R.string.peer_cap_files_manage,
        CapabilityTags.CODE_RUN to R.string.peer_cap_code_run,
        CapabilityTags.CALLS to R.string.peer_cap_calls,
        CapabilityTags.AUTOMATION to R.string.peer_cap_automation,
    )

    fun label(tag: String): String = labels[tag]?.let { tr(it) } ?: tag

    fun summary(tags: List<String>): String = tags.joinToString(" · ", transform = ::label)
}

/** agent 的模型选择 ↔ 对话里的模型覆盖：跟随 App = 不覆盖（null）。 */
fun AgentModel.toChoice(): ModelChoice? = when (this) {
    AgentModel.FollowApp -> null
    is AgentModel.Config -> ModelChoice.Model(configId)
    is AgentModel.Group -> ModelChoice.Group(groupId)
}

fun ModelChoice?.toAgentModel(): AgentModel = when (this) {
    null -> AgentModel.FollowApp
    is ModelChoice.Model -> AgentModel.Config(configId)
    is ModelChoice.Group -> AgentModel.Group(groupId)
}
