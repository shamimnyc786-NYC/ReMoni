package com.shamim.remotemonitor.host

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.util.Log
import android.util.Range

enum class LowLightTier {
    TIER1_HW_LLB,
    TIER2_GMS_LLB,
    TIER3_STEPPED_AE,
}

class LowLightController(private val cameraId: String) {
    private var activeTier: LowLightTier = LowLightTier.TIER3_STEPPED_AE
    private var lastSmoothedIso: Int = 400
    private var currentFpsRange: Range<Int> = Range(30, 30)

    fun evaluateTier(characteristics: CameraCharacteristics?): LowLightTier {
        if (characteristics == null) {
            activeTier = LowLightTier.TIER3_STEPPED_AE
            return activeTier
        }

        if (Build.VERSION.SDK_INT >= 35) {
            val aeModes = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
            val hasHwLlb = aeModes?.contains(CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY) == true
            if (hasHwLlb) {
                activeTier = LowLightTier.TIER1_HW_LLB
                Log.i(TAG, "LowLightController selected Tier 1 (HW Low Light Boost) for camera $cameraId")
                return activeTier
            }
        }

        if (Build.VERSION.SDK_INT >= 30) {
            val gmsSupported = runCatching {
                Class.forName("com.google.android.gms.camera.lowlightboost.LowLightBoost")
                true
            }.getOrDefault(false)
            if (gmsSupported) {
                activeTier = LowLightTier.TIER2_GMS_LLB
                Log.i(TAG, "LowLightController selected Tier 2 (GMS Low Light Boost) for camera $cameraId")
                return activeTier
            }
        }

        activeTier = LowLightTier.TIER3_STEPPED_AE
        Log.i(TAG, "LowLightController selected Tier 3 (Stepped Fixed-FPS AE) for camera $cameraId")
        return activeTier
    }

    fun applyTier1Request(requestBuilder: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                requestBuilder.set(
                    CaptureRequest.CONTROL_AE_MODE,
                    CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY,
                )
            }
        }
    }

    fun computeSteppedFpsRange(result: TotalCaptureResult?): Range<Int> {
        if (result == null) return currentFpsRange
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 400
        lastSmoothedIso = ((lastSmoothedIso * 3) + iso) / 4

        currentFpsRange = when {
            lastSmoothedIso >= 3200 -> Range(15, 15)
            lastSmoothedIso >= 1600 -> Range(20, 20)
            else -> Range(30, 30)
        }
        return currentFpsRange
    }

    companion object {
        private const val TAG = "LowLightController"
    }
}
