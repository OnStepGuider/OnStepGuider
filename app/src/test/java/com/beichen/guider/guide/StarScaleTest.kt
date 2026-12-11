package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 同一片天空、同一支镜子，只换相机分辨率，检出的星数应该一样。
 *
 * 造两块场：640×480 上星点 σ=2.4px、320×240 上 σ=1.2px，总光量相同（低分辨率每像素亮 4 倍、
 * 背景噪声按 2×2 平均降到 1/2×）——这就是相机内部 downscale / 2×2 binning 的实际效果。
 *
 * 为什么要这么测：以前 App 里有两处判据是「跟着分辨率变」的绝对值——
 * 1) 候选峰下限 minPeak = 10（8 位 ADU）。同样的星光在高分辨率摊到 4 倍像素上，峰值只剩 1/4，
 *    于是「分辨率越高，暗星越检不出来」；
 * 2) σ 用 (p84-p16)/2 估。星点只会抬高高端的 p84，分辨率越高星点占的像素越多、p84 抬得越狠，
 *    σ 被算大 → 门槛变高 → 又少一批星。
 * 现在 σ 只用下半边（p50-p16）估、minPeak 默认 0（只按 5σ 定门槛），这条测试就是防止它们回来。
 */
class StarScaleTest {

    /** 按「归一化坐标 + 总光量」放星：分辨率变了，星的位置和总亮度都保持原样 */
    private fun field(
        w: Int,
        h: Int,
        sigmaPx: Double,
        noiseSigma: Double,
        stars: List<Triple<Double, Double, Double>>, // nx, ny, 总光量(ADU)
    ): FrameHub.Frame {
        val rnd = Random(20261208)
        val bg = 20.0
        val data = ByteArray(w * h)
        for (i in data.indices) {
            // 三段均匀分布求和 ≈ 高斯，够用且可复现
            val g = (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * 2.0
            data[i] = (bg + g * noiseSigma).roundToInt().coerceIn(0, 255).toByte()
        }
        val norm = 2.0 * Math.PI * sigmaPx * sigmaPx
        for ((nx, ny, flux) in stars) {
            val sx = nx * w
            val sy = ny * h
            val amp = flux / norm
            val r = (sigmaPx * 4).toInt() + 1
            for (y in (sy.toInt() - r)..(sy.toInt() + r)) {
                if (y < 0 || y >= h) continue
                for (x in (sx.toInt() - r)..(sx.toInt() + r)) {
                    if (x < 0 || x >= w) continue
                    val dx = x - sx
                    val dy = y - sy
                    val idx = y * w + x
                    data[idx] = (data[idx].toInt() + amp * exp(-(dx * dx + dy * dy) / (2.0 * sigmaPx * sigmaPx)))
                        .roundToInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return FrameHub.Frame(data, w, h, 0L, 1L)
    }

    @Test
    fun sameFieldSameStarCountAcrossResolution() {
        // 三颗星，总光量固定；峰值都控在 255 以内，避免饱和把低分辨率那一侧的星压扁
        val sky = listOf(
            Triple(0.30, 0.25, 1600.0),
            Triple(0.60, 0.55, 1200.0),
            Triple(0.42, 0.72, 800.0),
        )
        val hi = StarDetector().detect(field(640, 480, 2.4, 2.5, sky), 12)
        val lo = StarDetector().detect(field(320, 240, 1.2, 1.25, sky), 12)

        assertEquals("两种分辨率应该检出同样多的星：细采样 ${hi.size}，粗采样 ${lo.size}", hi.size, lo.size)
        assertTrue("高分辨率一颗都检不到，说明门槛又变回绝对值了", hi.size >= 3)

        // 位置换算回归一化坐标应该对得上，跟分辨率无关
        val a = hi.minByOrNull { it.x }!!
        val b = lo.minByOrNull { it.x }!!
        assertEquals(0.30, a.x / 640.0, 0.02)
        assertEquals(0.30, b.x / 320.0, 0.02)
    }
}
