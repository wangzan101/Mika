package com.wangzan101.mika.peers.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 正在编辑的授权：等级、App 范围（null = 不限，只有完全允许可以）、联网。 */
data class GrantDraft(val level: GrantLevel, val apps: Set<String>?, val network: Boolean) {
    /** 换等级时 App 范围跟着合法化：离开完全允许时「不限」变成空名单。 */
    fun withLevel(next: GrantLevel): GrantDraft = copy(level = next, apps = if (next != GrantLevel.FULL && apps == null) emptySet() else apps)

    companion object {
        val DEFAULT = GrantDraft(GrantLevel.READ, emptySet(), false)
    }
}

/**
 * 授权编辑：三个等级（各一句话说清能做什么）、App 范围（agent 会操作 App 时才显示）、联网。
 * 确认页与名片页的「我给 TA 的授权」共用。
 */
@Composable
fun GrantEditor(draft: GrantDraft, onChange: (GrantDraft) -> Unit, operatesApps: Boolean) {
    var picking by remember { mutableStateOf(false) }

    GroupLabel(stringResource(R.string.peers_grant_level))
    GroupCard {
        LevelRow(GrantLevel.READ, R.string.peers_level_read, R.string.peers_level_read_sub, draft, onChange, first = true)
        LevelRow(GrantLevel.SCOPED_WRITE, R.string.peers_level_scoped, R.string.peers_level_scoped_sub, draft, onChange)
        LevelRow(GrantLevel.FULL, R.string.peers_level_full, R.string.peers_level_full_sub, draft, onChange)
    }

    GroupCard {
        if (operatesApps) {
            ListRow(MikaIcons.Apps, stringResource(R.string.peers_grant_apps), first = true, onClick = { picking = true }) {
                RowValue(appsSummary(draft.apps), ValueTone.Plain)
                RowChevron()
            }
        }
        ListRow(
            MikaIcons.Globe,
            stringResource(R.string.peers_grant_network),
            note = stringResource(R.string.peers_grant_network_sub),
            first = !operatesApps,
            onClick = { onChange(draft.copy(network = !draft.network)) },
        ) { MikaSwitch(draft.network, { onChange(draft.copy(network = it)) }) }
    }

    if (picking) {
        AppPickerDialog(
            selected = draft.apps,
            allowAny = draft.level == GrantLevel.FULL,
            onDone = { onChange(draft.copy(apps = it)); picking = false },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun LevelRow(level: GrantLevel, title: Int, sub: Int, draft: GrantDraft, onChange: (GrantDraft) -> Unit, first: Boolean = false) {
    val selected = draft.level == level
    ListRow(
        MikaIcons.Shield, stringResource(title), stringResource(sub), first = first,
        titleColor = if (selected) MikaTheme.colors.accent else MikaTheme.colors.ink,
        onClick = { onChange(draft.withLevel(level)) },
    ) {
        if (selected) Icon(MikaIcons.Check, null, tint = MikaTheme.colors.accent)
    }
}

@Composable
fun appsSummary(apps: Set<String>?): String = when {
    apps == null -> stringResource(R.string.peers_grant_apps_any)
    apps.isEmpty() -> stringResource(R.string.peers_grant_apps_none)
    else -> stringResource(R.string.peers_grant_apps_count, apps.size)
}

/** 从本机可启动的 App 里勾选；完全允许时多一个「不限 App」。 */
@Composable
private fun AppPickerDialog(selected: Set<String>?, allowAny: Boolean, onDone: (Set<String>?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var any by remember { mutableStateOf(selected == null && allowAny) }
    var chosen by remember { mutableStateOf(selected.orEmpty()) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            runCatching { launchableApps(context.packageManager, context.packageName) }.getOrDefault(emptyList()).sortedBy { it.second.lowercase() }
        }
    }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.peers_grant_apps)) },
        text = {
            Column {
                if (allowAny) CheckLine(stringResource(R.string.peers_grant_apps_any), any) { any = !any }
                if (!any) {
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(apps, key = { it.first }) { (pkg, label) ->
                            CheckLine(label, pkg in chosen) { chosen = if (pkg in chosen) chosen - pkg else chosen + pkg }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(if (any) null else chosen) }) { Text(stringResource(R.string.peers_grant_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CheckLine(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MikaType.Body, color = MikaTheme.colors.ink)
        if (checked) Icon(MikaIcons.Check, null, tint = MikaTheme.colors.accent)
    }
}
