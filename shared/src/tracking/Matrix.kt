package com.shamim.remotemonitor.tracking

import kotlin.math.abs

/**
 * Minimal dense Double matrix for the Kalman filter (multiply/add/transpose/
 * Gauss-Jordan inverse). Sizes stay ≤ 8×8; no allocation-free fast paths.
 */
internal class Mat(val rows: Int, val cols: Int, val d: DoubleArray) {
    constructor(rows: Int, cols: Int) : this(rows, cols, DoubleArray(rows * cols))

    operator fun get(r: Int, c: Int): Double = d[r * cols + c]

    operator fun set(r: Int, c: Int, v: Double) {
        d[r * cols + c] = v
    }

    fun copy(): Mat = Mat(rows, cols, d.copyOf())

    operator fun plus(o: Mat): Mat {
        require(rows == o.rows && cols == o.cols)
        val out = Mat(rows, cols)
        for (i in d.indices) out.d[i] = d[i] + o.d[i]
        return out
    }

    operator fun minus(o: Mat): Mat {
        require(rows == o.rows && cols == o.cols)
        val out = Mat(rows, cols)
        for (i in d.indices) out.d[i] = d[i] - o.d[i]
        return out
    }

    operator fun times(o: Mat): Mat {
        require(cols == o.rows)
        val out = Mat(rows, o.cols)
        for (r in 0 until rows) {
            for (k in 0 until cols) {
                val a = d[r * cols + k]
                if (a == 0.0) continue
                for (c in 0 until o.cols) {
                    out.d[r * o.cols + c] += a * o.d[k * o.cols + c]
                }
            }
        }
        return out
    }

    fun transpose(): Mat {
        val out = Mat(cols, rows)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                out.d[c * rows + r] = d[r * cols + c]
            }
        }
        return out
    }

    /** Gauss-Jordan inverse with partial pivoting; null when singular. */
    fun inverse(): Mat? {
        if (rows != cols) return null
        val n = rows
        val aug = Mat(n, 2 * n)
        for (r in 0 until n) {
            for (c in 0 until n) aug[r, c] = d[r * n + c]
            aug[r, n + r] = 1.0
        }
        for (col in 0 until n) {
            var pivot = col
            var best = abs(aug[pivot, col])
            for (r in col + 1 until n) {
                val v = abs(aug[r, col])
                if (v > best) {
                    best = v
                    pivot = r
                }
            }
            if (best < 1e-12) return null
            if (pivot != col) {
                for (c in 0 until 2 * n) {
                    val tmp = aug[col, c]
                    aug[col, c] = aug[pivot, c]
                    aug[pivot, c] = tmp
                }
            }
            val div = aug[col, col]
            for (c in 0 until 2 * n) aug[col, c] = aug[col, c] / div
            for (r in 0 until n) {
                if (r == col) continue
                val factor = aug[r, col]
                if (factor == 0.0) continue
                for (c in 0 until 2 * n) {
                    aug[r, c] = aug[r, c] - factor * aug[col, c]
                }
            }
        }
        val out = Mat(n, n)
        for (r in 0 until n) {
            for (c in 0 until n) out[r, c] = aug[r, n + c]
        }
        return out
    }

    companion object {
        fun identity(n: Int): Mat {
            val out = Mat(n, n)
            for (i in 0 until n) out[i, i] = 1.0
            return out
        }

        fun diagonal(values: DoubleArray): Mat {
            val out = Mat(values.size, values.size)
            for (i in values.indices) out[i, i] = values[i]
            return out
        }
    }
}
