@file:Suppress("HttpUrlsUsage")

package com.shamim.remotemonitor.viewer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.AudioProximityClassifier
import com.shamim.remotemonitor.analysis.AudioSourceClassifier
import com.shamim.remotemonitor.analysis.AudioSourceType
import com.shamim.remotemonitor.analysis.AudioSpeechGate
import com.shamim.remotemonitor.analysis.CalibrationPackLoader
import com.shamim.remotemonitor.analysis.DistilledHintsEngine
import com.shamim.remotemonitor.analysis.EnsembleTranscriptionResult
import com.shamim.remotemonitor.analysis.FusionJudgePreference
import com.shamim.remotemonitor.analysis.HysteresisSpeechVad
import com.shamim.remotemonitor.analysis.OpenAiAudioTransport
import com.shamim.remotemonitor.analysis.ProviderTranscriptResult
import com.shamim.remotemonitor.analysis.SpeakerIdentifier
import com.shamim.remotemonitor.analysis.StructuredTranscriptEvent
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.analysis.TranscriptCleaner
import com.shamim.remotemonitor.analysis.TranscriptConsensus
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import com.shamim.remotemonitor.analysis.TranscriptOrigin
import com.shamim.remotemonitor.analysis.TranscriptQualityClassifier
import com.shamim.remotemonitor.analysis.TranscriptQualityFlag
import com.shamim.remotemonitor.analysis.TranscriptionCombineMode
import com.shamim.remotemonitor.analysis.TrimmedSpeechClip
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.security.SecurePrefsCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

@androidx.compose.runtime.Immutable
data class ProviderEndpointConfig(
    val enabled: Boolean = false,
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val transport: OpenAiAudioTransport = OpenAiAudioTransport.AUTO,
) {
    fun resolvedBaseUrl(id: TranscriberProviderId): String =
        baseUrl.trim().ifBlank { id.defaultBaseUrl }

    fun resolvedModel(id: TranscriberProviderId): String =
        model.trim().ifBlank { id.defaultModel }

    @Suppress("HttpUrlsUsage")
    fun isConfigured(id: TranscriberProviderId): Boolean = when (id) {
        TranscriberProviderId.GOOGLE_GEMINI -> apiKey.trim().isNotBlank()
        TranscriberProviderId.MUSE_AI -> apiKey.trim().isNotBlank()
        TranscriberProviderId.HUGGING_FACE -> {
            apiKey.trim().isNotBlank() ||
                model.trim().startsWith("http://") ||
                model.trim().startsWith("https://")
        }
        TranscriberProviderId.NVIDIA -> {
            apiKey.trim().isNotBlank() ||
                (baseUrl.trim().isNotBlank() && !baseUrl.trim().equals(id.defaultBaseUrl, ignoreCase = true))
        }
        TranscriberProviderId.FREE_LLM_API -> resolvedBaseUrl(id).isNotBlank()
    }
}

@androidx.compose.runtime.Immutable
data class TranscriberConfig(
    val combineMode: TranscriptionCombineMode = TranscriptionCombineMode.FAILOVER,
    val primaryProvider: TranscriberProviderId = TranscriberProviderId.GOOGLE_GEMINI,
    val fusionJudge: FusionJudgePreference = FusionJudgePreference.AUTO,
    val languageMode: TranscriptLanguageMode = TranscriptLanguageMode.BENGALI_ONLY,
    val clipSeconds: Int = 10,
    val vadTrimEnabled: Boolean = true,
    val contextCarryoverEnabled: Boolean = true,
    val providers: Map<TranscriberProviderId, ProviderEndpointConfig> = defaultProviders(),
) {
    fun provider(id: TranscriberProviderId): ProviderEndpointConfig =
        providers[id] ?: defaultProviderConfig(id)

    fun activeReadyProviders(): List<TranscriberProviderId> {
        val enabled = TranscriberProviderId.entries.filter { id ->
            val cfg = provider(id)
            cfg.enabled && cfg.isConfigured(id)
        }
        return if (primaryProvider in enabled) {
            listOf(primaryProvider) + enabled.filter { it != primaryProvider }
        } else {
            enabled
        }
    }

    fun hasAnyReadyProvider(): Boolean = activeReadyProviders().isNotEmpty()

    companion object {
        fun defaultProviderConfig(id: TranscriberProviderId): ProviderEndpointConfig =
            ProviderEndpointConfig(
                enabled = id == TranscriberProviderId.GOOGLE_GEMINI,
                apiKey = "",
                baseUrl = id.defaultBaseUrl,
                model = id.defaultModel,
                transport = OpenAiAudioTransport.AUTO,
            )

        fun defaultProviders(): Map<TranscriberProviderId, ProviderEndpointConfig> =
            TranscriberProviderId.entries.associateWith { defaultProviderConfig(it) }
    }
}

/**
 * Gold-standard multi-provider AI audio transcriber supporting:
 * - Google Gemini (native multimodal audio + diarization + ambient cues)
 * - FreeLLMAPI (OpenAI-compatible router: /audio/transcriptions + /chat/completions + LLM fusion)
 * - Hugging Face Inference API (Whisper Large v3 Turbo / Distil-Whisper / custom endpoints)
 * - NVIDIA NIM / Riva / NVCF (Parakeet CTC 1.1B REST + Nemotron 3 Nano Omni + Nemotron 3.5 Lightning Judge)
 *
 * Supports 4 execution modes: Single, Failover Cascade, Parallel Consensus Voting, and Gold Fusion
 * (parallel multi-engine transcription reconciled by an LLM Arbiter judge).
 */
