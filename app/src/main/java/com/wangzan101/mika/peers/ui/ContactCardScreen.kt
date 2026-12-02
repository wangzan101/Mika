package com.wangzan101.mika.peers.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peers.AgentCapabilities
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 好友名片页：身份 ID + 对方 agent 的公开快照（名字、人格简介、能力标签按本机语言显示；
 * system prompt 与模型选择不公开）。
 */
@Composable
fun ContactCardScreen(contact: Contact, onBack: () -> Unit) {
    SubPage(contact.displayName, onBack) {
        GroupLabel(stringResource(R.string.peers_identity_id))
        GroupCard {
            ListRow(MikaIcons.Key, contact.identityId.short(), contact.identityId.value, first = true)
        }

        GroupLabel(stringResource(R.string.peers_agents))
        GroupCard {
            if (contact.agents.isEmpty()) {
                ListRow(MikaIcons.Spark, stringResource(R.string.peers_no_agents), first = true)
            } else {
                contact.agents.forEachIndexed { index, agent ->
                    ListRow(MikaIcons.Spark, agent.displayName, agent.persona, first = index == 0) {
                        RowValue(AgentCapabilities.summary(agent.capabilities), ValueTone.Plain)
                    }
                }
            }
        }
    }
}
