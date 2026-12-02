package com.wangzan101.mika.peer.grant

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.store.InMemoryPeerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerAccessResolverTest {
    private val friend = Identity.generate().id

    private fun agent(caps: List<String>, id: AgentId = AgentId()) = AgentProfile(
        agentId = id, displayName = "助手", persona = "简介", systemPrompt = "p",
        capabilities = caps, createdAtMillis = 1, updatedAtMillis = 1,
    )

    private fun grant(agent: AgentProfile, level: GrantLevel, network: Boolean, apps: Set<String>? = setOf("com.example.notes")) =
        Grant(friendId = friend, agentId = agent.agentId, level = level, scope = GrantScope(apps = apps, network = network), createdAtMillis = 1)

    /** 能力标签的全部子集（6 个标签 → 64 种）。 */
    private val allTagSets: List<List<String>> = (0 until (1 shl CapabilityTags.ALL.size)).map { mask ->
        CapabilityTags.ALL.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
    }

    @Test
    fun `三等级 × 全部能力组合 × 联网开关：标签按规则收窄`() {
        for (caps in allTagSets) for (level in GrantLevel.entries) for (network in listOf(false, true)) {
            val a = agent(caps)
            val access = PeerAccessResolver.resolve(a, grant(a, level, network))!!
            val label = "caps=$caps level=$level network=$network"
            // 主人专属的标签在任何情况下都不给
            assertTrue(label, access.tags.none { it in PeerAccessResolver.OWNER_ONLY_TAGS })
            // 网页：agent 有且联网开着才给
            assertEquals(label, CapabilityTags.WEB_BROWSE in caps && network, CapabilityTags.WEB_BROWSE in access.tags)
            // 跑代码：agent 有且不是可读才给
            assertEquals(label, CapabilityTags.CODE_RUN in caps && level != GrantLevel.READ, CapabilityTags.CODE_RUN in access.tags)
            // 其余标签照 agent 的给，不会多出 agent 没有的
            assertEquals(label, CapabilityTags.APP_OPERATE in caps, CapabilityTags.APP_OPERATE in access.tags)
            assertEquals(label, CapabilityTags.FILES_MANAGE in caps, CapabilityTags.FILES_MANAGE in access.tags)
            assertTrue(label, caps.containsAll(access.tags))
            assertEquals(label, level, access.level)
            assertEquals(label, network, access.network)
        }
    }

    @Test
    fun `App 范围：可读与区域内可写按名单，完全允许可以不限`() {
        val a = agent(listOf(CapabilityTags.APP_OPERATE))
        assertEquals(setOf("com.example.notes"), PeerAccessResolver.resolve(a, grant(a, GrantLevel.READ, false))!!.apps)
        assertEquals(setOf("com.example.notes"), PeerAccessResolver.resolve(a, grant(a, GrantLevel.SCOPED_WRITE, false))!!.apps)
        assertEquals(setOf("com.example.notes"), PeerAccessResolver.resolve(a, grant(a, GrantLevel.FULL, false))!!.apps)
        assertNull(PeerAccessResolver.resolve(a, grant(a, GrantLevel.FULL, false, apps = null))!!.apps)
        assertEquals(emptySet<String>(), PeerAccessResolver.resolve(a, grant(a, GrantLevel.READ, false, apps = emptySet()))!!.apps)
    }

    @Test
    fun `没有授权、已撤销、不是这个 agent：不给任何权限`() {
        val a = agent(CapabilityTags.ALL)
        val other = agent(CapabilityTags.ALL)
        assertNull(PeerAccessResolver.resolve(a, null))
        assertNull(PeerAccessResolver.resolve(a, grant(a, GrantLevel.FULL, true).revoke(2)))
        assertNull(PeerAccessResolver.resolve(a, grant(other, GrantLevel.FULL, true)))
    }

    @Test
    fun `允许好友用自己的模型默认关闭`() {
        assertFalse(GrantScope().allowCallerModel)
        assertFalse(GrantScope(apps = emptySet(), network = true).allowCallerModel)
    }

    @Test
    fun `设定授权：同一键旧条作废留痕，只剩一条有效；不同 agent、群授权互不影响`() {
        val store = InMemoryPeerStore()
        val a = agent(CapabilityTags.ALL)
        val b = agent(CapabilityTags.ALL)
        val first = grant(a, GrantLevel.READ, false)
        store.putGrant(first, 1)
        store.putGrant(grant(b, GrantLevel.READ, false), 1)
        val group = Grant(friendId = friend, agentId = a.agentId, level = GrantLevel.READ, scope = GrantScope(apps = emptySet()),
            context = GrantContext.GROUP, groupId = "g1", createdAtMillis = 1)
        store.putGrant(group, 1)
        val second = grant(a, GrantLevel.SCOPED_WRITE, true)
        store.putGrant(second, 5)

        assertEquals(second, store.activeGrantFor(a.agentId, friend))
        assertEquals(GrantStatus.REVOKED, store.listGrants().single { it.grantId == first.grantId }.status)
        assertEquals(5L, store.listGrants().single { it.grantId == first.grantId }.revokedAtMillis)
        assertEquals(group, store.activeGrant(a.agentId, friend, GrantContext.GROUP, "g1"))
        assertEquals(GrantLevel.READ, store.activeGrantFor(b.agentId, friend)!!.level)
        assertEquals(1, store.listGrants().count { it.active && it.agentId == a.agentId && it.context == GrantContext.DIRECT })
    }

    @Test
    fun `名片里的授权副本`() {
        val a = agent(CapabilityTags.ALL)
        val g = Grant(friendId = friend, agentId = a.agentId, level = GrantLevel.SCOPED_WRITE,
            scope = GrantScope(apps = setOf("b.app", "a.app"), network = true, allowCallerModel = true), createdAtMillis = 1)
        val view = g.view()
        assertEquals(a.agentId.value, view.agentId)
        assertEquals("SCOPED_WRITE", view.level)
        assertEquals(listOf("a.app", "b.app"), view.apps)
        assertTrue(view.network)
        assertTrue(view.callerModel)
    }
}
