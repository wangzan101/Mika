package com.wangzan101.mika.settings

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.a11y.MikaAccessibilityService
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.PermissionCommands
import com.wangzan101.mika.proactive.ListenerComponent
import com.wangzan101.mika.proactive.NoticeListenerService
import com.wangzan101.mika.settings.ui.SettingsFocusKey
import com.wangzan101.mika.task.TriggerRuntime

/**
 * 设置 › 权限 一页列的系统权限:Mika 一直要开着的那一类,以及按需/可选的系统权限和快捷入口。
 * 功能页不再各放一行权限,缺了只出一句提示,点了跳到这一页对应那一行([focusKey])。
 */
enum class SystemPermission(val focusKey: String, val optional: Boolean = false) {
    Accessibility(SettingsFocusKey.ACCESSIBILITY),
    Notifications(SettingsFocusKey.PERM_NOTIFICATIONS),
    Battery(SettingsFocusKey.SCREEN_OFF_BATTERY),
    ExactAlarm(SettingsFocusKey.SCREEN_OFF_ALARM),
    NotificationAccess(SettingsFocusKey.PERM_NOTIFICATION_ACCESS),
    Phone(SettingsFocusKey.PERM_PHONE),
    Contacts(SettingsFocusKey.PERM_CONTACTS),
    AllFiles("perm_all_files", optional = true),
    Assistant("perm_assistant", optional = true),
    Dnd("perm_dnd", optional = true),
    Microphone("perm_microphone", optional = true),
    Location("perm_location", optional = true),
    Calendar("perm_calendar", optional = true),
    Photos("perm_photos", optional = true),
    Camera("perm_camera", optional = true);

    /** Mika 干活一直要用的;其余是某个功能打开时才要或可选。 */
    val always: Boolean get() = this in listOf(Accessibility, Notifications, Battery, ExactAlarm)
}

/** How a permission is turned on and off. */
enum class PermissionControl {
    /** The app can switch it off itself (the accessibility service via disableSelf). */
    IN_APP_OFF,
    /** Asked for with the system's permission dialog; turned off in the app's system settings page. */
    RUNTIME,
    /** Both ways go through a system settings screen. */
    SYSTEM_PAGE,
}

/** 开着、部分开着(电池「已优化」:能干活,只是可能被系统延后)、没开。 */
enum class PermissionLevel { On, Partly, Off }

/**
 * 一行的状态:[used] 为 false 时是功能没开、用不到,不算缺。
 * [lowered] 只用于通知:开着,但「需要你处理」「任务结果」有几类被调成不弹出,也算要处理。
 */
data class PermissionRow(val permission: SystemPermission, val level: PermissionLevel, val used: Boolean, val lowered: Int = 0) {
    val missing: Boolean get() = used && !permission.optional && (level == PermissionLevel.Off || lowered > 0)
}

