package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Fast LUT-based adaptive low-light tone mapper for camera frames.
 *
 * Lifts dark shadows using an adaptive gamma + gain + soft-highlight shoulder curve so indoor and
 * dim-room feeds become clearly visible without blowing out lamps or bright windows.
 */
object LowLightEnhancer {

    fun classifyLighting(meanLuma: Float): String {
        require(meanLuma.isFinite()) { "meanLuma must be finite" }
        return when {
            meanLuma < 22f -> "Pitch Dark"
            meanLuma < 48f -> "Very Dim"
            meanLuma < 82f -> "Low Light"
            meanLuma < 132f -> "Indoor"
            meanLuma < 185f -> "Well Lit"
            else -> "Bright"
        }
    }

    fun lumaToPercent(meanLuma: Float): Int {
        require(meanLuma.isFinite()) { "meanLuma must be finite" }
        return ((meanLuma.coerceIn(0f, 255f) / 255f) * 100f).roundToInt()
    }

    fun measureMeanLumaArgb(pixels: IntArray, stride: Int = 8): Float {
        if (pixels.isEmpty()) return 0f
        val step = stride.coerceAtLeast(1)
        var sum = 0L
        var count = 0
        var i = 0
        while (i < pixels.size) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            sum += ((r * 77 + g * 150 + b * 29) ushr 8)
            count++
            if (step >= pixels.size - i) break
            i += step
        }
        return if (count > 0) sum.toFloat() / count.toFloat() else 0f
    }

    /**
     * Builds a 256-entry tone-mapping lookup table adapted to [meanLuma] (0..255) and [mode].
     * Returns null when enhancement is unnecessary (identity curve).
     */
    fun buildToneLut(meanLuma: Float, mode: CameraBrightnessMode): IntArray? {
        require(meanLuma.isFinite()) { "meanLuma must be finite" }
        if (mode == CameraBrightnessMode.NORMAL) return null

        val clampedMean = meanLuma.coerceIn(0f, 255f)
        val darkness = ((148f - clampedMean) / 148f).coerceIn(0f, 1f)

        val (gamma, gain, shadowLift, blackFloor) = when (mode) {
            CameraBrightnessMode.NORMAL -> return null
            CameraBrightnessMode.AUTO -> {
                // Smoothly taper off in bright daylight so outdoor scenes remain natural.
                if (darkness < 0.04f) return null
                val g = 1.0f - (0.42f * darkness) // 0.98 down to 0.58
                val mult = 1.0f + (0.58f * darkness) // 1.02x up to 1.58x
                val lift = 8f * darkness
                Quad(g, mult, lift, 2f * darkness)
            }
            CameraBrightnessMode.BRIGHT -> {
                val g = 0.72f - (0.20f * darkness) // 0.72 down to 0.52
                val mult = 1.25f + (0.50f * darkness) // 1.25x up to 1.75x
                val lift = 6f + (10f * darkness)
                Quad(g, mult, lift, 2f)
            }
            CameraBrightnessMode.NIGHT -> {
                val g = 0.56f - (0.18f * darkness) // 0.56 down to 0.38
                val mult = 1.48f + (0.85f * darkness) // 1.48x up to 2.33x
                val lift = 10f + (16f * darkness)
                Quad(g, mult, lift, 4f)
            }
        }

        val lut = IntArray(256)
        for (v in 0..255) {
            // Subtle noise-floor clamp prevents deep shadows from turning milky gray.
            val norm = ((v - blackFloor).coerceAtLeast(0f) / (255f - blackFloor)).coerceIn(0f, 1f)
            val gammaLifted = norm.toDouble().pow(gamma.toDouble()).toFloat()
            val scaled = (gammaLifted * gain) + (shadowLift / 255f) * (1f - norm)
            // Soft-knee highlight compression above 0.82 prevents clipping bright lights/windows.
            val mapped = if (scaled > 0.82f) {
                val over = scaled - 0.82f
                0.82f + (0.18f * (over / (over + 0.35f)))
            } else {
                scaled
            }
            lut[v] = (mapped * 255f).roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    /**
     * Enhances ARGB_8888 [pixels] in place using an adaptive shadow-lift LUT with subtle chroma
     * preservation. Returns the effective pre-enhancement scene luma (0..255), smoothed when
     * supplied, and whether enhancement ran.
     */
    fun enhanceArgbInPlace(
        pixels: IntArray,
        mode: CameraBrightnessMode,
        smoothedMeanLuma: Float? = null,
    ): Pair<Float, Boolean> {
        require(smoothedMeanLuma == null || smoothedMeanLuma.isFinite()) { "smoothedMeanLuma must be finite" }
        val rawMean = measureMeanLumaArgb(pixels)
        if (mode == CameraBrightnessMode.NORMAL) return rawMean to false
        val effectiveMean = if (smoothedMeanLuma != null && smoothedMeanLuma > 0f) {
            (smoothedMeanLuma.coerceIn(0f, 255f) * 0.78f) + (rawMean * 0.22f)
        } else {
            rawMean
        }
        val lut = buildToneLut(effectiveMean, mode) ?: return rawMean to false

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = px and -0x1000000
            val r = lut[(px ushr 16) and 0xFF]
            val g = lut[(px ushr 8) and 0xFF]
            val b = lut[px and 0xFF]
            pixels[i] = a or (r shl 16) or (g shl 8) or b
        }
        return effectiveMean to true
    }

    private data class Quad(
        val gamma: Float,
        val gain: Float,
        val shadowLift: Float,
        val blackFloor: Float,
    )
}
