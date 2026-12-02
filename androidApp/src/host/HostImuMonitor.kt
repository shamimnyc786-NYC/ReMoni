package com.shamim.remotemonitor.host

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.shamim.remotemonitor.analysis.ImuObservation
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Low-power, lifecycle-safe Host IMU observer (`SENSOR_DELAY_NORMAL`, ~5 Hz) feeding
 * [com.shamim.remotemonitor.analysis.PresenceFusionEngine] so physical bumps, table
 * vibrations, or handheld movement do not trigger false visual presence alerts.
 */
class HostImuMonitor(
    context: Context,
    private val onObservation: (ImuObservation) -> Unit = {},
) : SensorEventListener {
    private val sensorManager = context.applicationContext
        .getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val registered = AtomicBoolean(false)
    private var usingLinearAccel = false

    // High-pass gravity estimator when falling back to TYPE_ACCELEROMETER.
    private val gravity = FloatArray(3)
    private var gravityInitialized = false
    private var emaMag = 0f
    private var emaVar = 0f

    @Volatile
    var latestObservation: ImuObservation = ImuObservation()
        private set

    fun start(): Boolean {
        val mgr = sensorManager ?: return false
        if (!registered.compareAndSet(false, true)) return true

        val linear = mgr.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val sensor = if (linear != null) {
            usingLinearAccel = true
            linear
        } else {
            usingLinearAccel = false
            mgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        }
        if (sensor == null) {
            registered.set(false)
            return false
        }
        gravityInitialized = false
        emaMag = 0f
        emaVar = 0f
        val ok = runCatching {
            mgr.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, 1_000_000)
        }.getOrDefault(false)
        if (!ok) {
            registered.set(false)
            Log.w(TAG, "Failed to register IMU sensor listener")
        }
        return ok
    }

    fun stop() {
        if (!registered.getAndSet(false)) return
        runCatching { sensorManager?.unregisterListener(this) }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        if (e.values.size < 3) return

        val lx: Float
        val ly: Float
        val lz: Float
        if (usingLinearAccel) {
            lx = e.values[0]
            ly = e.values[1]
            lz = e.values[2]
        } else {
            if (!gravityInitialized) {
                gravity[0] = e.values[0]
                gravity[1] = e.values[1]
                gravity[2] = e.values[2]
                gravityInitialized = true
            } else {
                gravity[0] = 0.8f * gravity[0] + 0.2f * e.values[0]
                gravity[1] = 0.8f * gravity[1] + 0.2f * e.values[1]
                gravity[2] = 0.8f * gravity[2] + 0.2f * e.values[2]
            }
            lx = e.values[0] - gravity[0]
            ly = e.values[1] - gravity[1]
            lz = e.values[2] - gravity[2]
        }

        val mag = sqrt((lx * lx + ly * ly + lz * lz).toDouble()).toFloat()
        val diff = mag - emaMag
        emaMag += 0.25f * diff
        emaVar += 0.25f * (diff * diff - emaVar)

        val obs = ImuObservation(
            linearAccelMps2 = mag,
            accelVariance = emaVar.coerceAtLeast(0f),
            isDeviceMoving = mag >= 1.65f || emaVar >= 0.85f,
            timestampMs = System.currentTimeMillis(),
        )
        latestObservation = obs
        onObservation(obs)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val TAG = "RemoteMonitorHost"
    }
}
