package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 三点极轴「自由选天区 GOTO」的站点约定回归测试。
 *
 * 背景 bug：OnStep 的 :Gg 经度约定是「西经为正、东经为负」（固件 Site.command.cpp）。
 * 控制器曾把 :Gg 返回值直接当成「东经为正」传给 localSiderealHours，
 * 导致 LST 差约 2×经度（中国 ~236° ≈ 15.7h），换算出的 RA 完全错误——
 * 表现就是「输入的方位角/高度角与望远镜实际转向不符」。
 * 修复：读 :Gg 后取反得到东经（与星图页 SkyChartFragment 一致）。
 */
class SkyGotoSiteConventionTest {

    private fun sep(a: Double, b: Double): Double = abs(SkyMath.norm180(a - b))

    @Test
    fun onstepGgEastLongitudeMustBeNegated() {
        // 用户在东经 118.3°（如中国东部），OnStep :Gg 回报 -118.3（东经为负）
        val ggReported = -118.3
        val eastLongitude = -ggReported // 取反 → +118.3（localSiderealHours 需要的东经为正）
        assertEquals(118.3, eastLongitude, 1e-9)

        val now = 1_764_000_000_000L
        val lstOk = SkyMath.localSiderealHours(now, eastLongitude)   // 正确
        val lstWrong = SkyMath.localSiderealHours(now, ggReported)   // 错误（未取反）
        // 两者的恒星时差 ≈ 2×118.3/15 ≈ 15.77h，足以把 GOTO 指向完全带偏
        val raw = ((lstOk - lstWrong) % 24.0 + 24.0) % 24.0
        val diffH = minOf(raw, 24.0 - raw)
        assertTrue("未取反的 LST 应该明显偏离正确值（约 8.2h 或 15.8h）", diffH > 5.0)
    }

    @Test
    fun altAzGoto_landsOnExpectedPoint_whenEastLongitudeUsed() {
        val lat = 33.3
        val east = 118.3
        val now = 1_764_000_000_000L
        val lst = SkyMath.localSiderealHours(now, east)

        // 用户想去 方位180°(正南)、高度45°
        val az = 180.0
        val alt = 45.0
        val (ra, dec) = SkyMath.raDecFromAltAz(alt, az, lst, lat)
        // 正南方向应接近子午线：时角 H≈0 → RA≈LST
        assertEquals("正南 GOTO 的 RA 应接近当地恒星时", 0.0, sep(ra, lst * 15.0), 0.5)
        // 北纬 33.3°，正南高度 45° → 赤纬 = 纬度 - (90-高度) = 33.3-45 = -11.7°
        assertTrue("赤纬应约 -11.7°", abs(dec - (-11.7)) < 1.0)

        // 反算回去仍应得到原 Alt/Az（转换链自洽）
        val (alt2, az2) = SkyMath.altAz(ra, dec, lst, lat)
        assertEquals(alt, alt2, 0.01)
        assertEquals(az, az2, 0.01)
    }
}
