package com.shamim.remotemonitor.analysis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

enum class AmbientBoostMode(val label: String, val fixedGain: Float) {
    NORMAL("1x", 1.0f),
    BOOST_8DB("+8 dB", 2.5f),
    BOOST_14DB("+14 dB", 5.0f),
    AUTO_AMBIENT("Auto", 0f),
}

/**
 * Acoustic DSP ported from Motion Logger (`audio-monitor.js` & `audio-transcriber.js`):
 * - Real-time RMS dBFS calculation (-96..0 dBFS)
 * - 2-stage 115 Hz hum/rumble subtraction + 4.8 kHz speech/ambient low-pass
 * - Dynamic Range Compressor with automatic makeup gain so quiet ambient sounds & whispers
 *   are clearly audible without loud peaks clipping
 * - Quiet ambient sound auto-gain + 16 kHz mono WAV encoder
 */
object AudioDsp {
    const val SILENCE_DB: Float = -96f
    const val AMBIENT_ALERT_DB: Float = -38f
    const val QUIET_SPEECH_GATE_DB: Float = -68f

    internal fun validateSampleRate(sampleRate: Int) {
        require(sampleRate in 1_000..192_000) { "sampleRate must be in 1000..192000 Hz" }
    }

    // Preserve the calibrated 16 kHz response while keeping the time constant rate-independent.
    internal fun onePoleCoefficient(coefficientAt16k: Float, sampleRate: Int): Float {
        validateSampleRate(sampleRate)
        return (1.0 - (1.0 - coefficientAt16k).pow(16_000.0 / sampleRate)).toFloat()
    }

