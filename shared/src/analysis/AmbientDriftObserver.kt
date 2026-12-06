package com.shamim.remotemonitor.analysis

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class DriftFrequencyBand(
    val id: String,
    val label: String,
    val lowHz: Float,
    val highHz: Float,
) {
    LOW_MID("100Hz-1kHz", "100 Hz – 1 kHz", 100f, 1_000f),
    MID_HIGH("1kHz-4kHz", "1 – 4 kHz", 1_000f, 4_000f),
    HIGH("4kHz-8kHz", "4 – 8 kHz", 4_000f, 8_000f),
}

data class AmbientDriftEvent(
    val timestampUtcMs: Long,
    val timestampIso: String,
    val band: DriftFrequencyBand,
    val baselineDb: Float,
    val currentDb: Float,
    val deltaDb: Float,
    val zScore: Float,
    val acousticClass: String,
    val confidence: Float,
) {
    fun toJson(): String {
        val bDb = ((baselineDb * 10f).roundToInt() / 10f)
        val cDb = ((currentDb * 10f).roundToInt() / 10f)
        val dDb = ((deltaDb * 10f).roundToInt() / 10f)
        val z = ((zScore * 100f).roundToInt() / 100f)
        val conf = ((confidence * 100f).roundToInt() / 100f)
        return buildString {
            append('{')
            append("\"event\":\"ambient_drift\",")
            append("\"timestamp\":\"").append(jsonEscape(timestampIso)).append("\",")
            append("\"band\":\"").append(band.id).append("\",")
            append("\"baseline_db\":").append(bDb).append(',')
            append("\"current_db\":").append(cDb).append(',')
            append("\"delta_db\":").append(dDb).append(',')
            append("\"z_score\":").append(z).append(',')
            append("\"acoustic_class\":\"").append(jsonEscape(acousticClass)).append("\",")
            append("\"confidence\":").append(conf)
            append('}')
        }
    }
}

/**
 * Pure-Kotlin 3-band FFT Ambient Drift Observer operating strictly on **Path A (raw untouched PCM)**.
 *
 * Computes Welch-averaged 1-second FFT power spectral densities across three forensic bands:
 * - `100 Hz – 1 kHz` (HVAC, fans, motors, low footsteps/rumble)
 * - `1 kHz – 4 kHz` (distant speech, doors, household knocks/activity)
 * - `4 kHz – 8 kHz` (crickets/insects, bed/fabric rustling, high hiss)
 *
 * Tracks a rolling 5–15 minute baseline per band and emits an [AmbientDriftEvent] when
 * a sustained shift exceeds both `>+2.5 sigma` and `>=+3.0 dB`.
 */
