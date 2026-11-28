package com.shamim.remotemonitor.family

import com.shamim.remotemonitor.analysis.AudioSourceType
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class BiometricMatchingTest {

    private val driverAndRepo = newTestRepository()
    private val driver = driverAndRepo.first
    private val repo = driverAndRepo.second

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private val vectorA = halfHalfEmbedding(firstHalf = 1f, secondHalf = 0f)
    private val vectorB = halfHalfEmbedding(firstHalf = 0f, secondHalf = 1f)

    private suspend fun createMember(name: String): String =
        repo.createMember(name, MemberRole.PARENT)!!.memberId

    @Test
    fun enrollLivePerson_acceptsAndMatches() = runBlocking {
        val mom = createMember("Mom")
        val dad = createMember("Dad")

        val enrolled = repo.enrollPassing(mom, vectorA, quality = 0.9f)
        assertTrue(enrolled is EnrollmentResult.Enrolled)
        assertTrue(repo.enrollPassing(dad, vectorB) is EnrollmentResult.Enrolled)

        val matches = repo.matchTopK(BiometricModality.VOICE_SPEAKER, vectorA, topK = 5)
        assertEquals(2, matches.size)
        assertEquals(mom, matches[0].memberId)
        assertTrue(matches[0].similarity > 0.99f)
        assertEquals(dad, matches[1].memberId)
        assertTrue(matches[1].similarity < 0.01f)

        // Stored embeddings are L2-normalized.
        val templates = repo.templatesForMember(mom, BiometricModality.VOICE_SPEAKER)
        assertEquals(1, templates.size)
        var norm = 0.0
        for (v in templates[0].embedding) norm += (v * v).toDouble()
        assertTrue(norm > 0.999 && norm < 1.001)
        assertEquals(0.9f, templates[0].qualityScore)
    }

    @Test
    fun enrollTvMedia_alwaysRejected() = runBlocking {
        val mom = createMember("Mom")
        val rejected = repo.enrollTemplate(
            memberId = mom,
            modality = BiometricModality.VOICE_SPEAKER,
            embedding = vectorA,
            qualityScore = 1f,
            sourceType = AudioSourceType.TV_MEDIA,
            sourceConfidence = 1f,
            vadPeakProb = 1f,
            corroboratedAudioVisual = true,
        )
        assertTrue(rejected is EnrollmentResult.Rejected)
        assertEquals(0, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
    }

    @Test
    fun enrollLowConfidence_rejected() = runBlocking {
        val mom = createMember("Mom")
        val lowSource = repo.enrollTemplate(
            memberId = mom,
            modality = BiometricModality.VOICE_SPEAKER,
            embedding = vectorA,
            qualityScore = 0.9f,
            sourceType = AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.5f,
            vadPeakProb = 0.9f,
        )
        assertTrue(lowSource is EnrollmentResult.Rejected)
        val lowVad = repo.enrollTemplate(
            memberId = mom,
            modality = BiometricModality.VOICE_SPEAKER,
            embedding = vectorA,
            qualityScore = 0.9f,
            sourceType = AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.95f,
            vadPeakProb = 0.1f,
        )
        assertTrue(lowVad is EnrollmentResult.Rejected)
        val unknown = repo.enrollPassing("missing-member", vectorA)
        assertTrue(unknown is EnrollmentResult.Rejected)
        assertEquals(0, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
    }

    @Test
    fun enrollBelowSimilarity_rejectedUnlessCorroborated() = runBlocking {
        val mom = createMember("Mom")
        assertTrue(repo.enrollPassing(mom, vectorA) is EnrollmentResult.Enrolled)

        // Orthogonal vector (similarity ~0): rejected without corroboration.
        val rejected = repo.enrollPassing(mom, vectorB, corroboratedAudioVisual = false)
        assertTrue(rejected is EnrollmentResult.Rejected)
        assertEquals(1, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))

        // The same vector with cross-modal corroboration is accepted.
        val accepted = repo.enrollPassing(mom, vectorB, corroboratedAudioVisual = true)
        assertTrue(accepted is EnrollmentResult.Enrolled)
        assertEquals(2, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
    }

    @Test
    fun enrollment_capsAt15BestQuality() = runBlocking {
        val mom = createMember("Mom")
        repeat(20) { i ->
            val result = repo.enrollPassing(mom, vectorA, quality = i / 20f, nowMs = TEST_BASE_MS + i)
            assertTrue(result is EnrollmentResult.Enrolled)
        }
        assertEquals(
            FamilyInteractionRepository.MAX_TEMPLATES_PER_MEMBER_MODALITY,
            repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER),
        )
        val kept = repo.templatesForMember(mom, BiometricModality.VOICE_SPEAKER)
        assertEquals(15, kept.size)
        // Worst five (qualities 0.00..0.20) evicted; best fifteen survive.
        assertTrue(kept.all { it.qualityScore >= 0.24f })
        assertTrue(kept.any { it.qualityScore >= 0.94f })
    }

    @Test
    fun enrollment_dimMismatchRejected() = runBlocking {
        val mom = createMember("Mom")
        assertTrue(repo.enrollPassing(mom, vectorA) is EnrollmentResult.Enrolled)
        val mismatch = repo.enrollPassing(mom, FloatArray(128) { 0.1f })
        assertTrue(mismatch is EnrollmentResult.Rejected)
        assertEquals(1, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
    }

    @Test
    fun wipeBiometrics_keepsMemberDropsTemplates() = runBlocking {
        val mom = createMember("Mom")
        repo.enrollPassing(mom, vectorA, modality = BiometricModality.VOICE_SPEAKER)
        repo.enrollPassing(mom, vectorA, modality = BiometricModality.VOICE_SPEAKER)
        repo.enrollPassing(mom, vectorA, modality = BiometricModality.FACE_ARCFACE)

        assertEquals(2, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
        assertEquals(3, repo.wipeMemberBiometrics(mom))
        assertEquals(0, repo.countTemplates(mom, BiometricModality.VOICE_SPEAKER))
        assertEquals(0, repo.countTemplates(mom, BiometricModality.FACE_ARCFACE))
        assertTrue(repo.matchTopK(BiometricModality.VOICE_SPEAKER, vectorA).isEmpty())
        // The member record itself survives the wipe.
        assertEquals("Mom", repo.getMember(mom)?.displayName)
    }

    @Test
    fun matchTopK_ranksBySimilarityAndRespectsLimit() = runBlocking {
        assertTrue(repo.matchTopK(BiometricModality.VOICE_SPEAKER, vectorA).isEmpty())
        assertTrue(repo.matchTopK(BiometricModality.VOICE_SPEAKER, FloatArray(0)).isEmpty())

        val mom = createMember("Mom")
        repo.enrollPassing(mom, vectorA, corroboratedAudioVisual = true)
        val noisy = vectorA.copyOf().also { it[0] = it[0] * 0.5f }
        repo.enrollPassing(mom, noisy, corroboratedAudioVisual = true)

        val both = repo.matchTopK(BiometricModality.VOICE_SPEAKER, vectorA, topK = 5)
        assertEquals(2, both.size)
        assertTrue(both[0].similarity >= both[1].similarity)
        assertTrue(both[0].similarity > 0.999f)

        val one = repo.matchTopK(BiometricModality.VOICE_SPEAKER, vectorA, topK = 1)
        assertEquals(1, one.size)
        assertEquals(both[0].templateId, one[0].templateId)
    }

    @Test
    fun embeddingCodec_roundTripsBitExact() {
        val original = floatArrayOf(0f, -1f, 3.14159f, Float.MIN_VALUE, Float.MAX_VALUE)
        val decoded = original.toEmbeddingBytes().toEmbeddingFloats(5)
        assertContentEquals(original, decoded)
    }
}
