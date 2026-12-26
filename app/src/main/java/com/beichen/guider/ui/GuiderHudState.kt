package com.beichen.guider.ui

import kotlin.math.abs
import kotlin.math.roundToInt

/** 横屏顶栏扣掉安全边距后的宽度，单位 dp。保留工具、夜视与停止键。 */
internal data class ConsoleBarLayout(val compact: Boolean, val linkWidth: Int, val trackWidth: Int)

internal fun consoleBarLayout(width: Int, scale: Float): ConsoleBarLayout {
    if (width >= 540 + 120 * scale) return ConsoleBarLayout(false, 120, 112)
    // 85 工具区 + 70 停止 + 29 锁 + 14 间距 + 16 导星菜单。四个标签尽量各留 32dp。
    val statusSpace = width - 214 - 128
    val link = (statusSpace / 2).coerceIn(58, 92)
    return ConsoleBarLayout(true, link, (statusSpace - link).coerceIn(55, 92))
}

/** 相机提示仅在星点读数与方向键之间有足够高度时出现，顶部相机入口始终可用。 */
internal fun cameraHintHeight(available: Int): Int =
    if (available < 24) 0 else minOf(available, 34)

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

/** 横屏滑轨使用相对全展位置的真实像素，收起时仍保留把手。 */
internal data class HudStops(val fullWidth: Int, val compactWidth: Int) {
    init { require(compactWidth in 1 until fullWidth) }

    val half = (fullWidth - compactWidth).toFloat()
    val end = fullWidth.toFloat()

    fun position(level: GuiderHudLevel) = when (level) {
        GuiderHudLevel.FULL -> 0f
        GuiderHudLevel.HALF -> half
        GuiderHudLevel.COLLAPSED -> end
    }

    fun drag(start: Float, delta: Float) = (start + delta).coerceIn(0f, end)

    /** 慢拖取最近停靠点。快速甩动预估 100ms 的惯性，方向反转时以松手速度为准。 */
    fun settle(offset: Float, velocity: Float, flingThreshold: Float): GuiderHudLevel {
        val projected = if (abs(velocity) >= flingThreshold) offset + velocity * 0.10f else offset
        return when {
            projected < half / 2 -> GuiderHudLevel.FULL
            projected < (half + end) / 2 -> GuiderHudLevel.HALF
            else -> GuiderHudLevel.COLLAPSED
        }
    }

    fun durationMs(remaining: Float, velocity: Float): Long {
        val distance = abs(remaining)
        val normal = 120f + 130f * (distance / end).coerceAtMost(1f)
        val duration = if (remaining * velocity > 0) minOf(normal, 2500f * distance / abs(velocity)) else normal
        return duration.coerceAtLeast(90f).roundToInt().toLong()
    }
}