class MultiProviderTranscriber(context: Context) {
    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_V2, Context.MODE_PRIVATE) }
    private val legacyPrefs by lazy { appContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE) }

    private val cooldownUntilMs = ConcurrentHashMap<TranscriberProviderId, Long>()
    private val consecutiveFailures = ConcurrentHashMap<TranscriberProviderId, Int>()
    private val resolvedGeminiModelOverrides = ConcurrentHashMap<String, String>()
    private val speakerIdentifier = SpeakerIdentifier()
    /** Lazily loads distilled household hints (gracefully empty if the distilled artifact is not on-device). */
    private val distilledHints by lazy {
        val overrideFile = File(appContext.filesDir, "distilled/adaptive_hints_export.json")
        val rawOverride = runCatching { overrideFile.readText(Charsets.UTF_8) }.getOrNull()
        val hints = if (!rawOverride.isNullOrBlank()) {
            DistilledHintsEngine.loadHintsFromText(rawOverride, overrideFile.absolutePath)
        } else {
            val assetRaw = runCatching {
                appContext.assets.open("distilled/adaptive_hints_export.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
            if (!assetRaw.isNullOrBlank()) {
                DistilledHintsEngine.loadHintsFromText(assetRaw, "asset:distilled/adaptive_hints_export.json")
            } else {
                DistilledHintsEngine.loadHints()
            }
        }
        Log.i(TAG, "Loaded distilledHints: sourcePath=${hints.sourcePath}, topBengaliVocab.size=${hints.topBengaliVocab.size}, negativeHallucinationSamples.size=${hints.negativeHallucinationSamples.size}")
        hints
    }
    /** Lazily loads the few-shot Bengali calibration pack (gracefully empty if not on-device). */
    private val calibrationPack by lazy {
        val overrideFile = File(appContext.filesDir, "distilled/few_shot_calibration_pack.md")
        val rawOverride = runCatching { overrideFile.readText(Charsets.UTF_8) }.getOrNull()
        val pack = if (!rawOverride.isNullOrBlank()) {
            CalibrationPackLoader.loadPackFromText(rawOverride, overrideFile.absolutePath)
        } else {
            val assetRaw = runCatching {
                appContext.assets.open("distilled/few_shot_calibration_pack.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
            if (!assetRaw.isNullOrBlank()) {
                CalibrationPackLoader.loadPackFromText(assetRaw, "asset:distilled/few_shot_calibration_pack.md")
            } else {
                CalibrationPackLoader.loadPack()
            }
        }
        Log.i(TAG, "Loaded calibrationPack: sourcePath=${pack.sourcePath}, examples.size=${pack.examples.size}")
        pack
    }

    /** On-device adaptation engine: stores transcriptions + corrections locally and
     *  learns Bengali/English vocabulary from user corrections for ASR hints. */
    internal val adaptationEngine by lazy {
        com.shamim.remotemonitor.viewer.ml.TranscriptAdaptationEngineFactory.create(appContext)
    }

    /** On-device LiteRT acoustic classifier for local speech/noise pre-filtering. */
    private val acousticClassifier by lazy {
        com.shamim.remotemonitor.viewer.ml.LocalAcousticClassifier.create(
            context = appContext,
            modelFileName = "acoustic_classifier.tflite",
            labelFileName = "acoustic_labels.txt",
        )
    }
    private val recentContextLock = Any()
    private val recentContext = ArrayDeque<String>(4)

    @Volatile
    private var lastLivePersonPcm: ShortArray? = null

    private val voiceprintsLoaded = AtomicBoolean(false)

    fun ensureVoiceprintsLoaded() {
        if (voiceprintsLoaded.compareAndSet(false, true)) {
            val savedVoiceprints = prefs.getString(KEY_ENROLLED_VOICEPRINTS, "").orEmpty()
            if (savedVoiceprints.isNotBlank()) {
                val loaded = speakerIdentifier.loadEnrolledProfiles(savedVoiceprints)
                if (loaded > 0) {
                    Log.i(TAG, "Loaded $loaded persisted speaker voiceprint(s)")
                }
            }
        }
    }

    fun getEnrolledVoiceprintNames(): List<String> {
        ensureVoiceprintsLoaded()
        return speakerIdentifier.enrolledNames()
    }

    fun getDetectedSessionSpeakerNames(): List<String> {
        ensureVoiceprintsLoaded()
        return speakerIdentifier.sessionClusterNames()
    }

    fun promoteSessionSpeaker(clusterId: String, name: String): Boolean {
        ensureVoiceprintsLoaded()
        val ok = speakerIdentifier.promoteSessionCluster(clusterId, name)
        if (ok) persistVoiceprints()
        return ok
    }

    fun enrollLastLiveSpeaker(name: String): Pair<Boolean, String> {
        ensureVoiceprintsLoaded()
        val pcm = lastLivePersonPcm ?: return false to "No live speaker audio buffered yet"
        return enrollVoiceprintFromPcm(name, pcm)
    }

    fun enrollVoiceprintFromPcm(name: String, pcm: ShortArray): Pair<Boolean, String> {
        ensureVoiceprintsLoaded()
        val durationSec = pcm.size.toFloat() / MonitorProtocol.AUDIO_SAMPLE_RATE
        if (durationSec < 1.0f) {
            return false to "Clip too short (${String.format(Locale.US, "%.1f", durationSec)}s) — need at least 1.0s"
        }
        val rmsDb = AudioDsp.computeRmsDb(pcm)
        if (rmsDb <= -45.0f) {
            return false to "Clip too quiet (${String.format(Locale.US, "%.1f", rmsDb)} dBFS) — speak closer or louder (min -45 dBFS)"
        }
        val vad = HysteresisSpeechVad(MonitorProtocol.AUDIO_SAMPLE_RATE)
        val utterances = vad.processRawPcm(pcm)
        val vadPeakProb = utterances.maxOfOrNull { it.vadPeakProb } ?: vad.lastFrameProbability
        if (vadPeakProb < 0.60f) {
            return false to "Speech probability too low (vadPeakProb=${String.format(Locale.US, "%.2f", vadPeakProb)}) — too much background noise or silence"
        }

        val ok = speakerIdentifier.enrollProfile(name, pcm, MonitorProtocol.AUDIO_SAMPLE_RATE)
        return if (ok) {
            persistVoiceprints()
            true to "Enrolled voiceprint \"$name\" ✓"
        } else {
            false to "Could not extract a voiceprint from that audio"
        }
    }

    fun removeEnrolledVoiceprint(name: String): Boolean {
        ensureVoiceprintsLoaded()
        val ok = speakerIdentifier.removeEnrolledProfile(name)
        if (ok) persistVoiceprints()
        return ok
    }

    private fun persistVoiceprints() {
        prefs.edit {
            putString(KEY_ENROLLED_VOICEPRINTS, speakerIdentifier.serializeEnrolledProfiles())
        }
    }

    fun clearContextHistory() {
        synchronized(recentContextLock) {
            recentContext.clear()
        }
        lastLivePersonPcm = null
        speakerIdentifier.clearSessionClusters()
    }

    /**
     * Records a user correction (original ASR text → corrected text) into the local
     * Room database on the host device. The correction is used to learn personalized
     * Bengali/English vocabulary for future ASR hints.
     */
    fun recordCorrection(
        originalText: String,
        correctedText: String,
        sourceRecordId: Long? = null,
    ) {
        adaptationEngine.recordCorrection(
            sourceRecordId = sourceRecordId,
            originalText = originalText,
            correctedText = correctedText,
        )
    }

    private fun snapshotContext(enabled: Boolean): List<String> {
        if (!enabled) return emptyList()
        return synchronized(recentContextLock) { recentContext.toList() }
    }

    private fun rememberTranscript(
        text: String,
        languageMode: TranscriptLanguageMode = TranscriptLanguageMode.BENGALI_ONLY,
    ) {
        val clean = text.trim()
        if (clean.isBlank() || clean.contains("[NO_SPEECH]", ignoreCase = true)) return
        val filteredLines = clean.lines().filter { line ->
            val lower = line.lowercase()
            !lower.startsWith("sound:") &&
                !lower.startsWith("acoustic environment:") &&
                !lower.contains("room tone")
        }
        val stripped = TranscriptConsensus.stripForContextHistory(filteredLines.joinToString("\n"))
        if (stripped.isBlank() || stripped.contains("[NO_SPEECH]", ignoreCase = true)) return
        if (TranscriptConsensus.tokenize(stripped).size < 2) return
        if (TranscriptCleaner.containsUnexpectedScriptForMode(stripped, languageMode)) return

        val entry = stripped.take(180)
        synchronized(recentContextLock) {
            val prev = recentContext.lastOrNull() ?: return@synchronized
            if ((prev.equals(entry, ignoreCase = true)) || (TranscriptConsensus.similarity(prev, entry) >= 0.92)) {
                return
            }
            if (recentContext.size >= 3) recentContext.removeFirst()
            recentContext.addLast(entry)
        }
    }

    @Suppress("UseDestructuringDeclaration")
    fun loadConfig(): TranscriberConfig {
        ensureVoiceprintsLoaded()
        val stored = prefs.getString(KEY_CONFIG_JSON, null)
        val cipherRes = SecurePrefsCipher.open(appContext, stored, AAD_TRANSCRIBER_CONFIG)
        val raw = cipherRes.first
        val needsMigration = cipherRes.second
        var loaded = if (!raw.isNullOrBlank()) {
            runCatching { parseConfigJson(raw) }
                .onFailure { Log.w(TAG, "Failed to parse transcriber config: ${it.message}") }
                .getOrNull()
        } else {
            null
        }
        var migratedLegacyGemini = false

        if (loaded == null) {
            val legacyKey = legacyPrefs.getString(LEGACY_KEY_GEMINI, "").orEmpty().trim()
            val defaults = TranscriberConfig.defaultProviders().toMutableMap()
            if (legacyKey.isNotBlank()) {
                defaults[TranscriberProviderId.GOOGLE_GEMINI] =
                    defaults.getValue(TranscriberProviderId.GOOGLE_GEMINI).copy(
                        enabled = true,
                        apiKey = legacyKey,
                    )
                migratedLegacyGemini = true
            }
            loaded = TranscriberConfig(providers = defaults)
        } else if (needsMigration) {
            saveConfig(loaded)
        }
        if (migratedLegacyGemini) {
            saveConfig(loaded)
        }

        val currentSeedFingerprint = buildSeedFingerprint()
        val appliedFingerprint = prefs.getString(KEY_SEEDED_FINGERPRINT, "").orEmpty()
        if ((currentSeedFingerprint.isNotBlank()) && (appliedFingerprint != currentSeedFingerprint)) {
            val hydrated = applyLocalBuildDefaults(loaded)
            saveConfig(hydrated)
            prefs.edit { putString(KEY_SEEDED_FINGERPRINT, currentSeedFingerprint) }
            return hydrated
        }
        return loaded
    }

    private fun buildSeedFingerprint(): String {
        val parts = listOf(
            SEED_SCHEMA_VERSION,
            BuildConfig.DEFAULT_GEMINI_API_KEY.trim(),
            BuildConfig.DEFAULT_FREELLMAPI_BASE_URL.trim(),
            BuildConfig.DEFAULT_FREELLMAPI_API_KEY.trim(),
            BuildConfig.DEFAULT_HF_API_KEY.trim(),
            BuildConfig.DEFAULT_NVIDIA_API_KEY.trim(),
            BuildConfig.DEFAULT_MUSE_API_KEY.trim(),
        )
        return if (parts.asSequence().drop(1).all { it.isBlank() }) "" else parts.joinToString("|").hashCode().toString()
    }

    fun saveConfig(config: TranscriberConfig) {
        ensureVoiceprintsLoaded()
        val json = serializeConfigJson(config)
        val sealed = runCatching {
            SecurePrefsCipher.seal(appContext, json, AAD_TRANSCRIBER_CONFIG)
        }.onFailure { err ->
            Log.e(TAG, "Refusing to persist unencrypted transcriber API keys: ${err.message}", err)
        }.getOrNull() ?: return
        prefs.edit { putString(KEY_CONFIG_JSON, sealed) }
        // Clear legacy plaintext Gemini key once sealed storage succeeds.
        if (legacyPrefs.contains(LEGACY_KEY_GEMINI)) {
            legacyPrefs.edit { remove(LEGACY_KEY_GEMINI) }
        }
        // Reset circuit breakers immediately when credentials/endpoints are updated.
        cooldownUntilMs.clear()
        consecutiveFailures.clear()
    }

    suspend fun testProvider(
        config: TranscriberConfig,
        id: TranscriberProviderId,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cfg = config.provider(id)
        if (!cfg.isConfigured(id)) {
            return@withContext false to "Enter ${id.shortLabel} API key / endpoint first"
        }
        val started = SystemClock.elapsedRealtime()
        return@withContext try {
            when (id) {
                TranscriberProviderId.GOOGLE_GEMINI -> {
                    val configuredModel = cfg.resolvedModel(id)
                    val initialModel = resolvedGeminiModelOverrides[configuredModel] ?: configuredModel
                    val base = cfg.resolvedBaseUrl(id).trimEnd('/')
                    val headers = mapOf("x-goog-api-key" to cfg.apiKey.trim())
                    var activeModel = initialModel
                    val httpRes = httpGet("$base/v1beta/models/$activeModel", headers)
                    var code = httpRes.first
                    var body = httpRes.second
                    if (code in setOf(404, 410)) {
                        for (fallback in buildGeminiFallbackModels(activeModel, body)) {
                            val retryRes = httpGet("$base/v1beta/models/$fallback", headers)
                            val retryCode = retryRes.first
                            val retryBody = retryRes.second
                            if (retryCode in (200..299)) {
                                activeModel = fallback
                                code = retryCode
                                body = retryBody
                                resolvedGeminiModelOverrides[configuredModel] = fallback
                                break
                            }
                        }
                    }
                    val ms = SystemClock.elapsedRealtime() - started
                    if (code in (200..299)) {
                        val note = if (activeModel != configuredModel) " (fallback from $configuredModel)" else ""
                        true to "OK • $activeModel reachable$note (${ms}ms)"
                    } else {
                        false to "HTTP $code: ${extractErrorMessage(body)}"
                    }
                }

                TranscriberProviderId.MUSE_AI,
                TranscriberProviderId.FREE_LLM_API,
                TranscriberProviderId.NVIDIA,
                -> {
                    val apiBase = normalizeOpenAiBaseUrl(cfg.resolvedBaseUrl(id))
                    val headers = buildOpenAiAuthHeaders(cfg.apiKey)
                    val httpRes = httpGet("$apiBase/models", headers)
                    val code = httpRes.first
                    val body = httpRes.second
                    val ms = SystemClock.elapsedRealtime() - started
                    if (code in (200..299)) {
                        val count = runCatching {
                            JSONObject(body).optJSONArray("data")?.length() ?: 0
                        }.getOrDefault(0)
                        val countNote = if (count > 0) " ($count models)" else ""
                        true to "OK • Connected$countNote (${ms}ms)"
                    } else {
                        false to "HTTP $code: ${extractErrorMessage(body)}"
                    }
                }

                TranscriberProviderId.HUGGING_FACE -> {
                    val headers = buildOpenAiAuthHeaders(cfg.apiKey)
                    val model = cfg.resolvedModel(id)
                    var userLabel = ""
                    if (cfg.apiKey.trim().isNotBlank()) {
                        val whoRes = httpGet("https://huggingface.co/api/whoami-v2", headers)
                        val whoCode = whoRes.first
                        val whoBody = whoRes.second
                        if (whoCode !in (200..299)) {
                            return@withContext false to "Token rejected (HTTP $whoCode): ${extractErrorMessage(whoBody)}"
                        }
                        userLabel = runCatching { JSONObject(whoBody).optString("name", "") }.getOrDefault("")
                    }
                    val url = if (model.startsWith("http://") || model.startsWith("https://")) {
                        model
                    } else {
                        "https://huggingface.co/api/models/${model.trimStart('/')}"
                    }
                    val getRes = httpGet(url, headers)
                    val code = getRes.first
                    val body = getRes.second
                    val ms = SystemClock.elapsedRealtime() - started
                    if (code in 200..299) {
                        val whoNote = if (userLabel.isNotBlank()) "@$userLabel • " else ""
                        true to "OK • $whoNote$model verified (${ms}ms)"
                    } else {
                        false to "HTTP $code: ${extractErrorMessage(body)}"
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            false to "Unreachable: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    suspend fun transcribePcm(
        config: TranscriberConfig,
        pcmSamples: ShortArray,
        vadPeakProb: Float? = null,
        rawPathASamples: ShortArray? = null,
        adaptiveHints: String = "",
        vocabularyKeywords: List<String> = emptyList(),
        onSpeakerCentroidAdapted: () -> Unit = {},
        allowLanguageFailover: Boolean = true,
    ): EnsembleTranscriptionResult = withContext(Dispatchers.IO) {
        ensureVoiceprintsLoaded()
        val totalStart = SystemClock.elapsedRealtime()
        if (pcmSamples.size < MonitorProtocol.AUDIO_SAMPLE_RATE / 2) {
            return@withContext EnsembleTranscriptionResult(
                ok = false,
                finalText = "",
                isNoSpeech = false,
                modeUsed = config.combineMode,
                error = "Not enough ambient audio buffered yet",
            )
        }

        val ready = config.activeReadyProviders()
        if (ready.isEmpty()) {
            return@withContext EnsembleTranscriptionResult(
                ok = false,
                finalText = "",
                isNoSpeech = false,
                modeUsed = config.combineMode,
                error = "Enable and configure at least one AI provider (Google, Muse AI, FreeLLMAPI, HuggingFace, or NVIDIA)",
            )
        }

        // Keep Path A strictly untouched for TV-vs-live classification and speaker voiceprinting.
        val pathARaw = rawPathASamples ?: pcmSamples

        // 1. Acoustic VAD & Silence Trimming
        val gated = AudioSpeechGate.analyzeAndTrim(
            samples = pcmSamples,
            sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
            trimSilence = config.vadTrimEnabled,
        )

        // On-device LiteRT acoustic classifier as a local pre-filter:
        // if the traditional gate rejects but the ML classifier detects speech,
        // proceed anyway (rescues quiet/far-field speech the gate might miss).
        var gateOverridden = false
        if (!gated.hasSpeechOrSound) {
            if (acousticClassifier.isAvailable()) {
                val features =
                    com.shamim.remotemonitor.viewer.ml.AcousticFeatureExtractor.extract(
                        samples = pcmSamples,
                        sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
                        targetSize = 40,
                    )
                val classification = acousticClassifier.classify(features)
                if (classification != null && classification.isSpeech() && classification.confidence >= 0.6f) {
                    gateOverridden = true
                    Log.i(
                        TAG,
                        "Acoustic classifier overrode VAD gate: ${classification.label} (${
                            String.format(
                                "%.2f",
                                classification.confidence,
                            )
                        })",
                    )
                }
            }
        }
        // When no neural VAD score is supplied (manual window capture), enforce the acoustic gate strictly
        // rather than bypassing it with a synthetic vadPeakProb = 1.0f.
        if (!gated.hasSpeechOrSound && !gateOverridden && (vadPeakProb == null || vadPeakProb < 0.45f)) {
            val elapsed = SystemClock.elapsedRealtime() - totalStart
            return@withContext EnsembleTranscriptionResult(
                ok = true,
                finalText = "[NO_SPEECH]",
                isNoSpeech = true,
                modeUsed = config.combineMode,
                judgeLabel = "VAD Gate",
                agreementPercent = 100,
                totalLatencyMs = elapsed,
                summary = "VAD gate: silence (${gated.originalRmsDb} dBFS)",
                acousticNotes = AudioSpeechGate.describeAcousticEnvironment(gated),
            )
        }
        val effectiveVadPeakProb = vadPeakProb ?: 0.5f

        // 2. Dual-Path WAV preparation:
        //    - Path B (80 Hz Butterworth HPF + soft-knee RMS normalization capped at -3 dBFS)
        //      preserves quiet Bengali-English speech for both Whisper ASR and multimodal audio LLMs.
        val speechBoostedWav = AudioDsp.encodeSpeechBoostedWav16k(
            samples = gated.samples,
            sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
        )
        // Respect the configured language mode for the primary transcription path so
        // English-only clips are transcribed as English and Bengali-only clips as Bengali.
        val effectiveLanguageMode = config.languageMode
        val history = snapshotContext(config.contextCarryoverEnabled)
        val lowSnrClip = gated.speechBandRmsDb < -45f || gated.humDetected || gated.cricketsDetected || effectiveVadPeakProb < 0.5f

        // Merge distilled vocabulary with locally-learned vocabulary from the Room DB
        val learnedBengaliVocab =
            runCatching { adaptationEngine.getLearnedBengaliVocabulary(limit = 40) }.getOrDefault(
                emptyList(),
            )
        val mergedFallbackVocab =
            (distilledHints.topBengaliVocab + learnedBengaliVocab).asSequence().distinct().take(60).toList()

        val (adaptiveHints, vocabulary, whisperPrompt) = resolveAsrHints(
            suppliedHints = adaptiveHints,
            suppliedVocabulary = vocabularyKeywords,
            fallbackHints = DistilledHintsEngine.buildCalibrationContextXml(distilledHints, calibrationPack),
            fallbackVocabulary = mergedFallbackVocab,
            history = history,
            negativeSamples = distilledHints.negativeHallucinationSamples,
            lowSnrClip = lowSnrClip,
        )
        val primaryClip = buildPreparedAudioClip(
            gated = gated,
            speechBoostedWav = speechBoostedWav,
            languageMode = effectiveLanguageMode,
            history = history,
            resolvedAdaptiveHints = adaptiveHints,
            resolvedVocabulary = vocabulary,
            resolvedWhisperPrompt = whisperPrompt,
            effectiveVadPeakProb = effectiveVadPeakProb,
        )

        // 3. Execute according to selected combine mode — Bengali is the primary language.
        val primaryResult = runCombineMode(config, ready, primaryClip, history, totalStart)

        // English ASR failover: ONLY fail over to the opposite language when primary ASR returned
        // nothing usable on a clear, high-SNR speech clip (!lowSnrClip && >= -38 dBFS && VAD >= 0.55f).
        // Gating out low-SNR clips prevents quiet ambient noise (footsteps, knocks, fan hum) from
        // triggering English/Banglish fallback hallucinations in BENGALI_ONLY mode.
        val primaryUsable =
            primaryResult.ok && !primaryResult.isNoSpeech && primaryResult.finalText.isNotBlank()
        var finalResult = primaryResult
        var usedLanguageFailover = false
        val allowOppositeLanguageFailover = allowLanguageFailover && !primaryUsable &&
            gated.hasSpeechOrSound &&
            !lowSnrClip &&
            gated.speechBandRmsDb >= AudioDsp.AMBIENT_ALERT_DB &&
            effectiveVadPeakProb >= 0.55f
        if (allowOppositeLanguageFailover) {
            val failoverLanguage =
                if (effectiveLanguageMode == TranscriptLanguageMode.BENGALI_ONLY) {
                    TranscriptLanguageMode.ENGLISH
                } else {
                    TranscriptLanguageMode.BENGALI_ONLY
                }
            val cleanHistory = history.asSequence().map(String::trim).filter { it.isNotEmpty() }.toList()
            val failoverResolvedWhisperPrompt = TranscriptConsensus.buildWhisperContextPrompt(
                languageMode = failoverLanguage,
                recentContext = cleanHistory.takeLast(3),
                vocabularyTerms = vocabulary.take(20),
            )
            val failoverClip = buildPreparedAudioClip(
                gated = gated,
                speechBoostedWav = speechBoostedWav,
                languageMode = failoverLanguage,
                history = history,
                resolvedAdaptiveHints = adaptiveHints.ifBlank {
                    DistilledHintsEngine.buildCalibrationContextXml(
                        distilledHints,
                        calibrationPack,
                    )
                },
                resolvedVocabulary = vocabularyKeywords.takeIf { it.isNotEmpty() }
                    ?: distilledHints.topBengaliVocab,
                resolvedWhisperPrompt = failoverResolvedWhisperPrompt,
                effectiveVadPeakProb = effectiveVadPeakProb,
            )
            val failoverResult = runCombineMode(config, ready, failoverClip, history, totalStart)
            if (failoverResult.ok && !failoverResult.isNoSpeech && failoverResult.finalText.isNotBlank()) {
                usedLanguageFailover = true
                finalResult = failoverResult.copy(
                    modeUsed = primaryResult.modeUsed,
                    summary = "${failoverLanguage.label} failover • ${failoverResult.summary}",
                )
                Log.i(
                    TAG,
                    "${failoverLanguage.label} failover: ${failoverResult.summary.take(120)}",
                )
            } else {
                Log.w(
                    TAG,
                    "${failoverLanguage.label} failover returned no usable speech: ${failoverResult.error.ifBlank { failoverResult.summary }}",
                )
            }
        }

        // 3b. Guarantee an English translation for the under-video caption: Bengali-only
        // single-engine outputs (Whisper / Muse / Parakeet) need an LLM judge translation,
        // appended as "(English)". When the primary language is already English, skip this.
        if (effectiveLanguageMode == TranscriptLanguageMode.BENGALI_ONLY && !usedLanguageFailover) {
            finalResult = ensureEnglishTranslation(config, finalResult)
        }

        // Strip any dangling empty Sound/Speaker tail lines before classification & persistence.
        val sanitizedFinalText = if (finalResult.ok && !finalResult.isNoSpeech) {
            TranscriptCleaner.stripDanglingTagLines(finalResult.finalText)
        } else {
            finalResult.finalText
        }
        if (finalResult.ok && !finalResult.isNoSpeech && sanitizedFinalText.isBlank()) {
            finalResult = finalResult.copy(finalText = "[NO_SPEECH]", isNoSpeech = true)
        } else if (sanitizedFinalText != finalResult.finalText) {
            finalResult = finalResult.copy(finalText = sanitizedFinalText)
        }

        val resolvedAvgDbfs = if (gated.speechBandRmsDb.isFinite()) gated.speechBandRmsDb else gated.originalRmsDb
        val proximityEstimate = AudioProximityClassifier.classify(pathARaw, MonitorProtocol.AUDIO_SAMPLE_RATE)

        // 4. Path A Live-Person vs. TV/Media classification + Speaker ID + Quality Flag + Structured JSON output
        var resolvedQualityFlag = TranscriptQualityFlag.VERIFIED
        var resolvedRoomSource = proximityEstimate.proximity.wireValue
        val structured = if (finalResult.ok && !finalResult.isNoSpeech && finalResult.finalText.isNotBlank()) {
            val sourceCls = AudioSourceClassifier.classify(pathARaw, MonitorProtocol.AUDIO_SAMPLE_RATE)
            val sourceType = sourceCls.sourceType
            val sourceConfidence = sourceCls.confidence
            resolvedRoomSource = "${proximityEstimate.proximity.wireValue}:${sourceType.wireValue}"
            resolvedQualityFlag = TranscriptQualityClassifier.classify(
                text = finalResult.finalText,
                languageMode = effectiveLanguageMode,
                avgDbfs = resolvedAvgDbfs,
                vadPeakProb = effectiveVadPeakProb,
                agreementPercent = finalResult.agreementPercent,
                providerCount = finalResult.providerResults.count { it.ok },
                usedLanguageFailover = usedLanguageFailover,
            )
            val explicitSpeakers = extractExplicitSpeakerLabels(finalResult.finalText)
            val speakerLabel = if (sourceType == AudioSourceType.LIVE_PERSON) {
                lastLivePersonPcm = pathARaw.copyOf()
                val identifyRes = speakerIdentifier.identifyWithSafeAdaptation(
                    rawSamplesPathA = pathARaw,
                    sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
                    sourceType = sourceType,
                    sourceConfidence = sourceConfidence,
                    vadPeakProb = effectiveVadPeakProb,
                    allowEnrolledAdaptation = explicitSpeakers.size <= 1,
                )
                val match = identifyRes.first
                val centroidAdapted = identifyRes.second
                if (centroidAdapted) {
                    persistVoiceprints()
                    onSpeakerCentroidAdapted()
                }
                resolveStructuredSpeakerLabel(
                    transcriptText = finalResult.finalText,
                    matchSpeakerId = match.speakerId,
                    isEnrolledProfile = match.isEnrolledProfile,
                )
            } else {
                "TV/Media"
            }
            val combinedConf = ((sourceCls.confidence * 0.55f) +
                ((finalResult.agreementPercent / 100f) * 0.45f)).coerceIn(0.4f, 0.99f)
            StructuredTranscriptEvent.fromTranscript(
                cleanedText = finalResult.finalText,
                sourceType = sourceCls.sourceType,
                speaker = speakerLabel,
                confidence = combinedConf,
                vadPeakProb = effectiveVadPeakProb,
                rawRmsDb = gated.originalRmsDb,
                origin = finalResult.refinedSegment?.origin ?: TranscriptOrigin.FOREGROUND_SPEECH,
                speakerHint = finalResult.refinedSegment?.speakerHint ?: "UNKNOWN",
                qualityFlag = resolvedQualityFlag,
                avgDbfs = resolvedAvgDbfs,
                roomSource = resolvedRoomSource,
            )
        } else {
            null
        }

        finalResult = finalResult.copy(
            acousticNotes = buildAcousticNotes(gated, finalResult.providerResults),
            structuredEvent = structured,
            qualityFlag = resolvedQualityFlag,
            avgDbfs = resolvedAvgDbfs,
            roomSource = resolvedRoomSource,
        )
        if (finalResult.ok && !finalResult.isNoSpeech) {
            val transcriptLanguageMode = if (finalResult.summary.contains("English failover", ignoreCase = true)) {
                TranscriptLanguageMode.ENGLISH
            } else {
                config.languageMode
            }
            rememberTranscript(finalResult.finalText, transcriptLanguageMode)
        }

        // Record the transcription into the local Room database on the host device
        // for on-device learning and future adaptation.
        try {
            val firstProvider = finalResult.providerResults.firstOrNull()?.provider
                ?: TranscriberProviderId.FREE_LLM_API
            adaptationEngine.recordTranscription(
                timestampMs = System.currentTimeMillis(),
                provider = firstProvider.name,
                combineMode = finalResult.modeUsed.name,
                languageMode = config.languageMode.name,
                rawText = finalResult.finalText,
                confidence = (finalResult.agreementPercent / 100f).coerceIn(0f, 1f),
                agreementPercent = finalResult.agreementPercent,
                latencyMs = finalResult.totalLatencyMs,
                isNoSpeech = finalResult.isNoSpeech,
                acousticNotes = finalResult.acousticNotes.takeIf { it.isNotBlank() },
                speakerLabel = finalResult.structuredEvent?.speaker?.takeIf { it.isNotBlank() },
                audioHash = null,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to record transcription to local DB: ${e.message}")
        }

        finalResult
    }

    /**
     * Deterministic acoustic-environment summary for the transcription result: the gate's
     * descriptive level/activity description plus any engine-provided "Sound: [...]" cues.
     */
    private fun buildAcousticNotes(
        gated: TrimmedSpeechClip,
        providerResults: List<ProviderTranscriptResult>,
    ): String {
        val parts = ArrayList<String>()
        val seenLower = HashSet<String>()
        val env = AudioSpeechGate.describeAcousticEnvironment(gated)
        if (env.isNotBlank()) {
            parts.add(env)
            seenLower.add(env.lowercase())
        }
        var soundCueCount = 0
        providerResults.forEach { res ->
            if (res.ok && soundCueCount < 3) {
                extractSoundCues(res.text).forEach { cue ->
                    val key = cue.lowercase()
                    if (soundCueCount < 3 && key !in seenLower) {
                        parts.add(cue)
                        seenLower.add(key)
                        soundCueCount++
                    }
                }
            }
        }
        return parts.joinToString("; ").trim()
    }

    private fun extractSoundCues(text: String): List<String> =
        TranscriptConsensus.normalizeStructuredLines(text)
            .asSequence()
            .mapNotNull { line ->
                val raw = SOUND_CUE_LINE_REGEX.find(line)?.groupValues?.get(1)?.trim().orEmpty()
                val cleaned = raw.trim('.', ',', ';', ':', ' ')
                if (cleaned.isBlank() || cleaned.length > 80 || cleaned.contains("speaker ", ignoreCase = true)) {
                    null
                } else {
                    cleaned
                }
            }
            .distinctBy { it.lowercase() }
            .take(3)
            .toList()

    /**
     * Builds a [PreparedAudioClip] for a given [languageMode], centralizing the WAV encoding,
     * system prompt, user prompt, and Whisper prompt construction so the primary path and the
     * opposite-language failover share identical clip assembly logic.
     */
    private fun buildPreparedAudioClip(
        gated: TrimmedSpeechClip,
        speechBoostedWav: ByteArray,
        languageMode: TranscriptLanguageMode,
        history: List<String>,
        resolvedAdaptiveHints: String,
        resolvedVocabulary: List<String>,
        resolvedWhisperPrompt: String,
        effectiveVadPeakProb: Float,
    ): PreparedAudioClip {
        val audioSystemPrompt = TranscriptConsensus.buildAudioSystemPrompt(
            languageMode = languageMode,
            adaptiveHints = resolvedAdaptiveHints,
        )
        val geminiSystemPrompt = TranscriptConsensus.buildAudioSystemPrompt(
            languageMode = languageMode,
            adaptiveHints = resolvedAdaptiveHints,
        )
        val audioPrompt = TranscriptConsensus.buildAudioPrompt(
            durationSeconds = gated.trimmedSeconds,
            levelDb = gated.speechBandRmsDb,
            languageMode = languageMode,
            recentContext = history,
        )
        val audioPromptNoContext = if (history.isEmpty()) {
            audioPrompt
        } else {
            TranscriptConsensus.buildAudioPrompt(
                durationSeconds = gated.trimmedSeconds,
                levelDb = gated.speechBandRmsDb,
                languageMode = languageMode,
                recentContext = emptyList(),
            )
        }
        return PreparedAudioClip(
            cleanAsrWav = speechBoostedWav,
            enhancedWavBase64 = Base64.encodeToString(speechBoostedWav, Base64.NO_WRAP),
            rmsDb = gated.speechBandRmsDb,
            languageMode = languageMode,
            audioSystemPrompt = audioSystemPrompt,
            geminiSystemPrompt = geminiSystemPrompt,
            audioPrompt = audioPrompt,
            audioPromptNoContext = audioPromptNoContext,
            whisperPrompt = resolvedWhisperPrompt,
            adaptiveHints = resolvedAdaptiveHints,
            vocabularyKeywords = resolvedVocabulary,
            recentContext = history,
            vadPeakProb = effectiveVadPeakProb,
            durationSec = gated.trimmedSeconds,
        )
    }

    private suspend fun executeProviderAudioWithTimeout(
        id: TranscriberProviderId,
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
    ): ProviderTranscriptResult {
        val started = SystemClock.elapsedRealtime()
        return withTimeoutOrNull(PROVIDER_TIMEOUT_MS.milliseconds) {
            executeProviderAudio(id, cfg, clip)
        } ?: run {
            recordProviderOutcome(id, ok = false, httpCode = 504)
            ProviderTranscriptResult(
                provider = id,
                ok = false,
                text = "",
                latencyMs = SystemClock.elapsedRealtime() - started,
                model = cfg.resolvedModel(id),
                error = "Timed out after ${PROVIDER_TIMEOUT_MS / 1000}s",
            )
        }
    }

    /**
     * Executes the selected transcription combine mode against a single [PreparedAudioClip].
     * Extracted so Bengali primary and English failover clips share identical execution logic.
     */
    private suspend fun runCombineMode(
        config: TranscriberConfig,
        ready: List<TranscriberProviderId>,
        clip: PreparedAudioClip,
        history: List<String>,
        totalStart: Long,
    ): EnsembleTranscriptionResult {
        return when (config.combineMode) {
            TranscriptionCombineMode.SINGLE -> {
                val target = ready.first()
                val targetCfg = config.provider(target)
                val now = SystemClock.elapsedRealtime()
                val coolUntil = cooldownUntilMs[target] ?: 0L
                val res = if (coolUntil > now) {
                    val remainingSec = ((coolUntil - now) / 1000L).coerceAtLeast(1L)
                    ProviderTranscriptResult(
                        provider = target,
                        ok = false,
                        text = "",
                        latencyMs = 0L,
                        model = targetCfg.resolvedModel(target),
                        error = "Circuit open (cooldown ${remainingSec}s)",
                    )
                } else {
                    executeProviderAudioWithTimeout(target, targetCfg, clip)
                }
                val elapsed = SystemClock.elapsedRealtime() - totalStart
                if (res.ok) {
                    EnsembleTranscriptionResult(
                        ok = true,
                        finalText = res.text,
                        isNoSpeech = res.isNoSpeech,
                        modeUsed = TranscriptionCombineMode.SINGLE,
                        judgeLabel = target.shortLabel,
                        agreementPercent = 100,
                        totalLatencyMs = elapsed,
                        providerResults = listOf(res),
                        summary = "${target.shortLabel} (${res.latencyMs}ms)",
                    )
                } else if (ready.size > 1) {
                    // Resilient fallback: if primary timed out, hit HTTP 429/5xx, or is in circuit cooldown,
                    // cascade across remaining ready providers so live playback/captions never stall.
                    val fallback = runFailoverCascade(
                        config = config,
                        ready = ready.drop(1),
                        clip = clip,
                        totalStart = totalStart,
                        priorAttempts = listOf(res),
                    )
                    fallback.copy(modeUsed = TranscriptionCombineMode.SINGLE)
                } else {
                    EnsembleTranscriptionResult(
                        ok = false,
                        finalText = "",
                        isNoSpeech = false,
                        modeUsed = TranscriptionCombineMode.SINGLE,
                        totalLatencyMs = elapsed,
                        providerResults = listOf(res),
                        summary = "${target.shortLabel} failed",
                        error = "${target.shortLabel}: ${res.error}",
                    )
                }
            }

            TranscriptionCombineMode.FAILOVER -> {
                runFailoverCascade(config, ready, clip, totalStart)
            }

            TranscriptionCombineMode.ENSEMBLE_VOTE -> {
                val results = runProvidersInParallel(config, ready, clip)
                val elapsed = SystemClock.elapsedRealtime() - totalStart
                TranscriptConsensus.resolveByVoting(
                    results = results,
                    modeUsed = TranscriptionCombineMode.ENSEMBLE_VOTE,
                    totalLatencyMs = elapsed,
                    preferredOrder = ready,
                )
            }

            TranscriptionCombineMode.GOLD_FUSION -> {
                runGoldFusionEnsemble(config, ready, clip, history, totalStart)
            }
        }
    }

    private suspend fun runFailoverCascade(
        config: TranscriberConfig,
        ready: List<TranscriberProviderId>,
        clip: PreparedAudioClip,
        totalStart: Long,
        priorAttempts: List<ProviderTranscriptResult> = emptyList(),
    ): EnsembleTranscriptionResult {
        val now = SystemClock.elapsedRealtime()
        val ordered = ready.sortedBy { id ->
            val coolUntil = cooldownUntilMs[id] ?: 0L
            if (coolUntil > now) 1 else 0
        }
        val attempts = ArrayList<ProviderTranscriptResult>(priorAttempts.size + ordered.size)
        attempts.addAll(priorAttempts)
        for (id in ordered) {
            val cfg = config.provider(id)
            val coolUntil = cooldownUntilMs[id] ?: 0L
            val curNow = SystemClock.elapsedRealtime()
            if (coolUntil > curNow) {
                val remainingSec = ((coolUntil - curNow) / 1000L).coerceAtLeast(1L)
                attempts.add(
                    ProviderTranscriptResult(
                        provider = id,
                        ok = false,
                        text = "",
                        latencyMs = 0L,
                        model = cfg.resolvedModel(id),
                        error = "Skipped (circuit open — cooldown ${remainingSec}s)",
                    ),
                )
                continue
            }
            val res = executeProviderAudioWithTimeout(id, cfg, clip)
            attempts.add(res)
            if (res.ok) {
                val elapsed = SystemClock.elapsedRealtime() - totalStart
                val note = if (attempts.size > 1) {
                    "Failover -> ${id.shortLabel} (${res.latencyMs}ms after ${attempts.size - 1} retry)"
                } else {
                    "${id.shortLabel} (${res.latencyMs}ms)"
                }
                return EnsembleTranscriptionResult(
                    ok = true,
                    finalText = res.text,
                    isNoSpeech = res.isNoSpeech,
                    modeUsed = TranscriptionCombineMode.FAILOVER,
                    judgeLabel = id.shortLabel,
                    agreementPercent = 100,
                    totalLatencyMs = elapsed,
                    providerResults = attempts,
                    summary = note,
                )
            }
        }
        val elapsed = SystemClock.elapsedRealtime() - totalStart
        return TranscriptConsensus.resolveByVoting(
            results = attempts,
            modeUsed = TranscriptionCombineMode.FAILOVER,
            totalLatencyMs = elapsed,
            preferredOrder = ordered,
        )
    }

    private suspend fun runProvidersInParallel(
        config: TranscriberConfig,
        ready: List<TranscriberProviderId>,
        clip: PreparedAudioClip,
    ): List<ProviderTranscriptResult> = coroutineScope {
        val now = SystemClock.elapsedRealtime()
        ready.map { id ->
            async(Dispatchers.IO) {
                val cfg = config.provider(id)
                val coolUntil = cooldownUntilMs[id] ?: 0L
                if (coolUntil > now) {
                    val remainingSec = ((coolUntil - now) / 1000L).coerceAtLeast(1L)
                    return@async ProviderTranscriptResult(
                        provider = id,
                        ok = false,
                        text = "",
                        latencyMs = 0L,
                        model = cfg.resolvedModel(id),
                        error = "Skipped (circuit open — cooldown ${remainingSec}s)",
                    )
                }
                executeProviderAudioWithTimeout(id, cfg, clip)
            }
        }.awaitAll()
    }

    private suspend fun runGoldFusionEnsemble(
        config: TranscriberConfig,
        ready: List<TranscriberProviderId>,
        clip: PreparedAudioClip,
        history: List<String>,
        totalStart: Long,
    ): EnsembleTranscriptionResult {
        val results = runProvidersInParallel(config, ready, clip)
        val succeeded = results.filter { it.ok }
        val speechResults = succeeded.filter { !it.isNoSpeech && it.text.isNotBlank() }
        val noSpeechCount = succeeded.size - speechResults.size

        if (speechResults.isEmpty()) {
            return TranscriptConsensus.resolveByVoting(
                results = results,
                modeUsed = TranscriptionCombineMode.GOLD_FUSION,
                totalLatencyMs = SystemClock.elapsedRealtime() - totalStart,
                preferredOrder = ready,
            )
        }

        // If a strict majority of succeeded engines heard NO speech and the lone outlier is short or quiet,
        // trust consensus [NO_SPEECH] immediately instead of letting an LLM judge amplify a noise hallucination.
        if (noSpeechCount > speechResults.size && speechResults.size == 1) {
            val loneTokens = TranscriptConsensus.tokenize(
                TranscriptConsensus.stripForContextHistory(speechResults.first().text),
            )
            if (loneTokens.size <= 4 || clip.rmsDb < -34f) {
                return TranscriptConsensus.resolveByVoting(
                    results = results,
                    modeUsed = TranscriptionCombineMode.GOLD_FUSION,
                    totalLatencyMs = SystemClock.elapsedRealtime() - totalStart,
                    preferredOrder = ready,
                )
            }
        }

        val agreementPct = TranscriptConsensus.computeAgreementPercent(
            speechResults = speechResults,
            totalSucceeded = succeeded.size,
        )
        val enginesDisagreed = succeeded.size >= 2 && agreementPct < 80
        val singleRawAsrNeedsPolish = speechResults.size == 1 &&
            run {
                val only = speechResults.first()
                if (only.provider == TranscriberProviderId.GOOGLE_GEMINI &&
                    !only.model.contains("transcribe", ignoreCase = true)
                ) {
                    false
                } else {
                    val isRawAsr = only.provider == TranscriberProviderId.HUGGING_FACE ||
                        only.provider == TranscriberProviderId.MUSE_AI ||
                        isLikelyAsrModel(only.model)
                    val missingBengaliTranslation = only.text.any { it in '\u0980'..'\u09FF' } &&
                        !only.text.contains('(')
                    isRawAsr || missingBengaliTranslation
                }
            }

        val shouldFuseWithLlm = config.fusionJudge != FusionJudgePreference.LOCAL_VOTE &&
            (succeeded.size >= 2 || singleRawAsrNeedsPolish)

        if (shouldFuseWithLlm) {
            val judgeCandidates = orderedFusionJudgeProviders(
                config = config,
                preferAudioGrounded = enginesDisagreed,
                cooldownUntilMs = cooldownUntilMs,
                nowMs = SystemClock.elapsedRealtime(),
            )
            if (judgeCandidates.isNotEmpty()) {
                val textFusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(
                    candidates = succeeded,
                    languageMode = clip.languageMode,
                    levelDb = clip.rmsDb,
                    recentContext = history,
                    hasAttachedAudio = false,
                    adaptiveHints = clip.adaptiveHints,
                )
                val audioFusionPrompt by lazy {
                    TranscriptConsensus.buildGoldFusionPrompt(
                        candidates = succeeded,
                        languageMode = clip.languageMode,
                        levelDb = clip.rmsDb,
                        recentContext = history,
                        hasAttachedAudio = true,
                        adaptiveHints = clip.adaptiveHints,
                    )
                }
                for (judgeId in judgeCandidates) {
                    val judgeCfg = config.provider(judgeId)
                    val judgeStart = SystemClock.elapsedRealtime()
                    val attachAudioForDisagreement =
                        judgeId == TranscriberProviderId.GOOGLE_GEMINI && enginesDisagreed
                    var judgeRes = withTimeoutOrNull(JUDGE_TIMEOUT_MS.milliseconds) {
                        callTextFusionJudge(
                            id = judgeId,
                            cfg = judgeCfg,
                            fusionPrompt = if (attachAudioForDisagreement) audioFusionPrompt else textFusionPrompt,
                            inlineAudioBase64 = if (attachAudioForDisagreement) clip.enhancedWavBase64 else null,
                        )
                    }
                    if (judgeRes == null) {
                        recordProviderOutcome(judgeId, ok = false, httpCode = 504)
                    }
                    if (attachAudioForDisagreement && (judgeRes == null || !judgeRes.first)) {
                        judgeRes = withTimeoutOrNull(JUDGE_TIMEOUT_MS.milliseconds) {
                            callTextFusionJudge(judgeId, judgeCfg, textFusionPrompt, inlineAudioBase64 = null)
                        }
                        if (judgeRes == null) {
                            recordProviderOutcome(judgeId, ok = false, httpCode = 504)
                        }
                    }
                    val judgeMs = SystemClock.elapsedRealtime() - judgeStart

                    if (judgeRes != null && judgeRes.first) {
                        val rawJudgeOutput = judgeRes.second
                        val refined = DistilledHintsEngine.parseAndValidateRefinement(rawJudgeOutput)
                        val cleaned = TranscriptCleaner.clean(
                            rawText = judgeRes.second,
                            clipRmsDb = clip.rmsDb,
                            languageMode = clip.languageMode,
                            recentContext = history,
                            vadPeakProb = clip.vadPeakProb,
                        )
                        // Derive finalText / isNoSpeech from the schema-validated refined segment
                        // when the judge emitted valid structured output; fall back to the
                        // plain-text cleaner result otherwise.
                        val textAndNoSpeech = when (refined) {
                            null -> cleaned.text to cleaned.isNoSpeech
                            else -> when (refined.origin) {
                                TranscriptOrigin.FOREGROUND_SPEECH -> {
                                    val bn = refined.bnVerbatim
                                    val en = refined.enTranslation
                                    val base = bn ?: cleaned.text
                                    val text = if (en?.isNotBlank() == true && base.isNotBlank()) "$base ($en)" else base
                                    text to (text == "[NO_SPEECH]" || cleaned.isNoSpeech)
                                }
                                else -> "[NO_SPEECH]" to true
                            }
                        }
                        val finalText = textAndNoSpeech.first
                        val isNoSpeech = textAndNoSpeech.second
                        val judgePreview = finalText.replace('\n', ' ').take(100)
                        Log.i(
                            TAG,
                            "Judge ${judgeId.shortLabel} ok (${judgeMs}ms, audio=$attachAudioForDisagreement, match=$agreementPct%, noSpeech=$isNoSpeech, refined=${refined != null}): $judgePreview",
                        )
                        val totalElapsed = SystemClock.elapsedRealtime() - totalStart
                        return EnsembleTranscriptionResult(
                            ok = true,
                            finalText = finalText,
                            isNoSpeech = isNoSpeech,
                            modeUsed = TranscriptionCombineMode.GOLD_FUSION,
                            judgeLabel = "Judge: ${judgeId.shortLabel} (${judgeMs}ms)",
                            agreementPercent = agreementPct,
                            totalLatencyMs = totalElapsed,
                            providerResults = results,
                            summary = "Gold Fusion • ${speechResults.size}/${results.size} engines • $agreementPct% match • Judge: ${judgeId.shortLabel}",
                            refinedSegment = refined,
                        )
                    } else {
                        Log.w(
                            TAG,
                            "Gold Fusion judge ${judgeId.shortLabel} failed (${judgeRes?.second ?: "timeout"}), trying next judge",
                        )
                    }
                }
            }
        }

        return TranscriptConsensus.resolveByVoting(
            results = results,
            modeUsed = TranscriptionCombineMode.GOLD_FUSION,
            totalLatencyMs = SystemClock.elapsedRealtime() - totalStart,
            preferredOrder = ready,
        )
    }

    /**
     * Appends a trailing "(English translation)" when the winning transcript has Bengali
     * speech but no English subline (typical for raw Whisper/Muse/Parakeet single-engine
     * output). Uses the configured LLM judge providers with a short timeout; returns the
     * original result unchanged when translation is unneeded or every judge fails.
     */
    private suspend fun ensureEnglishTranslation(
        config: TranscriberConfig,
        result: EnsembleTranscriptionResult,
    ): EnsembleTranscriptionResult {
        if (!result.ok || result.isNoSpeech) return result
        val text = result.finalText.trim()
        if (text.isEmpty() || !needsEnglishTranslation(text)) return result
        val source = TranscriptConsensus.stripForContextHistory(text)
        if (source.isBlank()) return result
        val prompt = buildBengaliTranslationPrompt(source)
        val judges = orderedFusionJudgeProviders(
            config = config,
            preferAudioGrounded = false,
            cooldownUntilMs = cooldownUntilMs,
            nowMs = SystemClock.elapsedRealtime(),
        )
        for (judgeId in judges) {
            val translated = withTimeoutOrNull(TRANSLATION_TIMEOUT_MS.milliseconds) {
                callTextFusionJudge(
                    id = judgeId,
                    cfg = config.provider(judgeId),
                    fusionPrompt = prompt,
                    inlineAudioBase64 = null,
                )
            } ?: continue
            if (!translated.first) continue
            val clean = cleanEnglishTranslation(translated.second)
            if (clean.isNotBlank()) {
                Log.i(TAG, "Translated Bengali-only transcript via ${judgeId.shortLabel}: ${clean.take(80)}")
                return result.copy(finalText = "$text ($clean)")
            }
        }
        return result
    }

    private fun buildBengaliTranslationPrompt(bengaliText: String): String = buildString {
        appendLine("Translate the following Bengali speech transcript into natural English.")
        appendLine("Output ONLY the English translation — no Bengali, no quotes, no preamble, no explanations.")
        appendLine("Translate only what is written. Do not guess at or substitute a similar-looking word for one you do not recognise; keep such a word transliterated in [brackets].")
        appendLine()
        appendLine(bengaliText.take(600))
    }

    private fun recordProviderOutcome(id: TranscriberProviderId, ok: Boolean, httpCode: Int) {
        if (ok) {
            consecutiveFailures.remove(id)
            cooldownUntilMs.remove(id)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val fails = consecutiveFailures.merge(id, 1, Int::plus) ?: 1
        when {
            httpCode == 401 || httpCode == 403 -> {
                cooldownUntilMs[id] = now + AUTH_FAILURE_COOLDOWN_MS
                Log.w(TAG, "${id.shortLabel} circuit opened for ${AUTH_FAILURE_COOLDOWN_MS / 1000}s (HTTP $httpCode auth failure)")
            }
            httpCode == 402 -> {
                cooldownUntilMs[id] = now + QUOTA_EXHAUSTED_COOLDOWN_MS
                Log.w(TAG, "${id.shortLabel} circuit opened for ${QUOTA_EXHAUSTED_COOLDOWN_MS / 1000}s (HTTP 402 quota exhausted)")
            }
            httpCode == 429 -> {
                cooldownUntilMs[id] = now + RATE_LIMIT_COOLDOWN_MS
            }
            fails >= CIRCUIT_BREAKER_THRESHOLD -> {
                val exponent = (fails - CIRCUIT_BREAKER_THRESHOLD).coerceAtMost(3)
                val cooldownMs = (BASE_CIRCUIT_COOLDOWN_MS * (1L shl exponent)).coerceAtMost(MAX_CIRCUIT_COOLDOWN_MS)
                cooldownUntilMs[id] = now + cooldownMs
                Log.w(TAG, "${id.shortLabel} circuit opened for ${cooldownMs / 1000}s after $fails consecutive failures (HTTP $httpCode)")
            }
            httpCode in 500..599 -> {
                cooldownUntilMs[id] = maxOf(cooldownUntilMs[id] ?: 0L, now + SERVER_ERROR_COOLDOWN_MS)
            }
        }
    }

    private suspend fun executeProviderAudio(
        id: TranscriberProviderId,
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
    ): ProviderTranscriptResult {
        val started = SystemClock.elapsedRealtime()
        val configuredModel = cfg.resolvedModel(id)
        val rawResult = try {
            when (id) {
                TranscriberProviderId.GOOGLE_GEMINI -> callGoogleGeminiAudio(cfg, clip)
                TranscriberProviderId.MUSE_AI -> callMuseAiAudio(cfg, clip)
                TranscriberProviderId.FREE_LLM_API -> callOpenAiCompatibleAudio(id, cfg, clip)
                TranscriberProviderId.HUGGING_FACE -> callHuggingFaceAsr(cfg, clip)
                TranscriberProviderId.NVIDIA -> callNvidiaAudio(cfg, clip)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ProviderRawOutcome(
                ok = false,
                text = "",
                error = e.message ?: e.javaClass.simpleName,
                httpCode = 0,
                actualModel = configuredModel,
            )
        }
        val latency = SystemClock.elapsedRealtime() - started
        val resolvedModel = rawResult.actualModel.ifBlank { configuredModel }

        recordProviderOutcome(id, rawResult.ok, rawResult.httpCode)

        if (!rawResult.ok) {
            Log.w(TAG, "${id.shortLabel} ($resolvedModel) failed (${latency}ms): ${rawResult.error}")
            return ProviderTranscriptResult(
                provider = id,
                ok = false,
                text = "",
                latencyMs = latency,
                model = resolvedModel,
                error = rawResult.error.ifBlank { "Request failed" },
            )
        }

        val cleaned = TranscriptCleaner.clean(
            rawText = rawResult.text,
            clipRmsDb = clip.rmsDb,
            languageMode = clip.languageMode,
            recentContext = clip.recentContext,
            promptHint = if (rawResult.usedWhisperPrompt) clip.whisperPrompt else "",
            vadPeakProb = clip.vadPeakProb,
            negativeSamples = distilledHints.negativeHallucinationSamples,
            durationSec = clip.durationSec,
        )

        // On-device LiteRT correction pass: fix common Bengali ASR errors locally
        // before the result reaches the consensus/voting stage.
        var locallyCorrected = cleaned.text
        if (clip.languageMode == TranscriptLanguageMode.BENGALI_ONLY && cleaned.text.isNotBlank()) {
            val corrected =
                runCatching { adaptationEngine.correctLocally(cleaned.text) }.getOrDefault(cleaned.text)
            if (corrected != cleaned.text) {
                Log.i(
                    TAG,
                    "LiteRT local correction: '${cleaned.text.take(60)}' -> '${corrected.take(60)}'"
                )
                locallyCorrected = corrected
            }
        }

        val preview = locallyCorrected.replace('\n', ' ').take(100)
        Log.i(TAG, "${id.shortLabel} ($resolvedModel) ok (${latency}ms, noSpeech=${cleaned.isNoSpeech}): $preview")
        return ProviderTranscriptResult(
            provider = id,
            ok = true,
            text = locallyCorrected,
            latencyMs = latency,
            model = resolvedModel,
            isNoSpeech = cleaned.isNoSpeech,
        )
    }

    private suspend fun callGoogleGeminiAudio(
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
    ): ProviderRawOutcome {
        val key = cfg.apiKey.trim()
        val configuredModel = cfg.resolvedModel(TranscriberProviderId.GOOGLE_GEMINI)
        if (key.isBlank()) return ProviderRawOutcome(ok = false, text = "", error = "Missing Gemini API key", actualModel = configuredModel)
        val base = cfg.resolvedBaseUrl(TranscriberProviderId.GOOGLE_GEMINI).trimEnd('/')
        val headers = mapOf("x-goog-api-key" to key)

        var activeModel = resolvedGeminiModelOverrides[configuredModel] ?: configuredModel

        // Dedicated Google `gemini-3.5-transcribe` path via Interactions API (`/v1beta/interactions`).
        // Automatically falls back to `gemini-2.5-flash` on `:generateContent` if HTTP 400/404/410
        // rejects Interactions or model access so live transcription never fails.
        if (activeModel.equals(GEMINI_TRANSCRIBE_MODEL, ignoreCase = true)) {
            val langCodes = JSONArray().apply { put("bn-BD") }
            val interactionsPayload = JSONObject().apply {
                put("model", activeModel)
                put(
                    "input",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "audio")
                            .put("data", clip.enhancedWavBase64)
                            .put("mime_type", "audio/wav"),
                    ),
                )
                put(
                    "generation_config",
                    JSONObject().put(
                        "transcription_config",
                        JSONObject()
                            .put("language_codes", langCodes)
                            .put(
                                "mode",
                                JSONObject()
                                    .put("type", "verbatim")
                                    .put("diarization_mode", "speaker"),
                            ),
                    ),
                )
            }.toString()

            val endpoint = "$base/v1beta/interactions"
            val initialRes = httpPostJson(endpoint, interactionsPayload, headers)
            var interCode = initialRes.first
            var interBody = initialRes.second
            if (interCode == 500 || interCode == 503) {
                delay(700.milliseconds)
                currentCoroutineContext().ensureActive()
                val retry = httpPostJson(endpoint, interactionsPayload, headers)
                interCode = retry.first
                interBody = retry.second
            }

            if (interCode in 200..299 && interCode != 202) {
                val parsed = TranscriptConsensus.parseGeminiTranscribeResponse(interBody)
                return if (parsed.isNotBlank()) {
                    ProviderRawOutcome(ok = true, text = parsed, error = "", httpCode = interCode, actualModel = activeModel)
                } else {
                    ProviderRawOutcome(ok = true, text = "[NO_SPEECH]", error = "", httpCode = interCode, actualModel = activeModel)
                }
            }

            if (interCode in setOf(401, 403)) {
                return ProviderRawOutcome(
                    ok = false,
                    text = "",
                    error = "HTTP $interCode: ${extractErrorMessage(interBody)}",
                    httpCode = interCode,
                    actualModel = activeModel,
                )
            }
            Log.w(
                TAG,
                "Gemini '$activeModel' Interactions API returned HTTP $interCode (${extractErrorMessage(interBody)}); falling back to gemini-2.5-flash :generateContent",
            )
            activeModel = "gemini-2.5-flash"
        }

        fun buildRequestBody(targetModel: String): String {
            val genConfig = JSONObject()
                .put("temperature", 0.0)
                .put("maxOutputTokens", 1024)
            if (targetModel.contains("2.5") && targetModel.contains("flash", ignoreCase = true)) {
                genConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }
            return JSONObject().apply {
                if (clip.geminiSystemPrompt.isNotBlank()) {
                    put(
                        "systemInstruction",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", clip.geminiSystemPrompt)),
                        ),
                    )
                }
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().apply {
                            put(
                                "parts",
                                JSONArray()
                                    .put(JSONObject().put("text", clip.audioPrompt))
                                    .put(
                                        JSONObject().put(
                                            "inlineData",
                                            JSONObject()
                                                .put("mimeType", "audio/wav")
                                                .put("data", clip.enhancedWavBase64),
                                        ),
                                    ),
                            )
                        },
                    ),
                )
                put("generationConfig", genConfig)
            }.toString()
        }

        suspend fun postModel(targetModel: String): Pair<Int, String> {
            val endpoint = "$base/v1beta/models/$targetModel:generateContent"
            val body = buildRequestBody(targetModel)
            val initial = httpPostJson(endpoint, body, headers)
            var code = initial.first
            var text = initial.second
            if (code == 500 || code == 503) {
                delay(700.milliseconds)
                currentCoroutineContext().ensureActive()
                val retry = httpPostJson(endpoint, body, headers)
                code = retry.first
                text = retry.second
            }
            return code to text
        }

        val postRes = postModel(activeModel)
        var code = postRes.first
        var text = postRes.second
        if (code in setOf(0, 404, 408, 410, 429, 500, 502, 503, 504)) {
            val origCode = code
            val fallbacks = buildGeminiFallbackModels(activeModel, text)
            for (fallbackModel in fallbacks) {
                currentCoroutineContext().ensureActive()
                val fbRes = postModel(fallbackModel)
                val fbCode = fbRes.first
                val fbText = fbRes.second
                if (fbCode in 200..299 && fbCode != 202) {
                    Log.i(TAG, "Gemini model '$activeModel' returned HTTP $origCode; recovered via '$fallbackModel'")
                    if (origCode == 404 || origCode == 410) {
                        resolvedGeminiModelOverrides[configuredModel] = fallbackModel
                    }
                    activeModel = fallbackModel
                    code = fbCode
                    text = fbText
                    break
                } else if (fbCode in setOf(401, 403)) {
                    activeModel = fallbackModel
                    code = fbCode
                    text = fbText
                    break
                }
            }
        }
        if (code !in 200..299 || code == 202) {
            return ProviderRawOutcome(ok = false, text = "", error = "HTTP $code: ${extractErrorMessage(text)}", httpCode = code, actualModel = activeModel)
        }
        val parsed = extractGeminiText(text)
        if (parsed.isBlank()) {
            return ProviderRawOutcome(ok = false, text = "", error = "Empty Gemini transcript response", httpCode = code, actualModel = activeModel)
        }
        return ProviderRawOutcome(ok = true, text = parsed, error = "", httpCode = code, actualModel = activeModel)
    }

    /**
     * Meta Muse Voice Transcribe (`/v1/asr/transcribe`) with `mode = "DIARIZATION"`.
     * Uses Path B speech-boosted 16 kHz WAV and optional Adaptive Memory vocabulary `keywords`,
     * retrying cleanly without `keywords` if HTTP 400 rejects them.
     */
    private suspend fun callMuseAiAudio(
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
    ): ProviderRawOutcome {
        val key = cfg.apiKey.trim()
        val model = cfg.resolvedModel(TranscriberProviderId.MUSE_AI)
        if (key.isBlank()) {
            return ProviderRawOutcome(ok = false, text = "", error = "Missing Meta Muse API key", actualModel = model)
        }
        val apiBase = normalizeOpenAiBaseUrl(cfg.resolvedBaseUrl(TranscriberProviderId.MUSE_AI))
        val endpoint = "$apiBase/asr/transcribe"
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "Accept" to "text/plain",
        )

        fun buildRequestJson(includeKeywords: Boolean): String = JSONObject().apply {
            put("model", model)
            put("audioEncoding", "WAV")
            put("mode", "DIARIZATION")
            if (includeKeywords && clip.vocabularyKeywords.isNotEmpty()) {
                val kwArr = JSONArray()
                clip.vocabularyKeywords.take(25).forEach { kw -> kwArr.put(kw) }
                put("keywords", kwArr)
            }
        }.toString()

        val sendKeywords = clip.vocabularyKeywords.isNotEmpty()
        val postRes = httpPostMuseAsrMultipart(
            urlStr = endpoint,
            headers = headers,
            requestJson = buildRequestJson(includeKeywords = sendKeywords),
            wavBytes = clip.cleanAsrWav,
        )
        var code = postRes.first
        var body = postRes.second
        if (sendKeywords && (code == 400 || code == 422)) {
            currentCoroutineContext().ensureActive()
            val retry = httpPostMuseAsrMultipart(
                urlStr = endpoint,
                headers = headers,
                requestJson = buildRequestJson(includeKeywords = false),
                wavBytes = clip.cleanAsrWav,
            )
            code = retry.first
            body = retry.second
        }
        if (code == 500 || code == 503) {
            delay(700.milliseconds)
            currentCoroutineContext().ensureActive()
            val retry = httpPostMuseAsrMultipart(
                urlStr = endpoint,
                headers = headers,
                requestJson = buildRequestJson(includeKeywords = false),
                wavBytes = clip.cleanAsrWav,
            )
            code = retry.first
            body = retry.second
        }
        if (code !in 200..299 || code == 202) {
            return ProviderRawOutcome(ok = false, text = "", error = "HTTP $code: ${extractErrorMessage(body)}", httpCode = code, actualModel = model)
        }
        val parsed = TranscriptConsensus.parseMuseDiarizedText(body)
        return if (parsed.isNotBlank()) {
            ProviderRawOutcome(ok = true, text = parsed, error = "", httpCode = code, actualModel = model)
        } else {
            ProviderRawOutcome(ok = true, text = "[NO_SPEECH]", error = "", httpCode = code, actualModel = model)
        }
    }

    /**
     * NVIDIA hosted audio routing:
     * 1. Bengali-mode / Original-mode audio on hosted parakeet — the English-only engine — is routed
     *    to the Bengali-capable Omni multimodal engine on the hosted NIM with thinking disabled.
     * 2. Dedicated Parakeet CTC 1.1B ASR via NVCF REST (`*.invocation.api.nvcf.nvidia.com/v1/audio/transcriptions`)
     *    — the NVCF endpoint only accepts `language=en-US` (probed: Bengali codes rejected,
     *    missing language rejected with 400).
     * 3. Multimodal Omni audio models (`nvidia/nemotron-3-nano-omni-30b-a3b-reasoning`, `microsoft/phi-4-multimodal-instruct`)
     *    on `https://integrate.api.nvidia.com/v1/chat/completions` with `NVCF-POLL-SECONDS` and `input_audio` -> `audio_url` fallback.
     * 4. Self-hosted NIM containers on custom base URLs fall through to standard OpenAI-compatible routing.
     */
    private suspend fun callNvidiaAudio(
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
    ): ProviderRawOutcome {
        val model = cfg.resolvedModel(TranscriberProviderId.NVIDIA)
        val rawBase = cfg.resolvedBaseUrl(TranscriberProviderId.NVIDIA)
        val headers = buildOpenAiAuthHeaders(cfg.apiKey).toMutableMap().apply {
            put("NVCF-POLL-SECONDS", NVCF_POLL_SECONDS)
        }

        val isHostedNvidia = rawBase.contains("nvidia.com", ignoreCase = true)
        val isNvcfInvocationUrl = rawBase.contains("invocation.api.nvcf.nvidia.com", ignoreCase = true)
        val isParakeetRest = model.contains("parakeet-ctc-1.1b", ignoreCase = true)

        // Explicit NVCF invocation URLs take precedence over the default hosted integrate.api.nvidia.com routing.
        if (isNvcfInvocationUrl) {
            val clean = rawBase.trimEnd('/')
            val endpoint = if (clean.endsWith("/audio/transcriptions")) clean else "$clean/v1/audio/transcriptions"
            return callNvidiaNvcfRivaRest(endpoint, headers, clip, model)
        }

        // Hosted parakeet is English-only — the NVCF endpoint rejects Bengali language codes
        // ("Model not found for language bn-IN") — so Bengali-mode audio is routed to the
        // Bengali-capable Omni multimodal engine on the hosted NIM instead.
        if (isHostedNvidia && isParakeetRest) {
            return callOpenAiCompatibleAudio(
                id = TranscriberProviderId.NVIDIA,
                cfg = cfg.copy(model = NVIDIA_OMNI_MODEL),
                clip = clip,
                extraHeaders = mapOf("NVCF-POLL-SECONDS" to NVCF_POLL_SECONDS),
            )
        }

        return callOpenAiCompatibleAudio(
            id = TranscriberProviderId.NVIDIA,
            cfg = cfg,
            clip = clip,
            extraHeaders = mapOf("NVCF-POLL-SECONDS" to NVCF_POLL_SECONDS),
        )
    }

    private suspend fun callNvidiaNvcfRivaRest(
        endpoint: String,
        headers: Map<String, String>,
        clip: PreparedAudioClip,
        model: String,
    ): ProviderRawOutcome {
        val boundary = "----RemoteMonitorNvcfWav${System.nanoTime()}"
        val fields = linkedMapOf(
            // Hosted Riva parakeet only accepts en-US (probe: bn/bn-IN rejected with 404,
            // missing language rejected with 400). Bengali-mode audio is routed to the Omni
            // multimodal engine above, so this field is fixed.
            "language" to "en-US",
            "response_format" to "json",
        )
        val postRes = httpPostMultipartWav(
            urlStr = endpoint,
            headers = headers,
            boundary = boundary,
            formFields = fields,
            wavBytes = clip.cleanAsrWav,
        )
        val code = postRes.first
        val body = postRes.second
        if (code !in 200..299 || code == 202) {
            val msg = if (code == 202) "HTTP 202: NVCF job still pending" else "HTTP $code: ${extractErrorMessage(body)}"
            return ProviderRawOutcome(ok = false, text = "", error = msg, httpCode = code, actualModel = model)
        }
        if (body.isBlank()) {
            return ProviderRawOutcome(ok = false, text = "", error = "Empty NVCF ASR response body", httpCode = code, actualModel = model)
        }
        val text = runCatching {
            JSONObject(body).optString("text", "").trim()
        }.getOrElse { body.trim() }
        return ProviderRawOutcome(ok = true, text = text, error = "", httpCode = code, actualModel = model)
    }

    private suspend fun callOpenAiCompatibleAudio(
        id: TranscriberProviderId,
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ProviderRawOutcome {
        val apiBase = normalizeOpenAiBaseUrl(cfg.resolvedBaseUrl(id))
        val model = cfg.resolvedModel(id)
        val headers = buildOpenAiAuthHeaders(cfg.apiKey) + extraHeaders

        val preferWhisper = when (cfg.transport) {
            OpenAiAudioTransport.WHISPER_ENDPOINT -> true
            OpenAiAudioTransport.CHAT_AUDIO -> false
            OpenAiAudioTransport.AUTO -> isLikelyAsrModel(model)
        }

        val first = if (preferWhisper) {
            callOpenAiWhisperMultipart(apiBase, model, headers, clip)
        } else {
            callOpenAiChatInputAudio(apiBase, model, headers, clip)
        }

        if (first.ok || cfg.transport != OpenAiAudioTransport.AUTO) {
            return first
        }

        val retryAlternate = first.httpCode in setOf(400, 404, 405, 415, 422, 501)
        if (!retryAlternate) return first

        currentCoroutineContext().ensureActive()
        val second = if (preferWhisper) {
            callOpenAiChatInputAudio(apiBase, model, headers, clip)
        } else {
            callOpenAiWhisperMultipart(apiBase, model, headers, clip)
        }
        return if (second.ok) second else first
    }

    private suspend fun callOpenAiWhisperMultipart(
        apiBase: String,
        model: String,
        headers: Map<String, String>,
        clip: PreparedAudioClip,
    ): ProviderRawOutcome {
        val endpoint = "$apiBase/audio/transcriptions"
        val boundary = "----RemoteMonitorWavBoundary${System.nanoTime()}"
        val coreFields = linkedMapOf(
            "model" to model,
            "response_format" to "verbose_json",
            "temperature" to "0",
        )
        // Bengali-only: always force language="bn" so Whisper stays in Bengali script.
        clip.languageMode.isoCode?.let { coreFields["language"] = it }
        coreFields.putIfAbsent("language", "bn")
        if (clip.whisperPrompt.isNotBlank()) {
            coreFields["prompt"] = clip.whisperPrompt
        }

        // Anti-hallucination guardrails for Whisper-compatible servers:
        // condition_on_previous_text=false, no_speech_threshold=0.68, compression_ratio_threshold=2.2
        val guardedFields = LinkedHashMap(coreFields).apply {
            put("condition_on_previous_text", "false")
            put("no_speech_threshold", "0.68")
            put("compression_ratio_threshold", "2.2")
        }

        val initial = httpPostMultipartWav(
            urlStr = endpoint,
            headers = headers,
            boundary = boundary,
            formFields = guardedFields,
            wavBytes = clip.cleanAsrWav,
        )
        var code = initial.first
        var body = initial.second
        if (code == 400 || code == 422) {
            // Graceful fallback for strict OpenAI proxies that reject non-standard multipart fields
            Log.w(
                TAG,
                "Whisper endpoint ($endpoint, model=$model) rejected anti-hallucination guard fields (HTTP $code); retrying with core fields only",
            )
            val retry = httpPostMultipartWav(
                urlStr = endpoint,
                headers = headers,
                boundary = "----RemoteMonitorWavFallback${System.nanoTime()}",
                formFields = coreFields,
                wavBytes = clip.cleanAsrWav,
            )
            code = retry.first
            body = retry.second
        }
        if (code !in 200..299) {
            return ProviderRawOutcome(ok = false, text = "", error = "HTTP $code: ${extractErrorMessage(body)}", httpCode = code, actualModel = model)
        }
        if (body.isBlank()) {
            return ProviderRawOutcome(ok = false, text = "", error = "Empty Whisper response body", httpCode = code, actualModel = model)
        }
        val text = parseWhisperVerboseJson(
            body = body,
            languageMode = clip.languageMode,
            clipRmsDb = clip.rmsDb,
        )
        return ProviderRawOutcome(
            ok = true,
            text = text,
            error = "",
            httpCode = code,
            actualModel = model,
            usedWhisperPrompt = clip.whisperPrompt.isNotBlank(),
        )
    }

    private suspend fun callOpenAiChatInputAudio(
        apiBase: String,
        model: String,
        headers: Map<String, String>,
        clip: PreparedAudioClip,
    ): ProviderRawOutcome {
        val endpoint = "$apiBase/chat/completions"

        // Format 1: OpenAI standard `input_audio`
        val inputAudioParts = JSONArray()
            .put(JSONObject().put("type", "text").put("text", clip.audioPromptNoContext))
            .put(
                JSONObject()
                    .put("type", "input_audio")
                    .put(
                        "input_audio",
                        JSONObject()
                            .put("data", clip.enhancedWavBase64)
                            .put("format", "wav"),
                    ),
            )
        val first = postChatAudioPayload(endpoint, model, clip.audioSystemPrompt, inputAudioParts, headers)
        if (first.ok || first.httpCode !in setOf(400, 422)) return first

        currentCoroutineContext().ensureActive()
        // Format 2: `audio_url` data URI (widely accepted by vLLM / SGLang / NVIDIA NIM / LiteLLM)
        val audioUrlParts = JSONArray()
            .put(JSONObject().put("type", "text").put("text", clip.audioPromptNoContext))
            .put(
                JSONObject()
                    .put("type", "audio_url")
                    .put(
                        "audio_url",
                        JSONObject().put("url", "data:audio/wav;base64,${clip.enhancedWavBase64}"),
                    ),
            )
        val second = postChatAudioPayload(endpoint, model, clip.audioSystemPrompt, audioUrlParts, headers)
        if (second.ok || second.httpCode !in setOf(400, 422)) return if (second.ok) second else first

        // Format 3: Inline `<audio>` tag (for NVIDIA Phi-4 Multimodal)
        if (model.contains("phi-4", ignoreCase = true)) {
            currentCoroutineContext().ensureActive()
            val inlineContent = "${clip.audioPromptNoContext}\n<audio src=\"data:audio/wav;base64,${clip.enhancedWavBase64}\" />"
            val third = postChatAudioPayload(endpoint, model, clip.audioSystemPrompt, inlineContent, headers)
            if (third.ok) return third
        }
        return first
    }

    private suspend fun postChatAudioPayload(
        endpoint: String,
        model: String,
        systemPrompt: String,
        content: Any,
        headers: Map<String, String>,
    ): ProviderRawOutcome {
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(
                JSONObject()
                    .put("role", "system")
                    .put("content", systemPrompt),
            )
        }
        messages.put(
            JSONObject()
                .put("role", "user")
                .put("content", content),
        )
        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", 0.0)
            put("max_tokens", 1024)
            if (isThinkingControlModel(model)) {
                put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            }
            put("messages", messages)
        }.toString()

        val postRes = httpPostJson(endpoint, payload, headers)
        val code = postRes.first
        val body = postRes.second
        if (code !in 200..299 || code == 202) {
            val msg = if (code == 202) "HTTP 202: async response still pending" else "HTTP $code: ${extractErrorMessage(body)}"
            return ProviderRawOutcome(ok = false, text = "", error = msg, httpCode = code, actualModel = model)
        }
        // Never leak raw chain-of-thought reasoning_content as transcript text.
        val text = extractOpenAiChatText(body)
        if (text.isBlank()) {
            return ProviderRawOutcome(ok = false, text = "", error = "Empty transcript response", httpCode = code, actualModel = model)
        }
        return ProviderRawOutcome(ok = true, text = text, error = "", httpCode = code, actualModel = model)
    }

    private suspend fun callHuggingFaceAsr(
        cfg: ProviderEndpointConfig,
        clip: PreparedAudioClip,
    ): ProviderRawOutcome {
        val model = cfg.resolvedModel(TranscriberProviderId.HUGGING_FACE)
        val endpoint = if (model.startsWith("http://") || model.startsWith("https://")) {
            model
        } else {
            "${cfg.resolvedBaseUrl(TranscriberProviderId.HUGGING_FACE).trimEnd('/')}/${model.trimStart('/')}"
        }
        val headers = buildOpenAiAuthHeaders(cfg.apiKey).toMutableMap().apply {
            put("Accept", "application/json")
            put("x-wait-for-model", "true")
        }

        // Send §4.5 Whisper anti-hallucination parameters via JSON payload first;
        // fall back to raw binary audio/wav if the HuggingFace Inference Router rejects JSON parameters.
        val guardedJson = JSONObject().apply {
            put("inputs", clip.enhancedWavBase64)
            put(
                "parameters",
                JSONObject().apply {
                    put("return_timestamps", true)
                    put(
                        "generation_kwargs",
                        JSONObject().apply {
                            put("temperature", 0.0)
                            put("condition_on_previous_text", false)
                            put("language", clip.languageMode.isoCode ?: "bn")
                        },
                    )
                },
            )
        }.toString()

        val initial = httpPostJson(endpoint, guardedJson, headers)
        var code = initial.first
        var body = initial.second
        if (code == 400 || code == 415 || code == 422) {
            currentCoroutineContext().ensureActive()
            val fallback = httpPostBinary(endpoint, clip.cleanAsrWav, "audio/wav", headers)
            code = fallback.first
            body = fallback.second
        }
        if (code == 503) {
            val waitMs = runCatching {
                val est = JSONObject(body).optDouble("estimated_time", 2.5)
                (est * 1000.0).toLong().coerceIn(1_200L, 4_500L)
            }.getOrDefault(2_500L)
            delay(waitMs.milliseconds)
            currentCoroutineContext().ensureActive()
            val retry = httpPostBinary(endpoint, clip.cleanAsrWav, "audio/wav", headers)
            code = retry.first
            body = retry.second
        }
        if (code !in 200..299) {
            return ProviderRawOutcome(ok = false, text = "", error = "HTTP $code: ${extractErrorMessage(body)}", httpCode = code, actualModel = model)
        }
        if (body.isBlank()) {
            return ProviderRawOutcome(ok = false, text = "", error = "Empty HuggingFace ASR response body", httpCode = code, actualModel = model)
        }
        val text = extractHuggingFaceText(body)
        return ProviderRawOutcome(ok = true, text = text, error = "", httpCode = code, actualModel = model)
    }

    private suspend fun callTextFusionJudge(
        id: TranscriberProviderId,
        cfg: ProviderEndpointConfig,
        fusionPrompt: String,
        inlineAudioBase64: String? = null,
    ): Pair<Boolean, String> {
        return try {
            when (id) {
                TranscriberProviderId.GOOGLE_GEMINI -> {
                    val key = cfg.apiKey.trim()
                    val rawConfigured = cfg.resolvedModel(id)
                    // Never route Gold Fusion text/multimodal judging to ASR-only `gemini-3.5-transcribe`.
                    val configuredModel = if (rawConfigured.contains("transcribe", ignoreCase = true) ||
                        isLikelyAsrModel(rawConfigured)
                    ) {
                        "gemini-2.5-flash"
                    } else {
                        rawConfigured
                    }
                    val base = cfg.resolvedBaseUrl(id).trimEnd('/')
                    val headers = mapOf("x-goog-api-key" to key)
                    val parts = JSONArray().put(JSONObject().put("text", fusionPrompt))
                    if (!inlineAudioBase64.isNullOrBlank()) {
                        parts.put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", "audio/wav")
                                    .put("data", inlineAudioBase64),
                            ),
                        )
                    }
                    fun buildJudgePayload(targetModel: String): String {
                        val genConfig = JSONObject()
                            .put("temperature", 0.0)
                            .put("maxOutputTokens", 1024)
                        if (targetModel.contains("2.5") && targetModel.contains("flash", ignoreCase = true)) {
                            genConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                        }
                        return JSONObject().apply {
                            put(
                                "contents",
                                JSONArray().put(JSONObject().put("parts", parts)),
                            )
                            put("generationConfig", genConfig)
                        }.toString()
                    }

                    val activeModel = resolvedGeminiModelOverrides[configuredModel] ?: configuredModel
                    val postRes = httpPostJson(
                        urlStr = "$base/v1beta/models/$activeModel:generateContent",
                        jsonBody = buildJudgePayload(activeModel),
                        headers = headers,
                        readTimeoutMs = 20_000,
                    )
                    var code = postRes.first
                    var body = postRes.second
                    if (code in setOf(0, 404, 408, 410, 429, 500, 502, 503, 504)) {
                        val origCode = code
                        for (fallbackModel in buildGeminiFallbackModels(activeModel, body)) {
                            currentCoroutineContext().ensureActive()
                            val fbRes = httpPostJson(
                                urlStr = "$base/v1beta/models/$fallbackModel:generateContent",
                                jsonBody = buildJudgePayload(fallbackModel),
                                headers = headers,
                                readTimeoutMs = 20_000,
                            )
                            val fbCode = fbRes.first
                            val fbBody = fbRes.second
                            if (fbCode in 200..299 && fbCode != 202) {
                                if (origCode == 404 || origCode == 410) {
                                    resolvedGeminiModelOverrides[configuredModel] = fallbackModel
                                }
                                code = fbCode
                                body = fbBody
                                break
                            } else if (fbCode in setOf(401, 403)) {
                                code = fbCode
                                body = fbBody
                                break
                            }
                        }
                    }
                    recordProviderOutcome(id, ok = code in 200..299 && code != 202, httpCode = code)
                    if (code in 200..299 && code != 202) {
                        val parsed = extractGeminiText(body)
                        if (parsed.isNotBlank()) true to parsed else false to "Empty Gemini fusion output"
                    } else {
                        false to "HTTP $code: ${extractErrorMessage(body)}"
                    }
                }

                TranscriberProviderId.FREE_LLM_API,
                TranscriberProviderId.NVIDIA,
                -> {
                    val apiBase = normalizeOpenAiBaseUrl(cfg.resolvedBaseUrl(id))
                    val endpoint = "$apiBase/chat/completions"
                    val configuredModel = cfg.resolvedModel(id)
                    val judgeModels = if (isLikelyAsrModel(configuredModel) ||
                        configuredModel.contains("phi-4", ignoreCase = true) ||
                        configuredModel.contains("omni", ignoreCase = true)
                    ) {
                        if (id == TranscriberProviderId.FREE_LLM_API) {
                            listOf("auto")
                        } else {
                            listOf(
                                "nvidia/nemotron-3.5-super-vl-120b-a12b",
                                "nvidia/nemotron-3.5-lightning-30b-a3b",
                                "google/gemma-4-31b-it",
                            )
                        }
                    } else {
                        listOf(configuredModel)
                    }

                    val perModelReadTimeoutMs = if (judgeModels.size > 1) 11_000 else 20_000
                    val judgeHeaders = buildOpenAiAuthHeaders(cfg.apiKey).toMutableMap().apply {
                        if (id == TranscriberProviderId.NVIDIA) {
                            put("NVCF-POLL-SECONDS", "10")
                        }
                    }

                    var lastErr = "Fusion failed"
                    for (judgeModel in judgeModels) {
                        currentCoroutineContext().ensureActive()
                        val payload = JSONObject().apply {
                            put("model", judgeModel)
                            put("temperature", 0.0)
                            put("max_tokens", 1024)
                            if (id == TranscriberProviderId.NVIDIA || isThinkingControlModel(judgeModel)) {
                                put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
                            }
                            put(
                                "messages",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("role", "system")
                                            .put(
                                                "content",
                                                "You reconcile multi-engine speech transcripts into a single accurate transcript. Output ONLY the final transcript or [NO_SPEECH] — never include provider labels, brackets, or explanations.",
                                            ),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("role", "user")
                                            .put("content", fusionPrompt),
                                    ),
                            )
                        }.toString()
                        val postRes = try {
                            httpPostJson(
                                urlStr = endpoint,
                                jsonBody = payload,
                                headers = judgeHeaders,
                                readTimeoutMs = perModelReadTimeoutMs,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            recordProviderOutcome(id, ok = false, httpCode = 0)
                            lastErr = "$judgeModel: ${e.message ?: e.javaClass.simpleName}"
                            continue
                        }
                        val code = postRes.first
                        val body = postRes.second
                        val okResp = code in 200..299 && code != 202
                        recordProviderOutcome(id, ok = okResp, httpCode = code)
                        if (okResp) {
                            val parsed = extractOpenAiChatText(body)
                            if (parsed.isNotBlank()) return true to parsed
                            lastErr = "Empty fusion output"
                        } else {
                            lastErr = "HTTP $code: ${extractErrorMessage(body)}"
                            if (code !in setOf(202, 404, 410, 429, 500, 502, 503, 504)) break
                        }
                    }
                    false to lastErr
                }

                TranscriberProviderId.MUSE_AI -> false to "Meta Muse ASR is not a text fusion judge"

                TranscriberProviderId.HUGGING_FACE -> false to "HuggingFace ASR is not a text fusion judge"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordProviderOutcome(id, ok = false, httpCode = 504)
            false to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun isLikelyAsrModel(model: String): Boolean {
        val m = model.lowercase()
        return m.contains("whisper") ||
            m.contains("parakeet") ||
            m.contains("canary") ||
            m.contains("transcribe") ||
            m.contains("muse-voice") ||
            m.contains("-asr") ||
            m.contains("/asr") ||
            m.contains("stt")
    }

    private fun buildOpenAiAuthHeaders(apiKey: String): Map<String, String> {
        val clean = apiKey.trim()
        return if (clean.isNotBlank()) mapOf("Authorization" to "Bearer $clean") else emptyMap()
    }

    private fun openHttpConnection(urlStr: String): HttpURLConnection {
        val url = URL(urlStr)
        val host = url.host.orEmpty()
        // network_security_config permits cleartext HTTP only to loopback and allowlisted
        // Tailscale IPs (a WireGuard-encrypted overlay). Fail fast with an actionable message
        // instead of Android's generic cleartext error when a router URL points at any other
        // host over http://.
        if (url.protocol.equals("http", ignoreCase = true) && !isCleartextHttpAllowedHost(host)) {
            throw IOException(
                "Cleartext http:// to $host is blocked by Android network security. " +
                    "Use an https:// relay, forward the router to 127.0.0.1 " +
                    "(e.g. Tailscale Serve or adb reverse tcp:3001 tcp:3001), " +
                    "or add its Tailscale IP to res/xml/network_security_config.xml.",
            )
        }
        if (isTailscaleCgnatIp(host)) {
            val vpnNet = findTailscaleVpnNetwork()
            if (vpnNet != null) {
                runCatching {
                    return vpnNet.openConnection(url) as HttpURLConnection
                }
            }
        }
        return url.openConnection() as HttpURLConnection
    }

    private fun findTailscaleVpnNetwork(): Network? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        @Suppress("DEPRECATION")
        val vpnNetworks = cm.allNetworks.filter { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        return vpnNetworks.firstOrNull { net ->
            cm.getLinkProperties(net)?.linkAddresses?.any { linkAddr ->
                val addr = linkAddr.address
                addr is Inet4Address && isTailscaleCgnatIp(addr.hostAddress.orEmpty())
            } == true
        } ?: vpnNetworks.firstOrNull()
    }

    private suspend fun executeCancellableHttp(
        urlStr: String,
        block: (HttpURLConnection) -> Pair<Int, String>,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val conn = openHttpConnection(urlStr)
        val job = ctx[Job]
        val handle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { conn.disconnect() }
            }
        }
        try {
            val result = block(conn)
            ctx.ensureActive()
            result
        } catch (e: IOException) {
            // Android's own cleartext rejection ("CLEARTEXT communication to ... not permitted"):
            // happens when a Tailscale router IP passes the range check in openHttpConnection
            // but isn't listed literally in network_security_config.xml (which cannot express
            // IP ranges). Reword it into the same actionable guidance as the fail-fast check.
            if (e.message?.contains("CLEARTEXT communication to") == true) {
                val host = runCatching { URL(urlStr).host.orEmpty() }.getOrDefault("")
                throw IOException(
                    "Cleartext http:// to $host passed the Tailscale range check but is not " +
                        "listed in res/xml/network_security_config.xml. Add it there, or reach the " +
                        "router via an https:// relay / loopback forward " +
                        "(Tailscale Serve or adb reverse tcp:3001 tcp:3001).",
                    e,
                )
            }
            throw e
        } finally {
            handle?.dispose()
            runCatching { conn.inputStream?.close() }
            runCatching { conn.errorStream?.close() }
            runCatching { conn.disconnect() }
        }
    }

    private fun readStreamBounded(
        stream: InputStream?,
        maxBytes: Int = MAX_HTTP_RESPONSE_BYTES,
    ): String {
        if (stream == null) return ""
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (total < maxBytes) {
                val allowed = minOf(buf.size, maxBytes - total)
                val read = input.read(buf, 0, allowed)
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            if (total >= maxBytes) {
                Log.w(TAG, "HTTP response exceeded $maxBytes bytes; truncated")
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    private suspend fun httpGet(
        urlStr: String,
        headers: Map<String, String>,
    ): Pair<Int, String> = executeCancellableHttp(urlStr) { conn ->
        conn.requestMethod = "GET"
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        headers.forEach { entry -> conn.setRequestProperty(entry.key, entry.value) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = readStreamBounded(stream)
        code to text
    }

    private suspend fun httpPostJson(
        urlStr: String,
        jsonBody: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int = 12_000,
        readTimeoutMs: Int = 32_000,
    ): Pair<Int, String> = executeCancellableHttp(urlStr) { conn ->
        conn.requestMethod = "POST"
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("Accept", "application/json")
        headers.forEach { entry -> conn.setRequestProperty(entry.key, entry.value) }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
            writer.write(jsonBody)
            writer.flush()
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = readStreamBounded(stream)
        code to text
    }

    private suspend fun httpPostBinary(
        urlStr: String,
        payload: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int = 12_000,
        readTimeoutMs: Int = 32_000,
    ): Pair<Int, String> = executeCancellableHttp(urlStr) { conn ->
        conn.requestMethod = "POST"
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(payload.size)
        conn.setRequestProperty("Content-Type", contentType)
        headers.forEach { entry -> conn.setRequestProperty(entry.key, entry.value) }
        BufferedOutputStream(conn.outputStream).use { out ->
            out.write(payload)
            out.flush()
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = readStreamBounded(stream)
        code to text
    }

    private suspend fun httpPostMultipartWav(
        urlStr: String,
        headers: Map<String, String>,
        boundary: String,
        formFields: Map<String, String>,
        wavBytes: ByteArray,
        connectTimeoutMs: Int = 12_000,
        readTimeoutMs: Int = 32_000,
    ): Pair<Int, String> = executeCancellableHttp(urlStr) { conn ->
        conn.requestMethod = "POST"
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.setRequestProperty("Accept", "application/json")
        headers.forEach { entry -> conn.setRequestProperty(entry.key, entry.value) }
        DataOutputStream(BufferedOutputStream(conn.outputStream)).use { out ->
            val crlf = "\r\n"
            for (entry in formFields) {
                out.writeBytes("--$boundary$crlf")
                out.writeBytes("Content-Disposition: form-data; name=\"${entry.key}\"$crlf$crlf")
                out.write(entry.value.toByteArray(Charsets.UTF_8))
                out.writeBytes(crlf)
            }
            out.writeBytes("--$boundary$crlf")
            out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"ambient_clip.wav\"$crlf")
            out.writeBytes("Content-Type: audio/wav$crlf$crlf")
            out.write(wavBytes)
            out.writeBytes(crlf)
            out.writeBytes("--$boundary--$crlf")
            out.flush()
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = readStreamBounded(stream)
        code to text
    }

    private suspend fun httpPostMuseAsrMultipart(
        urlStr: String,
        headers: Map<String, String>,
        requestJson: String,
        wavBytes: ByteArray,
        connectTimeoutMs: Int = 12_000,
        readTimeoutMs: Int = 32_000,
    ): Pair<Int, String> = executeCancellableHttp(urlStr) { conn ->
        val boundary = "----RemoteMonitorMuseWav${System.nanoTime()}"
        conn.requestMethod = "POST"
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        headers.forEach { entry -> conn.setRequestProperty(entry.key, entry.value) }
        DataOutputStream(BufferedOutputStream(conn.outputStream)).use { out ->
            val crlf = "\r\n"
            out.writeBytes("--$boundary$crlf")
            out.writeBytes("Content-Disposition: form-data; name=\"request\"$crlf")
            out.writeBytes("Content-Type: application/json$crlf$crlf")
            out.write(requestJson.toByteArray(Charsets.UTF_8))
            out.writeBytes(crlf)
            out.writeBytes("--$boundary$crlf")
            out.writeBytes("Content-Disposition: form-data; name=\"audio\"; filename=\"ambient_clip.wav\"$crlf")
            out.writeBytes("Content-Type: audio/wav$crlf$crlf")
            out.write(wavBytes)
            out.writeBytes(crlf)
            out.writeBytes("--$boundary--$crlf")
            out.flush()
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = readStreamBounded(stream)
        code to text
    }

    private fun extractGeminiText(responseText: String): String {
        return runCatching {
            val parts = JSONObject(responseText)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
            buildString {
                parts?.let {
                    for (i in 0 until it.length()) {
                        val part = it.optJSONObject(i) ?: continue
                        if (part.optBoolean("thought", false)) continue
                        val t = part.optString("text").orEmpty()
                        if (t.isNotBlank()) {
                            if (isNotEmpty()) append('\n')
                            append(t)
                        }
                    }
                }
            }.trim()
        }.getOrDefault("")
    }

    private fun extractOpenAiChatText(
        responseText: String,
    ): String {
        return runCatching {
            val msg = JSONObject(responseText)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message") ?: return@runCatching ""
            when (val contentObj = msg.opt("content")) {
                is String -> contentObj.trim()
                is JSONArray -> buildString {
                    for (i in 0 until contentObj.length()) {
                        val part = contentObj.optJSONObject(i)
                        val t = part?.optString("text").orEmpty()
                        if (t.isNotBlank()) {
                            if (isNotEmpty()) append('\n')
                            append(t)
                        }
                    }
                }.trim()
                is JSONObject -> contentObj.toString().trim()
                null -> ""
                else -> contentObj.toString().trim()
            }
        }.getOrDefault("")
    }

    private fun extractHuggingFaceText(responseText: String): String {
        val trimmed = responseText.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                buildString {
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i)?.optString("text").orEmpty().trim()
                        if (t.isNotBlank()) {
                            if (isNotEmpty()) append(' ')
                            append(t)
                        }
                    }
                }.trim()
            } else {
                JSONObject(trimmed).optString("text", "").trim()
            }
        }.getOrDefault(trimmed)
    }

    private fun extractErrorMessage(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return "empty response"
        return runCatching {
            val obj = JSONObject(trimmed)
            when (val errField = obj.opt("error")) {
                is JSONObject -> errField.optString("message").ifBlank { errField.toString() }
                is String -> errField
                null -> obj.optString("message").ifBlank { obj.optString("detail", trimmed) }
                else -> obj.optString("message").ifBlank { obj.optString("detail", trimmed) }
            }
        }.getOrDefault(trimmed).take(160)
    }

    private fun serializeConfigJson(config: TranscriberConfig): String {
        val providersObj = JSONObject()
        TranscriberProviderId.entries.forEach { id ->
            val p = config.provider(id)
            providersObj.put(
                id.name,
                JSONObject().apply {
                    put("enabled", p.enabled)
                    put("apiKey", p.apiKey.trim())
                    put("baseUrl", p.baseUrl.trim())
                    put("model", p.model.trim())
                    put("transport", p.transport.name)
                },
            )
        }
        return JSONObject().apply {
            put("combineMode", config.combineMode.name)
            put("primaryProvider", config.primaryProvider.name)
            put("fusionJudge", config.fusionJudge.name)
            put("languageMode", config.languageMode.name)
            put("clipSeconds", config.clipSeconds)
            put("vadTrimEnabled", config.vadTrimEnabled)
            put("contextCarryoverEnabled", config.contextCarryoverEnabled)
            put("providers", providersObj)
        }.toString()
    }

    private fun parseConfigJson(raw: String): TranscriberConfig {
        val root = JSONObject(raw)
        val providersJson = root.optJSONObject("providers")
        val providers = TranscriberProviderId.entries.associateWith { id ->
            val pObj = providersJson?.optJSONObject(id.name)
            if (pObj == null) {
                TranscriberConfig.defaultProviderConfig(id)
            } else {
                val rawModel = pObj.optString("model", id.defaultModel)
                val migratedModel = if (id == TranscriberProviderId.GOOGLE_GEMINI &&
                    rawModel.trim().equals("gemini-2.5-flash-lite", ignoreCase = true)
                ) {
                    "gemini-3.5-flash-lite"
                } else {
                    rawModel
                }
                ProviderEndpointConfig(
                    enabled = pObj.optBoolean("enabled", id == TranscriberProviderId.GOOGLE_GEMINI),
                    apiKey = pObj.optString("apiKey", ""),
                    baseUrl = pObj.optString("baseUrl", id.defaultBaseUrl),
                    model = migratedModel,
                    transport = OpenAiAudioTransport.fromNameOrDefault(pObj.optString("transport", "")),
                )
            }
        }
        return TranscriberConfig(
            combineMode = TranscriptionCombineMode.fromNameOrDefault(root.optString("combineMode", "")),
            primaryProvider = TranscriberProviderId.fromNameOrNull(root.optString("primaryProvider", ""))
                ?: TranscriberProviderId.GOOGLE_GEMINI,
            fusionJudge = FusionJudgePreference.fromNameOrDefault(root.optString("fusionJudge", "")),
            languageMode = TranscriptLanguageMode.BENGALI_ONLY,
            clipSeconds = root.optInt("clipSeconds", 10).coerceIn(5, 25),
            vadTrimEnabled = root.optBoolean("vadTrimEnabled", true),
            contextCarryoverEnabled = root.optBoolean("contextCarryoverEnabled", true),
            providers = providers,
        )
    }

    private data class PreparedAudioClip(
        val cleanAsrWav: ByteArray,
        val enhancedWavBase64: String,
        val rmsDb: Float,
        val languageMode: TranscriptLanguageMode,
        val audioSystemPrompt: String,
        val geminiSystemPrompt: String,
        val audioPrompt: String,
        val audioPromptNoContext: String,
        val whisperPrompt: String,
        val adaptiveHints: String = "",
        val vocabularyKeywords: List<String> = emptyList(),
        val recentContext: List<String>,
        val vadPeakProb: Float = 1.0f,
        val durationSec: Float = 0f,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as PreparedAudioClip
            return cleanAsrWav.contentEquals(other.cleanAsrWav) &&
                enhancedWavBase64 == other.enhancedWavBase64 &&
                rmsDb == other.rmsDb &&
                languageMode == other.languageMode &&
                audioSystemPrompt == other.audioSystemPrompt &&
                geminiSystemPrompt == other.geminiSystemPrompt &&
                audioPrompt == other.audioPrompt &&
                audioPromptNoContext == other.audioPromptNoContext &&
                whisperPrompt == other.whisperPrompt &&
                adaptiveHints == other.adaptiveHints &&
                vocabularyKeywords == other.vocabularyKeywords &&
                recentContext == other.recentContext &&
                vadPeakProb == other.vadPeakProb &&
                durationSec == other.durationSec
        }

        override fun hashCode(): Int {
            var result = cleanAsrWav.contentHashCode()
            result = 31 * result + enhancedWavBase64.hashCode()
            result = 31 * result + rmsDb.hashCode()
            result = 31 * result + languageMode.hashCode()
            result = 31 * result + audioSystemPrompt.hashCode()
            result = 31 * result + geminiSystemPrompt.hashCode()
            result = 31 * result + audioPrompt.hashCode()
            result = 31 * result + audioPromptNoContext.hashCode()
            result = 31 * result + whisperPrompt.hashCode()
            result = 31 * result + adaptiveHints.hashCode()
            result = 31 * result + vocabularyKeywords.hashCode()
            result = 31 * result + recentContext.hashCode()
            result = 31 * result + vadPeakProb.hashCode()
            result = 31 * result + durationSec.hashCode()
            return result
        }
    }

    private data class ProviderRawOutcome(
        val ok: Boolean,
        val text: String,
        val error: String = "",
        val httpCode: Int = 200,
        val actualModel: String = "",
        val usedWhisperPrompt: Boolean = false,
    )

    internal data class WhisperVerboseSegment(
        val text: String,
        val noSpeechProb: Double = 0.0,
        val avgLogProb: Double = 0.0,
        val compressionRatio: Double = 1.0,
    )

    internal companion object {
        private const val TAG = "MultiTranscriber"
        private const val PREFS_V2 = "remote_monitor_transcriber_v2"
        private const val KEY_CONFIG_JSON = "config_json"
        private const val AAD_TRANSCRIBER_CONFIG = "remotemonitor_transcriber_config_v2"
        private const val KEY_SEEDED_FINGERPRINT = "seeded_defaults_fp"
        private const val KEY_ENROLLED_VOICEPRINTS = "enrolled_voiceprints_v1"
        private const val SEED_SCHEMA_VERSION = "v6"
        private const val LEGACY_PREFS = "remote_monitor_transcriber"
        private const val LEGACY_KEY_GEMINI = "gemini_api_key"
        private const val GEMINI_TRANSCRIBE_MODEL = "gemini-3.5-transcribe"
        // Bengali-capable Omni multimodal engine on the hosted NIM — routed by callNvidiaAudio
        // when Bengali-mode or Original-mode audio hits the English-only hosted parakeet.
        private const val NVIDIA_OMNI_MODEL = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"
        // Matches engine-emitted acoustic cues, e.g. "Sound: fan running, distant traffic".
        private val SOUND_CUE_LINE_REGEX = Regex("(?i)^\\s*(?:sound|noise)\\s*[:=]\\s*(.+)$")
        private val SOUND_CUE_PAREN_REGEX = Regex("(?i)\\(\\s*(?:sound|noise)\\s*[:=][^)]*\\)")
        private val ENGLISH_TRANSLATION_PAREN_REGEX = Regex("\\([^()]*[A-Za-z][^()]*\\)")
        private val EXPLICIT_SPEAKER_LINE_REGEX = Regex("(?im)^\\s*(Speaker\\s+\\d+)\\s*:")
        private val GEMINI_SUGGESTED_MODEL_REGEX = Regex(
            "(?:use|migrate\\s+to|switch\\s+to|replaced\\s+by)\\s+models/([a-zA-Z0-9._-]+)",
            RegexOption.IGNORE_CASE,
        )
        private const val PROVIDER_TIMEOUT_MS = 38_000L
        private const val JUDGE_TIMEOUT_MS = 26_000L
        private const val TRANSLATION_TIMEOUT_MS = 12_000L
        private const val NVCF_POLL_SECONDS = "25"
        private const val MAX_HTTP_RESPONSE_BYTES = 2 * 1024 * 1024
        private const val RATE_LIMIT_COOLDOWN_MS = 25_000L
        private const val SERVER_ERROR_COOLDOWN_MS = 12_000L
        private const val AUTH_FAILURE_COOLDOWN_MS = 300_000L
        private const val QUOTA_EXHAUSTED_COOLDOWN_MS = 600_000L
        private const val CIRCUIT_BREAKER_THRESHOLD = 3
        private const val BASE_CIRCUIT_COOLDOWN_MS = 60_000L
        private const val MAX_CIRCUIT_COOLDOWN_MS = 300_000L

        private val WHISPER_ALLOWED_BENGALI_ENGLISH_LANGS = setOf(
            "",
            "bengali",
            "bn",
            "bn-in",
            "bengali-india",
            "english",
            "en",
            "en-us",
            "en-in",
            "en-gb",
            // Whisper frequently tags spoken Bengali as Hindi/Urdu/Assamese even when outputting native Bengali script
            "hindi",
            "hi",
            "hi-in",
            "urdu",
            "ur",
            "assamese",
            "as",
            "punjabi",
            "pa",
            "odia",
            "or",
            "bhojpuri",
            "bho",
        )

        private fun isWhisperLangAllowed(detectedLang: String): Boolean {
            val norm = detectedLang.trim().lowercase()
            if (norm in WHISPER_ALLOWED_BENGALI_ENGLISH_LANGS) return true
            // Strip region suffix like `bn-in` -> `bn`, `bengali-india` -> `bengali`
            val base = norm.split("-", "_").firstOrNull()?.trim().orEmpty()
            return base in WHISPER_ALLOWED_BENGALI_ENGLISH_LANGS || WHISPER_ALLOWED_BENGALI_ENGLISH_LANGS.any { it.isNotBlank() && norm.startsWith(it) }
            // Prefix match for variants like `bengali` vs `bengali (india)`
        }

        internal fun extractSuggestedGeminiReplacementModel(
            errorBody: String,
            currentModel: String,
        ): String? {
            val match = GEMINI_SUGGESTED_MODEL_REGEX.find(errorBody)?.groupValues?.getOrNull(1)?.trim()
                ?: return null
            if (match.isBlank() || match.equals(currentModel.trim(), ignoreCase = true)) return null
            return match
        }

        internal fun buildGeminiFallbackModels(
            requestedModel: String,
            errorBody: String,
        ): List<String> {
            val suggested = extractSuggestedGeminiReplacementModel(errorBody, requestedModel)
            return listOfNotNull(
                suggested,
                "gemini-2.5-flash",
                "gemini-3.5-flash-lite",
            ).asSequence().distinct().filter { !it.equals(requestedModel.trim(), ignoreCase = true) }.toList()
        }

        internal fun isThinkingControlModel(model: String): Boolean {
            val m = model.lowercase()
            return m.contains("nemotron") ||
                m.contains("reasoning") ||
                m.contains("gemma-4") ||
                m.contains("qwen3") ||
                m.contains("deepseek-r1")
        }

        /**
         * Parses Whisper `verbose_json` (with graceful fallback to plain `json` or raw text)
         * and drops hallucinated segments using Whisper's own confidence metrics
         * (`no_speech_prob`, `avg_logprob`, `compression_ratio`, and detected `language`).
         */
        internal fun parseWhisperVerboseJson(
            body: String,
            languageMode: TranscriptLanguageMode,
            clipRmsDb: Float,
        ): String {
            val trimmed = body.trim()
            if (trimmed.isEmpty()) return ""
            val obj = runCatching { JSONObject(trimmed) }.getOrElse { return trimmed }
            val detectedLang = obj.optString("language", "").orEmpty()
            val fallbackText = obj.optString("text", "").orEmpty()
            val segmentsArr = obj.optJSONArray("segments")
            val parsedSegments = if (segmentsArr != null && segmentsArr.length() > 0) {
                buildList(segmentsArr.length()) {
                    for (i in 0 until segmentsArr.length()) {
                        val seg = segmentsArr.optJSONObject(i) ?: continue
                        add(
                            WhisperVerboseSegment(
                                text = seg.optString("text", "").orEmpty(),
                                noSpeechProb = seg.optDouble("no_speech_prob", 0.0),
                                avgLogProb = seg.optDouble("avg_logprob", 0.0),
                                compressionRatio = seg.optDouble("compression_ratio", 1.0),
                            ),
                        )
                    }
                }
            } else {
                emptyList()
            }
            return filterWhisperVerboseSegments(
                detectedLanguage = detectedLang,
                segments = parsedSegments,
                fallbackText = fallbackText,
                languageMode = languageMode,
                clipRmsDb = clipRmsDb,
            )
        }

        internal fun filterWhisperVerboseSegments(
            detectedLanguage: String,
            segments: List<WhisperVerboseSegment>,
            fallbackText: String,
            languageMode: TranscriptLanguageMode,
            clipRmsDb: Float,
        ): String {
            val detectedLang = detectedLanguage.trim().lowercase()
            val langAllowed = isWhisperLangAllowed(detectedLang)

            if (segments.isNotEmpty()) {
                val keptTexts = ArrayList<String>(segments.size)
                var bestAvgLogProb = Double.NEGATIVE_INFINITY
                var minNoSpeechProb = 1.0
                for (seg in segments) {
                    val segText = seg.text.trim()
                    if (segText.isEmpty()) continue
                    val hasBengaliScript = segText.any { it in '\u0980'..'\u09FF' }
                    val tokenCount = TranscriptConsensus.tokenize(segText).size
                    val isHallucinated = seg.noSpeechProb >= 0.85 ||
                        (seg.noSpeechProb >= 0.68 && seg.avgLogProb <= -0.65) ||
                        seg.compressionRatio >= 2.2 ||
                        // Far-field Bengali routinely scores avgLogProb < -1.25 while
                        // noSpeechProb stays low; dropping on logprob alone deleted
                        // real words. Require corroborating no-speech evidence.
                        (seg.avgLogProb <= -1.25 && seg.noSpeechProb >= 0.50) ||
                        (clipRmsDb < -36f && seg.noSpeechProb >= 0.62 && seg.avgLogProb <= -0.55) ||
                        // Bengali-mode gibberish at -34 dBFS probe: English-only text with low confidence and no Bengali script
                        (languageMode == TranscriptLanguageMode.BENGALI_ONLY && !hasBengaliScript && clipRmsDb < -30f && seg.noSpeechProb >= 0.55 && seg.avgLogProb <= -0.60 && tokenCount <= 8) ||
                        // Generic low-confidence short hallucination on quiet clips
                        (clipRmsDb < -32f && seg.avgLogProb <= -0.75 && tokenCount <= 3 && seg.noSpeechProb >= 0.45)
                    if (isHallucinated) continue

                    keptTexts.add(segText)
                    if (seg.avgLogProb > bestAvgLogProb) bestAvgLogProb = seg.avgLogProb
                    if (seg.noSpeechProb < minNoSpeechProb) minNoSpeechProb = seg.noSpeechProb
                }
                val joined = keptTexts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
                if (joined.isEmpty()) return ""
                if (!langAllowed) {
                    if (TranscriptCleaner.containsUnexpectedScriptForMode(joined, languageMode)) return ""
                    val tokenCount = TranscriptConsensus.tokenize(joined).size
                    if (clipRmsDb < -26f || minNoSpeechProb >= 0.25 || bestAvgLogProb <= -0.45 || tokenCount <= 3) {
                        return ""
                    }
                }
                return joined
            }

            val cleanFallback = fallbackText.trim()
            if (cleanFallback.isEmpty()) return ""
            if (!langAllowed) {
                if (TranscriptCleaner.containsUnexpectedScriptForMode(cleanFallback, languageMode)) return ""
                if (clipRmsDb < -30f) return ""
            }
            return cleanFallback
        }

        internal fun normalizeOpenAiBaseUrl(raw: String): String {
            var trimmed = raw.trim().trimEnd('/')
            if (trimmed.isBlank()) return "http://127.0.0.1:3001/v1"
            val endpointSuffixes = listOf("/chat/completions", "/audio/transcriptions", "/models")
            for (suffix in endpointSuffixes) {
                if (trimmed.endsWith(suffix, ignoreCase = true)) {
                    trimmed = trimmed.dropLast(suffix.length).trimEnd('/')
                    break
                }
            }
            return when {
                trimmed.endsWith("/v1", ignoreCase = true) ||
                    trimmed.endsWith("/v1beta", ignoreCase = true) -> trimmed
                else -> "$trimmed/v1"
            }
        }

        /**
         * Hosts allowed to use cleartext http://: loopback (emulator alias included) and the
         * Tailscale CGNAT range (100.64.0.0/10), which is a WireGuard-encrypted overlay so
         * HTTP there is still encrypted on the wire. Note network_security_config.xml cannot
         * express IP ranges, so each Tailscale IP must ALSO be listed there literally.
         */
        internal fun isCleartextHttpAllowedHost(host: String): Boolean =
            isLoopbackHttpHost(host) || isTailscaleCgnatIp(host)

        internal fun isTailscaleCgnatIp(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            val first = parts[0].toIntOrNull() ?: return false
            val second = parts[1].toIntOrNull() ?: return false
            return first == 100 && second in 64..127
        }

        internal fun isLoopbackHttpHost(host: String): Boolean {
            val h = host.trim().lowercase()
            if (h.isEmpty()) return false
            if (h == "localhost" || h == "10.0.2.2" || h == "::1" || h == "[::1]") return true
            val ipv4 = h.removePrefix("[").removeSuffix("]")
            return ipv4.split('.').let { parts ->
                parts.size == 4 && parts[0] == "127" &&
                    parts.all { octet -> octet.toIntOrNull()?.let { it in 0..255 } == true }
            }
        }

        internal fun extractExplicitSpeakerLabels(transcriptText: String): List<String> {
            return EXPLICIT_SPEAKER_LINE_REGEX.findAll(transcriptText)
                .map { match ->
                    match.groupValues[1].replace(Regex("\\s+"), " ").trim()
                }
                .distinct()
                .toList()
        }

        /**
         * Preserves explicit `Speaker 1:` / `Speaker 2:` diarization labels from Muse AI / Gemini
         * instead of overwriting them with single-speaker MFCC guesses, while still surfacing
         * matched enrolled voiceprints.
         */
        internal fun resolveStructuredSpeakerLabel(
            transcriptText: String,
            matchSpeakerId: String,
            isEnrolledProfile: Boolean,
        ): String {
            val explicitSpeakers = extractExplicitSpeakerLabels(transcriptText)
            return when {
                explicitSpeakers.isEmpty() -> matchSpeakerId
                explicitSpeakers.size == 1 -> {
                    if (isEnrolledProfile) matchSpeakerId else explicitSpeakers.first()
                }
                else -> {
                    val joined = explicitSpeakers.joinToString(" & ")
                    if (isEnrolledProfile) "$joined ($matchSpeakerId)" else joined
                }
            }
        }

        /**
         * True when [text] contains Bengali-script speech but no parenthetical Latin
         * subline, i.e. the under-video caption would have no English translation to print.
         * Parenthetical "(Sound: ...)" / "(Noise: ...)" cues do not count as translations.
         */
        internal fun needsEnglishTranslation(text: String): Boolean {
            val hasBengali = text.any { it.code in 0x0980..0x09FF }
            if (!hasBengali) return false
            val withoutSoundCues = text.replace(SOUND_CUE_PAREN_REGEX, " ")
            return !ENGLISH_TRANSLATION_PAREN_REGEX.containsMatchIn(withoutSoundCues)
        }

        /**
         * Cleans a raw LLM translation reply into a single-line parenthetical-safe
         * English subline; blank when the reply is unusable (empty, "NO_SPEECH",
         * quoted wrapper only, or contains no Latin letters).
         */
        internal fun cleanEnglishTranslation(raw: String): String {
            var t = raw.trim()
            if (t.isEmpty() || t.contains("[NO_SPEECH]", ignoreCase = true)) return ""
            // Keep the first non-empty line; judges sometimes append explanations below.
            t = t.lines().asSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            if ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'"))) {
                if (t.length >= 2) t = t.substring(1, t.length - 1).trim()
            }
            // Strip stray wrapper prefixes like "Translation:" / "English:".
            t = t.replace(Regex("(?i)^(?:translation|english)\\s*:\\s*"), "").trim()
            // Parentheses would break the trailing "(...)" caption format — flatten them.
            t = t.replace('(', '[').replace(')', ']').replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty() || t.none { it in 'A'..'Z' || it in 'a'..'z' }) return ""
            return t.take(300)
        }

        internal fun applyLocalBuildDefaults(
            base: TranscriberConfig,
            defaultGeminiKey: String = BuildConfig.DEFAULT_GEMINI_API_KEY,
            defaultFreeLlmUrl: String = BuildConfig.DEFAULT_FREELLMAPI_BASE_URL,
            defaultFreeLlmKey: String = BuildConfig.DEFAULT_FREELLMAPI_API_KEY,
            defaultHfKey: String = BuildConfig.DEFAULT_HF_API_KEY,
            defaultNvidiaKey: String = BuildConfig.DEFAULT_NVIDIA_API_KEY,
            defaultMuseKey: String = BuildConfig.DEFAULT_MUSE_API_KEY,
        ): TranscriberConfig {
            val updated = base.providers.toMutableMap()

            fun seedProvider(
                id: TranscriberProviderId,
                defaultKey: String,
                defaultBaseUrl: String = "",
                overrideModelIfLegacy: String? = null,
                enableOnSeed: Boolean = true,
                allowBlankKeyWithBaseUrl: Boolean = false,
            ) {
                val key = defaultKey.trim()
                val url = defaultBaseUrl.trim()
                if (key.isBlank() && !(allowBlankKeyWithBaseUrl && url.isNotBlank())) return
                val existing = updated[id] ?: TranscriberConfig.defaultProviderConfig(id)
                val resolvedUrl = if (url.isNotBlank() &&
                    (existing.baseUrl.isBlank() ||
                        existing.baseUrl == id.defaultBaseUrl ||
                        existing.baseUrl.contains("127.0.0.1"))
                ) {
                    url
                } else {
                    existing.baseUrl.ifBlank { id.defaultBaseUrl }
                }
                val resolvedModel = if (overrideModelIfLegacy != null &&
                    existing.model.equals(overrideModelIfLegacy, ignoreCase = true)
                ) {
                    id.defaultModel
                } else {
                    existing.model.ifBlank { id.defaultModel }
                }
                updated[id] = existing.copy(
                    enabled = enableOnSeed,
                    apiKey = existing.apiKey.ifBlank { key },
                    baseUrl = resolvedUrl,
                    model = resolvedModel,
                )
            }

            // Direct cloud providers enabled by default so Viewer works with no PC or relay window.
            seedProvider(TranscriberProviderId.GOOGLE_GEMINI, defaultGeminiKey, enableOnSeed = true)
            seedProvider(TranscriberProviderId.MUSE_AI, defaultMuseKey, enableOnSeed = true)
            seedProvider(
                id = TranscriberProviderId.NVIDIA,
                defaultKey = defaultNvidiaKey,
                overrideModelIfLegacy = "openai/whisper-large-v3",
                enableOnSeed = true,
            )
            // Keep FreeLLMAPI credentials pre-filled for optional manual toggle, but disabled by default.
            seedProvider(
                id = TranscriberProviderId.FREE_LLM_API,
                defaultKey = defaultFreeLlmKey,
                defaultBaseUrl = defaultFreeLlmUrl,
                overrideModelIfLegacy = "auto",
                enableOnSeed = false,
                allowBlankKeyWithBaseUrl = true,
            )
            seedProvider(
                id = TranscriberProviderId.HUGGING_FACE,
                defaultKey = defaultHfKey,
                enableOnSeed = false,
            )

            // If Gemini isn't configured yet, disable empty Gemini slot and promote the first ready cloud provider.
            val gem = updated.getValue(TranscriberProviderId.GOOGLE_GEMINI)
            if (!gem.isConfigured(TranscriberProviderId.GOOGLE_GEMINI) && gem.enabled) {
                updated[TranscriberProviderId.GOOGLE_GEMINI] = gem.copy(enabled = false)
            }

            val currentPrimaryCfg = updated.getValue(base.primaryProvider)
            val primary = if (currentPrimaryCfg.enabled &&
                currentPrimaryCfg.isConfigured(base.primaryProvider) &&
                base.primaryProvider != TranscriberProviderId.HUGGING_FACE
            ) {
                base.primaryProvider
            } else {
                listOf(
                    TranscriberProviderId.GOOGLE_GEMINI,
                    TranscriberProviderId.MUSE_AI,
                    TranscriberProviderId.NVIDIA,
                    TranscriberProviderId.FREE_LLM_API,
                    TranscriberProviderId.HUGGING_FACE,
                ).firstOrNull { id ->
                    val cfg = updated.getValue(id)
                    cfg.enabled && cfg.isConfigured(id)
                } ?: base.primaryProvider
            }

            return base.copy(
                primaryProvider = primary,
                providers = updated,
            )
        }

        internal fun orderedFusionJudgeProviders(
            config: TranscriberConfig,
            preferAudioGrounded: Boolean = false,
            cooldownUntilMs: Map<TranscriberProviderId, Long> = emptyMap(),
            nowMs: Long = 0L,
        ): List<TranscriberProviderId> {
            fun usable(id: TranscriberProviderId): Boolean = config.provider(id).isConfigured(id)

            val ordered = when (config.fusionJudge) {
                FusionJudgePreference.LOCAL_VOTE -> emptyList()
                FusionJudgePreference.FREE_LLM_API -> listOfNotNull(TranscriberProviderId.FREE_LLM_API.takeIf(::usable))
                FusionJudgePreference.GOOGLE_GEMINI -> listOfNotNull(TranscriberProviderId.GOOGLE_GEMINI.takeIf(::usable))
                FusionJudgePreference.NVIDIA -> listOfNotNull(TranscriberProviderId.NVIDIA.takeIf(::usable))
                FusionJudgePreference.AUTO -> {
                    // Only call enabled & configured providers so disabled PC relays (e.g. FreeLLMAPI) are never contacted.
                    // On engine disagreement, prefer Google Gemini first so it can arbitrate directly from the attached audio.
                    val priority = if (preferAudioGrounded) {
                        listOf(
                            TranscriberProviderId.GOOGLE_GEMINI,
                            TranscriberProviderId.NVIDIA,
                            TranscriberProviderId.FREE_LLM_API,
                        )
                    } else {
                        listOf(
                            TranscriberProviderId.NVIDIA,
                            TranscriberProviderId.GOOGLE_GEMINI,
                            TranscriberProviderId.FREE_LLM_API,
                        )
                    }
                    priority.filter { id ->
                        val cfg = config.provider(id)
                        cfg.enabled && cfg.isConfigured(id)
                    }
                }
            }

            if (ordered.size <= 1 || cooldownUntilMs.isEmpty()) return ordered
            val nonCooled = ordered.filter { (cooldownUntilMs[it] ?: 0L) <= nowMs }
            return nonCooled.ifEmpty { ordered }
        }
    }
}
