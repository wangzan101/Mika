package com.wangzan101.mika.peers.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 好友名片页（P0）：身份 ID + 对方 agent 的公开快照
 * （displayName、人格简介、能力清单；system prompt 与模型配置不公开）。
 */
@Composable
fun ContactCardScreen(contact: Contact, onBack: () -> Unit) {
    SubPage(contact.displayName, onBack) {
        GroupLabel(stringResource(R.string.peers_identity_id))
        GroupCard {
            ListRow(MikaIcons.Key, contact.identityId.value, first = true)
        }

        GroupLabel(stringResource(R.string.peers_agents))
        if (contact.agents.isEmpty()) {
            GroupCard {
                ListRow(
                    MikaIcons.Spark,
                    stringResource(R.string.peers_no_agents),
                    first = true,
                )
            }
        } else {
            GroupCard {
                contact.agents.forEachIndexed { index, agent ->
                    ListRow(
                        MikaIcons.Spark,
                        agent.displayName,
                        agent.persona,
                        first = index == 0,
                    ) {
                        RowValue(
                            agent.capabilities.joinToString(" · ") { it.tag },
                            ValueTone.Plain,
                        )
                    }
                }
            }
        }
    }
}
