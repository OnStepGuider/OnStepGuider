package com.beichen.guider.camera.astro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameBrightnessTest {
    @Test fun recoveryUsesTheSameScaleForBothToupTekAlignments() {
        for (left in listOf(false, true)) {
            val format = toupFormat(true, true, intArrayOf(2, 12, if (left) 1 else 0), 1)
            fun frame(adu: Int): AstroFrameConverter.LumaResult {
                val word = if (left) adu shl 4 else adu
                val raw = ByteArray(16 * 16 * 2) { i ->
                    if (i % 2 == 0) word.toByte() else (word shr 8).toByte()
                }
                return AstroFrameConverter.guideLuma(raw, 16, 16, true, format)
            }
            val baseline = FrameBrightness.measure(frame(256).luma).mean
            assertEquals(16.0, baseline, 0.0)
            assertFalse(FrameBrightness.isDarkRestart(baseline, frame(256)))
            assertTrue(FrameBrightness.isDarkRestart(baseline, frame(48)))
            assertFalse(FrameBrightness.isDarkRestart(2.0, frame(0)))
        }
    }

    @Test fun firstFrameReportIncludesLowBitsAndUnsignedPeaks() {
        val input = ShortArray(100_000) { 1536 }
        input[7999] = 1760
        assertEquals(1536..1760, FrameBrightness.wideRange(input))
        input[13] = 65520.toShort()
        assertEquals(1536..65520, FrameBrightness.wideRange(input))
    }

    @Test fun uniformFrameReportsExactValues() {
        val data = ByteArray(1000) { 42.toByte() }
        val st = FrameBrightness.measure(data)
        assertEquals(1000, st.samples)
        assertEquals(42.0, st.mean, 1e-9)
        assertEquals(42, st.median)
        assertEquals(42, st.p99)
        assertEquals(42, st.max)
    }

    @Test fun meanMedianAndMaxOverMixedFrame() {
        // 1000 像素：900 个 10、100 个 110 → 均值 20，中位 10，最大 110，99% 分位 110
        val data = ByteArray(1000)
        for (i in 0 until 900) data[i] = 10
        for (i in 900 until 1000) data[i] = 110
        val st = FrameBrightness.measure(data)
        assertEquals(20.0, st.mean, 1e-9)
        assertEquals(10, st.median)
        assertEquals(110, st.p99)
        assertEquals(110, st.max)
    }

    @Test fun p99IgnoresSparseHotPixels() {
        // 1000 像素里只有 5 个热噪点（< 1%）→ 99% 分位仍是背景值
        val data = ByteArray(1000) { 12.toByte() }
        for (i in 0 until 5) data[i] = 255.toByte()
        assertEquals(12, FrameBrightness.measure(data).p99)
        // 热噪点超过 1%（11 个）→ 99% 分位被抬到 255（自动拉伸白点会因此突然升高）
        val many = ByteArray(1000) { 12.toByte() }
        for (i in 0 until 11) many[i] = 255.toByte()
        assertEquals(255, FrameBrightness.measure(many).p99)
    }

    @Test fun offsetAndCountRestrictMeasurement() {
        val data = ByteArray(200) { 200.toByte() }
        for (i in 0 until 100) data[i] = 20
        val st = FrameBrightness.measure(data, from = 0, count = 100)
        assertEquals(100, st.samples)
        assertEquals(20.0, st.mean, 1e-9)
        assertEquals(20, st.max)
        val tail = FrameBrightness.measure(data, from = 100, count = 100)
        assertEquals(200, tail.median)
    }

    @Test fun samplingStepKeepsEstimateClose() {
        val data = ByteArray(4096) { if (it % 2 == 0) 10.toByte() else 30.toByte() }
        val full = FrameBrightness.measure(data, step = 1)
        assertEquals(20.0, full.mean, 1e-9)
        val sampled = FrameBrightness.measure(data, step = 4)
        // step=4 只采到偶数下标（值 10），样本数 1024
        assertEquals(1024, sampled.samples)
        assertEquals(10.0, sampled.mean, 1e-9)
    }

    @Test fun emptyOrInvalidInputReturnsEmptyStats() {
        val empty = FrameBrightness.measure(ByteArray(0))
        assertEquals(0, empty.samples)
        assertEquals(0.0, empty.mean, 0.0)
        val beyond = FrameBrightness.measure(byteArrayOf(1, 2, 3), from = 5, count = 10)
        assertEquals(0, beyond.samples)
        assertEquals(0, beyond.max)
    }

    @Test fun changePercentSignedRounding() {
        assertEquals(-30, FrameBrightness.changePercent(20.0, 14.0))
        assertEquals(50, FrameBrightness.changePercent(20.0, 30.0))
        assertEquals(-100, FrameBrightness.changePercent(20.0, 0.0))
        assertEquals(0, FrameBrightness.changePercent(0.0, 5.0))
    }

    @Test fun noticeableShiftDetectsDarkeningAndBrightening() {
        assertTrue(FrameBrightness.isNoticeableShift(20.0, 14.0))   // -30%
        assertFalse(FrameBrightness.isNoticeableShift(20.0, 18.0))  // -10%
        assertTrue(FrameBrightness.isNoticeableShift(20.0, 26.0))   // +30%
        assertTrue(FrameBrightness.isNoticeableShift(20.0, 0.0))    // 变全黑也算
        assertFalse(FrameBrightness.isNoticeableShift(2.0, 0.5))    // 基准太暗不判
        assertTrue(FrameBrightness.isNoticeableShift(20.0, 10.0, thresholdPercent = 50))
        assertFalse(FrameBrightness.isNoticeableShift(20.0, 11.0, thresholdPercent = 50))
    }
}
