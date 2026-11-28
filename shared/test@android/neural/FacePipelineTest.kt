package com.shamim.remotemonitor.neural

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.family.BiometricModality
import com.shamim.remotemonitor.family.EnrollmentResult
import com.shamim.remotemonitor.family.FamilyInteractionRepository
import com.shamim.remotemonitor.family.db.FamilyDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FacePipelineTest {

    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
        FamilyDatabase.Schema.create(it)
    }
    private val repo = FamilyInteractionRepository(FamilyDatabase(driver))
    private val pipeline = FaceRecognitionPipeline(repo, DctFaceEmbedding())

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private fun checkerPixels(size: Int, cells: Int): IntArray {
        val cell = (size / cells).coerceAtLeast(1)
        return IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            val on = ((x / cell) + (y / cell)) % 2 == 0
            val v = if (on) 255 else 0
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
    }

    private fun frameFor(pixels: IntArray, size: Int, yaw: Float = 0f, pitch: Float = 0f) =
        FaceAnalysisFrame(
            faces = listOf(
                AnalyzedFace(
                    trackingId = 7,
                    box = FaceBoxPx(0, 0, size, size),
                    yawDeg = yaw,
                    pitchDeg = pitch,
                    smileProb = -1f,
                ),
            ),
            pixels = pixels,
            width = size,
            height = size,
            timestampMs = 1_700_000_000_000L,
        )

    @Test
    fun endToEnd_enrollThenRecognize() = runBlocking {
        val size = 96
        val frame = frameFor(checkerPixels(size, 12), size)

        val first = pipeline.processFrame(frame)
        assertEquals(1, first.size)
        assertNull(first[0].memberId)
        assertTrue(first[0].qualityScore > 0f)

        val member = repo.createMember("Mom", com.shamim.remotemonitor.family.MemberRole.PARENT)
        assertNotNull(member)
        val enrolled = repo.enrollTemplate(
            memberId = member.memberId,
            modality = BiometricModality.FACE_ARCFACE,
            embedding = first[0].embedding,
            qualityScore = first[0].qualityScore,
            sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
            sourceConfidence = 0.95f,
            vadPeakProb = 0f,
            faceQuality = first[0].qualityScore,
        )
        assertTrue(enrolled is EnrollmentResult.Enrolled)

        val second = pipeline.processFrame(frame)
        assertEquals(1, second.size)
        assertEquals(member.memberId, second[0].memberId)
        assertTrue(second[0].similarity > 0.99f)

        val session = repo.openSessionFor(member.memberId)
        assertNotNull(session)
        assertEquals(
            com.shamim.remotemonitor.family.RecognitionSource.FACE,
            session.recognitionSource,
        )
    }

    @Test
    fun tinyFace_rejected() = runBlocking {
        val pixels = checkerPixels(64, 8)
        val frame = FaceAnalysisFrame(
            faces = listOf(
                AnalyzedFace(1, FaceBoxPx(8, 8, 16, 16), 0f, 0f, -1f),
            ),
            pixels = pixels,
            width = 64,
            height = 64,
            timestampMs = 1_700_000_000_000L,
        )
        assertTrue(pipeline.processFrame(frame).isEmpty())
    }

    @Test
    fun profileFace_rejected() = runBlocking {
        val size = 96
        val frame = frameFor(checkerPixels(size, 12), size, yaw = 60f)
        assertTrue(pipeline.processFrame(frame).isEmpty())
    }

    @Test
    fun flatFace_rejectedBlur() = runBlocking {
        val size = 96
        val flat = IntArray(size * size) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }
        assertTrue(pipeline.processFrame(frameFor(flat, size)).isEmpty())
    }

    @Test
    fun wrongDimTemplates_neverMatch() = runBlocking {
        val member = repo.createMember("Mom", com.shamim.remotemonitor.family.MemberRole.PARENT)
        assertNotNull(member)
        val emb64 = DctFaceEmbedding().extractEmbedding(
            checkerPixels(96, 12), 96, 96, FaceBoxPx(0, 0, 96, 96),
        )
        assertNotNull(emb64)
        assertTrue(
            repo.enrollTemplate(
                memberId = member.memberId,
                modality = BiometricModality.FACE_ARCFACE,
                embedding = emb64,
                qualityScore = 0.9f,
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                sourceConfidence = 0.95f,
                vadPeakProb = 0f,
                faceQuality = 0.9f,
            ) is EnrollmentResult.Enrolled,
        )
        // A 128-D query (e.g. neural space) skips the 64-D heuristic template.
        assertTrue(repo.matchTopK(BiometricModality.FACE_ARCFACE, FloatArray(128) { 0.1f }).isEmpty())
        // Same-space query matches.
        val matches = repo.matchTopK(BiometricModality.FACE_ARCFACE, emb64)
        assertEquals(1, matches.size)
        assertEquals(member.memberId, matches[0].memberId)
    }

    @Test
    fun dctEmbedding_deterministicAndDiscriminative() {
        val size = 96
        val a = checkerPixels(size, 12)
        val b = checkerPixels(size, 12).map { it xor 0x00FFFFFF }.toIntArray()
        val extractor = DctFaceEmbedding()
        val box = FaceBoxPx(0, 0, size, size)
        val embA1 = extractor.extractEmbedding(a, size, size, box)
        val embA2 = extractor.extractEmbedding(a, size, size, box)
        val embB = extractor.extractEmbedding(b, size, size, box)
        assertNotNull(embA1)
        assertNotNull(embA2)
        assertNotNull(embB)
        assertContentEquals(embA1, embA2)
        // Inverted pattern ≈ negated signal → strongly dissimilar.
        assertTrue(SpeakerIdentifier.cosineSimilarity(embA1, embB) < 0.5f)
        // Tiny noise barely moves the needle.
        val noisy = a.copyOf().also { it[1000] = it[1000] xor 0x00030303 }
        val embN = extractor.extractEmbedding(noisy, size, size, box)
        assertNotNull(embN)
        assertTrue(SpeakerIdentifier.cosineSimilarity(embA1, embN) > 0.95f)
    }
}
