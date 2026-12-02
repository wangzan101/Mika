package com.wangzan101.mika.peer.grant

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.wire.GrantView
import kotlinx.serialization.Serializable
import java.util.UUID

/** 授权三等级：可读 / 区域内可写 / 完全允许（各等级能做什么见 [PeerAccessResolver] 与 app 侧的翻译层）。 */
@Serializable
enum class GrantLevel { READ, SCOPED_WRITE, FULL }

@Serializable
enum class GrantStatus { ACTIVE, REVOKED }

/** 单聊授权与群授权分开记（群授权在 P4）。 */
@Serializable
enum class GrantContext { DIRECT, GROUP }

/**
 * 授权范围。App 名单对**所有**等级生效：可读与区域内可写必须给出名单（agent 不操作 App 时可为空集），
 * 完全允许为 null 表示不限。
 */
@Serializable
data class GrantScope(
    /** 允许的 App 包名；null = 不限（只有完全允许可以）。 */
    val apps: Set<String>? = null,
    /** 网页、网页搜索与沙箱联网。 */
    val network: Boolean = false,
    /** 允许好友用自己的模型（经好友手机中转，P3）。默认关闭：主人按 agent 打开，打开前先看中转说明。 */
    val allowCallerModel: Boolean = false,
    /** 会话确认页上租约时长的默认值；null 用全局默认。 */
    val defaultLeaseMs: Long? = null,
    /** 授权文件夹（P3）：主人已授权给 Mika 的系统文件夹标识。 */
    val folders: Set<String> = emptySet(),
)

/**
 * 一条授权 =（好友, 我的某个 agent, 单聊或某个群）→ 等级与范围。同一键最多一条 ACTIVE：改等级或范围是
 * 旧条作废、新条生效（旧条留痕给审计）。撤销也只改状态，不删记录。
 */
@Serializable
data class Grant(
    val grantId: String = UUID.randomUUID().toString(),
    val friendId: IdentityId,
    val agentId: AgentId,
    val level: GrantLevel,
    val scope: GrantScope = GrantScope(),
    val context: GrantContext = GrantContext.DIRECT,
    val groupId: String? = null,
    val status: GrantStatus = GrantStatus.ACTIVE,
    val createdAtMillis: Long,
    val updatedAtMillis: Long = createdAtMillis,
    val revokedAtMillis: Long? = null,
) {
    init {
        require(level == GrantLevel.FULL || scope.apps != null) { "可读与区域内可写必须给出 App 范围" }
        require((context == GrantContext.GROUP) == (groupId != null)) { "群授权必须带群编号，单聊授权不能带" }
    }

    val active: Boolean get() = status == GrantStatus.ACTIVE

    /** 同一键（好友、agent、单聊或哪个群）。 */
    fun sameKey(other: Grant): Boolean =
        friendId == other.friendId && agentId == other.agentId && context == other.context && groupId == other.groupId

    fun revoke(nowMillis: Long): Grant =
        copy(status = GrantStatus.REVOKED, revokedAtMillis = nowMillis, updatedAtMillis = nowMillis)

    /** 名片里「你在我这里的授权」的一条（只给单聊授权）。 */
    fun view(): GrantView = GrantView(
        agentId = agentId.value,
        level = level.name,
        apps = scope.apps?.sorted(),
        network = scope.network,
        callerModel = scope.allowCallerModel,
    )
}
