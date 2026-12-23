package com.beichen.guider.polar

import kotlin.random.Random

/**
 * 可替换的「星图解析（plate solve）」接口：输入一帧图像 + 大致光学参数，
 * 输出这帧真实指向的视场中心赤道坐标。
 *
 * [DemoPlateSolver] 是演示模式（无相机时合成视场中心）；[CatalogPlateSolver] 是真实
 * 星表匹配实现。二者可互换注入，三点对准流程与求解算法完全不用改。
 */
interface PlateSolver {
    val displayName: String
    fun solve(
        luma: ByteArray,
        width: Int,
        height: Int,
        focalMm: Double,
        pixelUm: Double,
        bin: Int,
        approxRaDeg: Double,
        approxDecDeg: Double,
    ): SolveResult?

    /**
     * 带盲解开关的重载：起点未知（赤道仪未校准/回报 +90° 占位、或用户没填近似坐标）时
     * blind=true，由解析器自己全天找视场中心，不再把赤道仪读数当成必需起点。
     * 默认实现忽略 blind，保持旧行为。
     */
    fun solve(
        luma: ByteArray,
        width: Int,
        height: Int,
        focalMm: Double,
        pixelUm: Double,
        bin: Int,
        approxRaDeg: Double,
        approxDecDeg: Double,
        blind: Boolean,
    ): SolveResult? = solve(luma, width, height, focalMm, pixelUm, bin, approxRaDeg, approxDecDeg)
}

data class SolveResult(
    val center: PolarAlignSolver.SkyPoint,
    val confidence: Double,
    val elapsedMs: Long,
    val note: String,
    /** 参与解析的图像尺寸（0 表示未知） */
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    /** 简化 WCS：供校正几何投影使用；null 表示该解析器不提供投影 */
    val wcs: PlateSolveMath.Wcs? = null,
    val matchedStars: List<PlateSolveMath.RaDec> = emptyList(),
) {
    /** 优先沿用同一颗已匹配的星，离开画面后选最靠近中心的一颗。 */
    fun referenceStar(previous: PlateSolveMath.RaDec?): PlateSolveMath.RaDec? {
        if (previous != null) {
            if (previous in matchedStars) return previous
            // 连续 WCS 的实测质心会微移，在 4 像素内沿用同一颗参考星。
            val pixel = wcs?.pixel(previous.raDeg, previous.decDeg)
            if (pixel != null) {
                val nearest = matchedStars.minByOrNull {
                    PlateSolveMath.separationDeg(previous.raDeg, previous.decDeg, it.raDeg, it.decDeg)
                }
                nearest?.let { star ->
                    wcs.pixel(star.raDeg, star.decDeg)?.let {
                        if (kotlin.math.hypot(it.x - pixel.x, it.y - pixel.y) <= 4.0) return star
                    }
                }
            }
        }
        return matchedStars.minByOrNull {
            PlateSolveMath.separationDeg(center.raDeg, center.decDeg, it.raDeg, it.decDeg)
        }
    }
}

/**
 * 演示模式解析器 —— 已改用 NINA TPPA 的旋钮运动学模型（与真实求解器同一套前向模型）。
 *
 * 模型：望远镜极轴带 (高度, 方位) 误差 → 极轴向量倾斜；视场绕倾斜极轴旋转即画出极轴圆。
 * - 测量模式：第 i 点 = 起始视场绕倾斜极轴转 i·间隔；
 * - 修正模式：视场 = 参考视场经「初始误差 → 当前误差」的旋钮变换（topoForResidual）。
 * 用户通过「模拟拧螺丝」改变 alt/azErrorArcmin，求解器能精确回收到这两个值。
 */
