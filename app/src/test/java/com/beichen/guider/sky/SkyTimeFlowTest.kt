package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 星图恒星时流速回归测试。
 *
 * 曾经出现过重大 bug：把「度/太阳日」常数 360.98564736629 当成「度/小时」乘到 dt（小时）上，
 * 导致星图时间以约 24 倍速流逝；重新打开星图从 :GS 重新对表后正常一次，随后又飞转。
 */
class SkyTimeFlowTest {

    private fun lstDiff(a: Double, b: Double): Double = abs(SkyMath.norm180((a - b) * 15.0)) / 15.0

    @Test
    fun tenMinutes_advancesAtSiderealRate() {
        // 1 太阳时 = 1.00273790935 恒星时，绝不是 24 倍（10 分钟 = 0.1671229849h）
        val next = SkyMath.advanceLstHours(10.0, 600_000L)
        assertEquals(10.0 + 10.0 / 60.0 * 1.00273790935, next, 1e-9)
    }

    @Test
    fun pollInterval_advancesAtRealWorldRate() {
        // 轮询间隔 1.3 秒：旧错误公式会推进 ~31 秒，正确应为 ~1.3036 秒
        val next = SkyMath.advanceLstHours(6.0, 1_300L)
        val advancedSeconds = lstDiff(next, 6.0) * 3600.0
        assertEquals(1.303559, advancedSeconds, 1e-3)
        assertTrue("时间流速异常：$advancedSeconds 秒/1.3 秒", advancedSeconds < 2.0)
    }

    @Test
    fun accumulatesIdenticallyToAbsoluteSiderealTime() {
        // 逐帧累加 24 小时，应与本地恒星时的绝对计算值完全一致（这才是"和现实时间一样"）
        val t0 = 1_700_000_000_000L
        val lon = 118.7
        var lst = SkyMath.localSiderealHours(t0, lon)
        repeat(24 * 3600) { lst = SkyMath.advanceLstHours(lst, 1_000L) }
        val expected = SkyMath.localSiderealHours(t0 + 86_400_000L, lon)
        assertEquals("24 小时累加漂移 ${lstDiff(lst, expected) * 3600.0} 秒", 0.0, lstDiff(lst, expected), 1e-9)
    }

    @Test
    fun wrapsAt24HoursWithoutJumping() {
        val next = SkyMath.advanceLstHours(23.99, 10 * 60_000L)
        assertTrue("LST 必须在 [0,24)：$next", next in 0.0..24.0)
        // 23.99h + 10 分钟恒星时 ≈ 0.157h，跨过 24h 后必须落在 0 附近
        assertTrue("跨零点应落到 0 点附近：$next", next < 0.5)
    }

    @Test
    fun longGapIsClampedInsteadOfFastForwarding() {
        // 休眠 5 小时后只按 10 分钟上限推进；上层会强制重新读 :GS 对表
        val next = SkyMath.advanceLstHours(12.0, 5 * 3_600_000L)
        val advancedSeconds = lstDiff(next, 12.0) * 3600.0
        assertTrue("超长间隔不应快进：$advancedSeconds 秒", advancedSeconds <= 10 * 60 * 1.00273790935 + 1e-3)
        assertTrue("推进量应小于 10 分钟恒星时", lstDiff(next, 12.0) < 1.0 / 6.0 + 1e-3)
    }
}
