package com.shamim.remotemonitor.neural

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.EdgeType
import com.shamim.remotemonitor.family.EnrollmentResult
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.InteractionType
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.family.RecognitionSource
import com.shamim.remotemonitor.family.db.FamilyDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FusionLoggerTest {

    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
        FamilyDatabase.Schema.create(it)
    }
    private val repo = FamilyInteractionRepository(FamilyDatabase(driver))
    private val logger = FusionSessionLogger(repo)

    private val embA = FloatArray(20) { i -> if (i < 10) 1f else 0f }
    private val embB = FloatArray(20) { i -> if (i < 10) 0f else 1f }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private suspend fun enrolledMember(name: String, emb: FloatArray): String {
        val member = repo.createMember(name, MemberRole.PARENT)!!
        val result = repo.enrollTemplate(
            memberId = member.memberId,
            modality = BiometricModality.VOICE_SPEAKER,
            embedding = emb,
            qualityScore = 0.9f,
            sourceType = AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.95f,
            vadPeakProb = 0.9f,
        )
        assertTrue(result is EnrollmentResult.Enrolled)
        return member.memberId
    }

    private fun voiceObs(memberId: String?, startMs: Long, emb: FloatArray) = VoiceObservation(
        memberId = memberId,
        clusterLabel = "NEURAL_S1",
        similarity = 0.95f,
        sourceType = AudioSourceType.LIVE_PERSON,
        sourceConfidence = 0.95f,
        vadPeakProb = 0.9f,
        startMs = startMs,
        endMs = startMs + 1000,
        embedding = emb,
        backend = EmbeddingBackend.HEURISTIC,
    )

    @Test
    fun voiceObservation_opensVoiceSession() = runBlocking {
        val mom = enrolledMember("Mom", embA)
        logger.onVoiceObservation(voiceObs(mom, 10_000L, embA))
        val session = repo.openSessionFor(mom)
        assertNotNull(session)
        assertEquals(RecognitionSource.VOICE, session.recognitionSource)
        assertEquals(0.95f, session.confidence)
    }

    @Test
    fun avFlow_upgradesSessionAndEnrollsTemplate() = runBlocking {
        val mom = enrolledMember("Mom", embA)
        assertEquals(1, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))

        logger.onVoiceObservation(voiceObs(mom, 10_000L, embA))
        val events = logger.onFaceReport(mom, 11_000L, 0.9f)
        assertEquals(1, events.filterIsInstance<FusionEvent.AudioVisualCorroborated>().size)

        val session = repo.openSessionFor(mom)
        assertNotNull(session)
        assertEquals(RecognitionSource.AUDIO_VISUAL, session.recognitionSource)
        assertEquals(2, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
    }

    @Test
    fun conversation_createsInteractionWithEdges() = runBlocking {
        val mom = enrolledMember("Mom", embA)
        val dad = enrolledMember("Dad", embB)
        logger.onVoiceObservation(voiceObs(mom, 10_000L, embA))
        logger.onVoiceObservation(voiceObs(dad, 12_000L, embB))

        val interactions = repo.recentInteractions(10)
        assertEquals(1, interactions.size)
        assertEquals(InteractionType.CONVERSATION, interactions[0].interactionType)
        assertTrue(interactions[0].corroborated)

        val participants = repo.participantsFor(interactions[0].interactionId)
        assertEquals(setOf(mom, dad), participants.map { it.memberId }.toSet())

        val dayMs = FamilyInteractionRepository.DAY_MS
        val dayStart = (10_000L / dayMs) * dayMs
        val cells = repo.interactionMatrix(dayStart, dayStart + dayMs)
        val pairs = cells.filter { it.edgeType == EdgeType.SPOKE_TO }
            .map { it.fromMemberId to it.toMemberId }.toSet()
        assertTrue((mom to dad) in pairs)
        assertTrue((dad to mom) in pairs)
    }

    @Test
    fun tvMedia_observationOpensNoSession() = runBlocking {
        val mom = enrolledMember("Mom", embA)
        val tvObs = voiceObs(mom, 10_000L, embA).copy(sourceType = AudioSourceType.TV_MEDIA)
        logger.onVoiceObservation(tvObs)
        assertNull(repo.openSessionFor(mom))
        assertEquals(1, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
    }
}