    fun pcm16LeBytesToShorts(bytes: ByteArray, length: Int = bytes.size): ShortArray {
        val safeLength = length.coerceIn(0, bytes.size)
        val sampleCount = safeLength / 2
        val out = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    fun shortsToPcm16LeBytes(samples: ShortArray, count: Int = samples.size): ByteArray {
        val safeCount = count.coerceIn(0, samples.size)
        require(safeCount <= Int.MAX_VALUE / 2) { "PCM exceeds byte allocation limit" }
        val out = ByteArray(safeCount * 2)
        for (i in 0 until safeCount) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun computeRmsDb(samples: ShortArray, count: Int = samples.size): Float {
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return SILENCE_DB
        var sumSq = 0.0
        for (i in 0 until n) {
            val norm = samples[i] / 32768.0
            sumSq += norm * norm
        }
        if (!sumSq.isFinite()) return SILENCE_DB
        val rms = sqrt(sumSq / n)
        if (!rms.isFinite()) return SILENCE_DB
        val safeRms = maxOf(rms, 0.000015849)
        if (!safeRms.isFinite()) return SILENCE_DB
        val db = 20.0 * log10(safeRms)
        if (!db.isFinite()) return SILENCE_DB
        return ((db.coerceIn(SILENCE_DB.toDouble(), 0.0)) * 10.0).roundToInt() / 10f
    }

    /**
     * Computes RMS dBFS in the true speech band (`115 Hz – 4.0 kHz`): applies the 2-stage
     * 115 Hz high-pass hum/rumble filter followed by a 4th-order 4.0 kHz Butterworth low-pass
     * filter so neither 50/60 Hz electrical hum nor 4.2–8 kHz outdoor cricket chirping can
     * inflate speech-band RMS or mask distant voices from another room.
     */
    fun computeSpeechBandRmsDb(
        samples: ShortArray,
        count: Int = samples.size,
        sampleRate: Int = 16_000,
    ): Float {
        validateSampleRate(sampleRate)
        if (samples.isEmpty()) return SILENCE_DB
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return SILENCE_DB
        var lp1 = samples[0] / 32768f
        var lp2 = 0f
        val humCoefficient = onePoleCoefficient(0.044f, sampleRate)
        val lpf1 = BiquadLowPass(sampleRate = sampleRate, cutoffHz = 4_000.0)
        val lpf2 = BiquadLowPass(sampleRate = sampleRate, cutoffHz = 4_000.0)
        var sumSq = 0.0
        for (i in 0 until n) {
            val x = samples[i] / 32768f
            if (!x.isFinite()) continue
            lp1 += humCoefficient * (x - lp1)
            if (!lp1.isFinite()) lp1 = 0f
            val hp1 = x - lp1
            lp2 += humCoefficient * (hp1 - lp2)
            if (!lp2.isFinite()) lp2 = 0f
            val hp2 = hp1 - lp2
            if (!hp2.isFinite()) continue
            val speechBand = lpf2.processSample(lpf1.processSample(hp2))
            if (!speechBand.isFinite()) continue
            val d = speechBand.toDouble()
            if (!d.isFinite()) continue
            sumSq += d * d
            if (!sumSq.isFinite()) {
                sumSq = Double.MAX_VALUE
                break
            }
        }
        if (!sumSq.isFinite() || sumSq <= 0.0) return SILENCE_DB
        val rms = sqrt(sumSq / n)
        if (!rms.isFinite()) return SILENCE_DB
        val safeRms = maxOf(rms, 0.000015849)
        if (!safeRms.isFinite()) return SILENCE_DB
        val db = 20.0 * log10(safeRms)
        if (!db.isFinite()) return SILENCE_DB
        return ((db.coerceIn(SILENCE_DB.toDouble(), 0.0)) * 10.0).roundToInt() / 10f
    }

    fun dbToMeterFraction(db: Float): Float {
        require(db.isFinite()) { "dBFS must be finite" }
        return ((db + 72f) / 66f).coerceIn(0f, 1f)
    }

    fun encodeMonoWav16k(
        samples: ShortArray,
        sampleRate: Int = 16_000,
        applyAmbientEnhancement: Boolean = true,
    ): ByteArray {
        validateSampleRate(sampleRate)
        require(samples.size <= (Int.MAX_VALUE - 44) / 2) { "PCM exceeds WAV allocation limit" }
        val outLength = samples.size
        val dataBytes = outLength * 2
        val wav = ByteArray(44 + dataBytes)

        fun writeAscii(offset: Int, text: String) {
            for (i in text.indices) wav[offset + i] = text[i].code.toByte()
        }

        fun writeIntLe(offset: Int, value: Int) {
            wav[offset] = (value and 0xFF).toByte()
            wav[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            wav[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            wav[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        fun writeShortLe(offset: Int, value: Int) {
            wav[offset] = (value and 0xFF).toByte()
            wav[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }

        writeAscii(0, "RIFF")
        writeIntLe(4, 36 + dataBytes)
        writeAscii(8, "WAVE")
        writeAscii(12, "fmt ")
        writeIntLe(16, 16)
        writeShortLe(20, 1) // PCM
        writeShortLe(22, 1) // Mono
        writeIntLe(24, sampleRate)
        writeIntLe(28, sampleRate * 2)
        writeShortLe(32, 2)
        writeShortLe(34, 16)
        writeAscii(36, "data")
        writeIntLe(40, dataBytes)

        if (outLength == 0) return wav

        if (!applyAmbientEnhancement) {
            for (i in 0 until outLength) {
                val s = samples[i].toInt()
                wav[44 + i * 2] = (s and 0xFF).toByte()
                wav[44 + i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
            }
            return wav
        }

        val filtered = FloatArray(outLength)
        var lp1 = samples[0] / 32768f
        var lp2 = 0f
        var lpHi = 0f
        val humCoefficient = onePoleCoefficient(0.044f, sampleRate)
        val highCoefficient = onePoleCoefficient(0.78f, sampleRate)
        val absSamples = FloatArray((outLength + 3) / 4)
        var absCount = 0
        var sumSq = 0.0

        for (i in 0 until outLength) {
            val x = samples[i] / 32768f
            lp1 += humCoefficient * (x - lp1)
            val hp1 = x - lp1
            lp2 += humCoefficient * (hp1 - lp2)
            val hp2 = hp1 - lp2
            lpHi += highCoefficient * (hp2 - lpHi)
            val y = lpHi.coerceIn(-1f, 1f)
            filtered[i] = y
            sumSq += y.toDouble() * y.toDouble()
            if ((i and 3) == 0 && absCount < absSamples.size) {
                absSamples[absCount++] = abs(y)
            }
        }

        // Measure speech-band RMS after hum removal so 50/60 Hz hum never hides faint speech.
        val speechRms = sqrt(sumSq / outLength)
        val levelDb = (20.0 * log10(maxOf(speechRms, 0.000015849)))
            .coerceIn(SILENCE_DB.toDouble(), 0.0)
            .toFloat()

        var refPeak = 1e-6f
        if (absCount > 0) {
            val bins = 1000
            val hist = IntArray(bins + 1)
            for (i in 0 until absCount) {
                val v = absSamples[i].coerceIn(0f, 1f)
                val bin = (v * bins).toInt().coerceIn(0, bins)
                hist[bin]++
            }
            val targetRank = (absCount * 0.985f).toInt().coerceIn(0, absCount - 1)
            var cumulative = 0
            var foundBin = bins
            for (b in 0..bins) {
                cumulative += hist[b]
                if (cumulative > targetRank) {
                    foundBin = b
                    break
                }
            }
            refPeak = maxOf(1e-6f, foundBin.toFloat() / bins)
        }
        val maxGain = when {
            levelDb < -56f -> 24.0f
            levelDb < -46f -> 14.0f
            else -> 12.0f
        }
        val gain = if (levelDb >= QUIET_SPEECH_GATE_DB && refPeak > 0.00018f) {
            minOf(maxGain, maxOf(1.0f, 0.72f / refPeak))
        } else {
            1.0f
        }

        for (i in 0 until outLength) {
            val rawAmp = filtered[i] * gain
            // Soft-knee limiter above 0.88 prevents harsh digital clipping harmonics on plosives/transients.
            val amplified = when {
                rawAmp > 0.88f -> 0.88f + 0.12f * ((rawAmp - 0.88f) / (1f + (rawAmp - 0.88f)))
                rawAmp < -0.88f -> -0.88f - 0.12f * ((-rawAmp - 0.88f) / (1f + (-rawAmp - 0.88f)))
                else -> rawAmp
            }.coerceIn(-1f, 1f)
            val pcm = if (amplified < 0f) {
                (amplified * 32768f).roundToInt()
            } else {
                (amplified * 32767f).roundToInt()
            }.coerceIn(-32768, 32767)
            wav[44 + i * 2] = (pcm and 0xFF).toByte()
            wav[44 + i * 2 + 1] = ((pcm ushr 8) and 0xFF).toByte()
        }
        return wav
    }

    /**
     * **Path B (Speech-Boosted for VAD & ASR):**
     * Applies an 80 Hz 2nd-order Butterworth high-pass filter (removes AC/fan rumble while
     * preserving quiet Bengali/English fundamental frequencies) and a 4th-order (cascaded
     * 2nd-order) 4.2 kHz Butterworth low-pass filter (strongly attenuates 4.5–8 kHz outdoor
     * cricket/insect chirping while keeping 80–3800 Hz speech formants flat), followed by
     * gentle RMS normalization and a soft-knee gain ceiling strictly capped at **-3 dBFS**
     * (`0.707f`) so loud transients never clip while quiet Bengali words remain intelligible.
     *
     * Note: Keep **Path A** (raw untouched PCM) separate for FFT ambient drift analysis,
     * TV-vs-live classification, and speaker fingerprinting.
     */
    fun conditionForSpeechPathB(
        samples: ShortArray,
        sampleRate: Int = 16_000,
    ): ShortArray {
        validateSampleRate(sampleRate)
        val n = samples.size
        if (n == 0) return ShortArray(0)

        val hpf = BiquadHighPass80Hz(sampleRate)
        val lpfStage1 = BiquadLowPass(sampleRate, cutoffHz = 4_200.0)
        val lpfStage2 = BiquadLowPass(sampleRate, cutoffHz = 4_200.0)
        val filtered = FloatArray(n)
        var sumSq = 0.0
        for (i in 0 until n) {
            val hp = hpf.processSample(samples[i] / 32768f)
            val y = lpfStage2.processSample(lpfStage1.processSample(hp))
            filtered[i] = y
            sumSq += y.toDouble() * y.toDouble()
        }

        val rms = sqrt(sumSq / n).toFloat()
        val rmsDb = (20.0 * log10(maxOf(rms.toDouble(), 0.000015849)))
            .coerceIn(SILENCE_DB.toDouble(), 0.0)
            .toFloat()

        // Gentle RMS normalization toward -20 dBFS (0.10 linear) with bounded max boost.
        // The previous -14 dBFS / 16x target amplified room noise as much as speech and
        // drove normal peaks into the tanh limiter, distorting phonemes before ASR.
        // For quiet Bengali speech we lower the target slightly and raise max gain so
        // faint phonemes are boosted without exceeding the -3 dBFS soft-knee ceiling.
        val targetRms = 0.07f
        val gain = if (rmsDb >= QUIET_SPEECH_GATE_DB && rms > 1e-5f) {
            (targetRms / rms).coerceIn(1.0f, 7.0f)
        } else {
            1.0f
        }

        // Soft-knee limiter capped strictly at -3 dBFS (0.7071 linear)
        val ceiling = PATH_B_PEAK_CEILING_LINEAR
        val kneeStart = ceiling * 0.72f
        val kneeHeadroom = ceiling - kneeStart

        val out = ShortArray(n)
        for (i in 0 until n) {
            val scaled = filtered[i] * gain
            val mag = abs(scaled)
            val limited = if (mag > kneeStart) {
                val excess = (mag - kneeStart) / kneeHeadroom
                val shaped = kneeStart + kneeHeadroom * tanh(excess.toDouble()).toFloat()
                if (scaled < 0f) -shaped else shaped
            } else {
                scaled
            }.coerceIn(-ceiling, ceiling)

            out[i] = if (limited < 0f) {
                (limited * 32768f).roundToInt()
            } else {
                (limited * 32767f).roundToInt()
            }.coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    /**
     * Encodes **Path B** speech-boosted 16 kHz mono PCM16 WAV for ASR endpoints.
     */
    fun encodeSpeechBoostedWav16k(
        samples: ShortArray,
        sampleRate: Int = 16_000,
    ): ByteArray {
        val conditioned = conditionForSpeechPathB(samples, sampleRate)
        return encodeMonoWav16k(
            samples = conditioned,
            sampleRate = sampleRate,
            applyAmbientEnhancement = false,
        )
    }

    /** -3.0 dBFS linear ceiling (`10^(-3/20) ≈ 0.7079`, capped safely at `0.707f`). */
    const val PATH_B_PEAK_CEILING_LINEAR: Float = 0.707f

    /**
     * Stateful 2nd-order Butterworth high-pass biquad filter tuned to 80 Hz.
     * Removes AC/fan/50–60 Hz rumble with flat passband across human voice fundamentals.
     */
    class BiquadHighPass80Hz(
        sampleRate: Int = 16_000,
        cutoffHz: Double = 80.0,
    ) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1: Double = 0.0
        private var z2: Double = 0.0

        init {
            validateSampleRate(sampleRate)
            require(cutoffHz.isFinite() && cutoffHz > 0.0) { "cutoffHz must be finite and positive" }
            val sr = sampleRate.toDouble()
            val w0 = 2.0 * PI * cutoffHz.coerceIn(10.0, sr * 0.45) / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / sqrt(2.0) // Butterworth Q = 1 / sqrt(2)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cosW0) * 0.5) / a0
            b1 = -(1.0 + cosW0) / a0
            b2 = ((1.0 + cosW0) * 0.5) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun processSample(x: Float): Float {
            require(x.isFinite()) { "Filter input must be finite" }
            val xd = x.toDouble()
            val y = b0 * xd + z1
            z1 = b1 * xd - a1 * y + z2
            z2 = b2 * xd - a2 * y
            return if (y.isFinite()) y.toFloat() else 0f
        }
    }

    /**
     * Stateful 2nd-order Butterworth low-pass biquad filter tuned by default to 4.2 kHz.
     * Attenuates 4.5–8 kHz outdoor cricket/insect chirping on Path B while keeping
     * 80–3800 Hz speech formants flat.
     */
    class BiquadLowPass(
        sampleRate: Int = 16_000,
        cutoffHz: Double = 4_200.0,
    ) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1: Double = 0.0
        private var z2: Double = 0.0

        init {
            validateSampleRate(sampleRate)
            require(cutoffHz.isFinite() && cutoffHz > 0.0) { "cutoffHz must be finite and positive" }
            val sr = sampleRate.toDouble()
            val w0 = 2.0 * PI * cutoffHz.coerceIn(200.0, sr * 0.45) / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / sqrt(2.0) // Butterworth Q = 1 / sqrt(2)
            val a0 = 1.0 + alpha
            b0 = ((1.0 - cosW0) * 0.5) / a0
            b1 = (1.0 - cosW0) / a0
            b2 = ((1.0 - cosW0) * 0.5) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun process(x: Double): Double {
            require(x.isFinite()) { "Filter input must be finite" }
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return if (y.isFinite()) y else 0.0
        }

        fun processSample(x: Float): Float = process(x.toDouble()).toFloat()
    }
}

/**
 * Stateful real-time processor for live ambient listening on the Viewer.
 * Matches Motion Logger's `audio-monitor.js` pipeline with automatic compressor makeup gain:
 * [Optional 115 Hz hum HPF + 4.8 kHz LPF] -> [Preamp / Auto-AGC] -> [DRC + Makeup] -> [Soft Limiter]
 */
class AmbientAudioProcessor(
    sampleRate: Int = 16_000,
) {
    init {
        AudioDsp.validateSampleRate(sampleRate)
    }

    private val humCoefficient = AudioDsp.onePoleCoefficient(0.044f, sampleRate)
    private val highCoefficient = AudioDsp.onePoleCoefficient(0.78f, sampleRate)
    private val attackCoeff = exp(-1.0 / (0.003 * sampleRate)).toFloat()
    private val releaseCoeff = exp(-1.0 / (0.250 * sampleRate)).toFloat()

    private var lp1 = 0f
    private var lp2 = 0f
    private var lpHi = 0f
    private var envelope = 0.0001f
    private var autoGain = 2.5f

    fun reset() {
        lp1 = 0f
        lp2 = 0f
        lpHi = 0f
        envelope = 0.0001f
        autoGain = 2.5f
    }

    fun processInPlace(
        samples: ShortArray,
        count: Int = samples.size,
        boostMode: AmbientBoostMode = AmbientBoostMode.BOOST_8DB,
        compressorEnabled: Boolean = true,
        humFilterEnabled: Boolean = true,
    ) {
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return

        val chunkGain = if (boostMode == AmbientBoostMode.AUTO_AMBIENT) {
            val chunkDb = AudioDsp.computeRmsDb(samples, n)
            val targetGain = if (chunkDb <= -76f) {
                1.0f
            } else {
                val neededDb = (-20f - chunkDb).coerceIn(0f, 23f)
                10.0.pow(neededDb / 20.0).toFloat().coerceIn(1.0f, 14.0f)
            }
            autoGain = autoGain * 0.72f + targetGain * 0.28f
            autoGain
        } else {
            boostMode.fixedGain
        }

        val thresholdDb = -34f
        val invRatioMinusOne = (1f / 8f) - 1f // 8:1 compression above -34 dBFS
        val makeupGain = 2.4f // +7.6 dB Web Audio-style makeup gain for faint ambient sounds

        for (i in 0 until n) {
            var x = samples[i] / 32768f

            if (humFilterEnabled) {
                lp1 += humCoefficient * (x - lp1)
                val hp1 = x - lp1
                lp2 += humCoefficient * (hp1 - lp2)
                val hp2 = hp1 - lp2
                lpHi += highCoefficient * (hp2 - lpHi)
                x = lpHi
            }

            x *= chunkGain

            if (compressorEnabled) {
                val absX = abs(x)
                envelope = if (absX > envelope) {
                    attackCoeff * envelope + (1f - attackCoeff) * absX
                } else {
                    releaseCoeff * envelope + (1f - releaseCoeff) * absX
                }
                val envDb = 20f * log10(maxOf(envelope, 1e-6f))
                if (envDb > thresholdDb) {
                    val overDb = envDb - thresholdDb
                    val reductionDb = overDb * invRatioMinusOne
                    val compGain = 10.0.pow(reductionDb / 20.0).toFloat()
                    x *= compGain
                }
                x *= makeupGain
            }

            // Soft limiter to prevent harsh digital clipping clicks
            val limited = when {
                x > 0.92f -> 0.92f + 0.08f * ((x - 0.92f) / (1f + abs(x - 0.92f)))
                x < -0.92f -> -0.92f - 0.08f * ((-x - 0.92f) / (1f + abs(-x - 0.92f)))
                else -> x
            }.coerceIn(-1f, 1f)

            samples[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}
