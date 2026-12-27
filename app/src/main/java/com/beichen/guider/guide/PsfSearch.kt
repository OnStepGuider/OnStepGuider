/*
 * Kotlin adaptation of PHD2 v2.6.14 star.cpp and image_math.cpp.
 * Copyright (c) 2006-2010 Craig Stark. Copyright (c) 2012 Bret McKee.
 * BSD terms and disclaimer in assets/licenses/THIRD_PARTY_PHD2_AUTOFIND.txt.
 */
package com.beichen.guider.guide

import java.util.PriorityQueue
import kotlin.math.sqrt

/** PHD2 GuideStar::AutoFind 的找峰部分。只缓存 9 行中值图和 15 行卷积图。 */
internal object PsfSearch {
    data class Peak(val x: Int, val y: Int, val score: Double)
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun contains(x: Double, y: Double) = x >= left && x < right && y >= top && y < bottom
    }

    private const val TOP_N = 100
    private const val MIN_SCORE = 0.1
    private val byStrength = compareBy<Peak> { it.score }.thenByDescending { it.y }.thenByDescending { it.x }

    /** 降采样只影响找峰，返回坐标总在原图。全局标准差是正的公共除数，可在保留最高 100 峰后再归一化。 */
    fun peaks(
        pixels: IntArray, width: Int, height: Int, roi: Bounds, bin: Int,
        checkActive: () -> Unit = {},
    ): List<Peak> {
        val w = width / bin
        val h = height / bin
        if (w < 17 || h < 17) return emptyList()
        val rows = Array(9) { FloatArray(w) }
        val response = Array(15) { FloatArray(w) }
        val columns = DoubleArray(w)
        val border = IntArray(6)
        val best = PriorityQueue(TOP_N + 1, byStrength)
        var count = 0
        var mean = 0.0
        var m2 = 0.0
        var next = 8
        for (y in 0 until h) {
            if (y % 16 == 0) checkActive()
            val incoming = rows[y % 9]
            for (x in 0 until w) columns[x] -= incoming[x]
            medianRow(pixels, width, y, bin, roi, incoming, border)
            for (x in 0 until w) columns[x] += incoming[x]
            if (y < 8) continue
            val cy = y - 4
            val out = response[cy % 15]
            convolve(rows, cy, columns, out)
            for (x in 4 until w - 4) {
                val v = out[x].toDouble()
                val delta = v - mean
                mean += delta / ++count
                m2 += delta * (v - mean)
            }
            // 局部均值需要峰上下各 7 行。最后三行的窗口在有效卷积边界裁剪。
            if (cy >= next + 7) scan(response, next++, w, h, bin, best)
        }
        if (m2 <= 0.0) return emptyList()
        while (next < h - 8) scan(response, next++, w, h, bin, best)
        val sigma = sqrt(m2 / count)
        return best.sortedWith(byStrength.reversed()).mapNotNull {
            val score = it.score / sigma
            if (score >= MIN_SCORE) it.copy(score = score.toFloat().toDouble()) else null
        }
    }

    private fun scan(
        rows: Array<FloatArray>, y: Int, w: Int, h: Int, bin: Int, best: PriorityQueue<Peak>,
    ) {
        val row = rows[y % 15]
        val y0 = maxOf(4, y - 7)
        val y1 = minOf(h - 5, y + 7)
        outer@ for (x in 8 until w - 8) {
            val v = row[x]
            if (v <= 0f || row[x - 1] > v || row[x + 1] > v) continue
            for (j in y - 4..y + 4) {
                val r = rows[j % 15]
                for (i in x - 4..x + 4) if (r[i] > v) continue@outer
            }
            val x0 = maxOf(4, x - 7)
            val x1 = minOf(w - 5, x + 7)
            var sum = 0.0
            for (j in y0..y1) {
                val r = rows[j % 15]
                for (i in x0..x1) sum += r[i]
            }
            val intensity = v - sum / ((x1 - x0 + 1) * (y1 - y0 + 1))
            if (intensity <= 0 || (best.size == TOP_N && intensity <= best.peek()!!.score)) continue
            best.add(Peak(x * bin + bin / 2, y * bin + bin / 2, intensity))
            if (best.size > TOP_N) best.remove()
        }
    }

    /** 9×9 PSF 的 9 个同权重区域。滑动列和给出 81 像素总和，最外层 44 个不重复读取。 */
    private fun convolve(rows: Array<FloatArray>, y: Int, columns: DoubleArray, out: FloatArray) {
        val a = rows[(y - 3) % 9]
        val b = rows[(y - 2) % 9]
        val c = rows[(y - 1) % 9]
        val d = rows[y % 9]
        val e = rows[(y + 1) % 9]
        val f = rows[(y + 2) % 9]
        val g = rows[(y + 3) % 9]
        var total = 0.0
        for (x in 0 until 8) total += columns[x]
        for (x in 4 until out.size - 4) {
            total += columns[x + 4]
            val center = d[x]
            val b1 = c[x] + e[x] + d[x + 1] + d[x - 1]
            val b2 = c[x - 1] + c[x + 1] + e[x - 1] + e[x + 1]
            val c1 = b[x] + d[x - 2] + d[x + 2] + f[x]
            val c2 = b[x - 1] + b[x + 1] + c[x - 2] + c[x + 2] + e[x - 2] + e[x + 2] + f[x - 1] + f[x + 1]
            val c3 = b[x - 2] + b[x + 2] + f[x - 2] + f[x + 2]
            val d1 = a[x] + d[x - 3] + d[x + 3] + g[x]
            val d2 = a[x - 1] + a[x + 1] + c[x - 3] + c[x + 3] + e[x - 3] + e[x + 3] + g[x - 1] + g[x + 1]
            val d3 = total - (center + b1 + b2 + c1 + c2 + c3 + d1 + d2)
            val mean = total / 81.0
            out[x] = (0.906 * (center - mean) + 0.584 * (b1 - 4 * mean) + 0.365 * (b2 - 4 * mean) +
                0.117 * (c1 - 4 * mean) + 0.049 * (c2 - 8 * mean) - 0.050 * (c3 - 4 * mean) -
                0.064 * (d1 - 4 * mean) - 0.074 * (d2 - 8 * mean) - 0.094 * (d3 - 44 * mean)).toFloat()
            total -= columns[x - 4]
        }
    }

    private fun medianRow(
        pixels: IntArray, width: Int, row: Int, bin: Int, roi: Bounds, out: FloatArray, border: IntArray,
    ) {
        out.fill(0f)
        val end = minOf(roi.right, out.size * bin)
        for (y in maxOf(roi.top, row * bin) until minOf(roi.bottom, (row + 1) * bin)) {
            val base = y * width
            for (x in roi.left until end) {
                val median = if (x > roi.left && x + 1 < roi.right && y > roi.top && y + 1 < roi.bottom) {
                    median9(pixels, base + x, width)
                } else {
                    // ROI 边角的 4 或 6 个样本，取中间两项的整数平均。
                    var n = 0
                    for (j in maxOf(y - 1, roi.top)..minOf(y + 1, roi.bottom - 1)) {
                        for (i in maxOf(x - 1, roi.left)..minOf(x + 1, roi.right - 1)) {
                            border[n++] = pixels[j * width + i]
                        }
                    }
                    border.sort(0, n)
                    (border[n / 2 - 1] + border[n / 2]) / 2
                }
                out[x / bin] += median.toFloat()
            }
        }
        if (bin > 1) for (x in out.indices) out[x] /= (bin * bin).toFloat()
    }

    /** 三行分别排序，取三个最小值的最大值、三个中值的中值、三个最大值的最小值，再取中值。 */
    private fun median9(p: IntArray, i: Int, w: Int): Int {
        val a = p[i - w - 1]
        val b = p[i - w]
        val c = p[i - w + 1]
        val d = p[i - 1]
        val e = p[i]
        val f = p[i + 1]
        val g = p[i + w - 1]
        val h = p[i + w]
        val j = p[i + w + 1]
        val lo1 = minOf(a, b, c)
        val hi1 = maxOf(a, b, c)
        val lo2 = minOf(d, e, f)
        val hi2 = maxOf(d, e, f)
        val lo3 = minOf(g, h, j)
        val hi3 = maxOf(g, h, j)
        val mid = median3(a + b + c - lo1 - hi1, d + e + f - lo2 - hi2, g + h + j - lo3 - hi3)
        return median3(maxOf(lo1, lo2, lo3), mid, minOf(hi1, hi2, hi3))
    }

    private fun median3(a: Int, b: Int, c: Int) = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
}
