package com.wangzan101.mika.peers.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peers.store.IdentityVault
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
 * 好友页：我的身份（显示短码，点一下复制完整 ID）+ 好友列表。好友由 P1 的配对写入；名片点开进 [ContactCardScreen]。
 * 身份读不出来时显示「身份不可用」，只给「重置身份」（会让原有好友全部失效，先确认），绝不自动换新。
 */
@Composable
fun PeersScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime = (context.applicationContext as MikaApp).peers
    val contacts by runtime.store.contacts.collectAsState()
    var selected by remember { mutableStateOf<Contact?>(null) }
    var identity by remember { mutableStateOf<IdentityVault.State?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { identity = withContext(Dispatchers.IO) { runtime.identity() } }

    selected?.let { card ->
        ContactCardScreen(card, onBack = { selected = null })
        return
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
        }

        GroupLabel(stringResource(R.string.peers_title))
        GroupCard {
            if (contacts.isEmpty()) {
                ListRow(MikaIcons.Person, stringResource(R.string.peers_empty), stringResource(R.string.peers_empty_hint), first = true)
            } else {
                contacts.forEachIndexed { index, contact ->
                    ListRow(MikaIcons.Person, contact.displayName, contact.identityId.short(), first = index == 0, onClick = { selected = contact }) {
                        RowValue(
                            if (contact.agents.isEmpty()) {
                                stringResource(R.string.peers_no_agents)
                            } else {
                                stringResource(R.string.peers_agent_count, contact.agents.size)
                            },
                            ValueTone.Plain,
                        )
                        RowChevron()
                    }
                }
            }
        }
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
                            Toast.makeText(context, R.string.peers_identity_reset_done, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(stringResource(R.string.peers_identity_reset)) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
