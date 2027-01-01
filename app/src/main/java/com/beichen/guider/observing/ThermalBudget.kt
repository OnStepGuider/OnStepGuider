package com.beichen.guider.observing

import java.util.Locale

internal enum class ThermalMode { AUTO, PERFORMANCE, SAVER }

/** Android 的热状态描述系统限速等级，不能将其换算成摄氏度。仅供显示层使用。 */
internal data class ThermalBudget(
    val status: Int? = null,
    val headroom: Float? = null,
    val mode: ThermalMode = ThermalMode.AUTO,
) {
    val label get() = when (status) {
        0 -> "正常"
        1 -> "轻微发热"
        2 -> "中度发热"
        3 -> "严重发热"
        4 -> "温度临界"
        5 -> "紧急过热"
        6 -> "即将关机"
        else -> "不可用"
    }
    val elevated get() = (status ?: 0) >= 1
    val severe get() = (status ?: 0) >= 3
    val critical get() = (status ?: 0) >= 4

    // 策略只改变显示预算，不伪造系统状态。严重过热时三种模式执行相同保护。
    private val displayLevel get() = when (mode) {
        ThermalMode.AUTO -> status ?: 0
        ThermalMode.PERFORMANCE -> when (status) {
            null, 0, 1 -> 0
            2 -> 1
            else -> status
        }
        ThermalMode.SAVER -> maxOf(2, status ?: 0)
    }
    val limitEffects get() = displayLevel >= 2

    val skyFps get() = when {
        critical -> 4
        severe -> 8
        limitEffects -> 15
        displayLevel == 1 -> 30
        else -> 0
    }

    /** 仅约束供人眼观看的位图，不能调用到取流、视频编码、测星或调焦采样路径。 */
    val previewGapMs get() = when {
        critical -> 1_000L
        severe -> 500L
        limitEffects -> 200L
        else -> 0L
    }
    val advice get() = when {
        critical -> "手机过热，系统可能中断任务。请及时降温并检查设备。"
        severe -> "已降低预览帧率，暂停非必要分析。请注意散热。"
        limitEffects -> "已降低预览和星图刷新率，减少动态效果。"
        displayLevel == 1 -> "星图已限制到 $skyFps 帧/秒。"
        status == null -> "系统未提供热状态。"
        else -> "正常刷新"
    }

    // 数值描述相对热负荷。1.0 对应严重限速阈值，可能超过 1.0。
    val loadText get() = headroom?.takeIf { it.isFinite() && it >= 0f }?.let {
        "%.0f%%".format(Locale.ROOT, it * 100)
    }

    fun allowPreview(lastMs: Long, nowMs: Long, normalGapMs: Long = 0) =
        lastMs == 0L || nowMs - lastMs >= maxOf(normalGapMs, previewGapMs)
}
