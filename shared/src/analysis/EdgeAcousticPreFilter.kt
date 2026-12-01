package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.MonitorProtocol
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Lightweight local non-speech acoustic event classes detected on raw 16 kHz PCM
 * before cloud ASR is involved (works offline during transient network drops).
 */
enum class AcousticEventKind(val label: String, val urgent: Boolean) {
    KNOCK("Door Knock / Tap", true),
    FOOTSTEPS("Footsteps", false),
    ALARM("Alarm / Siren", true),
    GLASS_IMPACT("Glass / Sharp Impact", true),
}

/**
 * Local acoustic event detected on-device by [EdgeAcousticPreFilter].
 */
data class EdgeAcousticEvent(
    val kind: AcousticEventKind,
    val confidence: Float,
    val peakDb: Float,
    val timestampMs: Long,
    val summary: String,
)

/**
 * Result of offline urgent wakeword / keyword pre-filtering.
 */
data class EdgeKeywordMatch(
    val keyword: String,
    val isBuiltInEmergency: Boolean,
    val matchedSnippet: String,
)

/**
 * Complete pre-roll + event + post-roll PCM audio clip emitted by [PrePostAudioRingBuffer]
 * when a local acoustic trigger or urgent event fires.
 */
data class CapturedEventClip(
    val event: EdgeAcousticEvent,
    val pcmSamples: ShortArray,
    val sampleRate: Int,
    val preRollMs: Int,
    val postRollMs: Int,
) {
    override fun equals(other: Any?): Boolean {
        return this === other || (other is CapturedEventClip) &&
                event == other.event &&
                sampleRate == other.sampleRate &&
                preRollMs == other.preRollMs &&
                postRollMs == other.postRollMs &&
                pcmSamples.contentEquals(other.pcmSamples)
    }

    override fun hashCode(): Int {
        var result = event.hashCode()
        result = 31 * result + pcmSamples.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + preRollMs
        result = 31 * result + postRollMs
        return result
    }
}

/**
 * Fixed-capacity circular PCM16 ring buffer capturing rolling pre-event context and
 * automatically recording a configurable post-event window whenever an event triggers.
 *
 * Allocation profile: zero allocations per audio frame in steady state; allocates a single
 * output [ShortArray] only when a post-roll capture completes or a snapshot is requested.
 */
