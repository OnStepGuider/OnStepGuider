package com.beichen.guider.sky

import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 星图用到的球面数学，全部是「度」进、度出。
 *
 * 约定：
 *   - 赤经 RA：0~360°（15° = 1h），赤纬 Dec：−90~+90°
 *   - 时角 H = LST − RA
 *   - 方位角从正北起、向东增加（0=N，90=E，180=S，270=W）
 */
object SkyMath {

    /**
     * 由 Android 的旋转矩阵 R（SensorManager.getRotationMatrix*，行主序 9 个 float）求「摄像头看点」的地平坐标。
     *
     * 依据：R 把设备坐标转到世界坐标（世界轴 x=东、y=北、z=天顶）。设备 +Z 轴指向屏幕外（用户这一侧），
     * 其世界向量就是 (R[2], R[5], R[8])；后置摄像头朝 −Z，所以看点 = 它的反向。
     *   alt = asin(−R[8])，az = atan2(−R[2], −R[5])（正北为 0、向东增），再加磁偏角转真北。
     */
    fun cameraAltAz(r: FloatArray, declinationDeg: Double = 0.0): Pair<Double, Double> {
        val alt = Math.toDegrees(asin((-r[8]).toDouble().coerceIn(-1.0, 1.0)))
        val az = norm360(Math.toDegrees(atan2(-r[2].toDouble(), -r[5].toDouble())) + declinationDeg)
        return alt to az
    }

    /** 归一化到 [0,360) */
    fun norm360(x: Double): Double {
        var v = x % 360.0
        if (v < 0) v += 360.0
        return v
    }

    /** 归一化到 [−180,180)（时角用） */
    fun norm180(x: Double): Double = norm360(x + 180.0) - 180.0

    /**
     * 由格林尼治恒星时算本地方恒星时（小时）。
     * 只在没有连上赤道仪时兜底用；连上以后一律用固件的 :GS#，与赤道仪保持同一把尺子。
     */
    fun localSiderealHours(nowMillis: Long, eastLongitudeDeg: Double): Double {
        val jd = nowMillis / 86400000.0 + 2440587.5
        val d = jd - 2451545.0
        val gmst = norm360(280.46061837 + 360.98564736629 * d)
        return norm360(gmst + eastLongitudeDeg) / 15.0
    }

    /**
     * 赤道坐标 → 地平坐标。
     * @return Pair(高度°, 方位°)，方位从正北向东
     */
    fun altAz(raDeg: Double, decDeg: Double, lstHours: Double, latDeg: Double): Pair<Double, Double> {
        val h = Math.toRadians(norm180(lstHours * 15.0 - raDeg))
        val dec = Math.toRadians(decDeg)
        val lat = Math.toRadians(latDeg)
        val alt = asin(sin(lat) * sin(dec) + cos(lat) * cos(dec) * cos(h))
        // 方位：atan2 结果以「正南」为 0、向西为正，+180° 换成从正北向东
        val az = Math.toDegrees(
            atan2(sin(h), cos(h) * sin(lat) - tan(dec) * cos(lat))
        ) + 180.0
        return Pair(Math.toDegrees(alt), norm360(az))
    }

    // ------------------------------------------------------------------ 银河坐标（贴图用）

    /** 银河北极（IAU 定义）：RA 192.85948°、Dec +27.12825° */
    const val GAL_POLE_RA = 192.85948
    const val GAL_POLE_DEC = 27.12825
    /** 银心方向 = 人马座 A*：RA 266.405°、Dec −28.936° */
    const val GAL_CENTER_RA = 266.405
    const val GAL_CENTER_DEC = -28.936

    /**
     * 赤道坐标 → 银河坐标（银经 l、银纬 b，度）。
     *
     * 用两组 IAU 极点点位构造旋转变换：Z 轴 = 银北极，X 轴 = 银心方向，Y = Z × X（指向 l=90°）。
     * 校验过的真值：银心 → l≈0/b≈0，大麦哲伦云（RA 80.9 / Dec −69.8）→ l≈280.5 / b≈−32.9。
     * 贴图（solarsystemscope 的全天银河图）按银道坐标排布：u = (l+180)/360，v = (90−b)/180。
     */
    fun equatorialToGalactic(raDeg: Double, decDeg: Double): Pair<Double, Double> {
        val ra = Math.toRadians(raDeg); val dec = Math.toRadians(decDeg)
        val ex = cos(dec) * cos(ra)
        val ey = cos(dec) * sin(ra)
        val ez = sin(dec)
        val (zx, zy, zz) = unit(GAL_POLE_RA, GAL_POLE_DEC)
        val (xx, xy, xz) = unit(GAL_CENTER_RA, GAL_CENTER_DEC)
        // Y = Z × X
        val yx = zy * xz - zz * xy
        val yy = zz * xx - zx * xz
        val yz = zx * xy - zy * xx
        val gl = ex * xx + ey * xy + ez * xz
        val gm = ex * yx + ey * yy + ez * yz
        val gb = ex * zx + ey * zy + ez * zz
        val l = Math.toDegrees(atan2(gm, gl))
        val b = Math.toDegrees(asin(gb.coerceIn(-1.0, 1.0)))
        return Pair(norm360(l), b)
    }

