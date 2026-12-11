package com.meernasir.githubmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service with a persistent progress notification. It keeps the app process alive and holds a
 * partial WakeLock plus a Wi-Fi lock while a file is being downloaded OR uploaded, so the connection is not
 * dropped when you press Home, minimise or hide the app.
 *
 * Several jobs can run at once: every [start] adds one job and every [stop] removes one; the service only
 * stops (and the locks are only released) when the last job has finished.
 */
class DownloadService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra("title") ?: "Working"
        val upload = intent?.getBooleanExtra("upload", false) ?: false
        ensureChannel(this)
        val n = build(this, title, -1, "Starting...", upload)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (_: Exception) {
        }
        acquireLocks()
        return START_NOT_STICKY
    }

    private fun acquireLocks() {
        try {
            if (wakeLock?.isHeld != true) {
                val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GitHubManager:transfer").apply {
                    setReferenceCounted(false)
                    acquire(3 * 60 * 60 * 1000L)
                }
            }
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "GitHubManager:transfer").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) { }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "transfers"
        private const val NOTIF_ID = 4711
        private val jobs = AtomicInteger(0)

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Uploads and downloads", NotificationManager.IMPORTANCE_LOW))
                }
            }
        }

        private fun build(ctx: Context, title: String, percent: Int, text: String, upload: Boolean): Notification {
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(if (upload) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
            if (percent >= 0) b.setProgress(100, percent, false) else b.setProgress(0, 0, true)
            return b.build()
        }

        /** Starts (or joins) the foreground service. Call from the foreground, before the transfer begins. */
        fun start(ctx: Context, title: String, upload: Boolean = false) {
            jobs.incrementAndGet()
            try {
                ContextCompat.startForegroundService(
                    ctx.applicationContext,
                    Intent(ctx.applicationContext, DownloadService::class.java).putExtra("title", title).putExtra("upload", upload)
                )
            } catch (_: Exception) {
            }
        }

        fun progress(ctx: Context, title: String, percent: Int, text: String, upload: Boolean = false) {
            try {
                ensureChannel(ctx)
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, build(ctx, title, percent, text, upload))
            } catch (_: Exception) {
            }
        }

        /** Marks one job finished; the service stops when no job is left. */
        fun stop(ctx: Context) {
            if (jobs.decrementAndGet() > 0) return
            jobs.set(0)
            try {
                ctx.applicationContext.stopService(Intent(ctx.applicationContext, DownloadService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
