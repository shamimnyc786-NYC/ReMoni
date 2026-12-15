package com.shamim.remotemonitor.host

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
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.shamim.remotemonitor.MainActivity
import com.shamim.remotemonitor.R

class HostMonitorService : Service(), LifecycleOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile
    private var foregroundPromoted: Boolean = false
    @Volatile
    private var activeFgsTypeMask: Int = 0
    private var lastNotificationNotifyMs = 0L
    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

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
                setStoppedByUser(applicationContext, stopped = false)
                isServiceRunning = true
                lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                if (controller.uiState.value.connectedViewers > 0) {
                    acquireWifiLock()
                } else {
                    releaseWifiLock()
                }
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
                if ((resultCode == Activity.RESULT_OK) && (projectionData != null)) {
                    setStoppedByUser(applicationContext, stopped = false)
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
                return if (controller.uiState.value.serverRunning) {
                    val cameraFgsActive = promoteForeground(withMediaProjection = false)
                    controller.attachServiceLifecycle(this, cameraFgsActive)
                    START_STICKY
                } else {
                    isServiceRunning = false
                    releaseWifiLock()
                    stopForegroundAndSelf()
                    START_NOT_STICKY
                }
            }

            ACTION_STOP -> {
                setStoppedByUser(applicationContext, stopped = true)
                isServiceRunning = false
                controller.attachServiceLifecycle(null, hasCameraFgs = false)
                controller.stopAll()
                releaseWifiLock()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }

            else -> {
                // Null-action starts are automatic (sticky restart, power events), never a user start.
                if (isStoppedByUser(applicationContext)) {
                    isServiceRunning = false
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
                isServiceRunning = true
                lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                if (controller.uiState.value.connectedViewers > 0) {
                    acquireWifiLock()
                } else {
                    releaseWifiLock()
                }
                val cameraFgsActive = promoteForeground(withMediaProjection = false)
                controller.attachServiceLifecycle(this, cameraFgsActive)
                controller.startServer()
                return START_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!isStoppedByUser(applicationContext)) {
            Log.i(TAG, "Task removed from recents; ensuring HostMonitorService stays alive")
            startService(applicationContext)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "FGS timeout received (startId=$startId, type=$fgsType); gracefully re-evaluating FGS")
        val controller = HostController.getInstance(applicationContext)
        val hasCameraOrAudio = (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED) ||
            (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED)
        if (hasCameraOrAudio || controller.uiState.value.screenStreaming) {
            val camActive = promoteForeground(
                withMediaProjection = controller.uiState.value.screenStreaming,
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
        hasCameraFgsCapability = false
        foregroundPromoted = false
        activeFgsTypeMask = 0
        HostController.getInstance(applicationContext)
            .attachServiceLifecycle(null, hasCameraFgs = false)
        releaseWifiLock()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    private inline fun <T> withFgsPromoteWakeLock(block: () -> T): T {
        val pm = applicationContext.getSystemService(POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteMonitor:FgsPromote")?.apply {
                setReferenceCounted(false)
                acquire(FGS_PROMOTE_WAKE_LOCK_TIMEOUT_MS)
            }
        }.getOrNull()
        return try {
            block()
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
    }

    fun updateActiveViewers(count: Int) {
        if (count > 0) {
            acquireWifiLock()
        } else {
            releaseWifiLock()
        }
    }

    private fun acquireWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) return
            val wm = (applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager) ?: return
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
        if (wifiLock?.isHeld == true) wifiLock?.release()
        wifiLock = null
    }



    private fun promoteForeground(withMediaProjection: Boolean): Boolean = withFgsPromoteWakeLock {
        val state = HostController.getInstance(applicationContext).uiState.value
        val notification = buildNotification(
            screenSharing = withMediaProjection,
            audioStreaming = state.audioStreaming,
            cameraStreaming = state.cameraStreaming,
        )

        val hasCameraPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val hasAudioPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0) }
            foregroundPromoted = true
            activeFgsTypeMask = 0
            hasCameraFgsCapability = hasCameraPerm
            return@withFgsPromoteWakeLock hasCameraPerm
        }

        val desiredMask = BackgroundCameraPolicy.computeForegroundServiceMask(
            sdkInt = Build.VERSION.SDK_INT,
            hasCameraPermission = hasCameraPerm,
            hasAudioPermission = hasAudioPerm,
            withMediaProjection = withMediaProjection,
        )

        // Android 14+ (API 34+): always declare explicit FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        // on the initial startForeground() call before layering camera/microphone/mediaProjection.
        // Never uses dataSync (6h cap).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (!foregroundPromoted) {
                try {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, baseType)
                    foregroundPromoted = true
                    activeFgsTypeMask = baseType
                } catch (e: Exception) {
                    Log.e(TAG, "Initial promoteForeground(SPECIAL_USE) failed: ${e.message}", e)
                    hasCameraFgsCapability = false
                    return@withFgsPromoteWakeLock false
                }
            }

            val result = BackgroundCameraPolicy.resolveApi34ForegroundPromotion(
                currentMask = activeFgsTypeMask,
                desiredMask = desiredMask,
                tryApplyMask = { candidateMask ->
                    runCatching {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notification,
                            candidateMask,
                        )
                        true
                    }.onFailure { e ->
                        Log.w(
                            TAG,
                            "promoteForeground(mask=$candidateMask) failed: ${e.message}",
                        )
                    }.getOrDefault(defaultValue = false)
                },
                updateNotificationOnly = {
                    val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
                    if (nm != null) {
                        runCatching { nm.notify(NOTIFICATION_ID, notification) }
                    } else {
                        runCatching {
                            ServiceCompat.startForeground(
                                this,
                                NOTIFICATION_ID,
                                notification,
                                activeFgsTypeMask,
                            )
                        }
                    }
                },
            )
            activeFgsTypeMask = result.activeMask
            hasCameraFgsCapability = result.hasCameraFgsCapability
            return@withFgsPromoteWakeLock result.hasCameraFgsCapability
        }

        if (foregroundPromoted && (activeFgsTypeMask == desiredMask)) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastNotificationNotifyMs >= 1000L) {
                    lastNotificationNotifyMs = now
                    runCatching { nm.notify(NOTIFICATION_ID, notification) }
                }
                val camActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    (activeFgsTypeMask and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0
                } else {
                    hasCameraPerm
                }
                hasCameraFgsCapability = camActive
                return@withFgsPromoteWakeLock camActive
            }
        }

        return@withFgsPromoteWakeLock try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, desiredMask)
            foregroundPromoted = true
            activeFgsTypeMask = desiredMask
            val camActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                (desiredMask and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0
            } else {
                hasCameraPerm
            }
            hasCameraFgsCapability = camActive
            camActive
        } catch (e: Exception) {
            Log.e(TAG, "promoteForeground(typeMask=$desiredMask) failed: ${e.message}", e)
            hasCameraFgsCapability = false
            false
        }
    }

    private fun stopForegroundAndSelf() {
        hasCameraFgsCapability = false
        foregroundPromoted = false
        activeFgsTypeMask = 0
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            SERVICE_CHANNEL_ID,
            "RemoteMonitor Host Service",
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(channel)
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
        private const val FGS_PROMOTE_WAKE_LOCK_TIMEOUT_MS = 10_000L

        @Volatile
        private var isServiceRunning: Boolean = false

        private const val STATE_PREFS = "host_service_state"
        private const val KEY_STOPPED_BY_USER = "stopped_by_user"

        @Volatile
        private var cachedStoppedByUser: Boolean? = null

        /** Persisted so "Stop Server" survives process death and reboot until the user starts it again. */
        fun isStoppedByUser(context: Context): Boolean {
            cachedStoppedByUser?.let { return it }
            val loaded = context.applicationContext.getSharedPreferences(STATE_PREFS, MODE_PRIVATE)
                .getBoolean(KEY_STOPPED_BY_USER, false)
            cachedStoppedByUser = loaded
            return loaded
        }

        private fun setStoppedByUser(context: Context, stopped: Boolean) {
            if (cachedStoppedByUser == stopped) return
            cachedStoppedByUser = stopped
            context.applicationContext.getSharedPreferences(STATE_PREFS, MODE_PRIVATE)
                .edit { putBoolean(KEY_STOPPED_BY_USER, stopped) }
        }

        @Volatile
        var hasCameraFgsCapability: Boolean = false
            private set

        val isRunning: Boolean
            get() = isServiceRunning

        const val ACTION_START = "com.shamim.remotemonitor.action.START"
        const val ACTION_REFRESH_FOREGROUND = "com.shamim.remotemonitor.action.REFRESH_FOREGROUND"
        const val ACTION_START_PROJECTION = "com.shamim.remotemonitor.action.START_PROJECTION"
        const val ACTION_STOP_PROJECTION = "com.shamim.remotemonitor.action.STOP_PROJECTION"
        const val ACTION_STOP = "com.shamim.remotemonitor.action.STOP"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        /** For boot, watchdog and other automatic triggers: honours an earlier user stop. */
        fun startServiceAutomatically(context: Context) {
            if (isStoppedByUser(context)) {
                Log.i(TAG, "Automatic start skipped: host was stopped by the user")
                return
            }
            startService(context)
        }

        fun startService(context: Context) {
            val intent = Intent(context, HostMonitorService::class.java).setAction(ACTION_START)
            runCatching {
                context.startForegroundService(intent)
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
            context.startForegroundService(intent)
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
