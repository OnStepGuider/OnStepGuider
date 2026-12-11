package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 太阳/月亮位置的对照点，全部取自通用天文事实（不依赖任何星历文件）：
 *  - J2000.0（2000-01-01 12:00 UTC）太阳赤纬约 −23.03°、赤经约 18h45m
 *  - 春分点太阳赤纬≈0、夏至≈+23.44°、冬至≈−23.44°
 *  - 月亮赤纬永远在 ±28.8° 以内，视半径 0.24°~0.29°，被照亮比例 0~1
 */
class SkySolarTest {

    private fun jd(isoUtcHourOffsetDays: Double) = 2451545.0 + isoUtcHourOffsetDays

    @Test
    fun J2000太阳赤纬与赤经对得上() {
        // 2000-01-01 12:00 UTC 就是 J2000.0，d = 0
        val b = SkySolar.sun(2451545.0)
        assertEquals(-23.03, b.decDeg, 0.15)
        assertEquals(281.2, b.raDeg, 0.6)   // 18h45m ≈ 281.2°
        assertEquals(0.2665, b.radiusDeg, 1e-9)
    }

    @Test
    fun 春秋分与二至点赤纬正确() {
        // 2026-03-20 14:46 UTC（春分）、2026-06-21 08:25 UTC（夏至）、2026-12-21 20:50 UTC（冬至）
        val eq = SkySolar.sun(SkySolar.jdFromUnix(utcMillis(2026, 3, 20, 14, 46)))
        assertEquals(0.0, eq.decDeg, 0.2)

        val summer = SkySolar.sun(SkySolar.jdFromUnix(utcMillis(2026, 6, 21, 8, 25)))
        assertEquals(23.44, summer.decDeg, 0.1)

        val winter = SkySolar.sun(SkySolar.jdFromUnix(utcMillis(2026, 12, 21, 20, 50)))
        assertEquals(-23.44, winter.decDeg, 0.1)
    }

    @Test
    fun 分至点赤经分别在0度和12小时附近() {
        val eq = SkySolar.sun(SkySolar.jdFromUnix(utcMillis(2026, 3, 20, 14, 46)))
        assertTrue("春分赤经应在 0° 附近，实际 ${eq.raDeg}", eq.raDeg < 1.0 || eq.raDeg > 359.0)
        val summer = SkySolar.sun(SkySolar.jdFromUnix(utcMillis(2026, 6, 21, 8, 25)))
        assertEquals(90.0, summer.raDeg, 0.6)
    }

    @Test
    fun 月亮赤纬视半径与照亮比例都在合理区间() {
        // 连续 60 天扫一遍：任何一天都不能跑出物理范围
        val base = SkySolar.jdFromUnix(utcMillis(2026, 12, 10, 0, 0))
        var minIllum = 1.0
        var maxIllum = 0.0
        for (k in 0 until 60) {
            val m = SkySolar.moon(base + k)
            assertTrue("月亮赤纬超范围: ${m.decDeg}", abs(m.decDeg) <= 28.9)
            assertTrue("月亮视半径越界: ${m.radiusDeg}", m.radiusDeg in 0.23..0.29)
            assertTrue("照亮比例越界: ${m.illum}", m.illum in 0.0..1.0)
            if (m.illum < minIllum) minIllum = m.illum
            if (m.illum > maxIllum) maxIllum = m.illum
        }
        // 60 天里必然经历一次新月到满月，所以两头都要接近极值
        assertTrue("60 天里应出现接近新月的相位，实测最小 $minIllum", minIllum < 0.08)
        assertTrue("60 天里应出现接近满月的相位，实测最大 $maxIllum", maxIllum > 0.92)
    }

    @Test
    fun 日月角距不超过三度以外的新月判据() {
        // 2026-12-14 前后是新月附近，日月角距应当很小（这里只验证公式能算出一致的角距）
        val jd = SkySolar.jdFromUnix(utcMillis(2026, 12, 10, 12, 0))
        val s = SkySolar.sun(jd)
        val m = SkySolar.moon(jd)
        val sep = SkySolar.sepDeg(s.raDeg, s.decDeg, m.raDeg, m.decDeg)
        assertTrue("日月角距应在 0~180° 之间: $sep", sep in 0.0..180.0)
        // 赤纬差不会超过 52°
        assertTrue(abs(s.decDeg - m.decDeg) <= 52.0)
    }

    @Test
    fun 木星低精度轨道与星历对照() {
        // 2026-12-10 12:00 UTC 的参考值（PyEphem）：RA 9h58m05s ≈ 149.52°，Dec +13.30°
        val jd = SkySolar.jdFromUnix(utcMillis(2026, 12, 10, 12, 0))
        val jupiter = SkySolar.planets(jd)[3]
        assertEquals(149.52, jupiter.raDeg, 0.5)
        assertEquals(13.30, jupiter.decDeg, 0.5)
    }

    private fun utcMillis(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long {
        // 用日历换算而不是硬编码，避免手算闰年出错
        var days = 0L
        for (yy in 1970 until y) days += if (isLeap(yy)) 366 else 365
        val mdays = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        for (mm in 1 until mo) days += mdays[mm - 1]
        if (mo > 2 && isLeap(y)) days += 1
        days += (d - 1).toLong()
        return ((days * 24 + h) * 60 + mi) * 60000L
    }

    private fun isLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
}
