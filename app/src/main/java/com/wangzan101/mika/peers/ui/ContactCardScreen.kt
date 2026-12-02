package com.wangzan101.mika.peers.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.GrantContext
import com.wangzan101.mika.peers.AgentCapabilities
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 好友名片页：身份 ID、是否在线、对方 agent 的公开快照（名字、人格简介、能力标签按本机语言显示；
 * system prompt 与模型选择不公开）。「删除好友」先确认：撤销给他的授权、断开、换本机在线标签密钥。
 */
@Composable
fun ContactCardScreen(
    contact: Contact,
    online: Boolean,
    onBack: () -> Unit,
    onOpenChat: (AgentRef) -> Unit = {},
    onEditGrant: (AgentProfile) -> Unit = {},
) {
    val runtime = (LocalContext.current.applicationContext as MikaApp).peers
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val myAgents by runtime.store.agents.collectAsState()
    val grants by runtime.store.grants.collectAsState()
    val busy by runtime.sessions.agentStatus.collectAsState()

    SubPage(contact.displayName, onBack) {
        GroupLabel(stringResource(R.string.peers_identity_id))
        GroupCard {
            ListRow(MikaIcons.Key, contact.identityId.short(), contact.identityId.value, first = true) {
                if (online) RowValue(stringResource(R.string.peers_online), ValueTone.Ok)
            }
        }

        GroupLabel(stringResource(R.string.peers_agents))
        GroupCard {
            if (contact.agents.isEmpty()) {
                ListRow(MikaIcons.Spark, stringResource(R.string.peers_no_agents), first = true)
            } else {
                // 点一下和对方的这个 agent 会话（对方批准后开始）；右边是我在对方那里的权限与它忙不忙
                contact.agents.forEachIndexed { index, agent ->
                    val mine = contact.grantsToMe.firstOrNull { it.agentId == agent.agentId.value }
                    val status = busy[contact.identityId to agent.agentId.value]
                    ListRow(
                        MikaIcons.Spark, agent.displayName,
                        listOf(agent.persona, AgentCapabilities.summary(agent.capabilities)).filter { it.isNotBlank() }.joinToString("\n"),
                        first = index == 0,
                        onClick = { onOpenChat(agent) },
                    ) {
                        RowValue(
                            if (status?.busy == true) stringResource(R.string.peers_agent_busy, status.waiting) else levelName(mine?.level),
                            if (mine != null) ValueTone.Ok else ValueTone.Plain,
                        )
                        RowChevron()
                    }
                }
            }
        }

        // 我给 TA 的授权：按我的每个 agent 显示等级，点开修改或撤销
        GroupLabel(stringResource(R.string.peers_grants_given))
        GroupCard {
            myAgents.forEachIndexed { index, agent ->
                val g = grants.firstOrNull { it.active && it.friendId == contact.identityId && it.agentId == agent.agentId && it.context == GrantContext.DIRECT }
                ListRow(MikaIcons.Shield, agent.displayName, first = index == 0, onClick = { onEditGrant(agent) }) {
                    RowValue(g?.let { levelName(it.level.name) } ?: stringResource(R.string.peers_grant_none), if (g != null) ValueTone.Ok else ValueTone.Plain)
                    RowChevron()
                }
            }
        }

        GroupCard {
            ListRow(
                MikaIcons.Trash,
                stringResource(R.string.peers_delete_friend),
                first = true,
                titleColor = MikaTheme.colors.warn,
                onClick = { confirmDelete = true },
            )
        }
    }

    if (confirmDelete) {
        MikaDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.peers_delete_friend)) },
            text = { Text(stringResource(R.string.peers_delete_friend_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { runtime.unfriend(contact.identityId) } }
                        onBack()
                    }
                }) { Text(stringResource(R.string.peers_delete_friend)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
