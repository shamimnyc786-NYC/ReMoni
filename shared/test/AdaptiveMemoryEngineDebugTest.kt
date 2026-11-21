package com.example.remotemonitor.analysis

import com.example.remotemonitor.protocol.MotionSceneSummary
import com.example.remotemonitor.protocol.TrackedRegion
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Extensive edge-case, regression and stress coverage for [TemporalLabelTracker],
 * [AdaptiveMemoryEngine] and [SimpleJsonParser].
 */
class AdaptiveMemoryEngineDebugTest {

    private val fullBaseline = mapOf(
        DriftFrequencyBand.LOW_MID to -50f,
        DriftFrequencyBand.MID_HIGH to -55f,
        DriftFrequencyBand.HIGH to -60f,
    )

    private fun personRegion(label: String = "Person", kind: String = "person") = TrackedRegion(
        id = 1, kind = kind, label = label, confidence = 0.9f,
        left = 0.1f, top = 0.1f, right = 0.5f, bottom = 0.9f,
    )

    // ---------------------------------------------------------------------------------------
    // TemporalLabelTracker — label helpers
    // ---------------------------------------------------------------------------------------

    @Test
    fun labelHelpers_stripNormalizeAndHumanDetection() {
        assertEquals("Lamp", TemporalLabelTracker.stripConfidenceSuffix("  Lamp   86% "))
        assertEquals("Lamp", TemporalLabelTracker.stripConfidenceSuffix("Lamp 100%"))
        assertEquals("", TemporalLabelTracker.stripConfidenceSuffix("   "))
        assertEquals("Lamp86%", TemporalLabelTracker.stripConfidenceSuffix("Lamp86%"))
        assertEquals("ceiling fan", TemporalLabelTracker.normalizeSceneLabelKey(" Ceiling \t  Fan 77%"))

        assertTrue(TemporalLabelTracker.isHumanSceneLabel("Person 92%"))
        assertTrue(TemporalLabelTracker.isHumanSceneLabel("baby sleeping"))
        assertTrue(TemporalLabelTracker.isHumanSceneLabel("face (front)"))
        assertFalse(TemporalLabelTracker.isHumanSceneLabel("German Shepherd"))
        assertFalse(TemporalLabelTracker.isHumanSceneLabel("Handbag"))
        assertFalse(TemporalLabelTracker.isHumanSceneLabel("Mannequin"))
        assertFalse(TemporalLabelTracker.isHumanSceneLabel(""))
    }

    // ---------------------------------------------------------------------------------------
    // TemporalLabelTracker — 2-of-3 confirmation window
    // ---------------------------------------------------------------------------------------

    @Test
    fun tracker_windowSlides_soOldHitsExpire() {
        val tracker = TemporalLabelTracker()
        tracker.observe(mapOf("Curtain" to 0.6f), isMoving = true, nowMs = 0)
        tracker.observe(emptyMap(), isMoving = true, nowMs = 100)
        tracker.observe(emptyMap(), isMoving = true, nowMs = 200)
        val obs = tracker.observe(mapOf("Curtain" to 0.6f), isMoving = true, nowMs = 300)
        assertTrue(obs.confirmedLabels.isEmpty(), "Hit 3 frames ago must have slid out of the 3-frame window")

        val obs2 = tracker.observe(mapOf("Curtain" to 0.6f), isMoving = true, nowMs = 400)
        assertEquals(listOf("Curtain"), obs2.confirmedLabels)
    }

    @Test
    fun tracker_mergesDuplicateKeys_keepingHighestConfidenceDisplay_andSortsDescending() {
        val tracker = TemporalLabelTracker()
        val obs = tracker.observe(
            mapOf("lamp 40%" to 0.40f, "Lamp" to 0.90f, "Chair" to 0.95f, "" to 0.99f, "  " to 0.99f),
            isMoving = true,
            nowMs = 0,
        )
        assertEquals(listOf("Chair", "Lamp"), obs.confirmedLabels)
    }

