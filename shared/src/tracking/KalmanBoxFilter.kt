package com.shamim.remotemonitor.tracking

/** Center-format box in normalized 0..1 coordinates. */
data class TrackBox(
    val cx: Float,
    val cy: Float,
    val w: Float,
    val h: Float,
) {
    fun toLtrb(): FloatArray {
        val hw = (w / 2f).coerceAtLeast(0f)
        val hh = (h / 2f).coerceAtLeast(0f)
        return floatArrayOf(
            (cx - hw).coerceIn(0f, 1f),
            (cy - hh).coerceIn(0f, 1f),
            (cx + hw).coerceIn(0f, 1f),
            (cy + hh).coerceIn(0f, 1f),
        )
    }

    companion object {
        fun fromLtrb(l: Float, t: Float, r: Float, b: Float): TrackBox {
            val w = (r - l).coerceAtLeast(MIN_SIZE)
            val h = (b - t).coerceAtLeast(MIN_SIZE)
            return TrackBox((l + r) / 2f, (t + b) / 2f, w, h)
        }

        private const val MIN_SIZE = 1e-3f
    }
}

/**
 * Constant-velocity Kalman filter over `[cx, cy, w, h, vx, vy, vw, vh]` in
 * normalized coordinates. Tuned for ~1–5 fps analyzer frames: moderate
 * process noise lets tracks follow walking people while smoothing detector
 * jitter; measurement noise matches typical ML Kit box jitter (~0.03).
 */
class KalmanBoxFilter {
    private val x = DoubleArray(STATE_DIM)
    private var p: Mat = Mat.identity(STATE_DIM)
    private var initialized = false

    fun initiate(box: TrackBox) {
        x[0] = box.cx.toDouble()
        x[1] = box.cy.toDouble()
        x[2] = box.w.toDouble()
        x[3] = box.h.toDouble()
        x[4] = 0.0
        x[5] = 0.0
        x[6] = 0.0
        x[7] = 0.0
        p = Mat.identity(STATE_DIM)
        initialized = true
    }

    fun isInitialized(): Boolean = initialized

    /** Predicts forward by [dtSec] (clamped) and returns the predicted box. */
    fun predict(dtSec: Double = PREDICT_DT_SEC): TrackBox {
        val dt = dtSec.coerceIn(0.0, MAX_DT_SEC)
        val f = Mat.identity(STATE_DIM)
        for (i in 0 until MEAS_DIM) {
            f[i, MEAS_DIM + i] = dt
        }
        val xMat = Mat(STATE_DIM, 1, x.copyOf())
        val predicted = f * xMat
        for (i in 0 until STATE_DIM) x[i] = predicted.d[i]
        val ft = f.transpose()
        p = ((f * p) * ft) + processNoise()
        return box()
    }

    /** Corrects the state with a detected box; keeps prediction if unsolvable. */
    fun update(box: TrackBox) {
        if (!initialized) {
            initiate(box)
            return
        }
        val z = doubleArrayOf(box.cx.toDouble(), box.cy.toDouble(), box.w.toDouble(), box.h.toDouble())
        val hx = doubleArrayOf(x[0], x[1], x[2], x[3])
        val y = Mat(MEAS_DIM, 1, DoubleArray(MEAS_DIM) { z[it] - hx[it] })
        val h = measurementMatrix()
        val ht = h.transpose()
        val s = ((h * p) * ht) + measurementNoise()
        val sInv = s.inverse() ?: return
        val k = (p * ht) * sInv
        val dx = k * y
        for (i in 0 until STATE_DIM) x[i] += dx.d[i]
        val kh = k * h
        p = (Mat.identity(STATE_DIM) - kh) * p
    }

    fun box(): TrackBox {
        val w = x[2].toFloat().coerceAtLeast(1e-3f)
        val h = x[3].toFloat().coerceAtLeast(1e-3f)
        return TrackBox(
            cx = x[0].toFloat().coerceIn(0f, 1f),
            cy = x[1].toFloat().coerceIn(0f, 1f),
            w = w,
            h = h,
        )
    }

    private fun measurementMatrix(): Mat {
        val h = Mat(MEAS_DIM, STATE_DIM)
        for (i in 0 until MEAS_DIM) h[i, i] = 1.0
        return h
    }

    private fun processNoise(): Mat = Mat.diagonal(
        doubleArrayOf(
            POS_NOISE, POS_NOISE, POS_NOISE, POS_NOISE,
            VEL_NOISE, VEL_NOISE, VEL_NOISE, VEL_NOISE,
        ),
    )

    private fun measurementNoise(): Mat = Mat.diagonal(
        doubleArrayOf(MEAS_NOISE, MEAS_NOISE, MEAS_NOISE, MEAS_NOISE),
    )

    companion object {
        private const val STATE_DIM = 8
        private const val MEAS_DIM = 4
        private const val PREDICT_DT_SEC = 0.25
        private const val MAX_DT_SEC = 2.0
        private const val POS_NOISE = 1e-3
        private const val VEL_NOISE = 1e-1
        private const val MEAS_NOISE = 9e-4
    }
}
