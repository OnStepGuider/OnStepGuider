package com.beichen.guider.sky

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 太阳与月亮的低精度位置（Meeus《天文算法》第 25 章太阳、第 47 章月亮的简化项）。
 *
 * 误差量级：太阳 < 0.01°（约 36″），月亮 < 0.3°。对「在星图上找到并指过去」完全够用，
 * 而且全是闭式公式、每帧算一次也不心疼，不需要带星历文件。
 *
 * 输入是儒略日（UTC），输出赤经用「度」（和 SkyObj 一致），半径用「度」。
 */
object SkySolar {

    data class Body(
        val key: String,
        val zh: String,
        val raDeg: Double,
        val decDeg: Double,
        /** 视半径（度）：太阳 0.2665°，月亮 0.25° 上下浮动 */
        val radiusDeg: Double,
        /** 被照亮的比例 0~1（太阳恒为 1） */
        val illum: Double,
        /** 目视星等（行星用典型值，供搜索排序/信息栏显示） */
        val mag: Double = 0.0
    )

    fun jdFromUnix(ms: Long): Double = ms / 86400000.0 + 2440587.5

    private fun days(jd: Double) = jd - 2451545.0

    private const val D2R = Math.PI / 180.0
    private const val R2D = 180.0 / Math.PI

    /** 黄道坐标（λ、β，度）→ 赤道坐标（RA 度、Dec 度） */
    fun eclipticToEquatorial(lambdaDeg: Double, betaDeg: Double, jd: Double): Pair<Double, Double> {
        val t = days(jd) / 36525.0
        val eps = (23.4392911 - 0.0130042 * t - 0.00000016 * t * t +
                0.0025561 * cos(Math.toRadians(125.04 - 1934.136 * t))) * D2R
        val l = lambdaDeg * D2R
        val b = betaDeg * D2R
        val x = cos(b) * cos(l)
        val y = cos(b) * sin(l) * cos(eps) - sin(b) * sin(eps)
        val z = cos(b) * sin(l) * sin(eps) + sin(b) * cos(eps)
        var ra = atan2(y, x) * R2D
        if (ra < 0) ra += 360.0
        return Pair(ra, asin(z) * R2D)
    }

    /** 太阳的视黄经（度），附带用于月亮相位 */
    private fun sunLambda(jd: Double): Double {
        val d = days(jd)
        val t = d / 36525.0
        val l0 = 280.46646 + 36000.76983 * t + 0.0003032 * t * t
        val m = Math.toRadians(357.52911 + 35999.05029 * t - 0.0001537 * t * t)
        val c = (1.914602 - 0.004817 * t - 0.000014 * t * t) * sin(m) +
                (0.019993 - 0.000101 * t) * sin(2 * m) +
                0.000289 * sin(3 * m)
        // 章动 + 光行差的小修正
        val omega = Math.toRadians(125.04 - 1934.136 * t)
        return l0 + c - 0.00569 - 0.00478 * sin(omega)
    }

    fun sun(jd: Double): Body {
        val lambda = sunLambda(jd)
        val (ra, dec) = eclipticToEquatorial(lambda, 0.0, jd)
        return Body("太阳", "太阳", ra, dec, 0.2665, 1.0, -26.7)
    }

    fun moon(jd: Double): Body {
        val d = days(jd)
        val l = 218.3164477 + 13.17639648 * d      // 平黄经
        val m = 134.9633964 + 13.06499271 * d      // 平近点角
        val ms = 357.52911 + 0.98560028 * d        // 太阳平近点角
        val dd = 297.8501921 + 12.19074912 * d     // 平距角
        val f = 93.2720950 + 13.22935024 * d       // 升交点角距

        val lambda = l +
                6.288774 * sin(m * D2R) +
                1.274027 * sin((2 * dd - m) * D2R) +
                0.658314 * sin(2 * dd * D2R) +
                0.213618 * sin(2 * m * D2R) -
                0.185116 * sin(ms * D2R) -
                0.114332 * sin(2 * f * D2R) +
                0.058793 * sin((2 * dd - 2 * m) * D2R) +
                0.057066 * sin((2 * dd - ms - m) * D2R) +
                0.053322 * sin((2 * dd + m) * D2R)

        val beta = 5.128122 * sin(f * D2R) +
                0.280602 * sin((m + f) * D2R) +
                0.277693 * sin((m - f) * D2R) +
                0.173237 * sin((2 * dd - f) * D2R)

        val (ra, dec) = eclipticToEquatorial(lambda, beta, jd)

        // 相位：月日地夹角决定被照亮的比例
        val sunLon = sunLambda(jd)
        val psi = Math.toRadians(sunLon - lambda) * cos(beta * D2R)
        val illum = ((1.0 - cos(psi)) / 2.0).coerceIn(0.0, 1.0)

        // 视半径：平均 0.259°，按地月距离的粗略变化上下浮动 ±5%
        val dist = 385000.0 - 20905.0 * cos(m * D2R)   // km
        val radius = (R2D * asin(1737.4 / dist)).coerceIn(0.23, 0.29)
        return Body("月亮", "月亮", ra, dec, radius, illum, -12.7)
    }

