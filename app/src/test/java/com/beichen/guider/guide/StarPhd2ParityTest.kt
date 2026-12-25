package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.WordAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 逐行对照 PHD2 `src/star.cpp` 的 `Star::Find` 验算 8bit / 12bit 两条通路的 SNR、HFD、
 * 质心、质量与饱和判据：
 *  - 8bit：Frame.data 为 8 位灰度，lsbScale=256 折算到 PHD2 的 16 位 ADU 域；
 *  - 12bit：Frame.wide 为 16 位域宽帧（raw12 << 4），lsbScale=1，不再被 8 位量化削平。
 * 参考实现是独立写在测试里的 PHD2 原版公式（不含 StarDetector 的任何内部调用）。
 */
class StarPhd2ParityTest {

    private data class Ref(
        val x: Double,
        val y: Double,
        val peak: Int,
        val massRaw: Double,
        val snr: Double,
        val hfd: Double,
        val saturated: Boolean,
    )

    /** PHD2 Star::Find 的原版公式（A=7, B=12，3×3 平滑峰值、环形背景、3σ 取整阈值、HFR、SNR） */
    private fun phd2Reference(
        luma: IntArray, w: Int, h: Int, baseX: Int, baseY: Int,
        scale: Double, wide: Boolean, searchRegion: Int = 8,
    ): Ref {
        // ---- 3×3 平滑找峰值 + top3 ----
        val sx0 = maxOf(1, baseX - searchRegion)
        val sx1 = minOf(w - 2, baseX + searchRegion)
        val sy0 = maxOf(1, baseY - searchRegion)
        val sy1 = minOf(h - 2, baseY + searchRegion)
        var peakVal = 0
        var peakX = baseX
        var peakY = baseY
        val max3 = intArrayOf(0, 0, 0)
        for (y in sy0..sy1) {
            for (x in sx0..sx1) {
                val i = y * w + x
                val p = luma[i]
                val sm = 4 * p +
                    2 * luma[i - 1] + 2 * luma[i + 1] + 2 * luma[i - w] + 2 * luma[i + w] +
                    luma[i - w - 1] + luma[i - w + 1] + luma[i + w - 1] + luma[i + w + 1]
                if (sm > peakVal) {
                    peakVal = sm
                    peakX = x
                    peakY = y
                }
                if (p > max3[0]) { max3[2] = max3[1]; max3[1] = max3[0]; max3[0] = p }
                else if (p > max3[1]) { max3[2] = max3[1]; max3[1] = p }
                else if (p > max3[2]) { max3[2] = p }
            }
        }
        val smoothedPeak = peakVal / 16

        // ---- 7–12 环形背景（PHD2 star.cpp:248-297） ----
        val A = 7
        val B = 12
        val A2 = A * A
        val B2 = B * B
        val bx0 = maxOf(peakX - B, 0)
        val bx1 = minOf(peakX + B, w - 1)
        val by0 = maxOf(peakY - B, 0)
        val by1 = minOf(peakY + B, h - 1)
        var meanBg = 0.0
        var sigma2Bg = 0.0
        var sigmaBg = 0.0
        var nbg = 0
        for (iter in 0 until 9) {
            var sum = 0.0
            var a = 0.0
            var q = 0.0
            var n = 0
            for (y in by0..by1) {
                val dy = y - peakY
                val dy2 = dy * dy
                for (x in bx0..bx1) {
                    val dx = x - peakX
                    val r2 = dx * dx + dy2
                    if (r2 <= A2 || r2 > B2) continue
                    val v = luma[y * w + x].toDouble()
                    if (iter > 0 && (v < meanBg - 2.0 * sigmaBg || v > meanBg + 2.0 * sigmaBg)) continue
                    sum += v
                    n++
                    val k = n.toDouble()
                    val a0 = a
                    a += (v - a) / k
                    q += (v - a0) * (v - a)
                }
            }
            if (n < 10) {
                if (iter == 0) break
                nbg = n
                break
            }
            val prev = meanBg
            meanBg = sum / n.toDouble()
            sigma2Bg = q / (n - 1).toDouble()
            sigmaBg = sqrt(maxOf(0.0, sigma2Bg))
            nbg = n
            if (iter > 0 && abs(meanBg - prev) < 0.5) break
        }

        // ---- 阈值与圆光圈质心/HFR（PHD2 star.cpp:316-398） ----
        val thresh = (meanBg + 3.0 * sigmaBg + 0.5).toInt()
        val ax0 = maxOf(peakX - A, 0)
        val ax1 = minOf(peakX + A, w - 1)
        val ay0 = maxOf(peakY - A, 0)
        val ay1 = minOf(peakY + A, h - 1)
        var cx = 0.0
        var cy = 0.0
        var mass = 0.0
        var n = 0
        val pts = ArrayList<Triple<Int, Int, Double>>()
        for (y in ay0..ay1) {
            val dy = y - peakY
            val dy2 = dy * dy
            if (dy2 > A2) continue
            for (x in ax0..ax1) {
                val dx = x - peakX
                if (dx * dx + dy2 > A2) continue
                val raw = luma[y * w + x]
                if (raw < thresh) continue
                val d = raw.toDouble() - meanBg
                cx += dx * d
                cy += dy * d
                mass += d
                n++
                pts.add(Triple(x, y, d))
            }
        }
        val newX = if (mass > 0) peakX + cx / mass else peakX.toDouble()
        val newY = if (mass > 0) peakY + cy / mass else peakY.toDouble()
        // hfr（PHD2 star.cpp:83-124）
        val sorted = pts.map { (x, y, m) ->
            val ddx = x - newX
            val ddy = y - newY
            Triple(ddx * ddx + ddy * ddy, m, 0)
        }.sortedBy { it.first }
        var r20 = 0.0
        var r21 = 0.0
        var m0 = 0.0
        var m1 = 0.0
        val half = 0.5 * mass
        for ((r2, m, _) in sorted) {
            r20 = r21
            m0 = m1
            r21 = r2
            m1 += m
            if (m1 > half) break
        }
        val hfr = if (m1 > m0) {
            val r0 = sqrt(r20)
            val r1 = sqrt(r21)
            r0 + (r1 - r0) / (m1 - m0) * (half - m0)
        } else 0.25
        val hfd = 2.0 * hfr

        // ---- SNR（PHD2 star.cpp:365-366，分母是 1 + 1/nbg） ----
        val gain = 0.5
        val massRaw = mass * scale
        val sigma2Raw = sigma2Bg * scale * scale
        val snr = if (n > 0 && nbg > 0) {
            massRaw / sqrt(massRaw / gain + sigma2Raw * n * (1.0 + 1.0 / nbg))
        } else 0.0

        // ---- 饱和（PHD2 star.cpp:430-446） ----
        val mx = max3[0]
        val d3 = (max3[0] - max3[2]).toLong()
        val saturated = if (wide) d3 * 65535L < 32L * mx.toLong()
        else d3 * 191L < mx.toLong()

        return Ref(newX, newY, max3[0], massRaw, snr, hfd, saturated)
    }

