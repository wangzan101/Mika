package com.wangzan101.mika.settings.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.settings.PermissionControl
import com.wangzan101.mika.settings.PermissionLevel
import com.wangzan101.mika.settings.PermissionRow
import com.wangzan101.mika.settings.SystemPermission
import com.wangzan101.mika.settings.SystemPermissions
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.launch

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * 设置 › 权限:Mika 一直要开着的系统权限、功能权限及可选权限集中在这里,每行写用来干什么、开没开,点了去开或关。
 * 内置助手连着时优先由它替 Mika 开([SystemPermissions.grantViaHelper]);开不了弹系统的请求框或打开对应的系统设置页。
 * 无障碍支持在应用内直接关闭([SystemPermissions.turnOffAccessibility])。
 * 功能页缺权限时只出一句提示,点了跳到这里对应那一行(SettingsScreen 的 openPermission)。
 */
@Composable
internal fun PermissionsScreen(
    status: SystemStatus, onBack: () -> Unit, scrollState: ScrollState? = null,
    /** 通知走设置首页同一套修复(请求权限、打开被调低的那一类通知的系统设置),见 [notificationsFix]。 */
    onFix: (Fix) -> Unit = {},
) {
    val context = LocalContext.current
    var reads by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { reads++; onPauseOrDispose {} }
    val rows = remember(reads, status) { SystemPermissions.read(context, status) }
    var busy by remember { mutableStateOf<SystemPermission?>(null) }
    var pendingPermission by remember { mutableStateOf<SystemPermission?>(null) }
    val scope = rememberCoroutineScope()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val p = pendingPermission
        pendingPermission = null
        reads++
        if (result.isNotEmpty() && result.values.none { it }) {
            // 系统不再弹框(拒绝过两次/"不再询问")时直接打开对应设置页
            val activity = context.activity()
            val askable = activity != null && result.keys.any { activity.shouldShowRequestPermissionRationale(it) }
            if (!askable) {
                Toast.makeText(context, context.getString(R.string.perm_allow_in_settings), Toast.LENGTH_SHORT).show()
                if (p != null) {
                    scope.launch {
                        if (!SystemPermissions.openPrivilegedViaHelper(context, p)) {
                            SystemPermissions.open(context, p)
                        }
                    }
                } else {
                    SystemPermissions.openAppDetails(context)
                }
            }
        }
    }

    fun fallback(p: SystemPermission, row: PermissionRow) {
        when {
            p == SystemPermission.Notifications && row.level == PermissionLevel.On -> onFix(notificationsFix(status))
            p == SystemPermission.Notifications -> {
                val runtime = SystemPermissions.runtimePermissions(p)
                if (SystemPermissions.control(p) == PermissionControl.RUNTIME && runtime.isNotEmpty()) {
                    pendingPermission = p
                    request.launch(runtime.toTypedArray())
                } else {
                    onFix(notificationsFix(status))
                }
            }
            SystemPermissions.control(p) == PermissionControl.RUNTIME -> {
                val runtime = SystemPermissions.runtimePermissions(p)
                if (runtime.isNotEmpty()) {
                    pendingPermission = p
                    request.launch(runtime.toTypedArray())
                } else {
                    SystemPermissions.open(context, p)
                }
            }
            else -> scope.launch {
                if (!SystemPermissions.openPrivilegedViaHelper(context, p)) {
                    SystemPermissions.open(context, p)
                }
            }
        }
    }

    fun openAccessibilitySettings(p: SystemPermission, granted: Boolean) {
        scope.launch {
            if (!SystemPermissions.openPrivilegedViaHelper(context, p)) {
                SystemPermissions.open(context, p, granted = granted)
            }
        }
    }

    fun turnOffAccessibilityHere() {
        if (SystemPermissions.turnOffAccessibility()) {
            Toast.makeText(context, context.getString(R.string.perm_a11y_turned_off), Toast.LENGTH_SHORT).show()
            reads++
        } else {
            openAccessibilitySettings(SystemPermission.Accessibility, granted = true)
        }
    }

    fun revoke(row: PermissionRow) {
        val p = row.permission
        if (p == SystemPermission.Notifications && row.lowered > 0) {
            onFix(notificationsFix(status))
        } else {
            openAccessibilitySettings(p, granted = true)
        }
    }

    fun open(row: PermissionRow) {
        val p = row.permission
        if (row.level == PermissionLevel.On) {
            revoke(row)
            return
        }
        busy = p
        scope.launch {
            val done = when (p) {
                SystemPermission.NotificationAccess -> {
                    (context.applicationContext as MikaApp).proactive.grantViaHelper()
                    (context.applicationContext as MikaApp).proactive.authorized()
                }
                else -> SystemPermissions.grantViaHelper(context, p)
            }
            busy = null
            reads++
            if (!done) fallback(p, row)
        }
    }

    val coreRows = rows.filter { it.permission.always && (it.used || it.permission != SystemPermission.Accessibility) }
    val featureRows = rows.filter { !it.permission.always && !it.permission.optional }
    val optionalRows = rows.filter { it.permission.optional }

    PageScaffold(stringResource(R.string.settings_permissions), onBack, scrollState = scrollState) {
        FooterNote(stringResource(R.string.perm_intro))
        GroupLabel(stringResource(R.string.perm_group_work))
        GroupCard {
            coreRows.forEachIndexed { i, row ->
                PermissionListRow(
                    context = context,
                    row = row,
                    first = i == 0,
                    busy = busy == row.permission,
                    onClick = { open(row) },
                    onTurnOffHere = if (row.permission == SystemPermission.Accessibility && row.level == PermissionLevel.On) {
                        { turnOffAccessibilityHere() }
                    } else null,
                )
            }
        }
        GroupLabel(stringResource(R.string.perm_group_features))
        GroupCard(note = stringResource(R.string.perm_unused_foot).takeIf { featureRows.any { !it.used && it.level != PermissionLevel.On } }) {
            featureRows.forEachIndexed { i, row -> PermissionListRow(context, row, i == 0, busy == row.permission, onClick = { open(row) }) }
        }
        GroupLabel(stringResource(R.string.perm_group_optional))
        GroupCard {
            optionalRows.forEachIndexed { i, row -> PermissionListRow(context, row, i == 0, busy == row.permission, onClick = { open(row) }) }
            ListRow(
                MikaIcons.Gear,
                stringResource(R.string.perm_all_app_settings),
                subtitle = stringResource(R.string.perm_all_app_settings_sub),
                first = optionalRows.isEmpty(),
                onClick = { SystemPermissions.openAppDetails(context) },
                modifier = Modifier.testTag("perm-all-app-settings"),
            ) {
                RowChevron()
            }
        }
    }
}

