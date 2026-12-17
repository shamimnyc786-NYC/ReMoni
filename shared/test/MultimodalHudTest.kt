package com.shamim.remotemonitor.test

import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.MovementState
import com.shamim.remotemonitor.analysis.NonVerbalVocalizationCategory
import com.shamim.remotemonitor.analysis.NonVerbalVocalizationEvent
import com.shamim.remotemonitor.analysis.TemporalMultimodalCorrelator
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MultimodalHudTest {

    @Test
    fun testNonVerbalCategoryParsing() {
        assertEquals(
            NonVerbalVocalizationCategory.LAUGHTER,
            NonVerbalVocalizationCategory.parseFromText("Speaker 1: Hello [laughter] how are you?"),
        )
        assertEquals(
            NonVerbalVocalizationCategory.SIGH,
            NonVerbalVocalizationCategory.parseFromText("that was exhausting [sigh]"),
        )
        assertEquals(
            NonVerbalVocalizationCategory.COUGH,
            NonVerbalVocalizationCategory.parseFromText("excuse me [coughing]"),
        )
        assertEquals(
            NonVerbalVocalizationCategory.CRYING,
            NonVerbalVocalizationCategory.parseFromText("[crying] baby is upset"),
        )
        assertNull(NonVerbalVocalizationCategory.parseFromText("plain transcript with no sound tag"))
    }

    @Test
    fun testTrackedRegionToMultimodalMotionTrackConversion() {
        val region = TrackedRegion(
            id = 42,
            kind = "person",
            label = "Shamim",
            confidence = 0.95f,
            left = 0.1f,
            top = 0.1f,
            right = 0.4f,
            bottom = 0.6f,
            vx = 0.08f,
            vy = 0.02f,
            speedLabel = "Fast",
            directionLabel = "right",
            labelSource = "USER_TAUGHT",
            attributes = listOf("Glasses", "Red Shirt"),
        )
        val summary = MotionSceneSummary(activeZone = "Zone 2 (Center)")

        val correlator = TemporalMultimodalCorrelator()
        val state = correlator.updateMotion(
            summary = summary.copy(regions = listOf(region)),
            nowMs = 1_000_000L,
        )

        assertEquals(1, state.motionTracks.size)
        val track = state.motionTracks[0]
        assertEquals(42, track.trackId)
        assertEquals("Shamim", track.label)
        assertEquals("USER_TAUGHT", track.labelSource)
        assertEquals(MovementState.MOVING, track.movementState)
        assertTrue(track.isHuman)
    }

    @Test
    fun testTemporalCorrelationMovementAndVocalization() {
        val correlator = TemporalMultimodalCorrelator(correlationWindowMs = 3500L)
        val baseMs = 2_000_000L

        val movingRegion = TrackedRegion(
            id = 7,
            kind = "person",
            label = "Shamim",
            confidence = 0.92f,
            left = 0.2f,
            top = 0.2f,
            right = 0.5f,
            bottom = 0.8f,
            vx = 0.05f,
            vy = 0.01f,
            labelSource = "USER_TAUGHT",
        )
        val summary = MotionSceneSummary(activeZone = "Zone 2", regions = listOf(movingRegion))

        // 1. Update motion at T0
        correlator.updateMotion(summary, nowMs = baseMs)

        // 2. Add non-verbal vocalization event [laughter] at T0 + 500ms
        val vocalEvent = NonVerbalVocalizationEvent(
            id = "voc_1",
            category = NonVerbalVocalizationCategory.LAUGHTER,
            label = "Laughter",
            confidence = 0.90f,
            timestampMs = baseMs + 500L,
            associatedSpeaker = "Speaker 1",
            snippet = "[laughter] hilarious!",
        )

        val updatedState = correlator.addVocalization(vocalEvent, nowMs = baseMs + 500L)

        // Verify active correlation cue is generated
        val activeCue = updatedState.activeCorrelation
        assertNotNull(activeCue)
        assertEquals(7, activeCue.motionTrackId)
        assertEquals("Shamim", activeCue.subjectLabel)
        assertEquals(NonVerbalVocalizationCategory.LAUGHTER, activeCue.vocalizationCategory)
        assertTrue(activeCue.correlationSummary.contains("Laughter"))
        assertTrue(activeCue.correlationSummary.contains("Shamim"))

        // 3. Advance time beyond window (baseMs + 5000ms > 3500ms window)
        val expiredState = correlator.buildUnifiedSnapshot(nowMs = baseMs + 5000L)
        assertNull(expiredState.activeCorrelation)
        // History still preserves recent event
        assertEquals(1, expiredState.recentCorrelationEvents.size)
    }

    @Test
    fun testAudioSpikeCorrelationWithMovingSubject() {
        val correlator = TemporalMultimodalCorrelator(correlationWindowMs = 3000L)
        val baseMs = 3_000_000L

        val movingSubject = TrackedRegion(
            id = 12,
            kind = "person",
            label = "Subject #12",
            confidence = 0.88f,
            left = 0.3f,
            top = 0.3f,
            right = 0.6f,
            bottom = 0.9f,
            vx = 0.06f,
            vy = 0.02f,
        )
        correlator.updateMotion(MotionSceneSummary(regions = listOf(movingSubject)), nowMs = baseMs)

        // High audio spike (-15 dBFS)
        val state = correlator.updateAudio(
            levelDb = -15f,
            vadActive = true,
            sourceType = AudioSourceType.LIVE_PERSON,
            nowMs = baseMs + 200L,
        )

        val cue = state.activeCorrelation
        assertNotNull(cue)
        assertEquals(12, cue.motionTrackId)
        assertTrue(cue.correlationSummary.contains("Audio Spike"))
        assertTrue(cue.isUrgent)
    }

    @Test
    fun testUserTaughtLabelAndBoundedHistoryEviction() {
        val correlator = TemporalMultimodalCorrelator(maxCorrelationHistory = 5)
        val baseMs = 4_000_000L

        val taughtRegion = TrackedRegion(
            id = 99,
            kind = "object",
            label = "Taught Laptop",
            confidence = 0.98f,
            left = 0.1f,
            top = 0.1f,
            right = 0.5f,
            bottom = 0.5f,
            labelSource = "USER_TAUGHT",
            attributes = listOf("Silver", "Open"),
        )
        val stateWithMotion = correlator.updateMotion(
            MotionSceneSummary(regions = listOf(taughtRegion)),
            nowMs = baseMs,
        )
        assertEquals("USER_TAUGHT", stateWithMotion.motionTracks[0].labelSource)
        assertEquals("Taught Laptop", stateWithMotion.motionTracks[0].label)

        // Push 10 vocalizations to verify bounded history eviction (max 20)
        for (i in 1..25) {
            correlator.addVocalization(
                NonVerbalVocalizationEvent(
                    id = "voc_$i",
                    category = NonVerbalVocalizationCategory.COUGH,
                    label = "Cough #$i",
                    timestampMs = baseMs + i * 100L,
                ),
                nowMs = baseMs + i * 100L,
            )
        }

        val snapshot = correlator.buildUnifiedSnapshot(nowMs = baseMs + 3000L)
        // Bounded recent vocalizations ring buffer caps at 20
        assertTrue(snapshot.audioState.recentVocalizations.size <= 20)
        assertEquals("Cough #25", snapshot.audioState.latestVocalization?.label)
    }

    @Test
    fun testLayerVisibilityTogglesAndTransitions() {
        val correlator = TemporalMultimodalCorrelator()
        val initialVis = correlator.buildUnifiedSnapshot().hudLayerVisibility
        assertTrue(initialVis.showMotion)
        assertTrue(initialVis.showAudioVocalization)
        assertTrue(initialVis.showCaptions)

        val updatedVis = initialVis.copy(showMotion = false, showAudioVocalization = true)
        val state = correlator.updateLayerVisibility(updatedVis)
        assertEquals(false, state.hudLayerVisibility.showMotion)
        assertEquals(true, state.hudLayerVisibility.showAudioVocalization)
    }
}
