package com.beichen.guider.guide

import kotlin.math.*

/*
 * Adapted from OpenPHDGuiding/phd2 9174a18034f2, guiding_assistant.cpp,
 * guiding_stats.cpp and guide_algorithm.cpp. BSD notices are included in
 * assets/licenses/THIRD_PARTY_PHD2_GA.txt. Only used while analysing a GA run.
 */
internal data class AssistantAxisStats(
    val trend: Trend, val highRms: Double, val maxStep: Double, val filteredRange: Double, val maxRate: Double,
)

// GuidingAsstWin::UpdateInfo, HighPassFilter / LowPassFilter. The first
// centroid establishes zero even if we discarded a saturated first frame.
internal fun assistantAxisStats(t: List<Double>, positions: List<Double>, exposureMs: Int): AssistantAxisStats {
    val exposure = exposureMs / 1000.0
    val sample = max(1.0, exposure)
    val highWeight = 1.0 / (1.0 + sample)
    val lowWeight = sample / (max(6.0, 3.0 * exposure) + sample)
    var high = 0.0
    var mean = 0.0
    var sum = 0.0
    var low = positions.first()
    var lo = low
    var hi = low
    var maxRate = 0.0
    var maxStep = 0.0
    for (i in 1 until positions.size) {
        val delta = positions[i] - positions[i - 1]
        maxStep = max(maxStep, abs(delta))
        high = highWeight * (high + delta)
        val d = high - mean
        mean += d / (i + 1)
        sum += d * (high - mean)
        val step = lowWeight * (positions[i] - low)
        low += step
        lo = min(lo, low)
        hi = max(hi, low)
        val dt = t[i] - t[i - 1]
        if (dt > 0.0001) maxRate = max(maxRate, abs(step) / dt)
    }
    return AssistantAxisStats(fitTrend(t, positions), sqrt(sum / positions.lastIndex), maxStep, hi - lo, maxRate)
}

// AxisStats::GetLinearFitResults uses the final window size as the divisor
// when updating the residual mean. Keep that convention for GA comparison,
// separate from the ordinary least-squares residual RMS in the drift report.
private fun decScatter(t: List<Double>, dec: List<Double>): Double {
    val fit = fitTrend(t, dec)
    val n = t.size
    val avg = dec.average()
    var residualMean = dec.first()
    var residualSum = 0.0
    var rawSum = 0.0
    for (i in t.indices) {
        val d = dec[i] - fit.slope * (t[i] - t.first()) - residualMean
        residualMean += d / n
        residualSum += d * d
        rawSum += (dec[i] - avg).pow(2)
    }
    return sqrt(min(rawSum, residualSum) / (n - 1))
}

private fun seeingEstimate(t: List<Double>, dec: List<Double>): Double {
    if (t.last() - t.first() <= 144.0) return decScatter(t, dec)
    // Overlapping 120 s windows with a 60 s overlap, including a final
    // window of at least 96 s. Don't let a sparse tail win by fitting two points.
    var best = Double.POSITIVE_INFINITY
    var start = 0
    var end = 0
    while (start < t.lastIndex) {
        while (end < t.lastIndex && t[end] - t[start] < 120.0) end++
        if (t[end] - t[start] >= 96.0 && end - start + 1 >= 8) {
            best = min(best, decScatter(t.subList(start, end + 1), dec.subList(start, end + 1)))
        }
        if (end == t.lastIndex) break
        start++
        while (start < end && t[start + 1] <= t[end] - 60.0) start++
    }
    return if (best.isFinite()) best else decScatter(t, dec)
}

internal data class AssistantMinMoves(val ra: Double, val dec: Double, val seeingPx: Double, val fallback: Boolean)

// GuidingAsstWin::GetMinMoveRecs and GuideAlgorithm::SmartDefaultMinMove.
internal fun assistantMinMoves(
    t: List<Double>, dec: List<Double>, scale: Double, multiStar: Boolean, encoders: Boolean,
): AssistantMinMoves {
    val seeing = seeingEstimate(t, dec)
    val estimate = seeing * (if (multiStar) 0.9 else 1.0) * (if (scale < 1.5) 1.28 else 1.65)
    val rounded = (estimate / 0.05 + 0.5).roundToInt() * 0.05
    val fallback = rounded * scale > 1.25
    val decMove = if (fallback) max(0.15, 0.1515 + 0.1548 / scale) else rounded
    val raMove = max(if (multiStar) 0.05 else 0.10, decMove * if (encoders) 1.0 else 0.65)
    // Store exactly the two decimals the Android controls display and apply.
    fun editorValue(v: Double) = (v.coerceIn(0.05, 2.0) * 100).roundToInt() / 100.0
    return AssistantMinMoves(editorValue(raMove), editorValue(decMove), seeing, fallback)
}

// GuidingAsstWin::MakeRecommendations uses high-frequency RA sigma for
// cadence. The separate drift-limiting exposure uses the final RA MinMo.
internal fun AssistantReport.exposureRange(): ClosedFloatingPointRange<Double>? {
    val cfg = setup ?: return null
    val drift = if (raMaxRate > 0) ceil(2 * raRmsPx / raMaxRate) / 2 else 2.0
    val low = if (cfg.encoders) 4.0 else drift.coerceIn(1.0, 2.0)
    val high = if (cfg.encoders) 8.0 else max(low + 2.0, drift.coerceAtMost(4.0))
    val bounded = max(low, cfg.minSeconds)..min(high, cfg.maxSeconds)
    return bounded.takeUnless { it.isEmpty() }
}

internal fun AssistantReport.recommendedBin(): Int? {
    val cfg = setup ?: return null
    val scale = if (cfg.hardwareExposure) pixelScale / cfg.bin else pixelScale
    val current = if (cfg.hardwareExposure) cfg.bin else cfg.detectBin
    if (scale * current >= 0.5) return null
    val choices = if (cfg.hardwareExposure) cfg.supportedBins else (1..4).toList()
    val larger = choices.filter { it in (current + 1)..4 }.sorted()
    return larger.firstOrNull { scale * it >= 0.5 } ?: larger.lastOrNull()
}

internal val AssistantReport.suggestLowpass2: Boolean
    get() {
        val cfg = setup ?: return false
        if (!usable || cfg.decAlgo != 4 || cfg.decMode != 0) return false
        // A failed return or a contradictory measurement should be checked first.
        if (backlashState == "off") return cfg.encoders
        return backlashState == "valid" && backlashNote.isBlank() && backlashMs + backlashErrorMs < 100
    }

internal val AssistantReport.suggestDirection: DecGuideMode?
    get() {
        if (!usable || setup == null || setup.encoders || backlashState != "valid" || backlashMs <= 3000 ||
            backlashNote.isNotBlank() || backlashErrorMs >= backlashMs / 2 ||
            abs(decDriftPxPerMin) <= max(0.05, 2 * decSlopeError)) return null
        // Positive star displacement along the calibrated north vector
        // needs a south correction. Never change a persistent mode from a past drift.
        return if (decDriftPxPerMin > 0.0) DecGuideMode.SOUTH else DecGuideMode.NORTH
    }