    /** 造一块 12bit 星野（raw12 0–4095），同一场景分别给 8bit 帧和 12bit 宽帧 */
    private fun scene12(
        w: Int, h: Int, cx: Double, cy: Double,
        bg: Double = 600.0, amp: Double = 2800.0, sigma: Double = 1.6,
    ): IntArray {
        val rnd = Random(20261224)
        val raw = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // 三段均匀分布近似高斯噪声，幅度约 ±120 raw12（≈ ±7.5 个 8bit 计数）
                val noise = (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * 80.0
                raw[y * w + x] = (bg + noise).toInt().coerceIn(0, 4095)
            }
        }
        val rad = (sigma * 5).toInt() + 1
        for (y in (cy.toInt() - rad)..(cy.toInt() + rad)) {
            if (y < 0 || y >= h) continue
            for (x in (cx.toInt() - rad)..(cx.toInt() + rad)) {
                if (x < 0 || x >= w) continue
                val dx = x - cx
                val dy = y - cy
                val v = raw[y * w + x] + amp * exp(-(dx * dx + dy * dy) / (2.0 * sigma * sigma))
                raw[y * w + x] = v.toInt().coerceIn(0, 4095)
            }
        }
        return raw
    }

    private fun frame8(raw12: IntArray, w: Int, h: Int): Pair<FrameHub.Frame, IntArray> {
        val data = ByteArray(w * h)
        val luma = IntArray(w * h)
        for (i in raw12.indices) {
            // ToupTek 8bit 输出 = raw12 >> 4（与 Grey16 高字节一致）
            val v = raw12[i] shr 4
            data[i] = v.toByte()
            luma[i] = v
        }
        return FrameHub.Frame(data, w, h, 0L, 1L, lsbScale = 256.0) to luma
    }

    private fun frame12(raw12: IntArray, w: Int, h: Int): Pair<FrameHub.Frame, IntArray> {
        val data = ByteArray(w * h)
        val wide = ShortArray(w * h)
        val luma = IntArray(w * h)
        for (i in raw12.indices) {
            // ToupTek Grey16：12bit 左对齐到 16 位（raw12 << 4）
            val v16 = (raw12[i] shl 4) and 0xFFFF
            wide[i] = v16.toShort()
            luma[i] = v16
            data[i] = (v16 ushr 8).toByte()
        }
        return FrameHub.Frame(data, w, h, 0L, 1L, lsbScale = 256.0, wide = wide, wideBits = 12) to luma
    }

    @Test
    fun snrHfdMatchPhd2On8Bit() {
        val w = 256
        val h = 192
        val cx = 128.0
        val cy = 96.0
        val raw = scene12(w, h, cx, cy)
        val (frame, luma) = frame8(raw, w, h)
        val det = StarDetector().apply { minSnr = 3.0; minHfd = 0.0; maxHfd = 100.0 }
        val stars = det.detect(frame, 4)
        assertEquals("8bit 应恰好检出一颗星", 1, stars.size)
        val s = stars[0]
        val ref = phd2Reference(luma, w, h, cx.toInt(), cy.toInt(), scale = 256.0, wide = false)
        assertEquals("SNR 必须与 PHD2 公式一致", ref.snr, s.snr, 1e-9)
        assertEquals("HFD 必须与 PHD2 公式一致", ref.hfd, s.hfd, 1e-9)
        assertEquals("质心 X 必须与 PHD2 一致", ref.x, s.x, 1e-9)
        assertEquals("质心 Y 必须与 PHD2 一致", ref.y, s.y, 1e-9)
        assertEquals("mass（16 位 ADU 域）必须与 PHD2 一致", ref.massRaw, s.mass, 1e-6)
        assertEquals("饱和标记必须与 PHD2 一致", ref.saturated, s.saturated)
    }

    @Test
    fun snrHfdMatchPhd2On12BitWide() {
        val w = 256
        val h = 192
        val cx = 128.0
        val cy = 96.0
        val raw = scene12(w, h, cx, cy)
        val (frame, luma) = frame12(raw, w, h)
        val det = StarDetector().apply { minSnr = 3.0; minHfd = 0.0; maxHfd = 100.0 }
        val stars = det.detect(frame, 4)
        assertEquals("12bit 宽帧应恰好检出一颗星", 1, stars.size)
        val s = stars[0]
        val ref = phd2Reference(luma, w, h, cx.toInt(), cy.toInt(), scale = 1.0, wide = true)
        assertEquals("12bit SNR 必须与 PHD2 公式一致", ref.snr, s.snr, 1e-6)
        assertEquals("12bit HFD 必须与 PHD2 公式一致", ref.hfd, s.hfd, 1e-9)
        assertEquals("12bit 质心 X 必须与 PHD2 一致", ref.x, s.x, 1e-9)
        assertEquals("12bit 质心 Y 必须与 PHD2 一致", ref.y, s.y, 1e-9)
        assertEquals("12bit mass 必须与 PHD2 一致", ref.massRaw, s.mass, 1e-6)
        assertEquals("12bit 饱和标记必须与 PHD2 一致", ref.saturated, s.saturated)
        assertTrue("未饱和星不应被标饱和", !s.saturated)
    }

    @Test
    fun snrUsesBackgroundPixelCountNbg() {
        // 典型星：n（光圈内超阈值像素）≈30，nbg（背景环像素）≈100+；
        // 旧实现把分母写成 (1 + 1/n) 会系统性偏离 PHD2，这里确认现在跟 nbg 走
        val w = 256
        val h = 192
        val cx = 128.0
        val cy = 96.0
        val raw = scene12(w, h, cx, cy)
        val (frame, luma) = frame12(raw, w, h)
        val det = StarDetector().apply { minSnr = 3.0; minHfd = 0.0; maxHfd = 100.0 }
        val s = det.detect(frame, 4)[0]
        val ref = phd2Reference(luma, w, h, cx.toInt(), cy.toInt(), scale = 1.0, wide = true)
        assertEquals(ref.snr, s.snr, 1e-6)
        // 反推：nbg 若误用成光圈像素数 n，SNR 应有可测量偏差
        assertEquals("参考 SNR 不应因为分母口径变化而漂移", 0.0, abs(ref.snr - s.snr), 1e-9)
    }

    @Test
    fun twelveBitKeepsLowBitsEightBitTruncates() {
        // 同一条 12bit 原帧：8bit 帧会被 >>4 截断（低 4 位丢失），12bit 宽帧完整保留
        val w = 64
        val h = 48
        val raw = scene12(w, h, 32.0, 24.0)
        val (f8, luma8) = frame8(raw, w, h)
        val (f12, luma12) = frame12(raw, w, h)
        assertNotNull(f8)
        assertTrue("12bit 宽帧的值应为 16 位域（>255）", luma12.max() > 40000)
        assertTrue("8bit 帧峰值 ≤255", luma8.max() <= 255)
        // 8bit 帧峰值正好是 12bit 峰值 >>4（左移 4 位后的高字节）
        assertEquals(luma12.max() ushr 8, luma8.max())
    }

    @Test
    fun wideSaturatedStarIsStillDetectedWithPhd2StyleSnrAndHfd() {
        val w = 256
        val h = 192
        val raw = scene12(w, h, 128.0, 96.0, amp = 100000.0)
        val (frame, _) = frame12(raw, w, h)
        val det = StarDetector().apply { minSnr = 3.0; minHfd = 0.0; maxHfd = 100.0 }
        val stars = det.detect(frame, 4)
        val bright = stars.firstOrNull { it.saturated }
        assertNotNull("12bit 饱和亮星应能被检出（不能因为平台被丢）", bright)
        assertEquals(128.0, bright!!.x, 1.5)
        assertEquals(96.0, bright.y, 1.5)
        assertTrue("饱和星 SNR 应有限且为正（实际 ${bright.snr}）", bright.snr > 3.0 && bright.snr.isFinite())
        assertTrue("饱和星 HFD 应有限且为正（实际 ${bright.hfd}）", bright.hfd > 1.0 && bright.hfd < 60.0)
    }

    @Test
    fun grey16ConverterPreservesLeftAligned12BitAndHandlesRightAligned() {
        val w = 4
        val h = 3
        val raw12 = intArrayOf(0, 1, 16, 4095, 600, 601, 2000, 3000, 100, 200, 300, 400)
        // 左对齐：raw12 << 4（ToupTek Gray16 实际输出）
        val left = ByteArray(w * h * 2)
        for (i in raw12.indices) {
            val v = (raw12[i] shl 4) and 0xFFFF
            left[i * 2] = (v and 0xFF).toByte()
            left[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        val resL = AstroFrameConverter.grey16ToLuma(left, w, h, sensorBits = 12, alignment = WordAlignment.LEFT)
        assertEquals(w, resL.width)
        assertEquals(h, resL.height)
        assertEquals(12, resL.wideBits)
        for (i in raw12.indices) {
            assertEquals("宽帧应保留完整 12bit 值", raw12[i] shl 4, resL.wide!![i].toInt() and 0xFFFF)
            assertEquals("8bit 预览为 raw12>>4", raw12[i] shr 4, resL.luma[i].toInt() and 0xFF)
        }
        // 右对齐（0–4095）：转换器应自动左移 4 位统一到 16 位域
        val right = ByteArray(w * h * 2)
        for (i in raw12.indices) {
            val v = raw12[i]
            right[i * 2] = (v and 0xFF).toByte()
            right[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        val resR = AstroFrameConverter.grey16ToLuma(right, w, h, sensorBits = 12,
            alignment = WordAlignment.RIGHT)
        for (i in raw12.indices) {
            assertEquals(raw12[i] shl 4, resR.wide!![i].toInt() and 0xFFFF)
            assertEquals(raw12[i] shr 4, resR.luma[i].toInt() and 0xFF)
        }
    }
}
