package com.beichen.guider.polar

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.PI

/**
 * 三点极轴对准求解器（纯数学，无 Android 依赖，便于单元测试）。
 *
 * 原理（对标 N.I.N.A. Three Point Polar Alignment / isbeorn 插件）：
 *  赤道仪绕赤经轴（极轴）旋转时，视场里任意一个固定方向都在天球上画一个圆，
 *  该圆所在平面的法线就是极轴指向。绕极轴转三个角度、各解析出视场中心的
 *  赤道坐标 (RA, Dec)，三点即可唯一确定这个法线：
 *      n = normalize( (v2 - v1) × (v3 - v1) )
 *  再把 n 与「本地理论天极」比较，差值分解到地平坐标的高度/方位两个方向，
 *  得到用户需要拧的高度螺丝/方位螺丝误差。
 *
 * 坐标约定：赤道直角坐标 x=cosδ·cosα, y=cosδ·sinα, z=sinδ（z 指向北天极）。
 */
object PolarAlignSolver {

    /** 一次解析得到的视场中心赤道坐标（角度制） */
    data class SkyPoint(val raDeg: Double, val decDeg: Double)

    /** 求解结果（角度单位：角分 arcmin） */
    data class Result(
        /** 拟合出的极轴指向（赤道坐标） */
        val poleRaDeg: Double,
        val poleDecDeg: Double,
        /** 极轴与理论天极的夹角，角分 */
        val totalErrorArcmin: Double,
        /** 高度方向误差（带符号，角分）：>0 表示极轴偏高，需要降低 */
        val altitudeErrorArcmin: Double,
        /** 方位方向误差（带符号，角分）：>0 表示极轴偏东（北半球），需要往西调 */
        val azimuthErrorArcmin: Double,
        /** 三点拟定圆的质量（0..1，越接近 1 越可靠）：展开角越大、越不共线越好 */
        val quality: Double,
        val solverLabel: String? = null,
    ) {
        /** 给用户看的调整建议（中文） */
        fun advice(): String = buildString {
            append("极轴总误差 %.1f′（%.0f″）。\n".format(totalErrorArcmin, totalErrorArcmin * 60))
            append("先调误差较大的轴：\n")
            if (altitudeErrorArcmin < 0) {
                append("· 高度：偏低 %.1f′ → 抬高极轴（松开高度螺栓，垫高/升高）\n".format(kotlin.math.abs(altitudeErrorArcmin)))
            } else {
                append("· 高度：偏高 %.1f′ → 降低极轴（松开高度螺栓，压低）\n".format(altitudeErrorArcmin))
            }
            append(if (azimuthErrorArcmin >= 0) {
                "· 方位：偏东 %.1f′ → 向西转动赤道仪\n".format(azimuthErrorArcmin)
            } else {
                "· 方位：偏西 %.1f′ → 向东转动赤道仪\n".format(kotlin.math.abs(azimuthErrorArcmin))
            })
            append("提示：不同赤道仪螺丝方向可能相反，以误差数值变小为准；")
            append("两轴都调到 <1′ 后可重跑一遍复测。")
        }
    }

    data class Vec3(val x: Double, val y: Double, val z: Double) {
        operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
        fun cross(o: Vec3) = Vec3(
            y * o.z - z * o.y,
            z * o.x - x * o.z,
            x * o.y - y * o.x,
        )
        fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
        fun len() = sqrt(dot(this))
        fun norm(): Vec3 {
            val l = len()
            return if (l < 1e-12) Vec3(0.0, 0.0, 0.0) else Vec3(x / l, y / l, z / l)
        }
    }

    fun rad(d: Double) = d * PI / 180.0
    fun deg(r: Double) = r * 180.0 / PI

