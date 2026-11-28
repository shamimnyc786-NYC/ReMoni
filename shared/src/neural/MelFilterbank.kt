package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.SignalFft
import kotlin.math.log10

/**
 * 80-dimensional log-mel filterbank frontend (25 ms window, 10 ms shift,
 * 80–7600 Hz, utterance-level mean normalization) matching wespeaker-class
 * speaker-embedding models. Reuses the shared FFT; pure common Kotlin.
 */
object MelFilterbank {
    const val NUM_MELS = 80
    const val FRAME_MS = 25
    const val SHIFT_MS = 10
    const val LOW_HZ = 80.0
    const val HIGH_HZ = 7600.0

    /** Frames × [NUM_MELS] log energies, mean-normalized; empty when too short. */
    fun computeLogMel(samples: ShortArray, sampleRate: Int): Array<FloatArray> {
        if (samples.isEmpty() || sampleRate <= 0) return emptyArray()
        val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(64)
        val frameShift = (sampleRate * SHIFT_MS / 1000).coerceAtLeast(16)
        if (samples.size < frameLen) return emptyArray()
        val fftSize = nextPow2(frameLen)
        val half = fftSize / 2
        val binHz = sampleRate.toDouble() / fftSize.toDouble()

        // Triangular mel weights: mel x fftBin.
        val melLow = hzToMel(LOW_HZ)
        val melHigh = hzToMel(minOf(HIGH_HZ, sampleRate / 2.0 - 100.0))
        val binPoints = IntArray(NUM_MELS + 2) { i ->
            val mel = melLow + (melHigh - melLow) * i / (NUM_MELS + 1)
            (melToHz(mel) / binHz).toInt().coerceIn(1, half - 1)
        }

        val window = SignalFft.hannWindow(fftSize)
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)
        val frames = ArrayList<FloatArray>()
        var start = 0
        while (start + frameLen <= samples.size) {
            for (i in 0 until fftSize) {
                val s = if (i < frameLen) samples[start + i] / 32768.0 else 0.0
                re[i] = s * window[i]
                im[i] = 0.0
            }
            SignalFft.fftInPlace(re, im)
            val melEnergies = FloatArray(NUM_MELS)
            for (m in 0 until NUM_MELS) {
                val left = binPoints[m]
                val center = maxOf(left + 1, binPoints[m + 1])
                val right = maxOf(center + 1, binPoints[m + 2]).coerceAtMost(half - 1)
                var energy = 0.0
                for (k in left..right) {
                    val power = (re[k] * re[k] + im[k] * im[k]) / fftSize
                    val weight = when {
                        k < center -> (k - left).toDouble() / maxOf(1, center - left)
                        k > center -> (right - k).toDouble() / maxOf(1, right - center)
                        else -> 1.0
                    }
                    energy += power * weight
                }
                melEnergies[m] = (10.0 * log10(maxOf(energy, 1e-12))).toFloat()
            }
            frames.add(melEnergies)
            start += frameShift
        }
        if (frames.isEmpty()) return emptyArray()

        // Utterance-level cepstral-mean normalization.
        for (m in 0 until NUM_MELS) {
            var sum = 0.0
            for (f in frames) sum += f[m]
            val mean = (sum / frames.size).toFloat()
            for (f in frames) f[m] = f[m] - mean
        }
        return frames.toTypedArray()
    }

    private fun nextPow2(x: Int): Int {
        var n = 1
        while (n < x) n *= 2
        return n
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)

    private fun melToHz(mel: Double): Double = 700.0 * (Math.pow(10.0, mel / 2595.0) - 1.0)
}
