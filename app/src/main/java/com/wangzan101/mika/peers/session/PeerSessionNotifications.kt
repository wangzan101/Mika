package com.wangzan101.mika.peers.session

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.peer.session.PeerSession
import com.wangzan101.mika.peer.session.SessionDirection
import com.wangzan101.mika.peer.session.SessionState
import com.wangzan101.mika.ui.MainActivity
import java.text.DateFormat
import java.util.Date

/**
 * 主人侧的通知：好友请求用 agent（高优先级，点开到 App 里的确认页——批准只在页面上做），
 * 进行中的会话（常驻、低优先级；在好友页里延长或结束）。会话列表一变就整体对一遍。
 */
object PeerSessionNotifications {
    private const val CHANNEL_REQUESTS = "peer_requests"
    private const val CHANNEL_SESSIONS = "peer_sessions"
    private const val TAG_REQUEST = "peer-request"
    private const val TAG_ACTIVE = "peer-active"

    private val shown = HashSet<String>()

    @Synchronized
    fun update(context: Context, sessions: List<PeerSession>) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannels(context, nm)
        val app = context.applicationContext as? MikaApp
        val incoming = sessions.filter { it.direction == SessionDirection.INCOMING }
        val wanted = HashSet<String>()
        for (s in incoming) {
            val friend = app?.peers?.store?.contactById(s.friendId)?.displayName ?: s.friendId.short()
            val agent = s.agentName ?: ""
            when (s.state) {
                SessionState.PENDING_APPROVAL -> {
                    wanted += "$TAG_REQUEST:${s.sid}"
                    val n = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(tr(R.string.peers_request_title, friend, agent))
                        .setContentText(s.firstMessage.take(60))
                        .setStyle(NotificationCompat.BigTextStyle().bigText(s.firstMessage.take(200)))
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                        .setAutoCancel(true)
                        .setContentIntent(openPeers(context, s.sid))
                        .build()
                    runCatching { nm.notify(TAG_REQUEST, s.sid.hashCode(), n) }
                }
                SessionState.ACTIVE -> {
                    wanted += "$TAG_ACTIVE:${s.sid}"
                    val until = s.leaseEndsAt?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }.orEmpty()
                    val n = NotificationCompat.Builder(context, CHANNEL_SESSIONS)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(tr(R.string.peers_session_active_title, friend, agent))
                        .setContentText(tr(R.string.peers_session_until, until))
                        .setOngoing(true)
                        .setOnlyAlertOnce(true)
                        .setPriority(NotificationCompat.PRIORITY_LOW)
                        .setContentIntent(openPeers(context, s.sid))
                        .build()
                    runCatching { nm.notify(TAG_ACTIVE, s.sid.hashCode(), n) }
                }
                SessionState.ENDED -> Unit
            }
        }
        for (key in shown - wanted) {
            val (tag, sid) = key.split(":", limit = 2)
            runCatching { nm.cancel(tag, sid.hashCode()) }
        }
        shown.clear()
        shown += wanted
    }

    /** 点通知打开 Mika：待批准的请求由 [com.wangzan101.mika.peers.ui.PeerRequestsOverlay] 在任何页面上弹出确认页。 */
    private fun openPeers(context: Context, sid: String): PendingIntent = PendingIntent.getActivity(
        context, sid.hashCode(),
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ensureChannels(context: Context, nm: NotificationManager) {
        nm.createNotificationChannel(NotificationChannel(CHANNEL_REQUESTS, tr(R.string.peers_channel_requests), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_SESSIONS, tr(R.string.peers_channel_sessions), NotificationManager.IMPORTANCE_LOW))
    }
}
