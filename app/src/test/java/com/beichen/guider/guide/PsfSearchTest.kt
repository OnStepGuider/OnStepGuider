package com.beichen.guider.guide

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.sqrt

/** 用逐像素、逐窗口的直接实现核对滚动行缓存，包含非整除尺寸和最后三个裁切窗口。 */
class PsfSearchTest {
    @Test fun rollingRowsMatchDirectMedianConvolutionAndLocalNormalization() {
        val w = 119
        val h = 101
        val rng = Random(474)
        val pixels = IntArray(w * h) { rng.nextInt(30_000) }
        // 即使 4× 合并后也有明确的局部极大值，避免两边都没有峰而空跑。
        for (y in 47..53) for (x in 55..61) pixels[y * w + x] = 65_535 - rng.nextInt(2000)
        for (bin in 1..4) for (roi in listOf(PsfSearch.Bounds(0, 0, w, h), PsfSearch.Bounds(14, 9, 107, 94))) {
            val expected = direct(pixels, w, h, bin, roi)
            val actual = PsfSearch.peaks(pixels, w, h, roi, bin)
            assertEquals("bin=$bin roi=$roi", expected.size, actual.size)
            assertTrue("bin=$bin roi=$roi", actual.isNotEmpty())
            for ((a, b) in expected.zip(actual)) {
                assertEquals(a.x, b.x)
                assertEquals(a.y, b.y)
                assertEquals(a.score, b.score, 2e-5)
            }
        }
    }

    private fun direct(
        p: IntArray, width: Int, height: Int, bin: Int, roi: PsfSearch.Bounds,
    ): List<PsfSearch.Peak> {
        val w = width / bin
        val h = height / bin
        val img = DoubleArray(w * h)
        for (y in roi.top until minOf(h * bin, roi.bottom)) for (x in roi.left until minOf(w * bin, roi.right)) {
            val window = mutableListOf<Int>()
            for (j in y - 1..y + 1) for (i in x - 1..x + 1) {
                if (roi.contains(i.toDouble(), j.toDouble())) window.add(p[j * width + i])
            }
            window.sort()
            img[(y / bin) * w + x / bin] += ((window[(window.size - 1) / 2] + window[window.size / 2]) / 2).toDouble()
        }
        for (i in img.indices) img[i] = (img[i] / (bin * bin)).toFloat().toDouble()
        val weights = mapOf(0 to .906, 1 to .584, 2 to .365, 4 to .117, 5 to .049,
            8 to -.050, 9 to -.064, 10 to -.074)
        val response = DoubleArray(w * h)
        var sum = 0.0
        var squares = 0.0
        for (y in 4 until h - 4) for (x in 4 until w - 4) {
            var mean = 0.0
            for (j in -4..4) for (i in -4..4) mean += img[(y + j) * w + x + i]
            var value = 0.0
            for (j in -4..4) for (i in -4..4) {
                value += (img[(y + j) * w + x + i] - mean / 81) * (weights[i * i + j * j] ?: -.094)
            }
            response[y * w + x] = value
            sum += value
            squares += value * value
        }
        val n = (w - 8) * (h - 8)
        val sigma = sqrt(squares / n - (sum / n) * (sum / n))
        val result = mutableListOf<PsfSearch.Peak>()
        for (y in 8 until h - 8) outer@ for (x in 8 until w - 8) {
            val peak = response[y * w + x]
            if (peak <= 0.0) continue
            for (j in -4..4) for (i in -4..4) {
                if (response[(y + j) * w + x + i] > peak) continue@outer
            }
            var local = 0.0
            var count = 0
            for (j in y - 7..y + 7) for (i in x - 7..x + 7) {
                if (i in 4 until w - 4 && j in 4 until h - 4) {
                    local += response[j * w + i]
                    count++
                }
            }
            val score = (peak - local / count) / sigma
            if (score >= .1) result.add(PsfSearch.Peak(x * bin + bin / 2, y * bin + bin / 2, score))
        }
        return result.sortedByDescending { it.score }.take(100)
    }
}
