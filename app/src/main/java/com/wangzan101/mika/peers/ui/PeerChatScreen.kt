package com.wangzan101.mika.peers.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.session.EndReason
import com.wangzan101.mika.peer.session.PeerSession
import com.wangzan101.mika.peer.session.SessionDirection
import com.wangzan101.mika.peer.session.SessionState
import com.wangzan101.mika.peer.wire.ChatOut
import com.wangzan101.mika.peers.session.PeerChatStore
import com.wangzan101.mika.peers.session.PeerLive
import com.wangzan101.mika.peers.session.PeerSessionHub
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * 发起方的会话页：和好友的某个 agent 对话。没有进行中的会话时，发出的第一句就是发起（对方批准后开始）；
 * 进行中可以接着说、回答它的提问、停掉正在做的、结束会话。只看得到对方交回的消息、每一步与流式文字，看不到对方的屏幕。
 */
@Composable
fun PeerChatScreen(contact: Contact, agent: AgentRef, online: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val hub = (context.applicationContext as MikaApp).peers.sessions
    val scope = rememberCoroutineScope()
    val sessions by hub.sessions.collectAsState()
    // 最近的那一次（进行中的优先）
    val session = sessions.filter { it.direction == SessionDirection.OUTGOING && it.friendId == contact.identityId && it.agentId == agent.agentId }
        .maxWithOrNull(compareBy<PeerSession>({ !it.ended }, { it.requestedAt }))
    val entries by (session?.let { hub.chats.entries(it.sid) } ?: remember { MutableStateFlow(emptyList<PeerChatStore.Entry>()) }).collectAsState()
    val live by (session?.let { hub.live(it.sid) } ?: remember { MutableStateFlow(PeerLive()) }).collectAsState()
    var text by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    // 最后一条还没回答的提问：回复默认就是回答它
    val openAsk = entries.lastOrNull { it is PeerChatStore.Entry.Out && it.kind == ChatOut.KIND_ASK } as? PeerChatStore.Entry.Out
    val answered = openAsk != null && entries.indexOf(openAsk) < entries.indexOfLast { it is PeerChatStore.Entry.Mine }
    val grant = contact.grantsToMe.firstOrNull { it.agentId == agent.agentId.value }

    SubPage("${agent.displayName} · ${contact.displayName}", onBack) {
        GroupCard {
            Text(statusLine(session, contact.displayName, online), Modifier.fillMaxWidth().padding(16.dp),
                style = MikaType.Caption, color = MikaTheme.colors.ink3)
            Text(
                stringResource(R.string.peers_their_grant, grant?.let { levelName(it.level) } ?: stringResource(R.string.peers_grant_none)),
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                style = MikaType.Caption, color = MikaTheme.colors.ink3,
            )
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (e in entries) Entry(e)
            if (live.working) LiveBlock(live)
        }

        val active = session?.state == SessionState.ACTIVE
        val pending = session?.state == SessionState.PENDING_APPROVAL
        Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MikaTextField(
                text, { text = it }, Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(if (openAsk != null && !answered && active) R.string.peers_chat_answer_hint else R.string.peers_chat_start_hint, agent.displayName)) },
                enabled = !pending && !sending, minLines = 2,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MikaButton(stringResource(R.string.peers_chat_send), onClick = {
                    val msg = text.trim()
                    if (msg.isEmpty() || sending) return@MikaButton
                    sending = true
                    scope.launch {
                        val ok = if (active && session != null) {
                            hub.say(session.sid, msg, replyToAsk = openAsk?.askId?.takeIf { !answered })
                        } else {
                            when (hub.startOutgoing(contact.identityId, agent.agentId.value, agent.displayName, msg)) {
                                is PeerSessionHub.StartResult.Started -> true
                                else -> false.also { Toast.makeText(context, context.getString(R.string.peers_chat_offline, contact.displayName), Toast.LENGTH_SHORT).show() }
                            }
                        }
                        if (ok) text = ""
                        sending = false
                    }
                }, modifier = Modifier.weight(1f), enabled = !pending && !sending && text.isNotBlank(), size = ButtonSize.Medium)
                if (active && live.working) {
                    MikaButton(stringResource(R.string.peers_chat_stop), onClick = { scope.launch { hub.stopCurrent(session!!.sid) } },
                        kind = ButtonKind.Secondary, size = ButtonSize.Medium)
                }
            }
            if (session != null && !session.ended) {
                MikaButton(stringResource(R.string.peers_chat_end), onClick = { scope.launch { hub.end(session.sid, EndReason.CALLER_ENDED) } },
                    modifier = Modifier.fillMaxWidth(), kind = ButtonKind.Text)
            }
        }
    }
}

