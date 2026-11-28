package com.shamim.remotemonitor.analysis

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * A single VAD-gated speech utterance containing BOTH:
 * - [rawPcmPathA]: untouched Path A PCM for TV-vs-live classification & speaker ID
 * - [boostedPcmPathB]: Path B conditioned PCM (80 Hz HPF + soft-knee RMS normalization capped at -3 dBFS) for ASR
 */
class VadUtterance(
    val rawPcmPathA: ShortArray,
    val boostedPcmPathB: ShortArray,
    val vadPeakProb: Float,
    val rawRmsDb: Float,
    val startUtcMs: Long,
    val endUtcMs: Long,
    val sampleRate: Int = 16_000,
) {
    val durationSeconds: Float
        get() = rawPcmPathA.size.toFloat() / sampleRate.toFloat()
}

/**
 * Pure-Kotlin Hysteresis Speech VAD tuned specifically for quiet Bengali-English code-switched speech.

 * Uses dual-threshold hysteresis + pre/post padding so whispered Bengali starts and soft endings
 * are captured intact while natural pauses during code-switching do not split utterances prematurely:
 * - `startThreshold = 0.28f` (lowered from 0.32f: Bengali consonants are softer/lower-energy, so we start listening sooner)
 * - `endThreshold = 0.18f`
 * - `minSpeechDurationMs = 250`
 * - `minSilenceDurationMs = 1000` (raised from 700: Bengali mid-sentence pauses naturally run 0.7–1.1s; 1000ms prevents splitting on typical pauses and avoids context-less fragments that ASR mistranscribes)
 * - `speechPadMs = 400`
 * - `maxUtteranceMs = 15_000` (transcription callers pass 30s; 15s hard-cuts long sentences mid-word)
 */