    @Test
    fun tracker_neverPromotesOrSeedsHumanLabels() {
        val tracker = TemporalLabelTracker()
        tracker.seedStaticLabels(listOf("Person", "baby", "Sofa"))
        var t = 0L
        var last: TemporalLabelObservation? = null
        while (t <= 60_000L) {
            last = tracker.observe(mapOf("Person" to 0.9f, "Lamp" to 0.9f), isMoving = false, nowMs = t)
            t += 1_000L
        }
        assertNotNull(last)
        assertEquals(setOf("sofa", "lamp"), last.stationaryLabels)
    }

    @Test
    fun tracker_motionResetsYoungTimers_andAbsenceGraceRestartsTimers() {
        val tracker = TemporalLabelTracker()
        tracker.observe(mapOf("Lamp" to 0.9f), isMoving = false, nowMs = 0)
        // Motion within the first 3s resets the young timer
        tracker.observe(mapOf("Lamp" to 0.9f), isMoving = true, nowMs = 1_000)
        tracker.observe(mapOf("Lamp" to 0.9f), isMoving = false, nowMs = 2_000)
        assertTrue(tracker.observe(mapOf("Lamp" to 0.9f), isMoving = false, nowMs = 26_000).newlyPromotedStatic.isEmpty())
        assertEquals(setOf("Lamp"), tracker.observe(mapOf("Lamp" to 0.9f), isMoving = false, nowMs = 27_000).newlyPromotedStatic)

        // Absence longer than grace -> timer restarts
        val t2 = TemporalLabelTracker()
        t2.observe(mapOf("Vase" to 0.9f), isMoving = false, nowMs = 0)
        t2.observe(mapOf("Vase" to 0.9f), isMoving = false, nowMs = 10_000)
        t2.observe(emptyMap(), isMoving = false, nowMs = 20_000) // 10s absent > 4.5s grace
        t2.observe(mapOf("Vase" to 0.9f), isMoving = false, nowMs = 21_000)
        assertTrue(t2.observe(mapOf("Vase" to 0.9f), isMoving = false, nowMs = 30_000).newlyPromotedStatic.isEmpty())
        assertEquals(setOf("Vase"), t2.observe(mapOf("Vase" to 0.9f), isMoving = false, nowMs = 46_000).newlyPromotedStatic)
    }

