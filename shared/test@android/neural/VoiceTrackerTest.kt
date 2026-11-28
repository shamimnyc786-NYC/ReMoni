package com.shamim.remotemonitor.neural

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.EnrollmentResult
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.MemberRole
import com.shamim.remotemonitor.family.db.FamilyDatabase
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class VoiceTrackerTest {

    private val drivers = ArrayList<JdbcSqliteDriver>()

    @AfterTest
    fun tearDown() {
        drivers.forEach { runCatching { it.close() } }
        drivers.clear()
    }

    private fun newRepo(): FamilyInteractionRepository {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        drivers.add(driver)
        FamilyDatabase.Schema.create(driver)
        return FamilyInteractionRepository(FamilyDatabase(driver))
    }

    private fun voiceLike(f0Hz: Double, durationSec: Double, sampleRate: Int = 16_000): ShortArray {
        val n = (durationSec * sampleRate).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val env = 0.5 + 0.5 * sin(2.0 * PI * 3.0 * t)
            val wave = sin(2.0 * PI * f0Hz * t) +
                0.4 * sin(2.0 * PI * f0Hz * 2.0 * t) +
                0.2 * sin(2.0 * PI * f0Hz * 3.0 * t)
            (env * wave * 12000.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private suspend fun feedChunks(
        tracker: VoiceObservationTracker,
        pcm: ShortArray,
        startMs: Long,
    ): List<VoiceObservation> {
        val out = ArrayList<VoiceObservation>()
        var offset = 0
        var nowMs = startMs
        while (offset < pcm.size) {
            val end = minOf(pcm.size, offset + 1280)
            out.addAll(tracker.observeChunk(pcm.copyOfRange(offset, end), nowMs))
            offset = end
            nowMs += 80
        }
        return out
    }

    @Test
    fun speechUtterance_emitsNamedObservation() = runBlocking {
        val repo = newRepo()
        val speech = voiceLike(130.0, 1.0)
        val emb = HeuristicSpeakerEmbedding().extractEmbedding(speech, 16_000)
        assertNotNull(emb)
        val member = repo.createMember("Mom", MemberRole.PARENT)!!
        assertTrue(
            repo.enrollTemplate(
                memberId = member.memberId,
                modality = BiometricModality.VOICE_SPEAKER,
                embedding = emb,
                qualityScore = 0.9f,
                sourceType = AudioSourceType.LIVE_PERSON,
                sourceConfidence = 0.95f,
                vadPeakProb = 0.9f,
            ) is EnrollmentResult.Enrolled,
        )

        val tracker = VoiceObservationTracker(repo, HeuristicSpeakerEmbedding())
        val found = ArrayList<VoiceObservation>()
        // Leading silence lets the VAD noise floor calibrate, as in live streams.
        feedChunks(tracker, ShortArray(16_000), 1_700_000_000_000L)
        found.addAll(feedChunks(tracker, speech, 1_700_000_001_000L))
        found.addAll(feedChunks(tracker, ShortArray(32_000), 1_700_000_002_000L))

        assertTrue(found.isNotEmpty())
        val named = found.first { it.memberId == member.memberId }
        assertEquals(AudioSourceType.LIVE_PERSON, named.sourceType)
        assertTrue(named.similarity > 0.8f)
        assertTrue(named.vadPeakProb > 0.3f)
        assertTrue(named.embedding.isNotEmpty())
    }

    @Test
    fun silenceOnly_emitsNothing() = runBlocking {
        val tracker = VoiceObservationTracker(newRepo(), HeuristicSpeakerEmbedding())
        val found = feedChunks(tracker, ShortArray(32_000), 1_700_000_000_000L)
        assertTrue(found.isEmpty())
    }

    @Test
    fun reset_clearsPartialUtterance() = runBlocking {
        val tracker = VoiceObservationTracker(newRepo(), HeuristicSpeakerEmbedding())
        val partial = feedChunks(tracker, voiceLike(130.0, 0.5), 1_700_000_000_000L)
        assertTrue(partial.isEmpty())
        tracker.reset()
        val after = feedChunks(tracker, ShortArray(16_000), 1_700_000_001_000L)
        assertTrue(after.isEmpty())
    }

    @Test
    fun unmatchedSpeaker_clusterLabelPresent() = runBlocking {
        val tracker = VoiceObservationTracker(newRepo(), HeuristicSpeakerEmbedding())
        val found = ArrayList<VoiceObservation>()
        feedChunks(tracker, ShortArray(16_000), 1_700_000_000_000L)
        found.addAll(feedChunks(tracker, voiceLike(150.0, 1.0), 1_700_000_001_000L))
        found.addAll(feedChunks(tracker, ShortArray(32_000), 1_700_000_002_000L))
        assertTrue(found.isNotEmpty())
        assertTrue(found.all { it.memberId == null })
        assertTrue(found.all { it.clusterLabel.startsWith("NEURAL_S") })
        assertTrue(found.all { it.embedding.isNotEmpty() })
    }
}
