package com.beichen.guider.guide

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** 导星助手跑完一份测量报告 */
data class AssistantReport(
    val durationSec: Int,
    val samples: Int,
    val raDriftPxPerMin: Double,
    val decDriftPxPerMin: Double,
    val raRmsPx: Double,
    val decRmsPx: Double,
    val meanSnr: Double,
    val backlashMs: Int,
    val backlashPx: Double,
    val raMinMove: Double,
    val decMinMove: Double,
    val pixelScale: Double,
    val createdAt: Long = 0L,
    val calibrated: Boolean = false,
    val exposureMs: Int = 0,
    val meanMass: Double = 0.0,
    val meanHfd: Double = 0.0,
    val saturated: Boolean = false,
    val saturatedFrames: Int = 0,
    val raPeakPx: Double = 0.0,
    val decPeakPx: Double = 0.0,
    val raRangePx: Double = 0.0,
    val raMaxRate: Double = 0.0,
    val decResidualRms: Double = 0.0,
    val decSlopeError: Double = 0.0,
    val backlashState: String = "",
    val backlashNote: String = "",
    val backlashErrorMs: Int = 0,
    val pulseMs: Int = 0,
    val northSteps: Int = 0,
    val trace: List<Double> = emptyList(),
    val fingerprint: String = "",
    val calibrationWarning: String = "",
) {
    val usable get() = calibrated && calibrationWarning.isBlank() && durationSec >= 120 &&
        samples - saturatedFrames >= 20 && meanSnr >= 8 && !saturated && meanHfd !in 0.01..1.0 && meanHfd <= 5
    val canApplyBacklash get() = usable && backlashState == "valid" && backlashMs in 100..2000 &&
        backlashErrorMs < backlashMs / 2 && backlashNote.isBlank()
    val driftExposureSec get() = if (raMaxRate > 1e-6) raMinMove / raMaxRate else null
    val projectedArcMin get() = if (calibrated && calibrationWarning.isBlank() && !saturated &&
        durationSec >= 120 && samples - saturatedFrames >= 20)
        abs(decDriftPxPerMin * pixelScale) / POLAR_RATE else null
    val totalRmsPx: Double get() = sqrt(raRmsPx * raRmsPx + decRmsPx * decRmsPx)
}

/** 逐条保存，旧版缺少坐标轴和空程有效性信息的记录只供回看。 */
fun AssistantReport.toJson(): String = JSONObject().apply {
    put("durationSec", durationSec)
    put("samples", samples)
    put("raDriftPxPerMin", raDriftPxPerMin)
    put("decDriftPxPerMin", decDriftPxPerMin)
    put("raRmsPx", raRmsPx)
    put("decRmsPx", decRmsPx)
    put("meanSnr", meanSnr)
    put("backlashMs", backlashMs)
    put("backlashPx", backlashPx)
    put("raMinMove", raMinMove)
    put("decMinMove", decMinMove)
    put("pixelScale", pixelScale)
    put("createdAt", createdAt)
    put("calibrated", calibrated)
    put("exposureMs", exposureMs)
    put("meanMass", meanMass)
    put("meanHfd", meanHfd)
    put("saturated", saturated)
    put("saturatedFrames", saturatedFrames)
    put("raPeakPx", raPeakPx)
    put("decPeakPx", decPeakPx)
    put("raRangePx", raRangePx)
    put("raMaxRate", raMaxRate)
    put("decResidualRms", decResidualRms)
    put("decSlopeError", decSlopeError)
    put("backlashState", backlashState)
    put("backlashNote", backlashNote)
    put("backlashErrorMs", backlashErrorMs)
    put("pulseMs", pulseMs)
    put("northSteps", northSteps)
    put("trace", JSONArray(trace))
    put("fingerprint", fingerprint)
    put("calibrationWarning", calibrationWarning)
}.toString()

