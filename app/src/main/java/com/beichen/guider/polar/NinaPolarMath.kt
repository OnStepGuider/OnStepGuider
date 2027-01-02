package com.beichen.guider.polar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * IndigoObservatory（IndigoObservatory）三点极轴算法主模块 —— 忠实移植自其 Kotlin polar 包 + Rust polar.rs。
 * 算法源头是 N.I.N.A. Three Point Polar Alignment 插件的 PolarErrorDetermination /
 * ContinuousPolarErrorEstimator / PolarMountRotation。
 *
 * 采用 NINA 的局部水平坐标约定：x=北, y=西, z=天顶（与本项目 SkyMath 的 ENU 不同，
 * 这里单独封装，互不干扰）。
 */
object NinaPolarMath {
    private const val SIDEREAL_DAY_SECONDS = 86164.09053083288
    // TPPA PolarErrorDetermination 的单位球弦长下限（约 0.21″）和共线判据。
    private const val MIN_CHORD = 1e-6
    private const val MIN_ANGLE_SIN = 1e-6

    /** 局部水平向量：x=北, y=西, z=天顶 */
    data class VecNWZ(val x: Double, val y: Double, val z: Double) {
        val length: Double get() = sqrt(x * x + y * y + z * z)
        fun unit(): VecNWZ {
            val l = length
            return if (l == 0.0) VecNWZ(0.0, 0.0, 0.0) else VecNWZ(x / l, y / l, z / l)
        }
        /** → (高度°, 方位°)，方位从正北向东（归一化 [0,360)） */
        fun toTopo(): NinaAstro.Topo {
            val horizontal = hypot(x, y)
            if (horizontal == 0.0 && z == 0.0) return NinaAstro.Topo(0.0, 0.0)
            return NinaAstro.Topo(
                atan2(z, horizontal) * 180.0 / PI,
                NinaAstro.normDeg(atan2(-y, x) * 180.0 / PI),
            )
        }
        operator fun plus(o: VecNWZ) = VecNWZ(x + o.x, y + o.y, z + o.z)
        operator fun minus(o: VecNWZ) = VecNWZ(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Double) = VecNWZ(x * s, y * s, z * s)
        operator fun unaryMinus() = VecNWZ(-x, -y, -z)
        infix fun dot(o: VecNWZ) = x * o.x + y * o.y + z * o.z

        companion object {
            fun fromTopo(t: NinaAstro.Topo): VecNWZ {
                val theta = -t.azimuthDeg * PI / 180.0
                val phi = PI / 2.0 - t.altitudeDeg * PI / 180.0
                return VecNWZ(cos(theta) * sin(phi), sin(theta) * sin(phi), cos(phi))
            }
            fun cross(a: VecNWZ, b: VecNWZ) = VecNWZ(
                a.y * b.z - a.z * b.y,
                a.z * b.x - a.x * b.z,
                a.x * b.y - a.y * b.x,
            )
            /** 三点所在平面法线 = 旋转轴 */
            fun planeNormal(a: VecNWZ, b: VecNWZ, c: VecNWZ): VecNWZ =
                cross(b - a, c - b).unit()

            /** 罗德里格旋转：绕单位轴 axis 旋转 degrees */
            fun rotate(v: VecNWZ, axis: VecNWZ, degrees: Double): VecNWZ {
                val r = degrees * PI / 180.0
                return v * cos(r) + cross(axis, v) * sin(r) + axis * (axis dot v) * (1.0 - cos(r))
            }
        }
    }

    val ZENITH = VecNWZ(0.0, 0.0, 1.0)
    val WEST = VecNWZ(0.0, 1.0, 0.0)

    /** 一次带观测时刻的 J2000 解析点 */
    data class SolvePoint(val raDeg: Double, val decDeg: Double, val epochMillis: Long)

