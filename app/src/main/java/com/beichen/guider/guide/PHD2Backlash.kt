package com.beichen.guider.guide

import kotlin.math.*

/**
 * 赤纬空程的三步测量采用 PHD2 BacklashTool 的流程。
 * 先连续确认北向咬合，再用固定脉冲测速，最后用南向实际少走的距离反推空程。
 */
internal object BacklashConst {
    /** 连续多少次同向有效移动才算回差清完（BACKLASH_MIN_COUNT） */
    const val MIN_COUNT = 3

    /** 清回差时单步有效位移阈值 px（BACKLASH_EXPECTED_DISTANCE） */
    const val EXPECTED_DISTANCE_PX = 4.0

    /** 清回差最多步数（MAX_CLEARING_STEPS） */
    const val MAX_CLEARING_STEPS = 100

    /** 测空程的北/南脉冲宽度下限 ms（NORTH_PULSE_SIZE） */
    const val NORTH_PULSE_MS = 500

    /** 完整测速段的北向脉冲总时长下限 */
    const val MIN_NORTH_MS = 16000

    /** 软件超时保护：清回差最多花 60 秒，避免高回差/异常时助手卡死 */
    const val CLEAR_TIMEOUT_MS = 60_000L
}

internal data class BacklashResult(
    /** 空程像素（已扣除漂移，负值归 0） */
    val backlashPx: Double,
    /** 空程毫秒（按实测北向速率换算） */
    val backlashMs: Int,
    /** 实测北向速率 px/ms（用于把空程换算成毫秒与回位） */
    val northRatePxPerMs: Double,
    /** 本次测量是否有效 */
    val valid: Boolean,
    /** 给用户看的说明（失败原因或可靠性提醒） */
    val note: String,
    val uncertaintyMs: Int = 0,
)

/**
 * 由北向每步位移与南向每步位置反推空程（PHD2 `ComputeBacklashPx` 的移植）。
 *
 * @param northMoves 往北每打一针后的北向位移（px，往北为正）
 * @param southPositions 往南阶段的北向坐标序列：`[0]` = 北端起点，随后每打一针追加一个位置
 * @param pulseMs 北/南测试脉冲宽度 ms
 * @param driftNorthPxPerSec 助手漂移拟合得到的北向漂移速度 px/s（用于扣漂移）
 */
internal fun computeBacklashFromTraces(
    northMoves: List<Double>,
    southPositions: List<Double>,
    pulseMs: Int,
    driftNorthPxPerSec: Double,
): BacklashResult {
    fun invalid(reason: String) = BacklashResult(0.0, 0, 0.0, false, reason)
    if (northMoves.size < 3 || southPositions.size < 3 || pulseMs <= 0 ||
        northMoves.any { !it.isFinite() } || southPositions.any { !it.isFinite() } ||
        !driftNorthPxPerSec.isFinite()) return invalid("空程采样不足或无效")

    // Live measurements are already detrended using frame timestamps. The constant
    // cadence option also supports imported traces sampled once per pulse.
    val drift = driftNorthPxPerSec * pulseMs / 1000
    val north = northMoves.map { it - drift }
    val median = medianOf(north)
    if (median < 0.05) return invalid("北向位移过小或方向不符")
    val step = north.average()
    if (abs(step - median) > median * 0.25 || north.any { it !in 0.0..(median * 2.5) })
        return invalid("北向速度不稳定，检查校准和星点")
    val rate = step / pulseMs
    val scatter = sqrt(north.sumOf { (it - step).pow(2) } / (north.size - 1))
    var good = 0
    for (i in 1 until southPositions.size) {
        val delta = southPositions[i - 1] - southPositions[i] + drift
        if (delta > 2.5 * median || delta < -median) return invalid("南向位移异常，检查星点")
        good = if (delta >= 0.90 * median) good + 1 else 0
        if (good < 2) continue
        // 90% is only a detection threshold. Use the entire measured step for distance.
        val distance = southPositions.first() - southPositions[i] + i * drift
        val px = max(0.0, i * step - distance)
        val error = hypot(scatter * sqrt(2.0 + i.toDouble().pow(2) / north.size), 0.1)
        val note = when {
            px >= 0.7 * north.sum() -> "空程已接近北向行程，请复测"
            scatter > 0.25 * median -> "测速波动较大，请复测"
            else -> ""
        }
        return BacklashResult(px, (px / rate).roundToInt(), rate, true, note,
            ceil(error / rate).toInt())
    }
    return invalid("南向未建立连续两步有效移动，请检查空程或机械卡滞")
}

/** 中位数（PHD2 DescriptiveStats::GetMedian，偶数个取中间两数平均） */
internal fun medianOf(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val s = values.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
}
