package com.shamim.remotemonitor.analysis

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class AudioSourceType(val wireValue: String, val label: String) {
    LIVE_PERSON("LIVE_PERSON", "Live Person"),
    TV_MEDIA("TV_MEDIA", "TV / Media"),
}

data class AudioSourceClassification(
    val sourceType: AudioSourceType,
    val confidence: Float,
    val tvMediaScore: Float,
    val crestFactorDb: Float,
    val lowEndResonanceRatio: Float,
    val musicBedScore: Float,
)

data class SpeakerMatchResult(
    val speakerId: String,
    val similarity: Float,
    val isEnrolledProfile: Boolean,
)

data class SpeakerProfileSnapshot(
    val name: String,
    val embedding: FloatArray,
    val isEnrolled: Boolean,
    val sampleCount: Int = 1,
) {
    override fun equals(other: Any?): Boolean {
        return this === other || (other is SpeakerProfileSnapshot) &&
                (name == other.name) &&
                embedding.contentEquals(other.embedding) &&
                (isEnrolled == other.isEnrolled) &&
                (sampleCount == other.sampleCount)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + embedding.contentHashCode()
        result = 31 * result + isEnrolled.hashCode()
        result = 31 * result + sampleCount
        return result
    }
}

data class StructuredTranscriptEvent(
    val timestamp: String,
    val sourceType: AudioSourceType,
    val speaker: String,
    val confidence: Float,
    val langMix: String,
    val originalText: String,
    val englishText: String,
    val vadPeakProb: Float = 1.0f,
    val rawRmsDb: Float = -40f,
    /** Origin classification (FOREGROUND_SPEECH / BG_MEDIA / NON_VERBAL / SILENCE). */
    val origin: TranscriptOrigin = TranscriptOrigin.FOREGROUND_SPEECH,
    /** Acoustic speaker hint (acoustic_id or "UNKNOWN"); never a family name guessed from text. */
    val speakerHint: String = "",
    /** Deterministic quality classification — never UNKNOWN for persisted rows. */
    val qualityFlag: TranscriptQualityFlag = TranscriptQualityFlag.VERIFIED,
    /** Speech-band RMS level in dBFS rounded to 0.1 dB. */
    val avgDbfs: Float = rawRmsDb,
    /** Spatial/source room descriptor (e.g. NEAR_FIELD:LIVE_PERSON, ANOTHER_ROOM:LIVE_PERSON, MID_ROOM:TV_MEDIA). */
    val roomSource: String = "",
) {
    fun toJson(): String {
        val conf = ((confidence * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
        val safeDb = if (avgDbfs.isFinite()) ((avgDbfs * 10f).roundToInt() / 10f) else AudioDsp.SILENCE_DB
        return buildString {
            append('{')
            append("\"timestamp\":\"").append(jsonEscape(timestamp)).append("\",")
            append("\"source_type\":\"").append(sourceType.wireValue).append("\",")
            append("\"speaker\":\"").append(jsonEscape(speaker)).append("\",")
            append("\"confidence\":").append(conf).append(',')
            append("\"lang_mix\":\"").append(jsonEscape(langMix)).append("\",")
            append("\"original_text\":\"").append(jsonEscape(originalText)).append("\",")
            append("\"english_text\":\"").append(jsonEscape(englishText)).append('"')
            append(",\"origin\":\"").append(origin.name).append("\"")
            append(",\"speaker_hint\":\"").append(jsonEscape(speakerHint)).append('"')
            append(",\"quality_flag\":\"").append(qualityFlag.name).append('"')
            append(",\"avg_dbfs\":").append(safeDb)
            append(",\"room_source\":\"").append(jsonEscape(roomSource.ifBlank { sourceType.wireValue })).append('"')
            append('}')
        }
    }

    companion object {
        private val PAREN_EN_REGEX = Regex("\\(([^()]{2,})\\)")

        fun fromTranscript(
            cleanedText: String,
            sourceType: AudioSourceType,
            speaker: String,
            confidence: Float,
            vadPeakProb: Float = 1.0f,
            rawRmsDb: Float = -40f,
            nowUtcMs: Long = System.currentTimeMillis(),
            origin: TranscriptOrigin = TranscriptOrigin.FOREGROUND_SPEECH,
            speakerHint: String = "",
            qualityFlag: TranscriptQualityFlag = TranscriptQualityFlag.VERIFIED,
            avgDbfs: Float = rawRmsDb,
            roomSource: String = "",
        ): StructuredTranscriptEvent {
            val trimmed = cleanedText.trim()
            val hasBengali = trimmed.any { it in '\u0980'..'\u09FF' }

            val parenMatches = PAREN_EN_REGEX.findAll(trimmed).toList()
            val extractedEnglish = if (hasBengali && parenMatches.isNotEmpty()) {
                parenMatches.joinToString(" ") { it.groupValues[1].trim() }.trim()
            } else {
                ""
            }
            val originalPart = if (hasBengali && parenMatches.isNotEmpty()) {
                trimmed.replace(PAREN_EN_REGEX, " ").replace(Regex("\\s+"), " ").trim()
            } else {
                trimmed
            }

            val hasLatinOutsideParens = originalPart.any { it in 'A'..'Z' || it in 'a'..'z' }
            val langMix = when {
                hasBengali && hasLatinOutsideParens -> "bn-en"
                hasBengali -> "bn"
                else -> "en"
            }
            val englishText = when {
                extractedEnglish.isNotBlank() -> extractedEnglish
                !hasBengali -> trimmed
                else -> trimmed
            }

            return StructuredTranscriptEvent(
                timestamp = formatUtcIso(nowUtcMs),
                sourceType = sourceType,
                speaker = speaker,
                confidence = confidence.coerceIn(0f, 1f),
                langMix = langMix,
                originalText = originalPart.ifBlank { trimmed },
                englishText = englishText,
                vadPeakProb = vadPeakProb,
                rawRmsDb = rawRmsDb,
                origin = origin,
                speakerHint = speakerHint,
                qualityFlag = qualityFlag,
                avgDbfs = if (avgDbfs.isFinite()) avgDbfs else rawRmsDb,
                roomSource = roomSource.ifBlank { sourceType.wireValue },
            )
        }
    }
}

/**
 * Pure-Kotlin **Path A (raw untouched audio)** classifier distinguishing a live human speaker
 * in the room (`LIVE_PERSON`) from compressed television, YouTube, or speaker playback (`TV_MEDIA`).
 *
 * Acoustic cues combined (zero heavy native ML models required on phone):
 * 1. **Crest factor (peak-to-RMS in dB):** Broadcast TV/media is heavily dynamically compressed
 *    (lower crest factor ~5–10 dB) vs natural room speech (~12–20+ dB).
 * 2. **Low-frequency resonance ratio (`85–250 Hz` vs `300–3000 Hz`):** Small TV/phone speakers
 *    attenuate chest-resonance frequencies (`<250 Hz`), reducing the low-to-mid energy ratio.
 * 3. **Music / soundtrack bed indicator:** Sustained continuous background harmonic floor
 *    (high 10th-percentile-to-median frame floor + spectral continuity) weights toward `TV_MEDIA`.
 */
object AudioSourceClassifier {
    fun classify(
        rawSamplesPathA: ShortArray,
        sampleRate: Int = 16_000,
    ): AudioSourceClassification {
        if (rawSamplesPathA.size < 512) {
            return AudioSourceClassification(
                sourceType = AudioSourceType.LIVE_PERSON,
                confidence = 0.5f,
                tvMediaScore = 0.25f,
                crestFactorDb = 12f,
                lowEndResonanceRatio = 0.25f,
                musicBedScore = 0f,
            )
        }

        // 1. Crest factor & 40ms syllable envelope computed on 4 kHz speech-band filtered samples
        //    so continuous 4.2–8 kHz outdoor crickets cannot flatten crest/syllable depth and
        //    falsely push LIVE_PERSON speech toward TV_MEDIA.
        val lpf1 = AudioDsp.BiquadLowPass(sampleRate, cutoffHz = 4_000.0)
        val lpf2 = AudioDsp.BiquadLowPass(sampleRate, cutoffHz = 4_000.0)
        val speechSamples = FloatArray(rawSamplesPathA.size)
        var sumSq = 0.0
        val absList = FloatArray((rawSamplesPathA.size + 3) / 4)
        var absCount = 0
        for (i in rawSamplesPathA.indices) {
            val v = lpf2.processSample(lpf1.processSample(rawSamplesPathA[i] / 32768f))
            speechSamples[i] = v
            sumSq += v.toDouble() * v.toDouble()
            if ((i and 3) == 0 && absCount < absList.size) {
                absList[absCount++] = abs(v)
            }
        }
        val rms = sqrt(sumSq / rawSamplesPathA.size).toFloat().coerceAtLeast(1e-6f)
        absList.sort(0, absCount)
        val p995 = absList[(absCount * 0.995f).toInt().coerceIn(0, maxOf(0, absCount - 1))]
            .coerceAtLeast(rms)
        val crestDb = (20.0 * log10((p995 / rms).toDouble())).toFloat().coerceIn(0f, 30f)

        // 2. Low-frequency resonance ratio: (85–250 Hz) vs (300–3000 Hz) via Welch PSD
        val fftSize = 1024
        val psd = SignalFft.computeWelchPsd(rawSamplesPathA, fftSize = fftSize, hopSize = 512)
        val binHz = sampleRate.toFloat() / fftSize.toFloat()
        val half = fftSize / 2
        var lowPower = 0.0
        var midPower = 0.0
        var midLogSum = 0.0
        var midBins = 0
        for (b in 1 until half) {
            val hz = b * binHz
            val p = maxOf(psd[b], 1e-12)
            if (hz in 85f..250f) {
                lowPower += p
            } else if (hz in 300f..3_000f) {
                midPower += p
                midLogSum += ln(p)
                midBins++
            }
        }
        val lowEndRatio = (lowPower / maxOf(midPower, 1e-12)).toFloat().coerceIn(0f, 4f)
        val midMean = midPower / maxOf(1, midBins)
        val midFlatness = (kotlin.math.exp(midLogSum / maxOf(1, midBins)) / maxOf(midMean, 1e-12))
            .toFloat().coerceIn(0f, 1f)

        // 3. Music/soundtrack bed continuity: compressed broadcast audio has very small gaps between syllables
        val frameSize = (sampleRate * 40) / 1000 // 40ms frames
        val frameCount = speechSamples.size / frameSize
        val frameDbs = FloatArray(maxOf(1, frameCount))
        for (f in 0 until frameCount) {
            val base = f * frameSize
            var fSum = 0.0
            for (i in 0 until frameSize) {
                val s = speechSamples[base + i].toDouble()
                fSum += s * s
            }
            val fRms = sqrt(fSum / frameSize)
            frameDbs[f] = (20.0 * log10(maxOf(fRms, 1e-6))).toFloat()
        }
        if (frameCount == 0) {
            // Utterance shorter than one 40ms frame: fall back to overall speech-band RMS.
            frameDbs[0] = (20.0 * log10(maxOf(rms.toDouble(), 1e-6))).toFloat()
        }
        frameDbs.sort()
        val p15Db = frameDbs[(frameDbs.size * 0.15f).toInt().coerceIn(0, frameDbs.lastIndex)]
        val p75Db = frameDbs[(frameDbs.size * 0.75f).toInt().coerceIn(0, frameDbs.lastIndex)]
        val syllableDepthDb = (p75Db - p15Db).coerceAtLeast(0f)

        // Small syllable gap (< 7 dB) + elevated tonal music bed -> high music/TV score
        val compressionScore = ((11.5f - crestDb) / 5.5f).coerceIn(0f, 1f)
        val weakBassScore = ((0.14f - lowEndRatio) / 0.12f).coerceIn(0f, 1f)
        val continuityScore = ((9.5f - syllableDepthDb) / 6.5f).coerceIn(0f, 1f)
        val tonalBedScore = ((0.35f - midFlatness) / 0.25f).coerceIn(0f, 1f)
        val musicBedScore = (0.65f * continuityScore + 0.35f * tonalBedScore).coerceIn(0f, 1f)

        // Weighted fusion: TV/media typically exhibits compressed crest + weak <250Hz resonance + music bed
        val tvScore = (
            0.38f * compressionScore +
                0.34f * weakBassScore +
                0.28f * musicBedScore
            ).coerceIn(0f, 1f)

        val isTv = tvScore >= 0.56f || (musicBedScore >= 0.72f && compressionScore >= 0.50f)
        val sourceType = if (isTv) AudioSourceType.TV_MEDIA else AudioSourceType.LIVE_PERSON
        val confidence = if (isTv) {
            (0.55f + (tvScore - 0.50f) * 0.9f).coerceIn(0.55f, 0.98f)
        } else {
            (0.55f + (0.56f - tvScore) * 0.8f).coerceIn(0.55f, 0.98f)
        }

        return AudioSourceClassification(
            sourceType = sourceType,
            confidence = confidence,
            tvMediaScore = tvScore,
            crestFactorDb = crestDb,
            lowEndResonanceRatio = lowEndRatio,
            musicBedScore = musicBedScore,
        )
    }
}

/**
 * Acoustic proximity class separating near-field speech at the device camera from
 * muffled/reverberant voices originating in another room.
 */
enum class SpeechProximity(val wireValue: String, val label: String) {
    NEAR_FIELD("NEAR_FIELD", "Near Camera"),
    MID_ROOM("MID_ROOM", "Same Room"),
    ANOTHER_ROOM("ANOTHER_ROOM", "Another Room"),
}

data class AudioProximityEstimate(
    val proximity: SpeechProximity,
    val confidence: Float,
    val speechBandRmsDb: Float,
    val consonantClarityRatio: Float,
    val speechModulationDepthDb: Float,
    val cricketsDetected: Boolean,
)

/**
 * Pure-Kotlin **Path A** acoustic proximity estimator distinguishing near-field speech at
 * the phone microphone from muffled, reverberant speech coming from another room — while
 * staying completely immune to 4.2–8 kHz outdoor cricket chirping.
 *
 * Acoustic cues combined:
 * 1. **True speech-band RMS (`115 Hz – 3.8 kHz`):** excludes 50/60 Hz hum and 4–8 kHz crickets.
 * 2. **Wall-attenuation / consonant clarity ratio (`1.5–3.8 kHz` vs `200–900 Hz`):** walls and
 *    doorways act as a low-pass filter on speech, strongly attenuating upper consonant formants.
 * 3. **Direct-to-reverberant syllable modulation depth (`p85 - p15` dB on 40 ms speech frames):**
 *    near-field speech has crisp inter-syllable valleys; another-room speech is smeared by reverb.
 */
object AudioProximityClassifier {
    fun classify(
        rawSamplesPathA: ShortArray,
        sampleRate: Int = 16_000,
    ): AudioProximityEstimate {
        if (rawSamplesPathA.size < 512) {
            return AudioProximityEstimate(
                proximity = SpeechProximity.MID_ROOM,
                confidence = 0.5f,
                speechBandRmsDb = AudioDsp.SILENCE_DB,
                consonantClarityRatio = 0.25f,
                speechModulationDepthDb = 0f,
                cricketsDetected = false,
            )
        }

        val hpf = AudioDsp.BiquadHighPass80Hz(sampleRate, cutoffHz = 115.0)
        val lpf1 = AudioDsp.BiquadLowPass(sampleRate, cutoffHz = 3_800.0)
        val lpf2 = AudioDsp.BiquadLowPass(sampleRate, cutoffHz = 3_800.0)
        val speechSamples = FloatArray(rawSamplesPathA.size)
        var sumSq = 0.0
        for (i in rawSamplesPathA.indices) {
            val hp = hpf.processSample(rawSamplesPathA[i] / 32768f)
            val sb = lpf2.processSample(lpf1.processSample(hp))
            speechSamples[i] = sb
            sumSq += sb.toDouble() * sb.toDouble()
        }
        val speechRms = sqrt(sumSq / speechSamples.size).coerceAtLeast(0.000015849)
        val speechBandDb = (20.0 * log10(speechRms))
            .coerceIn(AudioDsp.SILENCE_DB.toDouble(), 0.0)
            .toFloat()

        val frameSize = maxOf(1, (sampleRate * 40) / 1000)
        val frameCount = speechSamples.size / frameSize
        val frameDbs = FloatArray(maxOf(1, frameCount))
        for (f in 0 until frameCount) {
            val base = f * frameSize
            var fSum = 0.0
            for (i in 0 until frameSize) {
                val s = speechSamples[base + i].toDouble()
                fSum += s * s
            }
            val fRms = sqrt(fSum / frameSize).coerceAtLeast(0.000015849)
            frameDbs[f] =
                (20.0 * log10(fRms)).coerceIn(AudioDsp.SILENCE_DB.toDouble(), 0.0).toFloat()
        }
        if (frameCount == 0) {
            frameDbs[0] = speechBandDb
        }
        frameDbs.sort()
        val p15Db = frameDbs[(frameDbs.size * 0.15f).toInt().coerceIn(0, frameDbs.lastIndex)]
        val p85Db = frameDbs[(frameDbs.size * 0.85f).toInt().coerceIn(0, frameDbs.lastIndex)]
        val modDepthDb = (p85Db - p15Db).coerceAtLeast(0f)

        val fftSize = 1024
        val psd = SignalFft.computeWelchPsd(rawSamplesPathA, fftSize = fftSize, hopSize = 512)
        val binHz = sampleRate.toFloat() / fftSize.toFloat()
        val half = fftSize / 2
        var lowMidVowelPower = 0.0
        var consonantPower = 0.0
        var highBandPower = 0.0
        var highBandLogSum = 0.0
        var highBandBins = 0
        for (b in 1 until half) {
            val hz = b * binHz
            val p = maxOf(psd[b], 1e-12)
            when {
                hz in 200f..900f -> lowMidVowelPower += p
                hz in 1_500f..3_800f -> consonantPower += p
                hz >= 4_200f -> {
                    highBandPower += p
                    highBandLogSum += ln(p)
                    highBandBins++
                }
            }
        }
        val clarityRatio =
            (consonantPower / maxOf(lowMidVowelPower, 1e-12)).toFloat().coerceIn(0f, 4f)
        val highMean = highBandPower / maxOf(1, highBandBins)
        val highDb = (10.0 * log10(maxOf(highMean, 1e-12))).coerceIn(-110.0, 0.0).toFloat()
        val highFlatness = if (highBandBins > 0) {
            (kotlin.math.exp(highBandLogSum / highBandBins) / maxOf(highMean, 1e-12)).toFloat()
                .coerceIn(0f, 1f)
        } else {
            1f
        }
        val cricketsDetected = highFlatness < 0.28f && highDb >= -62f

        val isClearlyDistant = speechBandDb <= -40f ||
                (speechBandDb <= -33f && clarityRatio < 0.15f && modDepthDb < 9.5f) ||
                (speechBandDb <= -35f && clarityRatio < 0.10f)

        val isClearlyNear = speechBandDb >= -30f &&
                (clarityRatio >= 0.14f || modDepthDb >= 9.0f)

        val proximity = when {
            isClearlyDistant -> SpeechProximity.ANOTHER_ROOM
            isClearlyNear -> SpeechProximity.NEAR_FIELD
            else -> SpeechProximity.MID_ROOM
        }

        val confidence = when (proximity) {
            SpeechProximity.ANOTHER_ROOM -> {
                val levelEvidence = ((-34f - speechBandDb) / 14f).coerceIn(0f, 1f)
                val muffleEvidence = ((0.18f - clarityRatio) / 0.15f).coerceIn(0f, 1f)
                (0.60f + 0.25f * levelEvidence + 0.13f * muffleEvidence).coerceIn(0.60f, 0.96f)
            }

            SpeechProximity.NEAR_FIELD -> {
                val levelEvidence = ((speechBandDb + 32f) / 14f).coerceIn(0f, 1f)
                val clarityEvidence = ((clarityRatio - 0.12f) / 0.25f).coerceIn(0f, 1f)
                (0.62f + 0.24f * levelEvidence + 0.12f * clarityEvidence).coerceIn(0.62f, 0.96f)
            }

            SpeechProximity.MID_ROOM -> 0.58f
        }

        return AudioProximityEstimate(
            proximity = proximity,
            confidence = confidence,
            speechBandRmsDb = ((speechBandDb * 10f).roundToInt() / 10f),
            consonantClarityRatio = clarityRatio,
            speechModulationDepthDb = ((modDepthDb * 10f).roundToInt() / 10f),
            cricketsDetected = cricketsDetected,
        )
    }
}

/**
 * Lightweight on-device Speaker Identification engine using 20-dimensional vocal tract
 * embeddings (14 mel-cepstral coefficients + pitch F0 + spectral tilt/centroid/formants)
 * computed on **Path A raw audio** for `LIVE_PERSON` utterances.
 *
 * Matches enrolled voice profiles first (cosine similarity >= `0.75`), otherwise assigns
 * and updates persistent session speaker clusters (`Speaker_1`, `Speaker_2`, ...).
 */
class SpeakerIdentifier(
    private val similarityThreshold: Float = DEFAULT_SIMILARITY_THRESHOLD,
    private val maxSessionClusters: Int = 8,
) {
    private class VoiceProfile(
        val name: String,
        val embedding: FloatArray,
        var count: Int = 1,
    )

    private val enrolledProfiles = ArrayList<VoiceProfile>()
    private val sessionClusters = ArrayList<VoiceProfile>()
    private val effectiveMaxSessionClusters = maxSessionClusters.coerceAtLeast(1)
    private var nextClusterId: Int = 1

    /** Last voiceprint enrollment rejection reason, for UI/log diagnostics. */
    @Volatile
    var lastEnrollmentRejectionReason: String = ""
        private set

    private fun nextClusterName(): String {
        while (true) {
            val candidate = "Speaker_${nextClusterId++}"
            if (sessionClusters.none { it.name.equals(candidate, ignoreCase = true) }) return candidate
        }
    }

    @Synchronized
    fun clearSessionClusters() {
        sessionClusters.clear()
    }

    @Synchronized
    fun enrollProfile(name: String, rawSamplesPathA: ShortArray, sampleRate: Int = 16_000): Boolean {
        return enrollProfile(name, rawSamplesPathA, sampleRate, vadPeakProb = 1.0f)
    }

    /**
     * Enrolls a voiceprint only if it passes the quality gate:
     * - vadPeakProb >= 0.60f (clear speech activity)
     * - durationSeconds >= 1.0 (enough audio to characterize the voice)
     * - raw RMS > -45.0 dBFS (not buried in noise)
     *
     * Returns false and sets [lastEnrollmentRejectionReason] on any gate failure.
     */
    @Synchronized
    fun enrollProfile(
        name: String,
        rawSamplesPathA: ShortArray,
        sampleRate: Int = 16_000,
        vadPeakProb: Float = 1.0f,
    ): Boolean {
        val cleanName = sanitizeSpeakerName(name)
        if (cleanName.isEmpty()) {
            lastEnrollmentRejectionReason = "Empty speaker name"
            return false
        }

        val durationSec = rawSamplesPathA.size.toDouble() / sampleRate.toDouble()
        if (durationSec < 1.0) {
            lastEnrollmentRejectionReason = "Duration ${String.format(Locale.US, "%.2f", durationSec)}s < 1.0s"
            return false
        }

        val rmsDb = AudioDsp.computeRmsDb(rawSamplesPathA)
        if (rmsDb <= -45.0f) {
            lastEnrollmentRejectionReason = "RMS ${String.format(Locale.US, "%.1f", rmsDb)} dBFS <= -45.0 dBFS"
            return false
        }

        if (vadPeakProb < 0.60f) {
            lastEnrollmentRejectionReason = "VAD peak prob ${String.format(Locale.US, "%.2f", vadPeakProb)} < 0.60"
            return false
        }

        val emb = extractEmbedding(rawSamplesPathA, sampleRate) ?: return false
        return enrollProfileEmbedding(cleanName, emb)
    }

    @Synchronized
    fun enrollProfileEmbedding(name: String, embedding: FloatArray): Boolean {
        val cleanName = sanitizeSpeakerName(name)
        if (cleanName.isEmpty() || embedding.size != EMBEDDING_DIM) return false
        val normalized = embedding.copyOf()
        if (!l2NormalizeInPlace(normalized)) return false
        enrolledProfiles.removeAll { it.name.equals(cleanName, ignoreCase = true) }
        enrolledProfiles.add(VoiceProfile(cleanName, normalized))
        return true
    }

    /**
     * Promotes a session speaker cluster (e.g. `Speaker_1`) into a named, enrolled voiceprint
     * so future utterances automatically match [newName].
     */
    @Synchronized
    fun promoteSessionCluster(clusterId: String, newName: String): Boolean {
        val cleanName = sanitizeSpeakerName(newName)
        if (cleanName.isEmpty()) return false
        val cluster = sessionClusters.firstOrNull { it.name.equals(clusterId.trim(), ignoreCase = true) }
            ?: return false
        val emb = cluster.embedding.copyOf()
        if (!l2NormalizeInPlace(emb)) return false
        enrolledProfiles.removeAll { it.name.equals(cleanName, ignoreCase = true) }
        enrolledProfiles.add(VoiceProfile(cleanName, emb, count = cluster.count))
        sessionClusters.remove(cluster)
        return true
    }

    @Synchronized
    fun renameEnrolledProfile(oldName: String, newName: String): Boolean {
        val cleanNew = sanitizeSpeakerName(newName)
        if (cleanNew.isEmpty()) return false
        val idx = enrolledProfiles.indexOfFirst { it.name.equals(oldName.trim(), ignoreCase = true) }
        if (idx < 0) return false
        val existing = enrolledProfiles[idx]
        enrolledProfiles.removeAt(idx)
        enrolledProfiles.removeAll { it.name.equals(cleanNew, ignoreCase = true) }
        enrolledProfiles.add(idx.coerceAtMost(enrolledProfiles.size), VoiceProfile(cleanNew, existing.embedding, existing.count))
        return true
    }

    @Synchronized
    fun removeEnrolledProfile(name: String): Boolean =
        enrolledProfiles.removeAll { it.name.equals(name.trim(), ignoreCase = true) }

    @Synchronized
    fun enrolledNames(): List<String> = enrolledProfiles.map { it.name }

    @Synchronized
    fun sessionClusterNames(): List<String> = sessionClusters.map { it.name }

    @Synchronized
    fun getEnrolledProfiles(): List<SpeakerProfileSnapshot> =
        enrolledProfiles.map { SpeakerProfileSnapshot(it.name, it.embedding.copyOf(), isEnrolled = true, sampleCount = it.count) }

    @Synchronized
    fun getSessionClusters(): List<SpeakerProfileSnapshot> =
        sessionClusters.map { SpeakerProfileSnapshot(it.name, it.embedding.copyOf(), isEnrolled = false, sampleCount = it.count) }

    /**
     * Deterministic text serialization (`name|v0,v1,...,v19` per line) for persistent voiceprint storage.
     */
    @Synchronized
    fun serializeEnrolledProfiles(): String =
        enrolledProfiles.joinToString("\n") { profile ->
            val vec = profile.embedding.joinToString(",") { v -> v.toString() }
            "${profile.name}|$vec"
        }

    /**
     * Loads persisted voiceprints from [serializeEnrolledProfiles] output, returning count loaded.
     */
    @Synchronized
    fun loadEnrolledProfiles(serialized: String): Int {
        if (serialized.isBlank()) return 0
        var loaded = 0
        for (line in serialized.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val sep = trimmed.indexOf('|')
            if (sep <= 0 || sep >= trimmed.lastIndex) continue
            val name = sanitizeSpeakerName(trimmed.substring(0, sep))
            if (name.isEmpty()) continue
            val parts = trimmed.substring(sep + 1).split(',')
            if (parts.size != EMBEDDING_DIM) continue
            val vec = FloatArray(EMBEDDING_DIM)
            var valid = true
            for (i in 0 until EMBEDDING_DIM) {
                val parsed = parts[i].trim().toFloatOrNull()
                if (parsed == null || !parsed.isFinite()) {
                    valid = false
                    break
                }
                vec[i] = parsed
            }
            if (valid && enrollProfileEmbedding(name, vec)) {
                loaded++
            }
        }
        return loaded
    }

    private fun sanitizeSpeakerName(raw: String): String =
        raw.trim()
            .replace("|", " ")
            .replace("\n", " ")
            .replace("\r", " ")
            .replace(Regex("\\s+"), " ")
            .take(32)
            .trim()

    @Synchronized
    fun identify(rawSamplesPathA: ShortArray, sampleRate: Int = 16_000): SpeakerMatchResult =
        identifyWithSafeAdaptation(
            rawSamplesPathA = rawSamplesPathA,
            sampleRate = sampleRate,
            allowEnrolledAdaptation = false,
        ).first

    /**
     * Identifies the speaker and optionally refines an **enrolled** speaker's 20-D voiceprint
     * centroid slowly (`alpha = 0.08f`, re-L2-normalized) ONLY when all safety gates pass:
     * - [sourceType] == [AudioSourceType.LIVE_PERSON]
     * - cosine similarity >= `0.82f`
     * - [sourceConfidence] >= `0.80f`
     * - [vadPeakProb] >= `0.65f`
     *
     * Returns `Pair(SpeakerMatchResult, centroidAdapted: Boolean)` so callers can persist updated
     * voiceprints cleanly across rooms.
     */
    @Synchronized
    fun identifyWithSafeAdaptation(
        rawSamplesPathA: ShortArray,
        sampleRate: Int = 16_000,
        sourceType: AudioSourceType = AudioSourceType.LIVE_PERSON,
        sourceConfidence: Float = 0f,
        vadPeakProb: Float = 0f,
        allowEnrolledAdaptation: Boolean = true,
        adaptationAlpha: Float = SAFE_ADAPTATION_ALPHA,
    ): Pair<SpeakerMatchResult, Boolean> {
        val emb = extractEmbedding(rawSamplesPathA, sampleRate)
            ?: return SpeakerMatchResult("UNKNOWN", 0f, isEnrolledProfile = false) to false

        // 1. Check enrolled known voices first (threshold >= 0.75)
        var bestEnrolled: VoiceProfile? = null
        var bestEnrolledSim = -1f
        for (profile in enrolledProfiles) {
            val sim = cosineSimilarity(emb, profile.embedding)
            if (sim > bestEnrolledSim) {
                bestEnrolledSim = sim
                bestEnrolled = profile
            }
        }
        if (bestEnrolled != null && bestEnrolledSim >= similarityThreshold) {
            var adapted = false
            if (allowEnrolledAdaptation &&
                sourceType == AudioSourceType.LIVE_PERSON &&
                bestEnrolledSim >= SAFE_ADAPTATION_MIN_SIMILARITY &&
                sourceConfidence >= SAFE_ADAPTATION_MIN_SOURCE_CONF &&
                vadPeakProb >= SAFE_ADAPTATION_MIN_VAD_PROB
            ) {
                val alpha = adaptationAlpha.coerceIn(0.01f, 0.25f)
                for (i in bestEnrolled.embedding.indices) {
                    bestEnrolled.embedding[i] =
                        bestEnrolled.embedding[i] * (1f - alpha) + emb[i] * alpha
                }
                l2NormalizeInPlace(bestEnrolled.embedding)
                bestEnrolled.count++
                adapted = true
            }
            return SpeakerMatchResult(
                speakerId = bestEnrolled.name,
                similarity = bestEnrolledSim,
                isEnrolledProfile = true,
            ) to adapted
        }

        // 2. Match against session clusters (`Speaker_1`, `Speaker_2`, ...)
        var bestCluster: VoiceProfile? = null
        var bestClusterSim = -1f
        for (cluster in sessionClusters) {
            val sim = cosineSimilarity(emb, cluster.embedding)
            if (sim > bestClusterSim) {
                bestClusterSim = sim
                bestCluster = cluster
            }
        }
        if (bestCluster != null && bestClusterSim >= similarityThreshold) {
            // Update running L2-normalized centroid slowly so cluster stays locked to the speaker
            val alpha = 1f / (bestCluster.count + 1f).coerceAtMost(8f)
            for (i in bestCluster.embedding.indices) {
                bestCluster.embedding[i] = bestCluster.embedding[i] * (1f - alpha) + emb[i] * alpha
            }
            l2NormalizeInPlace(bestCluster.embedding)
            bestCluster.count++
            return SpeakerMatchResult(
                speakerId = bestCluster.name,
                similarity = bestClusterSim,
                isEnrolledProfile = false,
            ) to false
        }

        // 3. Create new session speaker cluster (or fall back to closest if cap reached)
        if (sessionClusters.size < effectiveMaxSessionClusters) {
            val nextId = nextClusterName()
            sessionClusters.add(VoiceProfile(nextId, emb.copyOf()))
            return SpeakerMatchResult(
                speakerId = nextId,
                similarity = 1.0f,
                isEnrolledProfile = false,
            ) to false
        }
        val fallback = bestCluster ?: sessionClusters.firstOrNull()
            ?: run {
                // Defensive: cap>=1 guarantees a cluster exists here, but never crash on empty.
                val nextId = nextClusterName()
                sessionClusters.add(VoiceProfile(nextId, emb.copyOf()))
                return SpeakerMatchResult(
                    speakerId = nextId,
                    similarity = 1.0f,
                    isEnrolledProfile = false,
                ) to false
            }
        return SpeakerMatchResult(
            speakerId = fallback.name,
            similarity = bestClusterSim.coerceIn(0f, 1f),
            isEnrolledProfile = false,
        ) to false
    }

    /**
     * Extracts a 20-D L2-normalized speaker voiceprint from raw Path A PCM16 audio.
     */
    fun extractEmbedding(rawSamples: ShortArray, sampleRate: Int = 16_000): FloatArray? {
        if (sampleRate <= 0 || rawSamples.isEmpty() || AudioDsp.computeRmsDb(rawSamples) <= -45f) return null
        if (rawSamples.size < 512) return null

        val fftSize = 512
        val psd = SignalFft.computeWelchPsd(rawSamples, fftSize = fftSize, hopSize = 256)
        val half = fftSize / 2
        val binHz = sampleRate.toFloat() / fftSize.toFloat()

        // 16 triangular Mel filterbanks spanning 85 Hz – 4000 Hz (excluding 4.2–8 kHz
        // outdoor cricket chirps so nighttime insect noise cannot corrupt voiceprints)
        val numFilters = 16
        val melLow = hzToMel(85.0)
        val melHigh = hzToMel(minOf(4_000.0, sampleRate / 2.0 - 100.0))
        val melPoints = DoubleArray(numFilters + 2) { i ->
            melLow + (melHigh - melLow) * i / (numFilters + 1).toDouble()
        }
        val binPoints = IntArray(numFilters + 2) { i ->
            (melToHz(melPoints[i]) / binHz).roundToInt().coerceIn(1, half - 1)
        }

        val logMel = DoubleArray(numFilters)
        for (m in 0 until numFilters) {
            val left = binPoints[m]
            val center = maxOf(left + 1, binPoints[m + 1])
            val right = maxOf(center + 1, binPoints[m + 2]).coerceAtMost(half - 1)
            var energy = 0.0
            for (k in left..right) {
                val weight = when {
                    k < center -> (k - left).toDouble() / maxOf(1, center - left)
                    k > center -> (right - k).toDouble() / maxOf(1, right - center)
                    else -> 1.0
                }
                energy += psd[k] * weight
            }
            logMel[m] = ln(maxOf(energy, 1e-12))
        }

        // DCT-II -> 14 MFCCs (c1..c14; omit c0 loudness so voiceprint is volume-invariant)
        val emb = FloatArray(20)
        for (c in 1..14) {
            var sum = 0.0
            for (m in 0 until numFilters) {
                sum += logMel[m] * cos(PI * c * (m + 0.5) / numFilters)
            }
            emb[c - 1] = sum.toFloat()
        }

        // Pitch F0 estimate via normalized autocorrelation in 80 Hz .. 360 Hz
        val f0Hz = estimatePitchHz(rawSamples, sampleRate)
        emb[14] = ((f0Hz - 180f) / 90f).coerceIn(-2f, 2f) * 2.5f

        // Spectral centroid, spread, and formant band energy ratios restricted to 85–4000 Hz
        // speech band (volume-invariant and immune to >4 kHz cricket chirping)
        var totalPow = 0.0
        var weightedFreq = 0.0
        var bandLow = 0.0
        var bandF1 = 0.0
        var bandF2 = 0.0
        var bandF3 = 0.0
        for (k in 1 until half) {
            val hz = k * binHz
            if (hz < 85f || hz > 4_000f) continue
            val p = psd[k]
            totalPow += p
            weightedFreq += hz * p
            when {
                hz < 300f -> bandLow += p
                hz < 1000f -> bandF1 += p
                hz < 2500f -> bandF2 += p
                else -> bandF3 += p
            }
        }
        val safeTotal = maxOf(totalPow, 1e-12)
        val centroidHz = (weightedFreq / safeTotal).toFloat()
        emb[15] = ((centroidHz - 1400f) / 1000f).coerceIn(-2f, 2f) * 1.8f
        emb[16] = (bandLow / safeTotal).toFloat() * 3.0f
        emb[17] = (bandF1 / safeTotal).toFloat() * 3.0f
        emb[18] = (bandF2 / safeTotal).toFloat() * 3.0f
        emb[19] = (bandF3 / safeTotal).toFloat() * 3.0f

        if (!l2NormalizeInPlace(emb)) return null
        return emb
    }

    private fun estimatePitchHz(samples: ShortArray, sampleRate: Int): Float {
        val windowLen = minOf(samples.size, 2048)
        val startOffset = maxOf(0, (samples.size - windowLen) / 2)
        val minLag = (sampleRate / 360).coerceAtLeast(20)
        val maxLag = (sampleRate / 80).coerceAtMost(windowLen / 2 - 1)
        if (maxLag <= minLag) return 160f

        // Low-pass the pitch window at 1000 Hz so >4 kHz crickets do not inflate
        // zeroLagEnergy or obscure fundamental voice periodicity (80–360 Hz).
        val lp1 = AudioDsp.BiquadLowPass(sampleRate = sampleRate, cutoffHz = 1_000.0)
        val lp2 = AudioDsp.BiquadLowPass(sampleRate = sampleRate, cutoffHz = 1_000.0)
        val filtered = DoubleArray(windowLen)
        var zeroLagEnergy = 0.0
        for (i in 0 until windowLen) {
            val s = lp2.process(lp1.process(samples[startOffset + i] / 32768.0))
            filtered[i] = s
            zeroLagEnergy += s * s
        }
        if (zeroLagEnergy < 1e-6) return 160f

        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            val limit = windowLen - lag
            var i = 0
            while (i < limit) {
                corr += filtered[i] * filtered[i + lag]
                i += 2
            }
            val normCorr = (corr * 2.0) / zeroLagEnergy
            if (normCorr > bestCorr) {
                bestCorr = normCorr
                bestLag = lag
            }
        }
        return if (bestCorr > 0.25) sampleRate.toFloat() / bestLag.toFloat() else 160f
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (Math.pow(10.0, mel / 2595.0) - 1.0)

    companion object {
        const val EMBEDDING_DIM = 20
        const val DEFAULT_SIMILARITY_THRESHOLD = 0.75f
        const val SAFE_ADAPTATION_ALPHA = 0.08f
        const val SAFE_ADAPTATION_MIN_SIMILARITY = 0.82f
        const val SAFE_ADAPTATION_MIN_SOURCE_CONF = 0.80f
        const val SAFE_ADAPTATION_MIN_VAD_PROB = 0.65f

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size || a.isEmpty()) return 0f
            var dot = 0.0
            var na = 0.0
            var nb = 0.0
            for (i in a.indices) {
                dot += a[i].toDouble() * b[i].toDouble()
                na += a[i].toDouble() * a[i].toDouble()
                nb += b[i].toDouble() * b[i].toDouble()
            }
            val denom = sqrt(na * nb)
            return if (denom > 1e-12) (dot / denom).toFloat().coerceIn(-1f, 1f) else 0f
        }

        private fun l2NormalizeInPlace(v: FloatArray): Boolean {
            var sumSq = 0.0
            for (x in v) sumSq += x.toDouble() * x.toDouble()
            val norm = sqrt(sumSq)
            if (!norm.isFinite() || norm < 1e-9) return false
            for (i in v.indices) v[i] = (v[i] / norm).toFloat()
            return true
        }
    }
}
