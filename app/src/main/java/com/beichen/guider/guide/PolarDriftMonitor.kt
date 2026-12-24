package com.beichen.guider.guide

import kotlin.math.*

/** One arcminute of pole displacement generates up to this much Dec drift in arcsec/min. */
internal const val POLAR_RATE = 2.0 * PI * 3600.0 / 86164.0905

data class PolarEstimate(
    val seconds: Int = 0,
    val samples: Int = 0,
    val driftPerMin: Double? = null,
    val projectedArcMin: Double? = null,
    val uncertaintyArcMin: Double? = null,
    val totalArcMin: Double? = null,
    val totalUncertaintyArcMin: Double? = null,
    val confidence: String = "采集中",
    val detail: String = "连续导星至少 2 分钟后估计",
    val spanDeg: Double = 0.0,
) {
    fun assessment(target: Int): String = when {
        projectedArcMin == null || uncertaintyArcMin == null -> detail
        confidence == "低" && projectedArcMin - uncertaintyArcMin > target ->
            "投影可能已超过 $target′，建议延长观测并复核"
        confidence == "低" -> "可信度偏低，暂不判断是否达到 $target′"
        projectedArcMin - uncertaintyArcMin > target -> "投影已超过 $target′，建议复核极轴"
        totalArcMin == null || totalUncertaintyArcMin == null -> "只有单方向投影，尚不能确认达到 $target′"
        totalArcMin + totalUncertaintyArcMin <= target -> "估算总偏差在 $target′ 目标内"
        totalArcMin - totalUncertaintyArcMin > target -> "估算总偏差超过 $target′，建议复核极轴"
        else -> "接近 $target′ 临界值，建议继续观测"
    }
}

internal data class Trend(val slope: Double, val rms: Double, val slopeError: Double)

internal fun fitTrend(x: List<Double>, y: List<Double>): Trend {
    val mx = x.average()
    val my = y.average()
    var xx = 0.0
    var xy = 0.0
    for (i in x.indices) {
        val d = x[i] - mx
        xx += d * d
        xy += d * (y[i] - my)
    }
    if (xx < 1e-12) return Trend(0.0, 0.0, 0.0)
    val slope = xy / xx
    val rss = x.indices.sumOf { (y[it] - my - (x[it] - mx) * slope).pow(2) }
    return Trend(slope, sqrt(rss / x.size), sqrt(rss / max(1, x.size - 2) / xx))
}

/**
 * Read-only observer for one fixed target and one uninterrupted guiding run.
 * Each centroid predates the pulse computed from it. Undo earlier motion only.
 * Keep 10 s means to reduce seeing noise. No I/O or mount access here.
 */
internal class PolarDriftMonitor {
    private class Bin(val index: Long) {
        var t = 0.0
        var y = 0.0
        var n = 0
        var silent = false
        var reversals = 0
        fun add(time: Double, pos: Double) {
            n++
            t += (time - t) / n
            y += (pos - y) / n
        }
    }
    private data class Window(val angle: Double, val value: Double, val error: Double)
    private val bins = ArrayList<Bin>()
    private val windows = ArrayList<Window>()
    private var origin = 0L
    private var lastMs = 0L
    private var motion = 0.0
    private var lastPos = 0.0
    private var lastSign = 0.0
    private var lastFit = -1L
    private var savedBlock = -1L
    private var samples = 0
    private var estimate = PolarEstimate()

    fun reset(reason: String = "重新采集中"): PolarEstimate {
        bins.clear()
        windows.clear()
        lastFit = -1
        savedBlock = -1
        motion = 0.0
        lastSign = 0.0
        samples = 0
        estimate = PolarEstimate(detail = reason)
        return estimate
    }

