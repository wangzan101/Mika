package com.wangzan101.mika.peers

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.task.TaskService

/**
 * 好友功能的前台服务：只保活监听端口、在线广播与发现，让好友在同一网络里找得到、连得上这台手机。
 * 何时开、何时停由 [PeerRuntime.sync] 决定；通知上的「关闭」等于关掉「让好友找到我」。
 */
class PeerService : Service() {
    private val runtime get() = (application as MikaApp).peers

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaskService.ensureChannels(this)
        if (intent?.action == ACTION_TURN_OFF) runtime.setDiscoverable(false)
        val foreground = enterForeground(
            NOTIFICATION_ID,
            onFailure = { Log.w(TAG, "peer service could not enter the foreground", it) },
        ) { notification() }
        if (!foreground || !runtime.shouldRun()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        runtime.startNetworking { ok ->
            if (!ok) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runtime.stopNetworking()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val off = PendingIntent.getService(
            this, 1, Intent(this, PeerService::class.java).setAction(ACTION_TURN_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.peers_service_title))
            .setContentText(tr(R.string.peers_service_body))
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(TaskService.openApp(this))
            .addAction(Notification.Action.Builder(null, tr(R.string.peers_service_off), off).build())
            .build()
    }

    companion object {
        const val ACTION_TURN_OFF = "com.wangzan101.mika.peers.TURN_OFF"
        /** 与 McpService（30_001）、ChatGptSignInService（30_002）、WechatService（30_003）的前台通知错开。 */
        internal const val NOTIFICATION_ID = 30_004
        private const val TAG = "MikaPeers"
    }
}