fun parseAssistantReport(raw: String?): AssistantReport? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = JSONObject(raw)
        AssistantReport(
            durationSec = o.getInt("durationSec"),
            samples = o.getInt("samples"),
            raDriftPxPerMin = o.getDouble("raDriftPxPerMin"),
            decDriftPxPerMin = o.getDouble("decDriftPxPerMin"),
            raRmsPx = o.getDouble("raRmsPx"),
            decRmsPx = o.getDouble("decRmsPx"),
            meanSnr = o.getDouble("meanSnr"),
            backlashMs = o.getInt("backlashMs"),
            backlashPx = o.getDouble("backlashPx"),
            raMinMove = o.getDouble("raMinMove"),
            decMinMove = o.getDouble("decMinMove"),
            pixelScale = o.getDouble("pixelScale"),
            createdAt = o.optLong("createdAt"),
            calibrated = o.optBoolean("calibrated"),
            exposureMs = o.optInt("exposureMs"),
            meanMass = o.optDouble("meanMass", 0.0),
            meanHfd = o.optDouble("meanHfd", 0.0),
            saturated = o.optBoolean("saturated"),
            saturatedFrames = o.optInt("saturatedFrames"),
            raPeakPx = o.optDouble("raPeakPx", 0.0),
            decPeakPx = o.optDouble("decPeakPx", 0.0),
            raRangePx = o.optDouble("raRangePx", 0.0),
            raMaxRate = o.optDouble("raMaxRate", 0.0),
            decResidualRms = o.optDouble("decResidualRms", 0.0),
            decSlopeError = o.optDouble("decSlopeError", 0.0),
            backlashState = o.optString("backlashState"),
            backlashNote = o.optString("backlashNote"),
            backlashErrorMs = o.optInt("backlashErrorMs"),
            pulseMs = o.optInt("pulseMs"),
            northSteps = o.optInt("northSteps"),
            trace = o.optJSONArray("trace")?.let { a -> List(a.length()) { a.getDouble(it) } }.orEmpty(),
            fingerprint = o.optString("fingerprint"),
            calibrationWarning = o.optString("calibrationWarning"),
        )
    }.getOrNull()
}

internal fun assistantHistory(raw: String): List<AssistantReport> = runCatching {
    val list = JSONArray(raw)
    (0 until list.length()).mapNotNull { parseAssistantReport(list.optString(it)) }
}.getOrDefault(emptyList())

internal fun addAssistantReport(previous: List<AssistantReport>, latest: AssistantReport): List<AssistantReport> {
    val all = listOf(latest) + previous
    val keep = all.take(3)
    if (keep.any { it.backlashState == "valid" }) return keep
    val measured = all.drop(3).firstOrNull { it.backlashState == "valid" }
    return if (measured == null) keep else keep.take(2) + measured
}

internal fun encodeAssistantHistory(history: List<AssistantReport>): String =
    JSONArray(history.map { JSONObject(it.toJson()) }).toString()

internal fun soundAxes(w: DoubleArray?, n: DoubleArray?): Boolean {
    if (w == null || n == null) return false
    val a = hypot(w[0], w[1])
    val b = hypot(n[0], n[1])
    return a > 1e-9 && b > 1e-9 && abs(w[0] * n[1] - w[1] * n[0]) / (a * b) >= 0.2
}

internal data class DriftPoint(val sec: Double, val ra: Double, val dec: Double, val star: Star)

private data class AxisStats(val trend: Trend, val highRms: Double, val maxRate: Double)

/** Separate short-period motion from drift with a time-aware 5 s low pass. */
private fun axisStats(t: List<Double>, y: List<Double>): AxisStats {
    val trend = fitTrend(t, y)
    var low = y.first()
    var sum = 0.0
    var maxRate = 0.0
    var start = 0
    var prevLow = low
    for (i in 1 until t.size) {
        val dt = t[i] - t[i-1]
        val residual = y[i] - trend.slope * (t[i] - t[0])
        low += (residual - low) * (1.0 - exp(-dt / 5.0))
        sum += (residual - low).pow(2)
        if (t[i] - t[start] >= 5) {
            val rate = (low - prevLow) / (t[i] - t[start]) + trend.slope
            maxRate = max(maxRate, abs(rate))
            start = i
            prevLow = low
        }
    }
    return AxisStats(trend, sqrt(sum / (t.size - 1)), maxRate)
}

