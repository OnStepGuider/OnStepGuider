package com.beichen.guider.observing

import com.beichen.guider.guide.GuideSample
import com.beichen.guider.guide.GuideState
import java.util.Locale

internal val GuideState.observing get() = this != GuideState.IDLE && this != GuideState.ERROR

internal data class GuidePoint(val ra: Float, val dec: Float, val breakBefore: Boolean)

internal data class GuideReadout(
    val phase: GuideState,
    val intervalMs: Int,
    val points: List<GuidePoint> = emptyList(),
    val rms: Double? = null,
    val estimated: Boolean = false,
    val snr: Double? = null,
    val lostFrames: Int = 0,
    val elapsedSec: Long = 0,
    val waitingForFrame: Boolean = false,
    val step: String = "",
    val monitoringOnly: Boolean = false,
) {
    val lost get() = phase == GuideState.STAR_LOST
    val warning get() = lost || waitingForFrame || phase == GuideState.ERROR
    val label get() = when {
        waitingForFrame -> "等待相机画面"
        lost -> "丢星回捕中"
        phase == GuideState.CALIBRATING -> "校准中"
        phase == GuideState.ACQUIRING -> "正在锁星"
        phase == GuideState.ASSISTANT -> "导星助手测量中"
        phase == GuideState.ERROR -> "导星异常"
        phase == GuideState.IDLE -> "未导星"
        monitoringOnly -> "仅监测"
        else -> "导星中"
    }
    val rmsText get() = rms?.let { (if (estimated) "≈" else "") + "%.2f″".format(Locale.ROOT, it) } ?: "—"
    val snrText get() = snr?.let { "%.1f".format(Locale.ROOT, it) } ?: "—"
    val intervalText get() = durationMs(intervalMs.toLong())
}

/** 由 MainActivity 在主线程喂入已算好的偏差。界面关闭时也不额外检星或反查相机。 */
internal class GuideHistory {
    private var phase = GuideState.IDLE
    private var changedAt = 0L
    private var waitingSince: Long? = null
    private val history = ArrayDeque<GuidePoint>()
    private var last: GuideSample? = null
    private var gap = true
    private var points = emptyList<GuidePoint>()

    fun transition(next: GuideState, nowMs: Long) {
        if (phase == next) return
        if (!next.observing || !phase.observing ||
            next == GuideState.ACQUIRING || next == GuideState.CALIBRATING || next == GuideState.ASSISTANT) {
            history.clear()
            points = emptyList()
        }
        gap = true
        last = null
        changedAt = nowMs
        waitingSince = null
        phase = next
    }

    fun add(sample: GuideSample, scale: Double) {
        if (phase != GuideState.GUIDING) return
        val ra = (sample.raErrorPx * scale).toFloat()
        val dec = (sample.decErrorPx * scale).toFloat()
        if (!ra.isFinite() || !dec.isFinite() || scale <= 0) return
        if (history.size >= 90) history.removeFirst()
        history.addLast(GuidePoint(ra, dec, gap))
        points = history.toList()
        last = sample
        gap = false
        waitingSince = null
    }

    fun read(
        nowMs: Long, intervalMs: Int, fresh: Boolean, lostFrames: Int, step: String,
        monitoringOnly: Boolean,
    ): GuideReadout {
        val waiting = !fresh && (phase == GuideState.GUIDING || phase == GuideState.STAR_LOST)
        if (waiting) {
            if (waitingSince == null) waitingSince = nowMs
            gap = true
            last = null
        } else waitingSince = null
        val elapsed = (nowMs - (waitingSince ?: changedAt)).coerceAtLeast(0L) / 1000
        return GuideReadout(
            phase, intervalMs, points,
            rms = last?.rmsArcsec?.takeIf { it.isFinite() && it >= 0.0 },
            estimated = last?.estimatedScale == true,
            snr = last?.snr?.takeIf { it.isFinite() && it > 0.0 },
            lostFrames = if (phase == GuideState.STAR_LOST) lostFrames.coerceAtLeast(0) else 0,
            elapsedSec = elapsed, waitingForFrame = waiting, step = step, monitoringOnly = monitoringOnly,
        )
    }
}

internal fun durationMs(ms: Long): String = when {
    ms <= 0 -> "—"
    ms < 100 -> "$ms ms"
    ms % 1000 == 0L -> "${ms / 1000} s"
    else -> {
        val fraction = (ms % 1000).toString().padStart(3, '0').trimEnd('0')
        "${ms / 1000}.$fraction s"
    }
}

internal fun remainingLabel(ms: Long): String {
    val sec = ms / 1000 + if (ms % 1000 > 0) 1 else 0
    return when {
        sec >= 3600 -> "${sec / 3600} 时 ${sec / 60 % 60} 分"
        sec >= 60 -> "${sec / 60} 分 ${sec % 60} 秒"
        else -> "$sec 秒"
    }
}
