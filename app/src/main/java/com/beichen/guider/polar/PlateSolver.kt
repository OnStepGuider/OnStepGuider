package com.beichen.guider.polar

import kotlin.random.Random

/**
 * 可替换的「星图解析（plate solve）」接口：输入一帧图像 + 大致光学参数，
 * 输出这帧真实指向的视场中心赤道坐标。
 *
 * [DemoPlateSolver] 是演示模式（无相机时合成视场中心）；[CatalogPlateSolver] 是真实
 * 星表匹配实现（内置亮星表 + 三角形恒星识别）。二者可互换注入，三点对准流程与
 * 求解算法完全不用改。
 */
interface PlateSolver {
    /** 解析器显示名（UI 上标注当前用的是演示还是真实解析） */
    val displayName: String

    /**
     * 解析一帧。
     * @param luma 8 位灰度帧（width*height 字节）
     * @param width 帧宽
     * @param height 帧高
     * @param focalMm 焦距（毫米）
     * @param pixelUm 像元（微米）
     * @param bin binning
     * @param approxRaDeg 大致 RA（度）：解析的搜索中心，真实解析器据此缩小匹配范围
     * @param approxDecDeg 大致 Dec（度）
     * @return 解析结果；失败返回 null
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
    ): SolveResult?
}

data class SolveResult(
    val center: PolarAlignSolver.SkyPoint,
    /** 置信度 0..1（真实解析器由匹配星数/残差给出） */
    val confidence: Double,
    /** 解析耗时毫秒 */
    val elapsedMs: Long,
    /** 说明（演示模式标注「合成」，真实模式给出匹配星数等） */
    val note: String,
)

/**
 * 演示模式解析器：不真的看图像，而是按控制器「命令赤道仪指向的坐标」+ 注入的极轴误差
 * 合成出一个带误差的视场中心。合成用的是与求解器完全一致的球面旋转，
 * 所以拟合出来的误差会精确回到注入的 [altErrorArcmin]/[azErrorArcmin]，
 * 三点对准的全流程（Goto → 解析 → 拟合 → 调整方向 → 复测）在模拟器里也能验证。
 *
 * 模型：望远镜坐标架绕「误差轴」倾斜，倾斜量由高度/方位误差决定；名义指向 (ra,dec)
 * 经同样的倾斜后即为真实视场中心。倾斜轴/角由 [PolarAlignSolver.poleTiltAxis] 给出。
 */
class DemoPlateSolver(
    var altErrorArcmin: Double = 12.0,
    var azErrorArcmin: Double = 8.0,
) : PlateSolver {
    override val displayName = "演示合成（无真实相机）"

    /** 由控制器在每次 solve 前更新：站点纬度 / 恒星时 */
    @Volatile
    var latitudeDeg: Double = 30.0
    @Volatile
    var lstHours: Double = 0.0

    @Volatile
    var failOnce = false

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
        val nominal = PolarAlignSolver.SkyPoint(approxRaDeg, approxDecDeg)
        val tiltedPole = PolarAlignSolver.misalignedPole(latitudeDeg, lstHours, altErrorArcmin, azErrorArcmin)
        val axis = PolarAlignSolver.poleTiltAxis(latitudeDeg, tiltedPole)
        val angle = PolarAlignSolver.poleTiltAngle(latitudeDeg, tiltedPole)
        // 名义点绕同一误差轴旋转同样角度 = 真实视场中心
        val center = PolarAlignSolver.rotateAboutAxis(nominal, axis, angle)
        // 微小解析噪声
        val rnd = Random(kotlin.math.round(approxRaDeg * 100 + angle * 7).toInt())
        val jitterRa = rnd.nextDouble(-0.008, 0.008)
        val jitterDec = rnd.nextDouble(-0.008, 0.008)
        val noisy = PolarAlignSolver.SkyPoint(
            raDeg = (center.raDeg + jitterRa + 360.0) % 360.0,
            decDeg = (center.decDeg + jitterDec).coerceIn(-89.9, 89.9),
        )
        return SolveResult(
            center = noisy,
            confidence = 0.98,
            elapsedMs = 120,
            note = "合成视场中心（演示）",
        )
    }
}

// 真实解析器 CatalogPlateSolver 见 CatalogPlateSolver.kt：
// 内置亮星表（assets）+ StarDetector 提星点 + 三角形匹配，开箱即用。
