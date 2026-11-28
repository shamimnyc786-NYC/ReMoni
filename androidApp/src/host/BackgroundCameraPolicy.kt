package com.shamim.remotemonitor.host

import android.annotation.SuppressLint
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraDevice
import android.os.Build
import androidx.annotation.RequiresApi

enum class CameraStartRoute {
    ACTIVITY_CAMERAX,
    SERVICE_FGS_CAMERAX,
    DIRECT_CAMERA2_BACKGROUND,
    REJECT,
}

data class CameraStartContext(
    val hasCameraPermission: Boolean,
    val activityStarted: Boolean,
    val previewConsumerAttached: Boolean,
    val serviceStarted: Boolean,
    val serviceHasCameraFgs: Boolean,
    val screenLockedOrBackgrounded: Boolean = !activityStarted,
)

data class CameraStartDecision(
    val route: CameraStartRoute,
    val attachPreview: Boolean,
    val failureReason: String? = null,
)

data class ForegroundServicePromotionResult(
    val activeMask: Int,
    val updatedNotificationViaManager: Boolean,
    val hasCameraFgsCapability: Boolean,
)

/**
 * Request-scoped sequence tracker for overlapping camera start/switch/select/recovery
 * operations so late or superseded callbacks never clear in-flight state or clobber
 * active streaming flags owned by a newer request.
 */
class CameraRequestTracker {
    private var latestToken: Long = 0L
    private var activeInFlightToken: Long = 0L

    @Synchronized
    fun beginRequest(): Long {
        latestToken += 1L
        activeInFlightToken = latestToken
        return latestToken
    }

    @Synchronized
    fun cancelAll() {
        latestToken += 1L
        activeInFlightToken = 0L
    }

    @Synchronized
    fun completeRequest(token: Long): Boolean {
        if (token != latestToken) return false
        if (activeInFlightToken == token) {
            activeInFlightToken = 0L
        }
        return true
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = token == latestToken

    @Synchronized
    fun hasInFlightRequest(): Boolean = activeInFlightToken != 0L
}

/**
 * Pure policy helpers governing background/lock-screen camera start routing,
 * Android 14+ foreground-service type masks, camera error classification, and
 * watchdog recovery gating.
 */
object BackgroundCameraPolicy {
    const val ERROR_CAMERA_PERMISSION_MISSING = "CAMERA permission not granted on host"
    const val ERROR_SERVICE_NOT_ACTIVE =
        "HostMonitorService is not active - start Host service with FOREGROUND_SERVICE_TYPE_CAMERA"

    const val DEFAULT_START_GRACE_MS = 12_000L
    const val DEFAULT_STALL_THRESHOLD_MS = 22_000L
    const val DEFAULT_WATCHDOG_BACKOFF_MS = 30_000L
    const val DEFAULT_MAX_WATCHDOG_BACKOFF_MS = 240_000L
    const val DEFAULT_MAX_WATCHDOG_FAILURES = 5

    fun resolveStartRoute(ctx: CameraStartContext): CameraStartDecision {
        if (!ctx.hasCameraPermission) {
            return CameraStartDecision(
                route = CameraStartRoute.REJECT,
                attachPreview = false,
                failureReason = ERROR_CAMERA_PERMISSION_MISSING,
            )
        }
        if (ctx.activityStarted && !ctx.screenLockedOrBackgrounded) {
            return CameraStartDecision(
                route = CameraStartRoute.ACTIVITY_CAMERAX,
                attachPreview = ctx.previewConsumerAttached,
            )
        }
        if (ctx.serviceStarted && ctx.serviceHasCameraFgs) {
            return CameraStartDecision(
                route = CameraStartRoute.SERVICE_FGS_CAMERAX,
                attachPreview = false,
            )
        }
        if (ctx.serviceStarted) {
            // HostMonitorService is active while locked/backgrounded; attempt direct Camera2 so
            // any real OS/HAL policy blocker is surfaced explicitly instead of a synthetic lock error.
            return CameraStartDecision(
                route = CameraStartRoute.DIRECT_CAMERA2_BACKGROUND,
                attachPreview = false,
            )
        }
        if (ctx.activityStarted) {
            return CameraStartDecision(
                route = CameraStartRoute.ACTIVITY_CAMERAX,
                attachPreview = ctx.previewConsumerAttached,
            )
        }
        return CameraStartDecision(
            route = CameraStartRoute.REJECT,
            attachPreview = false,
            failureReason = ERROR_SERVICE_NOT_ACTIVE,
        )
    }