class AmbientDriftObserver(
    private val sampleRate: Int = 16_000,
    baselineWindowSeconds: Int = 600,
    private val minBaselineSeconds: Int = 20,
    private val zScoreThreshold: Float = 2.5f,
    private val minDeltaDb: Float = 3.0f,
    private val alertCooldownMs: Long = 15_000L,
) {
    init {
        AudioDsp.validateSampleRate(sampleRate)
        require(minDeltaDb.isFinite() && minDeltaDb >= 0f && zScoreThreshold.isFinite() && zScoreThreshold >= 0f)
        require(alertCooldownMs >= 0)
    }
    private val windowSamples = sampleRate
    private var timelineStartUtcMs: Long? = null
    private var processedSamples = 0L
    private val baselineCapacity = baselineWindowSeconds.coerceIn(30, 900)
    // minBaselineSeconds above capacity would make isCalibrated() unreachable.
    private val effectiveMinBaselineSeconds = minBaselineSeconds.coerceIn(1, baselineCapacity)
    private val pcmAccum = ShortArray(windowSamples)
    private var accumPos = 0

    private val bandTrackers = DriftFrequencyBand.entries.associateWith {
        RollingBandStats(baselineCapacity)
    }
    private val lastAlertMsByBand = HashMap<DriftFrequencyBand, Long>()
    private var steadyCricketStreak: Int = 0
    private var lastHighBandFlatness: Float = 1f

    @Synchronized
    fun reset() {
        accumPos = 0
        timelineStartUtcMs = null
        processedSamples = 0L
        bandTrackers.values.forEach { it.clear() }
        lastAlertMsByBand.clear()
        steadyCricketStreak = 0
        lastHighBandFlatness = 1f
    }

    /**
     * Returns true when continuous high-frequency tonal cricket/insect chirping (`4–8 kHz`,
     * low spectral flatness) is active in the steady-state background — even if it started
     * before baseline calibration and therefore no longer triggers a `+3 dB` drift alert.
     */
    @Synchronized
    fun isSteadyCricketBackgroundActive(): Boolean = steadyCricketStreak >= 2

    /**
     * Returns the current steady-state ambient background class (currently
     * `"crickets_or_high_tonal_chirp"` when outdoor crickets are active, else `""`).
     */
    @Synchronized
    fun latestAmbientClass(): String =
        if (isSteadyCricketBackgroundActive()) "crickets_or_high_tonal_chirp" else ""

    /**
     * Restores a saved per-room 3-band FFT baseline immediately upon room switching so
     * anomaly detection is active right away without waiting for re-calibration.
     */
    @Synchronized
    fun seedBaseline(baselines: Map<DriftFrequencyBand, Float>) {
        reset()
        if (baselines.isEmpty()) return
        for (band in DriftFrequencyBand.entries) {
            val db = baselines[band] ?: continue
            if (!db.isFinite() || db !in -115f..0f) continue
            val tracker = bandTrackers[band] ?: continue
            repeat(effectiveMinBaselineSeconds) {
                tracker.add(db)
            }
        }
    }

    /**
     * True once every frequency band has collected or been seeded with at least
     * `minBaselineSeconds` samples.
     */
    @Synchronized
    fun isCalibrated(): Boolean =
        bandTrackers.values.all { it.size >= effectiveMinBaselineSeconds }

    /**
     * Returns the current per-band baseline mean dB only when calibrated (empty while calibrating).
     */
    @Synchronized
    fun calibratedBaselinesDb(): Map<DriftFrequencyBand, Float> =
        if (isCalibrated()) currentBaselinesDb() else emptyMap()

    /**
     * Feeds untouched Path A PCM16 samples. Returns any [AmbientDriftEvent]s triggered as
     * 1-second windows complete. [nowUtcMs] is the chunk end; the first chunk anchors
     * a sample clock until reset so batching and arrival jitter do not distort event times.
     */
    @Synchronized
    fun processRawPcm(
        rawSamples: ShortArray,
        count: Int = rawSamples.size,
        nowUtcMs: Long = System.currentTimeMillis(),
    ): List<AmbientDriftEvent> {
        val safeCount = count.coerceIn(0, rawSamples.size)
        if (safeCount == 0) return emptyList()
        if (timelineStartUtcMs == null) timelineStartUtcMs = nowUtcMs - safeCount * 1000L / sampleRate

        val events = ArrayList<AmbientDriftEvent>()
        var offset = 0
        while (offset < safeCount) {
            val space = windowSamples - accumPos
            val toCopy = minOf(space, safeCount - offset)
            rawSamples.copyInto(pcmAccum, accumPos, offset, offset + toCopy)
            accumPos += toCopy
            offset += toCopy
            processedSamples += toCopy

            if (accumPos >= windowSamples) {
                events.addAll(analyzeOneSecondWindow(
                    pcmAccum, requireNotNull(timelineStartUtcMs) + processedSamples * 1000L / sampleRate,
                ))
                accumPos = 0
            }
        }
        return events
    }

    /**
     * Returns the current per-band baseline mean dB (for telemetry/diagnostics).
     */
    @Synchronized
    fun currentBaselinesDb(): Map<DriftFrequencyBand, Float> =
        bandTrackers.mapValues { (_, stats) -> stats.mean() }

    private fun analyzeOneSecondWindow(window: ShortArray, nowUtcMs: Long): List<AmbientDriftEvent> {
        val psd = SignalFft.computeWelchPsd(window, FFT_SIZE, HOP_SIZE)
        val binHz = sampleRate.toFloat() / FFT_SIZE.toFloat()
        val halfBins = FFT_SIZE / 2

        val bandPowerDb = HashMap<DriftFrequencyBand, Float>(3)
        val bandFlatness = HashMap<DriftFrequencyBand, Float>(3)

        for (band in DriftFrequencyBand.entries) {
            val startBin = (band.lowHz / binHz).roundToInt().coerceIn(1, halfBins - 1)
            val endBin = (band.highHz / binHz).roundToInt().coerceIn(startBin, halfBins - 1)
            var sumPower = 0.0
            var logSum = 0.0
            val binCount = (endBin - startBin + 1).coerceAtLeast(1)
            for (b in startBin..endBin) {
                val p = maxOf(psd[b], 1e-12)
                sumPower += p
                logSum += ln(p)
            }
            val avgPower = sumPower / binCount
            val db = (10.0 * log10(maxOf(avgPower, 1e-12))).coerceIn(-110.0, 0.0).toFloat()
            val geomMean = kotlin.math.exp(logSum / binCount)
            val flatness = (geomMean / maxOf(avgPower, 1e-12)).toFloat().coerceIn(0f, 1f)
            bandPowerDb[band] = db
            bandFlatness[band] = flatness
        }

        val highDb = bandPowerDb[DriftFrequencyBand.HIGH] ?: -110f
        val midDb = bandPowerDb[DriftFrequencyBand.MID_HIGH] ?: -110f
        val highFlatness = bandFlatness[DriftFrequencyBand.HIGH] ?: 1f
        lastHighBandFlatness = highFlatness
        val isCricketWindow = highFlatness < 0.28f && highDb >= -64f && highDb >= (midDb - 4f)
        steadyCricketStreak = if (isCricketWindow) {
            (steadyCricketStreak + 1).coerceAtMost(10)
        } else {
            (steadyCricketStreak - 1).coerceAtLeast(0)
        }

        val triggered = ArrayList<AmbientDriftEvent>()
        val isoTime = formatUtcIso(nowUtcMs)

        for (band in DriftFrequencyBand.entries) {
            val tracker = bandTrackers[band] ?: continue
            val currentDb = bandPowerDb[band] ?: continue
            val ready = tracker.size >= effectiveMinBaselineSeconds
            val meanDb = tracker.mean()
            val stdDb = maxOf(tracker.stdDev(), MIN_STD_FLOOR_DB)
            val deltaDb = currentDb - meanDb
            val zScore = deltaDb / stdDb

            if (ready && deltaDb >= minDeltaDb && zScore > zScoreThreshold) {
                // Default far past: a first alert must fire even on epoch-based test clocks.
                val lastAlert = lastAlertMsByBand[band] ?: (Long.MIN_VALUE / 2)
                if (nowUtcMs - lastAlert >= alertCooldownMs) {
                    lastAlertMsByBand[band] = nowUtcMs
                    val flatness = bandFlatness[band] ?: 0.5f
                    val acousticClass = classifyDrift(band, flatness, deltaDb)
                    val confidence = ((0.55f + (zScore - zScoreThreshold) * 0.10f)
                        .coerceIn(0.55f, 0.99f))
                    triggered.add(
                        AmbientDriftEvent(
                            timestampUtcMs = nowUtcMs,
                            timestampIso = isoTime,
                            band = band,
                            baselineDb = meanDb,
                            currentDb = currentDb,
                            deltaDb = deltaDb,
                            zScore = zScore,
                            acousticClass = acousticClass,
                            confidence = confidence,
                        ),
                    )
                }
                // Slowly adapt baseline on anomalies so prolonged new noise floors don't poison instantly
                tracker.add(meanDb + minOf(deltaDb * 0.15f, 1.5f))
            } else {
                tracker.add(currentDb)
            }
        }
        return triggered
    }

    private fun classifyDrift(band: DriftFrequencyBand, flatness: Float, deltaDb: Float): String =
        when (band) {
            DriftFrequencyBand.LOW_MID -> if (flatness < 0.25f) {
                "low_hum_or_motor_shift"
            } else {
                "ambient_rumble_or_footsteps"
            }
            DriftFrequencyBand.MID_HIGH -> if (flatness < 0.30f) {
                "voice_or_tonal_activity_shift"
            } else {
                "room_movement_or_door_activity"
            }
            DriftFrequencyBand.HIGH -> when {
                flatness < 0.22f -> "crickets_or_high_tonal_chirp"
                deltaDb >= 6.0f -> "bed_or_fabric_rustling"
                else -> "high_freq_ambient_shift"
            }
        }

    private class RollingBandStats(private val capacity: Int) {
        private val ring = FloatArray(capacity)
        private var writePos = 0
        var size: Int = 0
            private set

        fun clear() {
            writePos = 0
            size = 0
        }

        fun add(value: Float) {
            ring[writePos] = value
            writePos = (writePos + 1) % capacity
            if (size < capacity) size++
        }

        fun mean(): Float {
            if (size == 0) return -96f
            var sum = 0.0
            for (i in 0 until size) sum += ring[i]
            return (sum / size).toFloat()
        }

        fun stdDev(): Float {
            if (size < 2) return 0f
            val m = mean().toDouble()
            var sumSq = 0.0
            for (i in 0 until size) {
                val d = ring[i] - m
                sumSq += d * d
            }
            return sqrt(sumSq / size).toFloat()
        }
    }

    companion object {
        private const val FFT_SIZE = 1024
        private const val HOP_SIZE = 512
        private const val MIN_STD_FLOOR_DB = 0.75f
    }
}

