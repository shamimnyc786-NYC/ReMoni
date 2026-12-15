package com.shamim.remotemonitor.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/**
 * Always-on Accessibility Stay-Alive watchdog for KonnectedHost.
 *
 * Android binds enabled AccessibilityServices as persistent system-managed processes and
 * automatically rebinds them after boot, OOM pressure, or task swipe. This service does NOT
 * inspect window content (`canRetrieveWindowContent=false`); its sole responsibility is keeping
 * [HostMonitorService] and the TCP 8765 host server alive continuously unless explicitly stopped.
 */
class KonnectedKeepAliveAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchdogJob: Job? = null

    @Volatile
    private var lastReviveAttemptMs: Long = 0L
    private var volumeUpPressCount = 0
    private var firstVolumeUpPressMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        isConnected = true
        Log.i(TAG, "KonnectedKeepAliveAccessibilityService connected; starting host stay-alive watchdog")
        startWatchdogLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Zero disk I/O and zero coroutine dispatch on main thread when already healthy or within cooldown.
        val nowMs = SystemClock.elapsedRealtime()
        if ((lastReviveAttemptMs > 0L) && (nowMs - lastReviveAttemptMs < HostKeepAlivePolicy.EVENT_REVIVE_COOLDOWN_MS)) {
            return
        }
        if (HostMonitorService.isRunning) {
            val serverUp = runCatching {
                HostController.getInstance(applicationContext).uiState.value.serverRunning
            }.getOrDefault(defaultValue = false)
            if (serverUp) return
        }
        serviceScope.launch {
            val action = evaluateReviveAction(SystemClock.elapsedRealtime())
            if (action != HostKeepAlivePolicy.ReviveAction.NONE) {
                executeReviveAction(action, reason = "accessibility_event")
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if ((event.keyCode != KeyEvent.KEYCODE_VOLUME_UP) ||
            (event.action != KeyEvent.ACTION_UP) ||
            (event.repeatCount > 0)
        ) {
            return false
        }

        val nowMs = SystemClock.elapsedRealtime()
        if ((volumeUpPressCount == 0) || (nowMs - firstVolumeUpPressMs > TRIPLE_VOLUME_WINDOW_MS)) {
            volumeUpPressCount = 0
            firstVolumeUpPressMs = nowMs
        }
        volumeUpPressCount++
        if (volumeUpPressCount >= TRIPLE_VOLUME_PRESS_COUNT) {
            volumeUpPressCount = 0
            firstVolumeUpPressMs = 0L
            val controller = HostController.getInstance(applicationContext)
            if (controller.uiState.value.flashlightOn) {
                controller.setFlashlight(enabled = false)
            }
        }
        // Keep normal system volume behavior; the third press also acts as the quiet torch-off shortcut.
        return false
    }

    override fun onInterrupt() {
        Log.w(TAG, "KonnectedKeepAliveAccessibilityService interrupted; watchdog remains active")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        watchdogJob?.cancel()
        watchdogJob = null
        Log.w(TAG, "KonnectedKeepAliveAccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        watchdogJob?.cancel()
        watchdogJob = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startWatchdogLoop() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            // Immediate verification on bind (bypass cooldown on first tick).
            val initialAction = HostKeepAlivePolicy.shouldAutoRevive(
                serviceRunning = HostMonitorService.isRunning,
                serverRunning = HostController.getInstance(applicationContext).uiState.value.serverRunning,
                userExplicitlyStopped = HostMonitorService.isStoppedByUser(applicationContext),
                nowMs = SystemClock.elapsedRealtime(),
                lastReviveAttemptMs = 0L,
            )
            if (initialAction != HostKeepAlivePolicy.ReviveAction.NONE) {
                executeReviveAction(initialAction, reason = "onServiceConnected")
            }

            while (isActive) {
                val jitterMs = Random.nextLong(0L, HostKeepAlivePolicy.WATCHDOG_JITTER_MAX_MS + 1L)
                delay((HostKeepAlivePolicy.WATCHDOG_INTERVAL_MS + jitterMs).milliseconds)
                val action = evaluateReviveAction(SystemClock.elapsedRealtime())
                if (action != HostKeepAlivePolicy.ReviveAction.NONE) {
                    executeReviveAction(action, reason = "watchdog_tick")
                }
            }
        }
    }

    private fun evaluateReviveAction(nowMs: Long): HostKeepAlivePolicy.ReviveAction {
        val serverRunning = runCatching {
            HostController.getInstance(applicationContext).uiState.value.serverRunning
        }.getOrDefault(defaultValue = false)
        return HostKeepAlivePolicy.shouldAutoRevive(
            serviceRunning = HostMonitorService.isRunning,
            serverRunning = serverRunning,
            userExplicitlyStopped = HostMonitorService.isStoppedByUser(applicationContext),
            nowMs = nowMs,
            lastReviveAttemptMs = lastReviveAttemptMs,
        )
    }

    private fun executeReviveAction(action: HostKeepAlivePolicy.ReviveAction, reason: String) {
        lastReviveAttemptMs = SystemClock.elapsedRealtime()
        when (action) {
            HostKeepAlivePolicy.ReviveAction.NONE -> Unit
            HostKeepAlivePolicy.ReviveAction.START_SERVICE -> {
                Log.i(TAG, "Stay-alive ($reason): reviving HostMonitorService")
                HostMonitorService.startServiceAutomatically(applicationContext)
            }
            HostKeepAlivePolicy.ReviveAction.RESTART_SERVER -> {
                Log.i(TAG, "Stay-alive ($reason): restarting TCP host server inside running service")
                HostController.getInstance(applicationContext).startServer()
                HostMonitorService.refreshForeground(applicationContext)
            }
        }
    }

    companion object {
        private const val TAG = "KonnectedKeepAliveA11y"
        private const val TRIPLE_VOLUME_PRESS_COUNT = 3
        private const val TRIPLE_VOLUME_WINDOW_MS = 1_800L

        @Volatile
        var isConnected: Boolean = false
            private set

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, KonnectedKeepAliveAccessibilityService::class.java)

        fun isServiceEnabled(context: Context): Boolean {
            if (isConnected) return true
            val appCtx = context.applicationContext
            val comp = componentName(appCtx)

            val accessibilityEnabled = runCatching {
                Settings.Secure.getInt(appCtx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            }.getOrDefault(defaultValue = false)
            if (accessibilityEnabled) {
                val enabledSetting = runCatching {
                    Settings.Secure.getString(appCtx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                }.getOrNull()
                if (HostKeepAlivePolicy.isAccessibilityServiceEnabledInSetting(
                        enabledServicesSetting = enabledSetting,
                        packageName = comp.packageName,
                        serviceClassName = comp.className,
                    )
                ) {
                    return true
                }
            }

            return runCatching {
                val am = (appCtx.getSystemService(ACCESSIBILITY_SERVICE) as? AccessibilityManager)
                    ?: return@runCatching false
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .any { info ->
                        val si = info.resolveInfo?.serviceInfo ?: return@any false
                        (si.packageName == comp.packageName) && (si.name == comp.className)
                    }
            }.getOrDefault(defaultValue = false)
        }

        fun buildOpenAccessibilitySettingsIntent(): Intent =
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}