    @Test
    fun tracker_promotedSetIsBounded_andResetClearsEverything() {
        val tracker = TemporalLabelTracker()
        tracker.seedStaticLabels((0 until 70).map { "obj$it" })
        val obs = tracker.observe(emptyMap(), isMoving = false, nowMs = 0)
        assertEquals(64, obs.stationaryLabels.size)
        assertFalse("obj0" in obs.stationaryLabels)
        assertTrue("obj69" in obs.stationaryLabels)

        tracker.reset()
        assertTrue(tracker.observe(emptyMap(), isMoving = false, nowMs = 1).stationaryLabels.isEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // Engine — rooms
    // ---------------------------------------------------------------------------------------

    @Test
    fun rooms_createSwitchDelete_edgeCases() {
        val engine = AdaptiveMemoryEngine()
        assertNull(engine.createRoom("   \n\t "))
        assertEquals("nursery", engine.createRoom("Nursery")?.roomId)
        assertEquals("nursery_2", engine.createRoom("nursery")?.roomId)
        assertEquals("room", engine.createRoom("শোবার ঘর")?.roomId)
        assertEquals("শোবার ঘর", engine.activeRoom().displayName)
        val long = engine.createRoom("A".repeat(100))
        assertNotNull(long)
        assertEquals(28, long.displayName.length)
        assertEquals(24, long.roomId.length)

        assertFalse(engine.switchRoom("does_not_exist"))
        assertTrue(engine.switchRoom("room"))
        assertTrue(engine.switchRoom("room"))
        assertFalse(engine.deleteRoom("does_not_exist"))

        // Deleting the active room falls back to the first remaining room
        assertTrue(engine.deleteRoom("room"))
        assertEquals(AdaptiveMemoryEngine.DEFAULT_ROOM_BEDROOM, engine.activeRoom().roomId)
    }

    @Test
    fun deletingActiveRoom_reseedsTrackerWithFallbackRoomStatics() {
        val engine = AdaptiveMemoryEngine()
        engine.ignoreStaticObject("Wardrobe")
        engine.createRoom("Temp")
        assertTrue(engine.deleteRoom("temp"))
        // Wardrobe must be suppressed (bedroom static) and must not be re-promoted as "new"
        var t = 0L
        while (t <= 30_000L) {
            val (labels, mutated) = engine.processActiveRoomSceneLabels(mapOf("Wardrobe" to 0.95f), false, t)
            assertTrue(labels.isEmpty())
            assertFalse(mutated)
            t += 1_000L
        }
    }

    @Test
    fun baseline_rejectsEmptyAndInvalid_mergesPartial() {
        val engine = AdaptiveMemoryEngine()
        assertFalse(engine.updateActiveRoomBaseline(emptyMap()))
        assertFalse(
            engine.updateActiveRoomBaseline(
                mapOf(
                    DriftFrequencyBand.LOW_MID to Float.NaN,
                    DriftFrequencyBand.MID_HIGH to 5f,
                    DriftFrequencyBand.HIGH to -200f,
                ),
            ),
        )
        assertTrue(engine.updateActiveRoomBaseline(mapOf(DriftFrequencyBand.LOW_MID to -50f, DriftFrequencyBand.HIGH to Float.POSITIVE_INFINITY)))
        assertFalse(engine.activeRoom().isAcousticBaselineReady)
        assertEquals(setOf(DriftFrequencyBand.LOW_MID), engine.activeRoom().acousticBaselineDb.keys)
        assertTrue(engine.updateActiveRoomBaseline(fullBaseline))
        assertTrue(engine.activeRoom().isAcousticBaselineReady)
    }

    // ---------------------------------------------------------------------------------------
    // Engine — static objects, aliases & filtering
    // ---------------------------------------------------------------------------------------

    @Test
    fun staticObjects_dedupeByNormalizedKey_andRemoveWorks() {
        val engine = AdaptiveMemoryEngine()
        assertTrue(engine.ignoreStaticObject("Bed 91%"))
        assertFalse(engine.ignoreStaticObject("bed"))
        assertFalse(engine.ignoreStaticObject("  "))
        assertEquals(setOf("Bed"), engine.activeRoom().knownStaticBackground)
        assertFalse(engine.removeStaticObject("Sofa"))
        assertTrue(engine.removeStaticObject("BED 50%"))
        assertTrue(engine.activeRoom().knownStaticBackground.isEmpty())
    }

    @Test
    fun humanLabels_canNeverBeSuppressedAsStaticBackground() {
        val engine = AdaptiveMemoryEngine()
        assertFalse(engine.ignoreStaticObject("Person"), "A monitoring engine must refuse to hide humans")
        assertFalse(engine.ignoreStaticObject("baby sleeping"))
        assertTrue(engine.activeRoom().knownStaticBackground.isEmpty())

        // Even a hand-edited/legacy persisted profile containing "Person" must not hide people
        val legacy = """{"version":1,"activeRoomId":"x","rooms":[{"roomId":"x","displayName":"X",
            |"knownStaticBackground":["Person","Sofa"]}]}""".trimMargin()
        val restored = AdaptiveMemoryEngine.fromJson(legacy)
        assertEquals(listOf("Person 90%"), restored.filterSceneLabelsForActiveRoom(listOf("Person 90%", "Sofa 80%")))
    }

    @Test
    fun filter_dedupesConfidenceVariantsOfSameLabel() {
        val engine = AdaptiveMemoryEngine()
        assertEquals(listOf("Person 95%"), engine.filterSceneLabelsForActiveRoom(listOf("Person 95%", "person 80%", "PERSON")))
        engine.setLabelAlias("Chair", "Desk Chair")
        assertEquals(listOf("Desk Chair"), engine.filterSceneLabelsForActiveRoom(listOf("Chair 80%", "chair 70%")))
        assertTrue(engine.filterSceneLabelsForActiveRoom(emptyList()).isEmpty())
        assertTrue(engine.filterSceneLabelsForActiveRoom(listOf("", "  ")).isEmpty())
    }

    @Test
    fun aliases_rejectBlank_andAreRoomScoped() {
        val engine = AdaptiveMemoryEngine()
        assertFalse(engine.setLabelAlias("", "x"))
        assertFalse(engine.setLabelAlias("Chair", "  \n "))
        assertTrue(engine.setLabelAlias("Chair 90%", "Rocking\nChair"))
        assertEquals("Rocking Chair", engine.activeRoom().labelAliases["chair"])
        engine.switchRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_SHOP)
        assertEquals(listOf("Chair"), engine.filterSceneLabelsForActiveRoom(listOf("Chair")))
    }

    @Test
    fun staticCapEviction_allowsEvictedObjectToBeRelearned() {
        val engine = AdaptiveMemoryEngine()
        repeat(AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM + 1) { engine.ignoreStaticObject("obj$it") }
        val room = engine.activeRoom()
        assertEquals(AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM, room.knownStaticBackground.size)
        assertFalse("obj0" in room.knownStaticBackground)

        // obj0 is no longer in room memory: it must surface again and be re-learned after 25s calm
        var t = 0L
        var surfaced = false
        while (t <= 30_000L) {
            val (labels, _) = engine.processActiveRoomSceneLabels(mapOf("obj0" to 0.95f), false, t)
            if ("obj0" in labels) surfaced = true
            t += 1_000L
        }
        assertTrue(surfaced)
        assertTrue("obj0" in engine.activeRoom().knownStaticBackground, "Evicted static object must be re-learnable")
    }

    @Test
    fun resetActiveRoom_allowsRelearningPreviouslyStaticObjects() {
        val engine = AdaptiveMemoryEngine()
        engine.ignoreStaticObject("Lamp")
        engine.resetActiveRoomMemory()
        val (labels, mutated) = engine.processActiveRoomSceneLabels(mapOf("Lamp" to 0.95f), false, 0)
        assertEquals(listOf("Lamp"), labels)
        assertFalse(mutated)
        val (_, mutatedLate) = engine.processActiveRoomSceneLabels(mapOf("Lamp" to 0.95f), false, 25_000)
        assertTrue(mutatedLate)
        // Further frames don't keep reporting a mutation
        val (_, mutatedAgain) = engine.processActiveRoomSceneLabels(mapOf("Lamp" to 0.95f), false, 26_000)
        assertFalse(mutatedAgain)
    }

    // ---------------------------------------------------------------------------------------
    // Engine — global vocabulary & false-speech memory
    // ---------------------------------------------------------------------------------------

    @Test
    fun vocabulary_capEvictsOldest_reAddMovesToNewest() {
        val engine = AdaptiveMemoryEngine()
        repeat(AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES + 5) { engine.addVocabularyEntry("term$it", nowMs = it.toLong()) }
        val entries = engine.getVocabularyEntries()
        assertEquals(AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES, entries.size)
        assertEquals("term5", entries.first().term)

        assertTrue(engine.addVocabularyEntry("TERM5", mistakenAs = "turn five"))
        val updated = engine.getVocabularyEntries()
        assertEquals(AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES, updated.size)
        assertEquals("TERM5", updated.last().term)
        assertEquals("turn five", updated.last().mistakenAs)
        assertFalse(engine.addVocabularyEntry("  "))
    }

    @Test
    fun vocabulary_removeMatchesSanitizedKey() {
        val engine = AdaptiveMemoryEngine()
        engine.addVocabularyEntry("Rahim   Uddin")
        assertTrue(engine.removeVocabularyEntry("Rahim   Uddin"), "Remove must use the same sanitization as add")

        val longTerm = "x".repeat(80)
        engine.addVocabularyEntry(longTerm)
        assertTrue(engine.removeVocabularyEntry(longTerm), "Overlong terms (truncated on add) must be removable")
        assertTrue(engine.getVocabularyEntries().isEmpty())
        assertFalse(engine.removeVocabularyEntry(""))
    }

    @Test
    fun falseSpeech_dedupesCaseInsensitive_capsSamples_andHintsShowLastFive() {
        val engine = AdaptiveMemoryEngine()
        assertEquals("", engine.buildAdaptiveContextHints())
        engine.recordFalseSpeechFeedback("")
        assertEquals(1, engine.snapshot().falseSpeechFeedbackCount)
        assertEquals("", engine.buildAdaptiveContextHints())

        repeat(40) { engine.recordFalseSpeechFeedback("ad break $it") }
        engine.recordFalseSpeechFeedback("AD BREAK 39")
        assertEquals(42, engine.snapshot().falseSpeechFeedbackCount)

        val hints = engine.buildAdaptiveContextHints()
        assertTrue(hints.contains("AD BREAK 39"))
        assertFalse(hints.contains("ad break 39"), "Case-insensitive duplicate must be replaced")
        assertTrue(hints.contains("ad break 35"))
        assertFalse(hints.contains("ad break 34"))

        val restored = AdaptiveMemoryEngine.fromJson(engine.toJson())
        assertEquals(engine.buildAdaptiveContextHints(), restored.buildAdaptiveContextHints())
    }

    // ---------------------------------------------------------------------------------------
    // Engine — cross-modal corroboration
    // ---------------------------------------------------------------------------------------

    @Test
    fun corroboration_windowBoundaries_andMissingVision() {
        val engine = AdaptiveMemoryEngine()
        val summary = MotionSceneSummary(activeTrackCount = 1, regions = listOf(personRegion()))
        val noVision = engine.corroborateEvent(AudioSourceType.LIVE_PERSON, 0.8f, 10_000, null, 9_000)
        assertFalse(noVision.corroborated)
        val zeroTs = engine.corroborateEvent(AudioSourceType.LIVE_PERSON, 0.8f, 10_000, summary, 0)
        assertFalse(zeroTs.corroborated)

        assertTrue(engine.corroborateEvent(AudioSourceType.LIVE_PERSON, 0.8f, 15_000, summary, 10_000).corroborated)
        assertTrue(engine.corroborateEvent(AudioSourceType.LIVE_PERSON, 0.8f, 5_000, summary, 10_000).corroborated)
        assertFalse(engine.corroborateEvent(AudioSourceType.LIVE_PERSON, 0.8f, 15_001, summary, 10_000).corroborated)
        assertEquals(2, engine.snapshot().corroboratedEventsCount)
    }

    @Test
    fun corroboration_humanDetectionSources() {
        val engine = AdaptiveMemoryEngine()
        fun live(s: MotionSceneSummary) =
            engine.corroborateEvent(AudioSourceType.LIVE_PERSON, 0.5f, 1_000, s, 1_000).corroborated

        assertTrue(live(MotionSceneSummary(regions = listOf(personRegion(label = "x", kind = "FACE")))))
        assertTrue(live(MotionSceneSummary(regions = listOf(personRegion(label = "woman walking", kind = "object")))))
        assertTrue(live(MotionSceneSummary(newSceneLabels = listOf("Child 70%"))))
        assertTrue(live(MotionSceneSummary(sceneLabels = listOf("People"))))
        assertFalse(live(MotionSceneSummary(sceneLabels = listOf("German Shepherd"), activeTrackCount = 2)))
        assertFalse(live(MotionSceneSummary(regions = listOf(personRegion(label = "Handbag", kind = "object")))))
    }

    @Test
    fun corroboration_tvDowngradeNeverRaisesConfidence_andHandlesNonFinite() {
        val engine = AdaptiveMemoryEngine()
        val empty = MotionSceneSummary(activeTrackCount = 0, peakScore = 0.1f)

        val high = engine.corroborateEvent(AudioSourceType.TV_MEDIA, 0.78f, 1_000, empty, 1_000)
        assertTrue(high.downgradedToAmbientMedia)
        assertEquals(0.68f, high.adjustedConfidence, 0.001f)

        val mid = engine.corroborateEvent(AudioSourceType.TV_MEDIA, 0.40f, 1_000, empty, 1_000)
        assertEquals(0.35f, mid.adjustedConfidence, 0.001f)

        val low = engine.corroborateEvent(AudioSourceType.TV_MEDIA, 0.20f, 1_000, empty, 1_000)
        assertTrue(low.downgradedToAmbientMedia)
        assertTrue(low.adjustedConfidence <= 0.20f + 1e-6f, "A downgrade must never raise confidence (was ${low.adjustedConfidence})")

        val nan = engine.corroborateEvent(AudioSourceType.LIVE_PERSON, Float.NaN, 1_000, null, 0)
        assertTrue(nan.adjustedConfidence.isFinite())
        assertTrue(nan.adjustedConfidence in 0f..0.99f)

        // TV with visual motion or visible person is left untouched
        val moving = MotionSceneSummary(activeTrackCount = 1)
        val tvMoving = engine.corroborateEvent(AudioSourceType.TV_MEDIA, 0.78f, 1_000, moving, 1_000)
        assertFalse(tvMoving.downgradedToAmbientMedia)
        assertEquals(0.78f, tvMoving.adjustedConfidence, 0.001f)
        val peaky = MotionSceneSummary(peakScore = 1.5f)
        assertFalse(engine.corroborateEvent(AudioSourceType.TV_MEDIA, 0.78f, 1_000, peaky, 1_000).downgradedToAmbientMedia)
    }

    // ---------------------------------------------------------------------------------------
    // Persistence — JSON round-trip & robustness
    // ---------------------------------------------------------------------------------------

    @Test
    fun json_roundTripIsIdempotent_withSpecialCharacters() {
        val engine = AdaptiveMemoryEngine()
        engine.updateActiveRoomBaseline(fullBaseline)
        engine.ignoreStaticObject("Back\\slash \"Quoted\" 🛋️ Sofa")
        engine.setLabelAlias("Desk", "Ünïcødé \u0001 desk / 机")
        engine.addVocabularyEntry("emoji 😀 term", mistakenAs = "a\"b\\c", translationHint = "\u0007bell")
        engine.recordFalseSpeechFeedback("news\nflash")
        engine.createRoom("Room \"2\" \\ ঘর")
        engine.recordSpeakerRefinement()

        val json1 = engine.toJson()
        val restored = AdaptiveMemoryEngine.fromJson(json1)
        val json2 = restored.toJson()
        assertEquals(json1, json2)
        assertEquals(engine.snapshot().copy(), restored.snapshot().copy())
    }

    @Test
    fun json_malformedInputsFallBackToDefaultsWithoutThrowing() {
        val inputs = listOf(
            "", "   ", "{", "}", "[]", "null", "true", "42", "\"str\"", "{\"rooms\":5}",
            "{\"rooms\":[1,2,null,{}]}", "{\"rooms\":[{\"roomId\":\"\",\"displayName\":\"x\"}]}",
            "garbage!!", "{\"a\":tru}", "{\"a\":\"\\u12\"}", "{\"version\":1,\"vocabulary\":[{\"term\":5}]}",
            "[".repeat(50_000),
            "{\"a\":".repeat(20_000),
        )
        for (raw in inputs) {
            val engine = AdaptiveMemoryEngine.fromJson(raw)
            assertEquals(3, engine.allRooms().size, "Input `${raw.take(30)}` should keep defaults")
            assertEquals(AdaptiveMemoryEngine.DEFAULT_ROOM_BEDROOM, engine.activeRoom().roomId)
        }
    }

    @Test
    fun json_restoreSanitizesValues_andFallsBackActiveRoom() {
        val raw = """
            {"version":1,"activeRoomId":"missing","corroboratedEventsCount":-5,
             "falseSpeechFeedbackCount":3.7,"speakerRefinementsCount":"x",
             "rooms":[{"roomId":"a","displayName":"A","updatedAtUtcMs":12,
               "acousticBaselineDb":{"low_mid":-40,"1kHz-4kHz":-45.5,"HIGH":12,"BOGUS":-30},
               "knownStaticBackground":["Lamp","",7," Rug "],
               "labelAliases":{"  Desk   Lamp ":"Reading Lamp","":"x","k":""}}]}
        """.trimIndent()
        val engine = AdaptiveMemoryEngine.fromJson(raw)
        val room = engine.activeRoom()
        assertEquals("a", room.roomId)
        assertEquals(1, engine.allRooms().size)
        assertEquals(mapOf(DriftFrequencyBand.LOW_MID to -40f, DriftFrequencyBand.MID_HIGH to -45.5f), room.acousticBaselineDb)
        assertEquals(setOf("Lamp", "Rug"), room.knownStaticBackground)
        assertEquals(0, engine.snapshot().corroboratedEventsCount)
        assertEquals(3, engine.snapshot().falseSpeechFeedbackCount)
        assertEquals(0, engine.snapshot().speakerRefinementsCount)
        // Alias keys are normalized on restore so they match runtime lookups
        assertEquals(listOf("Reading Lamp"), engine.filterSceneLabelsForActiveRoom(listOf("Desk Lamp 80%")))
        // Restored statics are seeded into the tracker (no re-promotion)
        val (labels, mutated) = engine.processActiveRoomSceneLabels(mapOf("Lamp" to 0.9f), false, 0)
        assertTrue(labels.isEmpty())
        assertFalse(mutated)
    }

    @Test
    fun jsonParser_handlesEscapesNumbersAndNesting() {
        val parsed = SimpleJsonParser(
            """ { "s":"a\"b\\c\/d\n\u0041\ud83d\ude00", "i":-12, "f":1.5e2, "b":true, "n":null, "arr":[1,[2,{}],[]] } """,
        ).parseValue() as Map<*, *>
        assertEquals("a\"b\\c/d\nA😀", parsed["s"])
        assertEquals(-12L, parsed["i"])
        assertEquals(150.0, parsed["f"])
        assertEquals(true, parsed["b"])
        assertTrue(parsed.containsKey("n") && parsed["n"] == null)
        assertEquals(listOf(1L, listOf(2L, emptyMap<String, Any?>()), emptyList<Any?>()), parsed["arr"])
    }

    // ---------------------------------------------------------------------------------------
    // Concurrency stress
    // ---------------------------------------------------------------------------------------

    @Test
    fun concurrentAccess_isThreadSafe() {
        val engine = AdaptiveMemoryEngine()
        val failure = AtomicReference<Throwable?>(null)
        val start = CountDownLatch(1)
        val rooms = listOf("bedroom", "living_room", "shop")
        val workers = (0 until 6).map { w ->
            thread(name = "amem-$w") {
                try {
                    start.await()
                    repeat(1_500) { i ->
                        val t = (w * 1_000_000L) + i * 250L
                        when ((i + w) % 9) {
                            0 -> engine.processActiveRoomSceneLabels(mapOf("Lamp" to 0.9f, "obj${i % 50}" to 0.7f), i % 3 == 0, t)
                            1 -> engine.switchRoom(rooms[i % rooms.size])
                            2 -> engine.addVocabularyEntry("w$w-$i")
                            3 -> engine.toJson()
                            4 -> engine.snapshot()
                            5 -> engine.ignoreStaticObject("static$w-${i % 60}")
                            6 -> engine.recordFalseSpeechFeedback("fp $i")
                            7 -> engine.buildAdaptiveContextHints()
                            else -> engine.filterSceneLabelsForActiveRoom(listOf("Lamp", "Person"))
                        }
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e)
                }
            }
        }
        start.countDown()
        workers.forEach { it.join() }
        failure.get()?.let { throw AssertionError("Concurrent access failed", it) }

        val restored = AdaptiveMemoryEngine.fromJson(engine.toJson())
        assertEquals(engine.toJson(), restored.toJson())
        assertTrue(engine.getVocabularyEntries().size <= AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES)
        engine.allRooms().forEach { assertTrue(it.knownStaticBackground.size <= AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM) }
    }
}
