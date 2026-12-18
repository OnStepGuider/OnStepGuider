package com.beichen.guider.polar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 完整天文视位置归算 —— 移植自IndigoObservatory（IndigoObservatory）Rust 领域层 astro.rs。
 *
 * 与原有 PolarAlignSolver 的「纯赤道几何」不同，这里实现了 J2000 → 观测历元视位置的
 * 完整链路：儒略日/UTC→TT、ERA、GMST+章动、IAU1980 章动（49 项）、
 * Fukushima-Williams 岁差矩阵、周年+周日光行差、SOFA refco 大气折射。
 * 这是「真极/折射极」精度与低高度角改正的数学基础。
 *
 * 纯 Kotlin，无 Android 依赖，便于单元测试。所有输入角度为「度」，时间为 epochMillis。
 */
object NinaAstro {
    const val ARCSEC_TO_RAD: Double = PI / (180.0 * 3600.0)
    const val JD_J2000 = 2451545.0
    const val DAYS_PER_CENTURY = 36525.0
    const val C_AU_PER_DAY = 173.1446326847
    const val R_EARTH_M = 6378137.0
    const val FLATTENING = 1.0 / 298.257223563
    const val OMEGA_EARTH = 7.292115e-5
    const val M_PER_AU = 1.495978707e11
    const val MIN_REFRACTED_ALT_DEG = 1.0

    data class Vec3(val x: Double, val y: Double, val z: Double) {
        fun length() = sqrt(x * x + y * y + z * z)
        fun unit(): Vec3 {
            val l = length()
            return if (l == 0.0) this else Vec3(x / l, y / l, z / l)
        }
        fun longitudeRad() = normRad(atan2(y, x))
        fun latitudeRad() = atan2(z, hypot(x, y))
        operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
        operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
        companion object {
            fun spherical(lonRad: Double, latRad: Double): Vec3 {
                val cl = cos(latRad)
                return Vec3(cl * cos(lonRad), cl * sin(lonRad), sin(latRad))
            }
        }
    }

