package com.shamim.remotemonitor.viewer

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Android 15/16-safe background watchdog keeping the Viewer process alive so
 * keyword, live-person, drift, battery, and offline alerts keep firing while
 * the UI is in the background.
 *
 * Deliberately uses `connectedDevice|mediaPlayback` — never `dataSync`, which
 * is subject to Android 15+'s 6-hour foreground-service timeout.
 */
class ViewerWatchdogService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching { ViewerClient.getInstance(this).setWatchdogEnabled(enabled = false) }
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        val hostLabel = intent?.getStringExtra(EXTRA_HOST_LABEL)
            .orEmpty().trim().ifEmpty { "Host" }
        acquireWakeLock()
        if (!promoteForeground(buildNotification(hostLabel))) {
            releaseWakeLock()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    // The API-31 ForegroundServiceStartNotAllowedException appears only in a catch
    // clause (never loaded unless thrown), so this is runtime-safe below API 31.
    @SuppressLint("NewApi")
    private fun promoteForeground(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0) }
            return true
        }
        // FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE exists from API 30 (R); fall back to
        // mediaPlayback alone on Q so no unknown type bits are ever passed.
        val typeMask = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, typeMask)
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.w(TAG, "Watchdog FGS start not allowed from background: ${e.message}")
            false
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Log.w(TAG, "Watchdog connectedDevice FGS denied (${e.message}); falling back to mediaPlayback")
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                    true
                }.onFailure { fallbackErr ->
                    Log.w(TAG, "Watchdog mediaPlayback FGS fallback also failed: ${fallbackErr.message}")
                }.getOrDefault(false)
            } else {
                Log.w(TAG, "Watchdog FGS start denied: ${e.message}")
                false
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Watchdog FGS start failed: ${e.message}")
            false
        }
    }

    private fun buildNotification(hostLabel: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            Intent(this, ViewerMainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, ViewerWatchdogService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("RemoteMonitor Watchdog")
            .setContentText("RemoteMonitor Watchdog • Linked to $hostLabel")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("RemoteMonitor Watchdog • Linked to $hostLabel"),
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .addAction(
                R.drawable.ic_launcher,
                "Stop Watchdog",
                stopIntent,
            )
            .build()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "RemoteMonitor Watchdog",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Ongoing background watchdog keeping host monitoring alive"
            },
        )
    }

    private fun stopForegroundAndSelf() {
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        releaseWakeLock()
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
        // Bound RemoteMonitor:ViewerWatchdog Partial WakeLock with a hard timeout (60s max per active reconnect/stream window)
        // and release deterministically whenever idle, disconnected, or backgrounded without an active audio/recording session.
        runCatching { lock.acquire(60_000L) }
        if (lock.isHeld) wakeLock = lock
    }

    private fun releaseWakeLock() {
        val lock = wakeLock
        wakeLock = null
        if (lock?.isHeld == true) {
            runCatching { lock.release() }
        }
    }

    companion object {
        private const val TAG = "ViewerWatchdog"
        private const val CHANNEL_ID = "remotemonitor_viewer_watchdog"
        private const val WAKE_LOCK_TAG = "RemoteMonitor:ViewerWatchdog"
        private const val NOTIFICATION_ID = 4001
        private const val REQUEST_OPEN_APP = 4002
        private const val REQUEST_STOP = 4003
        const val ACTION_START = "com.shamim.remotemonitor.viewer.WATCHDOG_START"
        const val ACTION_STOP = "com.shamim.remotemonitor.viewer.WATCHDOG_STOP"
        const val EXTRA_HOST_LABEL = "host_label"

        /** Idempotent start/refresh; safe to call whenever the linked host label changes. */
        fun start(context: Context, hostLabel: String) {
            val intent = Intent(context, ViewerWatchdogService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_HOST_LABEL, hostLabel)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "Watchdog start failed: ${it.message}") }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, ViewerWatchdogService::class.java))
            }
        }
    }
}
