package com.wangzan101.mika.peers.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.contact.Contact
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
 * 好友页（P0）：我的身份卡 + 好友列表。
 * 好友数据由 P1 配对写入；名片点击进入 [ContactCardScreen]。
 */
@Composable
fun PeersScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { PeerPrefs.get(context) }
    var contacts by remember { mutableStateOf(prefs.contacts()) }
    var selected by remember { mutableStateOf<Contact?>(null) }

    selected?.let { card ->
        ContactCardScreen(card, onBack = { selected = null })
        return
    }

    val identity = prefs.identity
    SubPage(stringResource(R.string.peers_title), onBack) {
        GroupLabel(stringResource(R.string.peers_identity))
        GroupCard {
            ListRow(
                MikaIcons.Key,
                stringResource(R.string.peers_identity_id),
                identity.id.value,
                first = true,
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("identity", identity.id.value))
                    Toast.makeText(context, R.string.peers_identity_copied, Toast.LENGTH_SHORT).show()
                },
            ) { RowChevron() }
        }

        GroupLabel(stringResource(R.string.peers_title))
        if (contacts.isEmpty()) {
            GroupCard {
                ListRow(
                    MikaIcons.Person,
                    stringResource(R.string.peers_empty),
                    stringResource(R.string.peers_empty_hint),
                    first = true,
                )
            }
        } else {
            GroupCard {
                contacts.forEachIndexed { index, contact ->
                    ListRow(
                        MikaIcons.Person,
                        contact.displayName,
                        contact.identityId.value,
                        first = index == 0,
                        onClick = { selected = contact },
                    ) {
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
}
