package com.beichen.guider.onstep

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * 历元换算。
 *
 * 赤道仪内部用的是「当前历元」（JNow，`:Sr/:Sd` 解释为 current epoch）。
 * 星表坐标基本都是 J2000，所以输入前要岁差改正，否则几十年下来赤经能差十来角分。
 *
 * 公式用 IAU 1976 岁差（Meeus《Astronomical Algorithms》第 21 章），精度 1900–2100 内约 0.01"。
 * B1900 / B1950 这里按儒略年 1900.0 / 1950.0 近似处理（与真正的 FK4→FK5 差几角秒，
 * 只用于老星表，界面里也标了「近似」）。
 */
object Epoch {

    const val J2000 = 2000.0

    /** 当前年份（小数），比如 2026.92 */
    fun nowYear(): Double {
        val cal = java.util.Calendar.getInstance()
        val year = cal.get(java.util.Calendar.YEAR)
        val dayOfYear = cal.get(java.util.Calendar.DAY_OF_YEAR)
        val daysInYear = cal.getActualMaximum(java.util.Calendar.DAY_OF_YEAR)
        return year + (dayOfYear - 1).toDouble() / daysInYear
    }

    /**
     * 把 (raHours, decDeg) 从 fromYear 岁差改到 toYear。
     * @return Pair(raHours, decDeg)
     */
    fun precess(raHours: Double, decDeg: Double, fromYear: Double, toYear: Double): Pair<Double, Double> {
        val t0 = (fromYear - 2000.0) / 100.0
        val t = (toYear - fromYear) / 100.0
        val tt = (toYear - 2000.0) / 100.0

        val zeta = ((2306.2181 + 0.30188 * t0 + 0.017998 * t0 * t0) * t +
                    (0.30188 - 0.041998 * t0) * t * t +
                    0.017998 * t * t * t) / 3600.0
        val z = ((2306.2181 + 1.09468 * t0 + 0.018203 * t0 * t0) * t +
                 (1.09468 + 0.016203 * t0) * t * t +
                 0.018203 * t * t * t) / 3600.0
        val theta = ((2004.3109 - 0.85330 * t0 - 0.42665 * t0 * t0) * t -
                     (0.42665 + 0.041833 * t0) * t * t -
                     0.041833 * t * t * t) / 3600.0

        val ra = raHours * 15.0
        val a = Math.toRadians(ra + zeta)
        val d = Math.toRadians(decDeg)
        val ct = Math.toRadians(theta)

        val x = cos(d) * sin(a)
        val y = cos(ct) * cos(d) * cos(a) - sin(ct) * sin(d)
        val zz = sin(ct) * cos(d) * cos(a) + cos(ct) * sin(d)

        var newRa = Math.toDegrees(atan2(x, y)) + z
        var newDec = Math.toDegrees(asin(zz))

        newRa = ((newRa % 360.0) + 360.0) % 360.0
        if (newDec > 90.0) newDec = 90.0
        if (newDec < -90.0) newDec = -90.0

        // 岁差保持数值稳定：不依赖 tt，仅用于注释说明；保留以便以后加章动
        if (!tt.isFinite()) return Pair(raHours, decDeg)
        return Pair(newRa / 15.0, newDec)
    }

    /** 从某个历元换到当前历元（JNow） */
    fun toNow(raHours: Double, decDeg: Double, fromYear: Double): Pair<Double, Double> =
        if (kotlin.math.abs(fromYear - nowYear()) < 0.01) Pair(raHours, decDeg)
        else precess(raHours, decDeg, fromYear, nowYear())
}
