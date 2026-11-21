package com.example.remotemonitor.viewer

import com.example.remotemonitor.analysis.AudioDsp
import com.example.remotemonitor.analysis.FusionJudgePreference
import com.example.remotemonitor.analysis.OpenAiAudioTransport
import com.example.remotemonitor.analysis.TranscriberProviderId
import com.example.remotemonitor.analysis.TranscriptLanguageMode
import com.example.remotemonitor.protocol.MonitorProtocol
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
                    baseUrl = "http://127.0.0.1:31415/v1",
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
            defaultFreeLlmUrl = "http://100.85.150.91:31415/v1",
            defaultFreeLlmKey = "freellmapi-test",
            defaultHfKey = "hf_test",
            defaultNvidiaKey = "nvapi-test",
            defaultMuseKey = "",
        )

        assertEquals(TranscriberProviderId.NVIDIA, seededWithoutGemini.primaryProvider)
        assertEquals(listOf(TranscriberProviderId.NVIDIA), seededWithoutGemini.activeReadyProviders())
        assertFalse(seededWithoutGemini.provider(TranscriberProviderId.FREE_LLM_API).enabled)
        assertEquals(
            "http://100.85.150.91:31415/v1",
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
            defaultFreeLlmUrl = "http://100.85.150.91:31415/v1",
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
        val labeled = SavedHost(host = "100.85.150.91", port = 8765, label = "Living Room S22")
        assertEquals("Living Room S22", labeled.displayTitle)
        assertEquals("100.85.150.91:8765", labeled.addressText)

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
                (sin(2.0 * PI * 1000.0 * i / sampleRate) * 10_000.0).roundToInt().toShort()
            }
            val db = player.enqueuePcmBytes(AudioDsp.shortsToPcm16LeBytes(oneSecSine))
            assertTrue(db > -20f && db < -5f, "Expected ~-13 dBFS sine wave, got $db")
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
            "http://127.0.0.1:31415/v1",
            MultiProviderTranscriber.normalizeOpenAiBaseUrl("http://127.0.0.1:31415"),
        )
    }

    @Test
    fun buildDefaultSeedingSeedsFreeLlmBaseUrlEvenWhenApiKeyIsBlank() {
        val seeded = MultiProviderTranscriber.applyLocalBuildDefaults(
            base = TranscriberConfig(),
            defaultGeminiKey = "",
            defaultFreeLlmUrl = "http://127.0.0.1:31415/v1",
            defaultFreeLlmKey = "",
            defaultHfKey = "",
            defaultNvidiaKey = "",
            defaultMuseKey = "",
        )
        assertEquals(
            "http://127.0.0.1:31415/v1",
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
            val (slice, newCursor) = player.getSamplesSince(
                sinceCursor = 31L * sr,
                overlapSamples = sr / 2,
                maxSamples = sr * 10,
            )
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
                (kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * i / sr) * 4000.0).toInt().toShort()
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
                languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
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
                languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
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
                languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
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
                languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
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
                languageMode = TranscriptLanguageMode.BENGALI_ENGLISH,
                clipRmsDb = -28f,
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
}
