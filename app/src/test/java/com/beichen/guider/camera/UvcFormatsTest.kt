package com.beichen.guider.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UVC 传输格式 / 分辨率候选策略单测：纯逻辑，不依赖相机硬件 */
class UvcFormatsTest {

    private val mjpegSizes = listOf(640 to 480, 1280 to 720, 1920 to 1080)
    private val yuyvSizes = listOf(320 to 240, 640 to 480)

    @Test
    fun autoModePrefersMjpegThenFallsBackToYuyv() {
        assertEquals(
            listOf(UvcFormats.FRAME_MJPEG, UvcFormats.FRAME_YUYV),
            UvcFormats.frameTryOrder(UvcFormats.AUTO),
        )
        assertEquals(
            listOf(UvcFormats.FRAME_MJPEG, UvcFormats.FRAME_YUYV),
            UvcFormats.frameTryOrder(UvcFormats.MJPEG),
        )
        assertEquals(
            listOf(UvcFormats.FRAME_YUYV, UvcFormats.FRAME_MJPEG),
            UvcFormats.frameTryOrder(UvcFormats.YUYV),
        )
    }

    @Test
    fun formatSatisfiedRespectsMode() {
        assertTrue(UvcFormats.formatSatisfied(UvcFormats.AUTO, UvcFormats.FRAME_MJPEG))
        assertTrue(UvcFormats.formatSatisfied(UvcFormats.AUTO, UvcFormats.FRAME_YUYV))
        assertFalse(UvcFormats.formatSatisfied(UvcFormats.AUTO, UvcFormats.FRAME_UNKNOWN))

        assertTrue(UvcFormats.formatSatisfied(UvcFormats.MJPEG, UvcFormats.FRAME_MJPEG))
        assertFalse(UvcFormats.formatSatisfied(UvcFormats.MJPEG, UvcFormats.FRAME_YUYV))

        assertTrue(UvcFormats.formatSatisfied(UvcFormats.YUYV, UvcFormats.FRAME_YUYV))
        assertFalse(UvcFormats.formatSatisfied(UvcFormats.YUYV, UvcFormats.FRAME_MJPEG))
    }

    @Test
    fun sizesForModeFiltersByFormatAndFallsBackToUnion() {
        // 自动 = 两种格式并集（去重、按面积升序）
        assertEquals(
            listOf(320 to 240, 640 to 480, 1280 to 720, 1920 to 1080),
            UvcFormats.sizesForMode(UvcFormats.AUTO, mjpegSizes, yuyvSizes),
        )
        // 仅 MJPEG
        assertEquals(mjpegSizes, UvcFormats.sizesForMode(UvcFormats.MJPEG, mjpegSizes, yuyvSizes))
        // 仅 YUYV
        assertEquals(yuyvSizes, UvcFormats.sizesForMode(UvcFormats.YUYV, mjpegSizes, yuyvSizes))
        // 该格式没有描述符列表时退回并集，而不是给用户空列表
        assertEquals(
            listOf(320 to 240, 640 to 480),
            UvcFormats.sizesForMode(UvcFormats.MJPEG, emptyList(), yuyvSizes),
        )
    }

    @Test
    fun sizeCandidatesKeepSupportedSizeAndPickNearestOtherwise() {
        // 支持的尺寸原样尝试
        assertEquals(
            listOf(640 to 480),
            UvcFormats.sizeCandidates(640, 480, mjpegSizes),
        )
        // 该格式不支持的尺寸 → 取面积最接近的一档（1280×720 比 1920×1080 更接近 1024×768）
        assertEquals(
            listOf(1280 to 720),
            UvcFormats.sizeCandidates(1024, 768, mjpegSizes),
        )
        // 1920×1080 → 1920×1080
        assertEquals(
            listOf(1920 to 1080),
            UvcFormats.sizeCandidates(1920, 1080, mjpegSizes),
        )
        // 描述符没解析出列表时，先试请求尺寸，再给 640×480 / 320×240 两档保底
        assertEquals(
            listOf(800 to 600, 640 to 480, 320 to 240),
            UvcFormats.sizeCandidates(800, 600, emptyList()),
        )
        // V1.5.15 默认 1920×1080：列表缺失时也必须先试 1080p，再退 640×480 / 320×240
        assertEquals(
            listOf(1920 to 1080, 640 to 480, 320 to 240),
            UvcFormats.sizeCandidates(1920, 1080, emptyList()),
        )
    }

    @Test
    fun sizeCandidatesAutoPicksWithin640x480() {
        // 自动：在 ≤640×480 里挑最大的一档
        assertEquals(
            listOf(640 to 480),
            UvcFormats.sizeCandidates(0, 0, mjpegSizes),
        )
        // 只有更小档时，挑其中最大的
        assertEquals(
            listOf(320 to 240),
            UvcFormats.sizeCandidates(0, 0, listOf(320 to 240, 176 to 144)),
        )
        // 全部超过 640×480 → 退回最小的一档，而不是给空
        assertEquals(
            listOf(1280 to 720),
            UvcFormats.sizeCandidates(0, 0, listOf(1920 to 1080, 1280 to 720)),
        )
        // 完全没列表 → 兜底 640×480，再留 320×240 最后一档
        assertEquals(
            listOf(640 to 480, 320 to 240),
            UvcFormats.sizeCandidates(0, 0, emptyList()),
        )
    }

    @Test
    fun labelsAndFallback() {
        assertEquals("MJPEG", UvcFormats.formatLabel(UvcFormats.FRAME_MJPEG))
        assertEquals("YUYV", UvcFormats.formatLabel(UvcFormats.FRAME_YUYV))
        assertEquals("未启动", UvcFormats.formatLabel(UvcFormats.FRAME_UNKNOWN))
        assertEquals("自动", UvcFormats.modeShort(UvcFormats.AUTO))
        assertEquals(UvcFormats.FRAME_YUYV, UvcFormats.fallbackFormat(UvcFormats.FRAME_MJPEG))
        assertEquals(UvcFormats.FRAME_MJPEG, UvcFormats.fallbackFormat(UvcFormats.FRAME_YUYV))
        assertTrue(UvcFormats.allowsFallback(UvcFormats.MJPEG))
    }
}
