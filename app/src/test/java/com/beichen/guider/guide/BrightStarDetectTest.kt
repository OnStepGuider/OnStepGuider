package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 饱和亮星回归测试：8 位输出里亮星核心被削平成一片 255 的平台。
 *
 * 修复前的两个故障（对应现场「自动选星不选亮星 / 手动点亮星没反应」）：
 *  1. 平台像素在 3×3 平滑后全都相等、并列成为候选峰：占满 160 个候选名额后，其他星一颗都测不到
 *     （平台 >160 像素时整帧 detect 直接返回 0 颗星）；
 *  2. findStar 的环形背景落在平台里（mean=255、σ=0 → mass=0 → 返回 null），所以手动点它只能得到
 *     「这一带几乎只有背景噪声」；同时饱和星的 HFD 天然偏大，被 MaxHFD 过滤出检出列表。
 */
class BrightStarDetectTest {

    private fun frame(
        w: Int, h: Int, bg: Int,
        stars: List<Triple<Double, Double, Double>>,
        sigma: Double,
    ): FrameHub.Frame {
        val data = ByteArray(w * h)
        for (i in data.indices) data[i] = bg.toByte()
        for ((sx, sy, amp) in stars) {
            val rad = (sigma * 8).toInt().coerceAtLeast(12)
            for (y in (sy.toInt() - rad)..(sy.toInt() + rad)) {
                if (y < 0 || y >= h) continue
                for (x in (sx.toInt() - rad)..(sx.toInt() + rad)) {
                    if (x < 0 || x >= w) continue
                    val dx = x - sx
                    val dy = y - sy
                    val v = bg + amp * exp(-(dx * dx + dy * dy) / (2.0 * sigma * sigma))
                    val idx = y * w + x
                    val old = data[idx].toInt() and 0xFF
                    data[idx] = maxOf(old, v.roundToInt().coerceIn(0, 255)).toByte()
                }
            }
        }
        return FrameHub.Frame(data, w, h, 0L, 1L)
    }

    private fun detector() = StarDetector().apply {
        minSnr = 6.0
        minHfd = 1.5
        maxHfd = 10.0
    }

    private fun countSaturated(f: FrameHub.Frame): Int =
        f.data.count { (it.toInt() and 0xFF) >= 250 }

    @Test
    fun hugeSaturatedStarDoesNotStarveOtherStars() {
        // 强饱和亮星：949 个饱和像素（>160，修复前整帧 detect 返回 0 颗星）
        val f = frame(
            640, 480, 20,
            listOf(
                Triple(320.0, 240.0, 100000.0),
                Triple(450.0, 120.0, 150.0),
                Triple(180.0, 330.0, 90.0),
                Triple(520.0, 350.0, 60.0),
            ),
            sigma = 5.0,
        )
        assertTrue("测试帧饱和像素应超过 160（实际 ${countSaturated(f)}）", countSaturated(f) > 160)
        val stars = detector().detect(f, 12)
        // 三颗普通星全部检出且位置准确
        for ((x, y) in listOf(450.0 to 120.0, 180.0 to 330.0, 520.0 to 350.0)) {
            assertTrue(
                "普通星 ($x, $y) 应被检出",
                stars.any { hypot(it.x - x, it.y - y) < 1.0 && !it.saturated }
            )
        }
        // 亮星本身也检出了，但不被当成普通星（标 saturated），位置在平台中心
        val bright = stars.firstOrNull { it.saturated }
        assertNotNull("饱和亮星应能被检出", bright)
        assertEquals(320.0, bright!!.x, 1.5)
        assertEquals(240.0, bright.y, 1.5)
    }

    @Test
    fun saturatedStarIsMeasuredAtPlateauCenter() {
        val f = frame(
            640, 480, 20,
            listOf(
                Triple(320.0, 240.0, 100000.0),
                Triple(450.0, 120.0, 150.0),
            ),
            sigma = 5.0,
        )
        val det = detector()
        // 手动点在压平的平台上任意位置，都应量到平台中心的同一颗星
        val m = det.measureAt(f, 320.0, 240.0)
        assertNotNull("手动点饱和亮星不能再返回 null", m)
        assertTrue(m!!.saturated)
        assertEquals(320.0, m.x, 1.0)
        assertEquals(240.0, m.y, 1.0)
        assertTrue("SNR 应很高（实际 ${m.snr}）", m.snr > 50.0)
        val m2 = det.measureAt(f, 322.0, 239.0)
        assertNotNull(m2)
        assertEquals(m.x, m2!!.x, 0.6)
        assertEquals(m.y, m2.y, 0.6)
    }

    @Test
    fun moderatelySaturatedStarKeepsAccurateCenterAndIsNotFilteredByHfd() {
        // 峰值饱和但平台不大：HFD 约 6，远小于上限；以前也能量到，但必须仍是饱和星
        val f = frame(
            640, 480, 20,
            listOf(
                Triple(320.0, 240.0, 700.0),
                Triple(450.0, 120.0, 150.0),
            ),
            sigma = 2.2,
        )
        val stars = detector().detect(f, 12)
        val bright = stars.firstOrNull { hypot(it.x - 320.0, it.y - 240.0) < 1.5 && it.saturated }
        assertNotNull("饱和亮星应在检出列表里", bright)
        val m = detector().measureAt(f, 320.0, 240.0)
        assertNotNull(m)
        assertEquals(320.0, m!!.x, 1.0)
        assertEquals(240.0, m.y, 1.0)
    }

    @Test
    fun bloatedSaturatedStarStaysInDetectedListForGuiding() {
        // σ=3 的饱和星实测 HFD≈12 > 默认 MaxHFD 10，但属于「饱和星放宽」范围：
        // 不放进检出列表的话，手动锁上它后导星每帧都会丢星
        val f = frame(
            640, 480, 20,
            listOf(
                Triple(320.0, 240.0, 6000.0),
                Triple(450.0, 120.0, 150.0),
            ),
            sigma = 3.0,
        )
        val stars = detector().detect(f, 12)
        val bright = stars.firstOrNull { hypot(it.x - 320.0, it.y - 240.0) < 1.5 && it.saturated }
        assertNotNull("HFD 偏大的饱和亮星应保留在检出列表里", bright)
        assertTrue("其 HFD 应大于普通星（实际 ${bright!!.hfd}）", bright.hfd > 8.0)
    }

    @Test
    fun giantOverexposedBlobIsStillRejected() {
        // 整片过曝（半径 > 40px 的 255 区域，例如强反光/月亮边缘）：HFD 超出饱和星放宽上限，不进检出列表
        val data = ByteArray(640 * 480) { 20.toByte() }
        for (y in 200..280) for (x in 280..360) data[y * 640 + x] = 255.toByte() // 81×81 方块
        val f = FrameHub.Frame(data, 640, 480, 0L, 1L)
        val stars = detector().detect(f, 12)
        assertTrue("整片过曝的方块不应被当成星点检出", stars.none { it.saturated && it.hfd > 28.0 })
        assertFalse(stars.any { hypot(it.x - 320.0, it.y - 240.0) < 20.0 })
    }
}
