package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** 同一台 UVC 相机切换模式。只拟合 new = ratio * old + offset，不假定画幅比例就是倍率。 */
internal object UvcFieldMatcher {
    /** [residualPx] 是新图坐标系下各星二维残差的均方根。 */
    data class Match(val ratio: Double, val inliers: Int, val residualPx: Double)

    private const val LIMIT = 24
    private const val MIN_BASELINE = 40.0

    private fun usable(stars: List<Star>): List<Star> {
        val out = ArrayList<Star>(LIMIT)
        // 亮度只用于控制计算量，两幅图各自筛选，不能按亮度排名配对。
        val candidates = stars.asSequence().take(160).filter {
            !it.saturated && !it.clippedCore && !it.flatTopSaturation &&
                it.x in 0.0..16384.0 && it.y in 0.0..16384.0 &&
                it.snr.isFinite() && it.snr >= 5.0 && it.peak > 0 &&
                it.mass.isFinite() && it.mass >= 10.0 && it.hfd in 0.8..60.0
        }.sortedWith(compareByDescending<Star> { it.snr }.thenBy { it.x }.thenBy { it.y })
        for (s in candidates) {
            // 不允许重复检出或近邻双星为同一位置提供多票。
            if (out.any { hypot(it.x - s.x, it.y - s.y) < 10.0 }) continue
            out.add(s)
            if (out.size == LIMIT) break
        }
        return out
    }

    fun match(before: List<Star>, after: List<Star>): Match? {
        val a = usable(before)
        val b = usable(after)
        val smaller = minOf(a.size, b.size)
        if (smaller < 4) return null
        val minimum = maxOf(4, (smaller + 1) / 2)
        val pairs = IntArray(a.size)
        val bestPairs = IntArray(a.size)
        var best: Match? = null
        var alternative = 0

        // 最多 276 × 276 对基线。投影到旧图基线得到倍率，垂直残差先剔除方向不合的组合。
        for (i in a.indices) for (j in 0 until i) {
            val dx = a[i].x - a[j].x
            val dy = a[i].y - a[j].y
            val len2 = dx * dx + dy * dy
            if (len2 < MIN_BASELINE * MIN_BASELINE) continue
            for (k in b.indices) for (l in 0 until k) {
                val u = b[k].x - b[l].x
                val v = b[k].y - b[l].y
                if (u * u + v * v < MIN_BASELINE * MIN_BASELINE) continue
                // 无向基线的两个端点可以交换，正倍率只对应其中一个方向。
                val s = abs(dx * u + dy * v) / len2
                if (s !in 0.19..5.1) continue
                val cross = dx * v - dy * u
                if (cross * cross > 4 * len2 * (1 + s * s)) continue
                val tx = (b[k].x + b[l].x - s * (a[i].x + a[j].x)) * 0.5
                val ty = (b[k].y + b[l].y - s * (a[i].y + a[j].y)) * 0.5
                val n = associate(a, b, s, tx, ty, pairs)
                if (n < minimum) continue
                val fit = fit(a, b, pairs, n) ?: continue
                val previous = best
                if (previous != null) {
                    // 同一组配对会由许多基线重复提出。不同位置或倍率的竞争解不能靠亮度打破平局。
                    val shared = pairs.indices.count { pairs[it] >= 0 && pairs[it] == bestPairs[it] }
                    if (shared < 3) alternative = maxOf(alternative, minOf(n, previous.inliers))
                    if (n < previous.inliers || (n == previous.inliers && fit.residualPx >= previous.residualPx)) continue
                }
                best = fit
                pairs.copyInto(bestPairs)
            }
        }
        return best?.takeIf { alternative * 5 < it.inliers * 4 }
    }

    private fun associate(
        a: List<Star>, b: List<Star>, s: Double, tx: Double, ty: Double, pairs: IntArray,
    ): Int {
        // 两端质心都有误差。按平方和折算到新图，且在任一图中搜索半径都小于 5 px。
        val radius2 = minOf(1 + s * s, 24.0, 24.0 * s * s)
        var used = 0
        var count = 0
        for (i in a.indices) {
            val x = a[i].x * s + tx
            val y = a[i].y * s + ty
            pairs[i] = -1
            for (j in b.indices) {
                val dx = b[j].x - x
                val dy = b[j].y - y
                if (dx * dx + dy * dy > radius2) continue
                val bit = 1 shl j
                if (used and bit != 0) return 0
                used = used or bit
                pairs[i] = j
                count++
                break
            }
        }
        return count
    }

    /** 去中心后做等比最小二乘。同时要求较窄方向也能约束倍率，避免一排星掩盖纵向拉伸。 */
    private fun fit(a: List<Star>, b: List<Star>, pairs: IntArray, n: Int): Match? {
        var ax = 0.0
        var ay = 0.0
        var bx = 0.0
        var by = 0.0
        for (i in pairs.indices) {
            val j = pairs[i]
            if (j < 0) continue
            ax += a[i].x
            ay += a[i].y
            bx += b[j].x
            by += b[j].y
        }
        ax /= n
        ay /= n
        bx /= n
        by /= n
        var xx = 0.0
        var xy = 0.0
        var yy = 0.0
        var dot = 0.0
        for (i in pairs.indices) {
            val j = pairs[i]
            if (j < 0) continue
            val x = a[i].x - ax
            val y = a[i].y - ay
            xx += x * x
            xy += x * y
            yy += y * y
            dot += x * (b[j].x - bx) + y * (b[j].y - by)
        }
        val trace = xx + yy
        val minor = (trace - hypot(xx - yy, 2 * xy)) * 0.5
        if (minor < 0.02 * trace) return null
        val s = dot / trace
        if (s !in 0.199999999..5.000000001) return null
        if (minor * minOf(1.0, s * s) < n * 8.0 * 8.0) return null
        var rss = 0.0
        for (i in pairs.indices) {
            val j = pairs[i]
            if (j < 0) continue
            val dx = b[j].x - bx - s * (a[i].x - ax)
            val dy = b[j].y - by - s * (a[i].y - ay)
            rss += dx * dx + dy * dy
        }
        // 绝对误差受两图质心精度限制，且不超过短主轴离散尺度的 2.5%。
        if (rss > 0.6 * 0.6 * n * (1 + s * s) || rss > 0.025 * 0.025 * minor * s * s) return null
        return Match(s.coerceIn(0.2, 5.0), n, sqrt(rss / n))
    }
}
