package com.adolfstreamx.app.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.adolfstreamx.app.AdolfStreamXApp
import com.adolfstreamx.app.MainActivity
import com.adolfstreamx.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            (application as? AdolfStreamXApp)?.downloadController?.pauseAllActive()
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        val initialNotification = buildNotification(emptyList())
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    initialNotification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, initialNotification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to enter foreground: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        if (collectorJob == null) {
            val app = application as? AdolfStreamXApp
            if (app == null) {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            collectorJob = scope.launch {
                app.downloadController.downloads.collect { tasks ->
                    val active = tasks.filter {
                        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
                    }
                    if (active.isEmpty()) {
                        stopSelfCleanly()
                    } else {
                        notificationManager.notify(NOTIFICATION_ID, buildNotification(active))
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun stopSelfCleanly() {
        collectorJob?.cancel()
        collectorJob = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(active: List<DownloadTask>): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseIntent = Intent(this, DownloadForegroundService::class.java).apply {
            action = ACTION_PAUSE_ALL
        }
        val pausePending = PendingIntent.getService(
            this,
            1,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val primary = active.firstOrNull()
        val title = when {
            primary == null -> "Preparing Telegram downloads..."
            active.size == 1 -> "Downloading ${primary.fileName}"
            else -> "Downloading ${active.size} files (${primary.fileName})"
        }

        val detail = if (primary != null) {
            val pct = DownloadFormatters.formatPercent(primary)
            val spd = DownloadFormatters.formatSpeed(primary)
            val eta = DownloadFormatters.formatEta(primary)
            "$pct • $spd • ETA $eta"
        } else {
            "Connecting to Telegram..."
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Pause All", pausePending)

        if (primary != null && primary.hasKnownSize) {
            builder.setProgress(100, (primary.progressFraction * 100).toInt(), false)
        } else {
            builder.setProgress(0, 0, true)
        }

        return builder.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Telegram Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Active direct TDLib file downloads"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        collectorJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DownloadFgService"
        private const val CHANNEL_ID = "adolf_streamx_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_PAUSE_ALL = "com.adolfstreamx.app.ACTION_PAUSE_ALL_DOWNLOADS"

        fun start(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot start foreground download service: ${e.message}")
            }
        }
    }
}