    /** 在 J2000 中也要排重。重复照片若带上新的曝光时间，地球自转会让地平向量看起来不同。 */
    internal fun sameField(p: SolvePoint, raDeg: Double, decDeg: Double): Boolean =
        PlateSolveMath.separationDeg(p.raDeg, p.decDeg, raDeg, decDeg) < Math.toDegrees(MIN_CHORD)

    /** 球面角距至多为轴转角。跟踪和地球自转各留一份余量，另容许 1° 的行程回读误差。
     * 没有下限，靠近机械轴时即便旋转很大视场中心也可能只挪动一点。 */
    internal fun exceedsTravel(a: SolvePoint, b: SolvePoint, travelDeg: Double): Boolean {
        val separation = PlateSolveMath.separationDeg(a.raDeg, a.decDeg, b.raDeg, b.decDeg)
        val elapsedSeconds = abs(b.epochMillis - a.epochMillis) / 1000.0
        return separation > abs(travelDeg) + 2 * 360.0 * elapsedSeconds / SIDEREAL_DAY_SECONDS + 1.0
    }

    /** 极轴对准误差结果（度 + 角分便捷属性） */
    data class AlignmentResult(
        val axisAzimuthDeg: Double,
        val axisAltitudeDeg: Double,
        val altitudeErrorDeg: Double,
        val azimuthErrorDeg: Double,
        val totalErrorDeg: Double,
    ) {
        val altitudeErrorArcMin get() = altitudeErrorDeg * 60.0
        val azimuthErrorArcMin get() = azimuthErrorDeg * 60.0
        val totalErrorArcMin get() = totalErrorDeg * 60.0
    }

    /** 修正视场信息（靠近正东/正西时方位螺丝几乎不动，估计不可靠） */
    data class CorrectionFieldInfo(val azimuthDeg: Double, val altitudeDeg: Double, val distanceToEastWestDeg: Double) {
        val nearEastWest: Boolean get() = distanceToEastWestDeg <= 5.0
    }

    /** 由站点折射参数求「天极高度」：真极=|纬度|；折射极=对 |纬度| 再加折射抬升。 */
    private fun poleAltitude(latitudeDeg: Double, refr: NinaAstro.RefractionParams, correctForRefraction: Boolean): Double {
        val geometric = abs(latitudeDeg)
        if (correctForRefraction) return geometric
        val refracted = NinaAstro.refractedAltitudeDeg(geometric, NinaAstro.refractionConstants(refr))
        return if (refracted.isFinite()) refracted else geometric
    }

    private fun alignmentResult(northern: Boolean, poleAltDeg: Double, altitudeDeg: Double, azimuthDeg: Double): AlignmentResult {
        val altErr = if (northern) altitudeDeg - poleAltDeg else poleAltDeg - altitudeDeg
        val azErr = if (northern) {
            NinaAstro.normSignedDeg(azimuthDeg)
        } else {
            NinaAstro.normSignedDeg(azimuthDeg + 180.0)
        }
        return AlignmentResult(azimuthDeg, altitudeDeg, altErr, azErr, hypot(altErr, azErr))
    }

    /** TPPA 的架台赤纬检查只用于提示。OnStep 低精度回包还须排除一个量化步长。 */
    data class MountDeclination(val spreadArcsec: Double, val resolutionArcsec: Double) {
        val exceedsThreshold: Boolean get() = spreadArcsec > maxOf(2.0, resolutionArcsec) + 1e-6
    }

