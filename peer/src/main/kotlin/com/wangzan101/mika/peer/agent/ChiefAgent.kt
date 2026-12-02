package com.wangzan101.mika.peer.agent

/**
 * 内置主管 agent「Mika」（即 App 本体助手）的不变量：
 * - 每个身份始终有且只有一个，固定 ID [AgentId.CHIEF]，排在列表最前，不可删除；
 * - 名字固定、提示词与模型跟随 App（档案里只存占位，不存实际提示词），能力是全集；
 * - 只有人格简介可改（它会出现在名片上）。
 */
object ChiefAgent {
    const val NAME = "Mika"

    /** 主管的 system prompt 占位：实际提示词运行时由 App 本体决定。 */
    const val PROMPT_FOLLOWS_APP = "(follows the app)"

    fun create(persona: String, nowMillis: Long): AgentProfile = AgentProfile(
        agentId = AgentId.CHIEF,
        displayName = NAME,
        persona = persona,
        systemPrompt = PROMPT_FOLLOWS_APP,
        capabilities = CapabilityTags.ALL,
        model = AgentModel.FollowApp,
        createdAtMillis = nowMillis,
        updatedAtMillis = nowMillis,
    )

    /** 把固定的部分改回来，只保留可改的人格简介与时间戳。 */
    fun pin(profile: AgentProfile): AgentProfile {
        require(profile.isChief) { "不是主管 agent" }
        return profile.copy(
            displayName = NAME,
            systemPrompt = PROMPT_FOLLOWS_APP,
            capabilities = CapabilityTags.ALL,
            model = AgentModel.FollowApp,
        )
    }

    /**
     * 读入后的列表：恰好一个主管、排第一、固定部分已改回；没有就用 [makeChief] 补一个。
     * 其余 agent 按原顺序，重复的 ID 只留第一条。
     */
    fun ensure(agents: List<AgentProfile>, makeChief: () -> AgentProfile): List<AgentProfile> {
        val unique = agents.distinctBy { it.agentId }
        val chief = unique.firstOrNull { it.isChief }?.let(::pin) ?: pin(makeChief())
        return listOf(chief) + unique.filterNot { it.isChief }
    }
}
