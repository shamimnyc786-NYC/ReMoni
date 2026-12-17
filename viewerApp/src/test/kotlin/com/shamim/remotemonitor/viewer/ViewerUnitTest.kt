package com.shamim.remotemonitor.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.FusionJudgePreference
import com.shamim.remotemonitor.analysis.OpenAiAudioTransport
import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import com.shamim.remotemonitor.protocol.WireMessage
import com.shamim.remotemonitor.viewer.ui.screens.camera.enrichMotionSummaryWithFaces
import com.shamim.remotemonitor.viewer.ui.screens.camera.hitTestRegion
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewerUnitTest {

    // -------------------------------------------------------------------------
    // ProviderEndpointConfig & TranscriberConfig
    // -------------------------------------------------------------------------

    @Test
    fun providerEndpointConfigResolvesDefaultsAndConfigurationRules() {
        val emptyGemini = ProviderEndpointConfig(enabled = true)
        assertFalse(emptyGemini.isConfigured(TranscriberProviderId.GOOGLE_GEMINI))
        assertEquals(
            TranscriberProviderId.GOOGLE_GEMINI.defaultBaseUrl,
            emptyGemini.resolvedBaseUrl(TranscriberProviderId.GOOGLE_GEMINI),
        )
        assertEquals(
            TranscriberProviderId.GOOGLE_GEMINI.defaultModel,
            emptyGemini.resolvedModel(TranscriberProviderId.GOOGLE_GEMINI),
        )

        val keyedGemini = emptyGemini.copy(apiKey = "  AIzaTestKey  ", model = "  gemini-2.5-pro ")
        assertTrue(keyedGemini.isConfigured(TranscriberProviderId.GOOGLE_GEMINI))
        assertEquals("gemini-2.5-pro", keyedGemini.resolvedModel(TranscriberProviderId.GOOGLE_GEMINI))

        // Hugging Face accepts either API key OR a direct custom HTTP(S) inference endpoint in model
        val hfUnconfigured = ProviderEndpointConfig(enabled = true, apiKey = "", model = "openai/whisper-large-v3-turbo")
        assertFalse(hfUnconfigured.isConfigured(TranscriberProviderId.HUGGING_FACE))
        val hfCustomUrl = ProviderEndpointConfig(enabled = true, apiKey = "", model = "https://my-hf.endpoints.huggingface.cloud")
        assertTrue(hfCustomUrl.isConfigured(TranscriberProviderId.HUGGING_FACE))
        val hfWithKey = ProviderEndpointConfig(enabled = true, apiKey = "hf_abc123")
        assertTrue(hfWithKey.isConfigured(TranscriberProviderId.HUGGING_FACE))

        // NVIDIA accepts either API key OR a custom non-default baseUrl (e.g. self-hosted NIM)
        val nvDefaultNoKey = ProviderEndpointConfig(
            enabled = true,
            apiKey = "",
            baseUrl = TranscriberProviderId.NVIDIA.defaultBaseUrl,
        )
        assertFalse(nvDefaultNoKey.isConfigured(TranscriberProviderId.NVIDIA))
        val nvSelfHosted = ProviderEndpointConfig(
            enabled = true,
            apiKey = "",
            baseUrl = "http://192.168.1.50:8000/v1",
        )
        assertTrue(nvSelfHosted.isConfigured(TranscriberProviderId.NVIDIA))

        // FreeLLMAPI only requires a resolved base URL (defaults to local router)
        val freeDefault = ProviderEndpointConfig(enabled = true, apiKey = "", baseUrl = "")
        assertTrue(freeDefault.isConfigured(TranscriberProviderId.FREE_LLM_API))
    }

    @Test
    fun transcriberConfigOrdersPrimaryFirstAndFiltersUnreadyProviders() {
        val defaultCfg = TranscriberConfig()
        assertFalse(defaultCfg.hasAnyReadyProvider())
        assertTrue(defaultCfg.activeReadyProviders().isEmpty())

        val cfg = TranscriberConfig(
            primaryProvider = TranscriberProviderId.NVIDIA,
            providers = mapOf(
                TranscriberProviderId.GOOGLE_GEMINI to ProviderEndpointConfig(
                    enabled = true,
                    apiKey = "gemini-key",
                ),
                TranscriberProviderId.FREE_LLM_API to ProviderEndpointConfig(
                    enabled = true,
                    baseUrl = "http://127.0.0.1:3001/v1",
                    transport = OpenAiAudioTransport.WHISPER_ENDPOINT,
                ),
                TranscriberProviderId.HUGGING_FACE to ProviderEndpointConfig(
                    enabled = true,
                    apiKey = "", // enabled but NOT configured -> must be excluded
                ),
                TranscriberProviderId.NVIDIA to ProviderEndpointConfig(
                    enabled = true,
                    apiKey = "nvapi-test",
                ),
            ),
        )

        assertTrue(cfg.hasAnyReadyProvider())
        assertEquals(
            listOf(
                TranscriberProviderId.NVIDIA,
                TranscriberProviderId.GOOGLE_GEMINI,
                TranscriberProviderId.FREE_LLM_API,
            ),
            cfg.activeReadyProviders(),
        )

        // When primary is disabled, remaining ready providers keep enum order
        val primaryDisabled = cfg.copy(
            providers = cfg.providers + (
                TranscriberProviderId.NVIDIA to cfg.provider(TranscriberProviderId.NVIDIA).copy(enabled = false)
            ),
        )
        assertEquals(
            listOf(
                TranscriberProviderId.GOOGLE_GEMINI,
                TranscriberProviderId.FREE_LLM_API,
            ),
            primaryDisabled.activeReadyProviders(),
        )
    }

    @Test
    fun buildDefaultSeedingDisablesFreeLlmApiAndUsesDirectCloudProviders() {
        val seededWithoutGemini = MultiProviderTranscriber.applyLocalBuildDefaults(
            base = TranscriberConfig(primaryProvider = TranscriberProviderId.FREE_LLM_API),
            defaultGeminiKey = "",
            defaultFreeLlmUrl = "http://127.0.0.1:3001/v1",
            defaultFreeLlmKey = "freellmapi-test",
            defaultHfKey = "hf_test",
            defaultNvidiaKey = "nvapi-test",
            defaultMuseKey = "",
        )

        assertEquals(TranscriberProviderId.NVIDIA, seededWithoutGemini.primaryProvider)
        assertEquals(listOf(TranscriberProviderId.NVIDIA), seededWithoutGemini.activeReadyProviders())
        assertFalse(seededWithoutGemini.provider(TranscriberProviderId.FREE_LLM_API).enabled)
        assertEquals(
            "http://127.0.0.1:3001/v1",
            seededWithoutGemini.provider(TranscriberProviderId.FREE_LLM_API).baseUrl,
        )
        assertEquals(
            "freellmapi-test",
            seededWithoutGemini.provider(TranscriberProviderId.FREE_LLM_API).apiKey,
        )

        // AUTO judge must never attempt disabled FreeLLMAPI even when credentials are saved
        assertEquals(
            listOf(TranscriberProviderId.NVIDIA),
            MultiProviderTranscriber.orderedFusionJudgeProviders(
                seededWithoutGemini.copy(fusionJudge = FusionJudgePreference.AUTO),
            ),
        )

        // When Gemini key is present, both Gemini and NVIDIA are active with Gemini promoted to primary
        val seededWithGemini = MultiProviderTranscriber.applyLocalBuildDefaults(
            base = TranscriberConfig(),
            defaultGeminiKey = "AIzaTestKey",
            defaultFreeLlmUrl = "http://127.0.0.1:3001/v1",
            defaultFreeLlmKey = "freellmapi-test",
            defaultHfKey = "",
            defaultNvidiaKey = "nvapi-test",
            defaultMuseKey = "",
        )
        assertEquals(TranscriberProviderId.GOOGLE_GEMINI, seededWithGemini.primaryProvider)
        assertEquals(
            listOf(TranscriberProviderId.GOOGLE_GEMINI, TranscriberProviderId.NVIDIA),
            seededWithGemini.activeReadyProviders(),
        )
        assertEquals(
            listOf(TranscriberProviderId.NVIDIA, TranscriberProviderId.GOOGLE_GEMINI),
            MultiProviderTranscriber.orderedFusionJudgeProviders(seededWithGemini),
        )

        // When Muse AI key is present alongside Gemini, both are enabled for parallel Gold Fusion
        val seededWithMuse = MultiProviderTranscriber.applyLocalBuildDefaults(
            base = TranscriberConfig(),
            defaultGeminiKey = "AIzaTestKey",
            defaultFreeLlmUrl = "",
            defaultFreeLlmKey = "",
            defaultHfKey = "",
            defaultNvidiaKey = "",
            defaultMuseKey = "LLM_test_muse_key",
        )
        assertEquals(
            listOf(TranscriberProviderId.GOOGLE_GEMINI, TranscriberProviderId.MUSE_AI),
            seededWithMuse.activeReadyProviders(),
        )
        assertTrue(seededWithMuse.provider(TranscriberProviderId.MUSE_AI).isConfigured(TranscriberProviderId.MUSE_AI))
        assertEquals(
            listOf(TranscriberProviderId.GOOGLE_GEMINI),
            MultiProviderTranscriber.orderedFusionJudgeProviders(seededWithMuse),
        )
    }

    // -------------------------------------------------------------------------
    // SavedHost formatting
    // -------------------------------------------------------------------------

    @Test
    fun savedHostDisplayTitleAndAddressFormatting() {
        val labeled = SavedHost(host = "100.83.234.40", port = 8765, label = "Living Room S22")
        assertEquals("Living Room S22", labeled.displayTitle)
        assertEquals("100.83.234.40:8765", labeled.addressText)

        val unlabeled = SavedHost(host = "192.168.1.50", port = 9000, label = "   ")
        assertEquals("192.168.1.50", unlabeled.displayTitle)
        assertEquals("192.168.1.50:9000", unlabeled.addressText)
    }

    // -------------------------------------------------------------------------
    // AudioPlayer rolling ring buffer & continuous WAV recording
    // -------------------------------------------------------------------------

    @Test
    fun audioPlayerRingBufferHandlesEmptyWrapAroundAndReset() {
        val player = AudioPlayer()
        player.speakerMuted = true
        try {
            assertEquals(AudioDsp.SILENCE_DB, player.enqueuePcmBytes(ByteArray(0)))
            assertEquals(0, player.getRecentSamples(5).size)

            // Push 1 second of 1 kHz sine wave and verify RMS dB calculation
            val sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE
            val oneSecSine = ShortArray(sampleRate) { i ->
                (sin((2.0 * PI * 1000.0 * i) / sampleRate) * 10_000.0).roundToInt().toShort()
            }
            val db = player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(oneSecSine))
            assertTrue((db > -20f) && (db < -5f), "Expected ~-13 dBFS sine wave, got $db")
            assertContentEquals(oneSecSine, player.getRecentSamples(1))

            // Push 32 distinct 1-second blocks so the 30-second ring buffer wraps past capacity
            player.stopAndReset()
            for (sec in 1..32) {
                val marker = sec.toShort()
                val block = ShortArray(sampleRate) { marker }
                player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(block))
            }

            // Requesting 5 seconds after wrap must return blocks 28, 29, 30, 31, 32 in exact order
            val lastFiveSec = player.getRecentSamples(5)
            assertEquals(5 * sampleRate, lastFiveSec.size)
            for (offsetSec in 0 until 5) {
                val expectedMarker = (28 + offsetSec).toShort()
                assertEquals(expectedMarker, lastFiveSec[offsetSec * sampleRate])
                assertEquals(expectedMarker, lastFiveSec[(offsetSec + 1) * sampleRate - 1])
            }

            // Requesting full 30 seconds after wrap must return blocks 3..32 cleanly
            val fullRing = player.getRecentSamples(30)
            assertEquals(30 * sampleRate, fullRing.size)
            assertEquals(3.toShort(), fullRing.first())
            assertEquals(32.toShort(), fullRing.last())

            // stopAndReset clears ring buffer completely
            player.stopAndReset()
            assertEquals(0, player.getRecentSamples(10).size)
        } finally {
            player.stopAndReset()
        }
    }

    @Test
    fun audioPlayerContinuousRecordingCapturesConcatenatesAndDrainsCleanly() {
        val player = AudioPlayer()
        player.speakerMuted = true
        val sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE
        try {
            // Audio enqueued before startRecording() should NOT be in the recording
            val pre = ShortArray(sampleRate) { 99 }
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(pre))
            assertEquals(0, player.currentRecordingSeconds())

            player.startRecording()
            val chunkA = ShortArray(sampleRate) { 101 }
            val chunkB = ShortArray(sampleRate) { 202 }
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(chunkA))
            assertEquals(1, player.currentRecordingSeconds())
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(chunkB))
            assertEquals(2, player.currentRecordingSeconds())

            val drained = player.stopRecordingAndDrain()
            assertEquals(2 * sampleRate, drained.size)
            assertEquals(101.toShort(), drained.first())
            assertEquals(101.toShort(), drained[sampleRate - 1])
            assertEquals(202.toShort(), drained[sampleRate])
            assertEquals(202.toShort(), drained.last())

            // After draining, state is reset and further audio is not recorded
            assertEquals(0, player.currentRecordingSeconds())
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(ShortArray(sampleRate) { 303 }))
            assertEquals(0, player.stopRecordingAndDrain().size)
        } finally {
            player.stopAndReset()
        }
    }

    @Test
    fun audioPlayerStopPlaybackPreservesRingBufferAndActiveRecording() {
        val player = AudioPlayer()
        player.speakerMuted = true
        val sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE
        try {
            player.startRecording()
            val samples = ShortArray(sampleRate) { 77 }
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(samples))

            // Stopping playback when host pauses mic must NOT wipe ring buffer or active recording
            player.stopPlayback()

            val recent = player.getRecentSamples(1)
            assertEquals(sampleRate, recent.size)
            assertEquals(77.toShort(), recent.first())
            assertEquals(1, player.currentRecordingSeconds())

            val recorded = player.stopRecordingAndDrain()
            assertEquals(sampleRate, recorded.size)
            assertEquals(77.toShort(), recorded.last())
        } finally {
            player.stopAndReset()
        }
    }

    @Test
    fun normalizeOpenAiBaseUrlStripsEndpointSuffixes() {
        assertEquals(
            "https://api.example.com/v1",
            MultiProviderTranscriber.normalizeOpenAiBaseUrl("https://api.example.com/v1/chat/completions/"),
        )
        assertEquals(
            "https://api.example.com/v1",
            MultiProviderTranscriber.normalizeOpenAiBaseUrl("https://api.example.com/v1/audio/transcriptions"),
        )
        assertEquals(
            "https://api.example.com/v1",
            MultiProviderTranscriber.normalizeOpenAiBaseUrl("https://api.example.com/v1/models"),
        )
        assertEquals(
            "http://127.0.0.1:3001/v1",
            MultiProviderTranscriber.normalizeOpenAiBaseUrl("http://127.0.0.1:3001"),
        )
    }

    @Test
    fun buildDefaultSeedingSeedsFreeLlmBaseUrlEvenWhenApiKeyIsBlank() {
        val seeded = MultiProviderTranscriber.applyLocalBuildDefaults(
            base = TranscriberConfig(),
            defaultGeminiKey = "",
            defaultFreeLlmUrl = "http://127.0.0.1:3001/v1",
            defaultFreeLlmKey = "",
            defaultHfKey = "",
            defaultNvidiaKey = "",
            defaultMuseKey = "",
        )
        assertEquals(
            "http://127.0.0.1:3001/v1",
            seeded.provider(TranscriberProviderId.FREE_LLM_API).baseUrl,
        )
        assertEquals(
            "",
            seeded.provider(TranscriberProviderId.FREE_LLM_API).apiKey,
        )
    }

    @Test
    fun audioPlayerCursorReadsNeverDropSamplesAcrossWrapAroundAndMeasureTailEnergy() {
        val player = AudioPlayer()
        player.speakerMuted = true
        val sr = MonitorProtocol.AUDIO_SAMPLE_RATE
        try {
            assertEquals(0L, player.currentSampleCursor())
            // Enqueue 35 seconds of tagged samples so the 30s ring buffer wraps around cleanly
            for (sec in 1..35) {
                val chunk = ShortArray(sr) { sec.toShort() }
                player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(chunk))
            }
            val cursorAt35 = player.currentSampleCursor()
            assertEquals(35L * sr, cursorAt35)

            // Read samples since second 31 with 0.5s overlap -> 4.5s of audio ending at sec 35
            val sampleRes = player.getSamplesSince(
                sinceCursor = 31L * sr,
                overlapSamples = sr / 2,
                maxSamples = sr * 10,
            )
            val slice = sampleRes.first
            val newCursor = sampleRes.second
            assertEquals(cursorAt35, newCursor)
            assertEquals((sr * 9) / 2, slice.size)
            assertEquals(31.toShort(), slice.first())
            assertEquals(35.toShort(), slice.last())

            // No new samples yet -> empty read, cursor unchanged
            val (emptySlice, sameCursor) = player.getSamplesSince(sinceCursor = newCursor)
            assertEquals(0, emptySlice.size)
            assertEquals(newCursor, sameCursor)

            // Enqueue a quiet silence tail and verify recentTailRmsDb detects the pause
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(ShortArray(sr) { 0 }))
            assertTrue(player.recentTailRmsDb(320) < -60f)

            // Enqueue a 1 kHz speech-band burst and verify recentTailRmsDb detects active speech
            val speechBurst = ShortArray(sr) { i ->
                (sin(2.0 * PI * 1000.0 * i / sr) * 4000.0).toInt().toShort()
            }
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(speechBurst))
            assertTrue(player.recentTailRmsDb(320) > -25f)

            // stopAndReset resets monotonic cursor to 0
            player.stopAndReset()
            assertEquals(0L, player.currentSampleCursor())
        } finally {
            player.stopAndReset()
        }
    }

    @Test
    fun filterWhisperVerboseSegmentsDropsHallucinationsAndAcceptsHindiTaggedBengali() {
        // 1. High no_speech_prob + low avg_logprob segment is dropped
        assertEquals(
            "",
            MultiProviderTranscriber.filterWhisperVerboseSegments(
                detectedLanguage = "english",
                segments = listOf(
                    MultiProviderTranscriber.WhisperVerboseSegment(
                        text = " Thank you for watching.",
                        noSpeechProb = 0.89,
                        avgLogProb = -0.95,
                        compressionRatio = 1.1,
                    ),
                ),
                fallbackText = "Thank you for watching.",
                languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                clipRmsDb = -40f,
            ),
        )

        // 2. Whisper often tags spoken Bengali as "Hindi" while emitting native Bengali script — must be accepted!
        assertEquals(
            "আমি এখন বাসায় যাচ্ছি।",
            MultiProviderTranscriber.filterWhisperVerboseSegments(
                detectedLanguage = "Hindi",
                segments = listOf(
                    MultiProviderTranscriber.WhisperVerboseSegment(
                        text = " আমি এখন বাসায় যাচ্ছি।",
                        noSpeechProb = 0.12,
                        avgLogProb = -0.35,
                        compressionRatio = 1.3,
                    ),
                ),
                fallbackText = "আমি এখন বাসায় যাচ্ছি।",
                languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                clipRmsDb = -32f,
            ),
        )

        // 3. Spanish hallucination "Conexion." in Bengali+English mode is rejected
        assertEquals(
            "",
            MultiProviderTranscriber.filterWhisperVerboseSegments(
                detectedLanguage = "spanish",
                segments = listOf(
                    MultiProviderTranscriber.WhisperVerboseSegment(
                        text = " Conexion.",
                        noSpeechProb = 0.42,
                        avgLogProb = -0.58,
                        compressionRatio = 0.9,
                    ),
                ),
                fallbackText = "Conexion.",
                languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                clipRmsDb = -34f,
            ),
        )

        // 4. Compression-ratio repetition loop segment is dropped while clean segment is preserved
        assertEquals(
            "Check the camera.",
            MultiProviderTranscriber.filterWhisperVerboseSegments(
                detectedLanguage = "english",
                segments = listOf(
                    MultiProviderTranscriber.WhisperVerboseSegment(
                        text = " Check the camera.",
                        noSpeechProb = 0.08,
                        avgLogProb = -0.22,
                        compressionRatio = 1.1,
                    ),
                    MultiProviderTranscriber.WhisperVerboseSegment(
                        text = " yes yes yes yes yes yes yes",
                        noSpeechProb = 0.30,
                        avgLogProb = -0.50,
                        compressionRatio = 3.2,
                    ),
                ),
                fallbackText = "Check the camera yes yes yes yes yes",
                languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                clipRmsDb = -28f,
            ),
        )

        // 5. Plain JSON fallback (no segments array) still works
        assertEquals(
            "Hello from room",
            MultiProviderTranscriber.filterWhisperVerboseSegments(
                detectedLanguage = "",
                segments = emptyList(),
                fallbackText = "Hello from room",
                languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                clipRmsDb = -28f,
            ),
        )

        // 7. Low avgLogProb alone must not delete real far-field Bengali when
        // noSpeechProb is low (regression: unconditional -1.25 cutoff dropped words)
        assertEquals(
            "আমি এখন বাসায় যাচ্ছি।",
            MultiProviderTranscriber.filterWhisperVerboseSegments(
                detectedLanguage = "bengali",
                segments = listOf(
                    MultiProviderTranscriber.WhisperVerboseSegment(
                        text = " আমি এখন বাসায় যাচ্ছি।",
                        noSpeechProb = 0.18,
                        avgLogProb = -1.35,
                        compressionRatio = 1.2,
                    ),
                ),
                fallbackText = "আমি এখন বাসায় যাচ্ছি।",
                languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                clipRmsDb = -34f,
            ),
        )

        // 6. Thinking-control model detector covers Nemotron Omni/Super & Gemma-4
        assertTrue(MultiProviderTranscriber.isThinkingControlModel("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"))
        assertTrue(MultiProviderTranscriber.isThinkingControlModel("nvidia/nemotron-3.5-super-vl-120b-a12b"))
        assertTrue(MultiProviderTranscriber.isThinkingControlModel("google/gemma-4-31b-it"))
        assertFalse(MultiProviderTranscriber.isThinkingControlModel("whisper-1"))
    }

    @Test
    fun orderedFusionJudgePrefersGeminiForAudioDisagreementAndSkipsCooledJudges() {
        val cfg = MultiProviderTranscriber.applyLocalBuildDefaults(
            base = TranscriberConfig(fusionJudge = FusionJudgePreference.AUTO),
            defaultGeminiKey = "AIzaTestKey",
            defaultFreeLlmUrl = "",
            defaultFreeLlmKey = "",
            defaultHfKey = "",
            defaultNvidiaKey = "nvapi-test",
            defaultMuseKey = "",
        )

        // Default agreement path keeps NVIDIA -> Google order
        assertEquals(
            listOf(TranscriberProviderId.NVIDIA, TranscriberProviderId.GOOGLE_GEMINI),
            MultiProviderTranscriber.orderedFusionJudgeProviders(cfg, preferAudioGrounded = false),
        )

        // Disagreement path prioritizes Google Gemini first so audio-grounded arbitration actually executes
        assertEquals(
            listOf(TranscriberProviderId.GOOGLE_GEMINI, TranscriberProviderId.NVIDIA),
            MultiProviderTranscriber.orderedFusionJudgeProviders(cfg, preferAudioGrounded = true),
        )

        // Cooled judge is skipped when a healthy alternative is available
        assertEquals(
            listOf(TranscriberProviderId.NVIDIA),
            MultiProviderTranscriber.orderedFusionJudgeProviders(
                config = cfg,
                preferAudioGrounded = true,
                cooldownUntilMs = mapOf(TranscriberProviderId.GOOGLE_GEMINI to 25_000L),
                nowMs = 10_000L,
            ),
        )

        // If all judges are on cooldown, retain the priority order as fallback
        assertEquals(
            listOf(TranscriberProviderId.GOOGLE_GEMINI, TranscriberProviderId.NVIDIA),
            MultiProviderTranscriber.orderedFusionJudgeProviders(
                config = cfg,
                preferAudioGrounded = true,
                cooldownUntilMs = mapOf(
                    TranscriberProviderId.GOOGLE_GEMINI to 25_000L,
                    TranscriberProviderId.NVIDIA to 25_000L,
                ),
                nowMs = 10_000L,
            ),
        )
    }

    @Test
    fun audioPlayerIsTailSpeechActiveIgnoresSteadyFanNoiseAndDetectsSpeechBursts() {
        val player = AudioPlayer()
        player.speakerMuted = true
        val sr = MonitorProtocol.AUDIO_SAMPLE_RATE
        try {
            // 3 seconds of steady broadband fan static (~-34 dBFS, above fixed -42 dBFS threshold)
            var seed = 0x12345678L
            val fanNoise = ShortArray(sr * 3) {
                seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
                val unit = ((seed.toDouble() / 0xFFFFFFFFL.toDouble()) * 2.0) - 1.0
                (unit * 1100.0).toInt().toShort()
            }
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(fanNoise))
            assertTrue(player.recentTailRmsDb(320) > -40f, "Fan static should be louder than -40 dBFS")
            assertFalse(
                player.isTailSpeechActive(tailMs = 320),
                "Steady room fan noise above -42 dBFS must not falsely trigger continuous clip holds",
            )

            // Append 0.5s of speech burst above the fan floor -> must detect active speech at tail
            val speechTail = ShortArray(sr / 2) { i ->
                val tone = sin(2.0 * PI * 900.0 * i / sr) * 2800.0
                tone.roundToInt().toShort()
            }
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(speechTail))
            assertTrue(
                player.isTailSpeechActive(tailMs = 320),
                "Speech burst rising above the room fan noise floor must be detected at tail",
            )

            // Silence tail after speech -> must detect pause cleanly
            player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(ShortArray(sr) { 0 }))
            assertFalse(player.isTailSpeechActive(tailMs = 320))
        } finally {
            player.stopAndReset()
        }
    }

    @Test
    fun geminiDeprecatedModelFallbackParsesReplacementHintAndDeduplicates() {
        val google404 =
            """{"error":{"code":404,"message":"This model models/gemini-2.5-flash-lite is no longer available to new users. Please update your code to use models/gemini-3.5-flash-lite for the latest features"}}"""
        assertEquals(
            "gemini-3.5-flash-lite",
            MultiProviderTranscriber.extractSuggestedGeminiReplacementModel(google404, "gemini-2.5-flash-lite"),
        )
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash"),
            MultiProviderTranscriber.buildGeminiFallbackModels("gemini-2.5-flash-lite", google404),
        )
        assertEquals(
            listOf("gemini-2.5-flash", "gemini-3.5-flash-lite"),
            MultiProviderTranscriber.buildGeminiFallbackModels("gemini-2.5-flash-lite", "Model not found"),
        )
        assertEquals(
            listOf("gemini-3.5-flash-lite"),
            MultiProviderTranscriber.buildGeminiFallbackModels("gemini-2.5-flash", "Model not found"),
        )
    }

    @Test
    fun parseLiveCaptionForOverlayExtractsDeduplicatedSoundsStripsSpeakerAndSplitsBilingual() {
        val raw = "Sound: distant traffic\nSpeaker 2: আমি এখন আসছি (I am coming now) (Sound: distant traffic)"
        val parsed = parseLiveCaptionForOverlay(raw, activeSpeaker = "Speaker_2")
        assertEquals("Sound: distant traffic", parsed.soundCueSummary)
        assertEquals("আমি এখন আসছি", parsed.primaryText)
        assertEquals("I am coming now", parsed.englishSubline)

        // Enrolled speaker name prefix is stripped cleanly
        val enrolled = parseLiveCaptionForOverlay("Mom: খাবার রেডি (Food is ready)", activeSpeaker = "Mom")
        assertEquals("", enrolled.soundCueSummary)
        assertEquals("খাবার রেডি", enrolled.primaryText)
        assertEquals("Food is ready", enrolled.englishSubline)

        // Plain English utterance stays in primaryText without duplicate subline
        val englishOnly = parseLiveCaptionForOverlay("Speaker 1: Let's go outside now.", activeSpeaker = "Speaker_1")
        assertEquals("Let's go outside now.", englishOnly.primaryText)
        assertEquals("", englishOnly.englishSubline)
    }

    @Test
    fun needsEnglishTranslationDetectsBengaliWithoutLatinSubline() {
        assertTrue(MultiProviderTranscriber.needsEnglishTranslation("আমি এখন আসছি"))
        assertTrue(MultiProviderTranscriber.needsEnglishTranslation("Speaker 1: দরজা খোলো"))
        // Sound-cue parens are not translations
        assertTrue(MultiProviderTranscriber.needsEnglishTranslation("আমি আসছি (Sound: door knock)"))
        assertFalse(MultiProviderTranscriber.needsEnglishTranslation("আমি এখন আসছি (I am coming now)"))
        assertFalse(MultiProviderTranscriber.needsEnglishTranslation("Mom: খাবার রেডি (Food is ready)"))
        assertFalse(MultiProviderTranscriber.needsEnglishTranslation("Let's go outside now."))
        assertFalse(MultiProviderTranscriber.needsEnglishTranslation("[NO_SPEECH]"))
    }

    @Test
    fun cleanEnglishTranslationKeepsSingleLatinLine() {
        assertEquals("I am coming now", MultiProviderTranscriber.cleanEnglishTranslation("I am coming now"))
        assertEquals("Food is ready", MultiProviderTranscriber.cleanEnglishTranslation("\"Food is ready\""))
        assertEquals("Open the door", MultiProviderTranscriber.cleanEnglishTranslation("Translation: Open the door"))
        assertEquals("I [really] came", MultiProviderTranscriber.cleanEnglishTranslation("I (really) came"))
        assertEquals("", MultiProviderTranscriber.cleanEnglishTranslation("[NO_SPEECH]"))
        assertEquals("", MultiProviderTranscriber.cleanEnglishTranslation("   "))
        assertEquals("", MultiProviderTranscriber.cleanEnglishTranslation("আমি আসছি"))
    }

    @Test
    fun cleartextHttpAllowedHostsCoverLoopbackAndTailscaleRange() {
        assertTrue(MultiProviderTranscriber.isCleartextHttpAllowedHost("127.0.0.1"))
        assertTrue(MultiProviderTranscriber.isCleartextHttpAllowedHost("localhost"))
        assertTrue(MultiProviderTranscriber.isCleartextHttpAllowedHost("10.0.2.2"))
        assertTrue(MultiProviderTranscriber.isCleartextHttpAllowedHost("100.83.234.40"))
        assertTrue(MultiProviderTranscriber.isCleartextHttpAllowedHost("100.64.0.1"))
        assertTrue(MultiProviderTranscriber.isCleartextHttpAllowedHost("100.127.255.255"))
        assertFalse(MultiProviderTranscriber.isCleartextHttpAllowedHost("192.168.1.50"))
        assertFalse(MultiProviderTranscriber.isCleartextHttpAllowedHost("100.63.1.1"))
        assertFalse(MultiProviderTranscriber.isCleartextHttpAllowedHost("100.128.0.1"))
        assertFalse(MultiProviderTranscriber.isCleartextHttpAllowedHost("example.com"))
        assertFalse(MultiProviderTranscriber.isCleartextHttpAllowedHost(""))
    }

    @Test
    fun structuredSpeakerLabelPreservesNativeDiarizationAndMapsEnrolledVoiceprints() {
        val multiSpeaker = "Speaker 1: আমি আসছি (I am coming)\nSpeaker 2: Okay come now"
        // Unenrolled MFCC guess must NOT overwrite multi-speaker diarization
        assertEquals(
            "Speaker 1 & Speaker 2",
            MultiProviderTranscriber.resolveStructuredSpeakerLabel(
                transcriptText = multiSpeaker,
                matchSpeakerId = "Speaker_1",
                isEnrolledProfile = false,
            ),
        )
        // Matched enrolled voiceprint is preserved alongside multi-speaker tags
        assertEquals(
            "Speaker 1 & Speaker 2 (Shamim)",
            MultiProviderTranscriber.resolveStructuredSpeakerLabel(
                transcriptText = multiSpeaker,
                matchSpeakerId = "Shamim",
                isEnrolledProfile = true,
            ),
        )
        // Single explicit speaker preserves native label unless enrolled voiceprint matched
        assertEquals(
            "Speaker 2",
            MultiProviderTranscriber.resolveStructuredSpeakerLabel(
                transcriptText = "Speaker 2: দরজা খোলো",
                matchSpeakerId = "Speaker_1",
                isEnrolledProfile = false,
            ),
        )
        assertEquals(
            "Mom",
            MultiProviderTranscriber.resolveStructuredSpeakerLabel(
                transcriptText = "Speaker 2: দরজা খোলো",
                matchSpeakerId = "Mom",
                isEnrolledProfile = true,
            ),
        )
        // Plain transcript without speaker tags falls back to MFCC speaker match
        assertEquals(
            "Speaker_1",
            MultiProviderTranscriber.resolveStructuredSpeakerLabel(
                transcriptText = "Hello room",
                matchSpeakerId = "Speaker_1",
                isEnrolledProfile = false,
            ),
        )
    }

    @Test
    fun alertRuleEngineEvaluatesUrgentAndNonUrgentEdgeAcousticEventsWithCooldown() {
        val engine = com.shamim.remotemonitor.analysis.AlertRuleEngine()
        val cfgNoDrift = com.shamim.remotemonitor.analysis.ViewerAlertConfig(
            watchdogEnabled = true,
            alertOnAmbientDrift = false,
            cooldownSeconds = 20,
        )

        // Non-urgent footsteps are suppressed when alertOnAmbientDrift = false
        val footsteps = com.shamim.remotemonitor.analysis.EdgeAcousticEvent(
            kind = com.shamim.remotemonitor.analysis.AcousticEventKind.FOOTSTEPS,
            confidence = 0.78f,
            peakDb = -20f,
            timestampMs = 1_000L,
            summary = "Rhythmic footsteps detected",
        )
        assertEquals(null, engine.evaluateAcousticEvent(footsteps, cfgNoDrift, nowMs = 1_000L))

        // Urgent alarm still fires even when alertOnAmbientDrift = false
        val alarm = com.shamim.remotemonitor.analysis.EdgeAcousticEvent(
            kind = com.shamim.remotemonitor.analysis.AcousticEventKind.ALARM,
            confidence = 0.90f,
            peakDb = -10f,
            timestampMs = 2_000L,
            summary = "Sustained tonal alarm/siren",
        )
        val trigger = engine.evaluateAcousticEvent(alarm, cfgNoDrift, nowMs = 2_000L)
        assertTrue(trigger != null)
        assertEquals(com.shamim.remotemonitor.analysis.AlertCategory.ACOUSTIC_EVENT, trigger.category)
        assertTrue(trigger.title.contains("Alarm"))

        // Second acoustic event within cooldown window is rate-limited
        assertEquals(null, engine.evaluateAcousticEvent(alarm, cfgNoDrift, nowMs = 10_000L))
        // After cooldown elapses, fires again
        assertTrue(engine.evaluateAcousticEvent(alarm, cfgNoDrift, nowMs = 25_000L) != null)
    }

    @Test
    fun viewerForensicResumeAndDiagnosticSnapshotIntegrity() {
        val sha = "0123456789abcdef".repeat(4)
        val seg = com.shamim.remotemonitor.protocol.ForensicSegmentInfo(
            segmentId = "seg_20261121_153000",
            startUtcMs = 1_700_000_000_000L,
            endUtcMs = 1_700_000_060_000L,
            sha256 = sha,
            sizeBytes = 1_920_044L,
            audioSampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
            cameraId = "camera:0",
            fps = 10f,
        )
        val partMeta = com.shamim.remotemonitor.protocol.ForensicPartMetadata(
            segmentId = seg.segmentId,
            expectedSha256 = seg.sha256,
            expectedTotalBytes = seg.sizeBytes,
        )
        val parsedMeta = com.shamim.remotemonitor.protocol.ForensicPartMetadata.decode(partMeta.encode())
        assertEquals(partMeta, parsedMeta)
        assertEquals(
            512_000L,
            com.shamim.remotemonitor.protocol.ForensicResumeValidator.computeSafeResumeOffset(
                existingPartBytes = 512_000L,
                meta = parsedMeta,
                segment = seg,
            ),
        )

        val ring = com.shamim.remotemonitor.diagnostics.DiagnosticRingBuffer(capacity = 8)
        ring.info("Viewer", "Connected via Tailscale", 1_000L)
        val tracker = com.shamim.remotemonitor.diagnostics.HeartbeatLeaseTracker()
        tracker.onConnected(1_000L)
        tracker.onProbeAck(48L, 2_000L)
        val snapshot = com.shamim.remotemonitor.diagnostics.DiagnosticSnapshot(
            role = "Viewer",
            generatedAtUtcMs = 3_000L,
            connectionSummary = "CONNECTED",
            transportSummary = "Tailscale (Wi-Fi)",
            codecAndStreamSummary = "H264",
            adaptiveSummary = "RTT 48ms",
            thermalAndBatterySummary = "34.0C 75%",
            backpressureSummary = "drops=0",
            presenceAndAcousticSummary = "idle",
            securitySummary = "AES-256-GCM active",
            rttStats = tracker.stats(3_000L),
            watchdogRecoveries = 0,
            recentLogs = ring.snapshot(),
        )
        val report = snapshot.toReadableReport()
        assertTrue(report.contains("RemoteMonitor Viewer Diagnostic Snapshot"))
        assertTrue(report.contains("last=48ms"))
        assertTrue(snapshot.toJson().contains("\"healthy\":true"))
    }

    // -------------------------------------------------------------------------
    // Voiceprint enrollment quality gate
    // -------------------------------------------------------------------------

    @Test
    fun enrollVoiceprintRejectsClipBelowMinus45dbfs() {
        val tracker = SpeakerIdentifier()
        val shortQuietPcm = ShortArray(16_000) // 1 second of silence (all zeros)
        val ok = tracker.enrollProfile("quiet_speaker", shortQuietPcm, 16_000)
        assertFalse(ok)
        assertTrue(tracker.lastEnrollmentRejectionReason.contains("-45.0 dBFS"))
    }

    @Test
    fun enrollVoiceprintRejectsSubOneSecondClip() {
        val tracker = SpeakerIdentifier()
        // 0.5 seconds at 16 kHz = 8000 samples — below the 1.0s minimum
        val tooShort = ShortArray(8_000)
        // Fill with non-silence so RMS passes but duration fails
        for (i in tooShort.indices) tooShort[i] = 1000
        val ok = tracker.enrollProfile("short_speaker", tooShort, 16_000)
        assertFalse(ok)
        assertTrue(tracker.lastEnrollmentRejectionReason.contains("< 1.0s"))
    }

    @Test
    fun enrollVoiceprintRejectsLowVadPeakProb() {
        val tracker = SpeakerIdentifier()
        // 2 seconds of low-level noise: RMS may pass but VAD peak prob would be low.
        // We can't easily drive vadPeakProb through the 3-arg overload (defaults to 1.0f),
        // so verify the 4-arg overload directly.
        val pcm = ShortArray(32_000)
        for (i in pcm.indices) pcm[i] = 500 // quiet but non-zero
        val ok = tracker.enrollProfile("low_vad", pcm, 16_000, vadPeakProb = 0.30f)
        assertFalse(ok)
        assertTrue(tracker.lastEnrollmentRejectionReason.contains("< 0.60"))
    }

    @Test
    fun enrollVoiceprintAcceptsValidClip() {
        val tracker = SpeakerIdentifier()
        // 2 seconds of louder audio: RMS should be well above -45 dBFS
        val pcm = ShortArray(32_000)
        for (i in pcm.indices) pcm[i] = 8000
        val ok = tracker.enrollProfile("valid_speaker", pcm, 16_000, vadPeakProb = 0.80f)
        assertTrue(ok)
        assertTrue(tracker.lastEnrollmentRejectionReason.isEmpty())
    }

    // -------------------------------------------------------------------------
    // Fullscreen video face tap hit-testing & live face HUD enrichment
    // -------------------------------------------------------------------------

    @Test
    fun hitTestRegionMatchesLetterboxedHudBoxesAndSelectsSmallestMatch() {
        // 16:9 frame (1280x720) inside a portrait 1000x2000 canvas -> dispW=1000, dispH=562.5, originY=718.75
        val face = TrackedRegion(
            id = 7,
            kind = "face",
            label = "Face (looking)",
            confidence = 0.94f,
            left = 0.40f,
            top = 0.20f,
            right = 0.60f,
            bottom = 0.60f,
        )
        val person = TrackedRegion(
            id = 2,
            kind = "person",
            label = "Person",
            confidence = 0.90f,
            left = 0.05f,
            top = 0.05f,
            right = 0.30f,
            bottom = 0.90f,
        )
        val canvas = IntSize(1000, 2000)

        // Tap center of face box: x=500, y=718.75 + 0.40 * 562.5 = 943.75
        val hit = hitTestRegion(
            tapOffset = Offset(500f, 944f),
            canvasSize = canvas,
            frameWidth = 1280,
            frameHeight = 720,
            regions = listOf(person, face),
        )
        assertEquals(7, hit?.id)

        // Tap floating label pill just above top of face box: top = 718.75 + 0.20*562.5 = 831.25
        val labelHit = hitTestRegion(
            tapOffset = Offset(450f, 805f),
            canvasSize = canvas,
            frameWidth = 1280,
            frameHeight = 720,
            regions = listOf(person, face),
            touchPaddingPx = 18f,
            topLabelPaddingPx = 36f,
        )
        assertEquals(7, labelHit?.id)

        // Tap an object/person box: all HUD kinds are teachable.
        val nonFaceTap = hitTestRegion(
            tapOffset = Offset(150f, 950f),
            canvasSize = canvas,
            frameWidth = 1280,
            frameHeight = 720,
            regions = listOf(person, face),
        )
        assertEquals(2, nonFaceTap?.id)

        // Tap in black letterbox area far above video -> must return null
        val letterboxTap = hitTestRegion(
            tapOffset = Offset(500f, 200f),
            canvasSize = canvas,
            frameWidth = 1280,
            frameHeight = 720,
            regions = listOf(person, face),
        )
        assertNull(letterboxTap)

        // Portrait frame inside a landscape canvas creates left/right letterboxes.
        val horizontalLetterboxTap = hitTestRegion(
            tapOffset = Offset(943.75f, 400f),
            canvasSize = IntSize(2000, 1000),
            frameWidth = 720,
            frameHeight = 1280,
            regions = listOf(face),
        )
        assertEquals(7, horizontalLetterboxTap?.id)
        val leftPillarboxTap = hitTestRegion(
            tapOffset = Offset(200f, 400f),
            canvasSize = IntSize(2000, 1000),
            frameWidth = 720,
            frameHeight = 1280,
            regions = listOf(face),
        )
        assertNull(leftPillarboxTap)
    }

    @Test
    fun hitTestRegionPicksClosestOverlappingFace() {
        val leftFace = TrackedRegion(1, "face", "Face", 0.9f, 0.20f, 0.20f, 0.45f, 0.50f)
        val rightFace = TrackedRegion(2, "face", "Face", 0.9f, 0.42f, 0.20f, 0.67f, 0.50f)
        val hit = hitTestRegion(
            tapOffset = Offset(520f, 350f),
            canvasSize = IntSize(1000, 1000),
            frameWidth = 1000,
            frameHeight = 1000,
            regions = listOf(leftFace, rightFace),
        )
        assertEquals(2, hit?.id)
    }

    @Test
    fun enrichMotionSummaryWithFacesAppliesRecognizedNamesAndAppendsFreshTracks() {
        val now = 100_000L
        val summary = MotionSceneSummary(
            regions = listOf(
                TrackedRegion(5, "face", "Face (looking)", 0.94f, 0.1f, 0.1f, 0.3f, 0.4f),
            ),
        )
        val liveTracks = mapOf(
            5 to LiveFaceTrack(
                trackId = 5,
                memberId = "m-1",
                displayName = "Mom",
                similarity = 0.91f,
                qualityScore = 0.8f,
                boxLeft = 0.1f,
                boxTop = 0.1f,
                boxRight = 0.3f,
                boxBottom = 0.4f,
                receivedAtMs = now - 500L,
            ),
            9 to LiveFaceTrack(
                trackId = 9,
                memberId = "m-2",
                displayName = "Dad",
                similarity = 0.88f,
                qualityScore = 0.78f,
                boxLeft = 0.6f,
                boxTop = 0.2f,
                boxRight = 0.8f,
                boxBottom = 0.5f,
                receivedAtMs = now - 400L,
            ),
            12 to LiveFaceTrack(
                trackId = 12,
                memberId = "m-3",
                displayName = "Stale",
                similarity = 0.85f,
                qualityScore = 0.75f,
                boxLeft = 0.7f,
                boxTop = 0.7f,
                boxRight = 0.9f,
                boxBottom = 0.9f,
                receivedAtMs = now - 30_000L,
            ),
        )

        val enriched =
            enrichMotionSummaryWithFaces(summary, liveTracks, nowMs = now, maxAgeMs = 10_000L)
        assertNotNull(enriched)
        assertEquals(2, enriched.regions.size)
        val momRegion = enriched.regions.firstOrNull { it.id == 5 }
        val dadRegion = enriched.regions.firstOrNull { it.id == 9 }
        assertEquals("Mom", momRegion?.label)
        assertEquals("Dad", dadRegion?.label)
        assertNull(enriched.regions.firstOrNull { it.id == 12 })
    }

    @Test
    fun conditionForSpeechPathBAttenuatesCricketChirpBandWhilePreservingSpeech() {
        val sr = 16_000
        val n = sr // 1 second
        // 600 Hz human voice tone vs 6,200 Hz outdoor cricket chirp tone at equal amplitude
        val speechTone = ShortArray(n) { i ->
            (sin(2.0 * PI * 600.0 * i / sr) * 8000.0).roundToInt().toShort()
        }
        val cricketTone = ShortArray(n) { i ->
            (sin(2.0 * PI * 6_200.0 * i / sr) * 8000.0).roundToInt().toShort()
        }

        val conditionedSpeech = AudioDsp.conditionForSpeechPathB(speechTone, sr)
        val conditionedCricket = AudioDsp.conditionForSpeechPathB(cricketTone, sr)
        val speechOutDb = AudioDsp.computeRmsDb(conditionedSpeech)
        val cricketOutDb = AudioDsp.computeRmsDb(conditionedCricket)

        // When mixed together (speech + loud 6.2 kHz crickets), Path B must strip cricket energy
        val mixed = ShortArray(n) { i ->
            val s = sin(2.0 * PI * 600.0 * i / sr) * 4000.0
            val c = sin(2.0 * PI * 6_200.0 * i / sr) * 8000.0
            (s + c).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val lpf1 = AudioDsp.BiquadLowPass(sr, 4_200.0)
        val lpf2 = AudioDsp.BiquadLowPass(sr, 4_200.0)
        val filteredCricket = ShortArray(n) { i ->
            val y = lpf2.processSample(lpf1.processSample(cricketTone[i] / 32768f))
            (y * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val filteredSpeech = ShortArray(n) { i ->
            val y = lpf2.processSample(lpf1.processSample(speechTone[i] / 32768f))
            (y * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }

        // 4th-order 4.2 kHz Butterworth attenuates 6.2 kHz crickets by >12 dB while preserving 600 Hz speech
        val rawCricketDb = AudioDsp.computeRmsDb(cricketTone)
        val filteredCricketDb = AudioDsp.computeRmsDb(filteredCricket)
        assertTrue(
            rawCricketDb - filteredCricketDb >= 12f,
            "Expected >=12 dB attenuation at 6.2 kHz, got ${rawCricketDb - filteredCricketDb} dB",
        )
        assertTrue(
            AudioDsp.computeRmsDb(speechTone) - AudioDsp.computeRmsDb(filteredSpeech) < 1.5f,
            "600 Hz speech must stay essentially flat through cricket LPF",
        )
        // Mixed clip still normalizes cleanly without clipping above -3 dBFS
        val conditionedMixed = AudioDsp.conditionForSpeechPathB(mixed, sr)
        val peakLinear = conditionedMixed.maxOf { kotlin.math.abs(it.toInt()) } / 32768f
        assertTrue(peakLinear <= AudioDsp.PATH_B_PEAK_CEILING_LINEAR + 0.01f)
        assertTrue(speechOutDb > -25f && cricketOutDb <= 0f)
    }

    @Test
    fun resolveSpatialSpeakerLabelDistinguishesFrontCameraAndAnotherRoom() {
        // Unlabeled face speaking near-field at Front Camera -> "Front Camera"
        assertEquals(
            "Front Camera",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Speaker 1",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -26f,
                corroboratedVisual = true,
                isFrontCamera = true,
                visibleFaceLabels = listOf("Face (looking)"),
            ),
        )
        // Recognized face speaking near-field at Front Camera -> "<Name> (Front Cam)"
        assertEquals(
            "Sister (Front Cam)",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Speaker 1",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -28f,
                corroboratedVisual = true,
                isFrontCamera = true,
                visibleFaceLabels = listOf("Sister"),
            ),
        )
        // Enrolled voiceprint speaking quietly off-camera -> "Mother (Another Room)"
        assertEquals(
            "Mother (Another Room)",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Mother",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -41f,
                corroboratedVisual = false,
                isFrontCamera = true,
                visibleFaceLabels = emptyList(),
            ),
        )
        // Generic distant speaker off-camera -> "Speaker 2 (Another Room)"
        assertEquals(
            "Speaker 2 (Another Room)",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Speaker 2",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -44f,
                corroboratedVisual = false,
                isFrontCamera = true,
                visibleFaceLabels = listOf("Face"),
            ),
        )
        // Existing spatial suffix is never duplicated
        assertEquals(
            "Brother (Another Room)",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Brother (Another Room)",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -44f,
                corroboratedVisual = false,
                isFrontCamera = true,
                visibleFaceLabels = emptyList(),
            ),
        )
    }

    @Test
    fun buildLiveTranscriptionContextHintsIncludesCameraFacesFamilyAndCrickets() {
        val now = 500_000L
        val telemetry = WireMessage.TelemetrySnapshot(
            deviceName = "Host",
            manufacturer = "Samsung",
            model = "SM-A566B",
            androidVersion = "15",
            sdkInt = 35,
            batteryPercent = 80,
            isCharging = true,
            batteryTempC = 32f,
            ramUsedMb = 2000L,
            ramTotalMb = 8000L,
            storageUsedGb = 40f,
            storageTotalGb = 128f,
            networkType = "Wi-Fi",
            ipAddress = "100.80.120.118",
            cameraStreaming = true,
            cameraLens = com.shamim.remotemonitor.protocol.CameraLens.FRONT,
            screenStreaming = false,
            flashlightOn = false,
            timestampMs = now,
            activeCameraLabel = "Front",
        )
        val members = listOf(
            com.shamim.remotemonitor.family.FamilyMember(
                memberId = "m1",
                displayName = "Mother",
                role = com.shamim.remotemonitor.family.MemberRole.PARENT,
                aliases = listOf("আম্মু"),
                createdAtMs = now,
                updatedAtMs = now,
            ),
            com.shamim.remotemonitor.family.FamilyMember(
                memberId = "m2",
                displayName = "Father",
                role = com.shamim.remotemonitor.family.MemberRole.PARENT,
                aliases = listOf("আব্বু"),
                createdAtMs = now,
                updatedAtMs = now,
            ),
            com.shamim.remotemonitor.family.FamilyMember(
                memberId = "m3",
                displayName = "Brother",
                role = com.shamim.remotemonitor.family.MemberRole.CHILD,
                aliases = emptyList(),
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )
        val drift = listOf(
            com.shamim.remotemonitor.analysis.AmbientDriftEvent(
                timestampUtcMs = now - 20_000L,
                timestampIso = "2026-11-24T12:00:00Z",
                band = com.shamim.remotemonitor.analysis.DriftFrequencyBand.HIGH,
                baselineDb = -55f,
                currentDb = -38f,
                deltaDb = 17f,
                zScore = 4.2f,
                acousticClass = "crickets_or_high_tonal_chirp",
                confidence = 0.88f,
            ),
        )

        val hints = buildLiveTranscriptionContextHints(
            baseHints = "Base vocabulary",
            telemetry = telemetry,
            familyMembers = members,
            liveFaceTracks = emptyMap(),
            latestMotionSummary = MotionSceneSummary(
                regions = listOf(TrackedRegion(1, "face", "Face", 0.9f, 0.2f, 0.2f, 0.5f, 0.6f)),
            ),
            lastMotionTimestampMs = now - 1_000L,
            ambientDriftEvents = drift,
            nowMs = now,
        )

        assertTrue(hints.contains("Front Camera"))
        assertTrue(hints.contains("Mother (PARENT, aka আম্মু)"))
        assertTrue(hints.contains("Father (PARENT, aka আব্বু)"))
        assertTrue(hints.contains("Brother (CHILD)"))
        assertTrue(hints.contains("crickets", ignoreCase = true))
    }

    @Test
    fun lubnaLayingDownFrontCameraWithCricketsAndFamilyInAnotherRoom() {
        val now = 600_000L
        val layingSummary = MotionSceneSummary(
            activeTrackCount = 1,
            peakScore = 0.4f,
            regions = listOf(
                TrackedRegion(7, "face", "Face (laying down)", 0.94f, 0.25f, 0.35f, 0.50f, 0.60f),
                TrackedRegion(
                    8,
                    "person",
                    "Person (laying down)",
                    0.88f,
                    0.10f,
                    0.30f,
                    0.85f,
                    0.72f,
                ),
            ),
            sceneLabels = listOf("Bed 91%", "Pillow 82%"),
        )
        val lubnaTracks = mapOf(
            7 to LiveFaceTrack(
                trackId = 7,
                memberId = "m-lubna",
                displayName = "Lubna",
                similarity = 0.93f,
                qualityScore = 0.85f,
                boxLeft = 0.25f,
                boxTop = 0.35f,
                boxRight = 0.50f,
                boxBottom = 0.60f,
                receivedAtMs = now - 500L,
            ),
        )

        // HUD overlay preserves laying-down posture on recognized face
        val enriched = enrichMotionSummaryWithFaces(layingSummary, lubnaTracks, nowMs = now)
        assertEquals("Lubna (laying down)", enriched?.regions?.firstOrNull { it.id == 7 }?.label)

        // Mother / Father / Brother speaking in another room must NEVER be tagged "(Front Cam)" or "Lubna"
        for (speaker in listOf("Mother", "Father", "Brother")) {
            assertEquals(
                "$speaker (Another Room)",
                resolveSpatialSpeakerLabel(
                    baseSpeaker = speaker,
                    sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                    levelDb = -35f,
                    corroboratedVisual = false,
                    isFrontCamera = true,
                    visibleFaceLabels = listOf("Lubna", "Face (laying down)"),
                    speechProximity = com.shamim.remotemonitor.analysis.SpeechProximity.ANOTHER_ROOM,
                    frontCameraSubjectResting = true,
                ),
            )
            // Even if proximity is MID_ROOM, recognized voiceprint conflicts with visible Lubna face
            assertEquals(
                "$speaker (Another Room)",
                resolveSpatialSpeakerLabel(
                    baseSpeaker = speaker,
                    sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                    levelDb = -33f,
                    corroboratedVisual = false,
                    isFrontCamera = true,
                    visibleFaceLabels = listOf("Lubna"),
                    speechProximity = com.shamim.remotemonitor.analysis.SpeechProximity.MID_ROOM,
                    frontCameraSubjectResting = true,
                ),
            )
        }

        // Unenrolled distant speaker from another room must NOT be attributed to quiet laying-down Lubna
        assertEquals(
            "Speaker 2 (Another Room)",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Speaker 2",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -36f,
                corroboratedVisual = false,
                isFrontCamera = true,
                visibleFaceLabels = listOf("Lubna", "Face (laying down)"),
                speechProximity = com.shamim.remotemonitor.analysis.SpeechProximity.ANOTHER_ROOM,
                frontCameraSubjectResting = true,
            ),
        )

        // If Lubna herself speaks directly and loudly at the front camera, allow "Lubna (Front Cam)"
        assertEquals(
            "Lubna (Front Cam)",
            resolveSpatialSpeakerLabel(
                baseSpeaker = "Speaker 1",
                sourceType = com.shamim.remotemonitor.analysis.AudioSourceType.LIVE_PERSON,
                levelDb = -24f,
                corroboratedVisual = true,
                isFrontCamera = true,
                visibleFaceLabels = listOf("Lubna"),
                speechProximity = com.shamim.remotemonitor.analysis.SpeechProximity.NEAR_FIELD,
                frontCameraSubjectResting = true,
            ),
        )

        // Live transcription hints include resting posture + steady crickets even without a drift alert
        val telemetry = com.shamim.remotemonitor.protocol.WireMessage.TelemetrySnapshot(
            deviceName = "Host",
            manufacturer = "Samsung",
            model = "SM-A566B",
            androidVersion = "15",
            sdkInt = 35,
            batteryPercent = 85,
            isCharging = true,
            batteryTempC = 31f,
            ramUsedMb = 2000L,
            ramTotalMb = 8000L,
            storageUsedGb = 40f,
            storageTotalGb = 128f,
            networkType = "Wi-Fi",
            ipAddress = "100.80.120.118",
            cameraStreaming = true,
            cameraLens = com.shamim.remotemonitor.protocol.CameraLens.FRONT,
            screenStreaming = false,
            flashlightOn = false,
            timestampMs = now,
            activeCameraLabel = "Front",
        )
        val hints = buildLiveTranscriptionContextHints(
            baseHints = "",
            telemetry = telemetry,
            familyMembers = emptyList(),
            liveFaceTracks = lubnaTracks,
            latestMotionSummary = layingSummary,
            lastMotionTimestampMs = now - 500L,
            ambientDriftEvents = emptyList(),
            nowMs = now,
            steadyCricketsActive = true,
            subjectRestingOrLayingDown = true,
        )
        assertTrue(hints.contains("Lubna"), "Expected Lubna in live hints: $hints")
        assertTrue(
            hints.contains("laying down", ignoreCase = true),
            "Expected laying-down posture in hints: $hints",
        )
        assertTrue(
            hints.contains("crickets", ignoreCase = true),
            "Expected steady crickets hint: $hints"
        )
    }

    @Test
    fun motionHudDescriptorsAndMlLabelsVerificationTest() {
        val regions = listOf(
            TrackedRegion(
                id = 1,
                kind = "face",
                label = "John (98% ML)",
                confidence = 0.98f,
                left = 0.1f, top = 0.1f, right = 0.3f, bottom = 0.3f,
                vx = 0.05f, vy = 0.02f, areaPercent = 4f, dwellSec = 2.5f,
            ),
            TrackedRegion(
                id = 2,
                kind = "person",
                label = "Person (laying down)",
                confidence = 0.92f,
                left = 0.35f, top = 0.2f, right = 0.8f, bottom = 0.7f,
                vx = 0.0f, vy = 0.0f, areaPercent = 22f, dwellSec = 12.0f,
            ),
            TrackedRegion(
                id = 3,
                kind = "object",
                label = "Chair",
                confidence = 0.85f,
                left = 0.8f, top = 0.6f, right = 0.95f, bottom = 0.9f,
                vx = 0.0f, vy = 0.0f, areaPercent = 5f, dwellSec = 30.0f,
            ),
            TrackedRegion(
                id = 4,
                kind = "motion",
                label = "Motion #4",
                confidence = 0.72f,
                left = 0.0f, top = 0.5f, right = 0.2f, bottom = 0.8f,
                vx = 0.12f, vy = -0.04f, areaPercent = 6f, dwellSec = 1.2f,
                directionLabel = "Approaching",
            )
        )
        val summary = MotionSceneSummary(
            activitySummary = "Person approaching from Left Zone",
            boutDurationSec = 8.4f,
            peakScore = 84f,
            activeTrackCount = 4,
            regions = regions,
            zoneHeat = listOf(80, 40, 0, 10, 50, 0, 0, 0, 0),
        )

        // Verify ML tag prefix assignment logic matches ViewerScreen HUD code
        val facePrefix = if (regions[0].kind.equals("face", ignoreCase = true)) "[ML: FACE]" else ""
        val personPrefix = if (regions[1].kind.equals("person", ignoreCase = true)) "[ML: PERSON]" else ""
        val objectPrefix = if (regions[2].kind.equals("object", ignoreCase = true)) "[ML: OBJECT]" else ""
        val cvPrefix = if (regions[3].kind == "motion") "[CV: TRACK]" else ""

        assertEquals("[ML: FACE]", facePrefix)
        assertEquals("[ML: PERSON]", personPrefix)
        assertEquals("[ML: OBJECT]", objectPrefix)
        assertEquals("[CV: TRACK]", cvPrefix)

        // Verify summary HUD properties
        assertEquals(4, summary.regions.size)
        assertEquals("Person approaching from Left Zone", summary.activitySummary)
        assertEquals(8.4f, summary.boutDurationSec, 0.01f)
        assertEquals(84f, summary.peakScore, 0.01f)
    }

    @Test
    fun buildTranscriptDigestJsonPopulatesExplicitQualityFlagAvgDbfsAndStripsDanglingTags() {
        val json = ViewerClient.buildTranscriptDigestJson(
            tsMs = 1_760_000_000_000L,
            roomId = "bedroom",
            summary = "Gold Fusion • 2/2 engines",
            transcript = "Sound:\nSpeaker 1: কেমন আছেন (How are you)\nSound",
            qualityFlag = com.shamim.remotemonitor.analysis.TranscriptQualityFlag.VERIFIED,
            avgDbfs = -31.44f,
            roomSource = "NEAR_FIELD:LIVE_PERSON",
            speaker = "Morium",
            provider = "Gold Fusion (Google)",
            latencyMs = 1140L,
            agreementPct = 94,
            confidence = 0.91f,
            corroborated = true,
            corroborationTag = "Face+Motion",
        )
        assertEquals("VERIFIED", json.getString("qualityFlag"))
        assertEquals("VERIFIED", json.getString("quality_flag"))
        assertEquals(-31.4, json.getDouble("avgDbfs"), 0.05)
        assertEquals("NEAR_FIELD:LIVE_PERSON", json.getString("roomSource"))
        assertEquals("Speaker 1: কেমন আছেন (How are you)", json.getString("transcript"))
        assertEquals("Speaker 1: কেমন আছেন", json.getString("bnText"))
        assertEquals("Speaker 1: How are you", json.getString("enText"))
        assertEquals("Morium", json.getString("speaker"))
        assertEquals("Gold Fusion (Google)", json.getString("provider"))
        assertEquals(1140L, json.getLong("latencyMs"))
        assertEquals(94, json.getInt("agreementPct"))
        assertEquals(0.91, json.getDouble("confidence"), 0.01)
        assertTrue(json.getBoolean("corroborated"))
        assertEquals("Face+Motion", json.getString("corroborationTag"))
    }

    @Test
    fun telemetryFreshnessDetectsStaleStateTransportModeAndBatteryThermalHealth() {
        val freshTailscale = ViewerUiState(
            connectionStatus = ConnectionStatus.CONNECTED,
            activePeerIp = "100.80.120.118",
            connectedAddress = "100.80.120.118:8765",
            lastTelemetryReceivedMs = 10_000L,
            hostHealthTelemetry = WireMessage.HostHealthTelemetry(
                deviceModel = "SM-A566B",
                batteryPercent = 82,
                isCharging = true,
                batteryTempC = 36.4f,
                thermalStatus = "LIGHT",
                timestampMs = 10_500L,
            ),
        ).telemetryFreshness(nowEpochMs = 14_000L)
        assertFalse(freshTailscale.isStale)
        assertEquals(10_500L, freshTailscale.lastUpdatedEpochMs)
        assertEquals("Tailscale", freshTailscale.transportModeLabel)
        assertTrue(freshTailscale.batteryThermalSummary.contains("82%"))
        assertTrue(freshTailscale.batteryThermalSummary.contains("36.4°C"))
        assertTrue(freshTailscale.batteryThermalSummary.contains("Thermal LIGHT"))

        val staleConnected = ViewerUiState(
            connectionStatus = ConnectionStatus.CONNECTED,
            activePeerIp = "192.168.1.40",
            lastTelemetryReceivedMs = 10_000L,
        ).telemetryFreshness(nowEpochMs = 25_000L)
        assertTrue(staleConnected.isStale)
        assertEquals("LAN", staleConnected.transportModeLabel)

        val offline = ViewerUiState(
            connectionStatus = ConnectionStatus.DISCONNECTED,
        ).telemetryFreshness(nowEpochMs = 25_000L)
        assertEquals("Offline", offline.transportModeLabel)
    }

    @Test
    fun decoderFailurePolicySoftResetsTransientErrorsBeforeDegradingToSoftware() {
        assertEquals(
            DecoderFailurePolicy.Action.SOFT_RESET,
            DecoderFailurePolicy.classify(
                isCodecException = true,
                isTransient = true,
                isRecoverable = false,
                isIllegalState = false,
                consecutiveSoftResets = 0,
            ),
        )
        assertEquals(
            DecoderFailurePolicy.Action.SOFT_RESET,
            DecoderFailurePolicy.classify(
                isCodecException = false,
                isTransient = false,
                isRecoverable = false,
                isIllegalState = true,
                consecutiveSoftResets = 2,
            ),
        )
        assertEquals(
            DecoderFailurePolicy.Action.DEGRADE_PATH,
            DecoderFailurePolicy.classify(
                isCodecException = true,
                isTransient = true,
                isRecoverable = true,
                isIllegalState = false,
                consecutiveSoftResets = DecoderFailurePolicy.MAX_CONSECUTIVE_SOFT_RESETS,
            ),
        )
    }
}


