package com.shamim.remotemonitor.family

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.family.db.FamilyDatabase

internal const val TEST_BASE_MS = 1_700_000_000_000L

/** Fresh in-memory DB + repository per test; caller must close the driver. */
internal fun newTestRepository(): Pair<JdbcSqliteDriver, FamilyInteractionRepository> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    FamilyDatabase.Schema.create(driver)
    return driver to FamilyInteractionRepository(FamilyDatabase(driver))
}

/** First half [firstHalf], second half [secondHalf]; orthogonal pairs are easy. */
internal fun halfHalfEmbedding(firstHalf: Float, secondHalf: Float, dim: Int = 20): FloatArray =
    FloatArray(dim) { i -> if (i < dim / 2) firstHalf else secondHalf }

/** Enrollment with comfortably passing gates (similarity still enforced). */
internal suspend fun FamilyInteractionRepository.enrollPassing(
    memberId: String,
    embedding: FloatArray,
    quality: Float = 0.9f,
    modality: BiometricModality = BiometricModality.VOICE_SPEAKER,
    corroboratedAudioVisual: Boolean = false,
    nowMs: Long = TEST_BASE_MS,
): EnrollmentResult = enrollTemplate(
    memberId = memberId,
    modality = modality,
    embedding = embedding,
    qualityScore = quality,
    sourceType = AudioSourceType.LIVE_PERSON,
    sourceConfidence = 0.95f,
    vadPeakProb = 0.9f,
    corroboratedAudioVisual = corroboratedAudioVisual,
    faceQuality = 0.9f,
    nowMs = nowMs,
)
