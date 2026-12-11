package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * 星点侦测 / 多星跟踪的离线验证：造一块带几颗「高斯星」的 8 位灰度帧，
 * 看质心、HFD、质量、以及多星加权合并的位移是否合理。
 */
class StarDetectTest {

    private fun frame(w: Int, h: Int, stars: List<Triple<Double, Double, Double>>): FrameHub.Frame {
        val data = ByteArray(w * h)
        for (i in data.indices) data[i] = 20
        for ((sx, sy, amp) in stars) {
            for (y in (sy.toInt() - 5)..(sy.toInt() + 5)) {
                if (y < 0 || y >= h) continue
                for (x in (sx.toInt() - 5)..(sx.toInt() + 5)) {
                    if (x < 0 || x >= w) continue
                    val dx = x - sx
                    val dy = y - sy
                    val v = 20.0 + amp * exp(-(dx * dx + dy * dy) / (2.0 * 1.2 * 1.2))
                    val idx = y * w + x
                    val old = data[idx].toInt() and 0xFF
                    data[idx] = maxOf(old, v.roundToInt().coerceIn(0, 255)).toByte()
                }
            }
        }
        return FrameHub.Frame(data, w, h, 0L, 1L)
    }

    @Test
    fun detectsStarWithHfdAndPosition() {
        val f = frame(320, 240, listOf(Triple(120.5, 80.3, 200.0)))
        val det = StarDetector()
        det.minHfd = 0.6
        val stars = det.detect(f, 6)

        assertEquals(1, stars.size)
        val s = stars[0]
        assertEquals(120.5, s.x, 0.6)
        assertEquals(80.3, s.y, 0.6)
        assertTrue("HFD 应该在 1–4 之间，实际 ${s.hfd}", s.hfd in 1.0..4.0)
        assertTrue("质量应该大于 0，实际 ${s.mass}", s.mass > 50.0)
        assertTrue("SNR 应该明显大于门槛，实际 ${s.snr}", s.snr > 10.0)
    }

    @Test
    fun multiStarOffsetsAreAveraged() {
        // 三颗星整体平移 (3, -2)：主星 + 副星都应给出同一个位移
        val a = frame(
            320, 240,
            listOf(Triple(100.0, 100.0, 220.0), Triple(150.0, 120.0, 160.0), Triple(70.0, 150.0, 140.0))
        )
        val b = frame(
            320, 240,
            listOf(Triple(103.0, 98.0, 220.0), Triple(153.0, 118.0, 160.0), Triple(73.0, 148.0, 140.0))
        )

        val det = StarDetector()
        val tracker = MultiStarTracker()
        tracker.searchRegion = 15
        tracker.maxStars = 9
        tracker.multiStar = true

        val first = det.detect(a, 12)
        assertTrue(first.size >= 3)
        tracker.register(first, 100.0, 100.0, 320, 240)
        assertEquals(3, tracker.stars.size)

        val res = tracker.track(det.detect(b, 12))
        assertTrue(res.primaryFound)
        assertEquals(3, res.starsUsed)
        assertEquals(3.0, res.offsetX, 0.6)
        assertEquals(-2.0, res.offsetY, 0.6)
    }

    @Test
    fun lostPrimaryIsReported() {
        val a = frame(320, 240, listOf(Triple(100.0, 100.0, 220.0), Triple(150.0, 120.0, 160.0)))
        val det = StarDetector()
        val tracker = MultiStarTracker()
        tracker.register(det.detect(a, 12), 100.0, 100.0, 320, 240)

        // 主星消失：只剩副星
        val b = frame(320, 240, listOf(Triple(150.0, 120.0, 160.0)))
        val res = tracker.track(det.detect(b, 12))
        assertTrue("主星没了应该报丢星", !res.primaryFound)
    }

    @Test
    fun hotPixelIsDropped() {
        // 副星一直不动（两个轴都是 0 位移）应被当作热像素剔除
        val a = frame(320, 240, listOf(Triple(100.0, 100.0, 220.0), Triple(150.0, 120.0, 160.0)))
        val det = StarDetector()
        val tracker = MultiStarTracker()
        tracker.register(det.detect(a, 12), 100.0, 100.0, 320, 240)
        val before = tracker.stars.size

        repeat(3) {
            // 主星动、副星没动
            val moved = frame(320, 240, listOf(Triple(102.0, 100.0, 220.0), Triple(150.0, 120.0, 160.0)))
            tracker.track(det.detect(moved, 12))
        }
        assertTrue("静止副星应该被剔除（前 $before，后 ${tracker.stars.size}）", tracker.stars.size < before)
    }
}