    private fun unit(p: SkyPoint): Vec3 {
        val dec = rad(p.decDeg)
        val ra = rad(p.raDeg)
        return Vec3(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
    }

    /**
     * 由三点视场中心求极轴误差。
     * @param points 至少 3 个（多余的点取前 3 个）
     * @param latitudeDeg 站点纬度（北正南负）
     * @param lstHours 本地恒星时（小时），用于把赤道误差分解到地平的高度/方位
     */
    fun solve(points: List<SkyPoint>, latitudeDeg: Double, lstHours: Double): Result? {
        if (points.size < 3) return null
        val v1 = unit(points[0])
        val v2 = unit(points[1])
        val v3 = unit(points[2])

        // 三点所在平面的法线 = 极轴方向
        val n = (v2 - v1).cross(v3 - v1).norm()
        if (n.len() < 0.5) return null // 三点共线/重合，无法确定平面

        // 约定极轴指向本半球天极：北半球 z>0，南半球 z<0
        val poleSign = if (latitudeDeg >= 0) 1.0 else -1.0
        val axis = if (n.z * poleSign < 0) Vec3(-n.x, -n.y, -n.z) else n

        val poleDecDeg = deg(asin(axis.z.coerceIn(-1.0, 1.0)))
        val poleRaDeg = (deg(atan2(axis.y, axis.x)) + 360.0) % 360.0

        // 理论天极在赤道坐标的单位向量（Dec=±90°）
        val ideal = Vec3(0.0, 0.0, poleSign)
        val cosAng = (axis.dot(ideal)).coerceIn(-1.0, 1.0)
        val totalArcmin = deg(acos(cosAng)) * 60.0

        // ---- 把误差分解到地平坐标的高度 / 方位 ----
        // 在理想极点处建立局部切平面基（随站点纬度、恒星时旋转）：
        //   高度增大方向 eAlt、方位增大方向 eAz
        // 把 (axis - ideal) 投影上去即为带符号误差。
        val lat = rad(latitudeDeg)
        val lst = rad(lstHours * 15.0)

        // 理想极点 Unit 向量在赤道直角坐标 = (0,0,±1)。
        // 绕 z 轴转到时角系，再绕 y 轴转 (90°-lat) 到地平系（ENU: 东/北/天顶）。
        fun toEnu(v: Vec3): Vec3 {
            // 时角系：相对 LST 转 -lst
            val xh = v.x * kotlin.math.cos(lst) + v.y * kotlin.math.sin(lst)
            val yh = -v.x * kotlin.math.sin(lst) + v.y * kotlin.math.cos(lst)
            val zh = v.z
            // 时角系 → ENU：east=-yh, north=-sinLat*xh+cosLat*zh, up=cosLat*xh+sinLat*zh
            return Vec3(-yh, -sin(lat) * xh + cos(lat) * zh, cos(lat) * xh + sin(lat) * zh)
        }

        val nEnu = toEnu(axis)
        val pEnu = toEnu(ideal)
        val dEnu = nEnu - pEnu

        // 理想天极的地平高度 = |纬度|；在此处：
        //   eAlt = ( -sin(alt)*sin(az), -sin(alt)*cos(az), cos(alt) )
        //   eAz  = (  cos(az), -sin(az), 0 )
        // 对北半球理想极点：az=0（正北），alt=lat → eAlt=(0,-sin lat,cos lat), eAz=(1,0,0)
        // 对南半球理想极点：az=180（正南），alt=|lat| → 由 lat<0 同样代入下式自然成立。
        val azIdeal = if (latitudeDeg >= 0) 0.0 else PI
        val altIdeal = kotlin.math.abs(lat)
        val eAlt = Vec3(
            -sin(altIdeal) * sin(azIdeal),
            -sin(altIdeal) * cos(azIdeal),
            cos(altIdeal),
        )
        val eAz = Vec3(cos(azIdeal), -sin(azIdeal), 0.0)

        // 投影到角分（小角度近似：单位向量差 ≈ 角度弧度）
        val altArcmin = dEnu.dot(eAlt) * deg(1.0) * 60.0
        // 方位方向要乘 cos(alt) 的倒数才是真实方位角位移？——不，
        // eAz 已是地平切平面单位向量，内积直接给出该方向角位移（弧度）。
        // 南半球 az=180 时 eAz=(-1,0,0)，符号自然翻转，与用户直觉一致。
        val azArcmin = dEnu.dot(eAz) * deg(1.0) * 60.0

        // 拟定圆质量：三边中最小夹角越大越好；共线时质量趋 0
        val a = (v2 - v1).len()
        val b = (v3 - v2).len()
        val c = (v3 - v1).len()
        val area = (v2 - v1).cross(v3 - v1).len() / 2.0
        val perim = a + b + c
        val quality = if (perim < 1e-9) 0.0 else (4.0 * sqrt(3.0) * area / (perim * perim)).coerceIn(0.0, 1.0)

        return Result(
            poleRaDeg = poleRaDeg,
            poleDecDeg = poleDecDeg,
            totalErrorArcmin = totalArcmin,
            altitudeErrorArcmin = altArcmin,
            azimuthErrorArcmin = azArcmin,
            quality = quality,
        )
    }

    /** 把赤道单位向量转成 ENU（东/北/天顶）——供演示解析器合成带误差的指向 */
    private fun equatorialToEnuVec(v: Vec3, latitudeDeg: Double, lstHours: Double): Vec3 {
        val lat = rad(latitudeDeg)
        val lst = rad(lstHours * 15.0)
        val xh = v.x * cos(lst) + v.y * sin(lst)
        val yh = -v.x * sin(lst) + v.y * cos(lst)
        val zh = v.z
        return Vec3(-yh, -sin(lat) * xh + cos(lat) * zh, cos(lat) * xh + sin(lat) * zh)
    }

    private fun enuToEquatorialVec(v: Vec3, latitudeDeg: Double, lstHours: Double): Vec3 {
        val lat = rad(latitudeDeg)
        val lst = rad(lstHours * 15.0)
        // ENU → 时角系（正变换的逆）：
        // 正变换 north = -sinLat*xh + cosLat*zh, up = cosLat*xh + sinLat*zh
        // 该矩阵自逆，故 xh = -sinLat*north + cosLat*up, zh = cosLat*north + sinLat*up
        val xh = -sin(lat) * v.y + cos(lat) * v.z
        val yh = -v.x
        val zh = cos(lat) * v.y + sin(lat) * v.z
        // 时角系 → 赤道系（绕 z 转 +lst）
        return Vec3(xh * cos(lst) - yh * sin(lst), xh * sin(lst) + yh * cos(lst), zh).norm()
    }

    /**
     * 演示用：按给定的「高度/方位误差（角分）」算出赤道仪真实极轴指向。
     * 理论天极 ENU 出发，沿高度方向走 altErr、沿方位方向走 azErr，再转回赤道坐标。
     */
    fun misalignedPole(latitudeDeg: Double, lstHours: Double, altErrArcmin: Double, azErrArcmin: Double): SkyPoint {
        val poleSign = if (latitudeDeg >= 0) 1.0 else -1.0
        val idealEnu = equatorialToEnuVec(Vec3(0.0, 0.0, poleSign), latitudeDeg, lstHours)
        val azIdeal = if (latitudeDeg >= 0) 0.0 else PI
        val altIdeal = kotlin.math.abs(rad(latitudeDeg))
        val eAlt = Vec3(-sin(altIdeal) * sin(azIdeal), -sin(altIdeal) * cos(azIdeal), cos(altIdeal))
        val eAz = Vec3(cos(azIdeal), -sin(azIdeal), 0.0)
        val aRad = rad(altErrArcmin / 60.0)
        val zRad = rad(azErrArcmin / 60.0)
        val tilted = Vec3(
            idealEnu.x + eAlt.x * aRad + eAz.x * zRad,
            idealEnu.y + eAlt.y * aRad + eAz.y * zRad,
            idealEnu.z + eAlt.z * aRad + eAz.z * zRad,
        ).norm()
        val eq = enuToEquatorialVec(tilted, latitudeDeg, lstHours)
        val dec = deg(asin(eq.z.coerceIn(-1.0, 1.0)))
        val ra = (deg(atan2(eq.y, eq.x)) + 360.0) % 360.0
        return SkyPoint(ra, dec)
    }

    /** 绕任意单位轴旋转一个赤道坐标点（罗德里格公式） */
    fun rotateAboutAxis(p: SkyPoint, axis: Vec3, deltaDeg: Double): SkyPoint {
        val k = axis.norm()
        val v = unit(p)
        val th = rad(deltaDeg)
        val c = cos(th)
        val s = sin(th)
        val kv = k.cross(v)
        val kdv = k.dot(v)
        val r = Vec3(
            v.x * c + kv.x * s + k.x * kdv * (1 - c),
            v.y * c + kv.y * s + k.y * kdv * (1 - c),
            v.z * c + kv.z * s + k.z * kdv * (1 - c),
        ).norm()
        val dec = deg(asin(r.z.coerceIn(-1.0, 1.0)))
        val ra = (deg(atan2(r.y, r.x)) + 360.0) % 360.0
        return SkyPoint(ra, dec)
    }

    /** 把天极向量旋转到 misalignedPole 所需的旋转轴（k = z × pole） */
    fun poleTiltAxis(latitudeDeg: Double, misaligned: SkyPoint): Vec3 {
        val poleSign = if (latitudeDeg >= 0) 1.0 else -1.0
        val target = unit(misaligned)
        val z = Vec3(0.0, 0.0, poleSign)
        return z.cross(target).norm()
    }

    /** 天极向量旋转到 misalignedPole 所需的旋转角（度） */
    fun poleTiltAngle(latitudeDeg: Double, misaligned: SkyPoint): Double {
        val poleSign = if (latitudeDeg >= 0) 1.0 else -1.0
        val target = unit(misaligned)
        return deg(acos((target.z * poleSign).coerceIn(-1.0, 1.0)))
    }
}