/**
 * Lightweight pure-Kotlin radix-2 Cooley-Tukey FFT and Welch PSD helper shared across
 * ambient drift monitoring, hysteresis VAD, TV-vs-live classification, and speaker ID.
 */
internal object SignalFft {
    fun computeWelchPsd(
        samples: ShortArray,
        fftSize: Int = 1024,
        hopSize: Int = 512,
    ): DoubleArray {
        require(fftSize >= 2 && (fftSize and (fftSize - 1)) == 0) { "fftSize must be a power of two greater than one" }
        require(hopSize > 0) { "hopSize must be positive" }
        val half = fftSize / 2
        val psd = DoubleArray(half)
        if (samples.isEmpty()) return psd

        val window = hannWindow(fftSize)
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)

        var frames = 0
        var start = 0
        while (start < samples.size) {
            for (i in 0 until fftSize) {
                val s = if (i < samples.size - start) samples[start + i] / 32768.0 else 0.0
                re[i] = s * window[i]
                im[i] = 0.0
            }
            fftInPlace(re, im)
            val norm = 1.0 / (fftSize.toDouble() * fftSize.toDouble())
            for (k in 0 until half) {
                val magSq = (re[k] * re[k] + im[k] * im[k]) * norm
                psd[k] += magSq
            }
            frames++
            if (fftSize >= samples.size - start || hopSize >= samples.size - start) break
            start += hopSize
        }

