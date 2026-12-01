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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.ModelConfig
import com.wangzan101.mika.peers.AgentCapabilities
import com.wangzan101.mika.peers.PeerPrefs
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.SelectChip
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 创建/编辑一个 agent（P0）。人格简介对好友公开；system prompt 私有。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentEditScreen(
    existing: AgentProfile?,
    onBack: () -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { PeerPrefs.get(context) }
    var name by remember { mutableStateOf(existing?.displayName ?: "") }
    var persona by remember { mutableStateOf(existing?.persona ?: "") }
    var prompt by remember { mutableStateOf(existing?.systemPrompt ?: "") }
    var caps by remember {
        mutableStateOf(existing?.capabilities?.map { it.tag }?.toSet() ?: emptySet())
    }
    var provider by remember { mutableStateOf(existing?.modelConfig?.provider?.takeIf { it != "app-main" } ?: "") }
    var model by remember { mutableStateOf(existing?.modelConfig?.model?.takeIf { it != "app-main" } ?: "") }
    var keyRef by remember { mutableStateOf(existing?.modelConfig?.apiKeyRef?.takeIf { it != "app-main" } ?: "") }

    val isChief = existing?.agentId == PeerPrefs.CHIEF_AGENT_ID

    fun save() {
        val trimmedName = name.trim()
        val trimmedPersona = persona.trim()
        val trimmedPrompt = prompt.trim()
        if (trimmedName.isBlank() || trimmedPersona.isBlank() || trimmedPrompt.isBlank()) {
            Toast.makeText(context, R.string.agents_save_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val now = System.currentTimeMillis()
        val profile = if (existing != null) {
            existing.copy(
                displayName = trimmedName,
                persona = trimmedPersona,
                systemPrompt = trimmedPrompt,
                capabilities = caps.mapNotNull { AgentCapabilities.byTag(it) },
                modelConfig = ModelConfig(provider.trim(), model.trim(), keyRef.trim()),
                updatedAtMillis = now,
            )
        } else {
            AgentProfile(
                agentId = AgentId(),
                ownerId = prefs.identity.id,
                displayName = trimmedName,
                persona = trimmedPersona,
                systemPrompt = trimmedPrompt,
                capabilities = caps.mapNotNull { AgentCapabilities.byTag(it) },
                modelConfig = ModelConfig(provider.trim(), model.trim(), keyRef.trim()),
                createdAtMillis = now,
                updatedAtMillis = now,
            )
        }
        try {
            prefs.saveAgent(profile)
            Toast.makeText(context, R.string.agents_saved, Toast.LENGTH_SHORT).show()
            onChanged()
            onBack()
        } catch (e: IllegalArgumentException) {
            Toast.makeText(context, R.string.agents_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    SubPage(existing?.displayName ?: stringResource(R.string.agents_create), onBack) {
        GroupLabel(stringResource(R.string.agents_name))
        GroupCard {
            InputRow(
                stringResource(R.string.agents_name),
                name,
                { name = it },
                stringResource(R.string.agents_name_hint),
                first = true,
            )
        }

        GroupLabel(stringResource(R.string.agents_persona))
        GroupCard {
            InputRow(
                stringResource(R.string.agents_persona),
                persona,
                { persona = it },
                stringResource(R.string.agents_persona_hint),
                first = true,
            )
        }

        GroupLabel(stringResource(R.string.agents_prompt))
        GroupCard {
            InputRow(
                stringResource(R.string.agents_prompt),
                prompt,
                { prompt = it },
                stringResource(R.string.agents_prompt_hint),
                first = true,
            )
        }

        GroupLabel(stringResource(R.string.agents_capabilities))
        GroupCard {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AgentCapabilities.catalog.forEach { cap ->
                    SelectChip(
                        text = cap.description,
                        selected = cap.tag in caps,
                        onClick = {
                            caps = if (cap.tag in caps) caps - cap.tag else caps + cap.tag
                        },
                    )
                }
            }
        }

        GroupLabel(stringResource(R.string.agents_model))
        GroupCard {
            InputRow(
                stringResource(R.string.agents_provider),
                provider,
                { provider = it },
                stringResource(R.string.agents_model_note),
                first = true,
            )
            InputRow(
                stringResource(R.string.agents_model_name),
                model,
                { model = it },
                stringResource(R.string.agents_model_note),
            )
            InputRow(
                stringResource(R.string.agents_key_ref),
                keyRef,
                { keyRef = it },
                stringResource(R.string.agents_model_note),
            )
        }

        GroupCard {
            ListRow(
                MikaIcons.Check,
                stringResource(R.string.agents_save),
                first = true,
                onClick = ::save,
            )
            if (existing != null && !isChief) {
                ListRow(
                    MikaIcons.Trash,
                    stringResource(R.string.agents_delete),
                    onClick = {
                        prefs.deleteAgent(existing.agentId)
                        Toast.makeText(context, R.string.agents_deleted, Toast.LENGTH_SHORT).show()
                        onChanged()
                        onBack()
                    },
                )
            }
        }
    }
}
