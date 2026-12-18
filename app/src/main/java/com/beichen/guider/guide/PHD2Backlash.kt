package com.beichen.guider.guide

import kotlin.math.abs

/**
 * PHD2 `BacklashTool`（backlash_comp.h / backlash_comp.cpp）的测量常量与计算结果，
 * 用于导星助手的 Dec 空程测量。原实现「北/南/南 各走够 8px」两段位移永远都≈8px，
 * 差值为 0，测不出空程；这里改为照 PHD2 的流程：
 *   1. 清回差（清到连续 3 次同向移动 ≥4px）；
 *   2. 往北连打固定脉冲，记录每步位移求中位数与实测速率；
 *   3. 往南打同样数量的脉冲，找到连续 2 步有效南移，按到位步数反推空程。
 */
internal object BacklashConst {
    /** 连续多少次同向有效移动才算回差清完（BACKLASH_MIN_COUNT） */
    const val MIN_COUNT = 3

    /** 清回差时单步有效位移阈值 px（BACKLASH_EXPECTED_DISTANCE） */
    const val EXPECTED_DISTANCE_PX = 4.0

    /** 清回差累计走超过 40px 还没连续有效也放行（BACKLASH_EXEMPTION_DISTANCE） */
    const val EXEMPTION_DISTANCE_PX = 40.0

    /** 清回差最多步数（MAX_CLEARING_STEPS） */
    const val MAX_CLEARING_STEPS = 100

    /** 测空程的北/南脉冲宽度下限 ms（NORTH_PULSE_SIZE） */
    const val NORTH_PULSE_MS = 500

    /** 往北总时长下限 ms（MAX_NORTH_PULSES = 8000 / pulseWidth） */
    const val MAX_NORTH_MS = 8000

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
    if (northMoves.size < 3 || southPositions.size < 2 || pulseMs <= 0) {
        return BacklashResult(0.0, 0, 0.0, false, "北向采样不足，空程这次没测出来")
    }
    val stepCount = northMoves.size
    val northDelta = northMoves.sum()
    val driftPerStep = driftNorthPxPerSec * pulseMs / 1000.0
    val driftAmt = driftPerStep * stepCount
    val nRate = abs((northDelta - driftAmt) / (stepCount * pulseMs.toDouble()))
    if (nRate < 1e-5) {
        return BacklashResult(0.0, 0, 0.0, false, "北向速率测不出（位移太小），检查回差/档位")
    }

    val sorted = northMoves.sorted()
    val median = if (sorted.size % 2 == 1) {
        sorted[sorted.size / 2]
    } else {
        (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
    }
    val expectedMagnitude = abs(0.9 * median)
    if (expectedMagnitude < 0.05) {
        return BacklashResult(0.0, 0, nRate, false, "北向单步位移太小，空程没法分辨")
    }

    var earlySouthMoves = 0.0
    var goodSouthMoves = 0
    var lastSouthMove = 0.0
    var blPx = 0.0
    var found = false
    for (step in 1 until southPositions.size) {
        val southMove = southPositions[step] - southPositions[step - 1]
        earlySouthMoves += southMove
        // PHD2：南向为负；有效移动要么本身够大，要么和上一步平滑后够大
        if (southMove < 0 &&
            (abs(southMove) >= expectedMagnitude || abs(southMove + lastSouthMove / 2.0) > expectedMagnitude)
        ) {
            goodSouthMoves++
            // 要连续 2 步有效南移，避免「假起步」把空程算小
            if (goodSouthMoves == 2) {
                blPx = step * expectedMagnitude - abs(earlySouthMoves - step * driftPerStep)
                found = true
                break
            }
        } else if (goodSouthMoves > 0) {
            goodSouthMoves--
        }
        lastSouthMove = southMove
    }
    if (!found) {
        return BacklashResult(0.0, 0, nRate, false, "南向一直没建立连续 2 步有效移动，空程这次没测出来")
    }
    var note = ""
    if (blPx >= 0.7 * northDelta) {
        note = "空程接近总北向位移，结果仅供参考（星点可能太靠画面边缘）"
    }
    if (blPx < 0) blPx = 0.0
    val ms = (blPx / nRate).toInt().coerceIn(0, 2000)
    return BacklashResult(blPx, ms, nRate, true, note)
}

/** 中位数（PHD2 DescriptiveStats::GetMedian，偶数个取中间两数平均） */
internal fun medianOf(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val s = values.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
}