class HysteresisSpeechVad(
    private val sampleRate: Int = 16_000,
    val startThreshold: Float = DEFAULT_START_THRESHOLD,
    val endThreshold: Float = DEFAULT_END_THRESHOLD,
    val minSpeechDurationMs: Int = DEFAULT_MIN_SPEECH_MS,
    val minSilenceDurationMs: Int = DEFAULT_MIN_SILENCE_MS,
    val speechPadMs: Int = DEFAULT_SPEECH_PAD_MS,
    val maxUtteranceMs: Int = DEFAULT_MAX_UTTERANCE_MS,
) {
    private val frameSamples = 512 // 32 ms at 16 kHz (power-of-2 for FFT)
    private val frameMs = ((frameSamples * 1000f) / sampleRate.toFloat())
    private val preRollFrames = maxOf(1, (speechPadMs / frameMs).toInt())
    private val minSpeechFrames = maxOf(1, (minSpeechDurationMs / frameMs).toInt())
    private val minSilenceFrames = maxOf(1, (minSilenceDurationMs / frameMs).toInt())
    private val postRollFrames = maxOf(1, (speechPadMs / frameMs).toInt())
    private val maxUtteranceFrames = maxOf(minSpeechFrames + 4, (maxUtteranceMs / frameMs).toInt())

    // Stateful 80 Hz HPF + cascaded 4.0 kHz LPF so VAD energy, ZCR, and adaptive noise floor
    // track true speech (80–4000 Hz) and stay blind to 4.2–8 kHz outdoor cricket chirping.
    private val hpf80 = AudioDsp.BiquadHighPass80Hz(sampleRate)
    private val lpf4kStage1 = AudioDsp.BiquadLowPass(sampleRate, cutoffHz = 4_000.0)
    private val lpf4kStage2 = AudioDsp.BiquadLowPass(sampleRate, cutoffHz = 4_000.0)

    private val residualRaw = ShortArray(frameSamples)
    private var residualLen = 0

    // Pre-roll circular buffer of raw frames
    private val preRollQueue = ArrayDeque<ShortArray>(preRollFrames + 2)

    // Active utterance accumulator
    private var inSpeech = false
    private var activeRawFrames = ArrayList<ShortArray>()
    private var speechFrameCount = 0
    private var trailingSilenceFrames = 0
    private var peakProbInUtterance = 0f
    private var utteranceStartUtcMs = 0L

    // Adaptive noise floor (speech-band dBFS) and probability smoother
    private var noiseFloorDb = -62f
    private var noiseFloorInitialized = false
    private var smoothedProb = 0f

    // Reusable FFT buffers for 512-point speech-band ratio scoring
    private val fftWindow = SignalFft.hannWindow(frameSamples)
    private val fftRe = DoubleArray(frameSamples)
    private val fftIm = DoubleArray(frameSamples)

    @Volatile
    var lastFrameProbability: Float = 0f
        private set

    @Volatile
    var isSpeechActive: Boolean = false
        private set

    var rejectedCount: Int = 0
        private set

    var onVadTelemetry: ((utteranceStart: Long, utteranceEnd: Long, peakProb: Float, snrOverFloor: Float, rejectedCount: Int) -> Unit)? = null

    @Synchronized
    fun reset() {
        hpf80.reset()
        lpf4kStage1.reset()
        lpf4kStage2.reset()
        residualLen = 0
        preRollQueue.clear()
        inSpeech = false
        activeRawFrames.clear()
        speechFrameCount = 0
        trailingSilenceFrames = 0
        peakProbInUtterance = 0f
        utteranceStartUtcMs = 0L
        noiseFloorDb = -62f
        noiseFloorInitialized = false
        smoothedProb = 0f
        lastFrameProbability = 0f
        isSpeechActive = false
        rejectedCount = 0
    }

    /**
     * Feeds raw Path A PCM16 samples and returns zero or more completed [VadUtterance]s.
     */
    @Synchronized
    fun processRawPcm(
        rawSamples: ShortArray,
        count: Int = rawSamples.size,
        nowUtcMs: Long = System.currentTimeMillis(),
    ): List<VadUtterance> {
        val safeCount = count.coerceIn(0, rawSamples.size)
        if (safeCount == 0) return emptyList()

        val emitted = ArrayList<VadUtterance>()
        var offset = 0

        while (offset < safeCount) {
            val need = frameSamples - residualLen
            val take = minOf(need, safeCount - offset)
            rawSamples.copyInto(residualRaw, residualLen, offset, offset + take)
            residualLen += take
            offset += take

            if (residualLen == frameSamples) {
                val frame = residualRaw.copyOf()
                residualLen = 0
                val utterance = processFrame(frame, nowUtcMs)
                if (utterance != null) {
                    emitted.add(utterance)
                }
            }
        }
        return emitted
    }

    /**
     * Flushes any in-progress valid speech utterance (e.g., when stopping continuous transcription).
     */
    @Synchronized
    fun flush(nowUtcMs: Long = System.currentTimeMillis()): VadUtterance? {
        if (!inSpeech || speechFrameCount < minSpeechFrames) {
            inSpeech = false
            preRollQueue.clear()
            activeRawFrames.clear()
            speechFrameCount = 0
            trailingSilenceFrames = 0
            peakProbInUtterance = 0f
            isSpeechActive = false
            return null
        }
        return finalizeUtterance(nowUtcMs)
    }

    /**
     * Computes a calibrated speech probability in `[0f, 1f]` for a single 512-sample frame.
     */
    private fun scoreFrameProbability(rawFrame: ShortArray): Float {
        var sumSq = 0.0
        var crossings = 0
        var prevSign = 0
        for (i in 0 until frameSamples) {
            val hp = hpf80.processSample(rawFrame[i] / 32768f)
            val speechSample = lpf4kStage2.processSample(lpf4kStage1.processSample(hp))
            val d = speechSample.toDouble()
            sumSq += d * d
            // Keep FFT on raw HPF signal so we can explicitly inspect 4–8 kHz cricket energy too.
            fftRe[i] = hp.toDouble() * fftWindow[i]
            fftIm[i] = 0.0
            val sign = if (speechSample >= 0f) 1 else -1
            if (prevSign != 0 && sign != prevSign) crossings++
            prevSign = sign
        }

        val rms = sqrt(sumSq / frameSamples)
        val frameDb = (20.0 * log10(maxOf(rms, 0.000015849)))
            .coerceIn(AudioDsp.SILENCE_DB.toDouble(), 0.0)
            .toFloat()

        if (!noiseFloorInitialized) {
            noiseFloorDb = minOf(frameDb, -46f)
            noiseFloorInitialized = true
        }

        // Compute spectral speech-band ratio (250 Hz – 3600 Hz) while isolating 4–8 kHz crickets
        // so loud outdoor crickets neither trigger false VAD starts nor suppress quiet distant voices.
        SignalFft.fftInPlace(fftRe, fftIm)
        val binHz = sampleRate.toFloat() / frameSamples.toFloat()
        val half = frameSamples / 2
        var speechBandPower = 0.0
        var subBandPower = 0.0
        var highBandPower = 0.0
        for (k in 2 until half) {
            val freq = k * binHz
            val magSq = fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]
            if (freq < 220f) {
                subBandPower += magSq
            }
            if (freq in 250f..3_600f) {
                speechBandPower += magSq
            }
            if (freq >= 4_000f) {
                highBandPower += magSq
            }
        }
        val speechAndSubPower = speechBandPower + subBandPower
        val speechRatio = if (speechAndSubPower > 1e-12) {
            (speechBandPower / speechAndSubPower).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val isPureHighBandChirp = highBandPower > speechBandPower * 4.0 && frameDb < -44f
        val zcr = crossings.toFloat() / (frameSamples - 1).toFloat()

        // Speech ZCR is typically 0.02..0.42; steady low hum has ZCR < 0.015, high hiss > 0.55
        val zcrScore = when {
            zcr in 0.02f..0.38f -> 1.0f
            zcr in 0.01f..0.52f -> 0.55f
            else -> 0.15f
        }

        val snrDb = frameDb - noiseFloorDb
        // Logistic mapping of SNR above floor so whispers (+5..+8 dB over quiet room) cross 0.32 easily
        val snrProb = (1.0 / (1.0 + exp(-(snrDb - 5.5) * 0.42))).toFloat()
        val absEnergyBoost = if (frameDb >= -40f) {
            ((frameDb + 45f) / 25f).coerceIn(0f, 1f)
        } else {
            0f
        }

        val rawProb = if (frameDb < -72f || isPureHighBandChirp) {
            0f
        } else {
            val spectralWeight = (0.35f + 0.65f * speechRatio) * (0.4f + 0.6f * zcrScore)
            val combined = maxOf(snrProb, absEnergyBoost * 0.85f) * spectralWeight
            // Suppress pure sub-220Hz rumble spikes
            val rumblePenalty = if (subBandPower > speechBandPower * 2.5 && frameDb < -28f) 0.35f else 1.0f
            (combined * rumblePenalty).coerceIn(0f, 1f)
        }

        // Update noise floor adaptively (fast downward tracking, very slow upward drift during non-speech)
        if (!inSpeech && rawProb < endThreshold) {
            noiseFloorDb = if (frameDb < noiseFloorDb) {
                noiseFloorDb * 0.80f + frameDb * 0.20f
            } else {
                noiseFloorDb * 0.992f + minOf(frameDb, -38f) * 0.008f
            }
        } else if (frameDb < noiseFloorDb) {
            noiseFloorDb = noiseFloorDb * 0.90f + frameDb * 0.10f
        }

        // Smooth probability gently to reject 1-frame impulse clicks while keeping whisper onset crisp
        smoothedProb = smoothedProb * 0.35f + rawProb * 0.65f
        return smoothedProb.coerceIn(0f, 1f)
    }

    private fun processFrame(rawFrame: ShortArray, nowUtcMs: Long): VadUtterance? {
        val prob = scoreFrameProbability(rawFrame)
        lastFrameProbability = prob

        if (!inSpeech) {
            if (prob >= startThreshold) {
                inSpeech = true
                isSpeechActive = true
                activeRawFrames.clear()
                // Prepend 400ms pre-roll padding
                for (pre in preRollQueue) {
                    activeRawFrames.add(pre)
                }
                preRollQueue.clear()
                activeRawFrames.add(rawFrame)
                speechFrameCount = 1
                trailingSilenceFrames = 0
                peakProbInUtterance = prob
                val preRollMs = (activeRawFrames.size * frameMs).toLong()
                utteranceStartUtcMs = (nowUtcMs - preRollMs).coerceAtLeast(0L)
            } else {
                if (preRollQueue.size >= preRollFrames) {
                    preRollQueue.removeFirst()
                }
                preRollQueue.addLast(rawFrame)
            }
            return null
        }

        // Currently in speech state
        activeRawFrames.add(rawFrame)
        if (prob > peakProbInUtterance) {
            peakProbInUtterance = prob
        }

        if (prob >= endThreshold) {
            speechFrameCount++
            trailingSilenceFrames = 0
        } else {
            trailingSilenceFrames++
        }

        // Enforce max utterance ceiling
        if (activeRawFrames.size >= maxUtteranceFrames) {
            return if (speechFrameCount >= minSpeechFrames) {
                finalizeUtterance(nowUtcMs)
            } else {
                discardCurrent()
                null
            }
        }

        // End of utterance once silence exceeds minSilenceDurationMs
        if (trailingSilenceFrames >= minSilenceFrames) {
            return if (speechFrameCount >= minSpeechFrames) {
                // Trim excess trailing silence beyond postRollFrames (400ms)
                val excessSilence = (trailingSilenceFrames - postRollFrames).coerceAtLeast(0)
                if (excessSilence > 0 && activeRawFrames.size > excessSilence) {
                    val keepCount = activeRawFrames.size - excessSilence
                    activeRawFrames = ArrayList(activeRawFrames.subList(0, keepCount))
                }
                finalizeUtterance(nowUtcMs)
            } else {
                discardCurrent()
                null
            }
        }

        return null
    }

    private fun finalizeUtterance(endUtcMs: Long): VadUtterance {
        val totalSamples = activeRawFrames.size * frameSamples
        val rawPathA = ShortArray(totalSamples)
        var pos = 0
        for (frame in activeRawFrames) {
            frame.copyInto(rawPathA, pos)
            pos += frame.size
        }
        val boostedPathB = AudioDsp.conditionForSpeechPathB(rawPathA, sampleRate)
        val rawRmsDb = AudioDsp.computeRmsDb(rawPathA)
        val peakProb = peakProbInUtterance
        val startMs = utteranceStartUtcMs

        val snrOverFloor = peakProb - endThreshold
        onVadTelemetry?.invoke(startMs, endUtcMs, peakProb, snrOverFloor, rejectedCount)

        discardCurrent()

        return VadUtterance(
            rawPcmPathA = rawPathA,
            boostedPcmPathB = boostedPathB,
            vadPeakProb = peakProb,
            rawRmsDb = rawRmsDb,
            startUtcMs = startMs,
            endUtcMs = endUtcMs,
            sampleRate = sampleRate,
        )
    }

    private fun discardCurrent() {
        if (inSpeech && speechFrameCount < minSpeechFrames) {
            rejectedCount++
        }
        inSpeech = false
        isSpeechActive = false
        preRollQueue.clear()
        activeRawFrames.clear()
        speechFrameCount = 0
        trailingSilenceFrames = 0
        peakProbInUtterance = 0f
    }

    companion object {
        const val DEFAULT_START_THRESHOLD = 0.28f
        const val DEFAULT_END_THRESHOLD = 0.18f
        const val DEFAULT_MIN_SPEECH_MS = 250
        const val DEFAULT_MIN_SILENCE_MS = 1000
        const val DEFAULT_SPEECH_PAD_MS = 400
        const val DEFAULT_MAX_UTTERANCE_MS = 15_000
    }
}