object SystemPermissions {
    val PHONE = listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE)
    val CONTACTS = listOf(Manifest.permission.READ_CONTACTS)

    fun control(p: SystemPermission): PermissionControl = when (p) {
        SystemPermission.Accessibility -> PermissionControl.IN_APP_OFF
        SystemPermission.Phone, SystemPermission.Contacts,
        SystemPermission.Microphone, SystemPermission.Location,
        SystemPermission.Calendar, SystemPermission.Photos, SystemPermission.Camera -> PermissionControl.RUNTIME
        SystemPermission.Notifications -> if (Build.VERSION.SDK_INT >= 33) PermissionControl.RUNTIME else PermissionControl.SYSTEM_PAGE
        else -> PermissionControl.SYSTEM_PAGE
    }

    /** The runtime permissions [p] requests; empty for special accesses. */
    fun runtimePermissions(p: SystemPermission): List<String> = when (p) {
        SystemPermission.Phone -> PHONE
        SystemPermission.Contacts -> CONTACTS
        SystemPermission.Notifications -> if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        SystemPermission.Microphone -> listOf(Manifest.permission.RECORD_AUDIO)
        SystemPermission.Location -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        SystemPermission.Calendar -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        SystemPermission.Photos -> if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        SystemPermission.Camera -> listOf(Manifest.permission.CAMERA)
        else -> emptyList()
    }

    fun read(context: Context, status: SystemStatus): List<PermissionRow> {
        val app = context.applicationContext as MikaApp
        val callsOn = app.calls.settings.state.value.enabled
        val modern = status.sdkInt >= Prerequisites.MIN_SDK
        return SystemPermission.entries.map { p ->
            val level = when (p) {
                SystemPermission.Accessibility -> on(status.accessibility == AccessibilityState.On)
                SystemPermission.Notifications -> on(notificationsOn(context))
                SystemPermission.Battery -> battery(context)
                SystemPermission.ExactAlarm -> on(TriggerRuntime.canScheduleExactly(context))
                SystemPermission.NotificationAccess -> on(app.proactive.authorized())
                SystemPermission.Phone -> on(granted(context, PHONE))
                SystemPermission.Contacts -> on(granted(context, CONTACTS))
                SystemPermission.AllFiles -> on(allFilesGranted())
                SystemPermission.Assistant -> on(assistantHeld(context))
                SystemPermission.Dnd -> on(context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true)
                SystemPermission.Microphone -> on(granted(context, listOf(Manifest.permission.RECORD_AUDIO)))
                SystemPermission.Location -> on(
                    grantedAny(context, listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                )
                SystemPermission.Calendar -> on(granted(context, listOf(Manifest.permission.READ_CALENDAR)))
                SystemPermission.Photos -> on(photosGranted(context))
                SystemPermission.Camera -> on(granted(context, listOf(Manifest.permission.CAMERA)))
            }
            val used = when (p) {
                SystemPermission.Accessibility -> modern
                SystemPermission.NotificationAccess -> app.proactive.enabled.value
                SystemPermission.Phone, SystemPermission.Contacts -> callsOn
                else -> !p.optional
            }
            val lowered = if (p == SystemPermission.Notifications && level == PermissionLevel.On) {
                listOf(status.attentionLowered, status.resultLowered).count { it }
            } else 0
            PermissionRow(p, level, used, lowered)
        }
    }

    fun missing(context: Context, status: SystemStatus): List<SystemPermission> =
        read(context, status).filter { it.missing }.map { it.permission }

    fun notificationsOn(context: Context): Boolean = runCatching {
        val granted = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        granted && context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false
    }.getOrDefault(true)

    /** 受限(后台被拦)算没开;优化着能干活,算部分开着;读不到当开着,不误报。 */
    fun battery(context: Context): PermissionLevel = runCatching {
        val activity = context.getSystemService(ActivityManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        when {
            activity?.isBackgroundRestricted == true -> PermissionLevel.Off
            power?.isIgnoringBatteryOptimizations(context.packageName) == false -> PermissionLevel.Partly
            else -> PermissionLevel.On
        }
    }.getOrDefault(PermissionLevel.On)

    fun locationAlwaysGranted(context: Context): Boolean =
        granted(context, listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))

    fun granted(context: Context, permissions: List<String>): Boolean =
        permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun grantedAny(context: Context, permissions: List<String>): Boolean =
        permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun allFilesGranted(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    private fun photosGranted(context: Context): Boolean =
        grantedAny(context, runtimePermissions(SystemPermission.Photos)) ||
            (Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)

    private fun assistantHeld(context: Context): Boolean = runCatching {
        val rm = context.getSystemService(RoleManager::class.java) ?: return false
        rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }.getOrDefault(false)

    private fun on(b: Boolean) = if (b) PermissionLevel.On else PermissionLevel.Off

    /**
     * Switches the accessibility service off from inside the app (Android lets a service disable itself);
     * returns false when the service isn't currently connected so caller can open system settings instead.
     */
    fun turnOffAccessibility(): Boolean {
        val service = ScreenAccessibility.instance.value ?: return false
        return runCatching { service.disableSelf() }.isSuccess
    }

    /** Opens Android's App Info page for Mika, where all runtime permissions can be toggled. */
    fun openAppDetails(context: Context) {
        val pkg = Uri.fromParts("package", context.packageName, null)
        launch(context, listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)))
    }

    /**
     * Adds Android Settings highlight extras (`:settings:fragment_args_key` / `:settings:show_fragment_args`)
     * so Settings scrolls to and highlights the exact row when an OEM falls back to a list screen.
     */
    private fun Intent.withHighlight(key: String): Intent = apply {
        putExtra(":settings:fragment_args_key", key)
        putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
    }

    /** Smart deep-link intents for [p]: opens the exact per-app Mika toggle screen first, then falls back. */
    fun open(context: Context, p: SystemPermission, granted: Boolean = false) {
        val pkg = Uri.fromParts("package", context.packageName, null)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val a11yComponent = ComponentName(context, MikaAccessibilityService::class.java).flattenToString()
        val listenerComponent = ComponentName(context, NoticeListenerService::class.java).flattenToString()
        val candidates = when (p) {
            SystemPermission.Accessibility -> listOf(
                Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                    .putExtra("android.intent.extra.COMPONENT_NAME", a11yComponent)
                    .withHighlight(a11yComponent),
                Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS", pkg)
                    .putExtra("android.intent.extra.COMPONENT_NAME", a11yComponent)
                    .withHighlight(a11yComponent),
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).withHighlight(a11yComponent),
            )
            SystemPermission.Notifications -> listOf(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
            SystemPermission.Battery -> if (granted) {
                listOf(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).withHighlight(context.packageName),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg).withHighlight("battery_info"),
                )
            } else {
                listOf(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg),
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).withHighlight(context.packageName),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg).withHighlight("battery_info"),
                )
            }
            SystemPermission.ExactAlarm -> listOf(TriggerRuntime.exactAlarmSettings(context))
            SystemPermission.NotificationAccess -> {
                // Ensure the listener component is enabled first so Android actually shows Mika in the detail page.
                ListenerComponent.enable(context)
                listOf(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerComponent)
                        .withHighlight(listenerComponent),
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, pkg)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerComponent)
                        .withHighlight(listenerComponent),
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).withHighlight(listenerComponent),
                )
            }
            SystemPermission.AllFiles -> listOf(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).withHighlight(context.packageName),
            )
            SystemPermission.Assistant -> listOf(
                Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).withHighlight("default_assist"),
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).withHighlight("default_assist"),
            )
            SystemPermission.Dnd -> listOf(
                Intent("android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS", pkg),
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).withHighlight(context.packageName),
            )
            SystemPermission.Phone, SystemPermission.Contacts,
            SystemPermission.Microphone, SystemPermission.Location,
            SystemPermission.Calendar, SystemPermission.Photos, SystemPermission.Camera -> listOf(
                Intent("android.intent.action.MANAGE_APP_PERMISSIONS")
                    .putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg).withHighlight("permission_settings"),
                details,
            )
        }
        launch(context, candidates + details)
    }

    /**
     * When the built-in shell helper is running, opens privileged per-app settings screens that Android blocks
     * for normal apps (`ACCESSIBILITY_DETAILS_SETTINGS` and `MANAGE_APP_PERMISSIONS`) directly as `shell`.
     */
    suspend fun openPrivilegedViaHelper(context: Context, p: SystemPermission): Boolean {
        val services = PhoneServices.of(context)
        if (services.shellControl.status.value != BuiltinShellStatus.Running) return false
        val pkg = context.packageName
        val cmd = when (p) {
            SystemPermission.Accessibility -> {
                val component = ComponentName(context, MikaAccessibilityService::class.java).flattenToString()
                "am start -a android.settings.ACCESSIBILITY_DETAILS_SETTINGS --es android.intent.extra.COMPONENT_NAME $component"
            }
            SystemPermission.Phone, SystemPermission.Contacts,
            SystemPermission.Microphone, SystemPermission.Location,
            SystemPermission.Calendar, SystemPermission.Photos, SystemPermission.Camera ->
                "am start -a android.intent.action.MANAGE_APP_PERMISSIONS --es android.intent.extra.PACKAGE_NAME $pkg"
            else -> return false
        }
        return runCatching {
            PermissionCommands.exitCode(services.shellManager.commandRunner.exec(PermissionCommands.checked(cmd))) == 0
        }.getOrDefault(false)
    }

    private fun launch(context: Context, candidates: List<Intent>) {
        for (intent in candidates) {
            try {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        Toast.makeText(context, context.getString(R.string.perm_open_settings_failed), Toast.LENGTH_SHORT).show()
    }

    /**
     * 内置助手连着时,由它以 shell 身份替 Mika 开:通知、电池、精确闹钟、电话、通讯录及可选运行时权限。
     * 无障碍、通知使用权、默认助手、免打扰各有自己的系统路径。
     * 助手不在或命令没成返回 false,调用方退回系统的设置页或请求框。
     */
    suspend fun grantViaHelper(context: Context, p: SystemPermission): Boolean {
        val services = PhoneServices.of(context)
        if (services.shellControl.status.value != BuiltinShellStatus.Running) return false
        val pkg = context.packageName
        val user = Process.myUid() / 100_000
        val commands = when (p) {
            SystemPermission.Notifications ->
                if (Build.VERSION.SDK_INT >= 33) listOf("pm grant --user $user $pkg ${Manifest.permission.POST_NOTIFICATIONS}") else return false
            SystemPermission.Battery -> listOf("appops set --user $user $pkg RUN_ANY_IN_BACKGROUND allow", PermissionCommands.whitelistAdd(pkg))
            SystemPermission.ExactAlarm ->
                if (Build.VERSION.SDK_INT >= 31) listOf("appops set --user $user $pkg SCHEDULE_EXACT_ALARM allow") else return false
            SystemPermission.Phone -> PHONE.map { "pm grant --user $user $pkg $it" }
            SystemPermission.Contacts -> CONTACTS.map { "pm grant --user $user $pkg $it" }
            SystemPermission.AllFiles ->
                if (Build.VERSION.SDK_INT >= 30) listOf("appops set --user $user $pkg MANAGE_EXTERNAL_STORAGE allow") else return false
            SystemPermission.Microphone, SystemPermission.Location,
            SystemPermission.Calendar, SystemPermission.Photos, SystemPermission.Camera ->
                runtimePermissions(p).map { "pm grant --user $user $pkg $it" }
            SystemPermission.Accessibility, SystemPermission.NotificationAccess,
            SystemPermission.Assistant, SystemPermission.Dnd -> return false
        }
        return runCatching {
            commands.all { cmd ->
                PermissionCommands.exitCode(services.shellManager.commandRunner.exec(PermissionCommands.checked(cmd))) == 0
            }
        }.getOrDefault(false)
    }
}
