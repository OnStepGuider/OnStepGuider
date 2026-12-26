package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlin.math.exp
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Same full-frame upper median as PHD2 usImage::CalcStats, independent of the histogram implementation. */
class DarkFramePedestalTest {
    private val dm = DarkFrameManager
    private val w = 160
    private val h = 120
    private val formats = listOf(0, 8, 10, 12, 14, 16) // Y8 and five left-aligned RAW formats.

    @After fun reset() = dm.clearCurrent()

    private fun frame(bits: Int, values: IntArray): FrameHub.Frame {
        val data = ByteArray(values.size) { (if (bits == 0) values[it] else values[it] ushr 8).toByte() }
        return FrameHub.Frame(data, w, h, 0, 1, wideBits = bits,
            wide = if (bits == 0) null else ShortArray(values.size) { values[it].toShort() })
    }

    private fun install(bits: Int, pixels: IntArray): DarkFrameManager.Key {
        val data = if (bits == 0) ByteArray(pixels.size) { pixels[it].toByte() }
        else ByteArray(2 * pixels.size) { (pixels[it / 2] ushr (it % 2 * 8)).toByte() }
        val dark = DarkFrameManager.MasterDark(w, h, 1000, 20, 1, 5, data, 0L, wideBits = bits)
        dm.setCurrent(dark)
        return dark.key
    }

    @Test fun darkerLightFramePreservesFaintStarAndRemovesFixedPattern() {
        for (bits in formats) {
            val unit = if (bits == 0) 1 else 256
            val fixed = IntArray(w * h) { if (it == 50 * w + 20) 120 else it % 3 }
            val key = install(bits, IntArray(w * h) { (60 + fixed[it]) * unit })
            val values = IntArray(w * h) {
                val dx = it % w - 84.25
                val dy = it / w - 58.4
                val star = (18 * exp(-(dx * dx + dy * dy) / 5.4)).roundToInt()
                (20 + fixed[it] + star) * unit
            }
            val raw = frame(bits, values)
            val corrected = dm.apply(raw, key)
            val stars = StarDetector().detect(corrected)
            assertEquals("bits=$bits, stars=$stars", 1, stars.size)
            assertEquals(84.25, stars.single().x, 0.1)
            assertEquals(58.4, stars.single().y, 0.1)
            assertFalse(stars.single().saturated)
            assertEquals(0, corrected.data[50 * w + 20].toInt())
            assertArrayEquals(frame(bits, values).data, raw.data)
            if (bits == 0) assertSame(raw.data, corrected.sourceLuma) else {
                assertSame(raw.wide, corrected.sourceWide)
                assertArrayEquals(frame(bits, values).wide, raw.wide)
            }
        }
    }

    @Test fun matchesSortedReferenceAcrossUnsignedRangeWithoutWrappingOrLosingLowBits() {
        for (bits in formats) {
            val rng = java.util.Random(2614L + bits)
            val step = if (bits == 0) 1 else 1 shl (16 - bits)
            val max = if (bits == 0) 255 else 65535
            val half = (max + 1) / (2 * step)
            val dark = IntArray(w * h) { (half + rng.nextInt(half)) * step }
            dark[0] = 0
            dark[1] = (2 * half - 1) * step
            val key = install(bits, dark)
            for (offset in listOf(0, half)) {
                val light = IntArray(w * h) { (offset + rng.nextInt(half)) * step }
                light[0] = (2 * half - 1) * step
                light[1] = 0
                val pedestal = (dark.sortedArray()[dark.size / 2] - light.sortedArray()[light.size / 2]).coerceAtLeast(0)
                val expected = IntArray(w * h) { (light[it] + pedestal - dark[it]).coerceIn(0, max) }
                val result = dm.apply(frame(bits, light), key)
                assertArrayEquals("bits=$bits", frame(bits, expected).data, result.data)
                if (bits != 0) assertArrayEquals("bits=$bits", frame(bits, expected).wide, result.wide)
            }
        }
    }

    @Test fun nv21MedianAndCorrectionUseOnlyLumaInBothEntrypoints() {
        val n = w * h
        val key = install(0, IntArray(n) { if (it < n / 2) 42 else 48 })
        val nv21 = ByteArray(n + n / 2) { when {
            it < n * 5 / 8 -> 20
            it < n -> 72
            else -> 120
        } }
        val expected = nv21.copyOf()
        for (i in 0 until n) expected[i] = when {
            i < n / 2 -> 6
            i < n * 5 / 8 -> 0
            else -> 52
        }
        val source = nv21.copyOf()
        assertArrayEquals(expected, dm.apply(nv21, w, h, 1000, 20, 1))
        val raw = FrameHub.Frame(nv21, w, h, 0, 1)
        assertArrayEquals(expected, dm.apply(raw, key).data)
        assertArrayEquals(source, nv21)
    }

    @Test fun pedestalCannotMakeRawStarSaturatedOrHideActualClipping() {
        for (bits in formats) {
            val unit = if (bits == 0) 1 else 256
            val max = if (bits == 0) 255 else (1 shl bits) - 1
            val step = if (bits == 0) 1 else 1 shl (16 - bits)
            val center = 60 * w + 80
            for (clipped in listOf(false, true)) {
                val peak = if (clipped) max * step else 240 * unit
                val light = IntArray(w * h) {
                    val x = it % w - 80
                    val y = it / w - 60
                    (20 + (peak / unit - 20) * exp(-(x * x + y * y) / 6.48)).roundToInt() * unit
                }
                light[center] = peak
                val dark = IntArray(w * h) { 60 * unit }
                if (!clipped) dark[center] = 25 * unit
                val corrected = dm.apply(frame(bits, light), install(bits, dark))
                val star = StarDetector().detect(corrected).single()
                assertEquals(StarPeak(peak / step, max), star.sourcePeak)
                assertEquals("bits=$bits, star=$star", clipped, star.saturated)
                assertEquals(if (clipped) 235 else 255, corrected.data[center].toInt() and 255)
            }
        }
    }
}
