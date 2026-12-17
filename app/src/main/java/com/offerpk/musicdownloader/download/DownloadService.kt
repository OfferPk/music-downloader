package com.offerpk.musicdownloader.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.offerpk.musicdownloader.MainActivity
import com.offerpk.musicdownloader.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the app process alive while [DownloadQueue] has work, so a
 * download survives leaving the app or swiping it away from recents
 * (before this, downloads lived only in the process and died with
 * it). The notification mirrors the queue: title, progress, how
 * many are waiting, and a Cancel button that cancels everything.
 *
 * Type dataSync: this is a user-started download of media files,
 * which is what dataSync is for. Android 14+ requires the matching
 * FOREGROUND_SERVICE_DATA_SYNC permission and the type in the
 * manifest; both are declared. The service is only ever started
 * from the foreground (a tap or a share), which Android 12+
 * requires. On Android 15 dataSync services get a 6-hour budget per
 * day — far longer than any download here.
 *
 * The notification itself does not need POST_NOTIFICATIONS to keep
 * the service foreground; that permission (asked for on first use)
 * is what makes it visible in the drawer on Android 13+.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observing = false
    private var lastNotificationKey: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_downloads_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_download_progress)
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            DownloadQueue.cancelAll()
            return START_NOT_STICKY
        }
        // Must go foreground promptly after every
        // startForegroundService() call, even if already foreground.
        showNotification(DownloadQueue.status.value, force = true)
        if (!observing) {
            observing = true
            scope.launch {
                DownloadQueue.status.collect { status ->
                    if (status == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        showNotification(status)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun showNotification(status: DownloadQueue.Status?, force: Boolean = false) {
        val notification = buildNotification(status)
        // Progress callbacks fire often; only re-post when something
        // the user can see actually changed.
        val key = notificationKey(status)
        if (!force && key == lastNotificationKey) return
        lastNotificationKey = key
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notificationKey(status: DownloadQueue.Status?): String {
        if (status == null) return "idle"
        val state = status.state
        val percent = (state as? DownloadState.Downloading)?.percent?.toInt() ?: -1
        val title = (state as? DownloadState.Downloading)?.title ?: status.label
        return "${status.label}|$title|$percent|${status.queuedCount}|${state::class.simpleName}"
    }

    private fun buildNotification(status: DownloadQueue.Status?): Notification {
        val state = status?.state
        val title = when (state) {
            is DownloadState.Downloading -> state.title
            is DownloadState.FetchingInfo ->
                getString(R.string.notif_preparing_download)
            else -> status?.label ?: getString(R.string.notif_downloading)
        }
        val percent = (state as? DownloadState.Downloading)?.percent ?: -1f
        val queued = status?.queuedCount ?: 0
        val text = buildString {
            if (percent >= 0) append("${percent.toInt()}%")
            else append(getString(R.string.notif_downloading))
            if (queued > 0) {
                append(getString(R.string.notif_queued_count, queued))
            }
        }

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent.toInt().coerceIn(0, 100), percent < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.download_cancel),
                cancel,
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 2001
        private const val ACTION_CANCEL =
            "com.offerpk.musicdownloader.action.CANCEL_DOWNLOADS"
    }
}