    private fun unit(raDeg: Double, decDeg: Double): Triple<Double, Double, Double> {
        val ra = Math.toRadians(raDeg); val dec = Math.toRadians(decDeg)
        return Triple(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
    }

    /** 银经银纬 → 贴图 uv（0~1，u 环绕、v 上下） */
    fun galacticUv(lDeg: Double, bDeg: Double): Pair<Double, Double> =
        Pair(norm360(lDeg + 180.0) / 360.0, ((90.0 - bDeg) / 180.0).coerceIn(0.0, 1.0))

    /** 两地平坐标之间的角距离（度） */
    fun separation(alt1: Double, az1: Double, alt2: Double, az2: Double): Double {
        val a1 = Math.toRadians(alt1); val z1 = Math.toRadians(az1)
        val a2 = Math.toRadians(alt2); val z2 = Math.toRadians(az2)
        val cosC = sin(a1) * sin(a2) + cos(a1) * cos(a2) * cos(z1 - z2)
        return Math.toDegrees(kotlin.math.acos(cosC.coerceIn(-1.0, 1.0)))
    }

    /**
     * 球极平面投影（stereographic）：把 (alt, az) 投到以 (cAlt, cAz) 为中心的单位圆面。
     * 返回 null 表示这点在视野背面（>90°），不画。
     *
     *   cosC = sin cAlt sin alt + cos cAlt cos alt cos(az − cAz)
     *   t    = 2 / (1 + cosC)
     *   x    = t · cos alt · sin(az − cAz)          （向东为正）
     *   y    = t · (cos cAlt sin alt − sin cAlt cos alt cos(az − cAz))   （向北为正）
     */
    fun project(altDeg: Double, azDeg: Double, cAlt: Double, cAz: Double): Pair<Double, Double>? {
        val alt = Math.toRadians(altDeg)
        val cAltR = Math.toRadians(cAlt)
        val dAz = Math.toRadians(azDeg - cAz)
        val cosC = sin(cAltR) * sin(alt) + cos(cAltR) * cos(alt) * cos(dAz)
        if (cosC < -0.002) return null     // 只丢掉真正在「背后」的点；卡在 0.03 会让画面边缘留一条缝
        val t = 2.0 / (1.0 + cosC)
        val x = t * cos(alt) * sin(dAz)
        val y = t * (cos(cAltR) * sin(alt) - sin(cAltR) * cos(alt) * cos(dAz))
        return Pair(x, y)
    }

    /**
     * 视场 deg → 「像素 / 单位平面坐标」的比例。
     * 与 SkyView.screen() 同一口径：视场边缘（fov/2）落在 h/2，r = 2 tan(C/2)。
     */
    fun scaleForFov(fovDeg: Double, hPx: Int): Double =
        (hPx / 2.0) / (2.0 * kotlin.math.tan(Math.toRadians(fovDeg) / 4.0))

    /**
     * 实际用的像素比例：在 [scaleForFov] 的基础上，再套一个「球极投影里 180° 那个大圆至少要把宽度铺满」
     * 的下限（r=2 ⇔ 90° 外圈，半径 2*scale 要 ≥ 宽的一半，即 scale ≥ w/4）。
     *
     * 不夹这个下限的话，横屏宽高比 2.2 左右时视场一拉大，整张星图会缩成一个圆盘束在屏幕中间，
     * 圆盘外面只剩银河贴图（贴图是整屏铺的，会画出「你背后那片天」）—— 就是用户看到的
     * 「只有星图被缩小、贴图没跟着」。
     */
    fun planeScale(wPx: Int, hPx: Int, fovDeg: Double): Double {
        val byHeight = scaleForFov(fovDeg, hPx)
        // 铺满「整个矩形」需要 2·scale ≥ 半对角线（r=2 是 90° 那圈），否则四角会露出一块没有星点的空白
        val fillRect = kotlin.math.hypot(wPx.toDouble(), hPx.toDouble()) / 4.0
        return if (byHeight > fillRect) byHeight else fillRect
    }

    /** 这个宽高比下能显示的竖直视场上限：再大就要求横向超过 180°，物理上做不到 */
    fun maxFovDeg(wPx: Int, hPx: Int): Double {
        if (wPx <= 0 || hPx <= 0) return 180.0
        val diag = kotlin.math.hypot(wPx.toDouble(), hPx.toDouble())
        val v = Math.toDegrees(4.0 * atan(hPx.toDouble() / diag))
        return v.coerceIn(6.0, 180.0)
    }

    /**
     * 以某个屏幕点为锚做缩放，返回缩放后应有的画面中心 (alt, az)，让锚点底下的天球点保持不动。
     * 这样「对着某颗星捏合」时它不会从指缝里滑走。
     */
    fun zoomCenterAnchor(
        px: Double, py: Double, wPx: Int, hPx: Int,
        oldFov: Double, newFov: Double,
        cAlt: Double, cAz: Double
    ): Pair<Double, Double> {
        val rPx = kotlin.math.hypot(px, py)
        if (rPx < 1.0 || hPx <= 0 || wPx <= 0) return Pair(cAlt, cAz)
        val s1 = planeScale(wPx, hPx, oldFov)
        val s2 = planeScale(wPx, hPx, newFov)
        // 焦点底下那颗星（旧视场反投影出来的天球点）
        val (altP, azP) = unproject(px / s1, py / s1, cAlt, cAz)
        // 新视场下它应该占的平面位置（无量纲，和 project 同一尺度）
        val tX = px / s2
        val tY = py / s2
        val theta = Math.toDegrees(atan2(px, py))

        // 初始猜测：中心沿「旧中心→焦点」的大圆退到角距 C2
        val c1 = 2.0 * Math.toDegrees(atan(rPx / (2.0 * s1)))
        val c2 = 2.0 * Math.toDegrees(atan(rPx / (2.0 * s2)))
        var (a, z) = moveOnSphere(cAlt, cAz, c1 - c2, theta)
        // 大圆在球极投影里会被画成曲线，初猜会有几%的横向残差 —— 用两三次牛顿迭代压到亚像素
        val k = (1.0 / kotlin.math.cos(Math.toRadians(c2 / 2)).let { it * it }) * Math.PI / 180.0
        repeat(4) {
            val p = project(altP, azP, a, z) ?: return Pair(a, z)
            val ex = tX - p.first
            val ey = tY - p.second
            if (kotlin.math.hypot(ex, ey) * s2 < 0.2) return Pair(a, z)
            val step = kotlin.math.hypot(ex, ey) / k
            val brg = Math.toDegrees(atan2(-ex, -ey))
            val (na, nz) = moveOnSphere(a, z, step, brg)
            a = na
            z = nz
        }
        return Pair(a, norm360(z))
    }

    fun moveOnSphere(altDeg: Double, azDeg: Double, distDeg: Double, bearingDeg: Double): Pair<Double, Double> {
        val φ1 = Math.toRadians(altDeg)
        val λ1 = Math.toRadians(azDeg)
        val δ = Math.toRadians(distDeg)
        val θ = Math.toRadians(bearingDeg)
        val sinφ2 = sin(φ1) * kotlin.math.cos(δ) + kotlin.math.cos(φ1) * sin(δ) * kotlin.math.cos(θ)
        val φ2 = asin(sinφ2.coerceIn(-1.0, 1.0))
        val dλ = atan2(
            sin(θ) * sin(δ) * kotlin.math.cos(φ1),
            kotlin.math.cos(δ) - sin(φ1) * sinφ2
        )
        return Pair(Math.toDegrees(φ2), norm360(Math.toDegrees(λ1 + dλ)))
    }

    /**
     * 球极投影的反算：平面坐标 (x,y)（无量纲，与 project 同一尺度）→ (alt, az)。
     * 半径 r = 2 tan(C/2) ⇒ 角距 C = 2·atan(r/2)；方向 θ = atan2(x, y)。
     */
    fun unproject(x: Double, y: Double, cAlt: Double, cAz: Double): Pair<Double, Double> {
        val r = sqrt(x * x + y * y)
        if (r < 1e-9) return Pair(cAlt, norm360(cAz))
        val c = 2.0 * Math.toDegrees(atan(r / 2.0))
        val theta = Math.toDegrees(atan2(x, y))
        return moveOnSphere(cAlt, cAz, c, theta)
    }

    // ------------------------------------------------------------------ 格式化

    /** 度 → "HH:MM:SS"（赤经） */
    fun raToHms(raDeg: Double): String {
        val hTotal = norm360(raDeg) / 15.0
        var h = hTotal.toInt()
        val mTotal = (hTotal - h) * 60.0
        var m = mTotal.toInt()
        var s = ((mTotal - m) * 60.0).toInt()
        if (s >= 60) { s -= 60; m += 1 }
        if (m >= 60) { m -= 60; h += 1 }
        if (h >= 24) h -= 24
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    /** 度 → "sDD*MM:SS"（赤纬），OnStep :Sd 认这个格式 */
    fun decToDms(decDeg: Double): String {
        val sign = if (decDeg < 0) "-" else "+"
        val a = abs(decDeg)
        var d = a.toInt()
        val mTotal = (a - d) * 60.0
        var m = mTotal.toInt()
        var s = ((mTotal - m) * 60.0).toInt()
        if (s >= 60) { s -= 60; m += 1 }
        if (m >= 60) { m -= 60; d += 1 }
        return String.format(Locale.US, "%s%02d*%02d:%02d", sign, d, m, s)
    }

    /** 度 → "12°34′"（给人看的赤纬） */
    fun decPretty(decDeg: Double): String {
        val sign = if (decDeg < 0) "−" else "+"
        val a = abs(decDeg)
        val d = a.toInt()
        val m = ((a - d) * 60.0).toInt()
        return String.format(Locale.US, "%s%d°%02d′", sign, d, m)
    }

    /** 小时 → "HH:MM:SS"（固件 :GS# 的格式，演示模式也用这个返回） */
    fun formatHms(hours: Double): String {
        var h = hours.toInt()
        var m = ((hours - h) * 60.0).toInt()
        var s = (((hours - h) * 60.0 - m) * 60.0).roundToIntSafe()
        if (s >= 60) { s -= 60; m += 1 }
        if (m >= 60) { m -= 60; h += 1 }
        if (h >= 24) h -= 24
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun Double.roundToIntSafe(): Int = Math.round(this).toInt()

    /** 解析固件回包 "HH:MM:SS" 或 "HH:MM:SS.SS" → 小时 */
    fun parseHms(hms: String): Double? {
        val t = hms.trim()
        if (t.isEmpty()) return null
        val parts = t.split(":")
        val h = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val m = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val s = parts.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        return h + m / 60.0 + s / 3600.0
    }

    /** 解析固件回包 "+33*42:00" / "-08*12" → 度（赤纬、纬度通用） */
    fun parseDms(dms: String): Double? {
        val t = dms.trim().replace("'", "*").replace('’', '*')
        if (t.isEmpty()) return null
        val sign = if (t.startsWith("-")) -1.0 else 1.0
        val body = t.removePrefix("+").removePrefix("-")
        val degPart = body.substringBefore("*", body).replace("*", "")
        val d = degPart.toDoubleOrNull() ?: return null
        val rest = if (body.contains("*")) body.substringAfter("*") else ""
        val m = rest.substringBefore(":").toDoubleOrNull() ?: 0.0
        val s = if (rest.contains(":")) rest.substringAfter(":").toDoubleOrNull() ?: 0.0 else 0.0
        return sign * (abs(d) + m / 60.0 + s / 3600.0)
    }

    /** 视场直径（度）由像素比例与画幅算：2.60″/px × 宽 1920 → 1.39° */
    fun fovFromScale(arcsecPerPx: Double, widthPx: Int, heightPx: Int): Pair<Double, Double> {
        val w = arcsecPerPx * widthPx / 3600.0
        val h = arcsecPerPx * heightPx / 3600.0
        return Pair(w, h)
    }

    /** 单位向量点积（调试用） */
    fun dot(alt1: Double, az1: Double, alt2: Double, az2: Double): Double {
        val a1 = Math.toRadians(alt1); val z1 = Math.toRadians(az1)
        val a2 = Math.toRadians(alt2); val z2 = Math.toRadians(az2)
        return sin(a1) * sin(a2) + cos(a1) * cos(a2) * cos(z1 - z2)
    }

    /** 两点球面距离（度），与 separation 等价但更稳，用于点击命中判定 */
    fun angDist(alt1: Double, az1: Double, alt2: Double, az2: Double): Double =
        Math.toDegrees(kotlin.math.acos(dot(alt1, az1, alt2, az2).coerceIn(-1.0, 1.0)))

    /** 球面上两点之间的单位向量距离的一半（chord），仅供内部使用 */
    internal fun chordHalf(alt1: Double, az1: Double, alt2: Double, az2: Double): Double =
        sqrt((1.0 - dot(alt1, az1, alt2, az2).coerceIn(-1.0, 1.0)) / 2.0)
}
