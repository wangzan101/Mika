package com.wangzan101.mika.cap.phonedata

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.proactive.ListenerComponent
import com.wangzan101.mika.proactive.NoticeListenerService
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 通知栏里现有的通知。通知访问权限连着时从监听服务直接拿(和主动能力开没开无关);
 * 授权了但监听未绑定时先按需 requestRebind 等最多 2 秒;仍拿不到时由内置助手跑 `dumpsys notification --noredact`。
 */
internal class NotificationData(private val context: Context, private val shell: ShellBroker) {
    private suspend fun readActiveNotifications(): Array<StatusBarNotification>? {
        NoticeListenerService.current?.activeOrNull()?.let { return it }
        val proactive = (context.applicationContext as MikaApp).proactive
        runCatching { proactive.activeNotifications() }.getOrNull()?.let { return it }
        if (!isNotificationAccessGranted()) return null
        ListenerComponent.enable(context)
        NoticeListenerService.keepForRead = true
        return try {
            runCatching { NotificationListenerService.requestRebind(ListenerComponent.of(context)) }
            repeat(40) {
                val got = runCatching { NoticeListenerService.current?.activeOrNull() ?: proactive.activeNotifications() }.getOrNull()
                if (got != null) return got
                delay(100)
            }
            null
        } finally {
            NoticeListenerService.keepForRead = false
        }
    }

    private fun isNotificationAccessGranted(): Boolean {
        val component = ListenerComponent.of(context)
        val nmGranted = runCatching {
            context.getSystemService(android.app.NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component) == true
        }.getOrDefault(false)
        if (nmGranted) return true
        val enabled = runCatching {
            android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        }.getOrNull().orEmpty()
        val flat = component.flattenToString()
        val shortFlat = component.flattenToShortString()
        return enabled.split(':').any { it.equals(flat, ignoreCase = true) || it.equals(shortFlat, ignoreCase = true) }
    }

    suspend fun read(args: JsonObject): JsonObject {
        val q = args.s("query")
        val pkg = args.s("key")
        val limit = args.limit(50)
        val active = readActiveNotifications()
        if (active != null) {
            val items = active.asSequence()
                .filter { pkg == null || it.packageName == pkg }
                .map { sbn ->
                    val e = sbn.notification.extras
                    Triple(sbn, e.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                        (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString())
                }
                .filter { (_, t, x) -> q == null || listOfNotNull(t, x).any { it.contains(q, ignoreCase = true) } }
                .sortedByDescending { it.first.postTime }
                .take(limit)
                .map { (sbn, t, x) -> buildJsonObject {
                    put("app", sbn.packageName); put("time", iso(sbn.postTime))
                    t?.let { put("title", it) }; x?.let { put("text", it) }
                    put("ongoing", sbn.isOngoing); put("key", sbn.key)
                } }.toList()
            return okResult { put("source", "listener"); put("count", items.size); put("notifications", JsonArray(items)) }
        }
        val out = shell.run("dumpsys notification --noredact")?.takeIf { it.first == 0 }?.second
            ?: return if (isNotificationAccessGranted()) {
                failResult("notifications_listener_disconnected",
                    "Notification access IS enabled in Settings, but Android has not bound Mika's listener service yet. Try toggling 'Allow notification access' off and back on once.")
            } else {
                failResult("notifications_unavailable",
                    "Mika has no notification access and the built-in helper is not running. Pull down the notification shade on screen instead.")
            }
        // dumpsys 的格式各家不一:按 NotificationRecord 切段,只挑包名、标题、正文几行
        val items = out.split("NotificationRecord(").drop(1).mapNotNull { block ->
            val p = Regex("pkg=(\\S+)").find(block)?.groupValues?.get(1) ?: return@mapNotNull null
            val title = Regex("android\\.title=\\S+ \\((.*)\\)").find(block)?.groupValues?.get(1)
            val text = (Regex("android\\.bigText=\\S+ \\((.*)\\)").find(block) ?: Regex("android\\.text=\\S+ \\((.*)\\)").find(block))?.groupValues?.get(1)
            if (pkg != null && p != pkg) return@mapNotNull null
            if (q != null && listOfNotNull(title, text).none { it.contains(q, ignoreCase = true) }) return@mapNotNull null
            buildJsonObject { put("app", p); title?.let { put("title", it) }; text?.let { put("text", it) } }
        }.distinct().take(limit)
        return okResult { put("source", "shell"); put("count", items.size); put("notifications", JsonArray(items)) }
    }
}