class PrePostAudioRingBuffer(
    private val sampleRate: Int = MonitorProtocol.AUDIO_SAMPLE_RATE,
    private val preRollSeconds: Int = 4,
    private val postRollSeconds: Int = 4,
) {
    private val preCapacity: Int = (sampleRate * preRollSeconds.coerceIn(1, 15)).coerceAtLeast(sampleRate)
    private val postCapacity: Int = (sampleRate * postRollSeconds.coerceIn(1, 15)).coerceAtLeast(sampleRate)
    private val ring = ShortArray(preCapacity)
    private var writePos = 0
    private var filled = 0

    // Active post-roll capture state (single active clip to bound RAM on Galaxy A56).
    private var activeEvent: EdgeAcousticEvent? = null
    private var capturedPre: ShortArray? = null
    private var postBuffer: ShortArray? = null
    private var postWritten: Int = 0

    val bufferedSamples: Int
        @Synchronized get() = filled

    val isCapturingPostRoll: Boolean
        @Synchronized get() = activeEvent != null

    @Synchronized
    fun clear() {
        writePos = 0
        filled = 0
        activeEvent = null
        capturedPre = null
        postBuffer = null
        postWritten = 0
    }

    /**
     * Appends a chunk of PCM samples. If a trigger is currently recording post-roll audio,
     * returns the completed [CapturedEventClip] as soon as the post-roll window fills.
     */
    @Synchronized
    fun push(samples: ShortArray, count: Int = samples.size): CapturedEventClip? {
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return null

        // 1. Write into circular pre-roll ring buffer.
        if (n >= preCapacity) {
            val start = n - preCapacity
            samples.copyInto(ring, destinationOffset = 0, startIndex = start, endIndex = n)
            writePos = 0
            filled = preCapacity
        } else {
            val firstPart = (preCapacity - writePos).coerceAtMost(n)
            samples.copyInto(ring, destinationOffset = writePos, startIndex = 0, endIndex = firstPart)
            val remaining = n - firstPart
            if (remaining > 0) {
                samples.copyInto(ring, destinationOffset = 0, startIndex = firstPart, endIndex = n)
            }
            writePos = (writePos + n) % preCapacity
            filled = (filled + n).coerceAtMost(preCapacity)
        }

        // 2. If collecting post-roll for an active trigger, fill post buffer.
        val pendingEvent = activeEvent ?: return null
        val dest = postBuffer ?: return null
        val toCopy = (postCapacity - postWritten).coerceAtMost(n)
        if (toCopy > 0) {
            samples.copyInto(dest, destinationOffset = postWritten, startIndex = 0, endIndex = toCopy)
            postWritten += toCopy
        }
        if (postWritten >= postCapacity) {
            val pre = capturedPre ?: ShortArray(0)
            val combined = ShortArray(pre.size + postWritten)
            pre.copyInto(combined, destinationOffset = 0)
            dest.copyInto(combined, destinationOffset = pre.size, startIndex = 0, endIndex = postWritten)

            val preMs = ((pre.size.toLong() * 1000L) / sampleRate).toInt()
            val postMs = ((postWritten.toLong() * 1000L) / sampleRate).toInt()
            activeEvent = null
            capturedPre = null
            postBuffer = null
            postWritten = 0
            return CapturedEventClip(
                event = pendingEvent,
                pcmSamples = combined,
                sampleRate = sampleRate,
                preRollMs = preMs,
                postRollMs = postMs,
            )
        }
        return null
    }

    /**
     * Freezes the current rolling pre-event buffer and begins capturing [postRollSeconds]
     * of subsequent audio. If a capture is already active, returns `false` unless [forceRestart].
     */
    @Synchronized
    fun beginCapture(event: EdgeAcousticEvent, forceRestart: Boolean = false): Boolean {
        if (activeEvent != null && !forceRestart) return false
        activeEvent = event
        capturedPre = snapshotPreRollInternal()
        postBuffer = ShortArray(postCapacity)
        postWritten = 0
        return true
    }

    /**
     * Immediately flushes any in-progress post-roll capture (e.g., on stream stop or disconnect).
     */
    @Synchronized
    fun flushActiveCapture(): CapturedEventClip? {
        val pendingEvent = activeEvent ?: return null
        val pre = capturedPre ?: ShortArray(0)
        val post = postBuffer ?: ShortArray(0)
        val combined = ShortArray(pre.size + postWritten)
        pre.copyInto(combined, destinationOffset = 0)
        if (postWritten > 0) {
            post.copyInto(combined, destinationOffset = pre.size, startIndex = 0, endIndex = postWritten)
        }
        val preMs = ((pre.size.toLong() * 1000L) / sampleRate).toInt()
        val postMs = ((postWritten.toLong() * 1000L) / sampleRate).toInt()
        activeEvent = null
        capturedPre = null
        postBuffer = null
        postWritten = 0
        return CapturedEventClip(
            event = pendingEvent,
            pcmSamples = combined,
            sampleRate = sampleRate,
            preRollMs = preMs,
            postRollMs = postMs,
        )
    }

    @Synchronized
    fun snapshotPreRoll(): ShortArray = snapshotPreRollInternal()

    private fun snapshotPreRollInternal(): ShortArray {
        if (filled == 0) return ShortArray(0)
        val out = ShortArray(filled)
        if (filled < preCapacity) {
            ring.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = filled)
        } else {
            val tail = preCapacity - writePos
            ring.copyInto(out, destinationOffset = 0, startIndex = writePos, endIndex = preCapacity)
            if (writePos > 0) {
                ring.copyInto(out, destinationOffset = tail, startIndex = 0, endIndex = writePos)
            }
        }
        return out
    }
}

/**
 * Pure-Kotlin, low-overhead offline edge acoustic event pre-filter and bilingual
 * emergency wakeword/keyword matcher.
 *
 * Uses lightweight Goertzel frequency probes + crest-factor / envelope tracking on
 * 16 kHz PCM frames (no external DSP or ML dependencies) so it can run continuously
 * on both Galaxy A56 (`AudioStreamer`) and Galaxy S22 Ultra (`ViewerClient`) even when
 * cloud transcription or WAN connectivity is unavailable.
 */
