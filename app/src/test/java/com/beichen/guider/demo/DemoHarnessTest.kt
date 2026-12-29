package com.beichen.guider.demo

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import com.beichen.guider.onstep.OnStepCmd
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * 演示模式的自检：合成的星场必须是「真的能被 StarDetector 检出」的，
 * 而且模拟赤道仪打脉冲之后，星点必须真的在画面上挪开。
 * 这两条不成立的话，演示模式就只是个假动画。
 */
class DemoHarnessTest {

    private fun frameAt(tMs: Long, seed: Int = 1): FrameHub.Frame {
        val data = DemoHarness.renderFrame(tMs, Random(seed))
        return FrameHub.Frame(data.copyOf(), DemoHarness.W, DemoHarness.H, tMs, tMs)
    }

    /** 画面里最亮点的 x 坐标（用质心附近的最大像素找，够粗但够用） */
    private fun brightestX(f: FrameHub.Frame): Int {
        var bestX = 0
        var bestV = -1
        for (y in 0 until f.height) {
            for (x in 0 until f.width) {
                val v = f.data[y * f.width + x].toInt() and 0xFF
                if (v > bestV) {
                    bestV = v
                    bestX = x
                }
            }
        }
        return bestX
    }

    @After
    fun cleanup() {
        DemoHarness.reset()
    }

    @Test
    fun mountLimitsReadBackAcceptedValuesAndResetBetweenDemoSessions() {
        val reads = listOf(":Go", ":Gh", ":GXE9", ":GXEA")
        for (cmd in listOf(":So78", ":Sh+05", ":SXE9,16", ":SXEA,23")) {
            assertEquals("1", DemoHarness.handle(cmd))
        }
        for (cmd in listOf(":So100", ":Sh-33", ":SXE9,", ":SXEA,abc", ":SXE9,-1441", ":SXEA,1441")) {
            assertEquals("0", DemoHarness.handle(cmd))
        }
        assertEquals(listOf("78*", "+05*", "16", "23"), reads.map(DemoHarness::handle))
        assertEquals("1", DemoHarness.handle(":SXE9,-1440"))
        assertEquals("1", DemoHarness.handle(":SXEA,1440"))
        assertEquals("-1440", DemoHarness.handle(":GXE9"))
        assertEquals("1440", DemoHarness.handle(":GXEA"))
        DemoHarness.reset()
        assertEquals(listOf("80*", "-20*", "15", "15"), reads.map(DemoHarness::handle))
    }

    @Test
    fun syntheticFrameIsDetectable() {
        val f = frameAt(0L)
        val stars = StarDetector().detect(f)
        assertTrue("检出星数太少：${stars.size}", stars.size >= 8)
        val best = stars.maxByOrNull { it.snr }
        assertTrue("最亮星 SNR 太低：${best?.snr}", best != null && best.snr > 20.0)
        // 主星应该就在画面中央附近（自动选星要能挑到它）
        assertTrue("主星不在中心附近", best != null && abs(best.x - 320.0) < 6.0)
    }

    @Test
    fun pulseMovesStarsWest() {
        DemoHarness.reset()
        // 1× 档、3.87″/px：15.041/1000/3.87 ≈ 0.00388 px/ms，打 2000ms 应该走 ~7.8px
        DemoHarness.setMotion(0.00388, 1.0)
        val before = brightestX(frameAt(0L))
        DemoHarness.pulse('w', 2000)
        val after = brightestX(frameAt(0L))
        assertTrue("往西应该让星点往 +x 走（%d → %d）".format(before, after), after > before + 5)
        // 再打一个反方向的，应该回来
        DemoHarness.pulse('e', 2000)
        val back = brightestX(frameAt(0L))
        assertTrue("往东应该回到原位（%d，原 %d）".format(back, before), abs(back - before) <= 2)
    }

    @Test
    fun trackingRatesRoundTripThroughStatus() {
        DemoHarness.handle(":Te")
        DemoHarness.handle(":TQ")
        var st = OnStepCmd.parseStatus(DemoHarness.handle(":GU")!!)
        assertTrue(st.tracking)
        assertEquals(OnStepCmd.TrackingRate.SIDEREAL, st.trackingRate)

        DemoHarness.handle(":TL")
        st = OnStepCmd.parseStatus(DemoHarness.handle(":GU")!!)
        assertEquals(OnStepCmd.TrackingRate.LUNAR, st.trackingRate)

        DemoHarness.handle(":TS")
        st = OnStepCmd.parseStatus(DemoHarness.handle(":GU")!!)
        assertEquals(OnStepCmd.TrackingRate.SOLAR, st.trackingRate)

        DemoHarness.handle(":TK")
        st = OnStepCmd.parseStatus(DemoHarness.handle(":GU")!!)
        assertEquals(OnStepCmd.TrackingRate.KING, st.trackingRate)

        DemoHarness.handle(":Td")
        st = OnStepCmd.parseStatus(DemoHarness.handle(":GU")!!)
        assertFalse(st.tracking)
        // 恢复默认状态
        DemoHarness.handle(":TQ")
        DemoHarness.handle(":Te")
    }
}
