package com.beichen.guider.sky

import android.view.Surface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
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
     * 恒星时推进允许的最大单次时间断层。超过这个间隔（切后台、系统休眠、手动改系统时间）
     * 不做累加，由调用方重新向固件读 :GS 校准，避免星图一次性飞转甚至反复飞转。
     */
    const val MAX_LST_STEP_MS = 10L * 60L * 1000L

    /**
     * 按真实经过的时间推进本地恒星时（小时），并归一化到 [0,24)。
     *
     * 注意：360.98564736629° 是「一个太阳日」的自转量（localSiderealHours 里乘的是天数 d），
     * 不是每小时的量。换算到每小时必须除以 24 → 15.04106864°/h，即恒星时速率
     * 1.00273790935 小时/小时。切勿把该常数直接乘「小时数」，否则时间会快 24 倍。
     */
    fun advanceLstHours(lstHours: Double, elapsedMillis: Long): Double {
        if (elapsedMillis <= 0L) return norm360(lstHours * 15.0) / 15.0
        val hours = elapsedMillis.coerceAtMost(MAX_LST_STEP_MS) / 3_600_000.0
        return norm360(lstHours * 15.0 + hours * (360.98564736629 / 24.0)) / 15.0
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

    /**
     * 地平坐标 → 赤道坐标（[altAz] 的严格逆变换）。
     * @param altDeg 高度角，地平线上为正
     * @param azDeg 方位角，从正北向东（与 [altAz] 返回一致）
     * @return Pair(赤经°, 赤纬°)
     *
     * 球面天文标准式：sin δ = sinφ·sin a + cosφ·cos a·cos A（A 自北向东）；
     * 时角 H = atan2(−cos a·sin A, (sin a − sinφ·sinδ)/cosφ)，RA = LST·15 − H。
     * 已用 5 组坐标验证与 [altAz] 互逆，误差 < 1e-9°。
     */
    fun raDecFromAltAz(altDeg: Double, azDeg: Double, lstHours: Double, latDeg: Double): Pair<Double, Double> {
        val a = Math.toRadians(altDeg)
        val A = Math.toRadians(azDeg)
        val lat = Math.toRadians(latDeg)
        val sinDec = sin(lat) * sin(a) + cos(lat) * cos(a) * cos(A)
        val dec = asin(maxOf(-1.0, minOf(1.0, sinDec)))
        val cosDec = cos(dec)
        val sinH = -cos(a) * sin(A) / cosDec
        val cosH = (sin(a) - sin(lat) * sinDec) / (cos(lat) * cosDec)
        val h = atan2(sinH, cosH)
        val ra = norm360(lstHours * 15.0 - Math.toDegrees(h))
        return Pair(ra, Math.toDegrees(dec))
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

    // ------------------------------------------------------------------ 3D 相机基与四元数（参考 Stellarium Web Engine）

    /** 世界 ENU 坐标系单位向量：x=东、y=北、z=天顶 */
    data class Vec3(val x: Double, val y: Double, val z: Double) {
        fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z
        fun cross(o: Vec3): Vec3 = Vec3(
            y * o.z - z * o.y,
            z * o.x - x * o.z,
            x * o.y - y * o.x,
        )
        fun len(): Double = sqrt(x * x + y * y + z * z)
        fun normalized(): Vec3 {
            val l = len()
            return if (l > 1e-12) Vec3(x / l, y / l, z / l) else Vec3(0.0, 1.0, 0.0)
        }
        operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)
        operator fun plus(o: Vec3): Vec3 = Vec3(x + o.x, y + o.y, z + o.z)
        operator fun minus(o: Vec3): Vec3 = Vec3(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Double): Vec3 = Vec3(x * s, y * s, z * s)
    }

    /**
     * 完整三维天球相机坐标系（右手正交基，位于世界 ENU 空间）：
     * - [right]   = 屏幕向右单位向量（uR）
     * - [up]      = 屏幕向上单位向量（uU）
     * - [forward] = 相机视线向前单位向量（uZ，指向天球）
     * 手性约定：right × up = -forward，等价于 up × right = forward。
     *
     * 相比仅存 (alt, az) 两个欧拉角：
     * 1) 完全无天顶万向锁（alt → ±90° 平滑穿越）；
     * 2) 原生携带屏幕滚转（roll）与横竖屏旋转状态，AR 模式下竖屏/左横屏/右横屏方向始终与人眼 1:1 对齐。
     */
    data class CameraBasis(
        val right: Vec3,
        val up: Vec3,
        val forward: Vec3,
    ) {
        fun orthonormalized(): CameraBasis {
            val f = forward.normalized()
            val uProj = up - f * up.dot(f)
            val u = if (uProj.len() > 1e-9) {
                uProj.normalized()
            } else {
                // 退化兜底：挑一个与 f 不共线的参考轴
                val ref = if (abs(f.z) < 0.9) Vec3(0.0, 0.0, 1.0) else Vec3(0.0, 1.0, 0.0)
                (ref - f * ref.dot(f)).normalized()
            }
            val r = f.cross(u).normalized() // 因为 u × r = f => r = f × u
            val uClean = r.cross(f).normalized()
            return CameraBasis(r, uClean, f)
        }

        /** 提取 (altDeg, azDeg, rollDeg)；在天顶附近自动借用 up 向量给出稳定方位角 */
        fun toAltAzRoll(): Triple<Double, Double, Double> {
            val alt = Math.toDegrees(asin(forward.z.coerceIn(-1.0, 1.0)))
            val horiz = hypot(forward.x, forward.y)
            val az = if (horiz > 1e-4) {
                norm360(Math.toDegrees(atan2(forward.x, forward.y)))
            } else {
                // 正对天顶/天底时，用屏幕下方(-up)指向的水平方向定义方位角，避免跳变
                val ref = if (forward.z >= 0.0) -up else up
                norm360(Math.toDegrees(atan2(ref.x, ref.y)))
            }
            // 计算屏幕相对「地平水平」的滚转角 roll（右倾为正）
            val r0 = Vec3(cos(Math.toRadians(az)), -sin(Math.toRadians(az)), 0.0)
            val u0 = r0.cross(forward).normalized()
            val roll = Math.toDegrees(atan2(right.dot(u0), right.dot(r0)))
            return Triple(alt, az, norm180(roll))
        }

        companion object {
            /** 由地平坐标 (alt, az) 及可选屏幕滚转角 [rollDeg] 构造三维正交相机基 */
            fun fromAltAzRoll(altDeg: Double, azDeg: Double, rollDeg: Double = 0.0): CameraBasis {
                val aR = Math.toRadians(altDeg)
                val zR = Math.toRadians(azDeg)
                val f = Vec3(cos(aR) * sin(zR), cos(aR) * cos(zR), sin(aR))
                val r0 = Vec3(cos(zR), -sin(zR), 0.0)
                val u0 = Vec3(-sin(aR) * sin(zR), -sin(aR) * cos(zR), cos(aR))
                if (abs(rollDeg) < 1e-9) return CameraBasis(r0, u0, f)
                val rollR = Math.toRadians(rollDeg)
                val cr = cos(rollR)
                val sr = sin(rollR)
                val r = (r0 * cr + u0 * sr).normalized()
                val u = (u0 * cr - r0 * sr).normalized()
                return CameraBasis(r, u, f)
            }
        }
    }

    /** 单位四元数（用于无万向锁的 3D 球面线性插值 SLERP） */
    data class Quat(val w: Double, val x: Double, val y: Double, val z: Double) {
        fun normalized(): Quat {
            val l = sqrt(w * w + x * x + y * y + z * z)
            return if (l > 1e-12) Quat(w / l, x / l, y / l, z / l) else IDENTITY
        }

        fun angleDegTo(other: Quat): Double {
            val d = abs(w * other.w + x * other.x + y * other.y + z * other.z).coerceIn(0.0, 1.0)
            return Math.toDegrees(2.0 * acos(d))
        }

        /** 最短弧球面线性插值（t ∈ [0, 1]） */
        fun slerp(target: Quat, t: Double): Quat {
            val alpha = t.coerceIn(0.0, 1.0)
            var dot = w * target.w + x * target.x + y * target.y + z * target.z
            var tw = target.w; var tx = target.x; var ty = target.y; var tz = target.z
            if (dot < 0.0) {
                dot = -dot
                tw = -tw; tx = -tx; ty = -ty; tz = -tz
            }
            if (dot > 0.9995) {
                return Quat(
                    w + alpha * (tw - w),
                    x + alpha * (tx - x),
                    y + alpha * (ty - y),
                    z + alpha * (tz - z),
                ).normalized()
            }
            val theta0 = acos(dot.coerceIn(-1.0, 1.0))
            val sinTheta0 = sin(theta0)
            val s0 = sin((1.0 - alpha) * theta0) / sinTheta0
            val s1 = sin(alpha * theta0) / sinTheta0
            return Quat(
                s0 * w + s1 * tw,
                s0 * x + s1 * tx,
                s0 * y + s1 * ty,
                s0 * z + s1 * tz,
            ).normalized()
        }

        /**
         * 还原为 3D 相机正交基（对应右手旋转矩阵 [right, up, -forward]）。
         */
        fun toCameraBasis(): CameraBasis {
            val xx = x * x; val yy = y * y; val zz = z * z
            val xy = x * y; val xz = x * z; val yz = y * z
            val wx = w * x; val wy = w * y; val wz = w * z
            val r = Vec3(1.0 - 2.0 * (yy + zz), 2.0 * (xy + wz), 2.0 * (xz - wy))
            val u = Vec3(2.0 * (xy - wz), 1.0 - 2.0 * (xx + zz), 2.0 * (yz + wx))
            val back = Vec3(2.0 * (xz + wy), 2.0 * (yz - wx), 1.0 - 2.0 * (xx + yy))
            return CameraBasis(r, u, -back).orthonormalized()
        }

        companion object {
            val IDENTITY = Quat(1.0, 0.0, 0.0, 0.0)

            /** 由右手旋转矩阵 M = [right, up, -forward]（列向量）构造单位四元数（Shepperd 算法） */
            fun fromCameraBasis(b: CameraBasis): Quat {
                val c = b.orthonormalized()
                val m00 = c.right.x; val m01 = c.up.x; val m02 = -c.forward.x
                val m10 = c.right.y; val m11 = c.up.y; val m12 = -c.forward.y
                val m20 = c.right.z; val m21 = c.up.z; val m22 = -c.forward.z
                val trace = m00 + m11 + m22
                return when {
                    trace > 0.0 -> {
                        val s = sqrt(trace + 1.0) * 2.0
                        Quat(0.25 * s, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s)
                    }
                    m00 > m11 && m00 > m22 -> {
                        val s = sqrt(1.0 + m00 - m11 - m22) * 2.0
                        Quat((m21 - m12) / s, 0.25 * s, (m01 + m10) / s, (m02 + m20) / s)
                    }
                    m11 > m22 -> {
                        val s = sqrt(1.0 + m11 - m00 - m22) * 2.0
                        Quat((m02 - m20) / s, (m01 + m10) / s, 0.25 * s, (m12 + m21) / s)
                    }
                    else -> {
                        val s = sqrt(1.0 + m22 - m00 - m11) * 2.0
                        Quat((m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, 0.25 * s)
                    }
                }.normalized()
            }
        }
    }

    /** 将 (altDeg, azDeg) 转为世界 ENU 单位向量（x=东, y=北, z=天顶） */
    fun altAzToEnu(altDeg: Double, azDeg: Double): Vec3 {
        val a = Math.toRadians(altDeg)
        val z = Math.toRadians(azDeg)
        return Vec3(cos(a) * sin(z), cos(a) * cos(z), sin(a))
    }

    /**
     * 绕世界天顶 Z 轴旋转 ENU 向量，把磁北坐标系修正到真北坐标系：
     * 当磁偏角 [declinationDeg] 为东偏（正值）时，真方位 = 磁方位 + declinationDeg。
     */
    fun rotateEnuByDeclination(v: Vec3, declinationDeg: Double): Vec3 {
        if (abs(declinationDeg) < 1e-9) return v
        val d = Math.toRadians(declinationDeg)
        val cd = cos(d)
        val sd = sin(d)
        return Vec3(
            v.x * cd + v.y * sd,
            -v.x * sd + v.y * cd,
            v.z,
        )
    }

    /**
     * 从已经过 SensorManager.remapCoordinateSystem 对齐到当前屏幕坐标系的 3×3 矩阵
     * [screenR]（world_ENU = screenR * screen_XYZ）提取三维天球相机正交基。
     */
    fun cameraBasisFromScreenMatrix(
        screenR: FloatArray,
        declinationDeg: Double = 0.0,
    ): CameraBasis {
        val rawR = Vec3(screenR[0].toDouble(), screenR[3].toDouble(), screenR[6].toDouble())
        val rawU = Vec3(screenR[1].toDouble(), screenR[4].toDouble(), screenR[7].toDouble())
        val rawF = Vec3(-screenR[2].toDouble(), -screenR[5].toDouble(), -screenR[8].toDouble())
        val corrR = rotateEnuByDeclination(rawR, declinationDeg)
        val corrU = rotateEnuByDeclination(rawU, declinationDeg)
        val corrF = rotateEnuByDeclination(rawF, declinationDeg)
        return CameraBasis(corrR, corrU, corrF).orthonormalized()
    }

    /**
     * 从 Android 旋转矩阵 R（行主序 9 float，world_ENU = R * device_XYZ）+ 当前屏幕旋转角
     * [displayRotation]（Surface.ROTATION_0/90/180/270）+ 磁偏角 [declinationDeg]
     * 直接求屏幕对齐的三维天球相机正交基 (right, up, forward)：
     * - ROTATION_0   (竖屏):        screenRight = +devX, screenUp = +devY, forward = -devZ
     * - ROTATION_90  (左横屏/逆时针): screenRight = -devY, screenUp = +devX, forward = -devZ
     * - ROTATION_180 (倒竖屏):       screenRight = -devX, screenUp = -devY, forward = -devZ
     * - ROTATION_270 (右横屏/顺时针): screenRight = +devY, screenUp = -devX, forward = -devZ
     */
    fun cameraBasisFromRotationMatrix(
        r: FloatArray,
        displayRotation: Int,
        declinationDeg: Double = 0.0,
    ): CameraBasis {
        val devX = Vec3(r[0].toDouble(), r[3].toDouble(), r[6].toDouble())
        val devY = Vec3(r[1].toDouble(), r[4].toDouble(), r[7].toDouble())
        val devZ = Vec3(r[2].toDouble(), r[5].toDouble(), r[8].toDouble())

        val (rawR, rawU) = when (displayRotation) {
            Surface.ROTATION_90 -> (-devY) to devX
            Surface.ROTATION_180 -> (-devX) to (-devY)
            Surface.ROTATION_270 -> devY to (-devX)
            else -> devX to devY
        }
        val rawF = -devZ

        val corrR = rotateEnuByDeclination(rawR, declinationDeg)
        val corrU = rotateEnuByDeclination(rawU, declinationDeg)
        val corrF = rotateEnuByDeclination(rawF, declinationDeg)
        return CameraBasis(corrR, corrU, corrF).orthonormalized()
    }

    /**
     * 完整三维球极平面投影（支持任意滚转与横竖屏 AR 姿态，无天顶奇点）。
     * 返回无量纲平面坐标 (px=右正, py=上正)；点在相机背面时返回 null。
     */
    fun projectVec3D(v: Vec3, basis: CameraBasis): Pair<Double, Double>? {
        val cosC = v.dot(basis.forward)
        if (cosC < -0.002) return null
        val t = 2.0 / (1.0 + cosC)
        return Pair(t * v.dot(basis.right), t * v.dot(basis.up))
    }

    fun project3D(altDeg: Double, azDeg: Double, basis: CameraBasis): Pair<Double, Double>? =
        projectVec3D(altAzToEnu(altDeg, azDeg), basis)

    /** 完整三维球极反投影：无量纲屏幕坐标 (x=右正, y=上正) → 世界 ENU 单位向量 */
    fun unprojectVec3D(x: Double, y: Double, basis: CameraBasis): Vec3 {
        val r2 = x * x + y * y
        val inv = 1.0 / (1.0 + r2 * 0.25)
        val cs = (1.0 - r2 * 0.25) * inv
        return (basis.forward * cs + basis.right * (inv * x) + basis.up * (inv * y)).normalized()
    }
}