    /**
     * 极轴测定：由三点确定轴向量 + 初始误差。忠实移植 polar.rs::determine_axis。
     * @param correctForRefraction true=以真极为参考；false=以折射极为参考
     */
    data class Determination(
        val axis: VecNWZ,
        val initial: AlignmentResult,
        val poleAltitudeDeg: Double,
        val northern: Boolean,
        val latitudeDeg: Double,
        val refraction: NinaAstro.RefractionParams,
        val correctForRefraction: Boolean,
        val referenceFrame: SolvePoint,
        val mountDeclination: MountDeclination?,
    ) {
        /** 轴向量 → 误差（给定地平高度/方位） */
        fun errorFor(altitudeDeg: Double, azimuthDeg: Double): AlignmentResult {
            val pole = poleAltitude(latitudeDeg, refraction, correctForRefraction)
            return alignmentResult(northern, pole, altitudeDeg, azimuthDeg)
        }

        /** 由残余误差反推一个同结构的 AlignmentResult */
        fun resultForResidual(azErrDeg: Double, altErrDeg: Double): AlignmentResult {
            val direction = axisDirection(northern, poleAltitudeDeg, azErrDeg, altErrDeg)
            return AlignmentResult(
                direction.azimuthDeg, direction.altitudeDeg, altErrDeg, azErrDeg, hypot(altErrDeg, azErrDeg),
            )
        }

        fun correctionFieldInfo(frame: SolvePoint, site: NinaAstro.Site): CorrectionFieldInfo {
            val topo = NinaAstro.j2000ToTopocentric(frame.raDeg, frame.decDeg, frame.epochMillis, site, refraction)
            return correctionFieldInfoForTopo(topo.altitudeDeg, topo.azimuthDeg)
        }

        val initialErrorLarge: Boolean get() = initial.totalErrorDeg > 2.0 && initial.totalErrorDeg <= 10.0
        val initialErrorHuge: Boolean get() = initial.totalErrorDeg > 10.0
    }

    fun correctionFieldInfoForTopo(altDeg: Double, azDeg: Double): CorrectionFieldInfo {
        val dEast = abs(NinaAstro.normSignedDeg(azDeg - 90.0))
        val dWest = abs(NinaAstro.normSignedDeg(azDeg - 270.0))
        return CorrectionFieldInfo(azDeg, altDeg, min(dEast, dWest))
    }

    /**
     * 由三个解析点（J2000）求极轴测定。
     * @param points 恰好三个，顺序任意（算法对顺序不敏感）
     * @param mountDeclination 仅附带架台回读的检查结果，不参与拟合。缺失时不能用解算赤纬代替。
     */
    fun determine(
        points: List<SolvePoint>,
        site: NinaAstro.Site,
        refraction: NinaAstro.RefractionParams = NinaAstro.RefractionParams.STANDARD,
        correctForRefraction: Boolean = true,
        referenceFrame: SolvePoint? = null,
        mountDeclination: MountDeclination? = null,
    ): Determination? {
        if (points.size != 3 || points.any { !it.raDeg.isFinite() || it.decDeg !in -90.0..90.0 } ||
            site.latitudeDeg !in -90.0..90.0 || !site.longitudeDeg.isFinite()) return null
        for (i in 1..2) for (j in 0 until i) {
            if (sameField(points[j], points[i].raDeg, points[i].decDeg)) return null
        }
        val vectors = points.map { p ->
            val topo = NinaAstro.j2000ToTopocentric(p.raDeg, p.decDeg, p.epochMillis, site, refraction)
            VecNWZ.fromTopo(topo)
        }
        val northern = site.latitudeDeg >= 0.0
        val ab = vectors[1] - vectors[0]
        val bc = vectors[2] - vectors[1]
        val ac = vectors[2] - vectors[0]
        if (minOf(ab.length, bc.length, ac.length) < MIN_CHORD) return null
        val normal = VecNWZ.cross(ab, bc)
        if (!normal.length.isFinite() || normal.length < 1e-7 ||
            normal.length / (ab.length * bc.length) < MIN_ANGLE_SIN) return null
        var axis = normal.unit()
        if ((northern && axis.x < 0.0) || (!northern && axis.x > 0.0)) axis = -axis
        val axisTopo = axis.toTopo()
        val poleAlt = poleAltitude(site.latitudeDeg, refraction, correctForRefraction)
        val initial = alignmentResult(northern, poleAlt, axisTopo.altitudeDeg, axisTopo.azimuthDeg)
        return Determination(
            axis, initial, poleAlt, northern, site.latitudeDeg, refraction, correctForRefraction,
            referenceFrame ?: points.last(), mountDeclination,
        )
    }

