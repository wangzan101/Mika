package com.wangzan101.mika.peers.store

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peer.identity.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 旧版 PeerPrefs 写进 SharedPreferences 的格式（kotlinx 默认编码）：能力是 {tag, description}，模型是三段自由文本。 */
class PeerPrefsMigrationTest {
    private val owner = Identity.generate().id.value

    private fun legacyAgent(id: String, name: String, persona: String = "简介", extra: String = "") = """
        {"agentId":{"value":"$id"},"ownerId":{"value":"$owner"},"displayName":"$name","persona":"$persona",
         "systemPrompt":"提示词","capabilities":[{"tag":"app.operate","description":"操作应用"},{"tag":"web.browse","description":"浏览网页"}],
         "modelConfig":{"provider":"openai","model":"gpt","apiKeyRef":"sk-should-not-survive"},
         "createdAtMillis":10,"updatedAtMillis":20$extra}
    """.trimIndent()

    @Test
    fun `自定义 agent：能力只留标签，模型改为跟随 App，Key 引用丢弃`() {
        val json = "[" + legacyAgent("chief-mika", "Mika", PeerPrefsMigration.LEGACY_CHIEF_PERSONA) + "," + legacyAgent("a-1", "助手") + "]"
        val legacy = PeerPrefsMigration.decode(json, null)
        val agent = legacy.agents.single()
        assertEquals(AgentId("a-1"), agent.agentId)
        assertEquals(listOf("app.operate", "web.browse"), agent.capabilities)
        assertEquals(AgentModel.FollowApp, agent.model)
        assertEquals(10L, agent.createdAtMillis)
        assertTrue("sk-should-not-survive" !in agent.toString())
        // 没改过的主管简介不带过来，用新版按语言给的默认值
        assertNull(legacy.chiefPersona)
    }

    @Test
    fun `用户改过的主管简介带过来`() {
        val legacy = PeerPrefsMigration.decode("[" + legacyAgent("chief-mika", "Mika", "我的主管") + "]", null)
        assertTrue(legacy.agents.isEmpty())
        assertEquals("我的主管", legacy.chiefPersona)
    }

    @Test
    fun `坏条目与坏文件跳过`() {
        val json = "[" + legacyAgent("a-1", " ") + "," + legacyAgent("a-2", "好的") + ",{\"x\":1}]"
        assertEquals(listOf(AgentId("a-2")), PeerPrefsMigration.decode(json, null).agents.map { it.agentId })
        assertTrue(PeerPrefsMigration.decode("{broken", "also broken").agents.isEmpty())
        assertTrue(PeerPrefsMigration.decode(null, null).contacts.isEmpty())
    }

    @Test
    fun `联系人：能力改成标签，ID 格式不对的丢弃`() {
        val good = Identity.generate().id.value
        val contacts = """
            [{"identityId":{"value":"$good"},"displayName":"小王","publicKeysetJson":"{}",
              "agents":[{"agentId":{"value":"r-1"},"displayName":"助手","persona":"简介","capabilities":[{"tag":"code.run","description":"跑代码"}]}],
              "addedAtMillis":7},
             {"identityId":{"value":"mika:bad"},"displayName":"坏的","addedAtMillis":8}]
        """.trimIndent()
        val legacy = PeerPrefsMigration.decode(null, contacts)
        val contact = legacy.contacts.single()
        assertEquals(good, contact.identityId.value)
        assertEquals(listOf("code.run"), contact.agents.single().capabilities)
        assertNull(contact.publicKey)
    }
}