class DemoPlateSolver(
    var altErrorArcmin: Double = 12.0,
    var azErrorArcmin: Double = 8.0,
) : PlateSolver {
    override val displayName = "演示合成（运动学模型）"

    enum class Mode { MEASURE, CORRECT }

    @Volatile var latitudeDeg: Double = 30.0
    @Volatile var longitudeDeg: Double = 118.7
    @Volatile var startRaDeg: Double = 0.0
    @Volatile var startDecDeg: Double = 55.0
    @Volatile var mode: Mode = Mode.MEASURE
    @Volatile var referenceFrame: NinaPolarMath.SolvePoint? = null
    @Volatile var initialAzErrDeg: Double = 0.0
    @Volatile var initialAltErrDeg: Double = 0.0
    /** 固定观测历元：三点必须在同一时刻基准下合成，否则历元差经平面法线拟合被放大 */
    @Volatile var epochMillis: Long = System.currentTimeMillis()
    @Volatile var failOnce = false

    override fun solve(
        luma: ByteArray,
        width: Int,
        height: Int,
        focalMm: Double,
        pixelUm: Double,
        bin: Int,
        approxRaDeg: Double,
        approxDecDeg: Double,
    ): SolveResult? {
        if (failOnce) {
            failOnce = false
            return null
        }
        val epoch = epochMillis
        val site = NinaAstro.Site(latitudeDeg, longitudeDeg, 0.0)
        // 演示合成走纯几何：低空时「加折射→绕极轴旋转→去折射」不可逆，会把误差放大几千角分。
        // 与控制器 determine 在演示模式下使用 GEOMETRIC 保持一致。
        val refr = NinaAstro.RefractionParams.GEOMETRIC
        val topo = when (mode) {
            Mode.MEASURE -> {
                // 第 i 点：起始视场绕倾斜极轴旋转 (该点 RA − 起始 RA)
                val rotation = approxRaDeg - startRaDeg
                val axis = axisFromError(altErrorArcmin / 60.0, azErrorArcmin / 60.0)
                val field = NinaAstro.j2000ToTopocentric(startRaDeg, startDecDeg, epoch, site, refr)
                NinaPolarMath.VecNWZ.rotate(NinaPolarMath.VecNWZ.fromTopo(field), axis, rotation).toTopo()
            }
            Mode.CORRECT -> {
                val ref = referenceFrame
                if (ref == null) {
                    NinaAstro.j2000ToTopocentric(approxRaDeg, approxDecDeg, epoch, site, refr)
                } else {
                    NinaContinuousEstimator.topoForResidual(
                        ref, initialAzErrDeg, initialAltErrDeg,
                        azErrorArcmin / 60.0, altErrorArcmin / 60.0,
                        epoch, site, refr,
                    )
                }
            }
        }
        val eq = NinaAstro.topocentricToJ2000(topo.altitudeDeg, topo.azimuthDeg, epoch, site, refr)
        // 微小解析噪声（种子稳定，便于演示复现）
        val rnd = Random(kotlin.math.round(approxRaDeg * 100 + topo.altitudeDeg * 7).toInt())
        val jitterRa = rnd.nextDouble(-0.0005, 0.0005)
        val jitterDec = rnd.nextDouble(-0.0005, 0.0005)
        val noisy = PolarAlignSolver.SkyPoint(
            raDeg = (eq.raDeg + jitterRa + 360.0) % 360.0,
            decDeg = (eq.decDeg + jitterDec).coerceIn(-89.9, 89.9),
        )
        // 演示用简化 WCS：像素尺度取 5″/px，使几角分的残余误差在画面上可见
        val radPerPx = 5.0 / 206264.806247
        val sim = PlateSolveMath.Sim(a = 1.0 / radPerPx, b = 0.0, tx = width / 2.0, ty = height / 2.0)
        val wcs = PlateSolveMath.Wcs(
            center = PlateSolveMath.RaDec(eq.raDeg, eq.decDeg),
            sim = sim, width = width, height = height,
        )
        return SolveResult(
            center = noisy,
            confidence = 0.98,
            elapsedMs = 120,
            note = "运动学模型合成视场中心（演示）",
            imageWidth = width,
            imageHeight = height,
            wcs = wcs,
        )
    }

    /** 由当前注入误差构造倾斜极轴向量（N/W/Z） */
    private fun axisFromError(altErrDeg: Double, azErrDeg: Double): NinaPolarMath.VecNWZ {
        val northern = latitudeDeg >= 0.0
        val poleAlt = kotlin.math.abs(latitudeDeg)
        val axisAz = if (northern) NinaAstro.normDeg(azErrDeg) else NinaAstro.normDeg(azErrDeg - 180.0)
        val axisAlt = if (northern) poleAlt + altErrDeg else poleAlt - altErrDeg
        return NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(axisAlt, axisAz)).unit()
    }
}

// 真实解析器 CatalogPlateSolver 见 CatalogPlateSolver.kt：
// 内置亮星表（assets）+ StarDetector 提星点 + 三角形匹配，开箱即用。