    // ============================================================ 行星（低精度轨道）

    private const val AU_KM = 149597870.7

    /**
     * JPL "Approximate Positions of the Planets" 的线性轨道根数（1800~2050 年有效，
     * 误差几个角分，对星图定位/搜索足够）。a=半长轴(AU)，i=倾角(度)，L=平黄经(度)，
     * ω=近日点黄经(度)，Ω=升交点黄经(度)；带 d 前缀的是「每儒略世纪变化量」。
     */
    private class Orbit(
        val zh: String,
        val en: String,
        val pinyin: String,
        val mag: Double,
        val radiusKm: Double,
        val a: Double, val da: Double,
        val e: Double, val de: Double,
        val inc: Double, val dinc: Double,
        val L: Double, val dL: Double,
        val peri: Double, val dperi: Double,
        val node: Double, val dnode: Double,
        val extras: List<String> = emptyList()
    )

    private val EARTH = Orbit(
        "地球", "Earth", "diqiu", -3.99, 6371.0,
        1.00000261, 0.00000562, 0.01671123, -0.00004392,
        -0.00001531, -0.01294668, 100.46457166, 35999.37244981,
        102.93768193, 0.32327364, 0.0, 0.0
    )

    private val PLANETS = listOf(
        Orbit("水星", "Mercury", "shuixing", 0.5, 2440.0,
            0.38709927, 0.00000037, 0.20563593, 0.00001906,
            7.00497902, -0.00594749, 252.25032350, 149472.67411175,
            77.45779628, 0.16047689, 48.33076593, -0.12534081),
        Orbit("金星", "Venus", "jinxing", -4.4, 6052.0,
            0.72333566, 0.00000390, 0.00677672, -0.00004107,
            3.39467605, -0.00078890, 181.97909950, 58517.81538729,
            131.60246718, 0.00268329, 76.67984255, -0.27769418,
            listOf("太白", "启明", "长庚")),
        Orbit("火星", "Mars", "huoxing", -1.5, 3390.0,
            1.52371034, 0.00001847, 0.09339410, 0.00007882,
            1.84969142, -0.00813131, -4.55343205, 19140.30268499,
            -23.94362959, 0.44441088, 49.55953891, -0.29257343,
            listOf("荧惑")),
        Orbit("木星", "Jupiter", "muxing", -2.7, 69911.0,
            5.20288700, -0.00011607, 0.04838624, -0.00013253,
            1.30439695, -0.00183714, 34.39644051, 3034.74612775,
            14.72847983, 0.21252668, 100.47390909, 0.20469106,
            listOf("岁星")),
        Orbit("土星", "Saturn", "tuxing", 0.5, 58232.0,
            9.53667594, -0.00125060, 0.05386179, -0.00050991,
            2.48599187, 0.00193609, 49.95424423, 1222.49362201,
            92.59887831, -0.41897216, 113.66242448, -0.28867794,
            listOf("镇星")),
        Orbit("天王星", "Uranus", "tianwangxing", 5.7, 25362.0,
            19.18916464, -0.00196176, 0.04725744, -0.00004397,
            0.77263783, -0.00242939, 313.23810451, 428.48202785,
            170.95427630, 0.40805281, 74.01692503, 0.04240589),
        Orbit("海王星", "Neptune", "haiwangxing", 7.8, 24622.0,
            30.06992276, 0.00026291, 0.00859048, 0.00005105,
            1.77004347, 0.00035372, -55.12002969, 218.45945325,
            44.96476227, -0.32241464, 131.78422574, -0.00508664)
    )

