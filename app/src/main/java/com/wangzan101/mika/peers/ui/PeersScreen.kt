package com.wangzan101.mika.peers.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peers.store.IdentityVault
import com.wangzan101.mika.peers.store.PeerProfile
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 好友页：我的身份（短码，点一下复制完整 ID）、昵称、「让好友找到我」；加好友；好友列表（在线的标「在线」）。
 * 身份读不出来时显示「身份不可用」，只给「重置身份」（原有好友全部失效，先确认），绝不自动换新。
 */
@Composable
fun PeersScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime = (context.applicationContext as MikaApp).peers
    val contacts by runtime.store.contacts.collectAsState()
    val profile by runtime.store.profile.collectAsState()
    val node by runtime.node.collectAsState()
    val online = (node?.online ?: remember { MutableStateFlow(emptySet<IdentityId>()) }).collectAsState().value
    var selected by remember { mutableStateOf<IdentityId?>(null) }
    var chatWith by remember { mutableStateOf<Pair<IdentityId, AgentId>?>(null) }
    var editingGrant by remember { mutableStateOf<Pair<IdentityId, AgentId>?>(null) }
    val sessions by runtime.sessions.sessions.collectAsState()
    var adding by remember { mutableStateOf(false) }
    var identity by remember { mutableStateOf<IdentityVault.State?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var editingNickname by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { identity = withContext(Dispatchers.IO) { runtime.identity() } }

    if (adding) {
        AddFriendScreen(onBack = { adding = false })
        return
    }
    chatWith?.let { (id, agentId) ->
        val contact = contacts.firstOrNull { it.identityId == id }
        val agent = contact?.agents?.firstOrNull { it.agentId == agentId }
        if (contact != null && agent != null) {
            PeerChatScreen(contact, agent, online = id in online, onBack = { chatWith = null })
            return
        }
    }
    editingGrant?.let { (id, agentId) ->
        val contact = contacts.firstOrNull { it.identityId == id }
        val agent = runtime.store.agentById(agentId)
        if (contact != null && agent != null) {
            GrantEditScreen(contact, agent, onBack = { editingGrant = null })
            return
        }
    }
    selected?.let { id ->
        val contact = contacts.firstOrNull { it.identityId == id }
        if (contact != null) {
            ContactCardScreen(
                contact, online = id in online, onBack = { selected = null },
                onOpenChat = { agent -> chatWith = id to agent.agentId },
                onEditGrant = { agent -> editingGrant = id to agent.agentId },
            )
            return
        }
    }

    SubPage(stringResource(R.string.peers_title), onBack) {
        GroupLabel(stringResource(R.string.peers_identity))
        GroupCard {
            when (val state = identity) {
                null -> ListRow(MikaIcons.Key, stringResource(R.string.peers_identity_id), first = true)
                is IdentityVault.State.Ready -> ListRow(
                    MikaIcons.Key,
                    stringResource(R.string.peers_identity_id),
                    state.identity.id.short(),
                    first = true,
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("identity", state.identity.id.value))
                        Toast.makeText(context, R.string.peers_identity_copied, Toast.LENGTH_SHORT).show()
                    },
                ) { RowChevron() }
                is IdentityVault.State.Unreadable -> {
                    ListRow(
                        MikaIcons.Shield,
                        stringResource(R.string.peers_identity_unavailable),
                        stringResource(R.string.peers_identity_unavailable_body),
                        first = true,
                        titleColor = MikaTheme.colors.warn,
                    )
                    ListRow(MikaIcons.Refresh, stringResource(R.string.peers_identity_reset), onClick = { confirmReset = true }) { RowChevron() }
                }
            }
            ListRow(MikaIcons.Edit, stringResource(R.string.peers_nickname), note = stringResource(R.string.peers_nickname_hint), onClick = { editingNickname = true }) {
                RowValue(profile.nickname)
                RowChevron()
            }
            ListRow(
                MikaIcons.Globe,
                stringResource(R.string.peers_discoverable),
                note = stringResource(R.string.peers_discoverable_sub),
                onClick = { scope.launch(Dispatchers.IO) { runtime.setDiscoverable(!profile.discoverable) } },
            ) {
                MikaSwitch(profile.discoverable, { on -> scope.launch(Dispatchers.IO) { runtime.setDiscoverable(on) } })
            }
        }

        GroupCard {
            ListRow(
                MikaIcons.Plus,
                stringResource(R.string.peers_add_friend),
                first = true,
                onClick = if (identity is IdentityVault.State.Ready) ({ adding = true }) else null,
            ) { RowChevron() }
        }

        PeerSessionsSection(sessions, contacts, onOpenChat = { id, agentId -> chatWith = id to agentId })

        GroupLabel(stringResource(R.string.peers_title))
        GroupCard {
            if (contacts.isEmpty()) {
                ListRow(MikaIcons.Person, stringResource(R.string.peers_empty), stringResource(R.string.peers_empty_hint), first = true)
            } else {
                contacts.forEachIndexed { index, contact ->
                    ListRow(MikaIcons.Person, contact.displayName, contact.identityId.short(), first = index == 0, onClick = { selected = contact.identityId }) {
                        if (contact.identityId in online) {
                            RowValue(stringResource(R.string.peers_online), ValueTone.Ok)
                        } else {
                            RowValue(
                                if (contact.agents.isEmpty()) stringResource(R.string.peers_no_agents)
                                else stringResource(R.string.peers_agent_count, contact.agents.size),
                                ValueTone.Plain,
                            )
                        }
                        RowChevron()
                    }
                }
            }
        }
    }

    if (editingNickname) {
        var text by remember { mutableStateOf(profile.nickname) }
        MikaDialog(
            onDismissRequest = { editingNickname = false },
            title = { Text(stringResource(R.string.peers_nickname)) },
            text = {
                MikaTextField(
                    value = text,
                    onValueChange = { if (it.codePointCount(0, it.length) <= PeerProfile.MAX_NICKNAME) text = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = text.trim()
                    if (name.isNotEmpty()) {
                        editingNickname = false
                        scope.launch(Dispatchers.IO) {
                            runCatching { runtime.store.setNickname(name) }.onSuccess { runtime.profileChanged() }
                        }
                    }
                }) { Text(stringResource(R.string.agents_save)) }
            },
            dismissButton = { TextButton(onClick = { editingNickname = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmReset) {
        MikaDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.peers_identity_reset)) },
            text = { Text(stringResource(R.string.peers_identity_reset_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    scope.launch {
                        identity = withContext(Dispatchers.IO) {
                            runCatching { IdentityVault.State.Ready(runtime.vault.reset()) }.getOrElse { runtime.identity() }
                        }
                        if (identity is IdentityVault.State.Ready) {
                            runtime.identityReset()
                            Toast.makeText(context, R.string.peers_identity_reset_done, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(stringResource(R.string.peers_identity_reset)) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
