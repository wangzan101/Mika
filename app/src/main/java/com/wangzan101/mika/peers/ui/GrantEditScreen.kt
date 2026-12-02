package com.wangzan101.mika.peers.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.GrantScope
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 我给这位好友在我的某个 agent 上的授权：等级、App 范围、联网。保存即生效（旧条作废留痕），
 * 用到旧授权的进行中会话随即结束；撤销后对方就不能再用这个 agent。改完把新名片推给对方（对方据此显示自己的权限）。
 */
@Composable
fun GrantEditScreen(contact: Contact, agent: AgentProfile, onBack: () -> Unit) {
    val runtime = (LocalContext.current.applicationContext as MikaApp).peers
    val scope = rememberCoroutineScope()
    val current = runtime.store.activeGrantFor(agent.agentId, contact.identityId)
    var draft by remember {
        mutableStateOf(current?.let { GrantDraft(it.level, if (it.level == GrantLevel.FULL) it.scope.apps else it.scope.apps.orEmpty(), it.scope.network) } ?: GrantDraft.DEFAULT)
    }

    SubPage("${agent.displayName} · ${contact.displayName}", onBack) {
        GroupCard {
            ListRow(MikaIcons.Spark, agent.displayName, agent.persona, first = true)
        }
        GrantEditor(draft, { draft = it }, operatesApps = CapabilityTags.APP_OPERATE in agent.capabilities)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MikaButton(stringResource(R.string.peers_grant_save), onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val now = System.currentTimeMillis()
                        val scopeApps = if (draft.level == GrantLevel.FULL) draft.apps else draft.apps.orEmpty()
                        runtime.store.putGrant(Grant(
                            friendId = contact.identityId, agentId = agent.agentId, level = draft.level,
                            scope = (current?.scope ?: GrantScope()).copy(apps = scopeApps, network = draft.network),
                            createdAtMillis = now,
                        ), now)
                    }
                    runtime.grantsChanged()
                    onBack()
                }
            }, modifier = Modifier.fillMaxWidth())
            if (current != null) {
                MikaButton(stringResource(R.string.peers_grant_revoke), onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runtime.store.revokeGrants(System.currentTimeMillis()) { it.friendId == contact.identityId && it.agentId == agent.agentId }
                        }
                        runtime.grantsChanged()
                        onBack()
                    }
                }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.Secondary)
            }
        }
    }
}
