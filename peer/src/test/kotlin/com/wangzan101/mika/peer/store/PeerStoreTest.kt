package com.wangzan101.mika.peer.store

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.agent.ChiefAgent
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.GrantStatus
import com.wangzan101.mika.peer.grant.GrantScope
import com.wangzan101.mika.peer.identity.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerStoreTest {

    private val friend = Identity.generate()

    private fun agentProfile(id: AgentId = AgentId()) = AgentProfile(
        agentId = id,
        displayName = "工作助手",
        persona = "干练、直接",
        systemPrompt = "你是用户的效率助手",
        capabilities = listOf(CapabilityTags.APP_OPERATE, CapabilityTags.WEB_BROWSE),
        model = AgentModel.Config("cfg-1"),
        createdAtMillis = 1000L,
        updatedAtMillis = 1000L,
    )

    @Test
    fun `agent 档案增删查，主管始终排第一`() {
        val store = InMemoryPeerStore()
        val profile = agentProfile()
        store.saveAgent(profile)
        assertEquals(listOf(AgentId.CHIEF, profile.agentId), store.listAgents().map { it.agentId })
        assertNotNull(store.agentById(profile.agentId))
        store.deleteAgent(profile.agentId)
        assertNull(store.agentById(profile.agentId))
        assertEquals(listOf(AgentId.CHIEF), store.listAgents().map { it.agentId })
    }

    @Test
    fun `主管不可删除`() {
        val store = InMemoryPeerStore()
        assertThrows(IllegalArgumentException::class.java) { store.deleteAgent(AgentId.CHIEF) }
        assertNotNull(store.agentById(AgentId.CHIEF))
    }

    @Test
    fun `保存主管只留下人格简介，提示词与模型仍跟随 App`() {
        val store = InMemoryPeerStore(chiefPersona = "默认简介")
        val chief = store.agentById(AgentId.CHIEF)!!
        store.saveAgent(
            chief.copy(
                displayName = "改名",
                persona = "新的简介",
                systemPrompt = "试图覆盖",
                capabilities = emptyList(),
                model = AgentModel.Config("cfg-x"),
            ),
        )
        val saved = store.agentById(AgentId.CHIEF)!!
        assertEquals("新的简介", saved.persona)
        assertEquals(ChiefAgent.NAME, saved.displayName)
        assertEquals(ChiefAgent.PROMPT_FOLLOWS_APP, saved.systemPrompt)
        assertEquals(AgentModel.FollowApp, saved.model)
        assertEquals(CapabilityTags.ALL, saved.capabilities)
    }

    @Test
    fun `读入的列表去重并补回主管`() {
        val a = agentProfile()
        val list = ChiefAgent.ensure(listOf(a, a.copy(displayName = "重复"))) { ChiefAgent.create("简介", 5L) }
        assertEquals(listOf(AgentId.CHIEF, a.agentId), list.map { it.agentId })
        assertEquals("工作助手", list[1].displayName)
    }

    @Test
    fun `agent 档案必填校验`() {
        assertThrows(IllegalArgumentException::class.java) { agentProfile().copy(displayName = " ") }
    }

    @Test
    fun `名片只带公开信息`() {
        val profile = agentProfile()
        val contact = Contact(
            identityId = friend.id,
            displayName = "好友 A",
            publicKey = friend.public.encoded(),
            agents = listOf(AgentRef(profile.agentId, profile.displayName, profile.persona, profile.capabilities)),
            addedAtMillis = 2000L,
        )
        val store = InMemoryPeerStore()
        store.upsertContact(contact)
        assertEquals(1, store.listContacts().size)
        val got = store.contactById(friend.id)
        assertNotNull(got)
        assertEquals("干练、直接", got!!.agents.first().persona)
        assertEquals(listOf(CapabilityTags.APP_OPERATE, CapabilityTags.WEB_BROWSE), got.agents.first().capabilities)
        // system prompt 与模型选择不进名片：AgentRef 结构上就不含它们
    }

    @Test
    fun `可读与区域内可写必须给出 App 范围`() {
        assertThrows(IllegalArgumentException::class.java) {
            Grant(friendId = friend.id, agentId = AgentId(), level = GrantLevel.SCOPED_WRITE, createdAtMillis = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Grant(friendId = friend.id, agentId = AgentId(), level = GrantLevel.READ, createdAtMillis = 1L)
        }
        // 完全允许可以不限 App
        Grant(friendId = friend.id, agentId = AgentId(), level = GrantLevel.FULL, createdAtMillis = 1L)
    }

    @Test
    fun `授权撤销留痕`() {
        val store = InMemoryPeerStore()
        val agentId = AgentId()
        val grant = Grant(
            friendId = friend.id,
            agentId = agentId,
            level = GrantLevel.SCOPED_WRITE,
            scope = GrantScope(apps = setOf("com.tencent.mm"), network = true),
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
        store.upsertGrant(Grant(friendId = friend.id, agentId = agentId, level = GrantLevel.READ, scope = GrantScope(apps = emptySet()), createdAtMillis = 1L))
        store.upsertGrant(Grant(friendId = other.id, agentId = agentId, level = GrantLevel.FULL, createdAtMillis = 2L))
        assertEquals(2, store.grantsForAgent(agentId).size)
        assertTrue(store.activeGrantFor(agentId, friend.id) != null)
        assertTrue(store.activeGrantFor(agentId, other.id) != null)
    }
}
