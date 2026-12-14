package com.beichen.guider.ui

import kotlin.math.abs

/**
 * 导星悬浮遥测面板的三态二级收放层级：
 * - COLLAPSED：全收起（仅保留极简半透明拖拉把手）
 * - HALF：半展（仅显示 RMS 与实时误差曲线）
 * - FULL：全展（完整显示 RMS + 双轴算法摘要 + 星点放大/散点/日志 + 开始导星）
 */
enum class GuiderHudLevel(val rank: Int) {
    COLLAPSED(0),
    HALF(1),
    FULL(2);

    companion object {
        fun fromRank(r: Int): GuiderHudLevel = when {
            r <= 0 -> COLLAPSED
            r == 1 -> HALF
            else -> FULL
        }
    }
}

/**
 * 根据手势拖拽位移计算目标层级：
 * - [collapseDeltaPx] > 0 表示朝「收起」方向拖动（竖屏下拉 / 横屏右划）
 * - [collapseDeltaPx] < 0 表示朝「展开」方向拖动（竖屏上滑 / 横屏左划）
 * - 位移超过 [bigThresholdPx] 时允许直跳两级；超过 [stepThresholdPx] 时步进一级。
 */
fun resolveNextHudLevel(
    current: GuiderHudLevel,
    collapseDeltaPx: Float,
    stepThresholdPx: Float,
    bigThresholdPx: Float = stepThresholdPx * 2.6f,
): GuiderHudLevel {
    val mag = abs(collapseDeltaPx)
    if (mag < stepThresholdPx) return current
    val steps = if (mag >= bigThresholdPx) 2 else 1
    val dir = if (collapseDeltaPx > 0f) -steps else +steps
    return GuiderHudLevel.fromRank(current.rank + dir)
}

/**
 * 点击拖拉把手时按「全收 → 半展(仅 RMS) → 全展 → 全收」循环切换。
 */
fun cycleHudLevelOnTap(current: GuiderHudLevel): GuiderHudLevel = when (current) {
    GuiderHudLevel.COLLAPSED -> GuiderHudLevel.HALF
    GuiderHudLevel.HALF -> GuiderHudLevel.FULL
    GuiderHudLevel.FULL -> GuiderHudLevel.COLLAPSED
}