class EdgeAcousticPreFilter(
    private val sampleRate: Int = MonitorProtocol.AUDIO_SAMPLE_RATE,
    private val cooldownMs: Long = 12_000L,
) {
    // Rolling adaptive noise floor in dBFS so quiet rooms and noisy rooms both calibrate cleanly.
    private var noiseFloorDb: Float = -55f
    private var alarmStreakMs: Long = 0L
    private var lastFrameMs: Long = 0L

    // Recent impulse timestamps for rhythmic cadence confirmation (knocks & footsteps).
    private val recentKnockTimesMs = ArrayDeque<Long>(8)
    private val recentFootstepTimesMs = ArrayDeque<Long>(8)
    private val lastEmitMsByKind = HashMap<AcousticEventKind, Long>()

    // Precomputed Goertzel probe coefficients (2 * cos(2*pi*f/fs)) across key acoustic bands.
    private val lowFootstepCoeffs = doubleArrayOf(
        goertzelCoeff(95.0, sampleRate),
        goertzelCoeff(165.0, sampleRate),
        goertzelCoeff(260.0, sampleRate),
    )
    private val midKnockCoeffs = doubleArrayOf(
        goertzelCoeff(520.0, sampleRate),
        goertzelCoeff(980.0, sampleRate),
        goertzelCoeff(1650.0, sampleRate),
    )
    private val alarmToneCoeffs = doubleArrayOf(
        goertzelCoeff(1950.0, sampleRate),
        goertzelCoeff(2600.0, sampleRate),
        goertzelCoeff(3100.0, sampleRate),
        goertzelCoeff(3800.0, sampleRate),
    )
    private val highGlassCoeffs = doubleArrayOf(
        goertzelCoeff(4200.0, sampleRate),
        goertzelCoeff(5400.0, sampleRate),
        goertzelCoeff(6600.0, sampleRate),
    )

    @Synchronized
    fun reset() {
        noiseFloorDb = -55f
        alarmStreakMs = 0L
        lastFrameMs = 0L
        recentKnockTimesMs.clear()
        recentFootstepTimesMs.clear()
        lastEmitMsByKind.clear()
    }

    /**
     * Analyzes a raw PCM16 chunk (typically 20–100 ms at 16 kHz) and returns a detected
     * [EdgeAcousticEvent] if a high-confidence non-speech event occurs.
     */
    @Synchronized
    fun processFrame(
        samples: ShortArray,
        count: Int = samples.size,
        timestampMs: Long,
    ): EdgeAcousticEvent? {
        val n = count.coerceIn(0, samples.size)
        if (n < 160) return null

        val frameDurationMs = ((n.toLong() * 1000L) / sampleRate).coerceAtLeast(10L)
        if (lastFrameMs > 0L && timestampMs - lastFrameMs > 2_000L) {
            alarmStreakMs = 0L
        }
        lastFrameMs = timestampMs

        // Compute RMS, peak, crest factor, and mean-square energy in one fast pass.
        var sumSq = 0.0
        var peakAbs = 0
        for (i in 0 until n) {
            val s = samples[i].toInt()
            val a = abs(s)
            if (a > peakAbs) peakAbs = a
            sumSq += s.toDouble() * s.toDouble()
        }
        val rmsNorm = sqrt(sumSq / n) / 32768.0
        val peakNorm = peakAbs / 32768.0
        val rmsDb = if (rmsNorm <= 1e-6) AudioDsp.SILENCE_DB else (20.0 * log10(rmsNorm)).toFloat().coerceAtLeast(AudioDsp.SILENCE_DB)
        val peakDb = if (peakNorm <= 1e-6) AudioDsp.SILENCE_DB else (20.0 * log10(peakNorm)).toFloat().coerceAtLeast(AudioDsp.SILENCE_DB)
        val crestFactor = if (rmsNorm > 1e-6) (peakNorm / rmsNorm).toFloat() else 1f

        // Adapt ambient floor slowly on quiet/steady frames.
        if (rmsDb < noiseFloorDb + 6f) {
            noiseFloorDb = noiseFloorDb * 0.96f + rmsDb * 0.04f
        } else {
            noiseFloorDb = noiseFloorDb * 0.995f + rmsDb * 0.005f
        }
        noiseFloorDb = noiseFloorDb.coerceIn(-75f, -32f)

        val snrDb = rmsDb - noiseFloorDb
        val peakSnrDb = peakDb - noiseFloorDb
        if (rmsDb < -52f && peakDb < -34f) {
            alarmStreakMs = (alarmStreakMs - frameDurationMs).coerceAtLeast(0L)
            return null
        }

        // Probe spectral band energies via Goertzel (O(N * 13), ~0.15ms per 40ms frame on A56).
        val lowEnergy = maxGoertzelEnergy(samples, n, lowFootstepCoeffs)
        val midEnergy = maxGoertzelEnergy(samples, n, midKnockCoeffs)
        val alarmMax = maxGoertzelEnergy(samples, n, alarmToneCoeffs)
        val alarmSum = sumGoertzelEnergy(samples, n, alarmToneCoeffs)
        val highEnergy = maxGoertzelEnergy(samples, n, highGlassCoeffs)
        val totalProbe = (lowEnergy + midEnergy + alarmMax + highEnergy).coerceAtLeast(1e-12)

        val lowRatio = (lowEnergy / totalProbe).toFloat()
        val midRatio = (midEnergy / totalProbe).toFloat()
        val alarmRatio = (alarmMax / totalProbe).toFloat()
        val highRatio = (highEnergy / totalProbe).toFloat()
        val alarmTonality = if (alarmSum > 1e-12) (alarmMax / alarmSum).toFloat() else 0f

        // 1. ALARM / SIREN: sustained narrowband tonal peak in 1.9–4.0 kHz.
        val isAlarmFrame = rmsDb >= -34f &&
            snrDb >= 10f &&
            alarmRatio >= 0.55f &&
            alarmTonality >= 0.62f &&
            crestFactor <= 3.2f
        if (isAlarmFrame) {
            alarmStreakMs += frameDurationMs
            if (alarmStreakMs >= 320L) {
                alarmStreakMs = 0L
                val conf = (0.72f + (alarmRatio - 0.55f) * 0.5f).coerceIn(0.70f, 0.98f)
                return emitIfOffCooldown(
                    kind = AcousticEventKind.ALARM,
                    confidence = conf,
                    peakDb = peakDb,
                    timestampMs = timestampMs,
                    summary = "Sustained tonal alarm/siren (${peakDb.toInt()} dBFS)",
                )
            }
        } else {
            alarmStreakMs = (alarmStreakMs - frameDurationMs).coerceAtLeast(0L)
        }

        // 2. GLASS / SHARP IMPACT: sharp high-crest broadband transient rich in 4–7 kHz.
        if (peakDb >= -14f && peakSnrDb >= 20f && crestFactor >= 4.0f && highRatio >= 0.34f) {
            val conf = (0.68f + (highRatio - 0.34f) * 0.6f + ((crestFactor - 4.0f) * 0.04f)).coerceIn(0.68f, 0.96f)
            return emitIfOffCooldown(
                kind = AcousticEventKind.GLASS_IMPACT,
                confidence = conf,
                peakDb = peakDb,
                timestampMs = timestampMs,
                summary = "Sharp high-frequency impact/glass transient (${peakDb.toInt()} dBFS)",
            )
        }

        // 3. KNOCK / TAP: percussive mid-band impulse (often double/triple cadence).
        if (peakDb >= -20f && peakSnrDb >= 16f && crestFactor >= 3.2f && midRatio >= 0.38f && highRatio < 0.38f) {
            pruneOld(recentKnockTimesMs, timestampMs, windowMs = 1_800L)
            val lastKnock = recentKnockTimesMs.lastOrNull()
            if (lastKnock == null || timestampMs - lastKnock >= 120L) {
                recentKnockTimesMs.addLast(timestampMs)
            }
            val knockCount = recentKnockTimesMs.size
            if (knockCount >= 2 || (crestFactor >= 4.6f && peakDb >= -12f)) {
                val conf = (0.62f + knockCount * 0.11f).coerceIn(0.65f, 0.95f)
                recentKnockTimesMs.clear()
                return emitIfOffCooldown(
                    kind = AcousticEventKind.KNOCK,
                    confidence = conf,
                    peakDb = peakDb,
                    timestampMs = timestampMs,
                    summary = if (knockCount >= 2) {
                        "Rhythmic door knock ($knockCount taps, ${peakDb.toInt()} dBFS)"
                    } else {
                        "Percussive knock/tap (${peakDb.toInt()} dBFS)"
                    },
                )
            }
        }

        // 4. FOOTSTEPS: periodic low-frequency thuds (80–300 Hz) spaced 260–1100 ms apart.
        if (peakDb >= -28f && peakSnrDb >= 11f && crestFactor >= 2.4f && lowRatio >= 0.50f) {
            pruneOld(recentFootstepTimesMs, timestampMs, windowMs = 2_600L)
            val lastStep = recentFootstepTimesMs.lastOrNull()
            if (lastStep == null || (timestampMs - lastStep) in 260L..1_100L) {
                recentFootstepTimesMs.addLast(timestampMs)
            } else if (timestampMs - lastStep > 1_100L) {
                recentFootstepTimesMs.clear()
                recentFootstepTimesMs.addLast(timestampMs)
            }
            if (recentFootstepTimesMs.size >= 3) {
                val steps = recentFootstepTimesMs.size
                recentFootstepTimesMs.clear()
                val conf = (0.64f + steps * 0.07f).coerceIn(0.65f, 0.92f)
                return emitIfOffCooldown(
                    kind = AcousticEventKind.FOOTSTEPS,
                    confidence = conf,
                    peakDb = peakDb,
                    timestampMs = timestampMs,
                    summary = "Rhythmic footsteps detected ($steps steps, ${peakDb.toInt()} dBFS)",
                )
            }
        }

        return null
    }

    private fun emitIfOffCooldown(
        kind: AcousticEventKind,
        confidence: Float,
        peakDb: Float,
        timestampMs: Long,
        summary: String,
    ): EdgeAcousticEvent? {
        val last = lastEmitMsByKind[kind] ?: Long.MIN_VALUE / 2
        if (timestampMs - last < cooldownMs) return null
        lastEmitMsByKind[kind] = timestampMs
        return EdgeAcousticEvent(
            kind = kind,
            confidence = confidence,
            peakDb = peakDb,
            timestampMs = timestampMs,
            summary = summary,
        )
    }

    private fun pruneOld(queue: ArrayDeque<Long>, nowMs: Long, windowMs: Long) {
        while (queue.isNotEmpty() && nowMs - queue.first() > windowMs) {
            queue.removeFirst()
        }
    }

    companion object {
        /**
         * Built-in offline emergency bilingual (English + Bengali) wakewords/phrases checked
         * locally before cloud post-processing or when WAN is degraded.
         */
        val DEFAULT_URGENT_KEYWORDS: List<String> = listOf(
            "help",
            "fire",
            "police",
            "emergency",
            "intruder",
            "smoke",
            "call 911",
            "stop",
            "সাহায্য",
            "বাঁচাও",
            "আগুন",
            "পুলিশ",
            "জরুরি",
            "চোর",
        )

        /**
         * Fast whole-word/phrase bilingual offline keyword pre-filter.
         */
        fun matchUrgentKeywords(
            text: String,
            customKeywords: List<String> = emptyList(),
        ): List<EdgeKeywordMatch> {
            if (text.isBlank()) return emptyList()
            val normalizedText = " " + normalizeWords(text) + " "
            if (normalizedText.isBlank()) return emptyList()
            val builtInSet = DEFAULT_URGENT_KEYWORDS.map { normalizeWords(it) }.toSet()
            val combined = LinkedHashSet<String>(DEFAULT_URGENT_KEYWORDS.size + customKeywords.size)
            combined.addAll(DEFAULT_URGENT_KEYWORDS)
            combined.addAll(customKeywords)

            val hits = ArrayList<EdgeKeywordMatch>()
            val seenNorm = HashSet<String>()
            for (kw in combined) {
                val norm = normalizeWords(kw)
                if (norm.isEmpty() || !seenNorm.add(norm)) continue
                if (normalizedText.contains(" $norm ")) {
                    hits.add(
                        EdgeKeywordMatch(
                            keyword = kw.trim(),
                            isBuiltInEmergency = norm in builtInSet,
                            matchedSnippet = text.trim().take(120),
                        ),
                    )
                }
            }
            return hits
        }

        private fun normalizeWords(input: String): String {
            val sb = StringBuilder(input.length)
            var pendingSpace = false
            for (ch in input) {
                if (ch.isLetterOrDigit()) {
                    if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                    pendingSpace = false
                    sb.append(ch.lowercaseChar())
                } else {
                    pendingSpace = true
                }
            }
            return sb.toString()
        }

        private fun goertzelCoeff(freqHz: Double, sampleRate: Int): Double =
            2.0 * cos(2.0 * PI * freqHz / sampleRate.toDouble())

        private fun goertzelPower(samples: ShortArray, count: Int, coeff: Double): Double {
            var q1 = 0.0
            var q2 = 0.0
            for (i in 0 until count) {
                val x = samples[i].toDouble() / 32768.0
                val q0 = coeff * q1 - q2 + x
                q2 = q1
                q1 = q0
            }
            val power = q1 * q1 + q2 * q2 - q1 * q2 * coeff
            return (power / (count.toDouble() * count.toDouble())).coerceAtLeast(0.0)
        }

        private fun maxGoertzelEnergy(samples: ShortArray, count: Int, coeffs: DoubleArray): Double {
            var best = 0.0
            for (c in coeffs) {
                val p = goertzelPower(samples, count, c)
                if (p > best) best = p
            }
            return best
        }

        private fun sumGoertzelEnergy(samples: ShortArray, count: Int, coeffs: DoubleArray): Double {
            var sum = 0.0
            for (c in coeffs) {
                sum += goertzelPower(samples, count, c)
            }
            return sum
        }
    }
}
