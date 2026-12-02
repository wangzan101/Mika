package com.wangzan101.mika.peers.run

import com.wangzan101.mika.core.device.access.AppAccessPolicy
import com.wangzan101.mika.core.device.access.AppAccessState

/**
 * 好友运行的 App 访问：在主人自己的设置（禁用名单等）之上再加授权里的 App 允许名单。每次读最新的：
 * 收紧、撤销、会话结束立即生效。[allowed] 返回 null = 不限（完全允许），空集 = 一个 App 都不让碰。
 * 打字时输入法窗口也在屏上，[ime] 给的输入法包名一并放行。
 */
class PeerAppAccess(
    private val base: AppAccessPolicy,
    private val allowed: () -> Set<String>?,
    private val ime: () -> Set<String>,
) : AppAccessPolicy {
    override fun current(): AppAccessState {
        val s = base.current()
        val apps = allowed() ?: return s
        val allow = apps + ime()
        // 名单变了 revision 也要变：屏幕核对按 revision 缓存结论
        return s.copy(allowOnly = allow, revision = s.revision * 31 + allow.hashCode())
    }
}
