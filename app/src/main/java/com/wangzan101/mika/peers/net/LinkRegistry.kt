package com.wangzan101.mika.peers.net

import com.wangzan101.mika.peer.identity.IdentityId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 登记在 [LinkRegistry] 里的链路（[PeerLink] 实现它；测试里可以换成假的）。 */
interface RegisteredLink {
    val peerId: IdentityId
    val initiatedByMe: Boolean
    fun close(reason: CloseReason)
}

/**
 * 每位好友最多一条链路；好友在线 = 这里有它的链路。
 *
 * 同一好友出现第二条链路（两边同时拨号、或对方重连）时：
 * - 两条的发起方不同 → 保留发起方身份 ID 较小的那条——两端用同样的规则，结论一致，不会都关；
 * - 发起方相同 → 保留新的（旧的多半已经断了只是还没发现）。
 * 被淘汰的以 [CloseReason.Duplicate] 关闭。
 */
class LinkRegistry<L : RegisteredLink>(private val me: IdentityId) {
    private val links = HashMap<IdentityId, L>()
    private val _online = MutableStateFlow<Set<IdentityId>>(emptySet())
    val online: StateFlow<Set<IdentityId>> = _online.asStateFlow()

    /** 登记新链路；返回 true 表示保留了它（调用方随后 start），false 表示它被淘汰、已关闭。 */
    fun register(link: L): Boolean {
        val loser: L?
        val kept: Boolean
        synchronized(this) {
            val existing = links[link.peerId]
            if (existing == null || keepNew(existing, link)) {
                links[link.peerId] = link
                loser = existing
                kept = true
            } else {
                loser = link
                kept = false
            }
            publish()
        }
        loser?.close(CloseReason.Duplicate)
        return kept
    }

    /** 链路关闭时调用：只有它仍是登记的那条才移除。 */
    fun onClosed(link: L) {
        synchronized(this) {
            if (links[link.peerId] === link) {
                links.remove(link.peerId)
                publish()
            }
        }
    }

    @Synchronized
    fun get(peer: IdentityId): L? = links[peer]

    @Synchronized
    fun all(): List<L> = links.values.toList()

    /** 关闭全部链路（停服务、退出、暂停）。 */
    fun closeAll(reason: CloseReason) {
        all().forEach { it.close(reason) }
    }

    private fun keepNew(existing: L, new: L): Boolean {
        val a = initiator(existing)
        val b = initiator(new)
        return if (a == b) true else b.value < a.value
    }

    private fun initiator(link: L): IdentityId = if (link.initiatedByMe) me else link.peerId

    private fun publish() {
        _online.value = links.keys.toSet()
    }
}