@Composable
private fun PermissionListRow(
    context: Context,
    row: PermissionRow,
    first: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    onTurnOffHere: (() -> Unit)? = null,
) {
    val p = row.permission
    val subtitle = if (p == SystemPermission.Location && row.level == PermissionLevel.On && SystemPermissions.locationAlwaysGranted(context)) {
        stringResource(R.string.perm_location_always_sub)
    } else {
        stringResource(p.purpose())
    }
    val hint = when {
        p == SystemPermission.Accessibility && row.level != PermissionLevel.On -> stringResource(R.string.perm_a11y_restricted_hint)
        p == SystemPermission.Assistant -> stringResource(R.string.perm_assistant_hint)
        else -> null
    }
    Column {
        ListRow(
            p.icon(), stringResource(p.title()), subtitle = subtitle, first = first,
            onClick = if (busy) null else onClick,
            modifier = Modifier.testTag("perm-" + p.name.lowercase()).focusHighlightTarget(p.focusKey),
        ) {
            when {
                row.lowered > 0 -> RowValue(pluralStringResource(R.plurals.notif_lowered, row.lowered, row.lowered), ValueTone.Warn)
                row.level == PermissionLevel.On -> RowValue(stringResource(R.string.state_on), ValueTone.Ok)
                p.optional -> RowValue(stringResource(R.string.perm_allow), ValueTone.Plain)
                !row.used -> RowValue(stringResource(R.string.perm_unused))
                row.level == PermissionLevel.Partly -> RowValue(stringResource(R.string.plans_screen_off_battery_optimized))
                p == SystemPermission.Battery -> RowValue(stringResource(R.string.plans_screen_off_battery_restricted), ValueTone.Bad)
                else -> RowValue(stringResource(R.string.perm_allow), ValueTone.Warn)
            }
            RowChevron()
        }
        if (onTurnOffHere != null) {
            val colors = MikaTheme.colors
            val pillShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .padding(start = 52.dp, end = 14.dp, bottom = 10.dp)
                    .fillMaxWidth()
                    .clip(pillShape)
                    .background(colors.ink.copy(alpha = 0.045f), pillShape)
                    .border(0.75.dp, colors.ink.copy(alpha = 0.08f), pillShape)
                    .clickable(enabled = !busy, onClick = onTurnOffHere)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("perm-accessibility-turn-off-here"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    MikaIcons.EyeOff,
                    contentDescription = null,
                    tint = colors.ink2,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    stringResource(R.string.perm_a11y_turn_off_here),
                    color = colors.ink2,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.perm_turn_off),
                    color = colors.bad.copy(alpha = 0.72f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        if (hint != null) {
            FooterNote(hint, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        }
    }
}

/** 设置首页「权限」一行右边:都开着写「全部已开启」,缺了写几项要处理。 */
@Composable
internal fun permissionsSummary(status: SystemStatus): Pair<String, ValueTone> {
    val context = LocalContext.current
    var reads by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { reads++; onPauseOrDispose {} }
    val missing = remember(reads, status) { SystemPermissions.missing(context, status).size }
    return if (missing == 0) stringResource(R.string.perm_all_on) to ValueTone.Plain
    else pluralStringResource(R.plurals.perm_missing, missing, missing) to ValueTone.Warn
}

private fun SystemPermission.icon(): ImageVector = when (this) {
    SystemPermission.Accessibility -> MikaIcons.Eye
    SystemPermission.Notifications -> MikaIcons.Bell
    SystemPermission.Battery -> MikaIcons.Leaf
    SystemPermission.ExactAlarm -> MikaIcons.Alarm
    SystemPermission.NotificationAccess -> MikaIcons.Ripple
    SystemPermission.Phone -> MikaIcons.Handset
    SystemPermission.Contacts -> MikaIcons.Book
    SystemPermission.AllFiles -> MikaIcons.Folder
    SystemPermission.Assistant -> MikaIcons.Spark
    SystemPermission.Dnd -> MikaIcons.Moon
    SystemPermission.Microphone -> MikaIcons.Mic
    SystemPermission.Location -> MikaIcons.Pin
    SystemPermission.Calendar -> MikaIcons.Calendar
    SystemPermission.Photos -> MikaIcons.Photos
    SystemPermission.Camera -> MikaIcons.PhotoCamera
}

private fun SystemPermission.title(): Int = when (this) {
    SystemPermission.Accessibility -> R.string.settings_a11y
    SystemPermission.Notifications -> R.string.perm_notifications
    SystemPermission.Battery -> R.string.perm_battery
    SystemPermission.ExactAlarm -> R.string.plans_screen_off_alarm
    SystemPermission.NotificationAccess -> R.string.perm_listener
    SystemPermission.Phone -> R.string.perm_phone
    SystemPermission.Contacts -> R.string.perm_contacts
    SystemPermission.AllFiles -> R.string.perm_all_files
    SystemPermission.Assistant -> R.string.perm_assistant
    SystemPermission.Dnd -> R.string.perm_dnd
    SystemPermission.Microphone -> R.string.perm_microphone
    SystemPermission.Location -> R.string.perm_location
    SystemPermission.Calendar -> R.string.perm_calendar
    SystemPermission.Photos -> R.string.perm_photos
    SystemPermission.Camera -> R.string.perm_camera
}

private fun SystemPermission.purpose(): Int = when (this) {
    SystemPermission.Accessibility -> R.string.perm_a11y_sub
    SystemPermission.Notifications -> R.string.perm_notifications_sub
    SystemPermission.Battery -> R.string.perm_battery_sub
    SystemPermission.ExactAlarm -> R.string.perm_alarm_sub
    SystemPermission.NotificationAccess -> R.string.perm_listener_sub
    SystemPermission.Phone -> R.string.perm_phone_sub
    SystemPermission.Contacts -> R.string.perm_contacts_sub
    SystemPermission.AllFiles -> R.string.perm_all_files_sub
    SystemPermission.Assistant -> R.string.perm_assistant_sub
    SystemPermission.Dnd -> R.string.perm_dnd_sub
    SystemPermission.Microphone -> R.string.perm_microphone_sub
    SystemPermission.Location -> R.string.perm_location_sub
    SystemPermission.Calendar -> R.string.perm_calendar_sub
    SystemPermission.Photos -> R.string.perm_photos_sub
    SystemPermission.Camera -> R.string.perm_camera_sub
}
