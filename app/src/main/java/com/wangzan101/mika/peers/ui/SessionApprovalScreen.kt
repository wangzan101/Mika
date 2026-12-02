package com.wangzan101.mika.peers.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.session.PeerSession
import com.wangzan101.mika.peer.session.SessionDirection
import com.wangzan101.mika.peer.session.SessionState
import com.wangzan101.mika.peers.session.PeerSessionHub
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.launch

/**
 * 盖在任何页面上的好友请求：有待批准的请求（且这次打开 App 后没点过「稍后」）就整页弹出确认页。
 * 放在 MainActivity 的根上；好友功能关着时什么也不做。
 */
@Composable
fun PeerRequestsOverlay() {
    val context = LocalContext.current
    if (!FeatureFlags.get(context).peers()) return
    val hub = (context.applicationContext as MikaApp).peers.sessions
    val sessions by hub.sessions.collectAsState()
    var later by remember { mutableStateOf(emptySet<String>()) }
    val pending = sessions.filter { it.direction == SessionDirection.INCOMING && it.state == SessionState.PENDING_APPROVAL && it.sid !in later }
        .minByOrNull { it.requestedAt } ?: return
    Dialog(onDismissRequest = { later = later + pending.sid }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SessionApprovalScreen(pending, onClose = { later = later + pending.sid })
    }
}

/**
 * 确认页：谁、要用哪个 agent、首条消息；主人定等级、App 范围、联网与会话时长后批准（批准即开始）或拒绝。
 * 默认值取这位好友在这个 agent 上现有的授权（没有就是「可读、不开放 App、不联网」）。
 */
@Composable
fun SessionApprovalScreen(session: PeerSession, onClose: () -> Unit) {
    val runtime = (LocalContext.current.applicationContext as MikaApp).peers
    val scope = rememberCoroutineScope()
    val contact = runtime.store.contactById(session.friendId)
    val agent = runtime.store.agentById(session.agentId)
    val current = runtime.store.activeGrantFor(session.agentId, session.friendId)
    var draft by remember {
        mutableStateOf(current?.let { GrantDraft(it.level, if (it.level == GrantLevel.FULL) it.scope.apps else it.scope.apps.orEmpty(), it.scope.network) } ?: GrantDraft.DEFAULT)
    }
    var leaseMs by remember { mutableStateOf(current?.scope?.defaultLeaseMs ?: PeerSessionHub.DEFAULT_LEASE_MS) }
    var busy by remember { mutableStateOf(false) }

    SubPage(stringResource(R.string.peers_approve_title), onClose) {
        GroupCard {
            ListRow(MikaIcons.Person, contact?.displayName ?: session.friendId.short(), session.friendId.short(), first = true)
            ListRow(MikaIcons.Spark, agent?.displayName ?: session.agentName.orEmpty(), agent?.persona)
        }
        GroupLabel(stringResource(R.string.peers_approve_message))
        GroupCard {
            Text(session.firstMessage, Modifier.fillMaxWidth().padding(16.dp), style = MikaType.Body, color = MikaTheme.colors.ink)
        }

        GrantEditor(draft, { draft = it }, operatesApps = agent?.capabilities?.contains(CapabilityTags.APP_OPERATE) == true)

        GroupLabel(stringResource(R.string.peers_lease))
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in LEASE_OPTIONS) {
                MikaButton(
                    leaseLabel(option),
                    onClick = { leaseMs = option },
                    modifier = Modifier.weight(1f),
                    kind = if (leaseMs == option) ButtonKind.Primary else ButtonKind.Secondary,
                    size = ButtonSize.Medium,
                )
            }
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MikaButton(stringResource(R.string.peers_approve), onClick = {
                if (busy) return@MikaButton
                busy = true
                scope.launch {
                    runtime.sessions.approve(session.sid, draft.level, draft.apps, draft.network, leaseMs)
                    busy = false
                    onClose()
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !busy && agent != null)
            MikaButton(stringResource(R.string.peers_deny), onClick = {
                scope.launch { runtime.sessions.deny(session.sid); onClose() }
            }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.Secondary, enabled = !busy)
            MikaButton(stringResource(R.string.peers_later), onClick = onClose, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.Text)
        }
    }
}

private val LEASE_OPTIONS = listOf(30 * 60_000L, 60 * 60_000L, 2 * 60 * 60_000L, 4 * 60 * 60_000L)

@Composable
fun leaseLabel(ms: Long): String {
    val minutes = (ms / 60_000L).toInt()
    return if (minutes < 60) stringResource(R.string.peers_lease_minutes, minutes) else stringResource(R.string.peers_lease_hours, minutes / 60)
}
