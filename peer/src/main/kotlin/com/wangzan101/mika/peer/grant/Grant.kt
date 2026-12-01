package com.wangzan101.mika.peer.grant
import kotlinx.serialization.Serializable

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import java.util.UUID

/**
 * 授权三等级：可读 / 区域内可写 / 完全允许。
 * 单聊每次调用（会话级）都需 owner 确认；群聊入群即授权并标注分级。
 */
@Serializable
enum class GrantLevel { READ, SCOPED_WRITE, FULL }

@Serializable
enum class GrantStatus { ACTIVE, REVOKED }

/** 「区域内可写」的范围：App 白名单 + 文件目录 + 联网请求；SCOPED_WRITE 必填。 */
@Serializable
data class WriteScope(
    val appWhitelist: Set<String> = emptySet(),
    val dirWhitelist: Set<String> = emptySet(),
    val networkAllowed: Boolean = false,
)

/**
 * 一条授权 =（好友, 我的某个 agent, 等级, 范围）。按 agent 独立授权；
 * 可撤销，撤销留痕（审计用）。
 */
@Serializable
data class Grant(
    val grantId: String = UUID.randomUUID().toString(),
    val friendId: IdentityId,
    val agentId: AgentId,
    val level: GrantLevel,
    val scope: WriteScope? = null,
    val status: GrantStatus = GrantStatus.ACTIVE,
    val createdAtMillis: Long,
    val revokedAtMillis: Long? = null,
) {
    init {
        require(level != GrantLevel.SCOPED_WRITE || scope != null) {
            "SCOPED_WRITE 授权必须指定 WriteScope（App 白名单/目录/联网）"
        }
    }

    fun revoke(nowMillis: Long): Grant =
        copy(status = GrantStatus.REVOKED, revokedAtMillis = nowMillis)
}
