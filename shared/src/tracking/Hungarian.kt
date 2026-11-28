package com.shamim.remotemonitor.tracking

/**
 * Kuhn-Munkres (Hungarian) assignment minimizing total cost. Handles
 * rectangular matrices by padding with [padCost]; returned pairs always
 * reference real rows/cols with cost <= [maxCost].
 */
object Hungarian {
    fun assign(
        cost: Array<DoubleArray>,
        maxCost: Double = Double.MAX_VALUE,
    ): List<Pair<Int, Int>> {
        val rows = cost.size
        if (rows == 0) return emptyList()
        val cols = cost[0].size
        if (cols == 0) return emptyList()
        val n = maxOf(rows, cols)
        val pad = if (maxCost.isFinite()) maxCost + 1.0 else 1e18
        // 1-indexed working matrix.
        val a = Array(n + 1) { DoubleArray(n + 1) }
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                a[r + 1][c + 1] = cost[r][c]
            }
        }
        for (r in rows until n) {
            for (c in 0 until n) a[r + 1][c + 1] = pad
        }
        for (c in cols until n) {
            for (r in 0 until n) a[r + 1][c + 1] = pad
        }

        val u = DoubleArray(n + 1)
        val v = DoubleArray(n + 1)
        val match = IntArray(n + 1)
        val way = IntArray(n + 1)
        for (r in 1..n) {
            match[0] = r
            var c0 = 0
            val minV = DoubleArray(n + 1) { Double.MAX_VALUE }
            val used = BooleanArray(n + 1)
            do {
                used[c0] = true
                val r0 = match[c0]
                var delta = Double.MAX_VALUE
                var c1 = 0
                for (c in 1..n) {
                    if (used[c]) continue
                    val cur = a[r0][c] - u[r0] - v[c]
                    if (cur < minV[c]) {
                        minV[c] = cur
                        way[c] = c0
                    }
                    if (minV[c] < delta) {
                        delta = minV[c]
                        c1 = c
                    }
                }
                for (c in 0..n) {
                    if (used[c]) {
                        u[match[c]] += delta
                        v[c] -= delta
                    } else {
                        minV[c] -= delta
                    }
                }
                c0 = c1
            } while (match[c0] != 0)
            do {
                val c1 = way[c0]
                match[c0] = match[c1]
                c0 = c1
            } while (c0 != 0)
        }

        val out = ArrayList<Pair<Int, Int>>()
        for (c in 1..n) {
            val r = match[c]
            if (r in 1..rows && c in 1..cols && a[r][c] <= maxCost) {
                out.add((r - 1) to (c - 1))
            }
        }
        return out
    }
}
