package com.wangzan101.mika.settings.ui.models

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.GroupMember
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelGroup
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderPresets
import com.wangzan101.mika.settings.RoleChoice
import com.wangzan101.mika.settings.RoleChoices
import com.wangzan101.mika.ui.awaitOne
import com.wangzan101.mika.ui.components.PlainListTheme
import com.wangzan101.mika.ui.theme.MikaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 模型组列表、组编辑页（名称卡片、空成员态、成员精简操作）与统一弹窗测试。 */
@RunWith(AndroidJUnit4::class)
class ModelGroupScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val form = AddForm.of(ProviderPresets.all.first())
    private val ds = Provider(
        "p1", "DeepSeek", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com",
        listOf(ListedModel("deepseek-chat"), ListedModel("deepseek-reasoner")),
    )
    private val qw = Provider(
        "p2", "通义千问", ProviderConfig.Kind.OpenAiCompat, "https://dashscope.aliyuncs.com/compatible-mode/v1",
        listOf(ListedModel("qwen-max")),
    )
    private val cChat = ProviderConfig("c1", ds.kind, ds.baseUrl, "deepseek-chat", caps, ds.name, ds.id)
    private val cReasoner = ProviderConfig("c2", ds.kind, ds.baseUrl, "deepseek-reasoner", caps, ds.name, ds.id)
    private val cQwen = ProviderConfig("c3", qw.kind, qw.baseUrl, "qwen-max", caps, qw.name, qw.id)

    private fun ui(
        providers: List<Provider> = listOf(ds, qw),
        configs: List<ProviderConfig> = listOf(cChat, cReasoner, cQwen),
        roles: RoleChoices = RoleChoices(),
        groups: List<ModelGroup> = emptyList(),
    ) = ModelSetupUi(form, providers = providers, configs = configs, roles = roles, groups = groups)

    @Test fun emptyGroupsListShowsEmptyGuidanceAndOpensNewGroup() {
        var openedNew = false
        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupsScreen(ui(), onBack = {}, onNew = { openedNew = true }, onEdit = {})
                }
            }
        }
        compose.onNodeWithTag("groups-empty").assertIsDisplayed()
        compose.onNodeWithTag("groups-new").performScrollTo().performClick()
        assertTrue(openedNew)
    }

    @Test fun populatedGroupsListShowsRoleUsageAndOpensEditor() {
        val g1 = ModelGroup("g1", "主力兜底", members = listOf(GroupMember("c1"), GroupMember("c2")))
        val g2 = ModelGroup("g2", "轻量备用", members = listOf(GroupMember("c3")))
        var edited: String? = null
        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupsScreen(
                        ui(roles = RoleChoices(mainGroup = "g1", light = RoleChoice.Group("g2")), groups = listOf(g1, g2)),
                        onBack = {}, onNew = {}, onEdit = { edited = it },
                    )
                }
            }
        }
        compose.onNodeWithTag("groups-empty").assertDoesNotExist()
        compose.onNodeWithText("主力兜底").assertIsDisplayed()
        compose.onNodeWithText("用作 主模型").assertIsDisplayed()
        compose.onNodeWithText("2 个模型").assertIsDisplayed()
        compose.onNodeWithText("用作 轻量模型").assertIsDisplayed()
        compose.onNodeWithTag("group-row-g2").performScrollTo().performClick()
        assertEquals("g2", edited)
    }

    @Test fun editorShowsEmptyMembersStateUntilFirstMemberIsAdded() {
        var saved: ModelGroup? = null
        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupEditorScreen(
                        ui(), groupId = null, onBack = {},
                        onSave = { saved = it; true },
                        onDelete = {},
                        ensureConfig = { pid, m ->
                            when (pid to m) {
                                ds.id to "deepseek-chat" -> cChat.id
                                qw.id to "qwen-max" -> cQwen.id
                                else -> null
                            }
                        },
                    )
                }
            }
        }
        compose.onNodeWithTag("group-members-empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("group-save").performScrollTo().assertIsNotEnabled()

        compose.onNodeWithTag("group-name").performScrollTo().performTextInput("主力组")
        compose.onNodeWithTag("group-save").performScrollTo().assertIsNotEnabled()

        compose.onNodeWithTag("group-add-member").performScrollTo().performClick()
        compose.onNodeWithTag("group-add-option-p1-deepseek-chat").performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("group-members-empty").assertDoesNotExist()
        compose.onNodeWithTag("group-member-0").performScrollTo().assertIsDisplayed()
        // 只有一个成员时不显示多余的上移/下移按钮
        compose.onNodeWithTag("group-up-0").assertDoesNotExist()
        compose.onNodeWithTag("group-down-0").assertDoesNotExist()
        compose.onNodeWithTag("group-context-0").assertIsDisplayed()
        compose.onNodeWithTag("group-remove-0").assertIsDisplayed()
        compose.onNodeWithTag("group-save").performScrollTo().assertIsEnabled()

        // 清空名称后不可保存
        compose.onNodeWithTag("group-name-clear").performScrollTo().performClick()
        compose.onNodeWithTag("group-save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("group-name").performScrollTo().performTextReplacement("主力组")
        compose.onNodeWithTag("group-save").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("主力组", saved?.name)
            assertEquals(listOf("c1"), saved?.members?.map { it.configId })
        }
    }

    @Test fun editorReordersTogglesOpensContextAndRemovesMembers() {
        val g = ModelGroup("g1", "双备援", members = listOf(GroupMember("c1"), GroupMember("c3")))
        var saved: ModelGroup? = null
        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupEditorScreen(
                        ui(groups = listOf(g)), groupId = "g1", onBack = {},
                        onSave = { saved = it; true },
                        onDelete = {},
                        ensureConfig = { _, _ -> null },
                    )
                }
            }
        }
        compose.onNodeWithTag("group-up-0").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("group-down-0").assertIsEnabled()
        compose.onNodeWithTag("group-up-1").performScrollTo().assertIsEnabled().performClick()
        compose.onNode(hasText("qwen-max") and hasAnyAncestor(hasTestTag("group-member-0"))).assertIsDisplayed()

        compose.onNodeWithTag("group-member-toggle-1").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithTag("group-member-toggle-1").assertIsOff()

        compose.onNodeWithTag("group-context-0").performScrollTo().performClick()
        compose.onNodeWithTag("group-context-window").assertIsDisplayed()
        compose.awaitOne(ModelsCopy.CANCEL, inDialog = true).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("group-remove-1").performScrollTo().performClick()
        compose.onNodeWithTag("group-member-1").assertDoesNotExist()

        compose.onNodeWithTag("group-save").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("c3"), saved?.members?.map { it.configId })
        }
    }

    @Test fun addMemberDialogFiltersManyModelsAndHidesExhaustedProviders() {
        val many = Provider(
            "p-big", "Big", ProviderConfig.Kind.OpenAiCompat, "https://api.big.test/v1",
            (1..10).map { ListedModel("model-$it") },
        )
        val single = Provider(
            "p-small", "Small", ProviderConfig.Kind.OpenAiCompat, "https://api.small.test/v1",
            listOf(ListedModel("only-one")),
        )
        val cfgOnly = ProviderConfig("c-only", single.kind, single.baseUrl, "only-one", caps, single.name, single.id)
        val group = ModelGroup("g1", "过滤测试", members = listOf(GroupMember("c-only")))

        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupEditorScreen(
                        ui(providers = listOf(single, many), configs = listOf(cfgOnly), groups = listOf(group)),
                        groupId = "g1", onBack = {}, onSave = { true }, onDelete = {}, ensureConfig = { _, _ -> null },
                    )
                }
            }
        }
        compose.onNodeWithTag("group-add-member").performScrollTo().performClick()
        // Small 的唯一模型已在组里,不再出现悬空的服务商标题
        compose.onNode(hasText("Small") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        compose.onNodeWithTag("group-member-filter").performTextInput("model-10")
        compose.onNodeWithTag("group-add-option-p-big-model-10").assertIsDisplayed()
        compose.onNodeWithTag("group-add-option-p-big-model-1").assertDoesNotExist()

        compose.onNodeWithTag("group-member-filter").performTextReplacement("missing")
        compose.onNodeWithTag("group-member-no-match").assertIsDisplayed()
        compose.onNodeWithTag("group-member-filter-clear").performClick()
        compose.onNodeWithTag("group-add-option-p-big-model-1").assertIsDisplayed()
    }

    @Test fun addMemberDialogShowsEmptyStateWhenEveryModelIsAlreadyAdded() {
        val single = Provider(
            "p-small", "Small", ProviderConfig.Kind.OpenAiCompat, "https://api.small.test/v1",
            listOf(ListedModel("only-one")),
        )
        val cfgOnly = ProviderConfig("c-only", single.kind, single.baseUrl, "only-one", caps, single.name, single.id)
        val group = ModelGroup("g1", "已满", members = listOf(GroupMember("c-only")))

        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupEditorScreen(
                        ui(providers = listOf(single), configs = listOf(cfgOnly), groups = listOf(group)),
                        groupId = "g1", onBack = {}, onSave = { true }, onDelete = {}, ensureConfig = { _, _ -> null },
                    )
                }
            }
        }
        compose.onNodeWithTag("group-add-member").performScrollTo().performClick()
        compose.onNodeWithTag("group-member-all-added").assertIsDisplayed()
    }

    @Test fun deleteGroupRequiresDialogConfirmation() {
        val g = ModelGroup("g1", "旧组", members = listOf(GroupMember("c1")))
        val deleted = mutableListOf<String>()
        var backs = 0
        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    ModelGroupEditorScreen(
                        ui(groups = listOf(g)), groupId = "g1",
                        onBack = { backs++ }, onSave = { true },
                        onDelete = { deleted += it }, ensureConfig = { _, _ -> null },
                    )
                }
            }
        }
        compose.onNodeWithTag("group-delete").performScrollTo().performClick()
        compose.awaitOne(ModelsCopy.groupDeleteTitle("旧组"), inDialog = true).assertIsDisplayed()
        compose.awaitOne(ModelsCopy.CANCEL, inDialog = true).performClick()
        compose.runOnIdle {
            assertTrue(deleted.isEmpty())
            assertEquals(0, backs)
        }

        compose.onNodeWithTag("group-delete").performScrollTo().performClick()
        compose.onNodeWithTag("group-confirm-delete").performClick()
        compose.runOnIdle {
            assertEquals(listOf("g1"), deleted)
            assertEquals(1, backs)
        }
    }
}