    class Mat3(private val m: DoubleArray) {
        fun times(v: Vec3) = Vec3(
            m[0] * v.x + m[1] * v.y + m[2] * v.z,
            m[3] * v.x + m[4] * v.y + m[5] * v.z,
            m[6] * v.x + m[7] * v.y + m[8] * v.z,
        )
        fun times(o: Mat3): Mat3 {
            val r = DoubleArray(9)
            for (row in 0..2) for (col in 0..2) {
                r[row * 3 + col] = m[row * 3] * o.m[col] +
                    m[row * 3 + 1] * o.m[3 + col] +
                    m[row * 3 + 2] * o.m[6 + col]
            }
            return Mat3(r)
        }
        infix fun mul(o: Mat3) = times(o)
        fun transpose() = Mat3(doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]))
        companion object {
            fun rotX(a: Double): Mat3 {
                val (s, c) = sin(a) to cos(a)
                return Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, c, -s, 0.0, s, c))
            }
            fun rotZ(a: Double): Mat3 {
                val (s, c) = sin(a) to cos(a)
                return Mat3(doubleArrayOf(c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0))
            }
        }
    }

    data class RefractionParams(
        val pressureHPa: Double = 1013.25,
        val temperatureC: Double = 15.0,
        val relativeHumidity: Double = 0.0,
        val wavelengthMicron: Double = 0.55,
    ) {
        companion object {
            val STANDARD = RefractionParams()
            /**
             * 零折射（气压=0 → 折射量恒为 0），等价纯几何视场。
             * 演示模式专用：合成链「加折射→旋转→去折射」在低空(alt<10°)高度非线性、
             * 不再可逆，会把三点法误差放大到几千角分。纯几何下任意历元/天区都精确闭合。
             * 真实模式仍用 STANDARD（NINA TPPA 的物理设计：低空观测精度差是客观限制）。
             */
            val GEOMETRIC = RefractionParams(pressureHPa = 0.0)
        }
    }

    data class RefractionConstants(val a: Double, val b: Double)
    data class Site(val latitudeDeg: Double, val longitudeDeg: Double, val elevationMeters: Double = 0.0)
    data class Topo(val altitudeDeg: Double, val azimuthDeg: Double)
    data class Equatorial(val raDeg: Double, val decDeg: Double)

    private fun normRad(x: Double): Double {
        val r = x % (2.0 * PI)
        return if (r < 0.0) r + 2.0 * PI else r
    }
    fun normDeg(x: Double): Double {
        val r = x % 360.0
        return if (r < 0.0) r + 360.0 else r
    }
    fun normSignedDeg(x: Double): Double {
        val r = normDeg(x)
        return if (r > 180.0) r - 360.0 else r
    }

    private fun julianDateUtc(ms: Long) = ms / 86_400_000.0 + 2_440_587.5
    private fun taiMinusUtcSeconds(jdUtc: Double): Double {
        val leaps = arrayOf(
            2447161.5 to 22.0, 2447892.5 to 23.0, 2448257.5 to 24.0, 2448804.5 to 25.0,
            2449169.5 to 26.0, 2449534.5 to 27.0, 2450083.5 to 28.0, 2450630.5 to 29.0,
            2451179.5 to 30.0, 2453736.5 to 31.0, 2454832.5 to 32.0, 2456109.5 to 33.0,
            2457204.5 to 34.0, 2457754.5 to 35.0,
        )
        var v = 21.0
        for ((date, off) in leaps) if (jdUtc >= date) v = off else break
        return v
    }
    private fun julianDateTt(ms: Long): Double {
        val jd = julianDateUtc(ms)
        return jd + (taiMinusUtcSeconds(jd) + 32.184) / 86_400.0
    }
    private fun centuriesTt(ms: Long) = (julianDateTt(ms) - JD_J2000) / DAYS_PER_CENTURY

    private fun earthRotationAngle(ms: Long): Double {
        val tu = julianDateUtc(ms) - JD_J2000
        val frac = tu - kotlin.math.floor(tu)
        return normRad(2.0 * PI * (frac + 0.779057273264 + 0.00273781191135448 * tu))
    }

    private fun meanObliquityRad(t: Double): Double {
        val arcsec = 84381.406 + t * (-46.836769 + t * (-0.0001831 + t * (0.00200340 + t * (-0.000000576 + t * -0.0000000434))))
        return arcsec * ARCSEC_TO_RAD
    }

    private fun moonNodeRad(t: Double): Double =
        normRad((125.04452 + t * (-1934.136261 + t * (0.0020708 + t / 450000.0))) * PI / 180.0)

    private fun gmstRad(ms: Long): Double {
        val t = centuries_tt(ms)
        val poly = 0.014506 + t * (4612.156534 + t * (1.3915817 + t * (-0.00000044 + t * (-0.000029956 + t * -0.0000000368))))
        return normRad(earthRotationAngle(ms) + poly * ARCSEC_TO_RAD)
    }

    private fun centuries_tt(ms: Long) = centuriesTt(ms)

    // IAU1980 章动：49 项（从IndigoObservatory astro.rs 逐字提取，未做任何近似）
    private val NUT_ARGS = intArrayOf(
        0, 0, 0, 0, 1, -2, 0, 0, 2, 2, 0, 0, 0, 2, 2,
        0, 0, 0, 0, 2, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0,
        -2, 1, 0, 2, 2, 0, 0, 0, 2, 1, 0, 0, 1, 2, 2,
        -2, -1, 0, 2, 2, -2, 0, 1, 0, 0, -2, 0, 0, 2, 1,
        0, 0, -1, 2, 2, 2, 0, 0, 0, 0, 0, 0, 1, 0, 1,
        2, 0, -1, 2, 2, 0, 0, -1, 0, 1, 0, 0, 1, 2, 1,
        -2, 0, 2, 0, 0, 0, 0, -2, 2, 1, 2, 0, 0, 2, 2,
        0, 0, 2, 2, 2, 0, 0, 2, 0, 0, -2, 0, 1, 2, 2,
        0, 0, 0, 2, 0, -2, 0, 0, 2, 0, 0, 0, -1, 2, 1,
        0, 2, 0, 0, 0, 2, 0, -1, 0, 1, -2, 2, 0, 2, 2,
        0, 1, 0, 0, 1, -2, 0, 1, 0, 1, 0, -1, 0, 0, 1,
        0, 0, 2, -2, 0, 2, 0, -1, 2, 1, 2, 0, 1, 2, 2,
        0, 1, 0, 2, 2, -2, 1, 1, 0, 0, 0, -1, 0, 2, 2,
        2, 0, 0, 2, 1, 2, 0, 1, 0, 0, -2, 0, 2, 2, 2,
        -2, 0, 1, 2, 1, 2, 0, -2, 0, 1, 2, 0, 0, 0, 1,
        0, -1, 1, 0, 0, -2, -1, 0, 2, 1, -2, 0, 0, 0, 1,
        0, 0, 2, 2, 1,
    )
    private val NUT_COEF = doubleArrayOf(
        -171996.0, -174.2, 92025.0, 8.9, -13187.0, -1.6, 5736.0, -3.1, -2274.0, -0.2, 977.0, -0.5, 2062.0, 0.2, -895.0,
        0.5, 1426.0, -3.4, 54.0, -0.1, 712.0, 0.1, -7.0, 0.0, -517.0, 1.2, 224.0, -0.6, -386.0, -0.4,
        200.0, 0.0, -301.0, 0.0, 129.0, -0.1, 217.0, -0.5, -95.0, 0.3, -158.0, 0.0, 0.0, 0.0, 129.0,
        0.1, -70.0, 0.0, 123.0, 0.0, -53.0, 0.0, 63.0, 0.0, 0.0, 0.0, 63.0, 0.1, -33.0, 0.0,
        -59.0, 0.0, 26.0, 0.0, -58.0, -0.1, 32.0, 0.0, -51.0, 0.0, 27.0, 0.0, 48.0, 0.0, 0.0,
        0.0, 46.0, 0.0, -24.0, 0.0, -38.0, 0.0, 16.0, 0.0, -31.0, 0.0, 13.0, 0.0, 29.0, 0.0,
        0.0, 0.0, 29.0, 0.0, -12.0, 0.0, 26.0, 0.0, 0.0, 0.0, -22.0, 0.0, 0.0, 0.0, 21.0,
        0.0, -10.0, 0.0, 17.0, -0.1, 0.0, 0.0, 16.0, 0.0, -8.0, 0.0, -16.0, 0.1, 7.0, 0.0,
        -15.0, 0.0, 9.0, 0.0, -13.0, 0.0, 7.0, 0.0, -12.0, 0.0, 6.0, 0.0, 11.0, 0.0, 0.0,
        0.0, -10.0, 0.0, 5.0, 0.0, -8.0, 0.0, 3.0, 0.0, 7.0, 0.0, -3.0, 0.0, -7.0, 0.0,
        0.0, 0.0, -7.0, 0.0, 3.0, 0.0, -7.0, 0.0, 3.0, 0.0, 6.0, 0.0, 0.0, 0.0, 6.0,
        0.0, -3.0, 0.0, 6.0, 0.0, -3.0, 0.0, -6.0, 0.0, 3.0, 0.0, -6.0, 0.0, 3.0, 0.0,
        5.0, 0.0, 0.0, 0.0, -5.0, 0.0, 3.0, 0.0, -5.0, 0.0, 3.0, 0.0, -5.0, 0.0, 3.0,
        0.0,
    )

    private fun nutation(t: Double): Pair<Double, Double> {
        val toRad = PI / 180.0
        val d = (297.85036 + t * (445267.111480 + t * (-0.0019142 + t / 189474.0))) * toRad
        val m = (357.52772 + t * (35999.050340 + t * (-0.0001603 - t / 300000.0))) * toRad
        val mp = (134.96298 + t * (477198.867398 + t * (0.0086972 + t / 56250.0))) * toRad
        val f = (93.27191 + t * (483202.017538 + t * (-0.0036825 + t / 327270.0))) * toRad
        val omega = moonNodeRad(t)
        var dPsi = 0.0
        var dEps = 0.0
        for (term in 0 until 49) {
            val a = term * 5
            val arg = NUT_ARGS[a] * d + NUT_ARGS[a + 1] * m + NUT_ARGS[a + 2] * mp +
                NUT_ARGS[a + 3] * f + NUT_ARGS[a + 4] * omega
            val c = term * 4
            dPsi += (NUT_COEF[c] + NUT_COEF[c + 1] * t) * sin(arg)
            dEps += (NUT_COEF[c + 2] + NUT_COEF[c + 3] * t) * cos(arg)
        }
        val scale = 1e-4 * ARCSEC_TO_RAD
        return dPsi * scale to dEps * scale
    }

    private fun fwMatrix(gamma: Double, phi: Double, psi: Double, eps: Double): Mat3 =
        Mat3.rotX(eps).mul(Mat3.rotZ(psi)).mul(Mat3.rotX(-phi)).mul(Mat3.rotZ(-gamma))

    private fun bpnMatrix(t: Double): Mat3 {
        val gamma = (-0.052928 + t * (10.556378 + t * (0.4932044 + t * (-0.00031238 + t * (-0.000002788 + t * 0.0000000260))))) * ARCSEC_TO_RAD
        val phi = (84381.412819 + t * (-46.811016 + t * (0.0511268 + t * (0.00053289 + t * (-0.000000440 + t * -0.0000000176))))) * ARCSEC_TO_RAD
        val psi = (-0.041775 + t * (5038.481484 + t * (1.5584175 + t * (-0.00018522 + t * (-0.000026452 + t * -0.0000000148))))) * ARCSEC_TO_RAD
        val (dp, de) = nutation(t)
        return fwMatrix(gamma, phi, psi + dp, meanObliquityRad(t) + de)
    }

    private fun equationOfEquinoxes(t: Double, dPsi: Double): Double {
        val omega = moonNodeRad(t)
        return dPsi * cos(meanObliquityRad(t)) +
            0.00264096 * ARCSEC_TO_RAD * sin(omega) +
            0.00006352 * ARCSEC_TO_RAD * sin(2.0 * omega)
    }

    data class RefConstants(val a: Double, val b: Double)

    fun refractionConstants(p: RefractionParams): RefConstants {
        val optical = p.wavelengthMicron <= 100.0
        val t = p.temperatureC.coerceIn(-150.0, 200.0)
        val pressure = p.pressureHPa.coerceIn(0.0, 10000.0)
        val r = p.relativeHumidity.coerceIn(0.0, 1.0)
        val w = p.wavelengthMicron.coerceIn(0.1, 1e6)
        val e = if (pressure > 0.0) {
            val sat = 10.0.pow((0.7859 + 0.03477 * t) / (1.0 + 0.00412 * t)) *
                (1.0 + pressure * (4.5e-6 + 6.0e-10 * t * t))
            r * sat / (1.0 - (1.0 - r) * sat / pressure)
        } else 0.0
        val tk = t + 273.15
        val gamma = if (optical) {
            val w2 = w * w
            ((77.53484e-6 + (4.39108e-7 + 3.666e-9 / w2) / w2) * pressure - 11.2684e-6 * e) / tk
        } else {
            (77.6890e-6 * pressure - (6.3938e-6 - 0.375463 / tk) * e) / tk
        }
        var beta = 4.4474e-6 * tk
        if (!optical) beta -= 0.0074 * e * beta
        return RefConstants(gamma * (1.0 - beta), -gamma * (beta - gamma / 2.0))
    }

    fun refractionAtObservedAltitudeDeg(altDeg: Double, c: RefConstants): Double {
        if (altDeg < MIN_REFRACTED_ALT_DEG) return 0.0
        val tanZ = tan((90.0 - altDeg) * PI / 180.0)
        return (c.a * tanZ + c.b * tanZ * tanZ * tanZ) * 180.0 / PI
    }

    fun refractedAltitudeDeg(trueAltDeg: Double, c: RefConstants): Double {
        if (trueAltDeg < MIN_REFRACTED_ALT_DEG) return trueAltDeg
        var obs = trueAltDeg
        repeat(6) {
            val next = trueAltDeg + refractionAtObservedAltitudeDeg(obs, c)
            if (abs(next - obs) < 1e-10) return next
            obs = next
        }
        return obs
    }

    fun trueAltitudeDeg(obsAltDeg: Double, c: RefConstants): Double =
        obsAltDeg - refractionAtObservedAltitudeDeg(obsAltDeg, c)

    private data class Context(val matrix: Mat3, val lastRad: Double, val vOverC: Vec3)

    private fun reductionContext(epochMillis: Long, site: Site): Context {
        val t = centuriesTt(epochMillis)
        val (dp, de) = nutation(t)
        val matrix = bpnMatrix(t)
        val gast = normRad(gmstRad(epochMillis) + equationOfEquinoxes(t, dp))
        val last = normRad(gast + site.longitudeDeg * PI / 180.0)
        val obliquity = meanObliquityRad(t) + de
        val v = annualVelocity(t, obliquity).plus(diurnalVelocity(site, last))
        return Context(matrix, last, v * (1.0 / C_AU_PER_DAY))
    }

    private fun annualVelocity(t: Double, obliquity: Double): Vec3 {
        val meanLon = 280.46646 + t * (36000.76983 + t * 0.0003032)
        val meanAnom = (357.52911 + t * (35999.05029 - t * 0.0001537)) * PI / 180.0
        val eqc = (1.914602 - t * (0.004817 + t * 0.000014)) * sin(meanAnom) +
            (0.019993 - t * 0.000101) * sin(2.0 * meanAnom) + 0.000289 * sin(3.0 * meanAnom)
        val trueLon = (meanLon + eqc) * PI / 180.0
        val peri = (102.93735 + t * (1.71946 + t * 0.00046)) * PI / 180.0
        val ecc = 0.016708634 - t * (0.000042037 + t * 0.0000001267)
        val speed = 0.017202098 / sqrt(1.0 - ecc * ecc)
        val ex = speed * (sin(trueLon) - ecc * sin(peri))
        val ey = -speed * (cos(trueLon) - ecc * cos(peri))
        return Vec3(ex, ey * cos(obliquity), ey * sin(obliquity))
    }

    private fun diurnalVelocity(site: Site, last: Double): Vec3 {
        val lat = site.latitudeDeg * PI / 180.0
        val ecc2 = FLATTENING * (2.0 - FLATTENING)
        val pv = R_EARTH_M / sqrt(1.0 - ecc2 * sin(lat) * sin(lat))
        val axial = (pv + site.elevationMeters) * cos(lat)
        val speed = OMEGA_EARTH * axial * 86400.0 / M_PER_AU
        return Vec3(-speed * sin(last), speed * cos(last), 0.0)
    }

    private fun observedPosition(raDeg: Double, decDeg: Double, site: Site, refr: RefractionParams?, ctx: Context): Topo {
        val apparent = ctx.matrix.times(Vec3.spherical(raDeg * PI / 180.0, decDeg * PI / 180.0))
        val aberrated = apparent.plus(ctx.vOverC).unit()
        val H = ctx.lastRad - aberrated.longitudeRad()
        val lat = site.latitudeDeg * PI / 180.0
        val dec = aberrated.latitudeRad()
        val sinAlt = sin(dec) * sin(lat) + cos(dec) * cos(lat) * cos(H)
        var alt = asin(sinAlt.coerceIn(-1.0, 1.0))
        val az = atan2(-sin(H) * cos(dec), sin(dec) * cos(lat) - cos(dec) * sin(lat) * cos(H))
        var altDeg = alt * 180.0 / PI
        if (refr != null) altDeg = refractedAltitudeDeg(altDeg, refractionConstants(refr))
        return Topo(altDeg, normDeg(az * 180.0 / PI))
    }

    fun j2000ToTopocentric(raDeg: Double, decDeg: Double, epochMillis: Long, site: Site, refr: RefractionParams?): Topo =
        observedPosition(raDeg, decDeg, site, refr, reductionContext(epochMillis, site))

    fun topocentricToJ2000(altDeg: Double, azDeg: Double, epochMillis: Long, site: Site, refr: RefractionParams?): Equatorial {
        val ctx = reductionContext(epochMillis, site)
        val alt = (if (refr != null) trueAltitudeDeg(altDeg, refractionConstants(refr)) else altDeg) * PI / 180.0
        val az = azDeg * PI / 180.0
        val lat = site.latitudeDeg * PI / 180.0
        val sinDec = sin(alt) * sin(lat) + cos(alt) * cos(lat) * cos(az)
        val dec = asin(sinDec.coerceIn(-1.0, 1.0))
        val H = atan2(-sin(az) * cos(alt), sin(alt) * cos(lat) - cos(alt) * sin(lat) * cos(az))
        val ra = ctx.lastRad - H
        val aberrated = Vec3.spherical(ra, dec)
        val apparent = aberrated.minus(ctx.vOverC).unit()
        val icrs = ctx.matrix.transpose().times(apparent)
        return Equatorial(normDeg(icrs.longitudeRad() * 180.0 / PI), icrs.latitudeRad() * 180.0 / PI)
    }

    fun greenwichSidereal(epochMillis: Long): Pair<Double, Double> {
        val t = centuriesTt(epochMillis)
        val (dp, _) = nutation(t)
        return gmstRad(epochMillis) * 180.0 / PI to
            normRad(gmstRad(epochMillis) + equationOfEquinoxes(t, dp)) * 180.0 / PI
    }
}
