package com.wangzan101.mika.peers.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peers.AgentCapabilities
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 我的智能体页：内置主管「Mika」（始终第一）+ 自定义 agent，点开编辑，顶部「创建智能体」新建。
 * 列表跟着存储变化（[com.wangzan101.mika.peers.store.FilePeerStore.agents]）。
 */
@Composable
fun AgentsScreen(onBack: () -> Unit) {
    val store = (LocalContext.current.applicationContext as MikaApp).peers.store
    val agents by store.agents.collectAsState()
    var editing by remember { mutableStateOf<AgentProfile?>(null) }
    var creating by remember { mutableStateOf(false) }

    if (creating) {
        AgentEditScreen(existing = null, onBack = { creating = false })
        return
    }
    editing?.let { agent ->
        AgentEditScreen(existing = agent, onBack = { editing = null })
        return
    }

    SubPage(stringResource(R.string.agents_title), onBack) {
        GroupCard {
            ListRow(MikaIcons.Plus, stringResource(R.string.agents_create), first = true, onClick = { creating = true }) { RowChevron() }
        }

        GroupLabel(stringResource(R.string.agents_list))
        GroupCard {
            agents.forEachIndexed { index, agent ->
                ListRow(MikaIcons.Spark, agent.displayName, agent.persona, first = index == 0, onClick = { editing = agent }) {
                    if (agent.isChief) {
                        RowValue(stringResource(R.string.agents_chief), ValueTone.Ok)
                    } else {
                        RowValue(AgentCapabilities.summary(agent.capabilities), ValueTone.Plain)
                    }
                    RowChevron()
                }
            }
        }
    }
}
