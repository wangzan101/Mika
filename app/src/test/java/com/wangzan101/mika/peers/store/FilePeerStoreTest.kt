package com.wangzan101.mika.peers.store

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.agent.ChiefAgent
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.GrantScope
import com.wangzan101.mika.peer.identity.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilePeerStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir get() = File(tmp.root, "peer")

    private fun store() = FilePeerStore(dir, chiefPersona = { "默认简介" }, clock = { 42L })

    private fun agent(name: String = "工作助手", model: AgentModel = AgentModel.FollowApp) = AgentProfile(
        agentId = AgentId(),
        displayName = name,
        persona = "干练",
        systemPrompt = "你是效率助手",
        capabilities = listOf(CapabilityTags.APP_OPERATE),
        model = model,
        createdAtMillis = 1L,
        updatedAtMillis = 1L,
    )

    @Test
    fun `新目录只有主管，且只在内存里补、不为此写盘`() {
        val store = store()
        assertEquals(listOf(AgentId.CHIEF), store.listAgents().map { it.agentId })
        assertEquals("默认简介", store.listAgents().single().persona)
        assertFalse(File(dir, "agents-v1.json").exists())
    }

    @Test
    fun `保存后重开仍在，主管排第一`() {
        val a = agent()
        store().saveAgent(a)
        val reopened = store()
        assertEquals(listOf(AgentId.CHIEF, a.agentId), reopened.listAgents().map { it.agentId })
        assertEquals(a, reopened.agentById(a.agentId))
    }

    @Test
    fun `修改原位替换，不改变顺序`() {
        val store = store()
        val a = agent("甲")
        val b = agent("乙")
        store.saveAgent(a)
        store.saveAgent(b)
        store.saveAgent(a.copy(displayName = "甲改"))
        assertEquals(listOf("Mika", "甲改", "乙"), store().listAgents().map { it.displayName })
    }

    @Test
    fun `主管不可删，保存主管只留人格简介`() {
        val store = store()
        assertThrows(IllegalArgumentException::class.java) { store.deleteAgent(AgentId.CHIEF) }
        val chief = store.agentById(AgentId.CHIEF)!!
        store.saveAgent(chief.copy(persona = "我的主管", systemPrompt = "覆盖", model = AgentModel.Config("x")))
        val saved = store().agentById(AgentId.CHIEF)!!
        assertEquals("我的主管", saved.persona)
        assertEquals(ChiefAgent.PROMPT_FOLLOWS_APP, saved.systemPrompt)
        assertEquals(AgentModel.FollowApp, saved.model)
    }

    @Test
    fun `删除自定义 agent 后重开不再出现`() {
        val a = agent()
        store().saveAgent(a)
        store().deleteAgent(a.agentId)
        assertNull(store().agentById(a.agentId))
    }

    @Test
    fun `被 agent 引用的模型配置会报出来`() {
        val store = store()
        store.saveAgent(agent(model = AgentModel.Config("cfg-1")))
        store.saveAgent(agent(model = AgentModel.Group("grp-1")))
        store.saveAgent(agent())
        assertEquals(setOf("cfg-1"), store.referencedModelConfigIds())
    }

    @Test
    fun `整份文件坏了：改名留底，从空列表开始`() {
        dir.mkdirs()
        File(dir, "agents-v1.json").writeText("{not json")
        val store = store()
        assertEquals(listOf(AgentId.CHIEF), store.listAgents().map { it.agentId })
        assertFalse(File(dir, "agents-v1.json").exists())
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("agents-v1.json.corrupt-") })
    }

    @Test
    fun `个别条目坏了只丢那几条，并复制一份原文件`() {
        val good = agent()
        store().saveAgent(good)
        val file = File(dir, "agents-v1.json")
        val broken = file.readText().replaceFirst("[", """[{"agentId":{"value":"x"},"displayName":" "},""")
        file.writeText(broken)
        val store = store()
        assertEquals(listOf(AgentId.CHIEF, good.agentId), store.listAgents().map { it.agentId })
        assertTrue(file.exists())
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("agents-v1.json.corrupt-") })
    }

    @Test
    fun `联系人与授权落盘`() {
        val friend = Identity.generate()
        val contact = Contact(
            identityId = friend.id,
            displayName = "小王",
            publicKey = friend.public.encoded(),
            agents = listOf(AgentRef(AgentId(), "助手", "简介", listOf(CapabilityTags.WEB_BROWSE))),
            addedAtMillis = 3L,
        )
        val grant = Grant(friendId = friend.id, agentId = AgentId.CHIEF, level = GrantLevel.READ, scope = GrantScope(apps = setOf("com.android.settings")), createdAtMillis = 4L)
        store().upsertContact(contact)
        store().upsertGrant(grant)
        val reopened = store()
        assertEquals(contact, reopened.contactById(friend.id))
        assertEquals(grant, reopened.activeGrantFor(AgentId.CHIEF, friend.id))
        reopened.upsertGrant(grant.revoke(5L))
        assertNull(store().activeGrantFor(AgentId.CHIEF, friend.id))
        reopened.deleteContact(friend.id)
        assertNull(store().contactById(friend.id))
    }

    @Test
    fun `只更新还在的联系人：删掉之后的更新不会把它写回来`() {
        val friend = Identity.generate()
        val store = store()
        store.upsertContact(Contact(identityId = friend.id, displayName = "小王", addedAtMillis = 1))
        assertEquals("小李", store.updateContact(friend.id) { it.copy(displayName = "小李") }?.displayName)
        store.deleteContact(friend.id)
        assertNull(store.updateContact(friend.id) { it.copy(displayName = "复活") })
        assertNull(store().contactById(friend.id))
    }

    @Test
    fun `迁移旧数据可重复执行，不重复添加`() {
        val legacy = agent("旧助手")
        val store = store()
        store.importLegacy(listOf(legacy), emptyList(), legacyChiefPersona = "旧主管简介")
        store.importLegacy(listOf(legacy), emptyList(), legacyChiefPersona = "旧主管简介")
        val reopened = store()
        assertEquals(listOf(AgentId.CHIEF, legacy.agentId), reopened.listAgents().map { it.agentId })
        assertEquals("旧主管简介", reopened.agentById(AgentId.CHIEF)!!.persona)
    }
}
