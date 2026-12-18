package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 对照 PHD2 逻辑修复的单元测试：
 *  - 轴变换用 2×2 线性解（非正交轴不串轴）
 *  - FrameHub 脉冲期间暂停发布新帧
 *  - MassChecker 质量突变丢帧
 *  - ZFilter 改等效曝光倍数要重建滤波器
 */
class GuidePHD2AlignmentTest {

    @Test
    fun axisSolveSeparatesNonOrthogonalAxes() {
        val w = doubleArrayOf(1.0, 0.0)
        val n = doubleArrayOf(0.5, 0.8660254037844386)   // 北向偏 30°
        // 真实位移 = +2ms 西向脉冲 + (-1.5ms) 北向脉冲 产生的像素位移
        val a = 2.0
        val b = -1.5
        val ex = a * w[0] + b * n[0]
        val ey = a * w[1] + b * n[1]
        val corr = projectErrorToAxes(w, n, ex, ey, 0.2)
        val raMs = corr[0] / hypot(w[0], w[1])
        val decMs = corr[1] / hypot(n[0], n[1])
        assertEquals("RA 轴应解出 -2ms", -a, raMs, 1e-6)
        assertEquals("DEC 轴应解出 +1.5ms", -b, decMs, 1e-6)
    }

    @Test
    fun axisSolveMatchesOrthogonalCase() {
        val w = doubleArrayOf(0.0, 1.0)
        val n = doubleArrayOf(-1.0, 0.0)
        val corr = projectErrorToAxes(w, n, 2.0, -3.0, 0.2)
        // 轴长都是 1：corr 就是 -ms。e = (2,-3) = (-3)·w + (-2)·n → RA +3ms、Dec +2ms
        assertEquals(3.0, corr[0] / hypot(w[0], w[1]), 1e-9)
        assertEquals(2.0, corr[1] / hypot(n[0], n[1]), 1e-9)
    }

    @Test
    fun axisSolveFallsBackWhenAxesNearlyCollinear() {
        val w = doubleArrayOf(1.0, 0.0)
        val n = doubleArrayOf(0.99, 0.141)              // sinθ ≈ 0.141 < 0.2
        val corr = projectErrorToAxes(w, n, 2.0, -1.0, 0.2)
        assertTrue("退化输入也不能出 NaN", corr[0].isFinite() && corr[1].isFinite())
    }

    @Test
    fun frameHubStopsPublishingWhilePaused() {
        FrameHub.resumePublishing()
        FrameHub.reset()
        try {
            val w = 8
            val h = 8
            FrameHub.push(ByteArray(w * h), w, h)
            val seq1 = FrameHub.latest?.seq ?: 0L
            assertTrue("首帧应已发布", seq1 > 0L)

            FrameHub.pausePublishing()
            Thread.sleep(300)
            FrameHub.push(ByteArray(w * h), w, h)
            FrameHub.push(ByteArray(w * h), w, h)
            assertEquals("暂停期间不应发布新帧", seq1, FrameHub.latest?.seq)

            FrameHub.resumePublishing()
            Thread.sleep(300)
            FrameHub.push(ByteArray(w * h), w, h)
            assertEquals("恢复后应立刻发布新帧", seq1 + 1, FrameHub.latest?.seq)
        } finally {
            FrameHub.resumePublishing()
            FrameHub.reset()
        }
    }

    @Test
    fun massCheckerRejectsSuddenMassDropFrame() {
        val w = 320
        val h = 240
        val det = StarDetector()
        det.minHfd = 0.6
        val tracker = MultiStarTracker()
        tracker.massCheckEnabled = true
        tracker.massThreshold = 0.5
        tracker.exposureMs = 2000
        tracker.multiStar = false

        val normal = det.detect(frame(w, h, 220.0), 12)
        val dropped = det.detect(frame(w, h, 60.0), 12)
        assertEquals(1, normal.size)
        assertEquals(1, dropped.size)
        assertTrue("质量应明显不同", normal[0].mass > dropped[0].mass * 2.0)

        tracker.register(normal, 100.0, 100.0, w, h)
        // 先喂 5 帧正常帧，让 45s 窗口里凑够中位数
        repeat(5) {
            val r = tracker.track(normal)
            assertTrue(r.primaryFound)
            assertFalse("正常帧不应被拒", r.massRejected)
        }
        // 质量骤降（云/遮挡）：这一帧应被丢弃，不出偏移
        val rej = tracker.track(dropped)
        assertTrue(rej.primaryFound)
        assertTrue("质量骤降应被 MassChecker 拒绝", rej.massRejected)
        assertEquals(0.0, rej.offsetX, 0.0)
        assertEquals(0.0, rej.offsetY, 0.0)
        // 参考点没被改动
        assertEquals(100.0, tracker.primary!!.refX, 1e-9)
        assertEquals(100.0, tracker.primary!!.refY, 1e-9)
    }

    @Test
    fun zFilterRebuildsOnlyWhenExpFactorChanges() {
        val z = ZFilterAlgorithm(minMove = 0.0, expFactor = 2.0)
        assertEquals(5, z.coefficientCount())
        assertFalse("值没变不应重建/复位", z.updateExpFactor(2.0))
        val before = DoubleArray(10) { i -> z.result(if (i % 2 == 0) 1.0 else -0.5) }
        assertTrue(before.all { it.isFinite() })
        assertTrue("改了等效曝光倍数要重建滤波器", z.updateExpFactor(2.5))
        assertEquals(5, z.coefficientCount())
        val after = DoubleArray(10) { i -> z.result(if (i % 2 == 0) 1.0 else -0.5) }
        assertTrue(after.all { it.isFinite() })
    }

    private fun frame(w: Int, h: Int, amp: Double): FrameHub.Frame {
        val data = ByteArray(w * h)
        for (i in data.indices) data[i] = 20
        val sx = 100.0
        val sy = 100.0
        for (y in 94..106) {
            if (y < 0 || y >= h) continue
            for (x in 94..106) {
                if (x < 0 || x >= w) continue
                val dx = x - sx
                val dy = y - sy
                val v = 20.0 + amp * exp(-(dx * dx + dy * dy) / (2.0 * 1.2 * 1.2))
                val idx = y * w + x
                val old = data[idx].toInt() and 0xFF
                data[idx] = maxOf(old, v.roundToInt().coerceIn(0, 255)).toByte()
            }
        }
        return FrameHub.Frame(data, w, h, 0L, 1L)
    }
}
