package com.example.download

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
import com.example.GnDownloaderApp
import com.example.MainActivity
import com.example.R
import com.example.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            (application as GnDownloaderApp).downloadEngine.pauseAll()
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val initialNotif = buildNotification(
            ActiveTransferSummary(activeCount = 1, primaryFileName = getString(R.string.app_name))
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, initialNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, initialNotif)
        }

        if (monitorJob == null) {
            val engine = (application as GnDownloaderApp).downloadEngine
            val manager = getSystemService(NotificationManager::class.java)
            monitorJob = scope.launch {
                engine.summary.collect { summary ->
                    if (summary.activeCount <= 0) {
                        // Brief grace period before stopping service in case a queued task is starting
                        delay(1200L)
                        if (engine.summary.value.activeCount <= 0) {
                            stopSelfSafely()
                        }
                    } else {
                        manager.notify(NOTIF_ID, buildNotification(summary))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopSelfSafely() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(summary: ActiveTransferSummary): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (summary.activeCount <= 1 && summary.primaryFileName.isNotBlank()) {
            summary.primaryFileName
        } else {
            "${summary.activeCount} active transfers"
        }
        val speedText = FormatUtils.formatSpeed(summary.aggregateSpeedBytesPerSec)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText("$speedText • ${summary.overallProgressPercent}%")
            .setProgress(100, summary.overallProgressPercent, summary.overallProgressPercent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Pause All", pauseIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "gn_downloads_channel"
        const val NOTIF_ID = 4102
        const val ACTION_START_OR_SYNC = "com.example.action.START_OR_SYNC"
        const val ACTION_PAUSE_ALL = "com.example.action.PAUSE_ALL"
    }
}
