package com.example.remotemonitor.host

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.remotemonitor.MainActivity
import com.example.remotemonitor.R

class HostMonitorService : Service(), LifecycleOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private var wifiLock: WifiManager.WifiLock? = null
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = HostController.getInstance(applicationContext)
        when (intent?.action) {
            ACTION_START -> {
                isServiceRunning = true
                lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                acquireWifiLock()
                val cameraFgsActive = promoteForeground(
                    withMediaProjection = controller.uiState.value.screenStreaming,
                )
                controller.attachServiceLifecycle(this, cameraFgsActive)
                controller.startServer()
                return START_STICKY
            }

            ACTION_REFRESH_FOREGROUND -> {
                if (!controller.uiState.value.serverRunning && !controller.uiState.value.screenStreaming) {
                    isServiceRunning = false
                    releaseWifiLock()
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
                isServiceRunning = true
                lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                val cameraFgsActive = promoteForeground(
                    withMediaProjection = controller.uiState.value.screenStreaming,
                )
                controller.attachServiceLifecycle(this, cameraFgsActive)
                return START_STICKY
            }

            ACTION_START_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val projectionData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }
                if (resultCode == Activity.RESULT_OK && projectionData != null) {
                    isServiceRunning = true
                    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                    acquireWifiLock()
                    val cameraFgsActive = promoteForeground(withMediaProjection = true)
                    controller.attachServiceLifecycle(this, cameraFgsActive)
                    controller.startServer()
                    val started = controller.startScreenCapture(resultCode, projectionData)
                    if (!started) {
                        val fallbackCameraFgs = promoteForeground(withMediaProjection = false)
                        controller.attachServiceLifecycle(this, fallbackCameraFgs)
                    }
                    return START_STICKY
                } else {
                    // Always satisfy startForegroundService() contract to avoid ForegroundServiceDidNotStartInTimeException.
                    val fallbackCameraFgs = promoteForeground(
                        withMediaProjection = controller.uiState.value.screenStreaming,
                    )
                    if (controller.uiState.value.serverRunning) {
                        isServiceRunning = true
                        controller.attachServiceLifecycle(this, fallbackCameraFgs)
                        return START_STICKY
                    }
                    isServiceRunning = false
                    releaseWifiLock()
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
            }

            ACTION_STOP_PROJECTION -> {
                controller.stopScreenCapture()
                if (controller.uiState.value.serverRunning) {
                    val cameraFgsActive = promoteForeground(withMediaProjection = false)
                    controller.attachServiceLifecycle(this, cameraFgsActive)
                    return START_STICKY
                } else {
                    isServiceRunning = false
                    releaseWifiLock()
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
            }

            ACTION_STOP -> {
                isServiceRunning = false
                controller.attachServiceLifecycle(null, hasCameraFgs = false)
                controller.stopAll()
                releaseWifiLock()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }

            else -> {
                isServiceRunning = true
                lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                acquireWifiLock()
                val cameraFgsActive = promoteForeground(withMediaProjection = false)
                controller.attachServiceLifecycle(this, cameraFgsActive)
                controller.startServer()
                return START_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "FGS timeout received (startId=$startId, type=$fgsType); gracefully re-evaluating FGS")
        val controller = HostController.getInstance(applicationContext)
        val hasCameraOrAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasCameraOrAudio || controller.uiState.value.screenStreaming) {
            val camActive = promoteForeground(
                withMediaProjection = controller.uiState.value.screenStreaming,
                allowDataSyncFallback = false,
            )
            controller.attachServiceLifecycle(this, camActive)
        } else {
            isServiceRunning = false
            controller.attachServiceLifecycle(null, hasCameraFgs = false)
            releaseWifiLock()
            stopForegroundAndSelf()
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        HostController.getInstance(applicationContext)
            .attachServiceLifecycle(null, hasCameraFgs = false)
        releaseWifiLock()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    private fun acquireWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) return
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "RemoteMonitor:HostWifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun promoteForeground(
        withMediaProjection: Boolean,
        allowDataSyncFallback: Boolean = true,
    ): Boolean {
        val state = HostController.getInstance(applicationContext).uiState.value
        val notification = buildNotification(
            screenSharing = withMediaProjection,
            audioStreaming = state.audioStreaming,
            cameraStreaming = state.cameraStreaming,
        )
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0) }
            return hasCameraPerm
        }

        val mediaProjBit = if (withMediaProjection) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }

        // Prefer camera/microphone FGS types WITHOUT dataSync on Android 15+ so the OS 6-hour
        // dataSync timeout does not interrupt 24/7 standalone monitoring.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val candidates = buildList {
                if (hasCameraPerm && hasAudioPerm) {
                    add(
                        (mediaProjBit or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) to true,
                    )
                }
                if (hasAudioPerm) {
                    add((mediaProjBit or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) to false)
                }
                if (hasCameraPerm) {
                    add((mediaProjBit or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) to true)
                }
                if (withMediaProjection) {
                    add(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION to false)
                }
            }
            for ((typeMask, includesCamera) in candidates) {
                val ok = runCatching {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, typeMask)
                    true
                }.onFailure { e ->
                    Log.w(TAG, "FGS promotion (mask=$typeMask) deferred: ${e.message}")
                }.getOrDefault(false)
                if (ok) return includesCamera
            }
        }

        if (!allowDataSyncFallback) return false

        val fallbackType = mediaProjBit or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallbackType)
        }.onFailure { e ->
            Log.e(TAG, "promoteForeground(mediaProjection=$withMediaProjection) failed: ${e.message}", e)
        }
        return false
    }

    private fun stopForegroundAndSelf() {
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                "RemoteMonitor Host Service",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        screenSharing: Boolean,
        audioStreaming: Boolean,
        cameraStreaming: Boolean,
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, HostMonitorService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val activeStreams = buildList {
            if (audioStreaming) add("Ambient Mic")
            if (cameraStreaming) add("Camera")
            if (screenSharing) add("Screen")
        }
        val text = if (activeStreams.isNotEmpty()) {
            "Host live • Streaming ${activeStreams.joinToString(" + ")}"
        } else {
            "Host server active • Listening for RemoteMonitor viewers"
        }
        return NotificationCompat.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("RemoteMonitor Host")
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .addAction(0, "Stop Server", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "RemoteMonitorHost"
        private const val SERVICE_CHANNEL_ID = "remotemonitor_host_service"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        private var isServiceRunning: Boolean = false

        const val ACTION_START = "com.example.remotemonitor.action.START"
        const val ACTION_REFRESH_FOREGROUND = "com.example.remotemonitor.action.REFRESH_FOREGROUND"
        const val ACTION_START_PROJECTION = "com.example.remotemonitor.action.START_PROJECTION"
        const val ACTION_STOP_PROJECTION = "com.example.remotemonitor.action.STOP_PROJECTION"
        const val ACTION_STOP = "com.example.remotemonitor.action.STOP"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        fun startService(context: Context) {
            val intent = Intent(context, HostMonitorService::class.java).setAction(ACTION_START)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { e ->
                Log.e(TAG, "Failed to start HostMonitorService: ${e.message}", e)
                HostController.getInstance(context).startServer()
            }
        }

        fun refreshForeground(context: Context) {
            val state = HostController.getInstance(context).uiState.value
            if (!isServiceRunning || (!state.serverRunning && !state.screenStreaming)) {
                return
            }
            val intent = Intent(context, HostMonitorService::class.java)
                .setAction(ACTION_REFRESH_FOREGROUND)
            // Use startService() rather than startForegroundService() because the service is already
            // running in the foreground; avoids Android 12+ background FGS start restrictions.
            runCatching { context.startService(intent) }
        }

        fun startScreenProjection(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, HostMonitorService::class.java)
                .setAction(ACTION_START_PROJECTION)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_PROJECTION_DATA, data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopScreenProjection(context: Context) {
            val intent = Intent(context, HostMonitorService::class.java).setAction(ACTION_STOP_PROJECTION)
            context.startService(intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, HostMonitorService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
