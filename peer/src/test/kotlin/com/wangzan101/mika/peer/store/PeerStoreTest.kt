package com.wangzan101.mika.peer.store

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.Capability
import com.wangzan101.mika.peer.agent.ModelConfig
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.GrantStatus
import com.wangzan101.mika.peer.grant.WriteScope
import com.wangzan101.mika.peer.identity.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerStoreTest {

    private val me = Identity.generate()
    private val friend = Identity.generate()

    private fun agentProfile(id: AgentId = AgentId()) = AgentProfile(
        agentId = id,
        ownerId = me.id,
        displayName = "工作助手",
        persona = "干练、直接",
        systemPrompt = "你是用户的效率助手",
        capabilities = listOf(Capability("app.operate", "操作应用"), Capability("web.browse", "浏览网页")),
        modelConfig = ModelConfig("openai", "gpt-5", "keyref-1"),
        createdAtMillis = 1000L,
        updatedAtMillis = 1000L,
    )

    @Test
    fun `agent 档案增删查`() {
        val store = InMemoryPeerStore()
        val profile = agentProfile()
        store.saveAgent(profile)
        assertEquals(1, store.listAgents().size)
        assertNotNull(store.agentById(profile.agentId))
        store.deleteAgent(profile.agentId)
        assertNull(store.agentById(profile.agentId))
    }

    @Test
    fun `agent 档案必填校验`() {
        try {
            agentProfile().copy(displayName = " ")
            throw AssertionError("应抛出 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // 预期
        }
    }

    @Test
    fun `名片只带公开信息`() {
        val profile = agentProfile()
        val contact = Contact(
            identityId = friend.id,
            displayName = "好友 A",
            agents = listOf(AgentRef(profile.agentId, profile.displayName, profile.persona, profile.capabilities)),
            addedAtMillis = 2000L,
        )
        val store = InMemoryPeerStore()
        store.upsertContact(contact)
        assertEquals(1, store.listContacts().size)
        val got = store.contactById(friend.id)
        assertNotNull(got)
        assertEquals("干练、直接", got!!.agents.first().persona)
        // system prompt 与模型配置不进名片：AgentRef 结构上就不含它们
    }

    @Test
    fun `SCOPED_WRITE 必须带范围`() {
        try {
            Grant(friendId = friend.id, agentId = AgentId(), level = GrantLevel.SCOPED_WRITE, createdAtMillis = 1L)
            throw AssertionError("应抛出 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // 预期
        }
    }

    @Test
    fun `授权撤销留痕`() {
        val store = InMemoryPeerStore()
        val agentId = AgentId()
        val grant = Grant(
            friendId = friend.id,
            agentId = agentId,
            level = GrantLevel.SCOPED_WRITE,
            scope = WriteScope(appWhitelist = setOf("com.tencent.mm"), networkAllowed = true),
            createdAtMillis = 1L,
        )
        store.upsertGrant(grant)
        assertNotNull(store.activeGrantFor(agentId, friend.id))

        store.upsertGrant(grant.revoke(2L))
        assertNull(store.activeGrantFor(agentId, friend.id))
        val revoked = store.grantsForAgent(agentId).first()
        assertEquals(GrantStatus.REVOKED, revoked.status)
        assertEquals(2L, revoked.revokedAtMillis)
    }

    @Test
    fun `同 agent 多个好友授权互不影响`() {
        val store = InMemoryPeerStore()
        val agentId = AgentId()
        val other = Identity.generate()
        store.upsertGrant(Grant(friendId = friend.id, agentId = agentId, level = GrantLevel.READ, createdAtMillis = 1L))
        store.upsertGrant(Grant(friendId = other.id, agentId = agentId, level = GrantLevel.FULL, createdAtMillis = 2L))
        assertEquals(2, store.grantsForAgent(agentId).size)
        assertTrue(store.activeGrantFor(agentId, friend.id) != null)
        assertTrue(store.activeGrantFor(agentId, other.id) != null)
    }
}
