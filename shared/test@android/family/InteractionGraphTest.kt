package com.shamim.remotemonitor.family

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class InteractionGraphTest {

    private val driverAndRepo = newTestRepository()
    private val driver = driverAndRepo.first
    private val repo = driverAndRepo.second

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private suspend fun createMember(name: String): String =
        repo.createMember(name, MemberRole.PARENT)!!.memberId

    @Test
    fun presence_openExtendClose() = runBlocking {
        val mom = createMember("Mom")
        assertNull(repo.openSession("missing-member"))

        val first = repo.openSession(mom, roomId = "bedroom", trackId = "t1", nowMs = TEST_BASE_MS)
        assertNotNull(first)
        assertTrue(first.isOpen)

        // Extend-by-continuity: still one open session.
        val again = repo.openSession(mom, roomId = "shop", nowMs = TEST_BASE_MS + 10)
        assertEquals(first.sessionId, again?.sessionId)

        assertTrue(repo.closeSession(first.sessionId, TEST_BASE_MS + 100))
        assertFalse(repo.closeSession(first.sessionId))
        assertFalse(repo.closeSession("missing"))
        assertNull(repo.openSessionFor(mom))

        val second = repo.openSession(mom, nowMs = TEST_BASE_MS + 200)
        assertNotNull(second)
        assertTrue(second.sessionId != first.sessionId)
        assertEquals(2, repo.sessionsForMember(mom).size)

        // Stale sweep closes sessions opened before the cutoff.
        assertEquals(1, repo.closeStaleSessions(TEST_BASE_MS + 50_000, TEST_BASE_MS + 60_000))
        assertNull(repo.openSessionFor(mom))
        assertEquals(0, repo.closeStaleSessions(TEST_BASE_MS + 70_000, TEST_BASE_MS + 80_000))
    }

    @Test
    fun interaction_participantsAccumulateAndEdgesLogged() = runBlocking {
        val mom = createMember("Mom")
        val dad = createMember("Dad")
        val started = repo.startInteraction(
            roomId = "living_room",
            interactionType = InteractionType.CONVERSATION,
        )
        assertEquals(InteractionType.CONVERSATION, started.interactionType)

        assertTrue(repo.addParticipant(started.interactionId, mom, ParticipantRole.SPEAKER, 2, 1000))
        assertTrue(repo.addParticipant(started.interactionId, mom, ParticipantRole.SPEAKER, 3, 500))
        assertTrue(repo.addParticipant(started.interactionId, dad, ParticipantRole.LISTENER, 1, 200))
        assertFalse(repo.addParticipant("missing", mom, ParticipantRole.SPEAKER))
        assertFalse(repo.addParticipant(started.interactionId, "missing", ParticipantRole.SPEAKER))

        val participants = repo.participantsFor(started.interactionId)
        assertEquals(2, participants.size)
        val speaker = participants.first { it.memberId == mom }
        assertEquals(5, speaker.turnCount)
        assertEquals(1500L, speaker.speakingMs)

        val edge = repo.logEdge(mom, dad, started.interactionId, "living_room", EdgeType.SPOKE_TO, 2.0)
        assertNotNull(edge)
        assertNotNull(repo.logEdge(dad, mom, started.interactionId, null, EdgeType.SPOKE_TO))
        assertNull(repo.logEdge(mom, "missing", started.interactionId))
        assertNull(repo.logEdge(mom, dad, "missing-interaction"))
        assertEquals(2, repo.edgesFor(started.interactionId).size)

        assertTrue(
            repo.finishInteraction(
                started.interactionId,
                summaryText = "Evening chat",
                transcriptText = "Mom took her morning medicine",
            ),
        )
        assertTrue(repo.setInteractionCorroborated(started.interactionId, corroborated = true))
        val finished = repo.getInteraction(started.interactionId)
        assertNotNull(finished)
        assertEquals("Evening chat", finished.summaryText)
        assertEquals("Mom took her morning medicine", finished.transcriptText)
        assertTrue(finished.corroborated)
        assertFalse(repo.finishInteraction("missing"))

        assertTrue(repo.deleteInteraction(started.interactionId))
        assertFalse(repo.deleteInteraction(started.interactionId))
        assertTrue(repo.participantsFor(started.interactionId).isEmpty())
        assertTrue(repo.edgesFor(started.interactionId).isEmpty())
    }

    @Test
    fun fts_bilingualSearchFindsBothLanguages() = runBlocking {
        val english = repo.startInteraction(roomId = "bedroom")
        repo.finishInteraction(english.interactionId, transcriptText = "Mom took her morning medicine")
        val bengali = repo.startInteraction(roomId = "bedroom")
        repo.finishInteraction(bengali.interactionId, transcriptText = "আম্মু ওষুধ খেয়েছে")
        val summaryOnly = repo.startInteraction(roomId = "shop")
        repo.finishInteraction(summaryOnly.interactionId, summaryText = "Evening checkin")

        assertEquals(
            listOf(english.interactionId),
            repo.searchTranscripts("medicine").map { it.interactionId },
        )
        assertEquals(
            listOf(bengali.interactionId),
            repo.searchTranscripts("ওষুধ").map { it.interactionId },
        )
        assertEquals(
            listOf(summaryOnly.interactionId),
            repo.searchTranscripts("checkin").map { it.interactionId },
        )
        assertTrue(repo.searchTranscripts("zzzznomatch").isEmpty())
        assertTrue(repo.searchTranscripts("").isEmpty())
        assertTrue(repo.searchTranscripts("   ").isEmpty())

        // Hostile input stays valid MATCH syntax and throws nothing.
        assertTrue(repo.searchTranscripts("\" OR 1=1 --").isEmpty())
        assertTrue(repo.searchTranscripts("medicine) OR (zzzznomatch").isEmpty())

        // Update trigger: old terms drop out, new terms become searchable.
        repo.finishInteraction(english.interactionId, transcriptText = "Dad went for a walk")
        assertTrue(repo.searchTranscripts("medicine").isEmpty())
        assertEquals(
            listOf(english.interactionId),
            repo.searchTranscripts("walk").map { it.interactionId },
        )

        // Delete trigger: removed rows leave the index.
        assertTrue(repo.deleteInteraction(bengali.interactionId))
        assertTrue(repo.searchTranscripts("ওষুধ").isEmpty())
    }

    @Test
    fun matrix_aggregatesByDayAndPair() = runBlocking {
        val mom = createMember("Mom")
        val dad = createMember("Dad")
        val dayMs = FamilyInteractionRepository.DAY_MS
        val day0 = (TEST_BASE_MS / dayMs) * dayMs
        val day1 = day0 + dayMs

        repo.logEdge(mom, dad, edgeType = EdgeType.SPOKE_TO, weight = 1.0, timestampMs = day0 + 1000)
        repo.logEdge(mom, dad, edgeType = EdgeType.SPOKE_TO, weight = 2.0, timestampMs = day0 + 2000)
        repo.logEdge(dad, mom, edgeType = EdgeType.SPOKE_TO, weight = 1.0, timestampMs = day0 + 3000)
        repo.logEdge(mom, dad, edgeType = EdgeType.CO_PRESENT_WITH, weight = 1.5, timestampMs = day1 + 1000)

        val cells = repo.interactionMatrix(day0, day1 + dayMs).toSet()
        assertEquals(
            setOf(
                InteractionMatrixCell(day0, mom, dad, EdgeType.SPOKE_TO, 3.0, 2),
                InteractionMatrixCell(day0, dad, mom, EdgeType.SPOKE_TO, 1.0, 1),
                InteractionMatrixCell(day1, mom, dad, EdgeType.CO_PRESENT_WITH, 1.5, 1),
            ),
            cells,
        )
        assertTrue(repo.interactionMatrix(day1 + dayMs, day1 + (2 * dayMs)).isEmpty())
    }

    @Test
    fun ttlPruning_clearsLinksKeepsMetadata() = runBlocking {
        val now = TEST_BASE_MS + (30 * FamilyInteractionRepository.DAY_MS)
        val old = repo.startInteraction(
            roomId = "shop",
            forensicSegmentId = "seg-old",
            nowMs = now - 10 * FamilyInteractionRepository.DAY_MS,
        )
        repo.finishInteraction(old.interactionId, summaryText = "Old summary", transcriptText = "Old words")
        val recent = repo.startInteraction(
            roomId = "shop",
            forensicSegmentId = "seg-new",
            nowMs = now - FamilyInteractionRepository.DAY_MS,
        )
        repo.finishInteraction(recent.interactionId, summaryText = "New summary", transcriptText = "New words")

        assertEquals(1, repo.pruneStaleForensicLinks(ttlDays = 7, nowMs = now))

        val pruned = repo.getInteraction(old.interactionId)
        assertNotNull(pruned)
        assertNull(pruned.forensicSegmentId)
        assertEquals("Old summary", pruned.summaryText)
        assertEquals("Old words", pruned.transcriptText)

        assertEquals("seg-new", repo.getInteraction(recent.interactionId)?.forensicSegmentId)
        assertEquals(0, repo.pruneStaleForensicLinks(ttlDays = 7, nowMs = now))
    }

    @Test
    fun concurrentWrites_stayConsistent() = runBlocking {
        val members = listOf(createMember("A"), createMember("B"), createMember("C"), createMember("D"))
        val embedding = halfHalfEmbedding(firstHalf = 1f, secondHalf = 0f)

        val counterJobs = (0 until 100).map {
            launch(Dispatchers.Default) { repo.recordSpeakerRefinement() }
        }
        val enrollJobs = members.flatMap { memberId ->
            (0 until 15).map { i ->
                launch(Dispatchers.Default) {
                    repo.enrollPassing(memberId, embedding, quality = 0.5f + i * 0.01f)
                }
            }
        }
        (counterJobs + enrollJobs).joinAll()

        assertEquals(100, repo.getCounter(FamilyInteractionRepository.COUNTER_SPEAKER_REFINEMENTS))
        members.forEach { memberId ->
            assertEquals(
                15,
                repo.countTemplates(memberId, BiometricModality.VOICE_SPEAKER),
                "member $memberId template count",
            )
        }
    }

    @Test
    fun onTranscriptSaved_triggeredOnFinishAndApply() = runBlocking {
        var callbackCalled = false
        var lastTs = 0L
        var lastRoom: String? = null
        var lastSummary = ""
        var lastTranscript = ""

        repo.onTranscriptSaved = { tsMs, roomId, summary, transcript ->
            callbackCalled = true
            lastTs = tsMs
            lastRoom = roomId
            lastSummary = summary
            lastTranscript = transcript
        }

        val interaction = repo.startInteraction(roomId = "living_room")
        repo.finishInteraction(
            interactionId = interaction.interactionId,
            summaryText = "Summary test",
            transcriptText = "Transcript test",
            nowMs = 12345L,
        )

        assertTrue(callbackCalled)
        assertEquals(12345L, lastTs)
        assertEquals("living_room", lastRoom)
        assertEquals("Summary test", lastSummary)
        assertEquals("Transcript test", lastTranscript)

        callbackCalled = false
        val syncInteraction = SyncInteraction(
            interactionId = "remote-1",
            roomId = "bedroom",
            startedAtMs = 1000L,
            endedAtMs = 2000L,
            interactionType = "CONVERSATION",
            summaryText = "Remote summary",
            transcriptText = "Remote transcript",
            updatedAtMs = 3000L,
        )
        repo.applyRemoteInteraction(syncInteraction)

        assertTrue(callbackCalled)
        assertEquals(2000L, lastTs)
        assertEquals("bedroom", lastRoom)
        assertEquals("Remote summary", lastSummary)
        assertEquals("Remote transcript", lastTranscript)

        // Metadata-only remote sync with unchanged transcript text must not re-fire digest callback
        callbackCalled = false
        repo.applyRemoteInteraction(syncInteraction.copy(updatedAtMs = 4000L))
        assertTrue(!callbackCalled)
    }

    @Test
    fun boundedHistoryPruningAndPresenceSessionFkGuardEnforced() = runBlocking {
        // 1. Remote presence session for non-existent member must return false instead of throwing FK violation
        val orphanSession = SyncPresenceSession(
            sessionId = "sess-orphan",
            memberId = "missing-member-id",
            roomId = "bedroom",
            trackId = null,
            enteredAtMs = 1_000L,
            exitedAtMs = 2_000L,
            updatedAtMs = 2_000L,
        )
        assertEquals(expected = false, actual = repo.applyRemotePresenceSession(orphanSession))

        // 2. Bounded interaction retention prunes oldest interactions + FTS entries cleanly
        for (idx in 1..6) {
            val created = repo.startInteraction(roomId = "bedroom", nowMs = idx * 1_000L)
            repo.finishInteraction(
                interactionId = created.interactionId,
                endedMs = idx * 1_000L + 500L,
                summaryText = "Turn $idx",
                transcriptText = "বাক্য $idx",
                nowMs = idx * 1_000L + 500L,
            )
        }
        val pruned = repo.pruneBoundedHistory(maxInteractions = 3, maxClosedSessions = 3)
        assertEquals(3, pruned)
        val remaining = repo.recentInteractions(limit = 10)
        assertEquals(3, remaining.size)
        assertTrue(remaining.all { it.startedAtMs >= 4_000L })

        // 3. Tombstone pruning includes deleted_interactions and deleted_rooms
        repo.applyRemoteInteractionDelete("deleted-int-1", deletedAtMs = 500L)
        repo.applyRemoteRoomDelete("deleted-room-1", deletedAtMs = 500L)
        val prunedTombs = repo.pruneTombstones(olderThanMs = 1_000L)
        assertTrue(prunedTombs >= 2)
    }
}
