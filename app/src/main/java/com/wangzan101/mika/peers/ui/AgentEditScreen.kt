package com.wangzan101.mika.peers.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ui.MainModelCatalog
import com.wangzan101.mika.chat.ui.MainModelSheet
import com.wangzan101.mika.chat.ui.MainModelUi
import com.wangzan101.mika.chat.ui.ProviderMainModelCatalog
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peers.AgentCapabilities
import com.wangzan101.mika.peers.toAgentModel
import com.wangzan101.mika.peers.toChoice
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SelectChip
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 创建 / 编辑一个 agent。人格简介对好友公开；system prompt 私有；能力只存标签；
 * 模型从模型设置里已有的模型与模型组中选（不出现任何 Key 输入）。
 * 主管「Mika」只能改人格简介：名字、提示词、能力与模型固定跟随 App。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentEditScreen(
    existing: AgentProfile?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MikaApp
    val store = app.peers.store
    val scope = rememberCoroutineScope()
    val isChief = existing?.isChief == true
    var name by remember { mutableStateOf(existing?.displayName ?: "") }
    var persona by remember { mutableStateOf(existing?.persona ?: "") }
    var prompt by remember { mutableStateOf(existing?.systemPrompt?.takeUnless { isChief } ?: "") }
    var caps by remember { mutableStateOf(existing?.capabilities?.toSet() ?: emptySet()) }
    var model by remember { mutableStateOf(existing?.model ?: AgentModel.FollowApp) }
    var pickingModel by remember { mutableStateOf(false) }
    val catalog = remember { ProviderMainModelCatalog(app.providers) }
    val modelUi = agentModelUi(catalog, model)

    fun persist(action: () -> Unit, done: Int) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching(action).isSuccess }
            if (ok) app.peers.profileChanged()   // 在线好友马上拿到新名片
            Toast.makeText(context, if (ok) done else R.string.agents_save_failed, Toast.LENGTH_SHORT).show()
            if (ok) onBack()
        }
    }

    fun save() {
        val trimmedPersona = persona.trim()
        val now = System.currentTimeMillis()
        val profile = if (existing != null && isChief) {
            if (trimmedPersona.isBlank()) null else existing.copy(persona = trimmedPersona, updatedAtMillis = now)
        } else {
            val trimmedName = name.trim()
            val trimmedPrompt = prompt.trim()
            // 目录里的按目录顺序，目录外的（新版本或旧数据里的标签）原样留着
            val tags = AgentCapabilities.catalog.filter { it in caps } + caps.filterNot { it in AgentCapabilities.catalog }
            if (trimmedName.isBlank() || trimmedPersona.isBlank() || trimmedPrompt.isBlank()) {
                null
            } else {
                AgentProfile(
                    agentId = existing?.agentId ?: AgentId(),
                    displayName = trimmedName,
                    persona = trimmedPersona,
                    systemPrompt = trimmedPrompt,
                    capabilities = tags,
                    model = model,
                    createdAtMillis = existing?.createdAtMillis ?: now,
                    updatedAtMillis = now,
                )
            }
        }
        if (profile == null) {
            Toast.makeText(context, R.string.agents_save_failed, Toast.LENGTH_SHORT).show()
            return
        }
        persist({ store.saveAgent(profile) }, R.string.agents_saved)
    }

    val followApp = stringResource(R.string.agents_follow_app)
    SubPage(existing?.displayName ?: stringResource(R.string.agents_create), onBack) {
        GroupLabel(stringResource(R.string.agents_name))
        GroupCard {
            if (isChief) {
                ListRow(null, name, first = true)
            } else {
                InputRow(stringResource(R.string.agents_name), name, { name = it }, stringResource(R.string.agents_name_hint), first = true)
            }
        }

        GroupLabel(stringResource(R.string.agents_persona))
        GroupCard {
            InputRow(stringResource(R.string.agents_persona), persona, { persona = it }, stringResource(R.string.agents_persona_hint), first = true)
        }

        GroupLabel(stringResource(R.string.agents_prompt))
        GroupCard {
            if (isChief) {
                ListRow(null, stringResource(R.string.agents_prompt), first = true) { RowValue(followApp) }
            } else {
                InputRow(stringResource(R.string.agents_prompt), prompt, { prompt = it }, stringResource(R.string.agents_prompt_hint), first = true)
            }
        }

        GroupLabel(stringResource(R.string.agents_capabilities))
        GroupCard {
            if (isChief) {
                ListRow(null, AgentCapabilities.summary(AgentCapabilities.catalog), first = true)
            } else {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AgentCapabilities.catalog.forEach { tag ->
                        SelectChip(
                            text = AgentCapabilities.label(tag),
                            selected = tag in caps,
                            onClick = { caps = if (tag in caps) caps - tag else caps + tag },
                        )
                    }
                }
            }
        }

        GroupLabel(stringResource(R.string.agents_model))
        GroupCard {
            ListRow(
                MikaIcons.Spark,
                stringResource(R.string.agents_model),
                detail = if (modelUi.fallback) stringResource(R.string.agents_model_missing) else null,
                detailColor = MikaTheme.colors.warn,
                first = true,
                onClick = if (isChief) null else ({ pickingModel = true }),
            ) {
                RowValue(if (model == AgentModel.FollowApp || modelUi.fallback) followApp else modelUi.label.orEmpty())
                if (!isChief) RowChevron()
            }
        }

        GroupCard {
            ListRow(MikaIcons.Check, stringResource(R.string.agents_save), first = true, onClick = ::save)
            if (existing != null && !isChief) {
                ListRow(
                    MikaIcons.Trash,
                    stringResource(R.string.agents_delete),
                    onClick = { persist({ store.deleteAgent(existing.agentId) }, R.string.agents_deleted) },
                )
            }
        }
    }

    if (pickingModel) {
        MainModelSheet(
            ui = modelUi,
            onPick = { choice: ModelChoice? -> model = choice.toAgentModel() },
            onMore = null,
            onDismiss = { pickingModel = false },
            title = stringResource(R.string.agents_model_sheet_title),
            note = stringResource(R.string.agents_model_sheet_note),
            unavailable = stringResource(R.string.agents_model_missing),
        )
    }
}

/** 模型面板的状态：只列现在能用的模型与模型组；引用的配置已不存在时 [MainModelUi.fallback] 为 true（运行时改用主模型）。 */
internal fun agentModelUi(catalog: MainModelCatalog, model: AgentModel): MainModelUi {
    val choice = model.toChoice()
    return MainModelUi(
        available = true,
        override = choice,
        label = choice?.let(catalog::label),
        group = choice is ModelChoice.Group,
        fallback = choice != null && catalog.usable(choice) == null,
        globalLabel = catalog.globalLabel(),
        options = catalog.options(),
    )
}