internal fun analyzeDrift(points: List<DriftPoint>, scale: Double, exposureMs: Int,
                          calibrated: Boolean, fingerprint: String = "", warning: String = ""): AssistantReport {
    require(points.size >= 2)
    // Three equally bright peak pixels can occur by chance on 8-bit data. Discard
    // isolated flagged centroids. A sustained plateau disqualifies the run.
    val good = points.filterNot { it.star.saturated }
    val flagged = points.size - good.size
    val saturated = flagged * 10 >= points.size
    val fit = if (good.size >= 2) good else points
    val t = fit.map { it.sec }
    val ra = fit.map { it.ra }
    val dec = fit.map { it.dec }
    val x = axisStats(t, ra)
    val y = axisStats(t, dec)
    // A conservative dead band for seeing, rounded to the parameter editor's precision.
    fun minMove(rms: Double) = round((1.3 * rms).coerceIn(0.10, 2.0) * 100) / 100
    return AssistantReport(
        durationSec = (points.last().sec - points.first().sec).toInt(), samples = points.size,
        raDriftPxPerMin = x.trend.slope * 60, decDriftPxPerMin = y.trend.slope * 60,
        raRmsPx = x.highRms, decRmsPx = y.highRms, meanSnr = fit.sumOf { it.star.snr } / t.size,
        backlashMs = 0, backlashPx = 0.0, raMinMove = minMove(x.highRms), decMinMove = minMove(y.highRms),
        pixelScale = scale, createdAt = System.currentTimeMillis(),
        calibrated = calibrated, exposureMs = exposureMs, meanMass = fit.sumOf { it.star.mass } / t.size,
        meanHfd = fit.sumOf { it.star.hfd } / t.size, saturated = saturated, saturatedFrames = flagged,
        raPeakPx = ra.maxOf { abs(it) }, decPeakPx = dec.maxOf { abs(it) },
        raRangePx = ra.max() - ra.min(), raMaxRate = x.maxRate,
        decResidualRms = y.trend.rms, decSlopeError = y.trend.slopeError * 60,
        backlashState = "off", fingerprint = fingerprint, calibrationWarning = warning,
    )
}

internal fun AssistantReport.recommendations(): List<String> = buildList {
    if (!calibrated) add("先校准导星两轴，再测赤经、赤纬与极轴误差。")
    if (calibrationWarning.isNotBlank()) add(calibrationWarning)
    if (durationSec < 120 || samples - saturatedFrames < 20) add("测量不足，建议连续记录 2–10 分钟，至少 20 个有效帧。")
    if (saturated) add("导星星点饱和，换一颗稍暗的星或缩短曝光。")
    else if (saturatedFrames > 0) add("拟合已排除 $saturatedFrames 帧疑似饱和的星点。")
    if (meanSnr < 8) add("信噪比偏低，尝试增加曝光或换亮星。")
    if (meanHfd > 5) add("星像偏大，检查导星镜对焦与结露。")
    if (meanHfd in 0.01..1.0) add("星像过小，检查热像素和采样比例。")
    if (projectedArcMin?.let { it > 5 } == true) add("极轴误差投影偏大，建议用三点对极轴复核。")
    if (usable) {
        val limit = driftExposureSec
        if (limit != null && limit < 1) add("赤经漂移很快，先检查跟踪速度与周期误差，再尝试短曝光。")
        else add("建议导星曝光 1–%.1f 秒，兼顾视宁度和赤经漂移。".format(min(3.0, limit ?: 3.0)))
    }
    if (backlashState == "valid") add(when {
        backlashMs < 100 -> "空程很小，通常无需补偿。"
        backlashMs > 3000 -> "空程很大，建议检查机械间隙或采用单向赤纬导星。"
        !canApplyBacklash -> "空程超出可应用范围或不确定度较大，请复测再设置补偿。"
        else -> "如已在赤道仪端补偿，请勿重复开启软件补偿。"
    })
}
