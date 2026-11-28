package com.shamim.remotemonitor.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PresenceFusionAndLinkTrackerTest {

    @Test
    fun presenceFusionSuppressesDeviceBumpLightingShiftCurtainSwayAndTvAudio() {
        val engine = PresenceFusionEngine()

        // 1. Device bump / desk vibration -> suppresses pixel-diff visual motion
        val bump = engine.evaluate(
            visual = VisualMotionObservation(
                motionDetected = true,
                motionScore = 32f,
                changedZoneCount = 4,
                activeZonesBitmask = 0b000_111_100,
                timestampMs = 1_000L,
            ),
            imuOverride = ImuObservation(
                linearAccelMps2 = 2.4f,
                accelVariance = 1.1f,
                isDeviceMoving = true,
                timestampMs = 1_000L,
            ),
        )
        assertFalse(bump.presenceConfirmed)
        assertEquals(FalseAlarmSuppressionReason.DEVICE_BUMP, bump.suppressionReason)

        // 2. Global lighting shift across >= 6 zones with large luma jump -> suppressed
        val lightFlip = engine.evaluate(
            visual = VisualMotionObservation(
                motionDetected = true,
                motionScore = 40f,
                changedZoneCount = 8,
                globalLumaDelta = 24.5f,
                activeZonesBitmask = 0b111_111_110,
                timestampMs = 2_000L,
            ),
            imuOverride = ImuObservation(
                linearAccelMps2 = 0.05f,
                accelVariance = 0.01f,
                isDeviceMoving = false,
                timestampMs = 2_000L,
            ),
        )
        assertFalse(lightFlip.presenceConfirmed)
        assertEquals(FalseAlarmSuppressionReason.LIGHTING_SHIFT, lightFlip.suppressionReason)

        // 3. TV / media audio without visual presence -> suppressed
        val tvOnly = engine.evaluate(
            visual = VisualMotionObservation(motionDetected = false, timestampMs = 3_000L),
            audioOverride = AudioPresenceObservation(
                audioActive = true,
                audioLevelDb = -26f,
                speechActive = true,
                sourceType = AudioSourceType.TV_MEDIA,
                timestampMs = 3_000L,
            ),
        )
        assertFalse(tvOnly.presenceConfirmed)
        assertEquals(FalseAlarmSuppressionReason.TV_MEDIA_ONLY, tvOnly.suppressionReason)

        // 4. Curtain / fan sway: repetitive low/moderate motion stuck in exact same zone for >= 4 frames
        engine.reset()
        var lastSway: PresenceAssessment? = null
        for (i in 0 until 5) {
            lastSway = engine.evaluate(
                visual = VisualMotionObservation(
                    motionDetected = true,
                    motionScore = 15f,
                    changedZoneCount = 1,
                    globalLumaDelta = 0.5f,
                    activeZonesBitmask = 0b000_000_001,
                    timestampMs = 10_000L + i * 500L,
                ),
                imuOverride = ImuObservation(linearAccelMps2 = 0.02f, timestampMs = 10_000L + i * 500L),
            )
        }
        assertFalse(lastSway!!.presenceConfirmed)
        assertEquals(FalseAlarmSuppressionReason.CURTAIN_SWAY, lastSway.suppressionReason)
    }

    @Test
    fun presenceFusionConfirmsMultiModalHumanPresenceAndUrgentAcoustics() {
        val engine = PresenceFusionEngine()

        // Motion + live human speech -> confirmed with high confidence and both modalities
        val corroborated = engine.evaluate(
            visual = VisualMotionObservation(
                motionDetected = true,
                motionScore = 22f,
                changedZoneCount = 3,
                activeZonesBitmask = 0b000_111_000,
                timestampMs = 5_000L,
            ),
            imuOverride = ImuObservation(linearAccelMps2 = 0.04f, timestampMs = 5_000L),
            audioOverride = AudioPresenceObservation(
                audioActive = true,
                speechActive = true,
                sourceType = AudioSourceType.LIVE_PERSON,
                timestampMs = 5_000L,
            ),
        )
        assertTrue(corroborated.presenceConfirmed)
        assertEquals(FalseAlarmSuppressionReason.NONE, corroborated.suppressionReason)
        assertTrue(corroborated.confidence >= 0.85f)
        assertTrue("VISION_MOTION" in corroborated.corroboratedModalities)
        assertTrue("AUDIO_LIVE_SPEECH" in corroborated.corroboratedModalities)
        assertTrue("IMU_STABLE" in corroborated.corroboratedModalities)

        // Direct person/face visual detection + live speech -> near-certain confidence
        val faceAndSpeech = engine.evaluate(
            visual = VisualMotionObservation(
                motionDetected = true,
                motionScore = 18f,
                personOrFaceDetected = true,
                timestampMs = 6_000L,
            ),
            audioOverride = AudioPresenceObservation(
                audioActive = true,
                speechActive = true,
                sourceType = AudioSourceType.LIVE_PERSON,
                timestampMs = 6_000L,
            ),
        )
        assertTrue(faceAndSpeech.presenceConfirmed)
        assertTrue(faceAndSpeech.confidence >= 0.95f)
        assertTrue("VISION_HUMAN" in faceAndSpeech.corroboratedModalities)

        // Urgent off-camera knock confirms activity even without visual motion
        val knockOnly = engine.evaluate(
            visual = VisualMotionObservation(motionDetected = false, timestampMs = 7_000L),
            audioOverride = AudioPresenceObservation(
                audioActive = true,
                edgeAcousticEvent = AcousticEventKind.KNOCK,
                timestampMs = 7_000L,
            ),
        )
        assertTrue(knockOnly.presenceConfirmed)
        assertTrue("AUDIO_EVENT_KNOCK" in knockOnly.corroboratedModalities)
    }

    @Test
    fun linkTransitionTrackerDistinguishesHandoffsFromTrueDisconnects() {
        val tracker = LinkTransitionTracker(handoffGraceMs = 12_000L, recentNetworkChangeWindowMs = 6_000L)

        // 1. Initial connection on Wi-Fi
        tracker.onSocketConnected(TransportKind.WIFI, nowMs = 1_000L)
        assertEquals(LinkState.STABLE, tracker.currentState())

        // 2. Switch to Tailscale Cellular followed 1s later by socket drop -> transient handoff
        tracker.onTransportChanged(TransportKind.TAILSCALE_CELLULAR, nowMs = 5_000L)
        val isHandoff = tracker.onSocketDisconnected(
            reason = "Software caused connection abort",
            nowMs = 6_000L,
            observedTransport = TransportKind.TAILSCALE_CELLULAR,
        )
        assertTrue(isHandoff)
        assertEquals(LinkState.HANDOFF_IN_PROGRESS, tracker.currentState())
        assertEquals(0, tracker.trueDisconnectCount())

        // Grace has not elapsed yet at +5s
        assertFalse(tracker.evaluateGraceTimeout(nowMs = 11_000L))

        // Reconnect before grace expires -> transitions to RECOVERED cleanly
        val recovered = tracker.onSocketConnected(TransportKind.TAILSCALE_CELLULAR, nowMs = 12_000L)
        assertEquals(LinkState.RECOVERED, recovered.state)
        assertEquals(0, tracker.trueDisconnectCount())
        assertTrue(tracker.handoffCount() >= 1)

        // 3. Unfinished handoff escalates to TRUE_DISCONNECT exactly once after grace timeout
        tracker.onTransportChanged(TransportKind.WIFI, nowMs = 20_000L)
        assertTrue(tracker.onSocketDisconnected("Connection reset", nowMs = 21_000L))
        assertFalse(tracker.evaluateGraceTimeout(nowMs = 32_999L))
        assertTrue(tracker.evaluateGraceTimeout(nowMs = 33_000L))
        assertEquals(LinkState.TRUE_DISCONNECT, tracker.currentState())
        assertEquals(1, tracker.trueDisconnectCount())
        // Second call does not re-fire
        assertFalse(tracker.evaluateGraceTimeout(nowMs = 40_000L))

        // 4. Sudden drop on stable Wi-Fi with no transport change -> immediate TRUE_DISCONNECT
        tracker.onSocketConnected(TransportKind.WIFI, nowMs = 50_000L)
        val suddenIsHandoff = tracker.onSocketDisconnected(
            reason = "Read timed out",
            nowMs = 80_000L,
            observedTransport = TransportKind.WIFI,
        )
        assertFalse(suddenIsHandoff)
        assertEquals(LinkState.TRUE_DISCONNECT, tracker.currentState())
        assertEquals(2, tracker.trueDisconnectCount())
    }
}
