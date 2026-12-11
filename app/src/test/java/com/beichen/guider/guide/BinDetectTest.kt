package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.*

/**
 * 大分辨率下「检星合并」必须真的管用：同一帧、同一批星，
 * 1×1 在细采样下会漏掉暗星，2×2 应该能把它们捡回来，且 SNR 更高（这是分辨率越小 SNR 越高的反用）。
 */
class BinDetectTest {
    private fun field(w: Int, h: Int, sigmaPx: Double, noiseSigma: Double,
                      stars: List<Triple<Double, Double, Double>>): ByteArray {
        val px = IntArray(w * h)
        val rnd = java.util.Random(20261208)
        for (i in px.indices) px[i] = (30 + rnd.nextGaussian() * noiseSigma).roundToInt()
        for ((nx, ny, flux) in stars) {
            val cx = nx * w
            val cy = ny * h
            val amp = flux / (2 * PI * sigmaPx * sigmaPx)
            val x0 = max(0, (cx - 4 * sigmaPx).toInt())
            val x1 = min(w - 1, (cx + 4 * sigmaPx).toInt())
            val y0 = max(0, (cy - 4 * sigmaPx).toInt())
            val y1 = min(h - 1, (cy + 4 * sigmaPx).toInt())
            for (y in y0..y1) for (x in x0..x1) {
                val d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                px[y * w + x] = min(255, px[y * w + x] + (amp * exp(-d2 / (2 * sigmaPx * sigmaPx))).roundToInt())
            }
        }
        return ByteArray(w * h) { px[it].toByte() }
    }

    @Test
    fun binRecoversStarsAtHighResolution() {
        val w = 1280
        val h = 960
        // 三颗不同亮度的星，PSF σ=3px（1280 下属于细采样），背景噪声 2.5 ADU
        val stars = listOf(Triple(0.30, 0.35, 600.0), Triple(0.65, 0.60, 400.0), Triple(0.50, 0.75, 250.0))
        val frame = FrameHub.Frame(field(w, h, 3.0, 2.5, stars), w, h, 0L, 1L)

        fun find(bin: Int): List<Star> {
            val d = StarDetector()
            d.minSnr = 1.0
            return d.detect(frame, 12, 0, 0, -1, -1, bin)
        }

        val b1 = find(1)
        val b2 = find(2)
        assertTrue("2×2 合并后的检出数应多于 1×1（实际 ${b2.size} vs ${b1.size}）", b2.size > b1.size)
        assertTrue("2×2 合并后至少能检出两颗", b2.size >= 2)
        // 同一颗星（归一化 x≈0.30）坐标要能对回原帧，误差在合并格之内
        val left = b2.minByOrNull { it.x }!!
        assertEquals(0.30 * w, left.x, 4.0)
        // 合并后 SNR 应当明显更高（噪声降到 1/2）
        assertTrue("合并后 SNR 应更高（${left.snr}）", left.snr > 10.0)
    }

    /**
     * HFD 门槛必须随分辨率折算：1920×1080 上同一颗星占的像素是 640×480 的 3 倍，
     * HFD 也约 3 倍。若还按 640 口径的 1.5–10 px 判，全被上限砍掉 —— 这正是
     * 「大分辨率下自动选星找不到星」的直接原因。
     */
    @Test
    fun hfdLimitScalesWithResolution() {
        val w = 1920
        val h = 1080
        // σ=7px：HFD 约 16px，超过 640 口径上限 10，但在 1920 上完全正常
        val stars = listOf(Triple(0.25, 0.30, 6000.0), Triple(0.70, 0.65, 5000.0))
        val frame = FrameHub.Frame(field(w, h, 7.0, 2.5, stars), w, h, 0L, 1L)
        val d = StarDetector()
        d.minSnr = 1.0
        val res = d.detect(frame)
        assertTrue("1920×1080 上 HFD≈16px 的星应当被检出（实际 ${res.size} 颗）", res.size >= 2)
        val left = res.minByOrNull { it.x }!!
        assertEquals(0.25 * w, left.x, 10.0)
        assertTrue("HFD 应在折算后的上限内：${left.hfd}", left.hfd < 10 * 2.6)
        // 光圈也要按分辨率放大，否则 7px 光圈把 σ=7px 的星拦腰截断：mass 只剩一小块、SNR 掉到 30 上下。
        // 折算后同一颗星应是 SNR 90 量级。这条是「大分辨率下 SNR 低」的直接护栏。
        assertTrue("SNR 应随光圈折算到位（实际 ${left.snr}）", left.snr > 60)
    }
}
