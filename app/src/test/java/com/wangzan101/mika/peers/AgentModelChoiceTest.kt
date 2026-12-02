package com.wangzan101.mika.peers

import com.wangzan101.mika.chat.ui.MainModelCatalog
import com.wangzan101.mika.chat.ui.MainModelOption
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peers.ui.agentModelUi
import com.wangzan101.mika.settings.ModelChoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentModelChoiceTest {
    private class Catalog(private val configs: Map<String, String>, private val groups: Map<String, String>) : MainModelCatalog {
        override val changes: Flow<Unit> = emptyFlow()
        override fun options() = groups.map { (id, name) -> MainModelOption(ModelChoice.Group(id), name, group = true) } +
            configs.map { (id, name) -> MainModelOption(ModelChoice.Model(id), name) }
        override fun usable(choice: ModelChoice?): ModelChoice? = when (choice) {
            null -> null
            is ModelChoice.Model -> choice.takeIf { it.configId in configs }
            is ModelChoice.Group -> choice.takeIf { it.groupId in groups }
        }
        override fun label(choice: ModelChoice): String? = when (choice) {
            is ModelChoice.Model -> configs[choice.configId]
            is ModelChoice.Group -> groups[choice.groupId]
        }
        override fun globalLabel(): String = "主模型"
        override fun isGroup(choice: ModelChoice) = choice is ModelChoice.Group
    }

    private val catalog = Catalog(mapOf("cfg-1" to "gpt-x"), mapOf("grp-1" to "便宜组"))

    @Test
    fun `agent 模型选择与对话模型覆盖互相转换`() {
        val models = listOf(AgentModel.FollowApp, AgentModel.Config("cfg-1"), AgentModel.Group("grp-1"))
        models.forEach { assertEquals(it, it.toChoice().toAgentModel()) }
        assertNull(AgentModel.FollowApp.toChoice())
        assertEquals(ModelChoice.Model("cfg-1"), AgentModel.Config("cfg-1").toChoice())
    }

    @Test
    fun `面板状态：跟随 App、可用的配置、已删除的配置`() {
        val follow = agentModelUi(catalog, AgentModel.FollowApp)
        assertNull(follow.override)
        assertFalse(follow.fallback)
        assertEquals("主模型", follow.globalLabel)
        assertEquals(2, follow.options.size)

        val config = agentModelUi(catalog, AgentModel.Config("cfg-1"))
        assertEquals("gpt-x", config.label)
        assertFalse(config.fallback)

        val group = agentModelUi(catalog, AgentModel.Group("grp-1"))
        assertTrue(group.group)
        assertEquals("便宜组", group.label)

        val missing = agentModelUi(catalog, AgentModel.Config("gone"))
        assertTrue(missing.fallback)
        assertNull(missing.label)
    }

    @Test
    fun `目录外的能力标签原样显示`() {
        assertEquals("future.tag", AgentCapabilities.summary(listOf("future.tag")))
    }
}
