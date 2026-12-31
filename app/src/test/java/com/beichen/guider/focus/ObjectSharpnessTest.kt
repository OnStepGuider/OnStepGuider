package com.beichen.guider.focus

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

class ObjectSharpnessTest {
    private val size = 192
    private fun image(w: Int = size, h: Int = size, value: (Int, Int) -> Int) =
        ByteArray(w * h) { value(it % w, it / w).coerceIn(0, 255).toByte() }

    private fun score(data: ByteArray) = ObjectSharpness.measure(data, size, size)
    private val board = image { x, y -> if ((x / 16 + y / 16) % 2 == 0) 200 else 48 }
    private val diagonal = image { x, y -> if (x > y) 200 else 48 }
    private val print = image { x, y ->
        val u = x % 25
        val v = y % 37
        if ((u < 5 && v < 22) || (u < 17 && v < 5) || (u < 18 && v in 17..21)) 48 else 200
    }

    private fun rectangles(): ByteArray {
        val random = Random(119)
        val data = image { _, _ -> 40 }
        repeat(80) {
            val x = random.nextInt(size - 10)
            val y = random.nextInt(size - 10)
            val w = 5 + random.nextInt(45)
            val h = 5 + random.nextInt(45)
            val value = (50 + random.nextInt(160)).toByte()
            for (row in y until minOf(size, y + h)) {
                data.fill(value, row * size + x, row * size + minOf(size, x + w))
            }
        }
        return data
    }

    // 横、纵两次卷积，中间保留浮点值。边界延拓避免引入人工黑边。
    private fun blur(data: ByteArray, sigma: Double): ByteArray {
        if (sigma == 0.0) return data
        val radius = ceil(3 * sigma).toInt()
        val weights = (-radius..radius).map { exp(-it * it / (2 * sigma * sigma)) }
        val sum = weights.sum()
        val row = DoubleArray(data.size)
        for (y in 0 until size) for (x in 0 until size) {
            var value = 0.0
            for (dx in -radius..radius) {
                val i = y * size + (x + dx).coerceIn(0, size - 1)
                value += (data[i].toInt() and 255) * weights[dx + radius]
            }
            row[y * size + x] = value / sum
        }
        return image { x, y ->
            var value = 0.0
            for (dy in -radius..radius) {
                val i = (y + dy).coerceIn(0, size - 1) * size + x
                value += row[i] * weights[dy + radius]
            }
            (value / sum).roundToInt()
        }
    }

    @Test fun blurLowersSharpnessAcrossDifferentShapesAndEdgeOrientations() {
        val scenes = mapOf("棋盘" to board, "斜边" to diagonal, "印刷图案" to print, "矩形" to rectangles())
        for ((name, scene) in scenes) {
            val values = listOf(0.0, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0).map { score(blur(scene, it)) }
            assertTrue("$name $values", values.all { it > 0 && it <= 100 })
            assertTrue("$name $values", values.zipWithNext().all { (a, b) -> a > b })
            assertTrue("$name $values", values.first() > 2 * values.last())
        }
    }

    @Test fun ordinaryGainAndBrightnessChangesPreserveTheScore() {
        val source = blur(print, 1.0)
        val baseline = score(source)
        for ((gain, offset) in listOf(0.60 to 35, 1.10 to 10, 1.0 to -30)) {
            val changed = image { x, y ->
                ((source[y * size + x].toInt() and 255) * gain + offset).roundToInt()
            }
            assertEquals(baseline, score(changed), baseline * 0.08)
        }
    }

    @Test fun independentNoiseAndHotPixelsHaveLittleEffectOnTheScore() {
        val random = Random(548)
        for (sigma in listOf(0.0, 1.0, 2.0, 3.0)) {
            val clean = blur(board, sigma)
            val baseline = score(clean)
            val noisy = image { x, y ->
                val value = clean[y * size + x].toInt() and 255
                if (random.nextDouble() < 0.005) 255 else value + (random.nextGaussian() * 9).roundToInt()
            }
            assertEquals(baseline, score(noisy), 1.0)
        }
    }

    @Test fun rejectsUniformFramesInsufficientContrastAndSmoothIllumination() {
        for (level in listOf(0, 64, 128, 255)) reject(image { _, _ -> level })
        reject(image { x, _ -> x })
        reject(image { x, _ -> if (x % 16 < 8) 130 else 120 })
        assertTrue(reject(image { x, _ -> if (x < 100) 0 else 10 }).contains("暗"))
        assertTrue(reject(image { x, _ -> if (x < 100) 245 else 255 }).contains("曝"))
    }

    @Test fun rejectsGaussianNoiseRandomPixelsAndSparseImpulses() {
        val random = Random(82)
        repeat(8) {
            reject(image { _, _ -> 120 + (random.nextGaussian() * 12).roundToInt() })
            reject(image { _, _ -> random.nextInt(256) })
            reject(image { _, _ -> if (random.nextDouble() < 0.03) 255 else 128 })
        }
    }

    @Test fun onlyFixedCentreIsMeasuredAndSmallerNonSquareFramesAreSupported() {
        val large = image(471, 423) { x, y -> if ((x / 16 + y / 16) % 2 == 0) 200 else 48 }
        val crop = image(384, 384) { x, y -> large[(y + 19) * 471 + x + 43].toInt() and 255 }
        assertEquals(ObjectSharpness.measure(crop, 384, 384), ObjectSharpness.measure(large, 471, 423), 0.0)
        val borderOnly = image(471, 423) { x, y ->
            if (x in 43..426 && y in 19..402) 120 else large[y * 471 + x].toInt() and 255
        }
        reject(borderOnly, 471, 423)
        val small = image(33, 24) { x, _ -> if (x < 16) 180 else 40 }
        assertTrue(ObjectSharpness.measure(small, 33, 24) > 0.0)
    }

    @Test fun rejectsIncompleteAndOverflowingDimensionsBeforeIndexing() {
        reject(ByteArray(31), 16, 16)
        reject(ByteArray(256), 8, 32)
        reject(ByteArray(0), 0, 0)
        reject(ByteArray(1), Int.MAX_VALUE, Int.MAX_VALUE)
    }

    private fun reject(data: ByteArray, w: Int = size, h: Int = size): String {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            ObjectSharpness.measure(data, w, h)
        }
        return requireNotNull(failure.message)
    }
}
