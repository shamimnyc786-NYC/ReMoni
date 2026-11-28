package com.shamim.remotemonitor.host

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudHudVisionCoreTest {
    @Test
    fun requestBudgetEnforcesIntervalAndThermalPause() {
        val budget = CloudHudRequestBudget(minIntervalMs = 2_500L)

        assertTrue(budget.tryAcquire(nowMs = 1_000L, severeThermal = false))
        assertFalse(budget.tryAcquire(nowMs = 3_499L, severeThermal = false))
        assertTrue(budget.tryAcquire(nowMs = 3_500L, severeThermal = false))
        assertFalse(budget.tryAcquire(nowMs = 6_000L, severeThermal = true))
        assertTrue(budget.tryAcquire(nowMs = 6_000L, severeThermal = false))
    }

    @Test
    fun circuitBreakerAllowsOneHalfOpenProbeThenClosesOnSuccess() {
        val breaker = CloudHudCircuitBreaker(
            failureThreshold = 2,
            initialCooldownMs = 1_000L,
            maxCooldownMs = 4_000L,
        )

        assertTrue(breaker.allowRequest(nowMs = 0L))
        breaker.recordFailure(statusCode = 503, nowMs = 10L)
        assertEquals(CloudHudCircuitState.CLOSED, breaker.currentState(nowMs = 10L))
        breaker.recordFailure(statusCode = 503, nowMs = 20L)
        assertEquals(CloudHudCircuitState.OPEN, breaker.currentState(nowMs = 20L))
        assertFalse(breaker.allowRequest(nowMs = 1_019L))
        assertTrue(breaker.allowRequest(nowMs = 1_020L))
        assertEquals(CloudHudCircuitState.HALF_OPEN, breaker.currentState(nowMs = 1_020L))
        assertFalse(breaker.allowRequest(nowMs = 1_021L))

        breaker.recordSuccess(nowMs = 1_022L)
        assertEquals(CloudHudCircuitState.CLOSED, breaker.currentState(nowMs = 1_022L))
        assertTrue(breaker.allowRequest(nowMs = 1_023L))
    }

    @Test
    fun objectKnowledgePersistsAndThrottlesRepeatedSeenCount() {
        val dir = Files.createTempDirectory("hud-knowledge").toFile()
        val file = File(dir, "objects.bin")
        val store = ObjectKnowledgeStore(file, seenDebounceMs = 10_000L)
        val fingerprint = 0x0F0F0F0F0F0F0F0FL
        val identification = CloudHudIdentification(
            label = "stainless steel travel mug",
            category = "drinkware",
            attributes = listOf("silver", "insulated"),
            confidence = 0.91f,
            box2d = listOf(80, 100, 920, 900),
        )

        store.remember(fingerprint, identification, nowMs = 1_000L)
        assertEquals(1, store.lookup(fingerprint, nowMs = 5_000L)?.seenCount)
        assertEquals(2, store.lookup(fingerprint, nowMs = 12_000L)?.seenCount)

        val reopened = ObjectKnowledgeStore(file, seenDebounceMs = 10_000L)
        val restored = reopened.lookup(fingerprint, nowMs = 13_000L)
        assertEquals("stainless steel travel mug", restored?.identification?.label)
        assertEquals(listOf("silver", "insulated"), restored?.identification?.attributes)
        assertEquals(2, restored?.seenCount)
    }

    @Test
    fun objectKnowledgeMatchesNearHashesButNotDissimilarOnes() {
        val dir = Files.createTempDirectory("hud-similarity").toFile()
        val store = ObjectKnowledgeStore(File(dir, "objects.bin"), similarityThreshold = 0.92f)
        val learnedHash = 0x0000000000000000L
        store.remember(
            learnedHash,
            CloudHudIdentification("ceramic coffee mug", "drinkware", listOf("white"), 0.88f),
            nowMs = 1L,
        )

        assertEquals("ceramic coffee mug", store.lookup(0x0000000000000003L, nowMs = 2L)?.identification?.label)
        assertNull(store.lookup(-1L, nowMs = 2L))
    }

    @Test
    fun userTaughtKnowledgeCannotBeOverwrittenByCloudEnrichment() {
        val dir = Files.createTempDirectory("hud-precedence").toFile()
        val store = ObjectKnowledgeStore(File(dir, "objects.bin"), similarityThreshold = 0.92f)
        val fingerprint = 0x0011223344556677L
        store.remember(
            fingerprint,
            CloudHudIdentification("water bottle", "container", emptyList(), 0.8f),
            nowMs = 50L,
            source = "CLOUD_LIVE",
        )
        val taughtFingerprint = fingerprint xor 0x3L
        store.remember(
            taughtFingerprint,
            CloudHudIdentification("my travel mug", "drinkware", listOf("blue"), 1f),
            nowMs = 100L,
            source = "USER_TAUGHT",
        )

        val retained = store.remember(
            fingerprint xor 1L,
            CloudHudIdentification("generic cup", "container", emptyList(), 0.99f),
            nowMs = 200L,
            source = "CLOUD_LIVE",
        )

        assertEquals("USER_TAUGHT", retained.source)
        assertEquals("my travel mug", store.lookup(fingerprint, nowMs = 300L)?.identification?.label)
        assertTrue(store.forget(fingerprint))
        assertNull(store.lookup(fingerprint, nowMs = 400L))
    }

    @Test
    fun responseParsersReadStructuredGeminiAndOpenAiResults() {
        val structured = """{"label":"Lenovo ThinkPad laptop","category":"computer","attributes":["black","open"],"confidence":0.93,"box_2d":[80,100,920,900]}"""
        val gemini = CloudHudResponseParser.parseGeminiInteraction(
            """{"output_text":${jsonString(structured)}}""",
        )
        val openAi = CloudHudResponseParser.parseOpenAiChatCompletion(
            """{"choices":[{"message":{"content":${jsonString(structured)}}}]}""",
        )
        val fencedOpenAi = CloudHudResponseParser.parseOpenAiChatCompletion(
            """{"choices":[{"message":{"content":${jsonString("```JSON\n$structured\n```")}}}]}""",
        )

        assertEquals("Lenovo ThinkPad laptop", gemini?.label)
        assertEquals(listOf(80, 100, 920, 900), gemini?.box2d)
        assertEquals("computer", openAi?.category)
        assertEquals(0.93f, openAi?.confidence)
        assertEquals("Lenovo ThinkPad laptop", fencedOpenAi?.label)
    }

    @Test
    fun circuitBreakerFallsBackOfflineAndBacksOffAfter429() {
        val breaker = CloudHudCircuitBreaker(
            failureThreshold = 2,
            initialCooldownMs = 1_000L,
            maxCooldownMs = 4_000L,
        )

        assertTrue(breaker.allowRequest(nowMs = 0L))
        breaker.recordFailure(statusCode = 429, nowMs = 10L)
        assertTrue(breaker.allowRequest(nowMs = 20L))
        breaker.recordFailure(statusCode = 0, nowMs = 30L) // transport/offline failure
        assertEquals(CloudHudCircuitState.OPEN, breaker.currentState(nowMs = 30L))
        assertFalse(breaker.allowRequest(nowMs = 1_029L))
        assertTrue(breaker.allowRequest(nowMs = 1_030L))

        breaker.recordFailure(statusCode = 503, nowMs = 1_031L)
        assertFalse(breaker.allowRequest(nowMs = 3_030L))
        assertTrue(breaker.allowRequest(nowMs = 3_031L))
    }

    @Test
    fun serverRetryAfterKeepsRateLimitedCircuitOpenUntilProviderReset() {
        val breaker = CloudHudCircuitBreaker(
            failureThreshold = 2,
            initialCooldownMs = 1_000L,
            maxCooldownMs = 4_000L,
        )
        breaker.recordFailure(statusCode = 429, nowMs = 10L, retryAfterMs = 50_000L)

        assertEquals(CloudHudCircuitState.OPEN, breaker.currentState(nowMs = 50_009L))
        assertFalse(breaker.allowRequest(nowMs = 50_009L))
        assertEquals(CloudHudCircuitState.HALF_OPEN, breaker.currentState(nowMs = 50_010L))
        assertTrue(breaker.allowRequest(nowMs = 50_010L))
    }

    @Test
    fun circuitBreakerReleasesHalfOpenProbeOnPermanentHttpFailure() {
        val breaker = CloudHudCircuitBreaker(
            failureThreshold = 1,
            initialCooldownMs = 1_000L,
            maxCooldownMs = 4_000L,
        )
        assertTrue(breaker.allowRequest(nowMs = 0L))
        breaker.recordFailure(statusCode = 503, nowMs = 1L)
        assertTrue(breaker.allowRequest(nowMs = 1_001L))

        breaker.recordFailure(statusCode = 401, nowMs = 1_002L)

        assertEquals(CloudHudCircuitState.CLOSED, breaker.currentState(nowMs = 1_003L))
        assertTrue(breaker.allowRequest(nowMs = 1_003L))
    }

    @Test
    fun activeHudTrackMemoryRequiresRecentExactFingerprintAndStaysBounded() {
        val memory = ActiveHudTrackMemory(maxEntries = 2, maxAgeMs = 5_000L)
        memory.remember(trackId = 7, fingerprint = 0x1111L, nowMs = 1_000L)
        memory.remember(trackId = 8, fingerprint = 0x2222L, nowMs = 1_100L)
        assertEquals(0x1111L, memory.fingerprintForTeaching(trackId = 7, nowMs = 1_200L))

        memory.remember(trackId = 9, fingerprint = 0x3333L, nowMs = 1_300L)
        assertNull(memory.fingerprintForTeaching(trackId = 8, nowMs = 1_400L))
        assertNull(memory.fingerprintForTeaching(trackId = 7, nowMs = 6_001L))
        assertEquals(0x3333L, memory.fingerprintForTeaching(trackId = 9, nowMs = 6_001L))
        memory.remove(trackId = 9)
        assertNull(memory.fingerprintForTeaching(trackId = 9, nowMs = 6_002L))
    }

    @Test
    fun corruptedKnowledgeFileIsPreservedInsteadOfSilentlyOverwritten() {
        val dir = Files.createTempDirectory("hud-corrupt").toFile()
        val file = File(dir, "objects.bin")
        val corruptBytes = byteArrayOf(0, 0, 0, 0, 1, 2, 3)
        file.writeBytes(corruptBytes)
        val store = ObjectKnowledgeStore(file)

        assertNull(store.lookup(0L, nowMs = 1L))
        val saveFailed = runCatching {
            store.remember(0L, CloudHudIdentification("unknown", confidence = 0.5f), nowMs = 2L)
        }.isFailure

        assertTrue(saveFailed)
        assertTrue(file.readBytes().contentEquals(corruptBytes))
    }

    @Test
    fun parserRejectsInvalidConfidenceAndMalformedRefinementBox() {
        val excessiveConfidence = """{"label":"ceramic mug","category":"drinkware","attributes":["white"],"confidence":1.01,"box_2d":[50,50,950,950]}"""
        val reversedBox = """{"label":"ceramic mug","category":"drinkware","attributes":["white"],"confidence":0.91,"box_2d":[900,50,100,950]}"""

        assertNull(CloudHudResponseParser.parseGeminiInteraction(excessiveConfidence))
        assertNull(CloudHudResponseParser.parseGeminiInteraction(reversedBox))
    }

    @Test
    fun parserPreservesEscapedLabelsAndRejectsGenericCloudNames() {
        val specific = "{\"label\":" + jsonString("Shamim's \"mug\"") + ",\"category\":\"drinkware\",\"attributes\":[\"white\"],\"confidence\":0.91}"
        val parsed = CloudHudResponseParser.parseGeminiInteraction(specific)
        assertEquals("Shamim's \"mug\"", parsed?.label)

        val generic = """{"label":"unknown","category":"object","attributes":[],"confidence":0.99}"""
        assertNull(CloudHudResponseParser.parseGeminiInteraction(generic))
    }

    @Test
    fun lowConfidenceCloudKnowledgeIsRejectedWithoutWriting() {
        val dir = Files.createTempDirectory("hud-low-confidence").toFile()
        val file = File(dir, "objects.bin")
        val store = ObjectKnowledgeStore(file)

        assertFailsWith<IllegalArgumentException> {
            store.remember(
                fingerprint = 0x11223344L,
                identification = CloudHudIdentification("ceramic mug", "drinkware", confidence = 0.74f),
                nowMs = 1_000L,
                source = "CLOUD_LIVE",
            )
        }
        assertFalse(file.exists())
    }

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""
}
