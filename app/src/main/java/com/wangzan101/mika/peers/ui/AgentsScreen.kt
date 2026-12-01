package com.wangzan101.mika.peers.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peers.AgentCapabilities
import com.wangzan101.mika.peers.PeerPrefs
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 我的智能体页（P0）：内置 chief agent「Mika」+ 自定义 agent 列表，
 * 点击进入编辑页，顶部「创建智能体」新建。
 */
@Composable
fun AgentsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { PeerPrefs.get(context) }
    var agents by remember { mutableStateOf(prefs.agents()) }
    var editing by remember { mutableStateOf<AgentProfile?>(null) }
    var creating by remember { mutableStateOf(false) }

    val edit = editing
    if (creating) {
        AgentEditScreen(
            existing = null,
            onBack = { creating = false },
            onChanged = { agents = prefs.agents() },
        )
        return
    }
    if (edit != null) {
        AgentEditScreen(
            existing = edit,
            onBack = { editing = null },
            onChanged = { agents = prefs.agents() },
        )
        return
    }

    SubPage(stringResource(R.string.agents_title), onBack) {
        GroupCard {
            ListRow(
                MikaIcons.Plus,
                stringResource(R.string.agents_create),
                first = true,
                onClick = { creating = true },
            ) { RowChevron() }
        }

        GroupLabel(stringResource(R.string.agents_list))
        GroupCard {
            agents.forEachIndexed { index, agent ->
                ListRow(
                    MikaIcons.Spark,
                    agent.displayName,
                    agent.persona,
                    first = index == 0,
                    onClick = { editing = agent },
                ) {
                    if (agent.agentId == PeerPrefs.CHIEF_AGENT_ID) {
                        RowValue(stringResource(R.string.agents_chief), ValueTone.Ok)
                    } else {
                        RowValue(
                            agent.capabilities.joinToString(" · ") { AgentCapabilities.label(it.tag) },
                            ValueTone.Plain,
                        )
                    }
                    RowChevron()
                }
            }
        }
    }
}
