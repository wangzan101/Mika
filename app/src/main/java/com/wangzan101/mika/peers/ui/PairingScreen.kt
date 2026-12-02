package com.wangzan101.mika.peers.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.peers.pairing.PairingSession
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.launch

/**
 * 核对安全码：两台手机显示同一个 6 位数，用户口头比对后点「一样」；不一样说明中间有人，点「不一样」作废。
 * 已有同名但身份不同的好友时先醒目提示，「一样」要再确认一次。结束（加上或作废）后点「完成」回到加好友页。
 */
@Composable
fun PairingScreen(session: PairingSession, onClose: () -> Unit) {
    val state by session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var confirmSameName by remember { mutableStateOf(false) }
    val c = MikaTheme.colors

    SubPage(stringResource(R.string.peers_pair_title), onBack = {
        if (state is PairingSession.State.Confirm) scope.launch { session.confirm(false) }
        onClose()
    }) {
        when (val s = state) {
            is PairingSession.State.Confirm -> {
                GroupCard {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(s.peerName ?: s.peerShortId, style = MikaType.Title, color = c.ink, textAlign = TextAlign.Center)
                        if (s.peerName != null) Text(s.peerShortId, style = MikaType.Caption, color = c.ink3)
                        Text(
                            s.sas.chunked(3).joinToString(" "),
                            Modifier.testTag("peer-sas"),
                            style = MikaType.Display,
                            color = c.ink,
                        )
                        Text(stringResource(R.string.peers_pair_hint), style = MikaType.Caption, color = c.ink3, textAlign = TextAlign.Center)
                    }
                }
                if (s.sameNameWarning) {
                    Text(
                        stringResource(R.string.peers_pair_same_name),
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MikaType.Caption,
                        color = c.warn,
                    )
                }
                if (s.waitingPeer) {
                    Text(
                        stringResource(R.string.peers_pair_waiting),
                        Modifier.fillMaxWidth().padding(16.dp),
                        style = MikaType.Body,
                        color = c.ink3,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MikaButton(
                            stringResource(R.string.peers_pair_different),
                            onClick = { scope.launch { session.confirm(false) } },
                            modifier = Modifier.weight(1f),
                            kind = ButtonKind.Secondary,
                        )
                        MikaButton(
                            stringResource(R.string.peers_pair_same),
                            onClick = { if (s.sameNameWarning) confirmSameName = true else scope.launch { session.confirm(true) } },
                            modifier = Modifier.weight(1f).testTag("peer-sas-same"),
                        )
                    }
                }
            }
            is PairingSession.State.Done -> Outcome(stringResource(R.string.peers_pair_done, s.contact.displayName), onClose)
            is PairingSession.State.Failed -> Outcome(stringResource(failureText(s.reason)), onClose)
        }
    }

    if (confirmSameName) {
        MikaDialog(
            onDismissRequest = { confirmSameName = false },
            text = { Text(stringResource(R.string.peers_pair_same_name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSameName = false
                    scope.launch { session.confirm(true) }
                }) { Text(stringResource(R.string.peers_pair_same_name_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmSameName = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Outcome(text: String, onClose: () -> Unit) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
        style = MikaType.Title,
        color = MikaTheme.colors.ink,
        textAlign = TextAlign.Center,
    )
    MikaButton(stringResource(R.string.peers_pair_close), onClick = onClose, modifier = Modifier.fillMaxWidth())
}

private fun failureText(reason: PairingSession.Failure): Int = when (reason) {
    PairingSession.Failure.Mismatch -> R.string.peers_pair_failed_mismatch
    PairingSession.Failure.PeerRejected -> R.string.peers_pair_failed_rejected
    PairingSession.Failure.Timeout -> R.string.peers_pair_failed_timeout
    PairingSession.Failure.LinkLost -> R.string.peers_pair_failed_link
    PairingSession.Failure.SaveFailed -> R.string.peers_pair_failed_save
}
