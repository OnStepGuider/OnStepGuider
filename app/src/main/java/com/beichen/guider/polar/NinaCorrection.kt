package com.beichen.guider.polar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow

/**
 * IndigoObservatory极轴修正阶段的辅助：误差瞄准镜 + 螺丝方向 + 容差自动完成流程。
 * 移植自 PolarErrorReticle.kt / PolarAdjustmentDirections.kt / PolarAlignmentWorkflow.kt。
 */
object NinaCorrection {

    /** 误差分量随极翻转；东西/上下描述极轴的物理移动方向。 */
    fun adjustWest(azErrDeg: Double, latitudeDeg: Double): Boolean =
        (azErrDeg > 0.0) == (latitudeDeg >= 0.0)

    fun adjustDown(altErrDeg: Double, latitudeDeg: Double): Boolean =
        (altErrDeg > 0.0) == (latitudeDeg >= 0.0)

    /**
     * 旋钮坐标误差瞄准镜（角分），与相机旋转/像元比例无关。
     * 正 x 为东，正 y 为上；把当前点移向零即校准。1-2-5-10 阶梯刻度，误差变小时保持同一刻度不跳变。
     */
    data class Reticle(val eastArcMin: Double, val upArcMin: Double, val stepArcMin: Double) {
        val rings get() = (1..3).map { it * stepArcMin }
        val radiusArcMin get() = 3 * stepArcMin

        companion object {
            fun from(result: NinaPolarMath.AlignmentResult, latitudeDeg: Double, minimumStepArcMin: Double = 0.0): Reticle {
                val east = abs(result.azimuthErrorArcMin) * if (adjustWest(result.azimuthErrorDeg, latitudeDeg)) 1 else -1
                val up = abs(result.altitudeErrorArcMin) * if (adjustDown(result.altitudeErrorDeg, latitudeDeg)) 1 else -1
                val minStep = maxOf(0.5, hypot(east, up) * 1.15 / 3.0, minimumStepArcMin)
                val decade = 10.0.pow(floor(kotlin.math.log10(minStep)))
                val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * decade >= minStep } * decade
                return Reticle(east, up, step)
            }
        }
    }

    /** 修正阶段收敛判定：连续两次误差 ≤ 容差即自动完成。 */
    class ToleranceGate(private val toleranceArcMin: Double) {
        private var consecutive = 0
        /** 返回 true 表示本次之后达标完成 */
        fun accept(totalErrorArcMin: Double): Boolean {
            if (toleranceArcMin > 0.0 && abs(totalErrorArcMin) <= toleranceArcMin) {
                consecutive++
                return consecutive >= 2
            }
            consecutive = 0
            return false
        }
        fun reset() { consecutive = 0 }
    }
}

/** 瞄准镜坐标已包含南北半球换向，文字与图上移动方向共用同一符号。 */
fun polarDirections(east: Double, up: Double): String {
    fun axis(value: Double, decrease: String, increase: String): String =
        if (abs(value) < 1.0 / 120) "已对准"
        else (if (value > 0) decrease else increase) + " " + PolarAngleFormat.format(abs(value) / 60, compact = true)
    return "高度  " + axis(up, "降低", "抬高") + "    方位  " + axis(east, "向西", "向东")
}
