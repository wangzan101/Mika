package com.wangzan101.mika.peer.grant

import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags

/**
 * 一次好友运行能用的抽象权限：等级、能力标签、App 范围、联网。这里不认识具体的能力与工具，
 * app 侧的翻译层再把它变成装配时给哪些能力、拒哪些动词、屏上动作的风险上限。
 */
data class PeerAccess(
    val level: GrantLevel,
    val tags: Set<String>,
    /** 允许的 App；null = 不限（只有完全允许）。 */
    val apps: Set<String>?,
    val network: Boolean,
)

object PeerAccessResolver {
    /** 只属于主人自己的能力标签：好友运行一律不给（自动化、通话）。 */
    val OWNER_ONLY_TAGS: Set<String> = setOf(CapabilityTags.AUTOMATION, CapabilityTags.CALLS)

    /**
     * 按 agent 的能力与这条授权求权限；授权不在、已撤销或不是这个 agent 的返回 null（运行一个工具都不该执行）。
     * 联网关着去掉网页能力；可读去掉跑代码。
     */
    fun resolve(agent: AgentProfile, grant: Grant?): PeerAccess? {
        if (grant == null || !grant.active || grant.agentId != agent.agentId) return null
        var tags = agent.capabilities.toSet() - OWNER_ONLY_TAGS
        if (!grant.scope.network) tags = tags - CapabilityTags.WEB_BROWSE
        if (grant.level == GrantLevel.READ) tags = tags - CapabilityTags.CODE_RUN
        val apps = if (grant.level == GrantLevel.FULL) grant.scope.apps else grant.scope.apps.orEmpty()
        return PeerAccess(grant.level, tags, apps, grant.scope.network)
    }
}