@Composable
private fun statusLine(session: PeerSession?, friend: String, online: Boolean): String = when {
    session == null || session.ended && session.endReason == null -> if (online) stringResource(R.string.peers_chat_new) else stringResource(R.string.peers_chat_offline, friend)
    session.state == SessionState.PENDING_APPROVAL -> stringResource(R.string.peers_chat_waiting_approval, friend)
    session.state == SessionState.ACTIVE -> stringResource(R.string.peers_chat_active_until, time(session.leaseEndsAt))
    else -> stringResource(R.string.peers_chat_ended, endReason(session.endReason))
}

@Composable
private fun Entry(e: PeerChatStore.Entry) {
    val c = MikaTheme.colors
    when (e) {
        is PeerChatStore.Entry.Mine -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(e.text, Modifier.widthIn(max = 300.dp).background(c.accent.copy(alpha = 0.14f), RoundedCornerShape(14.dp)).padding(12.dp),
                style = MikaType.Body, color = c.ink)
        }
        is PeerChatStore.Entry.Out -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            Column(Modifier.widthIn(max = 320.dp).background(c.surface, RoundedCornerShape(14.dp)).padding(12.dp)) {
                if (e.kind == ChatOut.KIND_ASK) Text(stringResource(R.string.peers_chat_asks), style = MikaType.Label, color = c.accent)
                Text(e.text, style = if (e.kind == ChatOut.KIND_PROGRESS) MikaType.Caption else MikaType.Body,
                    color = if (e.kind == ChatOut.KIND_PROGRESS || e.kind == ChatOut.KIND_NOTICE) c.ink3 else c.ink)
            }
        }
        is PeerChatStore.Entry.Status -> statusText(e)?.let {
            Text(it, Modifier.fillMaxWidth(), style = MikaType.Hint, color = c.ink3, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun statusText(e: PeerChatStore.Entry.Status): String? = when (e.code) {
    PeerSessionHub.STATUS_APPROVED -> stringResource(R.string.peers_chat_approved, levelName(e.arg))
    PeerSessionHub.STATUS_DECLINED -> stringResource(R.string.peers_chat_declined)
    PeerSessionHub.STATUS_QUEUED -> e.arg?.toIntOrNull()?.let { stringResource(R.string.peers_chat_queued, it) }
    PeerSessionHub.STATUS_STARTED -> null
    PeerSessionHub.STATUS_REMOVED -> stringResource(R.string.peers_chat_removed)
    PeerSessionHub.STATUS_ENDED -> stringResource(R.string.peers_chat_ended, endReason(EndReason.fromWire(e.arg)))
    PeerSessionHub.STATUS_LEASE_WARNING -> stringResource(R.string.peers_chat_lease_warning)
    PeerSessionHub.STATUS_LEASE_EXTENDED -> stringResource(R.string.peers_chat_lease_extended, time(e.arg?.toLongOrNull()))
    PeerSessionHub.STATUS_NOT_SENT -> stringResource(R.string.peers_chat_not_sent)
    else -> null
}

@Composable
private fun LiveBlock(live: PeerLive) {
    val c = MikaTheme.colors
    Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(live.intent ?: stringResource(R.string.peers_chat_working), style = MikaType.Label, color = c.accent)
        for (step in live.steps.takeLast(5)) {
            Text(listOfNotNull(step.label, step.target).joinToString(" · "), style = MikaType.Caption, color = if (step.ok) c.ink3 else c.warn)
        }
        live.preview?.takeIf { it.isNotBlank() }?.let { Text(it.takeLast(600), style = MikaType.Body, color = c.ink) }
    }
}

@Composable
fun levelName(level: String?): String = when (level) {
    "READ" -> stringResource(R.string.peers_level_read)
    "SCOPED_WRITE" -> stringResource(R.string.peers_level_scoped)
    "FULL" -> stringResource(R.string.peers_level_full)
    else -> stringResource(R.string.peers_grant_none)
}

@Composable
fun endReason(reason: EndReason?): String = stringResource(
    when (reason) {
        EndReason.CALLER_ENDED -> R.string.peers_end_caller
        EndReason.LEASE_EXPIRED -> R.string.peers_end_lease
        EndReason.IDLE_TIMEOUT -> R.string.peers_end_idle
        EndReason.GRANT_REVOKED -> R.string.peers_end_revoked
        EndReason.UNFRIENDED -> R.string.peers_end_unfriended
        EndReason.AGENT_DELETED -> R.string.peers_end_agent_deleted
        EndReason.OWNER_PAUSED -> R.string.peers_end_paused
        EndReason.LINK_LOST -> R.string.peers_end_link
        EndReason.DENIED -> R.string.peers_end_denied
        EndReason.EXPIRED -> R.string.peers_end_expired
        EndReason.OWNER_ENDED, null -> R.string.peers_end_owner
    },
)

private fun time(ms: Long?): String = ms?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }.orEmpty()
