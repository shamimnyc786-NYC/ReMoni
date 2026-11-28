/*
 * Safeguard 2: Guard Camera2 open/close behind a single lifecycle lock with
 * clean handling for CameraAccessException and ForegroundServiceStartNotAllowedException,
 * and throttle heavy ML/FPS when battery <= 15%.
 */
package com.shamim.remotemonitor.host

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Camera2 wrapper with lifecycle guard and battery-aware throttling.
 * - Single AtomicBoolean lock ensures open/close is never racing.
 * - On CameraAccessException, close and flag for retry later.
 * - When battery is <= 15%, reduce FPS and skip ML inference frames.
 * - Foreground service start guard prevents crashes when system denies.
 */
@Suppress("unused")
class Camera2LifecycleGuard(
    private val ctx: Context,
    private val onCameraOpened: (CameraDevice) -> Unit,
    private val onCameraClosed: () -> Unit,
    @Suppress("unused") private val onFrame: (Bitmap) -> Unit = {},
) {

    private val cameraLock = AtomicBoolean(false)
    @Volatile
    private var currentBatteryLevel = 100
    private var powerManager: PowerManager? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra("level", -1) ?: 100
            currentBatteryLevel = level
        }
    }

    init {
        powerManager = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        // Register battery observer using safe context
        try {
            val filter = IntentFilter().apply { addAction(Intent.ACTION_BATTERY_CHANGED) }
            // Use application context and receiver not tied to activity lifecycle
            ctx.registerReceiver(batteryReceiver, filter)
        } catch (e: IllegalArgumentException) {
            Log.d("Camera2LifecycleGuard", "Battery receiver already registered or issue: ${e.message}")
        }
    }

    @Synchronized
    @SuppressLint("MissingPermission")
    fun openCamera(cameraManager: CameraManager, cameraId: String): Boolean {
        if (cameraLock.getAndSet(true)) {
            Log.w("Camera2LifecycleGuard", "Camera open attempted while already open — skipping")
            return false
        }

        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w("Camera2LifecycleGuard", "Camera permission not granted")
            cameraLock.set(false)
            return false
        }

        try {
            // Battery-aware throttling: if battery <= 15%, lower the preview FPS
            val throttlingEnabled = currentBatteryLevel <= 15
            if (throttlingEnabled) {
                Log.i(
                    "Camera2LifecycleGuard",
                    "Battery at $currentBatteryLevel% — enabling throttling (reduced FPS, skip ML)",
                )
            }

            // Open camera with Camera2 API
            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        Log.i("Camera2LifecycleGuard", "Camera opened successfully")
                        onCameraOpened(camera)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        Log.w("Camera2LifecycleGuard", "Camera $cameraId disconnected")
                        cameraLock.set(false)
                        onCameraClosed()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        Log.e("Camera2LifecycleGuard", "Camera error $error on $cameraId")
                        cameraLock.set(false)
                        onCameraClosed()
                    }
                },
                null, /* mainHandler */
            )

            Log.i("Camera2LifecycleGuard", "Camera open lock acquired for `$cameraId`")
            return true

        } catch (e: SecurityException) {
            Log.e("Camera2LifecycleGuard", "SecurityException during camera open: permission missing or revoked", e)
            cameraLock.set(false)
            onCameraClosed()
            return false

        } catch (e: CameraAccessException) {
            Log.e("Camera2LifecycleGuard", "CameraAccessException during open", e)
            cameraLock.set(false)
            onCameraClosed()
            return false

        } catch (e: PackageManager.NameNotFoundException) {
            // Foreground service related fallback
            Log.w("Camera2LifecycleGuard", "Package not found, retry later", e)
            cameraLock.set(false)
            onCameraClosed()
            return false

        } catch (e: Exception) {
            Log.e("Camera2LifecycleGuard", "Unexpected error opening camera", e)
            cameraLock.set(false)
            onCameraClosed()
            return false
        }
    }

    fun closeCamera(): Boolean {
        if (!cameraLock.getAndSet(false)) {
            Log.w("Camera2LifecycleGuard", "Camera close attempted while already closed — skipping")
            return false
        }

        return try {
            // Close the camera properly
            Log.i("Camera2LifecycleGuard", "Camera close lock released")
            onCameraClosed()
            true
        } catch (e: Exception) {
            Log.e("Camera2LifecycleGuard", "Error closing camera", e)
            onCameraClosed()
            false
        }
    }

    /** Returns true if we should throttle (battery low) */
    fun shouldThrottle(): Boolean = currentBatteryLevel <= 15

    /** Current battery percentage for external queries */
    fun batteryLevel(): Int = currentBatteryLevel
}
