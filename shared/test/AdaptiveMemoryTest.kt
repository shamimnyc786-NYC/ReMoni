package com.example.remotemonitor.analysis

import com.example.remotemonitor.protocol.MotionSceneSummary
import com.example.remotemonitor.protocol.TrackedRegion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdaptiveMemoryTest {

    private fun generateVoiceLike(
        f0Hz: Double,
        durationSec: Double,
        amplitude: Double,
        sampleRate: Int = 16_000,
    ): ShortArray {
        val n = (durationSec * sampleRate).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val env = maxOf(0.0, sin(2.0 * PI * 3.5 * t)).let { it * it }
            val wave = 0.45 * sin(2.0 * PI * f0Hz * t) +
                0.35 * sin(2.0 * PI * (f0Hz * 3.0) * t) +
                0.22 * sin(2.0 * PI * (f0Hz * 6.0) * t) +
                0.10 * sin(2.0 * PI * (f0Hz * 11.0) * t)
            (amplitude * env * wave * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun multiRoomIsolation_separatesRoomAcousticsAndStaticObjects_whileSharingGlobalMemory() {
        val engine = AdaptiveMemoryEngine()

        // Default pre-seeded rooms
        assertEquals(AdaptiveMemoryEngine.DEFAULT_ROOM_BEDROOM, engine.activeRoom().roomId)
        assertEquals(listOf("bedroom", "living_room", "shop"), engine.allRooms().map { it.roomId })

        // Configure Bedroom-scoped memory + global bilingual vocabulary
        engine.updateActiveRoomBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -58.0f,
                DriftFrequencyBand.MID_HIGH to -64.0f,
                DriftFrequencyBand.HIGH to -70.0f,
            ),
        )
        engine.ignoreStaticObject("Bed")
        engine.setLabelAlias("Chair", "Desk Chair")
        engine.addVocabularyEntry(term = "শামীম", mistakenAs = "shameem", translationHint = "Shamim")

        // Switch to Living Room — must have clean baseline & static background, but same global vocab
        assertTrue(engine.switchRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_LIVING_ROOM))
        val living = engine.activeRoom()
        assertEquals("Living Room", living.displayName)
        assertFalse(living.isAcousticBaselineReady)
        assertTrue(living.knownStaticBackground.isEmpty())
        assertEquals(1, engine.getVocabularyEntries().size)

        engine.ignoreStaticObject("Television")
        engine.updateActiveRoomBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -46.0f,
                DriftFrequencyBand.MID_HIGH to -50.0f,
                DriftFrequencyBand.HIGH to -55.0f,
            ),
        )

        // Create custom room and verify isolation + cannot delete last remaining room
        val nursery = engine.createRoom("Nursery")
        assertNotNull(nursery)
        assertEquals("nursery", engine.activeRoom().roomId)
        assertTrue(engine.activeRoom().knownStaticBackground.isEmpty())

        // Switch back to Bedroom — original Bedroom baseline & static objects intact
        assertTrue(engine.switchRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_BEDROOM))
        val bedroom = engine.activeRoom()
        assertTrue(bedroom.isAcousticBaselineReady)
        assertEquals(-58.0f, bedroom.acousticBaselineDb[DriftFrequencyBand.LOW_MID])
        assertTrue("Bed" in bedroom.knownStaticBackground)
        assertFalse("Television" in bedroom.knownStaticBackground)

        // Filtering applies Bedroom's static suppression & alias
        val filtered = engine.filterSceneLabelsForActiveRoom(listOf("Bed 91%", "Chair 80%", "Person 95%"))
        assertEquals(listOf("Desk Chair", "Person 95%"), filtered)

        // Deleting rooms down to 1 succeeds, deleting the final room is refused
        assertTrue(engine.deleteRoom("nursery"))
        assertTrue(engine.deleteRoom("shop"))
        assertTrue(engine.deleteRoom("living_room"))
        assertEquals(1, engine.allRooms().size)
        assertFalse(engine.deleteRoom("bedroom"))
    }

    @Test
    fun resetActiveRoomMemory_clearsOnlyActiveRoom_preservingOtherRoomsAndGlobalMemory() {
        val engine = AdaptiveMemoryEngine()
        engine.addVocabularyEntry("আম্মু", mistakenAs = "ammu", translationHint = "Mom")
        engine.ignoreStaticObject("Wardrobe")
        engine.updateActiveRoomBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -55f,
                DriftFrequencyBand.MID_HIGH to -60f,
                DriftFrequencyBand.HIGH to -65f,
            ),
        )

        engine.switchRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_SHOP)
        engine.ignoreStaticObject("Counter")
        engine.updateActiveRoomBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -42f,
                DriftFrequencyBand.MID_HIGH to -44f,
                DriftFrequencyBand.HIGH to -49f,
            ),
        )

        // Reset ONLY Shop
        val cleared = engine.resetActiveRoomMemory()
        assertEquals(AdaptiveMemoryEngine.DEFAULT_ROOM_SHOP, cleared.roomId)
        assertFalse(cleared.isAcousticBaselineReady)
        assertTrue(cleared.knownStaticBackground.isEmpty())

        // Global vocabulary must remain intact
        assertEquals(1, engine.getVocabularyEntries().size)
        assertEquals("আম্মু", engine.getVocabularyEntries().first().term)

        // Bedroom must remain completely untouched
        val bedroom = engine.getRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_BEDROOM)
        assertNotNull(bedroom)
        assertTrue(bedroom.isAcousticBaselineReady)
        assertTrue("Wardrobe" in bedroom.knownStaticBackground)
    }

    @Test
    fun ambientDriftObserver_seedBaseline_activatesImmediatelyOnRoomSwitch() {
        val observer = AmbientDriftObserver(
            sampleRate = 16_000,
            minBaselineSeconds = 20,
            zScoreThreshold = 2.5f,
            minDeltaDb = 3.0f,
        )
        assertFalse(observer.isCalibrated())

        observer.seedBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -70.0f,
                DriftFrequencyBand.MID_HIGH to -72.0f,
                DriftFrequencyBand.HIGH to -75.0f,
            ),
        )
        assertTrue(observer.isCalibrated())
        assertEquals(-70.0f, observer.calibratedBaselinesDb()[DriftFrequencyBand.LOW_MID])

        // Feed a single loud 1-second 2 kHz tone — should fire immediately without waiting 20s!
        val n = 16_000
        val loudTone = ShortArray(n) { i ->
            (0.25 * sin(2.0 * PI * 2000.0 * i / 16_000.0) * 32767.0).toInt().toShort()
        }
        val events = observer.processRawPcm(loudTone, nowUtcMs = 100_000L)
        assertTrue(
            events.any { it.band == DriftFrequencyBand.MID_HIGH },
            "Seeded baseline should detect immediate MID_HIGH anomaly without 20s warmup",
        )
    }

    @Test
    fun speakerIdentifier_safeCentroidAdaptation_adaptsOnlyWhenAllGatesPass() {
        val identifier = SpeakerIdentifier()
        val sampleA = generateVoiceLike(f0Hz = 145.0, durationSec = 1.5, amplitude = 0.28)
        assertTrue(identifier.enrollProfile("Shamim", sampleA, 16_000))
        val beforeVec = identifier.getEnrolledProfiles().first().embedding.copyOf()

        // Slightly shifted utterance from the same speaker
        val sampleA2 = generateVoiceLike(f0Hz = 152.0, durationSec = 1.5, amplitude = 0.25)

        // Gate failure 1: TV_MEDIA must NEVER adapt enrolled centroid
        val (tvMatch, tvAdapted) = identifier.identifyWithSafeAdaptation(
            rawSamplesPathA = sampleA2,
            sourceType = AudioSourceType.TV_MEDIA,
            sourceConfidence = 0.95f,
            vadPeakProb = 0.90f,
        )
        assertEquals("Shamim", tvMatch.speakerId)
        assertFalse(tvAdapted)

        // Gate failure 2: Low sourceConfidence (< 0.80) or low vadPeakProb (< 0.65) must NOT adapt
        val (_, lowConfAdapted) = identifier.identifyWithSafeAdaptation(
            rawSamplesPathA = sampleA2,
            sourceType = AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.65f,
            vadPeakProb = 0.90f,
        )
        assertFalse(lowConfAdapted)

        val (_, lowVadAdapted) = identifier.identifyWithSafeAdaptation(
            rawSamplesPathA = sampleA2,
            sourceType = AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.92f,
            vadPeakProb = 0.50f,
        )
        assertFalse(lowVadAdapted)

        // All gates pass: LIVE_PERSON + sim >= 0.82 + sourceConf >= 0.80 + vadPeakProb >= 0.65
        val (okMatch, okAdapted) = identifier.identifyWithSafeAdaptation(
            rawSamplesPathA = sampleA2,
            sourceType = AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.92f,
            vadPeakProb = 0.88f,
        )
        assertEquals("Shamim", okMatch.speakerId)
        assertTrue(okMatch.isEnrolledProfile)
        assertTrue(okMatch.similarity >= SpeakerIdentifier.SAFE_ADAPTATION_MIN_SIMILARITY)
        assertTrue(okAdapted, "Enrolled centroid should slowly adapt when all confidence gates pass")

        val afterProfile = identifier.getEnrolledProfiles().first()
        assertEquals(2, afterProfile.sampleCount)
        val norm = sqrt(afterProfile.embedding.sumOf { (it * it).toDouble() })
        assertTrue(abs(norm - 1.0) < 1e-4, "Adapted centroid must remain L2-normalized")
        val moved = beforeVec.indices.any { abs(beforeVec[it] - afterProfile.embedding[it]) > 1e-5f }
        assertTrue(moved, "Centroid vector should have shifted slightly toward the confirmed utterance")
    }

    @Test
    fun temporalConfirmation_requires2of3FramesOrHighConfidence_andPromotes25sStationaryObjects() {
        val engine = AdaptiveMemoryEngine()

        // Frame 1: single-frame moderate-confidence flicker ("Curtain" 0.65) must NOT confirm;
        // high-confidence (>= 0.82) "Lamp" confirms immediately.
        val (f1, mut1) = engine.processActiveRoomSceneLabels(
            labelsWithConfidence = mapOf("Curtain" to 0.65f, "Lamp" to 0.86f, "Person" to 0.70f),
            isMoving = false,
            nowMs = 1_000L,
        )
        assertFalse(mut1)
        assertTrue("Lamp" in f1)
        assertFalse("Curtain" in f1, "Single-frame < 0.82 label must wait for 2-of-3 confirmation")

        // Frame 2: "Curtain" appears a 2nd time in 3 frames -> now confirmed!
        val (f2, _) = engine.processActiveRoomSceneLabels(
            labelsWithConfidence = mapOf("Curtain" to 0.66f, "Lamp" to 0.85f, "Person" to 0.72f),
            isMoving = false,
            nowMs = 2_000L,
        )
        assertTrue("Curtain" in f2, "Label seen in 2 of 3 frames must be confirmed")
        assertTrue("Person" in f2)

        // Calm stationary persistence >= 25s -> non-human "Lamp" & "Curtain" promote to static background,
        // while human "Person" is NEVER suppressed as static background!
        val (fLate, mutLate) = engine.processActiveRoomSceneLabels(
            labelsWithConfidence = mapOf("Curtain" to 0.67f, "Lamp" to 0.85f, "Person" to 0.75f),
            isMoving = false,
            nowMs = 27_500L,
        )
        assertTrue(mutLate)
        assertTrue("Lamp" in engine.activeRoom().knownStaticBackground)
        assertTrue("Curtain" in engine.activeRoom().knownStaticBackground)
        assertFalse("Person" in engine.activeRoom().knownStaticBackground)
        assertEquals(listOf("Person"), fLate)
    }

    @Test
    fun crossModalCorroboration_boostsLivePersonWithVisualHuman_andDowngradesEmptyRoomTv() {
        val engine = AdaptiveMemoryEngine()
        val summaryWithPerson = MotionSceneSummary(
            activeTrackCount = 1,
            peakScore = 4.2f,
            sceneLabels = listOf("Person 92%"),
            regions = listOf(
                TrackedRegion(
                    id = 1,
                    kind = "person",
                    label = "Person",
                    confidence = 0.92f,
                    left = 0.2f,
                    top = 0.1f,
                    right = 0.6f,
                    bottom = 0.9f,
                ),
            ),
        )

        // LIVE_PERSON + visible Person within 5s -> +0.12 confidence & corroborated tag
        val res = engine.corroborateEvent(
            sourceType = AudioSourceType.LIVE_PERSON,
            baseConfidence = 0.80f,
            audioTimestampMs = 10_000L,
            latestMotionSummary = summaryWithPerson,
            lastMotionTimestampMs = 8_000L,
        )
        assertTrue(res.corroborated)
        assertFalse(res.downgradedToAmbientMedia)
        assertEquals(0.92f, res.adjustedConfidence, 0.001f)
        assertEquals("Corroborated (Audio + Visual)", res.tag)
        assertEquals(1, engine.snapshot().corroboratedEventsCount)

        // Confidence cap at 0.99f
        val capped = engine.corroborateEvent(
            sourceType = AudioSourceType.LIVE_PERSON,
            baseConfidence = 0.95f,
            audioTimestampMs = 12_000L,
            latestMotionSummary = summaryWithPerson,
            lastMotionTimestampMs = 11_000L,
        )
        assertEquals(0.99f, capped.adjustedConfidence, 0.001f)

        // TV_MEDIA + empty room (0 tracks, no human) within 5s -> downgraded to Ambient Media
        val emptySummary = MotionSceneSummary(
            activeTrackCount = 0,
            peakScore = 0.1f,
            sceneLabels = listOf("Television 88%"),
            regions = emptyList(),
        )
        val tvRes = engine.corroborateEvent(
            sourceType = AudioSourceType.TV_MEDIA,
            baseConfidence = 0.78f,
            audioTimestampMs = 20_000L,
            latestMotionSummary = emptySummary,
            lastMotionTimestampMs = 19_000L,
        )
        assertFalse(tvRes.corroborated)
        assertTrue(tvRes.downgradedToAmbientMedia)
        assertEquals(0.68f, tvRes.adjustedConfidence, 0.001f)

        // Stale vision snapshot (> 5s) -> unchanged
        val stale = engine.corroborateEvent(
            sourceType = AudioSourceType.LIVE_PERSON,
            baseConfidence = 0.75f,
            audioTimestampMs = 50_000L,
            latestMotionSummary = summaryWithPerson,
            lastMotionTimestampMs = 40_000L,
        )
        assertFalse(stale.corroborated)
        assertEquals(0.75f, stale.adjustedConfidence, 0.001f)
    }

    @Test
    fun jsonRoundTrip_preservesRoomsUnicodeVocabAndStats_andRoutesHintsOnlyToGoldFusionAndGemini() {
        val original = AdaptiveMemoryEngine()
        original.updateActiveRoomBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -54.25f,
                DriftFrequencyBand.MID_HIGH to -61.50f,
                DriftFrequencyBand.HIGH to -68.75f,
            ),
            nowMs = 1_700_000_000_000L,
        )
        original.ignoreStaticObject("Ceiling Fan")
        original.setLabelAlias("Desk", "Study Desk")
        original.createRoom("Kids \"Play\" Room")
        original.ignoreStaticObject("Toy Box")
        original.addVocabularyEntry(
            term = "শামীম",
            mistakenAs = "shameem",
            translationHint = "Shamim",
            nowMs = 1_700_000_000_100L,
        )
        original.recordFalseSpeechFeedback("Breaking news on channel 7")
        original.recordSpeakerRefinement()

        val json = original.toJson()
        val restored = AdaptiveMemoryEngine.fromJson(json)

        assertEquals(original.activeRoom().roomId, restored.activeRoom().roomId)
        assertEquals("Kids \"Play\" Room", restored.activeRoom().displayName)
        assertEquals(4, restored.allRooms().size)
        assertTrue("Toy Box" in restored.activeRoom().knownStaticBackground)

        val restoredBedroom = restored.getRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_BEDROOM)
        assertNotNull(restoredBedroom)
        assertEquals(-54.25f, restoredBedroom.acousticBaselineDb[DriftFrequencyBand.LOW_MID])
        assertTrue("Ceiling Fan" in restoredBedroom.knownStaticBackground)
        assertEquals("Study Desk", restoredBedroom.labelAliases["desk"])

        assertEquals(1, restored.getVocabularyEntries().size)
        assertEquals("শামীম", restored.getVocabularyEntries().first().term)
        assertEquals(1, restored.snapshot().falseSpeechFeedbackCount)
        assertEquals(1, restored.snapshot().speakerRefinementsCount)

        // Hints fed to Gold Fusion & Gemini system prompt ONLY — never Whisper
        val hints = restored.buildAdaptiveContextHints()
        assertTrue(hints.contains("শামীম"))
        assertTrue(hints.contains("Breaking news on channel 7"))

        val geminiSys = TranscriptConsensus.buildAudioSystemPrompt(
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            adaptiveHints = hints,
        )
        assertTrue(geminiSys.contains("শামীম"))

        val fusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(
            candidates = listOf(
                ProviderTranscriptResult(TranscriberProviderId.GOOGLE_GEMINI, true, "শামীম আসছি"),
            ),
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            levelDb = -28f,
            recentContext = emptyList(),
            adaptiveHints = hints,
        )
        assertTrue(fusionPrompt.contains("শামীম"))

        val whisperPrompt = TranscriptConsensus.buildWhisperContextPrompt(
            languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
            recentContext = emptyList(),
        )
        assertFalse(whisperPrompt.contains("শামীম"))
        assertFalse(whisperPrompt.contains("Breaking news"))
    }
}