    /** 由已知极轴方向反推三个合成解析点（演示/软件工作流用）：绕极轴按给定角度旋转视场。 */
    fun simulate(
        axisTopo: NinaAstro.Topo,
        firstField: NinaAstro.Topo,
        rotationsDeg: List<Double>,
        epochMillis: Long,
        site: NinaAstro.Site,
        refraction: NinaAstro.RefractionParams,
    ): List<SolvePoint> {
        val axisVec = VecNWZ.fromTopo(axisTopo).unit()
        val fieldVec = VecNWZ.fromTopo(firstField).unit()
        return rotationsDeg.map { rot ->
            val rotated = VecNWZ.rotate(fieldVec, axisVec, rot)
            val eq = NinaAstro.topocentricToJ2000(rotated.toTopo().altitudeDeg, rotated.toTopo().azimuthDeg, epochMillis, site, refraction)
            SolvePoint(eq.raDeg, eq.decDeg, epochMillis)
        }
    }

    internal fun axisDirection(northern: Boolean, poleAlt: Double, azErr: Double, altErr: Double) =
        NinaAstro.Topo(
            if (northern) poleAlt + altErr else poleAlt - altErr,
            NinaAstro.normDeg(if (northern) azErr else 180.0 + azErr),
        )

    /**
     * TPPA ContinuousPolarErrorEstimator (56d2778a)。参考视场先归算到拍摄时刻的地平系，
     * 再绕实际极轴按恒星时推转。直接在当前时刻重算同一个 J2000 中心会隐含极轴已对准。
     */
    internal fun trackedField(
        ref: SolvePoint, epoch: Long, site: NinaAstro.Site,
        refraction: NinaAstro.RefractionParams?, axis: VecNWZ,
    ): VecNWZ {
        val topo = NinaAstro.j2000ToTopocentric(ref.raDeg, ref.decDeg, ref.epochMillis, site, refraction)
        val field = VecNWZ.fromTopo(topo)
        if (epoch == ref.epochMillis) return field
        val seconds = (epoch.toDouble() - ref.epochMillis) / 1000.0
        val sign = if (site.latitudeDeg >= 0.0) -1.0 else 1.0
        return VecNWZ.rotate(field, axis, sign * 360.0 * seconds / SIDEREAL_DAY_SECONDS)
    }

    /** 旋钮运动学：给定初始误差与残余误差，把参考向量按「绕天顶转方位 + 绕西轴转高度」变换。 */
    fun rotateForResidual(
        vector: VecNWZ,
        initAzErr: Double, initAltErr: Double,
        residualAzErr: Double, residualAltErr: Double,
        inverse: Boolean = false,
    ): VecNWZ = if (inverse) {
        val meridian = VecNWZ.rotate(vector, ZENITH, residualAzErr)
        val altitude = VecNWZ.rotate(meridian, WEST, residualAltErr - initAltErr)
        VecNWZ.rotate(altitude, ZENITH, -initAzErr)
    } else {
        val meridian = VecNWZ.rotate(vector, ZENITH, initAzErr)
        val altitude = VecNWZ.rotate(meridian, WEST, initAltErr - residualAltErr)
        VecNWZ.rotate(altitude, ZENITH, -residualAzErr)
    }

    /** 校准视场经螺丝调整后的目标地平位置（供图上校正几何/未来扩展） */
    fun destinationTopo(
        d: Determination,
        azimuthAngleDeg: Double,
        altitudeAngleDeg: Double,
        epochMillis: Long,
        site: NinaAstro.Site,
    ): NinaAstro.Topo {
        val refVec = trackedField(d.referenceFrame, epochMillis, site, d.refraction, d.axis)
        val rotated = rotateForResidual(
            refVec,
            d.initial.azimuthErrorDeg, d.initial.altitudeErrorDeg,
            d.initial.azimuthErrorDeg - azimuthAngleDeg,
            d.initial.altitudeErrorDeg - altitudeAngleDeg,
        )
        return rotated.toTopo()
    }
}
