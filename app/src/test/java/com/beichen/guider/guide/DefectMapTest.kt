package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcDenoise
import com.beichen.guider.util.Prefs
import java.util.concurrent.Executor
import kotlin.math.exp
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class DefectMapTest {
    private val key = DarkFrameManager.Key(160, 120, 2000, 20, 1, 0, "usb-A", "guide")
    private val i = key.width * 60 + 80
    private fun map(k: DarkFrameManager.Key = key, hot: IntArray = intArrayOf(i), cold: IntArray = intArrayOf()) =
        DefectMap(k, hot, cold, 10, 10, 1L)

    @Test fun repeatedCorrectionDoesNotChangeTheSourceOrChromaAndIgnoresBadNeighbours() {
        val k = key.copy(width = 5, height = 5)
        val bytes = ByteArray(37) { (it + 10).toByte() }
        val dark = map(k, intArrayOf(0, 11, 12, 13), intArrayOf(1, 24))
        for (p in dark.hot) bytes[p] = 255.toByte()
        for (p in dark.cold) bytes[p] = 0
        val raw = FrameHub.Frame(bytes, 5, 5, 0L, 4L, darkSource = k.darkSource)
        val snapshot = bytes.clone()
        val result = dark.correct(raw, k)
        assertArrayEquals(snapshot, raw.data)
        assertEquals(15, result.data[0].toInt()) // 15,16 的均值向下取整
        assertEquals(22, result.data[12].toInt())
        assertEquals(29, result.data[24].toInt())
        for (p in bytes.indices) if (p !in dark.hot && p !in dark.cold)
            assertEquals(snapshot[p], result.data[p])
        assertArrayEquals(result.data, dark.correct(raw, k).data)
    }

    @Test fun aMovingStarCanCrossAHotPixelWithoutBeingMarkedAsClipped() {
        for (bits in listOf(0, 8, 10, 12, 14, 16)) {
            val k = key.copy(wideBits = bits)
            val dark = map(k, cold = intArrayOf(i + k.width * 2))
            val detector = StarDetector()
            val step = if (bits == 0) 1 else 1 shl (16 - bits)
            val max = if (bits == 0) 255 else (1 shl bits) - 1
            for (dx in -4..4) {
                val cx = 80.35 + dx
                val cy = 60.25
                val raw = IntArray(k.width * k.height) {
                    val x = it % k.width - cx
                    val y = it / k.width - cy
                    ((0.05 + 0.65 * exp(-(x*x + y*y)/6.48)) * max).roundToInt() * step
                }
                raw[i] = max * step
                raw[i + k.width * 2] = 0
                val wide = if (bits != 0) ShortArray(raw.size) { raw[it].toShort() } else null
                val data = ByteArray(raw.size) { (raw[it] ushr if (bits == 0) 0 else 8).toByte() }
                val light = FrameHub.Frame(data, k.width, k.height, 0, 1, wide = wide, wideBits = bits,
                    darkSource = k.darkSource, sourceWide = wide?.clone(), sourceLuma = if (wide == null) data else null)
                if (dx == 0) assertTrue(detector.detect(light).single().saturated)
                val corrected = dark.correct(light, k.copy(exposureMs = 500, gain = 50))
                val star = detector.detect(corrected).single()
                val context = "bits=$bits dx=$dx star=$star"
                assertFalse(context, star.saturated)
                assertEquals(context, cx, star.x, 0.18)
                assertEquals(context, cy, star.y, 0.18)
                if (wide != null) {
                    assertEquals(max * step, wide[i].toInt() and 65535)
                    assertEquals(corrected.wide!![i].toInt() ushr 8 and 255, corrected.data[i].toInt() and 255)
                    assertEquals(wide[i - 1], corrected.wide!![i - 1])
                }
                // 真正过曝的正常像素不能被缺陷图掩盖。
                if (dx == 0) {
                    if (wide == null) data[i + 1] = 255.toByte()
                    else light.sourceWide!![i + 1] = (max * step).toShort()
                    assertTrue(context, detector.detect(dark.correct(light, k)).single().saturated)
                }
            }
        }
    }

    @Test fun mismatchedOrTruncatedFrameCannotUseTheMap() {
        val light = FrameHub.Frame(ByteArray(160 * 120), 160, 120, 0, 0, darkSource = key.darkSource)
        val dark = map()
        for (other in listOf(key.copy(darkSource = "usb-B"), key.copy(profile = "other"), key.copy(width = 161),
            key.copy(height = 121), key.copy(wideBits = 12), key.copy(bin = 2))) {
            assertFalse(dark.matches(other))
            assertSame(light, dark.correct(light, other))
        }
        for (other in listOf(light.copy(data = ByteArray(8)), light.copy(width = 159), light.copy(darkSource = "other")))
            assertSame(other, dark.correct(other, key))
        for (bad in listOf(intArrayOf(-1), intArrayOf(19200), intArrayOf(3, 2), intArrayOf(3, 3)))
            assertThrows(IllegalArgumentException::class.java) { map(key, bad) }
        assertThrows(IllegalArgumentException::class.java) { map(key, intArrayOf(5), intArrayOf(5)) }
    }

    @Test fun uvcMedianCannotReintroduceAnUncorrectedPeakAndRawDarksBypassTheMap() {
        val k = key.copy(width = 5, height = 5)
        val input = FrameHub.UvcInput(Executor { it.run() }, k.darkSource)
        val bytes = ByteArray(25) { 32 }.apply { this[12] = 255.toByte() }
        val dark = map(k, intArrayOf(12))
        val options = UvcDenoise(frames = 1, median = true)
        FrameHub.resetGateStateForTest()
        try {
            FrameHub.framePreprocess = { dark.correct(it, k) }
            FrameHub.configureUvc(options)
            input.push(bytes, 5, 5) { true }
            val first = checkNotNull(FrameHub.latest)
            assertEquals(32, first.data[12].toInt())
            assertEquals(32, first.sourceLuma!![12].toInt())
            FrameHub.configureUvc(options, rawDark = true)
            input.push(bytes, 5, 5) { true }
            assertEquals(255, FrameHub.latest!!.data[12].toInt() and 255)
        } finally {
            FrameHub.framePreprocess = null
            FrameHub.configureUvc(UvcDenoise())
            FrameHub.resetGateStateForTest()
        }
    }

    @Test fun darkLibraryAndMapAreMutuallyExclusiveAcrossRestarts() {
        val storage = GuideTestSettings()
        val prefs = Prefs(storage)
        assertFalse(prefs.defectMapEnabled)
        prefs.darkEnabled = true
        prefs.defectMapEnabled = true
        assertTrue(Prefs(storage).defectMapEnabled)
        assertFalse(Prefs(storage).darkEnabled)
        prefs.darkEnabled = true
        assertFalse(Prefs(storage).defectMapEnabled)
        assertTrue(Prefs(storage).darkEnabled)
    }
}