    // Callers pass sdkInt explicitly (allowing JVM unit tests across API levels); each constant is guarded by sdkInt.
    @SuppressLint("InlinedApi")
    fun computeForegroundServiceMask(
        sdkInt: Int,
        hasCameraPermission: Boolean,
        hasAudioPermission: Boolean,
        withMediaProjection: Boolean,
    ): Int {
        if (sdkInt < Build.VERSION_CODES.Q) return 0
        if (sdkInt < Build.VERSION_CODES.R) {
            return if (withMediaProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        }
        var mask = if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        if (hasCameraPermission) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (hasAudioPermission) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (withMediaProjection) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        return mask
    }

    /**
     * Resolves Android 14+ (API 34+) foreground service type transitions while preserving
     * already-granted capabilities (such as CAMERA / MICROPHONE) when a background upgrade
     * (e.g. adding MEDIA_PROJECTION or another restricted type) fails.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun resolveApi34ForegroundPromotion(
        currentMask: Int,
        desiredMask: Int,
        tryApplyMask: (Int) -> Boolean,
        updateNotificationOnly: () -> Unit,
    ): ForegroundServicePromotionResult {
        val baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        val normalizedCurrent = currentMask or baseType

        if (normalizedCurrent == desiredMask) {
            updateNotificationOnly()
            return ForegroundServicePromotionResult(
                activeMask = normalizedCurrent,
                updatedNotificationViaManager = true,
                hasCameraFgsCapability = (normalizedCurrent and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0,
            )
        }

        if (tryApplyMask(desiredMask)) {
            return ForegroundServicePromotionResult(
                activeMask = desiredMask,
                updatedNotificationViaManager = false,
                hasCameraFgsCapability = (desiredMask and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0,
            )
        }

        // Preserve every currently held type that is still desired (never downgrade to SPECIAL_USE
        // and strip an already-granted CAMERA or MICROPHONE capability when an upgrade fails).
        val preservedMask = (normalizedCurrent and desiredMask) or baseType
        var achievedMask = preservedMask
        var appliedAnyTransition = false

        if ((preservedMask != normalizedCurrent) && (preservedMask != desiredMask)) {
            if (tryApplyMask(preservedMask)) {
                appliedAnyTransition = true
            }
        }

        val missingOptionalTypes = buildList {
            val missing = desiredMask and achievedMask.inv()
            if ((missing and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0) {
                add(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            }
            if ((missing and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0) {
                add(ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            }
            if ((missing and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0) {
                add(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            }
        }

        for (bit in missingOptionalTypes) {
            val candidate = achievedMask or bit
            if (candidate == desiredMask) {
                continue
            }
            if (tryApplyMask(candidate)) {
                achievedMask = candidate
                appliedAnyTransition = true
            }
        }

        if (appliedAnyTransition) {
            return ForegroundServicePromotionResult(
                activeMask = achievedMask,
                updatedNotificationViaManager = false,
                hasCameraFgsCapability = (achievedMask and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0,
            )
        }

        // No startForeground transition succeeded; the OS retains normalizedCurrent.
        // Refresh the notification in place without downgrading FGS capabilities to baseType.
        updateNotificationOnly()
        return ForegroundServicePromotionResult(
            activeMask = normalizedCurrent,
            updatedNotificationViaManager = true,
            hasCameraFgsCapability = (normalizedCurrent and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0,
        )
    }

    fun classifyCameraOpenError(
        cameraLabel: String,
        cameraAccessReason: Int? = null,
        cameraDeviceError: Int? = null,
        throwable: Throwable? = null,
    ): String {
        val label = cameraLabel.ifBlank { "camera" }
        val accessReason = cameraAccessReason ?: (throwable as? CameraAccessException)?.reason
        if (accessReason != null) {
            return when (accessReason) {
                CameraAccessException.CAMERA_IN_USE ->
                    "Camera in use by another app ($label)"

                CameraAccessException.MAX_CAMERAS_IN_USE ->
                    "Maximum concurrent cameras already in use ($label)"

                CameraAccessException.CAMERA_DISABLED ->
                    "Camera disabled by device policy or background restriction ($label)"

                CameraAccessException.CAMERA_DISCONNECTED ->
                    "Camera disconnected during open ($label)"

                CameraAccessException.CAMERA_ERROR ->
                    "Camera hardware/HAL error while opening ($label)"

                else ->
                    "Camera access error ($accessReason) on $label"
            }
        }
        if (cameraDeviceError != null) {
            return when (cameraDeviceError) {
                CameraDevice.StateCallback.ERROR_CAMERA_IN_USE ->
                    "Camera in use by another app ($label)"

                CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE ->
                    "Maximum concurrent cameras already in use ($label)"

                CameraDevice.StateCallback.ERROR_CAMERA_DISABLED ->
                    "Camera disabled by device policy or background restriction ($label)"

                CameraDevice.StateCallback.ERROR_CAMERA_DEVICE ->
                    "Camera device hardware fault ($label)"

                CameraDevice.StateCallback.ERROR_CAMERA_SERVICE ->
                    "Android camera service fatal error ($label)"

                else ->
                    "Camera2 error $cameraDeviceError on $label"
            }
        }
        if (throwable is SecurityException) {
            val detail = throwable.message?.takeIf { it.isNotBlank() }
                ?: "missing CAMERA permission or FOREGROUND_SERVICE_TYPE_CAMERA"
            return "Camera access denied by OS ($label): $detail"
        }
        val detail = throwable?.message?.takeIf { it.isNotBlank() } ?: "unavailable"
        return "Camera open failed ($label): $detail"
    }

    /**
     * Identifies non-retryable OS/policy camera blocks (missing permission, inactive camera FGS,
     * device policy / background restriction, or OS SecurityException) so the Host watchdog halts
     * cleanly instead of spamming futile restart loops.
     */
    @Suppress("UNUSED")
    fun isNonRetryableCameraBlock(
        cameraAccessReason: Int? = null,
        cameraDeviceError: Int? = null,
        throwable: Throwable? = null,
        message: String? = null,
    ): Boolean {
        val accessReason = cameraAccessReason ?: (throwable as? CameraAccessException)?.reason
        if (accessReason == CameraAccessException.CAMERA_DISABLED) return true
        if (cameraDeviceError == CameraDevice.StateCallback.ERROR_CAMERA_DISABLED) return true
        if (throwable is SecurityException) return true
        val text = message.orEmpty()
        if (text.isNotEmpty()) {
            if (text.equals(ERROR_CAMERA_PERMISSION_MISSING, ignoreCase = true)) return true
            if (text.equals(ERROR_SERVICE_NOT_ACTIVE, ignoreCase = true)) return true
            if (text.contains("CAMERA permission not granted", ignoreCase = true)) return true
            if (text.contains("disabled by device policy", ignoreCase = true)) return true
            if (text.contains("access denied by OS", ignoreCase = true)) return true
            if (text.contains("FOREGROUND_SERVICE_TYPE_CAMERA", ignoreCase = true) &&
                (text.contains("not active", ignoreCase = true) || text.contains(
                    "denied",
                    ignoreCase = true,
                ))
            ) {
                return true
            }
        }
        return false
    }

    fun shouldTriggerCameraWatchdogRecovery(
        desiredCameraStreaming: Boolean,
        hasCameraPermission: Boolean,
        cameraStartInFlight: Boolean,
        isStreaming: Boolean,
        lastStartElapsedMs: Long,
        lastFrameElapsedMs: Long,
        nowElapsedMs: Long,
        lastRecoveryElapsedMs: Long,
        consecutiveFailures: Int,
        startGraceMs: Long = DEFAULT_START_GRACE_MS,
        stallThresholdMs: Long = DEFAULT_STALL_THRESHOLD_MS,
        baseBackoffMs: Long = DEFAULT_WATCHDOG_BACKOFF_MS,
        maxBackoffMs: Long = DEFAULT_MAX_WATCHDOG_BACKOFF_MS,
        maxConsecutiveFailures: Int = DEFAULT_MAX_WATCHDOG_FAILURES,
        cameraBlocked: Boolean = false,
    ): Boolean {
        if (!desiredCameraStreaming || !hasCameraPermission) return false
        if (cameraBlocked) return false
        if (cameraStartInFlight) return false
        if (consecutiveFailures >= maxConsecutiveFailures) return false

        // Respect startup grace window after intentional foreground/background camera start.
        if (lastStartElapsedMs > 0L && (nowElapsedMs - lastStartElapsedMs) < startGraceMs) {
            return false
        }

        val frameFromCurrentSession =
            lastFrameElapsedMs > 0L && lastFrameElapsedMs >= lastStartElapsedMs
        val stalled = isStreaming && (
                (frameFromCurrentSession && (nowElapsedMs - lastFrameElapsedMs) > stallThresholdMs) ||
                        (!frameFromCurrentSession && lastStartElapsedMs > 0L && (nowElapsedMs - lastStartElapsedMs) > stallThresholdMs)
                )

        if (isStreaming && !stalled) return false

        val backoffMs = (baseBackoffMs shl consecutiveFailures.coerceIn(0, 3))
            .coerceAtMost(maxBackoffMs)
        return !(lastRecoveryElapsedMs > 0L && (nowElapsedMs - lastRecoveryElapsedMs) < backoffMs)
    }
}