    fun observe(
        ms: Long, decArcsec: Double, pulseArcsec: Double,
        confirmed: Boolean = true, maxGapMs: Long = 15000L,
        jumpArcsec: Double = 12.0, knownDeclination: Boolean = true,
    ): PolarEstimate {
        if (!decArcsec.isFinite() || !pulseArcsec.isFinite()) return reset("无效测量，等待新帧")
        if (bins.isNotEmpty() && (ms <= lastMs || ms - lastMs > maxGapMs ||
                abs(decArcsec - motion - lastPos) > jumpArcsec)) {
            reset("时间中断或位置突变，重新采集")
        }
        if (bins.isEmpty()) origin = ms
        lastMs = ms
        samples++
        val sec = (ms - origin) / 1000.0
        val idx = (ms - origin) / 10000L
        if (bins.lastOrNull()?.index != idx) {
            bins.add(Bin(idx))
            if (bins.size > 31) bins.removeAt(0)
        }
        val bin = bins.last()
        lastPos = decArcsec - motion
        bin.add(sec / 60, lastPos)
        motion += pulseArcsec
        if (pulseArcsec != 0.0) {
            if (!confirmed) bin.silent = true
            if (lastSign * pulseArcsec < 0) bin.reversals++
            lastSign = sign(pulseArcsec)
        }
        if (sec.toLong() == lastFit) return estimate
        lastFit = sec.toLong()
        val elapsed = sec.toInt()
        if (elapsed < 120 || bins.size < 10 || bins.sumOf { it.n } < 20) {
            estimate = PolarEstimate(elapsed, samples, detail = "需要连续 120 秒和至少 20 帧")
            return estimate
        }
        val fit = fitTrend(bins.map { it.t }, bins.map { it.y })
        val projection = fit.slope / POLAR_RATE
        // Residual scatter alone misses calibration / reversal errors. Use a floor and
        // downgrade data from silent controllers or repeated direction changes.
        val silent = bins.any { it.silent }
        val reversals = bins.sumOf { it.reversals }
        val uncertain = silent || reversals > 4 || !knownDeclination
        val error = hypot(2 * fit.slopeError / POLAR_RATE,
            max(if (uncertain) 1.0 else 0.2, abs(projection) * if (uncertain) 0.25 else 0.08))
        val block = elapsed / 300L
        if (block > 0 && block != savedBlock && !uncertain && bins.size >= 26 && error < 3.0) {
            savedBlock = block
            val mid = (bins.first().t + bins.last().t) * 30.0
            windows.add(Window(mid * 2 * PI / 86164.0905, projection, error))
            if (windows.size > 72) windows.removeAt(0)
        }
        val span = if (windows.size < 2) 0.0 else Math.toDegrees(windows.last().angle - windows.first().angle)
        val recent = windows.lastOrNull()?.let { sec - it.angle * 86164.0905 / (2 * PI) < 600 } == true
        val total = if (recent && !uncertain && span >= 30 && windows.size >= 8) solveAmplitude() else null
        val confidence = when {
            uncertain || elapsed < 300 || error > 1.5 -> "低"
            elapsed >= 600 && error <= 0.5 && reversals == 0 -> "较高"
            else -> "中"
        }
        val reason = when {
            silent -> "脉冲无回执，按已写出估计"
            reversals > 4 -> "赤纬频繁换向，空程会影响估计"
            !knownDeclination -> "赤纬未知，无法排除近极区观测"
            error > 1.5 -> "漂移波动较大，检查风扰、云和空程"
            total != null -> "同一目标多时角拟合，误差范围为近似值"
            else -> "单方向投影接近零也可能失准。总偏差需时角跨度至少 30°"
        }
        estimate = PolarEstimate(elapsed, samples, fit.slope, abs(projection), error,
            total?.first, total?.second, confidence, reason, span)
        return estimate
    }

    /** The unknown initial hour angle rotates the two coefficients, preserving their norm. */
    private fun solveAmplitude(): Pair<Double, Double>? {
        var cc = 0.0; var ss = 0.0; var cs = 0.0; var cy = 0.0; var sy = 0.0
        for (v in windows) {
            val w = 1 / v.error.pow(2)
            val c = cos(v.angle); val s = sin(v.angle)
            cc += w*c*c; ss += w*s*s; cs += w*c*s
            cy += w*c*v.value; sy += w*s*v.value
        }
        val det = cc*ss - cs*cs
        if (det < (cc + ss).pow(2) * 0.01) return null
        val a = (cy*ss - sy*cs) / det
        val b = (sy*cc - cy*cs) / det
        val scatter = sqrt(windows.sumOf {
            ((it.value - a*cos(it.angle) - b*sin(it.angle)) / it.error).pow(2)
        } / (windows.size - 2))
        val uncertainty = sqrt((ss + cc) / det) * max(1.0, scatter)
        if (scatter > 2 || uncertainty > 2) return null
        return hypot(a,b) to uncertainty
    }
}
