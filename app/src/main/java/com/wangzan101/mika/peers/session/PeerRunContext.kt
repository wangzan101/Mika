package com.wangzan101.mika.peers.session

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peers.run.PeerRunPolicy

/**
 * 一次好友运行开跑时现算的上下文（会话还在、授权还在、agent 还在才有）：提示词、工具与 App 范围都据此装配。
 * 不落盘、不缓存：撤销授权、结束会话、删除 agent 之后的下一次运行就拿不到它。
 */
data class PeerRunContext(
    val sessionId: String,
    val friendId: IdentityId,
    /** 好友的昵称（已清洗）。 */
    val friendName: String,
    /** 本机（主人）的昵称。 */
    val ownerName: String,
    val agentId: AgentId,
    val agentName: String,
    /** 主管「Mika」：不带主人的人格层，也没有私有提示词。 */
    val isChief: Boolean,
    /** agent 的私有 system prompt（主管为空）。 */
    val systemPrompt: String,
    /** 好友的界面语言：运行按它回复。 */
    val lang: String,
    val level: GrantLevel,
    val policy: PeerRunPolicy,
)
