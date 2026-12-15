package com.shamim.remotemonitor.host

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.shamim.remotemonitor.protocol.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

class HostTelemetryCollector(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val onTransmit: (WireMessage.HostHealthTelemetry) -> Unit
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val _telemetryState = MutableStateFlow(
        WireMessage.HostHealthTelemetry(deviceModel = Build.MODEL)
    )
    val telemetryState: StateFlow<WireMessage.HostHealthTelemetry> = _telemetryState.asStateFlow()

    private var accelSensor: Sensor? = null
    private var proximitySensor: Sensor? = null

    private val hostServiceStartTimeMs = SystemClock.elapsedRealtime()

    private var job: Job? = null
    @Volatile
    private var batteryReceiverRegistered = false

    @Volatile
    private var activeViewersCount = 0

    fun setActiveViewers(count: Int) {
        activeViewersCount = count.coerceAtLeast(0)
    }

    // Mutable fields to avoid allocations in SensorEventListener
    @Volatile private var latestAccelPeakG = 0f
    @Volatile private var latestProximityNear: Boolean? = null
    @Volatile private var latestProximityCm: Float? = null

    private var gravityInitialized = false
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 0f

    private var lastThermalHeadroomPollMs = 0L
    private var cachedThermalHeadroom: Float? = null
    private var lastTelemetryLogMs = 0L

    private val lastImmediatePushMs = AtomicLong(0L)

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val percent = if (level >= 0 && scale > 0) (level * 100) / scale else null

                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

                val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
                val chargeSource = when (plugged) {
                    BatteryManager.BATTERY_PLUGGED_AC -> "AC"
                    BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                    BatteryManager.BATTERY_PLUGGED_WIRELESS -> "WIRELESS"
                    else -> "NONE"
                }

                val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
                val tempC = if (tempTenths != -1) tempTenths / 10f else null

                var requiresImmediatePush = false
                _telemetryState.update { old ->
                    val newState = old.copy(
                        batteryPercent = percent,
                        isCharging = isCharging,
                        chargeSource = chargeSource,
                        batteryTempC = tempC
                    )
                    if (old.isCharging != isCharging) {
                        requiresImmediatePush = true
                    }
                    newState
                }
                if (requiresImmediatePush) tryPushImmediate()
            }
        }
    }

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        gravityInitialized = false

        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

        accelSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, 1_000_000) }
        proximitySensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, 1_000_000) }

        if (!batteryReceiverRegistered) {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val sticky = runCatching { appContext.registerReceiver(batteryReceiver, filter) }.getOrNull()
            batteryReceiverRegistered = true
            if (sticky != null) {
                batteryReceiver.onReceive(appContext, sticky)
            }
        }

        job = coroutineScope.launch(Dispatchers.Default) {
            while (isActive) {
                tickAndTransmit()
                val delayMs = if (activeViewersCount > 0) 1500L else 12_000L
                delay(delayMs)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        sensorManager?.unregisterListener(this)
        if (batteryReceiverRegistered) {
            batteryReceiverRegistered = false
            try {
                appContext.unregisterReceiver(batteryReceiver)
            } catch (_: Exception) {
                // Ignored if not registered
            }
        }
    }

    private fun tryPushImmediate() {
        val now = SystemClock.elapsedRealtime()
        val last = lastImmediatePushMs.get()
        if (now - last >= 250L && lastImmediatePushMs.compareAndSet(last, now)) {
            coroutineScope.launch(Dispatchers.Default) {
                tickAndTransmit()
            }
        }
    }

    private fun pollThermalHeadroomIfDue(nowElapsedMs: Long): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (lastThermalHeadroomPollMs == 0L || (nowElapsedMs - lastThermalHeadroomPollMs) >= THERMAL_HEADROOM_POLL_MS) {
            lastThermalHeadroomPollMs = nowElapsedMs
            val sampled = runCatching { powerManager?.getThermalHeadroom(10) }
                .getOrNull()
                ?.takeIf { it.isFinite() }
            if (sampled != null) {
                cachedThermalHeadroom = sampled
            }
        }
        return cachedThermalHeadroom
    }

    private fun tickAndTransmit() {
        val now = SystemClock.elapsedRealtime()
        val bootUptimeSec = now / 1000L
        val serviceUptimeSec = (now - hostServiceStartTimeMs) / 1000L

        val thermalStatusStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when (powerManager?.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "NONE"
                PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
                PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
                PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
                PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
                else -> null
            }
        } else null

        val thermalHeadroom = pollThermalHeadroomIfDue(now)

        val currentPeakG = latestAccelPeakG
        latestAccelPeakG = 0f // Reset for next window

        val motionState = if (currentPeakG >= MOTION_ACTIVE_THRESHOLD_G) "ACTIVE" else "IDLE"

        var snapshot: WireMessage.HostHealthTelemetry? = null
        var notableChange = false

        _telemetryState.update { old ->
            if (old.thermalStatus != thermalStatusStr ||
                old.motionState != motionState ||
                old.proximityNear != latestProximityNear
            ) {
                notableChange = true
            }

            val newState = old.copy(
                thermalStatus = thermalStatusStr,
                thermalHeadroom = thermalHeadroom,
                hostServiceUptimeSec = serviceUptimeSec,
                deviceBootUptimeSec = bootUptimeSec,
                motionState = motionState,
                accelPeakG = currentPeakG,
                proximityNear = latestProximityNear,
                proximityCm = latestProximityCm,
                timestampMs = System.currentTimeMillis()
            )
            snapshot = newState
            newState
        }

        snapshot?.let { tel ->
            onTransmit(tel)
            if (lastTelemetryLogMs == 0L || notableChange || (now - lastTelemetryLogMs) >= TELEMETRY_LOG_INTERVAL_MS) {
                lastTelemetryLogMs = now
                Log.i(
                    TAG,
                    String.format(
                        Locale.US,
                        "HostHealthTelemetry TX: model=%s batteryPercent=%s batteryTempC=%s isCharging=%s chargeSource=%s " +
                            "thermalStatus=%s thermalHeadroom=%s hostServiceUptimeSec=%s deviceBootUptimeSec=%s " +
                            "motionState=%s accelPeakG=%.2f proximityNear=%s proximityCm=%s",
                        tel.deviceModel,
                        tel.batteryPercent,
                        tel.batteryTempC,
                        tel.isCharging,
                        tel.chargeSource,
                        tel.thermalStatus,
                        tel.thermalHeadroom,
                        tel.hostServiceUptimeSec,
                        tel.deviceBootUptimeSec,
                        tel.motionState,
                        tel.accelPeakG ?: 0f,
                        tel.proximityNear,
                        tel.proximityCm,
                    ),
                )
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val g = sqrt(x * x + y * y + z * z) / 9.81f
                if (g.isFinite() && g > latestAccelPeakG) {
                    val crossedActive = latestAccelPeakG < MOTION_ACTIVE_THRESHOLD_G &&
                        g >= MOTION_ACTIVE_THRESHOLD_G &&
                        _telemetryState.value.motionState != "ACTIVE"
                    latestAccelPeakG = g
                    if (crossedActive) tryPushImmediate()
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!gravityInitialized) {
                    gravityX = event.values[0]
                    gravityY = event.values[1]
                    gravityZ = event.values[2]
                    gravityInitialized = true
                    return
                }
                val alpha = 0.8f
                gravityX = alpha * gravityX + (1 - alpha) * event.values[0]
                gravityY = alpha * gravityY + (1 - alpha) * event.values[1]
                gravityZ = alpha * gravityZ + (1 - alpha) * event.values[2]

                val linearX = event.values[0] - gravityX
                val linearY = event.values[1] - gravityY
                val linearZ = event.values[2] - gravityZ

                val g = sqrt(linearX * linearX + linearY * linearY + linearZ * linearZ) / 9.81f
                if (g.isFinite() && g > latestAccelPeakG) {
                    val crossedActive = latestAccelPeakG < MOTION_ACTIVE_THRESHOLD_G &&
                        g >= MOTION_ACTIVE_THRESHOLD_G &&
                        _telemetryState.value.motionState != "ACTIVE"
                    latestAccelPeakG = g
                    if (crossedActive) tryPushImmediate()
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                val cm = event.values[0]
                val near = cm < event.sensor.maximumRange && cm < 5.0f

                val changed = latestProximityNear != near
                latestProximityCm = if (cm.isFinite()) cm else null
                latestProximityNear = near

                if (changed) tryPushImmediate()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        private const val TAG = "HostTelemetry"
        private const val MOTION_ACTIVE_THRESHOLD_G = 0.15f
        private const val THERMAL_HEADROOM_POLL_MS = 12_000L
        private const val TELEMETRY_LOG_INTERVAL_MS = 5_000L
    }
}