        if (frames > 1) {
            val inv = 1.0 / frames.toDouble()
            for (k in 0 until half) psd[k] *= inv
        }
        return psd
    }

    fun hannWindow(size: Int): DoubleArray {
        val w = DoubleArray(size)
        val denom = maxOf(1, size - 1).toDouble()
        for (i in 0 until size) {
            w[i] = 0.5 * (1.0 - cos(2.0 * PI * i / denom))
        }
        return w
    }

    fun fftInPlace(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        require(n >= 2 && (n and (n - 1)) == 0) { "FFT size must be a power of two greater than one" }
        require(im.size == n) { "Real and imaginary arrays must have the same size" }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val angle = -2.0 * PI / len
            val wLenRe = cos(angle)
            val wLenIm = sin(angle)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until halfLen) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + halfLen] * wRe - im[i + k + halfLen] * wIm
                    val vIm = re[i + k + halfLen] * wIm + im[i + k + halfLen] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + halfLen] = uRe - vRe
                    im[i + k + halfLen] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}

internal fun formatUtcIso(epochMs: Long): String =
    DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.UTC))

internal fun jsonEscape(text: String): String = buildString(text.length + 8) {
    for (ch in text) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                append("\\u%04x".format(ch.code))
            } else {
                append(ch)
            }
        }
    }
}
