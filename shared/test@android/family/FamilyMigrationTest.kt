package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.AdaptiveMemoryEngine
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.DriftFrequencyBand
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FamilyMigrationTest {

    private val driverAndRepo = newTestRepository()
    private val driver = driverAndRepo.first
    private val repo = driverAndRepo.second

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private fun buildRichEngine(): AdaptiveMemoryEngine {
        val engine = AdaptiveMemoryEngine()
        engine.updateActiveRoomBaseline(
            mapOf(
                DriftFrequencyBand.LOW_MID to -58f,
                DriftFrequencyBand.MID_HIGH to -64f,
                DriftFrequencyBand.HIGH to -70f,
            ),
            TEST_BASE_MS,
        )
        engine.ignoreStaticObject("Bed", TEST_BASE_MS + 1)
        engine.setLabelAlias("Chair", "Desk Chair", TEST_BASE_MS + 2)
        engine.addVocabularyEntry("Shamim", "shameem", "name", TEST_BASE_MS + 3)
        engine.addVocabularyEntry("শামীম", "shameem", "Shamim", TEST_BASE_MS + 4)
        engine.recordFalseSpeechFeedback("TV laugh track")
        engine.recordFalseSpeechFeedback("tv LAUGH track")
        engine.recordSpeakerRefinement()
        engine.recordSpeakerRefinement()
        engine.recordSpeakerRefinement()

        val summary = MotionSceneSummary(
            activeTrackCount = 1,
            regions = listOf(
                TrackedRegion(
                    id = 1,
                    kind = "person",
                    label = "Person",
                    confidence = 0.9f,
                    left = 0f,
                    top = 0f,
                    right = 1f,
                    bottom = 1f,
                ),
            ),
        )
        val verdict = engine.corroborateEvent(
            sourceType = AudioSourceType.LIVE_PERSON,
            baseConfidence = 0.8f,
            audioTimestampMs = TEST_BASE_MS,
            latestMotionSummary = summary,
            lastMotionTimestampMs = TEST_BASE_MS,
        )
        assertTrue(verdict.corroborated)

        engine.switchRoom(AdaptiveMemoryEngine.DEFAULT_ROOM_LIVING_ROOM)
        engine.ignoreStaticObject("Television", TEST_BASE_MS + 5)
        engine.createRoom("Nursery", TEST_BASE_MS + 6)
        return engine
    }

    @Test
    fun migrateRichJson_restoresEverything() = runBlocking {
        val engine = buildRichEngine()
        val report = repo.migrateLegacyJsonIfNeeded(engine.toJson())

        assertFalse(report.alreadyMigrated)
        assertEquals(4, report.migratedRooms)
        assertEquals(2, report.migratedStaticObjects)
        assertEquals(1, report.migratedAliases)
        assertEquals(2, report.migratedVocabulary)
        assertEquals(1, report.migratedFalseSamples)
        assertTrue(report.countersRestored)

        val bedroom = repo.getRoom("bedroom")
        assertNotNull(bedroom)
        assertEquals(-58f, bedroom.acousticBaselineDb[DriftFrequencyBand.LOW_MID])
        assertEquals(-64f, bedroom.acousticBaselineDb[DriftFrequencyBand.MID_HIGH])
        assertEquals(-70f, bedroom.acousticBaselineDb[DriftFrequencyBand.HIGH])
        assertTrue(bedroom.isAcousticBaselineReady)
        assertEquals(setOf("Bed"), bedroom.knownStaticBackground)
        assertEquals(mapOf("chair" to "Desk Chair"), bedroom.labelAliases)

        assertEquals(setOf("Television"), repo.getRoom("living_room")?.knownStaticBackground)
        assertEquals("Nursery", repo.getRoom("nursery")?.displayName)
        assertEquals("nursery", repo.getActiveRoomId())

        val vocab = repo.getVocabularyEntries().associateBy { it.term }
        assertEquals("shameem", vocab["শামীম"]?.mistakenAs)
        assertEquals("Shamim", vocab["শামীম"]?.translationHint)
        assertEquals(TEST_BASE_MS + 4, vocab["শামীম"]?.addedAtUtcMs)
        assertEquals(listOf("tv LAUGH track"), repo.getFalseSpeechSamples())

        assertEquals(1, repo.getCounter(FamilyInteractionRepository.COUNTER_CORROBORATED))
        assertEquals(2, repo.getCounter(FamilyInteractionRepository.COUNTER_FALSE_SPEECH))
        assertEquals(3, repo.getCounter(FamilyInteractionRepository.COUNTER_SPEAKER_REFINEMENTS))
    }

    @Test
    fun migrateIsIdempotent() = runBlocking {
        val engine = buildRichEngine()
        val first = repo.migrateLegacyJsonIfNeeded(engine.toJson())
        assertFalse(first.alreadyMigrated)
        val exportAfterFirst = repo.exportLegacyJson()

        val second = repo.migrateLegacyJsonIfNeeded(engine.toJson())
        assertTrue(second.alreadyMigrated)
        assertEquals(0, second.migratedRooms)
        assertEquals(exportAfterFirst, repo.exportLegacyJson())
    }

    @Test
    fun migrateBlankAndMalformedJson_completesEmpty() = runBlocking {
        val blank = repo.migrateLegacyJsonIfNeeded("")
        assertFalse(blank.alreadyMigrated)
        assertEquals(0, blank.migratedRooms)
        assertFalse(blank.countersRestored)

        // A fresh DB marks the (empty) migration complete; malformed input on a
        // second repo behaves the same without throwing.
        val (driver2, repo2) = newTestRepository()
        try {
            val malformed = repo2.migrateLegacyJsonIfNeeded("{not valid json!!!")
            assertFalse(malformed.alreadyMigrated)
            assertEquals(0, malformed.migratedRooms)
            assertTrue(repo2.migrateLegacyJsonIfNeeded("").alreadyMigrated)
        } finally {
            driver2.close()
        }
    }

    @Test
    fun exportJson_roundTripsThroughEngineWithoutLoss() = runBlocking {
        val engine = buildRichEngine()
        repo.migrateLegacyJsonIfNeeded(engine.toJson())
        val exported = repo.exportLegacyJson()
        val restored = AdaptiveMemoryEngine.fromJson(exported).snapshot()
        val original = engine.snapshot()

        assertEquals(original.activeRoomId, restored.activeRoomId)
        assertEquals(
            original.rooms.associateBy { it.roomId },
            restored.rooms.associateBy { it.roomId },
        )
        assertEquals(
            original.vocabulary.associateBy { it.term },
            restored.vocabulary.associateBy { it.term },
        )
        assertEquals(original.corroboratedEventsCount, restored.corroboratedEventsCount)
        assertEquals(original.falseSpeechFeedbackCount, restored.falseSpeechFeedbackCount)
        assertEquals(original.speakerRefinementsCount, restored.speakerRefinementsCount)

        // Samples are not in the snapshot; assert their presence in the export.
        assertTrue(exported.contains("tv LAUGH track"))
        assertTrue(exported.contains("Bed"))
        assertTrue(exported.contains("Desk Chair"))
        assertTrue(exported.contains("শামীম"))
    }
}
