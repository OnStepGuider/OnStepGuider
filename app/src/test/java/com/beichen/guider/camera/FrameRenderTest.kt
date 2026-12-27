package com.beichen.guider.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRenderTest {
    @Test fun astroPreviewResolvesFaintStarsAtEverySupportedDepth() {
        for (bits in listOf(8, 10, 11, 12, 14, 16)) {
            val step = 1 shl (16 - bits)
            val sky = 32768
            val data = ShortArray(1000) { (sky + (it % 3 - 1) * step).toShort() }
            data[0] = (sky + 9 * step).toShort()
            val range = FrameRender.astroRange(data, data.size, bits)
            assertTrue(range.grey(sky) in 1..60)
            assertTrue(range.grey(sky + 9 * step) - range.grey(sky) >= 100)
            assertEquals(0, range.grey(0))
            assertEquals(255, range.grey(65535))
        }
    }

    @Test fun astroHotPixelsDoNotPumpPreviewGain() {
        val words = ShortArray(10000) { 3200 }
        val base = FrameRender.astroRange(words, words.size, 12)
        for (i in 0..100) words[i] = if (i % 2 == 0) 65520.toShort() else 30000
        assertEquals(base, FrameRender.astroRange(words, words.size, 12))
    }

    @Test fun blankAndClippedFramesStayBlackAndWhite() {
        assertEquals(0, FrameRender.astroRange(ShortArray(100), 100, 12).grey(0))
        assertEquals(255, FrameRender.astroRange(ShortArray(100) { -1 }, 100, 16).grey(65535))
    }

    @Test fun lockedStarCropCanSeeSignalsSmallerThanOnePreviewLevel() {
        val normalized = ShortArray(160 * 120) { 1536 }
        normalized[60 * 160 + 80] = 1760
        val frame = FrameHub.Frame(ByteArray(normalized.size) { 6 }, 160, 120, 0, 1,
            wide = normalized, wideBits = 12)
        val crop = FrameRender.astroPixels(frame, 30, 10, 100, 100)!!
        val full = FrameRender.astroPixels(frame)!!
        assertEquals(full[60 * 160 + 80], crop[50 * 100 + 50])
        assertTrue((crop[5050] and 255) - (crop[0] and 255) > 80)
        assertEquals(null, FrameRender.astroPixels(frame.copy(wide = null)))
    }

    @Test
    fun hotPixelSpikeDoesNotJumpWhitePoint() {
        // 1000 像素里 4 个（<0.5%）或 5 个（正好 0.5%）255 热噪点：白点都应落在背景的下限 60，
        // 不能因热噪点数量跨过 0.5% 阈值从 60 跳到 255（以前 4→5 个热噪点就让整帧显示增益骤降）
        val a = ByteArray(1000) { 20.toByte() }
        for (i in 0 until 4) a[i] = 255.toByte()
        assertEquals(60, FrameRender.autoWhitePoint(a))
        val b = ByteArray(1000) { 20.toByte() }
        for (i in 0 until 5) b[i] = 255.toByte()
        assertEquals(60, FrameRender.autoWhitePoint(b))
    }

    @Test
    fun saturatedPlateauSizeDoesNotChangeWhitePoint() {
        // 同一片星野（2000 像素：1500 个 20、300 个 150 星晕），饱和平台从 8 像素涨到 12 像素
        // （跨过 0.5% = 10 像素阈值）：旧算法白点从 150 跳变到 255，新算法保持 150
        fun scene(plateau: Int): ByteArray {
            val d = ByteArray(2000) { 20.toByte() }
            for (i in 0 until 300) d[i] = 150.toByte()
            for (i in 0 until plateau) d[300 + i] = 255.toByte()
            return d
        }
        assertEquals(150, FrameRender.autoWhitePoint(scene(8)))
        assertEquals(150, FrameRender.autoWhitePoint(scene(12)))
    }

    @Test
    fun whitePointFloorAndPlainFrames() {
        // 均匀暗场：低于下限按 60
        assertEquals(60, FrameRender.autoWhitePoint(ByteArray(100) { 20.toByte() }))
        // 均匀亮场：按自身亮度当白点
        assertEquals(80, FrameRender.autoWhitePoint(ByteArray(100) { 80.toByte() }))
        // 全饱和（过曝）：退回全体统计 → 255
        assertEquals(255, FrameRender.autoWhitePoint(ByteArray(100) { 255.toByte() }))
    }

    @Test
    fun countLimitsSamplingWindow() {
        val data = ByteArray(100) { if (it < 50) 20.toByte() else 200.toByte() }
        assertEquals(60, FrameRender.autoWhitePoint(data, 50))
        assertEquals(200, FrameRender.autoWhitePoint(data, 100))
    }
}
