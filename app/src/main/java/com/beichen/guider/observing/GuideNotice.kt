package com.beichen.guider.observing

import com.beichen.guider.guide.GuideState

internal data class ObservationReading(
    val guide: GuideReadout,
    val capture: CaptureProgress?,
    val thermal: ThermalBudget,
    val hardwareExposure: Boolean,
    val uvcCapture: String? = null,
)

internal data class SequenceAction(val id: String, val revision: Long, val label: String)

/** 只把确实要显示的字段放进通知。曲线和不显示的计时变化本身不应唤醒 System UI。 */
internal data class GuideNotice(
    val title: String,
    val summary: String,
    val body: String = summary,
    val chip: String = "",
    val alert: Boolean = false,
    val action: SequenceAction? = null,
    val completed: Int = 0,
    val total: Int = 0,
)

internal fun ObservationReading.notice(source: String, nowMs: Long): GuideNotice {
    val g = guide
    val c = capture
    val status = when {
        g.waitingForFrame -> "等待相机画面 · 已持续 ${g.elapsedSec} 秒"
        g.lost -> "导星丢失 · 回捕中 ${g.elapsedSec} 秒"
        else -> g.label
    }
    val interval = (if (hardwareExposure) "导星曝光 " else "导星间隔 ") + g.intervalText
    val summary = when {
        g.waitingForFrame -> "未收到新帧，请检查相机连接"
        g.lost -> "连续丢失 ${g.lostFrames} 帧 · $interval"
        g.phase == GuideState.CALIBRATING -> g.step.ifBlank { interval }
        g.phase != GuideState.GUIDING -> interval
        else -> "RMS ${g.rmsText}  ·  SNR ${g.snrText}  ·  $interval"
    }
    val thermalWarning = thermal.takeIf { it.severe }?.let { "手机${it.label} · ${it.advice}" }
    val body = buildList {
        add(summary)
        if (c != null) {
            val exposure = c.exposureMs?.let { " · 曝光 ${durationMs(it)}" }.orEmpty()
            val eta = c.remainingMs(nowMs)?.let { " · 预计剩余 ${remainingLabel(it)}" }.orEmpty()
            add("${c.stageLabel}  ${c.countLabel}$exposure$eta")
        } else if (uvcCapture != null) add(uvcCapture)
        if (thermalWarning != null) add(thermalWarning)
    }.joinToString("\n")
    val chip = when {
        thermal.critical -> "过热"
        g.waitingForFrame -> "等帧"
        g.lost -> "丢星"
        g.rms != null -> g.rmsText
        g.phase == GuideState.ASSISTANT -> "测量"
        else -> g.label
    }
    return GuideNotice(
        title = if (thermal.severe) "手机${thermal.label} · $status" else "$source · $status",
        summary = if (thermal.critical && !g.warning) thermal.advice else summary,
        body = body, chip = chip, alert = g.warning || thermal.severe,
        action = c?.takeIf { it.canPause }?.let { SequenceAction(it.id, it.revision, it.actionLabel) },
        completed = c?.completed ?: 0, total = c?.total ?: 0,
    )
}