    /** 开普勒方程 E = M + e·sinE，e < 0.21，迭代 6 次足够收敛 */
    private fun solveKepler(m: Double, e: Double): Double {
        var E = m
        repeat(6) { E = m + e * sin(E) }
        return E
    }

    /** 某颗行星的日心黄道直角坐标（AU），J2000 平黄道/春分点 */
    private fun heliocentric(o: Orbit, T: Double): DoubleArray {
        val a = o.a + o.da * T
        val e = o.e + o.de * T
        val inc = Math.toRadians(o.inc + o.dinc * T)
        // JPL 根数给的是「近日点黄经」ϖ，而轨道面内旋转需要「近日点幅角」ω = ϖ − Ω。
        val longPeriDeg = o.peri + o.dperi * T
        val nodeDeg = o.node + o.dnode * T
        val omega = Math.toRadians(longPeriDeg - nodeDeg)
        val node = Math.toRadians(nodeDeg)
        val L = o.L + o.dL * T
        val M = Math.toRadians(((L - longPeriDeg) % 360.0 + 360.0) % 360.0)
        val E = solveKepler(M, e)

        // 轨道面内坐标
        val xp = a * (cos(E) - e)
        val yp = a * sqrt(1.0 - e * e) * sin(E)
        // 绕 z 转近日点幅角 → 绕 x 转倾角 → 绕 z 转升交点黄经
        val x1 = xp * cos(omega) - yp * sin(omega)
        val y1 = xp * sin(omega) + yp * cos(omega)
        val y2 = y1 * cos(inc)
        val z2 = y1 * sin(inc)
        return doubleArrayOf(
            x1 * cos(node) - y2 * sin(node),
            x1 * sin(node) + y2 * cos(node),
            z2
        )
    }

    /** 七颗行星的地心赤道坐标 + 视半径，位置和星图绘制共用 */
    fun planets(jd: Double): List<Body> {
        val T = days(jd) / 36525.0
        val earth = heliocentric(EARTH, T)
        val out = ArrayList<Body>(PLANETS.size)
        for (p in PLANETS) {
            val h = heliocentric(p, T)
            val dx = h[0] - earth[0]
            val dy = h[1] - earth[1]
            val dz = h[2] - earth[2]
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            val lambda = atan2(dy, dx) * R2D
            val beta = asin((dz / dist).coerceIn(-1.0, 1.0)) * R2D
            val (ra, dec) = eclipticToEquatorial(lambda, beta, jd)
            val radiusDeg = R2D * p.radiusKm / (dist * AU_KM)
            out.add(Body(p.zh, p.en, ra, dec, radiusDeg, 1.0, p.mag))
        }
        return out
    }

    /**
     * 搜索用的太阳系目标。位置按调用时的儒略日现算，所以搜索结果里的赤经赤纬
     * 和星图上画出来的是同一套数据。
     */
    fun searchObjects(jd: Double): List<SkyObj> {
        val s = sun(jd)
        val m = moon(jd)
        val out = ArrayList<SkyObj>(9)
        out.add(SkyObj("太阳", "太阳系 · 恒星", s.raDeg, s.decDeg, -26.7, false, true,
            listOf("sun", "日", "太阳系")))
        out.add(SkyObj("月亮", "太阳系 · 卫星", m.raDeg, m.decDeg, -12.7, false,
            aliases = listOf("月球", "moon", "月")))
        val bodies = planets(jd)
        for (i in bodies.indices) {
            val p = PLANETS[i]
            val b = bodies[i]
            val aliases = ArrayList<String>(4 + p.extras.size)
            aliases.add(p.zh)
            aliases.add(p.en)
            aliases.add(p.pinyin)
            aliases.addAll(p.extras)
            out.add(SkyObj(p.zh, "太阳系 · 行星", b.raDeg, b.decDeg, p.mag, false,
                aliases = aliases))
        }
        return out
    }

    /** 两个地心方向之间的角距离（度），做月相/合月提示用 */
    fun sepDeg(ra1: Double, dec1: Double, ra2: Double, dec2: Double): Double {
        val a1 = ra1 * D2R; val a2 = ra2 * D2R
        val d1 = dec1 * D2R; val d2 = dec2 * D2R
        val v = sin(d1) * sin(d2) + cos(d1) * cos(d2) * cos(a1 - a2)
        return acos(v.coerceIn(-1.0, 1.0)) * R2D
    }
}
