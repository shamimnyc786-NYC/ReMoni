package com.shamim.remotemonitor.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WireCodecTest {
    @Test
    fun telemetrySnapshotRoundTripsWithAllFields() {
        val cameras = listOf(
            CameraSourceInfo(
                key = "camera:2",
                label = "ID 2 · Rear Ultra-Wide 13mm",
                isBack = true,
                equivalentMm = 13f,
                minZoom = 1f,
                maxZoom = 1f,
            ),
            CameraSourceInfo(
                key = "camera:0",
                label = "ID 0 · Rear Wide 24mm (0.5x)",
                isBack = true,
                equivalentMm = 24f,
                minZoom = 0.5f,
                maxZoom = 10f,
            ),
        )
        val encodedCameras = CameraSourceInfo.encodeList(cameras)
        assertEquals(cameras, CameraSourceInfo.decodeList(encodedCameras))

        val motionSummary = MotionSceneSummary(
            activitySummary = "Face (looking) moving left->right",
            lightingCondition = "Low Light",
            sceneBrightnessPercent = 28,
            illuminationShift = 1.4f,
            direction = "left->right",
            speed = "moderate",
            activeZone = "center",
            activeTrackCount = 2,
            boutDurationSec = 3.4f,
            peakScore = 18.6f,
            zoneHeat = listOf(0, 5, 10, 12, 68, 42, 0, 8, 4),
            sceneLabels = listOf("Person 93%", "Desk 78%"),
            newSceneLabels = listOf("Person"),
            regions = listOf(
                TrackedRegion(
                    id = 1,
                    kind = "face",
                    label = "Face (looking)",
                    confidence = 0.94f,
                    left = 0.30f,
                    top = 0.20f,
                    right = 0.55f,
                    bottom = 0.60f,
                    vx = 0.18f,
                    vy = -0.02f,
                    areaPercent = 10.0f,
                    dwellSec = 2.5f,
                    speedLabel = "moderate",
                    directionLabel = "left->right",
                ),
            ),
        )
        val encodedSummary = motionSummary.encode()
        assertEquals(motionSummary, MotionSceneSummary.decode(encodedSummary))

        val original = WireMessage.TelemetrySnapshot(
            deviceName = "Pixel 9 Pro",
            manufacturer = "Google",
            model = "Pixel 9 Pro",
            androidVersion = "16",
            sdkInt = 36,
            batteryPercent = 82,
            isCharging = true,
            batteryTempC = 31.5f,
            ramUsedMb = 4100L,
            ramTotalMb = 12000L,
            storageUsedGb = 45.2f,
            storageTotalGb = 128.0f,
            networkType = "Wi-Fi (VPN)",
            ipAddress = "192.168.1.42",
            cameraStreaming = true,
            cameraLens = CameraLens.ULTRA_WIDE,
            screenStreaming = false,
            flashlightOn = true,
            timestampMs = 1_750_000_000_000L,
            streamQuality = StreamQuality.HIGH,
            uptimeMinutes = 1495L,
            screenOn = false,
            allAddresses = "192.168.1.42, 100.80.120.118",
            activeCameraKey = "camera:2",
            activeCameraLabel = "ID 2 · Rear Ultra-Wide 13mm",
            cameraZoomRatio = 0.5f,
            availableCamerasEncoded = encodedCameras,
            cameraBrightnessMode = CameraBrightnessMode.NIGHT,
            sceneBrightnessPercent = 28,
            motionSensitivity = 75,
            motionSummaryEncoded = encodedSummary,
        )

        val decoded = WireCodec.decodeMessage(WireCodec.encodeMessage(original))
        assertEquals(original, decoded)
    }

    @Test
    fun remoteCommandRoundTripsAllActions() {
        CommandAction.entries.forEach { action ->
            val original = WireMessage.RemoteCommand(
                id = "cmd-${action.ordinal}",
                action = action,
                message = "Payload for ${action.name}",
            )
            val decoded = WireCodec.decodeMessage(WireCodec.encodeMessage(original))
            assertEquals(original, decoded)
        }
    }

    @Test
    fun commandAckRoundTrips() {
        val original = WireMessage.CommandAck(
            commandId = "ack-99",
            action = CommandAction.SPEAK_TEXT,
            success = true,
            detail = "Spoke text aloud",
            timestampMs = 1_750_000_001_000L,
        )

        val decoded = WireCodec.decodeMessage(WireCodec.encodeMessage(original))
        assertEquals(original, decoded)
    }

    @Test
    fun hostStatusEventRoundTrips() {
        val original = WireMessage.HostStatusEvent(
            message = "Camera switched to Front",
            timestampMs = 1_750_000_002_000L,
        )

        val decoded = WireCodec.decodeMessage(WireCodec.encodeMessage(original))
        assertEquals(original, decoded)
    }

    @Test
    fun streamQualityAndBrightnessParsingFallBackCleanly() {
        assertEquals(StreamQuality.LOW, StreamQuality.fromNameOrDefault("low"))
        assertEquals(StreamQuality.HIGH, StreamQuality.fromNameOrDefault("HIGH"))
        assertEquals(StreamQuality.MEDIUM, StreamQuality.fromNameOrDefault("unknown"))

        assertEquals(CameraBrightnessMode.NORMAL, CameraBrightnessMode.fromNameOrDefault("normal"))
        assertEquals(CameraBrightnessMode.BRIGHT, CameraBrightnessMode.fromNameOrDefault("BRIGHT"))
        assertEquals(CameraBrightnessMode.NIGHT, CameraBrightnessMode.fromNameOrDefault("night"))
        assertEquals(CameraBrightnessMode.AUTO, CameraBrightnessMode.fromNameOrDefault("unknown"))
    }

    @Test
    fun frameTypeCodesResolveCorrectly() {
        assertEquals(FrameType.MESSAGE, FrameType.fromCode(1))
        assertEquals(FrameType.CAMERA_JPEG, FrameType.fromCode(2))
        assertEquals(FrameType.SCREEN_JPEG, FrameType.fromCode(3))
        assertEquals(FrameType.HEARTBEAT, FrameType.fromCode(4))
        assertEquals(FrameType.AUDIO_PCM, FrameType.fromCode(5))
        assertEquals(FrameType.FORENSIC_CHUNK, FrameType.fromCode(6))
        assertEquals(FrameType.CAMERA_H264, FrameType.fromCode(7))
        assertNull(FrameType.fromCode(99))
    }

    @Test
    fun h264AccessUnitAndVideoCodecProtocolRoundTrip() {
        val csdPayload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0x00, 0x1E)
        val idrUnit = H264AccessUnit(
            width = 640,
            height = 480,
            flags = H264AccessUnit.FLAG_KEY_FRAME,
            ptsUs = 123_456_789L,
            data = csdPayload,
        )
        val encoded = WireCodec.encodeH264AccessUnit(idrUnit)
        val decoded = WireCodec.decodeH264AccessUnit(encoded)
        assertEquals(idrUnit, decoded)
        assertEquals(expected = true, actual = decoded?.isKeyFrame)
        assertEquals(expected = false, actual = decoded?.isCodecConfig)

        // Truncated/invalid H264 access unit must return null
        assertNull(WireCodec.decodeH264AccessUnit(byteArrayOf(0, 1, 2)))

        // TelemetrySnapshot carries videoCodecMode
        val tel = WireMessage.TelemetrySnapshot(
            deviceName = "Galaxy A56",
            manufacturer = "Samsung",
            model = "SM-A566E",
            androidVersion = "16",
            sdkInt = 36,
            batteryPercent = 84,
            isCharging = true,
            batteryTempC = 32.5f,
            ramUsedMb = 3200L,
            ramTotalMb = 8192L,
            storageUsedGb = 42.0f,
            storageTotalGb = 256.0f,
            networkType = "Wi-Fi",
            ipAddress = "100.80.120.118",
            cameraStreaming = true,
            cameraLens = CameraLens.BACK,
            screenStreaming = false,
            flashlightOn = false,
            timestampMs = 1_750_000_000_000L,
            streamQuality = StreamQuality.MEDIUM,
            videoCodecMode = VideoCodecMode.H264,
        )
        assertEquals(tel, WireCodec.decodeMessage(WireCodec.encodeMessage(tel)))

        // SET_VIDEO_CODEC command round-trips
        val cmd = WireMessage.RemoteCommand(
            id = "codec-1",
            action = CommandAction.SET_VIDEO_CODEC,
            message = VideoCodecMode.JPEG.name,
        )
        assertEquals(cmd, WireCodec.decodeMessage(WireCodec.encodeMessage(cmd)))
    }

    @Test
    fun cameraLensCyclesBackUltraWideFront() {
        assertEquals(CameraLens.ULTRA_WIDE, CameraLens.BACK.toggled())
        assertEquals(CameraLens.FRONT, CameraLens.ULTRA_WIDE.toggled())
        assertEquals(CameraLens.BACK, CameraLens.FRONT.toggled())
    }

    @Test
    fun authHandshakeMessagesRoundTrip() {
        val challenge = WireMessage.AuthChallenge(
            nonce = "0123456789abcdef0123456789abcdef",
        )
        assertEquals(challenge, WireCodec.decodeMessage(WireCodec.encodeMessage(challenge)))

        val response = WireMessage.AuthResponse(
            hmacHex = "a3f5c01234567890deadbeef",
        )
        assertEquals(response, WireCodec.decodeMessage(WireCodec.encodeMessage(response)))

        val accepted = WireMessage.AuthResult(
            authenticated = true,
            detail = "Authenticated",
        )
        assertEquals(accepted, WireCodec.decodeMessage(WireCodec.encodeMessage(accepted)))

        val rejected = WireMessage.AuthResult(
            authenticated = false,
            detail = "Invalid pairing PIN",
        )
        assertEquals(rejected, WireCodec.decodeMessage(WireCodec.encodeMessage(rejected)))
    }

    @Test
    fun hostHealthTelemetryRoundTripsAndSanitizesNaNAndSpecialChars() {
        val full = WireMessage.HostHealthTelemetry(
            deviceModel = "SM-A566B \"Test\"\\Unit",
            batteryPercent = 87,
            isCharging = true,
            chargeSource = "USB",
            batteryTempC = 32.4f,
            thermalStatus = "LIGHT",
            thermalHeadroom = 0.42f,
            hostServiceUptimeSec = 3665L,
            deviceBootUptimeSec = 123456L,
            motionState = "ACTIVE",
            accelPeakG = 0.37f,
            proximityNear = false,
            proximityCm = 5.0f,
            timestampMs = 1_750_000_009_000L,
        )
        val decodedFull = WireCodec.decodeMessage(WireCodec.encodeMessage(full))
        assertEquals(full, decodedFull)

        // Android PowerManager.getThermalHeadroom() returns Float.NaN when rate-limited.
        // Encoding must omit non-finite floats so trailing fields (uptime, motion, proximity) survive intact.
        val withNaN = full.copy(
            thermalHeadroom = Float.NaN,
            batteryTempC = Float.POSITIVE_INFINITY,
        )
        val decodedNaN = WireCodec.decodeMessage(WireCodec.encodeMessage(withNaN)) as WireMessage.HostHealthTelemetry
        assertNull(decodedNaN.thermalHeadroom)
        assertNull(decodedNaN.batteryTempC)
        assertEquals("SM-A566B \"Test\"\\Unit", decodedNaN.deviceModel)
        assertEquals(87, decodedNaN.batteryPercent)
        assertEquals("LIGHT", decodedNaN.thermalStatus)
        assertEquals(3665L, decodedNaN.hostServiceUptimeSec)
        assertEquals(123456L, decodedNaN.deviceBootUptimeSec)
        assertEquals("ACTIVE", decodedNaN.motionState)
        assertEquals(0.37f, decodedNaN.accelPeakG)
        assertEquals(expected = false, actual = decodedNaN.proximityNear)
        assertEquals(5.0f, decodedNaN.proximityCm)
        assertEquals(1_750_000_009_000L, decodedNaN.timestampMs)
    }

    @Test
    fun hevcFlagRoundTripsInH264AccessUnit() {
        val hevcCsd = H264AccessUnit(
            width = 1280,
            height = 720,
            flags = H264AccessUnit.FLAG_CODEC_CONFIG or H264AccessUnit.FLAG_CODEC_HEVC,
            ptsUs = 0L,
            data = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x40, 0x01),
        )
        val decoded = WireCodec.decodeH264AccessUnit(WireCodec.encodeH264AccessUnit(hevcCsd))
        assertEquals(hevcCsd, decoded)
        assertEquals(true, decoded?.isCodecConfig)
        assertEquals(true, decoded?.isHevc)
        assertEquals(false, decoded?.isKeyFrame)
    }

    @Test
    fun hudControlMessagesRoundTrip() {
        val messages = listOf(
            WireMessage.TeachHudObject(42, "Mug", "cup", listOf("blue", "ceramic")),
            WireMessage.ForgetHudObject(42, "Mug"),
            WireMessage.UpdateVisionProxyConfig("http://tailnet:3001/v1", "vision-model", false),
        )
        messages.forEach { expected ->
            assertEquals(expected, WireCodec.decodeMessage(WireCodec.encodeMessage(expected)))
        }
    }

    @Test
    fun trackedRegionSourceAndAttributesRoundTrip() {
        val summary = MotionSceneSummary(
            regions = listOf(
                TrackedRegion(
                    id = 7, kind = "object", label = "Mug", confidence = 1f,
                    left = .1f, top = .2f, right = .4f, bottom = .6f,
                    labelSource = "USER_TAUGHT", attributes = listOf("blue", "ceramic"),
                ),
            ),
        )
        val decoded = MotionSceneSummary.decode(summary.encode())
        assertEquals("USER_TAUGHT", decoded?.regions?.single()?.labelSource)
        assertEquals(listOf("blue", "ceramic"), decoded?.regions?.single()?.attributes)
    }

    @Test
    fun decodeTruncatedReturnsNull() {
        assertNull(WireCodec.decodeMessage(byteArrayOf()))
        assertNull(WireCodec.decodeMessage(byteArrayOf(99)))
    }
}
