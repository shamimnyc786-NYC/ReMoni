package com.shamim.remotemonitor

import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.AudioSpeechGate
import com.shamim.remotemonitor.analysis.ProviderTranscriptResult
import com.shamim.remotemonitor.analysis.TranscriberProviderId
import com.shamim.remotemonitor.analysis.TranscriptCleaner
import com.shamim.remotemonitor.analysis.TranscriptConsensus
import com.shamim.remotemonitor.analysis.TranscriptLanguageMode
import com.shamim.remotemonitor.analysis.TranscriptionCombineMode
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Extensive real-speech live benchmark suite covering every live transcription provider,
 * acoustic scenario (clear speech, technical numbers/IPs, distant & ultra-faint whisper + 60 Hz hum
 * A/B clean vs enhanced, dead-air VAD trimming, steady fan noise hallucination & Whisper prompt-leak audit,
 * rolling context carryover, fast/slow speaking rates, long multi-sentence clips, true parallel wall-clock
 * Gold Fusion latency, Consensus Voting, and Hugging Face quota verification).
 *
 * Opt-in only: skipped during standard offline test runs unless `-PrunLiveApiTests=true`
 * or `-DrunLiveApiTests=true` is passed.
 */
class LiveTranscriberApiTest {

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val NVIDIA_PARAKEET_URL =
            "https://1598d209-5e27-4d3c-8079-4751568b1081.invocation.api.nvcf.nvidia.com/v1/audio/transcriptions"
        const val NVIDIA_CHAT_URL = "https://integrate.api.nvidia.com/v1/chat/completions"
        const val NVIDIA_OMNI_MODEL = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"
        const val NVIDIA_JUDGE_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"
    }

    private fun isOptedIn(): Boolean = System.getProperty("runLiveApiTests") == "true"

    private fun loadLocalProps(): Properties {
        val props = Properties()
        val candidates = listOf(File("local.properties"), File("../local.properties"))
        val file = candidates.firstOrNull { it.isFile }
        file?.inputStream()?.use { props.load(it) }
        return props
    }

    // -------------------------------------------------------------------------
    // Real Spoken Audio Synthesis (Windows System.Speech -> 16 kHz Mono PCM16)
    // -------------------------------------------------------------------------

    private fun synthesizeSpeechPcm16(text: String, rate: Int = 0): ShortArray {
        val tmpWav = File.createTempFile("rm_tts_", ".wav")
        try {
            val safeText = text.replace("'", "''")
            val safePath = tmpWav.absolutePath.replace("'", "''")
            val psScript = """
                Add-Type -AssemblyName System.Speech
                ${'$'}s = New-Object System.Speech.Synthesis.SpeechSynthesizer
                ${'$'}s.Rate = $rate
                ${'$'}s.Volume = 100
                ${'$'}fmt = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
                ${'$'}s.SetOutputToWaveFile('$safePath', ${'$'}fmt)
                ${'$'}s.Speak('$safeText')
                ${'$'}s.Dispose()
            """.trimIndent()
            val proc = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", psScript)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            val exit = proc.waitFor()
            require((exit == 0) && (tmpWav.length() > 44)) {
                "PowerShell TTS failed (exit=$exit, len=${tmpWav.length()}): $out"
            }
            return readWavPcm16(tmpWav.readBytes())
        } finally {
            tmpWav.delete()
        }
    }

    private fun readWavPcm16(wav: ByteArray): ShortArray {
        var pos = 12
        while ((pos + 8) <= wav.size) {
            val chunkId = String(wav, pos, 4, Charsets.US_ASCII)
            val chunkSize = ByteBuffer.wrap(wav, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (chunkId == "data") {
                val start = pos + 8
                val safeBytes = minOf(chunkSize, wav.size - start)
                val count = safeBytes / 2
                val out = ShortArray(count)
                for (i in 0 until count) {
                    val lo = wav[start + i * 2].toInt() and 0xFF
                    val hi = wav[start + i * 2 + 1].toInt()
                    out[i] = ((hi shl 8) or lo).toShort()
                }
                return out
            }
            pos += 8 + chunkSize + (chunkSize and 1)
        }
        error("WAV missing data chunk (size=${wav.size})")
    }

    private fun scaleToTargetDb(samples: ShortArray, targetDb: Float): ShortArray {
        val currentDb = AudioDsp.computeRmsDb(samples)
        if (currentDb <= AudioDsp.SILENCE_DB + 1f) return samples.copyOf()
        val gain = 10.0.pow((targetDb - currentDb) / 20.0)
        return ShortArray(samples.size) { i ->
            (samples[i] * gain).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun addHumAndNoise(
        samples: ShortArray,
        hum60Amp: Double,
        noiseAmp: Double,
        seed: Int = 42,
    ): ShortArray {
        val rng = Random(seed)
        return ShortArray(samples.size) { i ->
            val hum = sin(2.0 * PI * 60.0 * i / SAMPLE_RATE) * hum60Amp +
                sin(2.0 * PI * 120.0 * i / SAMPLE_RATE) * (hum60Amp * 0.35)
            val noise = (rng.nextDouble() * 2.0 - 1.0) * noiseAmp
            (samples[i] + hum + noise).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    // -------------------------------------------------------------------------
    // Exact Word Error Rate (WER %) Computation
    // -------------------------------------------------------------------------

    private fun computeWerPercent(reference: String, hypothesis: String): Double {
        val ref = normalizeForWer(reference)
        val hyp = normalizeForWer(hypothesis)
        if (ref.isEmpty()) return if (hyp.isEmpty()) 0.0 else 100.0
        val dp = Array(ref.size + 1) { IntArray(hyp.size + 1) }
        for (i in 0..ref.size) dp[i][0] = i
        for (j in 0..hyp.size) dp[0][j] = j
        for (i in 1..ref.size) {
            for (j in 1..hyp.size) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost,
                )
            }
        }
        return (dp[ref.size][hyp.size].toDouble() / ref.size.toDouble()) * 100.0
    }

    private fun normalizeForWer(text: String): List<String> {
        val cleaned = text
            .replace(Regex("(?i)\\bspeaker\\s*\\d+\\s*:"), " ")
            .replace(Regex("(?i)\\bsound\\s*:[^\\n]+"), " ")
            .replace(Regex("[^a-zA-Z0-9\\s']"), " ")
            .lowercase()
        return cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
    }

    // -------------------------------------------------------------------------
    // Minimal Zero-Dependency HTTP & JSON Helpers
    // -------------------------------------------------------------------------

    private fun jsonEscape(s: String): String = buildString {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun extractJsonStringField(json: String, field: String): String? {
        val needle = "\"$field\""
        var idx = 0
        while (idx < json.length) {
            val found = json.indexOf(needle, idx)
            if (found < 0) return null
            var p = found + needle.length
            while (p < json.length && json[p].isWhitespace()) p++
            if (p >= json.length || json[p] != ':') {
                idx = found + needle.length
                continue
            }
            p++
            while (p < json.length && json[p].isWhitespace()) p++
            if (p >= json.length || json[p] != '"') {
                idx = found + needle.length
                continue
            }
            p++ // skip opening quote
            val start = p
            while (p < json.length) {
                val c = json[p]
                if (c == '\\') {
                    p += 2
                } else if (c == '"') {
                    return unescapeJsonString(json.substring(start, p))
                } else {
                    p++
                }
            }
            return null
        }
        return null
    }

    private fun unescapeJsonString(raw: String): String = buildString {
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    '"' -> append('"')
                    '\\' -> append('\\')
                    '/' -> append('/')
                    'u' -> if (i + 5 < raw.length) {
                        val hex = raw.substring(i + 2, i + 6)
                        hex.toIntOrNull(16)?.let { append(it.toChar()) }
                        i += 4
                    }
                    else -> append(next)
                }
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }

    private fun httpGet(url: String, headers: Map<String, String>): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            code to stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpPostJson(
        url: String,
        json: String,
        headers: Map<String, String>,
        readTimeoutMs: Int = 35_000,
    ): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(json)
                it.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            code to stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpPostBinary(
        url: String,
        payload: ByteArray,
        contentType: String,
        headers: Map<String, String>,
    ): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 30_000
                doOutput = true
                setFixedLengthStreamingMode(payload.size)
                setRequestProperty("Content-Type", contentType)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            BufferedOutputStream(conn.outputStream).use {
                it.write(payload)
                it.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            code to stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpPostMultipartWav(
        url: String,
        headers: Map<String, String>,
        fields: Map<String, String>,
        wavBytes: ByteArray,
    ): Pair<Int, String> {
        val boundary = "----RmLiveTest${System.nanoTime()}"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 35_000
                doOutput = true
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Accept", "application/json")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            DataOutputStream(BufferedOutputStream(conn.outputStream)).use { out ->
                val crlf = "\r\n"
                for ((k, v) in fields) {
                    out.writeBytes("--$boundary$crlf")
                    out.writeBytes("Content-Disposition: form-data; name=\"$k\"$crlf$crlf")
                    out.write(v.toByteArray(Charsets.UTF_8))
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
            code to stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
        } finally {
            conn?.disconnect()
        }
    }

    // -------------------------------------------------------------------------
    // Live Provider Callers (mirroring MultiProviderTranscriber.kt)
    // -------------------------------------------------------------------------

    private fun callFreeLlmWhisper(
        baseUrl: String,
        apiKey: String,
        wavBytes: ByteArray,
        rmsDb: Float,
        whisperPrompt: String = "",
        languageIso: String? = null,
    ): ProviderTranscriptResult {
        val t0 = System.currentTimeMillis()
        val fields = linkedMapOf(
            "model" to "whisper-1",
            "response_format" to "json",
            "temperature" to "0",
        )
        if (!languageIso.isNullOrBlank()) fields["language"] = languageIso
        if (whisperPrompt.isNotBlank()) fields["prompt"] = whisperPrompt

        val endpoint = "${baseUrl.trimEnd('/')}/audio/transcriptions"
        return try {
            val (code, body) = httpPostMultipartWav(
                url = endpoint,
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                fields = fields,
                wavBytes = wavBytes,
            )
            val ms = System.currentTimeMillis() - t0
            if (code !in 200..299) {
                ProviderTranscriptResult(TranscriberProviderId.FREE_LLM_API, ok = false, text = "", latencyMs = ms, model = "whisper-1", error = "HTTP $code: ${body.take(120)}")
            } else {
                val raw = extractJsonStringField(body, "text").orEmpty()
                val cleaned = TranscriptCleaner.clean(raw, rmsDb)
                ProviderTranscriptResult(TranscriberProviderId.FREE_LLM_API, ok = true, text = cleaned.text, latencyMs = ms, model = "whisper-1", isNoSpeech = cleaned.isNoSpeech)
            }
        } catch (e: Exception) {
            ProviderTranscriptResult(
                provider = TranscriberProviderId.FREE_LLM_API,
                ok = false,
                text = "",
                latencyMs = System.currentTimeMillis() - t0,
                model = "whisper-1",
                error = e.message ?: "error",
            )
        }
    }

    private fun callNvidiaParakeet(
        apiKey: String,
        wavBytes: ByteArray,
        rmsDb: Float,
        languageMode: TranscriptLanguageMode = TranscriptLanguageMode.BENGALI_ONLY,
    ): ProviderTranscriptResult {
        val t0 = System.currentTimeMillis()
        val fields = linkedMapOf<String, String>()
        if (languageMode == TranscriptLanguageMode.BENGALI_ONLY) fields["language"] = "en"
        fields["response_format"] = "json"
        return try {
            val (code, body) = httpPostMultipartWav(
                url = NVIDIA_PARAKEET_URL,
                headers = mapOf("Authorization" to "Bearer $apiKey", "NVCF-POLL-SECONDS" to "60"),
                fields = fields,
                wavBytes = wavBytes,
            )
            val ms = System.currentTimeMillis() - t0
            if (code !in 200..299) {
                ProviderTranscriptResult(TranscriberProviderId.NVIDIA, false, "", ms, "nvidia/parakeet-ctc-1.1b-asr", "HTTP $code: ${body.take(120)}")
            } else {
                val raw = extractJsonStringField(body, "text").orEmpty()
                val cleaned = TranscriptCleaner.clean(raw, rmsDb)
                ProviderTranscriptResult(TranscriberProviderId.NVIDIA, true, cleaned.text, ms, "nvidia/parakeet-ctc-1.1b-asr", isNoSpeech = cleaned.isNoSpeech)
            }
        } catch (e: Exception) {
            ProviderTranscriptResult(TranscriberProviderId.NVIDIA, false, "", System.currentTimeMillis() - t0, "nvidia/parakeet-ctc-1.1b-asr", e.message ?: "error")
        }
    }

    private fun callNvidiaNemotronOmni(
        apiKey: String,
        enhancedWavBytes: ByteArray,
        rmsDb: Float,
        audioPrompt: String,
    ): ProviderTranscriptResult {
        val t0 = System.currentTimeMillis()
        val b64 = Base64.getEncoder().encodeToString(enhancedWavBytes)
        val payload = """{"model":"$NVIDIA_OMNI_MODEL","temperature":0.1,"max_tokens":1024,"messages":[{"role":"user","content":[{"type":"text","text":"${jsonEscape(audioPrompt)}"},{"type":"input_audio","input_audio":{"data":"$b64","format":"wav"}}]}]}"""
        return try {
            val (code, body) = httpPostJson(
                url = NVIDIA_CHAT_URL,
                json = payload,
                headers = mapOf("Authorization" to "Bearer $apiKey", "NVCF-POLL-SECONDS" to "60"),
                readTimeoutMs = 45_000,
            )
            val ms = System.currentTimeMillis() - t0
            if (code !in 200..299) {
                ProviderTranscriptResult(TranscriberProviderId.NVIDIA, false, "", ms, NVIDIA_OMNI_MODEL, "HTTP $code: ${body.take(120)}")
            } else {
                val content = extractJsonStringField(body, "content").orEmpty().trim()
                val raw = content.ifBlank { extractJsonStringField(body, "reasoning_content").orEmpty().trim() }
                val cleaned = TranscriptCleaner.clean(raw, rmsDb)
                ProviderTranscriptResult(TranscriberProviderId.NVIDIA, true, cleaned.text, ms, NVIDIA_OMNI_MODEL, isNoSpeech = cleaned.isNoSpeech)
            }
        } catch (e: Exception) {
            ProviderTranscriptResult(TranscriberProviderId.NVIDIA, false, "", System.currentTimeMillis() - t0, NVIDIA_OMNI_MODEL, e.message ?: "error")
        }
    }

    private fun callNvidiaLightningJudge(
        apiKey: String,
        fusionPrompt: String,
        rmsDb: Float,
    ): Triple<Boolean, String, Long> {
        val t0 = System.currentTimeMillis()
        val payload = """{"model":"$NVIDIA_JUDGE_MODEL","temperature":0.1,"max_tokens":512,"chat_template_kwargs":{"enable_thinking":false},"messages":[{"role":"system","content":"You reconcile multi-engine speech transcripts into a single accurate transcript. Output only the final transcript."},{"role":"user","content":"${jsonEscape(fusionPrompt)}"}]}"""
        return try {
            val (code, body) = httpPostJson(
                url = NVIDIA_CHAT_URL,
                json = payload,
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                readTimeoutMs = 20_000,
            )
            val ms = System.currentTimeMillis() - t0
            if (code !in 200..299) {
                Triple(false, "HTTP $code: ${body.take(120)}", ms)
            } else {
                val raw = extractJsonStringField(body, "content").orEmpty().trim()
                val cleaned = TranscriptCleaner.clean(raw, rmsDb)
                Triple(raw.isNotBlank(), cleaned.text, ms)
            }
        } catch (e: Exception) {
            Triple(false, e.message ?: "error", System.currentTimeMillis() - t0)
        }
    }

    private fun callFreeLlmAutoJudge(
        baseUrl: String,
        apiKey: String,
        fusionPrompt: String,
        rmsDb: Float,
    ): Triple<Boolean, String, Long> {
        val t0 = System.currentTimeMillis()
        val payload = """{"model":"auto","temperature":0.1,"max_tokens":512,"messages":[{"role":"system","content":"You reconcile multi-engine speech transcripts into a single accurate transcript. Output only the final transcript."},{"role":"user","content":"${jsonEscape(fusionPrompt)}"}]}"""
        return try {
            val (code, body) = httpPostJson(
                url = "${baseUrl.trimEnd('/')}/chat/completions",
                json = payload,
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                readTimeoutMs = 25_000,
            )
            val ms = System.currentTimeMillis() - t0
            if (code !in 200..299) {
                Triple(false, "HTTP $code: ${body.take(120)}", ms)
            } else {
                val raw = extractJsonStringField(body, "content").orEmpty().trim()
                val cleaned = TranscriptCleaner.clean(raw, rmsDb)
                Triple(raw.isNotBlank(), cleaned.text, ms)
            }
        } catch (e: Exception) {
            Triple(false, e.message ?: "error", System.currentTimeMillis() - t0)
        }
    }

    // -------------------------------------------------------------------------
    // EXTENSIVE LIVE BENCHMARK PART 1 (SCENARIOS 1–7)
    // -------------------------------------------------------------------------

    @Test
    fun runExtensiveRealSpeechTranscriptionBenchmark() {
        if (!isOptedIn()) return

        val props = loadLocalProps()
        val freeUrl = props.getProperty("transcriber.freellmapi.baseUrl", "http://127.0.0.1:3001/v1").trim()
        val freeKey = props.getProperty("transcriber.freellmapi.apiKey", "").trim()
        val nvKey = props.getProperty("transcriber.nvidia.apiKey", "").trim()
        val hfKey = props.getProperty("transcriber.huggingface.apiKey", "").trim()

        require(freeKey.isNotBlank() && nvKey.isNotBlank()) {
            "local.properties missing transcriber.freellmapi.apiKey or transcriber.nvidia.apiKey"
        }

        println("==========================================================================")
        println("EXTENSIVE REAL-SPEECH TRANSCRIPTION BENCHMARK (SCENARIOS 1-7)")
        println("FreeLLMAPI=$freeUrl | NVIDIA=configured | HF=${if (hfKey.isNotBlank()) "configured" else "unset"}")
        println("==========================================================================")

        // SCENARIO 1: Clear Spoken English Command (All 3 Engines + Both Judges)
        val s1Ref = "Check the rear wide camera and turn on the flashlight near the front door."
        val s1Pcm = synthesizeSpeechPcm16(s1Ref)
        val s1Gate = AudioSpeechGate.analyzeAndTrim(s1Pcm, SAMPLE_RATE, trimSilence = true)
        val s1CleanWav = AudioDsp.encodeMonoWav16k(s1Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s1EnhWav = AudioDsp.encodeMonoWav16k(s1Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = true)
        val s1AudioPrompt = TranscriptConsensus.buildAudioPrompt(s1Gate.trimmedSeconds, s1Gate.originalRmsDb, TranscriptLanguageMode.BENGALI_ONLY, emptyList())
        val s1WhisperPrompt = TranscriptConsensus.buildWhisperContextPrompt(TranscriptLanguageMode.BENGALI_ONLY, emptyList())

        val s1Free = callFreeLlmWhisper(freeUrl, freeKey, s1CleanWav, s1Gate.originalRmsDb, s1WhisperPrompt, "en")
        val s1Para = callNvidiaParakeet(nvKey, s1CleanWav, s1Gate.originalRmsDb)
        val s1Omni = callNvidiaNemotronOmni(nvKey, s1EnhWav, s1Gate.originalRmsDb, s1AudioPrompt)
        val s1Candidates = listOf(s1Free, s1Para, s1Omni)
        val s1Vote = TranscriptConsensus.resolveByVoting(s1Candidates, TranscriptionCombineMode.ENSEMBLE_VOTE, maxOf(s1Free.latencyMs, s1Para.latencyMs, s1Omni.latencyMs))
        val s1FusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(s1Candidates.filter { it.ok }, TranscriptLanguageMode.BENGALI_ONLY, s1Gate.originalRmsDb, emptyList())
        val (s1NvJudgeOk, s1NvJudgeText, s1NvJudgeMs) = callNvidiaLightningJudge(nvKey, s1FusionPrompt, s1Gate.originalRmsDb)
        val (s1FreeJudgeOk, s1FreeJudgeText, s1FreeJudgeMs) = callFreeLlmAutoJudge(freeUrl, freeKey, s1FusionPrompt, s1Gate.originalRmsDb)

        println("\n[SCENARIO 1: Clear Spoken Command] (rms=${s1Gate.originalRmsDb} dBFS, dur=${s1Gate.trimmedSeconds}s)")
        println("  REF             : $s1Ref")
        println("  FreeLLM Whisper : ok=${s1Free.ok} (${s1Free.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s1Ref, s1Free.text))}% -> ${s1Free.text.ifBlank { s1Free.error }}")
        println("  NVIDIA Parakeet : ok=${s1Para.ok} (${s1Para.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s1Ref, s1Para.text))}% -> ${s1Para.text.ifBlank { s1Para.error }}")
        println("  NVIDIA Omni 30B : ok=${s1Omni.ok} (${s1Omni.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s1Ref, s1Omni.text))}% -> ${s1Omni.text.ifBlank { s1Omni.error }}")
        println("  Consensus Vote  : match=${s1Vote.agreementPercent}% WER=${"%.1f".format(computeWerPercent(s1Ref, s1Vote.finalText))}% -> ${s1Vote.finalText}")
        println("  NVIDIA Judge    : ok=$s1NvJudgeOk (${s1NvJudgeMs}ms) WER=${"%.1f".format(computeWerPercent(s1Ref, s1NvJudgeText))}% -> $s1NvJudgeText")
        println("  FreeLLM Judge   : ok=$s1FreeJudgeOk (${s1FreeJudgeMs}ms) WER=${"%.1f".format(computeWerPercent(s1Ref, s1FreeJudgeText))}% -> $s1FreeJudgeText")

        assertTrue(s1Free.ok, "Scenario 1 FreeLLMAPI Whisper failed: ${s1Free.error}")
        assertTrue(s1Para.ok, "Scenario 1 NVIDIA Parakeet failed: ${s1Para.error}")
        assertTrue(s1NvJudgeOk, "Scenario 1 NVIDIA Lightning Judge failed: $s1NvJudgeText")
        assertTrue(computeWerPercent(s1Ref, s1NvJudgeText) <= 20.0, "Scenario 1 Judge WER too high: $s1NvJudgeText")

        // SCENARIO 2: Numbers, Technical Terms & IP Address
        val s2Ref = "Battery level is 58 percent, temperature 34 degrees, server address 100 66 253 120."
        val s2Pcm = synthesizeSpeechPcm16(s2Ref)
        val s2Gate = AudioSpeechGate.analyzeAndTrim(s2Pcm, SAMPLE_RATE, trimSilence = true)
        val s2CleanWav = AudioDsp.encodeMonoWav16k(s2Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s2EnhWav = AudioDsp.encodeMonoWav16k(s2Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = true)
        val s2AudioPrompt = TranscriptConsensus.buildAudioPrompt(s2Gate.trimmedSeconds, s2Gate.originalRmsDb, TranscriptLanguageMode.BENGALI_ONLY, emptyList())

        val s2Free = callFreeLlmWhisper(freeUrl, freeKey, s2CleanWav, s2Gate.originalRmsDb, "", "en")
        val s2Para = callNvidiaParakeet(nvKey, s2CleanWav, s2Gate.originalRmsDb)
        val s2Omni = callNvidiaNemotronOmni(nvKey, s2EnhWav, s2Gate.originalRmsDb, s2AudioPrompt)
        val s2FusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(listOf(s2Free, s2Para, s2Omni).filter { it.ok }, TranscriptLanguageMode.BENGALI_ONLY, s2Gate.originalRmsDb, emptyList())
        val (s2JudgeOk, s2JudgeText, s2JudgeMs) = callNvidiaLightningJudge(nvKey, s2FusionPrompt, s2Gate.originalRmsDb)

        println("\n[SCENARIO 2: Numbers & Telemetry] (rms=${s2Gate.originalRmsDb} dBFS)")
        println("  REF             : $s2Ref")
        println("  FreeLLM Whisper : ok=${s2Free.ok} (${s2Free.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s2Ref, s2Free.text))}% -> ${s2Free.text.ifBlank { s2Free.error }}")
        println("  NVIDIA Parakeet : ok=${s2Para.ok} (${s2Para.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s2Ref, s2Para.text))}% -> ${s2Para.text.ifBlank { s2Para.error }}")
        println("  NVIDIA Omni 30B : ok=${s2Omni.ok} (${s2Omni.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s2Ref, s2Omni.text))}% -> ${s2Omni.text.ifBlank { s2Omni.error }}")
        println("  NVIDIA Judge    : ok=$s2JudgeOk (${s2JudgeMs}ms) WER=${"%.1f".format(computeWerPercent(s2Ref, s2JudgeText))}% -> $s2JudgeText")
        assertTrue(s2JudgeOk, "Scenario 2 Judge failed: $s2JudgeText")

        // SCENARIO 3: Quiet Whisper (-42 dBFS) + 60 Hz Hum — Clean vs Enhanced A/B
        val s3Ref = "Someone just opened the back gate near the garage."
        val s3Base = synthesizeSpeechPcm16(s3Ref)
        val s3Whisper = scaleToTargetDb(s3Base, targetDb = -42f)
        val s3NoisyWhisper = addHumAndNoise(s3Whisper, hum60Amp = 900.0, noiseAmp = 35.0, seed = 7)
        val s3Gate = AudioSpeechGate.analyzeAndTrim(s3NoisyWhisper, SAMPLE_RATE, trimSilence = false)
        val s3CleanWav = AudioDsp.encodeMonoWav16k(s3Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s3EnhWav = AudioDsp.encodeMonoWav16k(s3Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = true)

        val s3FreeClean = callFreeLlmWhisper(freeUrl, freeKey, s3CleanWav, s3Gate.originalRmsDb, "", "en")
        val s3FreeEnh = callFreeLlmWhisper(freeUrl, freeKey, s3EnhWav, s3Gate.originalRmsDb, "", "en")
        val s3ParaClean = callNvidiaParakeet(nvKey, s3CleanWav, s3Gate.originalRmsDb)
        val s3ParaEnh = callNvidiaParakeet(nvKey, s3EnhWav, s3Gate.originalRmsDb)

        println("\n[SCENARIO 3: Quiet Whisper (-42 dBFS) + 60Hz Hum A/B] (mixed rms=${s3Gate.originalRmsDb} dBFS)")
        println("  REF                    : $s3Ref")
        println("  FreeLLM Whisper CLEAN  : ok=${s3FreeClean.ok} (${s3FreeClean.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s3Ref, s3FreeClean.text))}% -> ${s3FreeClean.text}")
        println("  FreeLLM Whisper ENHANC : ok=${s3FreeEnh.ok} (${s3FreeEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s3Ref, s3FreeEnh.text))}% -> ${s3FreeEnh.text}")
        println("  NVIDIA Parakeet CLEAN  : ok=${s3ParaClean.ok} (${s3ParaClean.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s3Ref, s3ParaClean.text))}% -> ${s3ParaClean.text}")
        println("  NVIDIA Parakeet ENHANC : ok=${s3ParaEnh.ok} (${s3ParaEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s3Ref, s3ParaEnh.text))}% -> ${s3ParaEnh.text}")

        // SCENARIO 4: Dead-Air Padding + VAD Trim
        val s4Ref = "The motion sensor triggered in the hallway."
        val s4Speech = synthesizeSpeechPcm16(s4Ref)
        val pad = ShortArray(SAMPLE_RATE * 3) { 0 }
        val s4Padded = ShortArray(pad.size + s4Speech.size + pad.size)
        s4Speech.copyInto(s4Padded, destinationOffset = pad.size)
        val s4Gate = AudioSpeechGate.analyzeAndTrim(s4Padded, SAMPLE_RATE, trimSilence = true)
        val s4OrigSec = s4Padded.size.toFloat() / SAMPLE_RATE
        val s4SavedPct = ((1f - (s4Gate.samples.size.toFloat() / s4Padded.size.toFloat())) * 100f).roundToInt()
        val s4CleanWav = AudioDsp.encodeMonoWav16k(s4Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s4Free = callFreeLlmWhisper(freeUrl, freeKey, s4CleanWav, s4Gate.originalRmsDb, "", "en")
        val s4Para = callNvidiaParakeet(nvKey, s4CleanWav, s4Gate.originalRmsDb)

        println("\n[SCENARIO 4: Dead-Air Padding + VAD Trim] (orig=${"%.1f".format(s4OrigSec)}s -> trimmed=${"%.1f".format(s4Gate.trimmedSeconds)}s, saved=$s4SavedPct%)")
        println("  REF             : $s4Ref")
        println("  FreeLLM Whisper : ok=${s4Free.ok} (${s4Free.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s4Ref, s4Free.text))}% -> ${s4Free.text}")
        println("  NVIDIA Parakeet : ok=${s4Para.ok} (${s4Para.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s4Ref, s4Para.text))}% -> ${s4Para.text}")
        assertTrue(s4Gate.hasSpeechOrSound)
        assertTrue(s4SavedPct >= 45)

        // SCENARIO 5: Pure Fan Noise / Room Static (-53 dBFS) & Whisper Prompt-Leak Audit
        val s5Fan = addHumAndNoise(ShortArray(SAMPLE_RATE * 4) { 0 }, hum60Amp = 45.0, noiseAmp = 110.0, seed = 99)
        val s5Gate = AudioSpeechGate.analyzeAndTrim(s5Fan, SAMPLE_RATE, trimSilence = true)
        val s5CleanWav = AudioDsp.encodeMonoWav16k(s5Fan, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s5EnhWav = AudioDsp.encodeMonoWav16k(s5Fan, SAMPLE_RATE, applyAmbientEnhancement = true)
        val s5BilingualPrompt = TranscriptConsensus.buildWhisperContextPrompt(TranscriptLanguageMode.BENGALI_ONLY, emptyList())

        val s5FreeWithPrompt = callFreeLlmWhisper(freeUrl, freeKey, s5CleanWav, s5Gate.originalRmsDb, s5BilingualPrompt, null)
        val s5FreeNoPrompt = callFreeLlmWhisper(freeUrl, freeKey, s5CleanWav, s5Gate.originalRmsDb, "", null)
        val s5FreeEnhNoPrompt = callFreeLlmWhisper(freeUrl, freeKey, s5EnhWav, s5Gate.originalRmsDb, "", null)
        val s5Para = callNvidiaParakeet(nvKey, s5CleanWav, s5Gate.originalRmsDb)

        println("\n[SCENARIO 5: Pure Fan Static (-53 dBFS) & Whisper Prompt-Leak Audit]")
        println("  AudioSpeechGate        : hasSpeechOrSound=${s5Gate.hasSpeechOrSound}, rms=${s5Gate.originalRmsDb} dBFS, activeRatio=${"%.2f".format(s5Gate.activeFrameRatio)}")
        println("  Whisper (BN+EN prompt) : isNoSpeech=${s5FreeWithPrompt.isNoSpeech} -> '${s5FreeWithPrompt.text}'")
        println("  Whisper (no prompt)    : isNoSpeech=${s5FreeNoPrompt.isNoSpeech} -> '${s5FreeNoPrompt.text}'")
        println("  Whisper (enh,no prompt): isNoSpeech=${s5FreeEnhNoPrompt.isNoSpeech} -> '${s5FreeEnhNoPrompt.text}'")
        println("  NVIDIA Parakeet        : isNoSpeech=${s5Para.isNoSpeech} -> '${s5Para.text}'")

        // SCENARIO 6: Rolling Context Carryover
        val s6Turn1 = "Switching the remote monitor to the ultra wide lens on Galaxy A56."
        val s6Turn2Ref = "Keep recording the Galaxy A56 stream until battery hits 20 percent."
        val s6Pcm = synthesizeSpeechPcm16(s6Turn2Ref)
        val s6Gate = AudioSpeechGate.analyzeAndTrim(s6Pcm, SAMPLE_RATE, trimSilence = true)
        val s6CleanWav = AudioDsp.encodeMonoWav16k(s6Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s6WhisperCtx = TranscriptConsensus.buildWhisperContextPrompt(TranscriptLanguageMode.BENGALI_ONLY, listOf(s6Turn1))
        val s6Free = callFreeLlmWhisper(freeUrl, freeKey, s6CleanWav, s6Gate.originalRmsDb, s6WhisperCtx, "en")
        val s6Para = callNvidiaParakeet(nvKey, s6CleanWav, s6Gate.originalRmsDb)
        val s6FusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(
            listOf(s6Free, s6Para).filter { it.ok },
            TranscriptLanguageMode.BENGALI_ONLY,
            s6Gate.originalRmsDb,
            listOf(s6Turn1),
        )
        val (s6JudgeOk, s6JudgeText, s6JudgeMs) = callNvidiaLightningJudge(nvKey, s6FusionPrompt, s6Gate.originalRmsDb)

        println("\n[SCENARIO 6: Rolling Context Carryover]")
        println("  PRIOR CONTEXT   : $s6Turn1")
        println("  TURN 2 REF      : $s6Turn2Ref")
        println("  FreeLLM Whisper : (${s6Free.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s6Turn2Ref, s6Free.text))}% -> ${s6Free.text}")
        println("  NVIDIA Parakeet : (${s6Para.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s6Turn2Ref, s6Para.text))}% -> ${s6Para.text}")
        println("  NVIDIA Judge    : ok=$s6JudgeOk (${s6JudgeMs}ms) WER=${"%.1f".format(computeWerPercent(s6Turn2Ref, s6JudgeText))}% -> $s6JudgeText")
        assertTrue(s6JudgeOk)
        assertTrue(!s6JudgeText.contains("ultra wide lens", ignoreCase = true))

        // SCENARIO 7: Hugging Face Verification
        if (hfKey.isNotBlank()) {
            val (whoCode, whoBody) = httpGet("https://huggingface.co/api/whoami-v2", mapOf("Authorization" to "Bearer $hfKey"))
            val hfUser = extractJsonStringField(whoBody, "name").orEmpty()
            val (asrCode, asrBody) = httpPostBinary(
                url = "https://router.huggingface.co/hf-inference/models/openai/whisper-large-v3-turbo",
                payload = s1CleanWav,
                contentType = "audio/wav",
                headers = mapOf("Authorization" to "Bearer $hfKey", "Accept" to "application/json", "x-wait-for-model" to "true"),
            )
            println("\n[SCENARIO 7: Hugging Face Verification]")
            println("  whoami-v2       : HTTP $whoCode (user=@$hfUser)")
            println("  whisper-v3-turbo: HTTP $asrCode -> ${asrBody.take(180)}")
            assertTrue(whoCode in 200..299, "HF whoami failed: HTTP $whoCode")
        }
    }

    // -------------------------------------------------------------------------
    // EXTENSIVE LIVE BENCHMARK PART 2: STRESS & EDGE CASES (SCENARIOS 8–11)
    // -------------------------------------------------------------------------

    @Test
    fun runStressAndEdgeCaseLiveBenchmark() {
        if (!isOptedIn()) return

        val props = loadLocalProps()
        val freeUrl = props.getProperty("transcriber.freellmapi.baseUrl", "http://127.0.0.1:3001/v1").trim()
        val freeKey = props.getProperty("transcriber.freellmapi.apiKey", "").trim()
        val nvKey = props.getProperty("transcriber.nvidia.apiKey", "").trim()
        require(freeKey.isNotBlank() && nvKey.isNotBlank())

        println("==========================================================================")
        println("STRESS & EDGE-CASE LIVE TRANSCRIPTION BENCHMARK (SCENARIOS 8-11)")
        println("==========================================================================")

        // SCENARIO 8: Ultra-Faint Distant Whisper (-56 dBFS) + Strong 60Hz Hum (-28 dBFS) A/B
        val s8Ref = "Please lock the front door before leaving the house tonight."
        val s8Base = synthesizeSpeechPcm16(s8Ref)
        val s8Whisper = scaleToTargetDb(s8Base, targetDb = -56f)
        val s8Buried = addHumAndNoise(s8Whisper, hum60Amp = 1800.0, noiseAmp = 25.0, seed = 13)
        val s8Gate = AudioSpeechGate.analyzeAndTrim(s8Buried, SAMPLE_RATE, trimSilence = false)
        val s8CleanWav = AudioDsp.encodeMonoWav16k(s8Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s8EnhWav = AudioDsp.encodeMonoWav16k(s8Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = true)
        val s8AudioPrompt = TranscriptConsensus.buildAudioPrompt(s8Gate.trimmedSeconds, s8Gate.originalRmsDb, TranscriptLanguageMode.BENGALI_ONLY, emptyList())

        val s8FreeClean = callFreeLlmWhisper(freeUrl, freeKey, s8CleanWav, s8Gate.originalRmsDb, "", "en")
        val s8FreeEnh = callFreeLlmWhisper(freeUrl, freeKey, s8EnhWav, s8Gate.originalRmsDb, "", "en")
        val s8ParaClean = callNvidiaParakeet(nvKey, s8CleanWav, s8Gate.originalRmsDb)
        val s8ParaEnh = callNvidiaParakeet(nvKey, s8EnhWav, s8Gate.originalRmsDb)
        val s8OmniEnh = callNvidiaNemotronOmni(nvKey, s8EnhWav, s8Gate.originalRmsDb, s8AudioPrompt)

        println("\n[SCENARIO 8: Ultra-Faint Whisper (-56 dBFS) + Strong 60Hz Hum (-28 dBFS) A/B]")
        println("  REF                    : $s8Ref")
        println("  FreeLLM Whisper CLEAN  : (${s8FreeClean.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8FreeClean.text))}% -> ${s8FreeClean.text}")
        println("  FreeLLM Whisper ENHANC : (${s8FreeEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8FreeEnh.text))}% -> ${s8FreeEnh.text}")
        println("  NVIDIA Parakeet CLEAN  : (${s8ParaClean.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8ParaClean.text))}% -> ${s8ParaClean.text}")
        println("  NVIDIA Parakeet ENHANC : (${s8ParaEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8ParaEnh.text))}% -> ${s8ParaEnh.text}")
        println("  NVIDIA Omni 30B ENHANC : (${s8OmniEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8OmniEnh.text))}% -> ${s8OmniEnh.text}")

        // Also test pure ultra-faint whisper (-58 dBFS, NO hum) Clean vs Enhanced!
        val s8bWhisper = scaleToTargetDb(s8Base, targetDb = -58f)
        val s8bGate = AudioSpeechGate.analyzeAndTrim(s8bWhisper, SAMPLE_RATE, trimSilence = false)
        val s8bCleanWav = AudioDsp.encodeMonoWav16k(s8bGate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s8bEnhWav = AudioDsp.encodeMonoWav16k(s8bGate.samples, SAMPLE_RATE, applyAmbientEnhancement = true)
        val s8bFreeClean = callFreeLlmWhisper(freeUrl, freeKey, s8bCleanWav, s8bGate.originalRmsDb, "", "en")
        val s8bFreeEnh = callFreeLlmWhisper(freeUrl, freeKey, s8bEnhWav, s8bGate.originalRmsDb, "", "en")
        val s8bParaClean = callNvidiaParakeet(nvKey, s8bCleanWav, s8bGate.originalRmsDb)
        val s8bParaEnh = callNvidiaParakeet(nvKey, s8bEnhWav, s8bGate.originalRmsDb)

        println("\n[SCENARIO 8B: Pure Ultra-Faint Distant Whisper (-58 dBFS, no hum) A/B] (gate=${s8bGate.hasSpeechOrSound}, rms=${s8bGate.originalRmsDb} dBFS)")
        println("  FreeLLM Whisper CLEAN  : (${s8bFreeClean.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8bFreeClean.text))}% -> ${s8bFreeClean.text}")
        println("  FreeLLM Whisper ENHANC : (${s8bFreeEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8bFreeEnh.text))}% -> ${s8bFreeEnh.text}")
        println("  NVIDIA Parakeet CLEAN  : (${s8bParaClean.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8bParaClean.text))}% -> ${s8bParaClean.text}")
        println("  NVIDIA Parakeet ENHANC : (${s8bParaEnh.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s8Ref, s8bParaEnh.text))}% -> ${s8bParaEnh.text}")

        // SCENARIO 9: Fast Speech (rate=+4) & Slow Speech (rate=-3)
        val s9FastRef = "Quick update the delivery driver left a brown package by the side entrance."
        val s9FastPcm = synthesizeSpeechPcm16(s9FastRef, rate = 4)
        val s9FastWav = AudioDsp.encodeMonoWav16k(s9FastPcm, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s9FastFree = callFreeLlmWhisper(freeUrl, freeKey, s9FastWav, AudioDsp.computeRmsDb(s9FastPcm), "", "en")
        val s9FastPara = callNvidiaParakeet(nvKey, s9FastWav, AudioDsp.computeRmsDb(s9FastPcm))
        val s9FastFusion = TranscriptConsensus.buildGoldFusionPrompt(listOf(s9FastFree, s9FastPara).filter { it.ok }, TranscriptLanguageMode.BENGALI_ONLY, -20f, emptyList())
        val (s9FastJOk, s9FastJText, s9FastJMs) = callNvidiaLightningJudge(nvKey, s9FastFusion, -20f)

        println("\n[SCENARIO 9: Fast Speech (rate=+4, ${"%.1f".format(s9FastPcm.size.toFloat() / SAMPLE_RATE)}s)]")
        println("  REF             : $s9FastRef")
        println("  FreeLLM Whisper : (${s9FastFree.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s9FastRef, s9FastFree.text))}% -> ${s9FastFree.text}")
        println("  NVIDIA Parakeet : (${s9FastPara.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s9FastRef, s9FastPara.text))}% -> ${s9FastPara.text}")
        println("  NVIDIA Judge    : ok=$s9FastJOk (${s9FastJMs}ms) WER=${"%.1f".format(computeWerPercent(s9FastRef, s9FastJText))}% -> $s9FastJText")

        // SCENARIO 10: Long Multi-Sentence Clip with Natural Pauses
        val partA = synthesizeSpeechPcm16("First check if the kitchen window is locked.")
        val partB = synthesizeSpeechPcm16("Then listen for footsteps near the stairs.")
        val partC = synthesizeSpeechPcm16("Finally save a snapshot if anything moves.")
        val pause = ShortArray((SAMPLE_RATE * 1.1).toInt()) { 0 }
        val s10Pcm = partA + pause + partB + pause + partC
        val s10Ref = "First check if the kitchen window is locked. Then listen for footsteps near the stairs. Finally save a snapshot if anything moves."
        val s10Gate = AudioSpeechGate.analyzeAndTrim(s10Pcm, SAMPLE_RATE, trimSilence = true)
        val s10CleanWav = AudioDsp.encodeMonoWav16k(s10Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = false)
        val s10EnhWav = AudioDsp.encodeMonoWav16k(s10Gate.samples, SAMPLE_RATE, applyAmbientEnhancement = true)
        val s10AudioPrompt = TranscriptConsensus.buildAudioPrompt(s10Gate.trimmedSeconds, s10Gate.originalRmsDb, TranscriptLanguageMode.BENGALI_ONLY, emptyList())

        // SCENARIO 11: True Parallel Wall-Clock Gold Fusion Benchmark (3 engines in parallel + Lightning Judge)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val wallStart = System.currentTimeMillis()
            val fFree = pool.submit(Callable { callFreeLlmWhisper(freeUrl, freeKey, s10CleanWav, s10Gate.originalRmsDb, "", "en") })
            val fPara = pool.submit(Callable { callNvidiaParakeet(nvKey, s10CleanWav, s10Gate.originalRmsDb) })
            val fOmni = pool.submit(Callable { callNvidiaNemotronOmni(nvKey, s10EnhWav, s10Gate.originalRmsDb, s10AudioPrompt) })

            val rFree = fFree.get()
            val rPara = fPara.get()
            val rOmni = fOmni.get()
            val parallelMs = System.currentTimeMillis() - wallStart

            val allRes = listOf(rFree, rPara, rOmni)
            val matchPct = TranscriptConsensus.computeAgreementPercent(allRes.filter { it.ok && !it.isNoSpeech })
            val fusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(allRes.filter { it.ok }, TranscriptLanguageMode.BENGALI_ONLY, s10Gate.originalRmsDb, emptyList())
            val (jOk, jText, jMs) = callNvidiaLightningJudge(nvKey, fusionPrompt, s10Gate.originalRmsDb)
            val totalWallMs = System.currentTimeMillis() - wallStart

            println("\n[SCENARIO 10 & 11: Long Multi-Sentence (${"%.1f".format(s10Gate.trimmedSeconds)}s) + True Parallel Gold Fusion]")
            println("  REF             : $s10Ref")
            println("  FreeLLM Whisper : (${rFree.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s10Ref, rFree.text))}% -> ${rFree.text}")
            println("  NVIDIA Parakeet : (${rPara.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s10Ref, rPara.text))}% -> ${rPara.text}")
            println("  NVIDIA Omni 30B : (${rOmni.latencyMs}ms) WER=${"%.1f".format(computeWerPercent(s10Ref, rOmni.text))}% -> ${rOmni.text}")
            println("  Agreement       : $matchPct% | Parallel Stage=${parallelMs}ms | Judge=${jMs}ms | Total Wall=${totalWallMs}ms")
            println("  Gold Fusion Out : ok=$jOk WER=${"%.1f".format(computeWerPercent(s10Ref, jText))}% -> $jText")

            assertTrue(jOk, "Parallel Gold Fusion judge failed: $jText")
            assertTrue(computeWerPercent(s10Ref, jText) <= 15.0, "Long clip Gold Fusion WER too high: $jText")
        } finally {
            pool.shutdownNow()
        }
    }

    private fun synthesizeBengaliSpeechMp3AndPcm(bengaliText: String, log: StringBuilder): Pair<ByteArray, ShortArray?> {
        val tmpMp3 = File.createTempFile("rm_bn_", ".mp3")
        val tmpWav = File.createTempFile("rm_bn_", ".wav")
        try {
            val encoded = java.net.URLEncoder.encode(bengaliText, "UTF-8")
            val ttsUrl = "https://translate.google.com/translate_tts?ie=UTF-8&tl=bn&client=tw-ob&q=$encoded"
            val conn = (URL(ttsUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Mozilla/5.0")
                connectTimeout = 10_000
                readTimeout = 15_000
            }
            val code = conn.responseCode
            require(code in 200..299) { "Google TTS returned HTTP $code" }
            val mp3Bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            tmpMp3.writeBytes(mp3Bytes)
            log.appendLine("  Google TTS BN MP3 downloaded: ${mp3Bytes.size} bytes")

            // Try ffmpeg (on PATH or common locations)
            val ffmpegCandidates = listOf(
                "ffmpeg",
                "C:\\ffmpeg\\bin\\ffmpeg.exe",
                "C:\\ProgramData\\chocolatey\\bin\\ffmpeg.exe",
                "C:\\Users\\Shamim\\scoop\\shims\\ffmpeg.exe",
            )
            for (bin in ffmpegCandidates) {
                try {
                    val proc = ProcessBuilder(
                        bin, "-y", "-i", tmpMp3.absolutePath,
                        "-ac", "1", "-ar", "16000", "-sample_fmt", "s16",
                        tmpWav.absolutePath,
                    ).redirectErrorStream(true).start()
                    val exit = proc.waitFor()
                    if (exit == 0 && tmpWav.length() > 44) {
                        log.appendLine("  Decoded MP3->WAV via $bin (${tmpWav.length()} bytes)")
                        return mp3Bytes to readWavPcm16(tmpWav.readBytes())
                    }
                } catch (_: Exception) {
                }
            }

            // Try Python (pydub / av / librosa / miniaudio / imageio_ffmpeg)
            try {
                val pyCode = """
                    import sys
                    mp3, wav = sys.argv[1], sys.argv[2]
                    try:
                        import imageio_ffmpeg, subprocess
                        subprocess.check_call([imageio_ffmpeg.get_ffmpeg_exe(), '-y', '-i', mp3, '-ac', '1', '-ar', '16000', '-sample_fmt', 's16', wav])
                        print('OK_IMAGEIO')
                        sys.exit(0)
                    except Exception as e:
                        pass
                    try:
                        import av, wave, numpy as np
                        c = av.open(mp3)
                        resampler = av.AudioResampler(format='s16', layout='mono', rate=16000)
                        chunks = []
                        for frame in c.decode(audio=0):
                            for rf in resampler.resample(frame):
                                chunks.append(rf.to_ndarray().tobytes())
                        with wave.open(wav, 'wb') as w:
                            w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
                            w.writeframes(b''.join(chunks))
                        print('OK_PYAV')
                        sys.exit(0)
                    except Exception as e:
                        print('PY_ERR:', e)
                        sys.exit(1)
                """.trimIndent()
                val proc = ProcessBuilder("python", "-c", pyCode, tmpMp3.absolutePath, tmpWav.absolutePath)
                    .redirectErrorStream(true).start()
                val pyOut = proc.inputStream.bufferedReader().readText().trim()
                val exit = proc.waitFor()
                log.appendLine("  Python decode attempt: exit=$exit out=$pyOut")
                if (exit == 0 && tmpWav.length() > 44) {
                    return mp3Bytes to readWavPcm16(tmpWav.readBytes())
                }
            } catch (e: Exception) {
                log.appendLine("  Python unavailable: ${e.message}")
            }

            // Fallback: try Windows MediaFoundation via PowerShell + System.Speech check
            return mp3Bytes to null
        } finally {
            tmpMp3.delete()
            tmpWav.delete()
        }
    }

    @Suppress("unused")
    private fun extractAllJsonModelIds(json: String): List<String> {
        val regex = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"")
        return regex.findAll(json).map { it.groupValues[1] }.distinct().toList()
    }

    @Test
    fun probeNvcfParaakeetLanguageSupport() {
        if (!isOptedIn()) return
        val log = StringBuilder()
        val reportFile = File("C:\\Users\\Shamim\\.gemini\\antigravity-acp\\brain\\6c3374af-de56-475c-be03-464ea216ed87\\scratch\\nvcf_lang_probe.txt")
        reportFile.parentFile?.mkdirs()
        try {
            val props = loadLocalProps()
            val nvKey = props.getProperty("transcriber.nvidia.apiKey", "").trim()
            log.appendLine("nvidia key present: ${nvKey.isNotBlank()}")
            if (nvKey.isBlank()) return
            val bnRef = "আমি এখন রান্নাঘরে যাচ্ছি, একটু পরে আসছি। দরজাটা বন্ধ করে দাও।"
            val (_, bnPcmRaw) = synthesizeBengaliSpeechMp3AndPcm(bnRef, log)
            if (bnPcmRaw == null) { log.appendLine("[PROBE] Bengali TTS failed"); return }
            val bnPcmRoom = scaleToTargetDb(bnPcmRaw, -34f)
            val wavBytes = AudioDsp.encodeMonoWav16k(bnPcmRoom, SAMPLE_RATE, applyAmbientEnhancement = false)
            log.appendLine("probe clip: ${bnPcmRoom.size / SAMPLE_RATE.toFloat()}s, rmsDb=${AudioDsp.computeRmsDb(bnPcmRoom)}")
            for (lang in listOf("bn-IN", "bn", "en-US", null)) {
                val fields = linkedMapOf("response_format" to "json")
                if (lang != null) fields["language"] = lang
                val t0 = System.currentTimeMillis()
                val (code, body) = httpPostMultipartWav(
                    url = NVIDIA_PARAKEET_URL,
                    headers = mapOf("Authorization" to "Bearer $nvKey", "NVCF-POLL-SECONDS" to "60"),
                    fields = fields,
                    wavBytes = wavBytes,
                )
                log.appendLine("PROBE language=$lang -> HTTP $code (${System.currentTimeMillis() - t0}ms) -> ${body.take(500)}")
            }
        } catch (t: Throwable) {
            log.appendLine("[THROWABLE] ${t.javaClass.name}: ${t.message}")
        } finally {
            reportFile.writeText(log.toString(), Charsets.UTF_8)
        }
    }

    @Test
    fun diagnoseBengaliAndDiscoverAllAiResources() {
        if (!isOptedIn()) return

        val log = StringBuilder()
        val reportFile = File("C:\\Users\\Shamim\\.gemini\\antigravity-acp\\brain\\6c3374af-de56-475c-be03-464ea216ed87\\scratch\\bengali_diag.txt")
        reportFile.parentFile?.mkdirs()

        try {
            val props = loadLocalProps()
            val freeUrl = props.getProperty("transcriber.freellmapi.baseUrl", "http://127.0.0.1:3001/v1").trim()
            val freeKey = props.getProperty("transcriber.freellmapi.apiKey", "").trim()
            val nvKey = props.getProperty("transcriber.nvidia.apiKey", "").trim()

            log.appendLine("==========================================================================")
            log.appendLine("LIVE BENGALI TRANSCRIPTION + ENGLISH-IN-PARENTHESES BENCHMARK")
            log.appendLine("==========================================================================")

            val effectiveFreeUrl = freeUrl.ifBlank { "http://127.0.0.1:3001/v1" }

            // Synthesize REAL spoken Bengali clip (quiet room level -34 dBFS matching live S22 Ultra!)
            val bnRef = "আমি এখন রান্নাঘরে যাচ্ছি, একটু পরে আসছি। দরজাটা বন্ধ করে দাও।"
            val enMeaning = "I am going to the kitchen right now, I will come back a little later. Close the door."
            log.appendLine("GROUND TRUTH BN : $bnRef")
            log.appendLine("EXPECTED EN     : ($enMeaning)")

            val (_, bnPcmRaw) = synthesizeBengaliSpeechMp3AndPcm(bnRef, log)
            requireNotNull(bnPcmRaw) { "WAV decode failed" }

            val bnPcmRoom = scaleToTargetDb(bnPcmRaw, targetDb = -34f)
            val bnCleanWav = AudioDsp.encodeMonoWav16k(bnPcmRoom, SAMPLE_RATE, applyAmbientEnhancement = false)
            val bnEnhWav = AudioDsp.encodeMonoWav16k(bnPcmRoom, SAMPLE_RATE, applyAmbientEnhancement = true)
            val rmsDb = AudioDsp.computeRmsDb(bnPcmRoom)
            val durSec = bnPcmRoom.size.toFloat() / SAMPLE_RATE
            val b64Enh = Base64.getEncoder().encodeToString(bnEnhWav)
            val bnAudioPrompt = TranscriptConsensus.buildAudioPrompt(durSec, rmsDb, TranscriptLanguageMode.BENGALI_ONLY, emptyList())
            val curWhisperPrompt = TranscriptConsensus.buildWhisperContextPrompt(TranscriptLanguageMode.BENGALI_ONLY, emptyList())

            fun testChatAudio(base: String, key: String, model: String, useAudioUrl: Boolean = false, extraHeaders: Map<String, String> = emptyMap()): String {
                val t0 = System.currentTimeMillis()
                val audioPart = if (useAudioUrl) {
                    """{"type":"audio_url","audio_url":{"url":"data:audio/wav;base64,$b64Enh"}}"""
                } else {
                    """{"type":"input_audio","input_audio":{"data":"$b64Enh","format":"wav"}}"""
                }
                val payload = """{"model":"$model","temperature":0.1,"max_tokens":512,"messages":[{"role":"user","content":[{"type":"text","text":"${jsonEscape(bnAudioPrompt)}"},$audioPart]}]}"""
                return try {
                    val (c, b) = httpPostJson("${base.trimEnd('/')}/chat/completions", payload, mapOf("Authorization" to "Bearer $key") + extraHeaders, readTimeoutMs = 35_000)
                    val ms = System.currentTimeMillis() - t0
                    val content = extractJsonStringField(b, "content")?.trim().orEmpty()
                    if (c in 200..299 && content.isNotBlank()) "HTTP $c (${ms}ms) -> $content"
                    else "HTTP $c (${ms}ms) -> ERR: ${b.take(200)}"
                } catch (e: Exception) {
                    "EXC (${System.currentTimeMillis() - t0}ms): ${e.message}"
                }
            }

            // Run all audio engines in parallel for speed!
            val pool = Executors.newFixedThreadPool(8)
            try {
                val tasks = linkedMapOf(
                    "(A) CURRENT FreeLLM whisper-1 (no lang + EN prompt)" to Callable {
                        val r = callFreeLlmWhisper(effectiveFreeUrl, freeKey, bnCleanWav, rmsDb, curWhisperPrompt, null)
                        "ok=${r.ok} (${r.latencyMs}ms) -> ${r.text} ${r.error}"
                    },
                    "(B) FreeLLM whisper-1 (lang=bn, clean WAV)" to Callable {
                        val r = callFreeLlmWhisper(effectiveFreeUrl, freeKey, bnCleanWav, rmsDb, "", "bn")
                        "ok=${r.ok} (${r.latencyMs}ms) -> ${r.text} ${r.error}"
                    },
                    "(C) FreeLLM whisper-1 (lang=bn, enhanced WAV)" to Callable {
                        val r = callFreeLlmWhisper(effectiveFreeUrl, freeKey, bnEnhWav, rmsDb, "", "bn")
                        "ok=${r.ok} (${r.latencyMs}ms) -> ${r.text} ${r.error}"
                    },
                    "(D) FreeLLM whisper-1 (auto-lang, NO prompt)" to Callable {
                        val r = callFreeLlmWhisper(effectiveFreeUrl, freeKey, bnCleanWav, rmsDb, "", null)
                        "ok=${r.ok} (${r.latencyMs}ms) -> ${r.text} ${r.error}"
                    },
                    "(E) FreeLLM /audio/translations (Whisper -> EN)" to Callable {
                        val t0 = System.currentTimeMillis()
                        val (c, b) = httpPostMultipartWav("${effectiveFreeUrl.trimEnd('/')}/audio/translations", mapOf("Authorization" to "Bearer $freeKey"), linkedMapOf("model" to "whisper-1", "response_format" to "json", "temperature" to "0"), bnEnhWav)
                        "HTTP $c (${System.currentTimeMillis() - t0}ms) -> ${extractJsonStringField(b, "text") ?: b.take(160)}"
                    },
                    "(F) NVIDIA Parakeet (lang=auto on Bengali)" to Callable {
                        val r = callNvidiaParakeet(nvKey, bnCleanWav, rmsDb, TranscriptLanguageMode.BENGALI_ONLY)
                        "ok=${r.ok} (${r.latencyMs}ms) -> ${r.text} ${r.error}"
                    },
                    "(G) NVIDIA Nemotron Omni 30B (input_audio)" to Callable {
                        val r = callNvidiaNemotronOmni(nvKey, bnEnhWav, rmsDb, bnAudioPrompt)
                        "ok=${r.ok} (${r.latencyMs}ms) -> ${r.text} ${r.error}"
                    },
                    "(H) FreeLLM gemini-2.5-flash (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "gemini-2.5-flash", useAudioUrl = false)
                    },
                    "(I) FreeLLM gemini-3-flash-preview (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "gemini-3-flash-preview", useAudioUrl = false)
                    },
                    "(J) FreeLLM gemini-flash (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "gemini-flash", useAudioUrl = false)
                    },
                    "(K) FreeLLM qwen3.5-omni-flash (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "qwen3.5-omni-flash", useAudioUrl = false)
                    },
                    "(L) FreeLLM qwen3.5-omni-plus (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "qwen3.5-omni-plus", useAudioUrl = false)
                    },
                    "(M) FreeLLM voxtral-small (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "voxtral-small", useAudioUrl = false)
                    },
                    "(N) FreeLLM gemma-4-31b-it (input_audio)" to Callable {
                        testChatAudio(effectiveFreeUrl, freeKey, "gemma-4-31b-it", useAudioUrl = false)
                    },
                    "(O) NVIDIA google/gemma-4-31b-it (input_audio)" to Callable {
                        testChatAudio("https://integrate.api.nvidia.com/v1", nvKey, "google/gemma-4-31b-it", useAudioUrl = false)
                    },
                )
                val futures = tasks.mapValues { (_, call) -> pool.submit(call) }
                log.appendLine("\n[AUDIO ENGINE RESULTS ON REAL SPOKEN BENGALI]")
                for ((label, fut) in futures) {
                    log.appendLine("  $label\n      ${fut.get()}")
                }

                // Also benchmark text judges translating Bengali ASR -> "বাংলা (English translation)"
                val bnCandidate = ProviderTranscriptResult(
                    provider = TranscriberProviderId.FREE_LLM_API,
                    ok = true,
                    text = bnRef,
                    model = "whisper-1",
                )
                val fusionPrompt = TranscriptConsensus.buildGoldFusionPrompt(
                    candidates = listOf(bnCandidate),
                    languageMode = TranscriptLanguageMode.BENGALI_ONLY,
                    levelDb = rmsDb,
                    recentContext = emptyList(),
                )
                val judgeTasks = linkedMapOf(
                    "NVIDIA nemotron-3.5-lightning-30b-a3b" to Callable {
                        val (ok, out, ms) = callNvidiaLightningJudge(nvKey, fusionPrompt, rmsDb)
                        "ok=$ok (${ms}ms) -> $out"
                    },
                    "NVIDIA google/gemma-4-31b-it" to Callable {
                        val t0 = System.currentTimeMillis()
                        val payload = """{"model":"google/gemma-4-31b-it","temperature":0.1,"max_tokens":512,"messages":[{"role":"system","content":"You reconcile multi-engine speech transcripts into a single accurate transcript. Output only the final transcript."},{"role":"user","content":"${jsonEscape(fusionPrompt)}"}]}"""
                        val (c, b) = httpPostJson(NVIDIA_CHAT_URL, payload, mapOf("Authorization" to "Bearer $nvKey"), readTimeoutMs = 25_000)
                        "HTTP $c (${System.currentTimeMillis() - t0}ms) -> ${extractJsonStringField(b, "content")?.trim() ?: b.take(180)}"
                    },
                    "FreeLLM gemini-2.5-flash" to Callable {
                        val t0 = System.currentTimeMillis()
                        val payload = """{"model":"gemini-2.5-flash","temperature":0.1,"max_tokens":512,"messages":[{"role":"system","content":"You reconcile multi-engine speech transcripts into a single accurate transcript. Output only the final transcript."},{"role":"user","content":"${jsonEscape(fusionPrompt)}"}]}"""
                        val (c, b) = httpPostJson("${effectiveFreeUrl.trimEnd('/')}/chat/completions", payload, mapOf("Authorization" to "Bearer $freeKey"), readTimeoutMs = 25_000)
                        "HTTP $c (${System.currentTimeMillis() - t0}ms) -> ${extractJsonStringField(b, "content")?.trim() ?: b.take(180)}"
                    },
                    "FreeLLM auto" to Callable {
                        val (ok, out, ms) = callFreeLlmAutoJudge(effectiveFreeUrl, freeKey, fusionPrompt, rmsDb)
                        "ok=$ok (${ms}ms) -> $out"
                    },
                )
                val judgeFutures = judgeTasks.mapValues { (_, call) -> pool.submit(call) }
                log.appendLine("\n[JUDGE BENCHMARK: BENGALI -> BENGALI + (ENGLISH)]")
                for ((label, fut) in judgeFutures) {
                    log.appendLine("  $label\n      ${fut.get()}")
                }
            } finally {
                pool.shutdownNow()
            }
        } catch (t: Throwable) {
            log.appendLine("\n[THROWABLE] ${t.javaClass.name}: ${t.message}")
            t.stackTrace.take(10).forEach { log.appendLine("    at $it") }
        } finally {
            reportFile.writeText(log.toString(), Charsets.UTF_8)
        }
    }
}
