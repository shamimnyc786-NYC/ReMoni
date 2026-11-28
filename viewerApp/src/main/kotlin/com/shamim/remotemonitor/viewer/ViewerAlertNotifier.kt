package com.shamim.remotemonitor.viewer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shamim.remotemonitor.analysis.AlertTrigger

/**
 * Posts high-priority bilingual alert notifications. Tapping any alert opens
 * [ViewerMainActivity] straight into fullscreen Camera + Live CC via
 * [ViewerMainActivity.EXTRA_OPEN_FULLSCREEN_CAMERA].
 */
class ViewerAlertNotifier(private val appContext: Context) {

    @Suppress("MissingPermission")
    fun notify(trigger: AlertTrigger) {
        ensureChannel()
        val openIntent = Intent(appContext, ViewerMainActivity::class.java)
            .setAction(ACTION_OPEN_ALERT)
            .putExtra(ViewerMainActivity.EXTRA_OPEN_WATCHDOG_TRIAGE, true)
            .putExtra(ViewerMainActivity.EXTRA_ALERT_TITLE, trigger.title)
            .putExtra(ViewerMainActivity.EXTRA_ALERT_BODY, trigger.body)
            .putExtra(ViewerMainActivity.EXTRA_ALERT_CATEGORY, trigger.category.name)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            appContext,
            REQUEST_OPEN_CAMERA + trigger.category.ordinal,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(trigger.title)
            .setContentText(trigger.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(trigger.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)
            .build()
        runCatching {
            NotificationManagerCompat.from(appContext)
                .notify(NOTIFICATION_ID_BASE + trigger.category.ordinal, notification)
        }
    }

    fun cancelAll() {
        runCatching { NotificationManagerCompat.from(appContext).cancelAll() }
    }

    private fun ensureChannel() {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "RemoteMonitor Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Keyword, live-person, ambient drift, low battery, and host-offline alerts"
            enableVibration(true)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), null)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "remotemonitor_viewer_alerts"
        private const val ACTION_OPEN_ALERT = "com.shamim.remotemonitor.viewer.OPEN_ALERT_CAMERA"
        private const val REQUEST_OPEN_CAMERA = 4100
        private const val NOTIFICATION_ID_BASE = 4200
    }
}
