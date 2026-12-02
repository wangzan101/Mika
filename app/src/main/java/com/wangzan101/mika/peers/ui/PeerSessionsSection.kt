package com.wangzan101.mika.peers.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.session.EndReason
import com.wangzan101.mika.peer.session.PeerSession
import com.wangzan101.mika.peer.session.SessionDirection
import com.wangzan101.mika.peer.session.SessionState
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.theme.MikaIcons
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * 好友页上的「会话」：别人在用我的 agent（等我批准的、进行中的——可延长 30 分钟或结束），和我发起、还没结束的。
 * 没有就不显示。
 */
@Composable
fun PeerSessionsSection(sessions: List<PeerSession>, contacts: List<Contact>, onOpenChat: (IdentityId, AgentId) -> Unit) {
    val live = sessions.filter { !it.ended }.sortedByDescending { it.requestedAt }
    if (live.isEmpty()) return
    val hub = (LocalContext.current.applicationContext as MikaApp).peers.sessions
    val scope = rememberCoroutineScope()
    var approving by remember { mutableStateOf<String?>(null) }
    fun name(id: IdentityId) = contacts.firstOrNull { it.identityId == id }?.displayName ?: id.short()

    GroupLabel(stringResource(R.string.peers_sessions))
    GroupCard {
        live.forEachIndexed { index, s ->
            val first = index == 0
            when {
                s.direction == SessionDirection.INCOMING && s.state == SessionState.PENDING_APPROVAL ->
                    ListRow(MikaIcons.Bell, "${name(s.friendId)} · ${s.agentName.orEmpty()}", stringResource(R.string.peers_session_pending),
                        first = first, onClick = { approving = s.sid }) { RowChevron() }
                s.direction == SessionDirection.INCOMING ->
                    ListRow(MikaIcons.Clock, "${name(s.friendId)} · ${s.agentName.orEmpty()}",
                        stringResource(R.string.peers_session_until, s.leaseEndsAt?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }.orEmpty()),
                        first = first) {
                        MikaButton(stringResource(R.string.peers_session_extend), onClick = { scope.launch { hub.extend(s.sid, EXTEND_MS) } },
                            kind = ButtonKind.Tonal, size = ButtonSize.Small)
                        MikaButton(stringResource(R.string.peers_session_end), onClick = { scope.launch { hub.end(s.sid, EndReason.OWNER_ENDED) } },
                            kind = ButtonKind.Text, size = ButtonSize.Small)
                    }
                else ->
                    ListRow(MikaIcons.Message, "${s.agentName.orEmpty()} · ${name(s.friendId)}",
                        if (s.state == SessionState.PENDING_APPROVAL) stringResource(R.string.peers_chat_waiting_approval, name(s.friendId))
                        else stringResource(R.string.peers_session_until, s.leaseEndsAt?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }.orEmpty()),
                        first = first, onClick = { onOpenChat(s.friendId, s.agentId) }) { RowChevron() }
            }
        }
    }

    approving?.let { sid ->
        val s = sessions.firstOrNull { it.sid == sid && it.state == SessionState.PENDING_APPROVAL }
        if (s == null) approving = null else {
            Dialog(onDismissRequest = { approving = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                SessionApprovalScreen(s, onClose = { approving = null })
            }
        }
    }
}

private const val EXTEND_MS = 30 * 60_000L
