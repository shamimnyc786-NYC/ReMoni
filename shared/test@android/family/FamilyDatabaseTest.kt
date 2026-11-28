package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.AdaptiveMemoryEngine
import com.shamim.remotemonitor.analysis.DriftFrequencyBand
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FamilyDatabaseTest {

    private val driverAndRepo = newTestRepository()
    private val driver = driverAndRepo.first
    private val repo = driverAndRepo.second

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun rooms_crud_preservesBaselinesChildrenAndTimestamp() = runBlocking {
        assertTrue(
            repo.upsertRoom(
                roomId = "bedroom",
                displayName = "Bedroom",
                baselines = mapOf(
                    DriftFrequencyBand.LOW_MID to -58f,
                    DriftFrequencyBand.MID_HIGH to -64f,
                    DriftFrequencyBand.HIGH to -70f,
                ),
                nowMs = TEST_BASE_MS,
            ),
        )
        assertTrue(repo.addStaticObject("bedroom", "Bed", TEST_BASE_MS + 1))
        assertTrue(repo.setLabelAlias("bedroom", "Chair", "Desk Chair", TEST_BASE_MS + 2))

        val room = repo.getRoom("bedroom")
        assertNotNull(room)
        assertEquals("Bedroom", room.displayName)
        assertEquals(-58f, room.acousticBaselineDb[DriftFrequencyBand.LOW_MID])
        assertEquals(-64f, room.acousticBaselineDb[DriftFrequencyBand.MID_HIGH])
        assertEquals(-70f, room.acousticBaselineDb[DriftFrequencyBand.HIGH])
        assertTrue(room.isAcousticBaselineReady)
        assertEquals(setOf("Bed"), room.knownStaticBackground)
        assertEquals(mapOf("chair" to "Desk Chair"), room.labelAliases)
        assertEquals(TEST_BASE_MS + 2, room.updatedAtUtcMs)

        // Baselines merge like the engine (partial update keeps the rest).
        assertTrue(
            repo.updateBaselines(
                "bedroom",
                mapOf(DriftFrequencyBand.LOW_MID to -50f),
                TEST_BASE_MS + 3,
            ),
        )
        val merged = repo.getRoom("bedroom")
        assertNotNull(merged)
        assertEquals(-50f, merged.acousticBaselineDb[DriftFrequencyBand.LOW_MID])
        assertEquals(-64f, merged.acousticBaselineDb[DriftFrequencyBand.MID_HIGH])

        assertNull(repo.getRoom("missing"))
        assertFalse(repo.upsertRoom("", "Blank", emptyMap()))
        assertFalse(repo.updateBaselines("missing", mapOf(DriftFrequencyBand.HIGH to -60f)))
    }

    @Test
    fun deleteRoom_refusesFinalRoom() = runBlocking {
        assertTrue(repo.upsertRoom("bedroom", "Bedroom"))
        assertTrue(repo.upsertRoom("shop", "Shop"))
        assertTrue(repo.deleteRoom("shop"))
        assertFalse(repo.deleteRoom("bedroom"))
        assertEquals(1, repo.allRooms().size)
        assertFalse(repo.deleteRoom("missing"))
    }

    @Test
    fun staticObject_humanLabelsAreRejected() = runBlocking {
        assertTrue(repo.upsertRoom("bedroom", "Bedroom"))
        // Safety invariant: humans can never become static background.
        assertFalse(repo.addStaticObject("bedroom", "Person"))
        assertFalse(repo.addStaticObject("bedroom", "Face"))
        assertFalse(repo.addStaticObject("bedroom", "Baby sleeping"))
        assertFalse(repo.addStaticObject("bedroom", "man standing"))
        assertFalse(repo.addStaticObject("bedroom", "Person 95%"))
        // Engine parity: normalization + de-dup + non-human acceptance.
        assertTrue(repo.addStaticObject("bedroom", "Sofa"))
        assertFalse(repo.addStaticObject("bedroom", "sofa 80%"))
        assertTrue(repo.addStaticObject("bedroom", "Television"))
        // "handbag" is one token, not the "hand" keyword: accepted, like the engine.
        assertTrue(repo.addStaticObject("bedroom", "handbag"))
        assertTrue(repo.removeStaticObject("bedroom", "SOFA"))
        assertFalse(repo.removeStaticObject("bedroom", "sofa"))
        val room = repo.getRoom("bedroom")
        assertNotNull(room)
        assertEquals(setOf("Television", "handbag"), room.knownStaticBackground)
    }

    @Test
    fun staticObject_capEvictsOldest() = runBlocking {
        assertTrue(repo.upsertRoom("shop", "Shop"))
        repeat(AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM + 1) { i ->
            assertTrue(repo.addStaticObject("shop", "obj$i", TEST_BASE_MS + i))
        }
        val room = repo.getRoom("shop")
        assertNotNull(room)
        assertEquals(AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM, room.knownStaticBackground.size)
        assertFalse("obj0" in room.knownStaticBackground)
        assertTrue("obj${AdaptiveMemoryEngine.MAX_STATIC_OBJECTS_PER_ROOM}" in room.knownStaticBackground)
    }

    @Test
    fun resetRoomMemory_clearsRoomKeepsGlobal() = runBlocking {
        assertTrue(repo.upsertRoom("bedroom", "Bedroom", mapOf(DriftFrequencyBand.HIGH to -70f)))
        assertTrue(repo.addStaticObject("bedroom", "Bed"))
        assertTrue(repo.setLabelAlias("bedroom", "Chair", "Desk Chair"))
        assertTrue(repo.addVocabularyEntry("শামীম"))
        assertTrue(repo.resetRoomMemory("bedroom", TEST_BASE_MS + 9))

        val room = repo.getRoom("bedroom")
        assertNotNull(room)
        assertTrue(room.acousticBaselineDb.isEmpty())
        assertTrue(room.knownStaticBackground.isEmpty())
        assertTrue(room.labelAliases.isEmpty())
        assertEquals(TEST_BASE_MS + 9, room.updatedAtUtcMs)
        assertEquals(1, repo.getVocabularyEntries().size)
        assertFalse(repo.resetRoomMemory("missing"))
    }

    @Test
    fun vocabulary_bilingualCrudAndCap() = runBlocking {
        assertTrue(repo.addVocabularyEntry("Shamim", "shameem", "name", TEST_BASE_MS - 30))
        assertTrue(repo.addVocabularyEntry("শামীম", "shameem", "Shamim", TEST_BASE_MS - 20))
        assertTrue(repo.addVocabularyEntry("আম্মু", "ammu", "Mom", TEST_BASE_MS - 10))
        val entries = repo.getVocabularyEntries()
        assertEquals(3, entries.size)
        val bengali = entries.first { it.term == "আম্মু" }
        assertEquals("ammu", bengali.mistakenAs)
        assertEquals("Mom", bengali.translationHint)

        assertTrue(repo.removeVocabularyEntry("shamim"))
        assertFalse(repo.removeVocabularyEntry("shamim"))
        assertEquals(2, repo.getVocabularyEntries().size)

        repeat(AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES) { i ->
            repo.addVocabularyEntry("term$i", nowMs = TEST_BASE_MS + i)
        }
        val capped = repo.getVocabularyEntries()
        assertEquals(AdaptiveMemoryEngine.MAX_VOCABULARY_ENTRIES, capped.size)
        // Oldest ("শামীম", addedAt 0-ish) evicted first.
        assertTrue(capped.none { it.term == "শামীম" })
    }

    @Test
    fun falseSpeech_dedupCountsAndCaps() = runBlocking {
        repo.recordFalseSpeechFeedback("TV laugh track")
        repo.recordFalseSpeechFeedback("tv LAUGH track")
        repo.recordFalseSpeechFeedback("   ")
        assertEquals(
            listOf("tv LAUGH track"),
            repo.getFalseSpeechSamples(),
        )
        // Counter increments even for the blank snippet, like the engine.
        assertEquals(3, repo.getCounter(FamilyInteractionRepository.COUNTER_FALSE_SPEECH))

        repeat(AdaptiveMemoryEngine.MAX_FALSE_SPEECH_SAMPLES + 5) { i ->
            repo.recordFalseSpeechFeedback("sample $i", TEST_BASE_MS + i)
        }
        val samples = repo.getFalseSpeechSamples()
        assertEquals(AdaptiveMemoryEngine.MAX_FALSE_SPEECH_SAMPLES, samples.size)
        assertFalse("tv LAUGH track" in samples)
        assertTrue("sample ${AdaptiveMemoryEngine.MAX_FALSE_SPEECH_SAMPLES + 4}" in samples)
    }

    @Test
    fun countersAndMeta_roundTrip() = runBlocking {
        repo.recordCorroboratedEvent()
        repo.recordCorroboratedEvent()
        repo.recordSpeakerRefinement()
        assertEquals(2, repo.getCounter(FamilyInteractionRepository.COUNTER_CORROBORATED))
        assertEquals(1, repo.getCounter(FamilyInteractionRepository.COUNTER_SPEAKER_REFINEMENTS))
        assertEquals(0, repo.getCounter("missing_counter"))

        repo.setCounter(FamilyInteractionRepository.COUNTER_CORROBORATED, 41)
        assertEquals(41, repo.getCounter(FamilyInteractionRepository.COUNTER_CORROBORATED))

        assertNull(repo.getActiveRoomId())
        repo.setActiveRoomId("living_room")
        assertEquals("living_room", repo.getActiveRoomId())
        repo.setMeta("custom_key", "custom_value")
        assertEquals("custom_value", repo.getMeta("custom_key"))
    }

    @Test
    fun members_crudAndAliases() = runBlocking {
        val created = repo.createMember("Mom", MemberRole.PARENT, listOf("আম্মু", "Ammu"))
        assertNotNull(created)
        assertTrue(created.memberId.isNotBlank())
        assertNull(repo.createMember("   ", MemberRole.GUEST))

        val fetched = repo.getMember(created.memberId)
        assertNotNull(fetched)
        assertEquals(listOf("আম্মু", "Ammu"), fetched.aliases)
        assertEquals(MemberRole.PARENT, fetched.role)

        assertTrue(repo.updateMember(created.memberId, displayName = "Mother", role = MemberRole.ELDER))
        assertEquals("Mother", repo.getMember(created.memberId)?.displayName)
        assertEquals(MemberRole.ELDER, repo.getMember(created.memberId)?.role)
        assertFalse(repo.updateMember("missing", displayName = "Ghost"))
        assertFalse(repo.updateMember(created.memberId, displayName = "  "))

        assertEquals(1, repo.allMembers().size)
        assertTrue(repo.deleteMember(created.memberId))
        assertFalse(repo.deleteMember(created.memberId))
        assertEquals(0, repo.allMembers().size)
    }

    @Test
    fun upsertRoom_withForeignKeysOn_preservesStaticObjectsAndAliases() = runBlocking {
        driver.execute(null, "PRAGMA foreign_keys = ON;", 0)
        assertTrue(repo.upsertRoom("living_room", "Living Room", nowMs = TEST_BASE_MS))
        assertTrue(repo.addStaticObject("living_room", "Couch", TEST_BASE_MS + 1))
        assertTrue(repo.setLabelAlias("living_room", "Couch", "Main Sofa", TEST_BASE_MS + 2))

        // Re-upserting the same room must NOT cascade-delete child rows under PRAGMA foreign_keys = ON.
        assertTrue(repo.upsertRoom("living_room", "Family Living Room", nowMs = TEST_BASE_MS + 10))
        val updated = repo.getRoom("living_room")
        assertNotNull(updated)
        assertEquals("Family Living Room", updated.displayName)
        assertEquals(setOf("Couch"), updated.knownStaticBackground)
        assertEquals(mapOf("couch" to "Main Sofa"), updated.labelAliases)
    }

    @Test
    fun enrollTemplate_evictionRecordsDeletedTemplateTombstone() = runBlocking {
        driver.execute(null, "PRAGMA foreign_keys = ON;", 0)
        val member = repo.createMember("Dad", MemberRole.PARENT, nowMs = TEST_BASE_MS)!!
        val emb = FloatArray(16) { i -> if (i == 0) 1f else 0f }
        // Enroll MAX_TEMPLATES_PER_MEMBER_MODALITY + 1 templates so the worst one is evicted.
        repeat(FamilyInteractionRepository.MAX_TEMPLATES_PER_MEMBER_MODALITY + 1) { idx ->
            val quality = 0.55f + (idx * 0.02f).coerceAtMost(0.4f)
            val result = repo.enrollTemplate(
                memberId = member.memberId,
                modality = BiometricModality.VOICE_SPEAKER,
                embedding = emb,
                qualityScore = quality,
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                sourceConfidence = 0.95f,
                vadPeakProb = 0.9f,
                nowMs = TEST_BASE_MS + idx * 10L,
            )
            assertTrue(result is EnrollmentResult.Enrolled)
        }
        assertEquals(
            FamilyInteractionRepository.MAX_TEMPLATES_PER_MEMBER_MODALITY,
            repo.countTemplates(member.memberId, BiometricModality.VOICE_SPEAKER),
        )
        assertTrue(
            repo.templateTombstonesSince(0L).isNotEmpty(),
            "Evicting worst biometric template must record a deleted_templates tombstone for sync",
        )
    }
}
