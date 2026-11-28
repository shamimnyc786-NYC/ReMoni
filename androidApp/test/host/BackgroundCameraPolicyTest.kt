package com.shamim.remotemonitor.host

import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraDevice
import com.shamim.remotemonitor.network.FrameSocket
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CommandAction
import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackgroundCameraPolicyTest {

    @Test
    fun startCameraSucceedsViaServiceFgsWhenScreenLockedOrActivityBackgrounded() {
        val decision = BackgroundCameraPolicy.resolveStartRoute(
            CameraStartContext(
                hasCameraPermission = true,
                activityStarted = false,
                previewConsumerAttached = false,
                serviceStarted = true,
                serviceHasCameraFgs = true,
                screenLockedOrBackgrounded = true,
            ),
        )

        assertEquals(CameraStartRoute.SERVICE_FGS_CAMERAX, decision.route)
        assertFalse(decision.attachPreview)
        assertNull(decision.failureReason)
    }

    @Test
    fun startCameraPrefersServiceFgsWhenScreenOffOverStartedActivity() {
        val decision = BackgroundCameraPolicy.resolveStartRoute(
            CameraStartContext(
                hasCameraPermission = true,
                activityStarted = true,
                previewConsumerAttached = true,
                serviceStarted = true,
                serviceHasCameraFgs = true,
                screenLockedOrBackgrounded = true,
            ),
        )

        assertEquals(CameraStartRoute.SERVICE_FGS_CAMERAX, decision.route)
        assertFalse(decision.attachPreview)
        assertNull(decision.failureReason)
    }

    @Test
    fun startCameraFallsBackToDirectCamera2WhenServiceActiveWithoutFgsFlag() {
        val decision = BackgroundCameraPolicy.resolveStartRoute(
            CameraStartContext(
                hasCameraPermission = true,
                activityStarted = false,
                previewConsumerAttached = false,
                serviceStarted = true,
                serviceHasCameraFgs = false,
                screenLockedOrBackgrounded = true,
            ),
        )

        assertEquals(CameraStartRoute.DIRECT_CAMERA2_BACKGROUND, decision.route)
        assertFalse(decision.attachPreview)
        assertNull(decision.failureReason)
    }

    @Test
    fun missingCameraPermissionReturnsPermissionErrorEvenWhenLocked() {
        val decision = BackgroundCameraPolicy.resolveStartRoute(
            CameraStartContext(
                hasCameraPermission = false,
                activityStarted = false,
                previewConsumerAttached = false,
                serviceStarted = true,
                serviceHasCameraFgs = true,
                screenLockedOrBackgrounded = true,
            ),
        )

        assertEquals(CameraStartRoute.REJECT, decision.route)
        assertEquals(BackgroundCameraPolicy.ERROR_CAMERA_PERMISSION_MISSING, decision.failureReason)
        assertFalse(decision.failureReason!!.contains("locked or backgrounded", ignoreCase = true))
    }

    @Test
    fun noActivityAndNoServiceReturnsExplicitServiceNotActiveError() {
        val decision = BackgroundCameraPolicy.resolveStartRoute(
            CameraStartContext(
                hasCameraPermission = true,
                activityStarted = false,
                previewConsumerAttached = false,
                serviceStarted = false,
                serviceHasCameraFgs = false,
                screenLockedOrBackgrounded = true,
            ),
        )

        assertEquals(CameraStartRoute.REJECT, decision.route)
        assertEquals(BackgroundCameraPolicy.ERROR_SERVICE_NOT_ACTIVE, decision.failureReason)
        assertFalse(decision.failureReason!!.contains("locked or backgrounded", ignoreCase = true))
    }

    @Test
    fun cameraOpenExceptionsReturnExplicitDiagnosticErrors() {
        val inUse = BackgroundCameraPolicy.classifyCameraOpenError(
            cameraLabel = "ID 0 · Rear Wide",
            cameraAccessReason = CameraAccessException.CAMERA_IN_USE,
        )
        assertTrue(inUse.contains("another app", ignoreCase = true))
        assertFalse(inUse.contains("locked or backgrounded", ignoreCase = true))

        val disabled = BackgroundCameraPolicy.classifyCameraOpenError(
            cameraLabel = "ID 0 · Rear Wide",
            cameraAccessReason = CameraAccessException.CAMERA_DISABLED,
        )
        assertTrue(disabled.contains("disabled", ignoreCase = true))

        val halError = BackgroundCameraPolicy.classifyCameraOpenError(
            cameraLabel = "ID 0 · Rear Wide",
            cameraDeviceError = CameraDevice.StateCallback.ERROR_CAMERA_DEVICE,
        )
        assertTrue(halError.contains("hardware", ignoreCase = true))

        val secError = BackgroundCameraPolicy.classifyCameraOpenError(
            cameraLabel = "ID 0 · Rear Wide",
            throwable = SecurityException("Lacks FOREGROUND_SERVICE_TYPE_CAMERA"),
        )
        assertTrue(secError.contains("denied by OS", ignoreCase = true))
        assertTrue(secError.contains("FOREGROUND_SERVICE_TYPE_CAMERA"))

        val genericError = BackgroundCameraPolicy.classifyCameraOpenError(
            cameraLabel = "ID 0 · Rear Wide",
            throwable = IllegalStateException("HAL session busy"),
        )
        assertTrue(genericError.contains("HAL session busy"))
    }

    @Test
    fun foregroundServiceMaskIncludesCameraOnApi34PlusAndNeverUsesDataSync() {
        val api34Mask = BackgroundCameraPolicy.computeForegroundServiceMask(
            sdkInt = 34,
            hasCameraPermission = true,
            hasAudioPermission = true,
            withMediaProjection = false,
        )
        assertTrue((api34Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) != 0)
        assertTrue((api34Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0)
        assertTrue((api34Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0)
        assertEquals(0, api34Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        assertEquals(0, api34Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        val api37CameraOnly = BackgroundCameraPolicy.computeForegroundServiceMask(
            sdkInt = 37,
            hasCameraPermission = true,
            hasAudioPermission = false,
            withMediaProjection = false,
        )
        assertTrue((api37CameraOnly and ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) != 0)
        assertTrue((api37CameraOnly and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0)
        assertEquals(0, api37CameraOnly and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        assertEquals(0, api37CameraOnly and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        val api30Mask = BackgroundCameraPolicy.computeForegroundServiceMask(
            sdkInt = 30,
            hasCameraPermission = true,
            hasAudioPermission = false,
            withMediaProjection = true,
        )
        assertTrue((api30Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0)
        assertTrue((api30Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0)
        assertEquals(0, api30Mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    @Test
    fun watchdogSkipsRecoveryDuringStartInFlightGraceWindowAndStalePriorSessionFrames() {
        // 1) In-flight Start Camera must never be clobbered by watchdog
        assertFalse(
            BackgroundCameraPolicy.shouldTriggerCameraWatchdogRecovery(
                desiredCameraStreaming = true,
                hasCameraPermission = true,
                cameraStartInFlight = true,
                isStreaming = false,
                lastStartElapsedMs = 100_000L,
                lastFrameElapsedMs = 0L,
                nowElapsedMs = 101_000L,
                lastRecoveryElapsedMs = 0L,
                consecutiveFailures = 0,
            ),
        )

        // 2) Intentional background start within startup grace window must not trigger recovery
        assertFalse(
            BackgroundCameraPolicy.shouldTriggerCameraWatchdogRecovery(
                desiredCameraStreaming = true,
                hasCameraPermission = true,
                cameraStartInFlight = false,
                isStreaming = true,
                lastStartElapsedMs = 100_000L,
                lastFrameElapsedMs = 20_000L, // stale timestamp from prior stopped session
                nowElapsedMs = 105_000L,
                lastRecoveryElapsedMs = 0L,
                consecutiveFailures = 0,
            ),
        )

        // 3) Healthy streaming in background/locked mode must not trigger recovery
        assertFalse(
            BackgroundCameraPolicy.shouldTriggerCameraWatchdogRecovery(
                desiredCameraStreaming = true,
                hasCameraPermission = true,
                cameraStartInFlight = false,
                isStreaming = true,
                lastStartElapsedMs = 100_000L,
                lastFrameElapsedMs = 135_000L,
                nowElapsedMs = 137_000L,
                lastRecoveryElapsedMs = 100_000L,
                consecutiveFailures = 0,
            ),
        )

        // 4) Genuine post-start stall past threshold + backoff DOES trigger recovery
        assertTrue(
            BackgroundCameraPolicy.shouldTriggerCameraWatchdogRecovery(
                desiredCameraStreaming = true,
                hasCameraPermission = true,
                cameraStartInFlight = false,
                isStreaming = true,
                lastStartElapsedMs = 100_000L,
                lastFrameElapsedMs = 105_000L,
                nowElapsedMs = 135_000L,
                lastRecoveryElapsedMs = 100_000L,
                consecutiveFailures = 0,
            ),
        )

        // 5) Circuit breaker halts recovery once maxConsecutiveFailures is reached
        assertFalse(
            BackgroundCameraPolicy.shouldTriggerCameraWatchdogRecovery(
                desiredCameraStreaming = true,
                hasCameraPermission = true,
                cameraStartInFlight = false,
                isStreaming = false,
                lastStartElapsedMs = 100_000L,
                lastFrameElapsedMs = 0L,
                nowElapsedMs = 500_000L,
                lastRecoveryElapsedMs = 100_000L,
                consecutiveFailures = BackgroundCameraPolicy.DEFAULT_MAX_WATCHDOG_FAILURES,
            ),
        )
    }

    @Test
    fun startCameraRemoteCommandReturnsPositiveAckWhenLockedWithCameraFgs() {
        val startedLatch = CountDownLatch(1)
        val boundPort = AtomicInteger(-1)

        val server = HostServer(
            onClientConnected = {},
            onClientDisconnected = {},
            onCommandReceived = { cmd ->
                val decision = BackgroundCameraPolicy.resolveStartRoute(
                    CameraStartContext(
                        hasCameraPermission = cmd.message != "NO_PERM",
                        activityStarted = false,
                        previewConsumerAttached = false,
                        serviceStarted = true,
                        serviceHasCameraFgs = true,
                        screenLockedOrBackgrounded = true,
                    ),
                )
                val (ok, detail) = if (decision.route == CameraStartRoute.SERVICE_FGS_CAMERAX) {
                    true to "Camera started: ID 0 · Rear Wide (Med, Auto, background)"
                } else {
                    false to (decision.failureReason ?: "Camera start failed")
                }
                WireMessage.CommandAck(
                    commandId = cmd.id,
                    action = cmd.action,
                    success = ok,
                    detail = detail,
                    timestampMs = 1_795_501_000_000L,
                )
            },
            onInitialSnapshot = {
                WireMessage.TelemetrySnapshot(
                    deviceName = "SM-A566B",
                    manufacturer = "Samsung",
                    model = "SM-A566B",
                    androidVersion = "16",
                    sdkInt = 36,
                    batteryPercent = 100,
                    isCharging = true,
                    batteryTempC = 32.0f,
                    ramUsedMb = 4000L,
                    ramTotalMb = 8192L,
                    storageUsedGb = 40.0f,
                    storageTotalGb = 128.0f,
                    networkType = "Wi-Fi (VPN)",
                    ipAddress = "100.80.120.118",
                    cameraStreaming = false,
                    cameraLens = CameraLens.BACK,
                    screenStreaming = false,
                    flashlightOn = false,
                    timestampMs = 1_795_501_000_000L,
                    streamQuality = StreamQuality.MEDIUM,
                    uptimeMinutes = 60L,
                    screenOn = false,
                )
            },
        )

        try {
            server.start(
                preferredPort = 0,
                onStarted = { port ->
                    boundPort.set(port)
                    startedLatch.countDown()
                },
                onError = { startedLatch.countDown() },
            )
            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))
            val port = boundPort.get()
            assertTrue(port > 0)

            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                // Drain initial telemetry snapshot (screenOn = false)
                val snapFrame = assertNotNull(FrameSocket.readFrame(input))
                val snap =
                    assertIs<WireMessage.TelemetrySnapshot>(WireCodec.decodeMessage(snapFrame.payload))
                assertFalse(snap.screenOn)

                // 1) Start Camera while locked with CAMERA perm + CAMERA FGS -> positive ACK
                val startCmd = WireMessage.RemoteCommand(
                    id = "cam-locked-1",
                    action = CommandAction.START_CAMERA,
                )
                FrameSocket.writeFrame(output, FrameType.MESSAGE, WireCodec.encodeMessage(startCmd))
                val ackFrame = assertNotNull(FrameSocket.readFrame(input))
                val ack =
                    assertIs<WireMessage.CommandAck>(WireCodec.decodeMessage(ackFrame.payload))
                assertEquals("cam-locked-1", ack.commandId)
                assertEquals(CommandAction.START_CAMERA, ack.action)
                assertTrue(
                    ack.success,
                    "Expected locked Start Camera to succeed, got: ${ack.detail}",
                )
                assertTrue(ack.detail.startsWith("Camera started"))
                assertFalse(ack.detail.contains("locked or backgrounded", ignoreCase = true))

                // 2) Missing CAMERA permission -> explicit permission failure (not locked-screen error)
                val noPermCmd = WireMessage.RemoteCommand(
                    id = "cam-noperm-2",
                    action = CommandAction.START_CAMERA,
                    message = "NO_PERM",
                )
                FrameSocket.writeFrame(
                    output,
                    FrameType.MESSAGE,
                    WireCodec.encodeMessage(noPermCmd),
                )
                val failFrame = assertNotNull(FrameSocket.readFrame(input))
                val failAck =
                    assertIs<WireMessage.CommandAck>(WireCodec.decodeMessage(failFrame.payload))
                assertFalse(failAck.success)
                assertEquals(BackgroundCameraPolicy.ERROR_CAMERA_PERMISSION_MISSING, failAck.detail)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun cameraRequestTrackerIgnoresSupersededAndCanceledCallbacks() {
        val tracker = CameraRequestTracker()
        assertFalse(tracker.hasInFlightRequest())

        // Overlapping request #2 supersedes request #1
        val req1 = tracker.beginRequest()
        assertTrue(tracker.hasInFlightRequest())
        assertTrue(tracker.isCurrent(req1))

        val req2 = tracker.beginRequest()
        assertTrue(tracker.hasInFlightRequest())
        assertFalse(tracker.isCurrent(req1))
        assertTrue(tracker.isCurrent(req2))

        // Superseded callback for req1 must NOT clear in-flight state or be treated as active
        assertFalse(tracker.completeRequest(req1))
        assertTrue(tracker.hasInFlightRequest())
        assertTrue(tracker.isCurrent(req2))

        // Completing req2 clears in-flight state cleanly; repeated completion in finally is idempotent
        assertTrue(tracker.completeRequest(req2))
        assertFalse(tracker.hasInFlightRequest())
        assertTrue(tracker.completeRequest(req2))

        // Explicit stop/cancel invalidates in-flight request so late callbacks cannot resurrect state
        val req3 = tracker.beginRequest()
        assertTrue(tracker.hasInFlightRequest())
        tracker.cancelAll()
        assertFalse(tracker.hasInFlightRequest())
        assertFalse(tracker.isCurrent(req3))
        assertFalse(tracker.completeRequest(req3))
    }

    @Test
    fun api34ForegroundPromotionPreservesGrantedCameraWhenBackgroundUpgradeFails() {
        val specialUse = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        val camera = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        val microphone = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val projection = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION

        // 1) Already promoted with SPECIAL_USE | CAMERA; background MEDIA_PROJECTION upgrade fails.
        // Must NOT downgrade to SPECIAL_USE or strip CAMERA.
        val attemptedMasks = mutableListOf<Int>()
        var notificationOnlyCalls = 0
        val res1 = BackgroundCameraPolicy.resolveApi34ForegroundPromotion(
            currentMask = specialUse or camera,
            desiredMask = specialUse or camera or projection,
            tryApplyMask = { mask ->
                attemptedMasks += mask
                false
            },
            updateNotificationOnly = { notificationOnlyCalls += 1 },
        )
        assertEquals(specialUse or camera, res1.activeMask)
        assertTrue(res1.hasCameraFgsCapability)
        assertTrue(res1.updatedNotificationViaManager)
        assertEquals(1, notificationOnlyCalls)
        assertFalse(attemptedMasks.contains(specialUse), "Must never downgrade to bare SPECIAL_USE")

        // 2) Already promoted with SPECIAL_USE | CAMERA; adding MICROPHONE + MEDIA_PROJECTION where
        // MEDIA_PROJECTION fails but MICROPHONE succeeds -> achieves SPECIAL_USE | CAMERA | MICROPHONE.
        val attempted2 = mutableListOf<Int>()
        val res2 = BackgroundCameraPolicy.resolveApi34ForegroundPromotion(
            currentMask = specialUse or camera,
            desiredMask = specialUse or camera or microphone or projection,
            tryApplyMask = { mask ->
                attempted2 += mask
                (mask and projection) == 0
            },
            updateNotificationOnly = {},
        )
        assertEquals(specialUse or camera or microphone, res2.activeMask)
        assertTrue(res2.hasCameraFgsCapability)
        assertFalse(res2.updatedNotificationViaManager)
        assertFalse(attempted2.contains(specialUse))

        // 3) Stopping MEDIA_PROJECTION while simultaneously failing to add MICROPHONE still drops
        // MEDIA_PROJECTION to preserved SPECIAL_USE | CAMERA without losing CAMERA.
        val res3 = BackgroundCameraPolicy.resolveApi34ForegroundPromotion(
            currentMask = specialUse or camera or projection,
            desiredMask = specialUse or camera or microphone,
            tryApplyMask = { mask -> (mask and microphone) == 0 },
            updateNotificationOnly = {},
        )
        assertEquals(specialUse or camera, res3.activeMask)
        assertTrue(res3.hasCameraFgsCapability)
        assertFalse(res3.updatedNotificationViaManager)

        // 4) Fresh start (SPECIAL_USE) where CAMERA fails from background but MICROPHONE succeeds.
        val res4 = BackgroundCameraPolicy.resolveApi34ForegroundPromotion(
            currentMask = specialUse,
            desiredMask = specialUse or camera or microphone,
            tryApplyMask = { mask -> (mask and camera) == 0 },
            updateNotificationOnly = {},
        )
        assertEquals(specialUse or microphone, res4.activeMask)
        assertFalse(res4.hasCameraFgsCapability)
    }
}
