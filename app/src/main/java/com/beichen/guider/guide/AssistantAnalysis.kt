package com.beichen.guider.guide

import com.beichen.guider.util.normalizeCalibrationPrefix
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Freeze the context at sampling time so reviewing an old run never reinterprets the hardware. */
data class AssistantSetup(
    val encoders: Boolean = false,
    val multiStar: Boolean = false,
    val decAlgo: Int = 4,
    val decMode: Int = 0,
    val camera: String = "",
    val hardwareExposure: Boolean = true,
    val bin: Int = 1,
    val detectBin: Int = 1,
    val supportedBins: List<Int> = emptyList(),
    val minSeconds: Double = 0.01,
    val maxSeconds: Double = 30.0,
) {
    fun toJson() = JSONObject().apply {
        put("encoders", encoders)
        put("multi", multiStar)
        put("decAlgo", decAlgo)
        put("decMode", decMode)
        put("camera", camera)
        put("hardware", hardwareExposure)
        put("bin", bin)
        put("detectBin", detectBin)
        put("bins", JSONArray(supportedBins))
        put("minSec", minSeconds)
        put("maxSec", maxSeconds)
    }

    companion object {
        fun fromJson(o: JSONObject) = AssistantSetup(
            encoders = o.getBoolean("encoders"), multiStar = o.getBoolean("multi"),
            decAlgo = o.getInt("decAlgo"), decMode = o.getInt("decMode"),
            camera = o.getString("camera"), hardwareExposure = o.getBoolean("hardware"),
            bin = o.getInt("bin"), detectBin = o.getInt("detectBin"),
            supportedBins = o.getJSONArray("bins").let { a -> List(a.length()) { a.getInt(it) } },
            minSeconds = o.getDouble("minSec"), maxSeconds = o.getDouble("maxSec"),
        )
    }
}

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
    val setup: AssistantSetup? = null,
    val seeingPx: Double = 0.0,
    val smartDefault: Boolean = false,
    val raStep: Double = 0.0,
    val decStep: Double = 0.0,
    val filteredRange: Double = 0.0,
) {
    val sufficientData get() = calibrated && calibrationWarning.isBlank() && durationSec >= 120 &&
        samples - saturatedFrames >= 20 && meanSnr >= 8 && !saturated && meanHfd !in 0.01..1.0 && meanHfd <= 5
    val usable get() = setup != null && sufficientData
    val canApplyBacklash get() = usable && setup?.encoders == false && setup.decMode == 0 && setup.decAlgo != 0 &&
        backlashState == "valid" && backlashMs in 100..2000 &&
        backlashErrorMs < backlashMs / 2 && backlashNote.isBlank()
    val compensationMs get() = backlashMs / 10 * 10
    fun matches(current: AssistantSetup) = setup?.copy(decAlgo = current.decAlgo) == current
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
    setup?.let { put("setup", it.toJson()) }
    put("seeingPx", seeingPx)
    put("smartDefault", smartDefault)
    put("raStep", raStep)
    put("decStep", decStep)
    put("filteredRange", filteredRange)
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
            fingerprint = normalizeCalibrationPrefix(o.optString("fingerprint")),
            calibrationWarning = o.optString("calibrationWarning"),
            setup = o.optJSONObject("setup")?.let { AssistantSetup.fromJson(it) },
            seeingPx = o.optDouble("seeingPx", 0.0),
            smartDefault = o.optBoolean("smartDefault"),
            raStep = o.optDouble("raStep", 0.0),
            decStep = o.optDouble("decStep", 0.0),
            filteredRange = o.optDouble("filteredRange", 0.0),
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

internal fun analyzeDrift(points: List<DriftPoint>, scale: Double, exposureMs: Int,
                          calibrated: Boolean, fingerprint: String = "", warning: String = "",
                          setup: AssistantSetup = AssistantSetup()): AssistantReport {
    require(points.size >= 2)
    require(scale.isFinite() && scale > 0)
    // Three equally bright peak pixels can occur by chance on 8-bit data. Discard
    // isolated flagged centroids. A sustained plateau disqualifies the run.
    val good = points.filterNot { it.star.saturated }
    val flagged = points.size - good.size
    val saturated = flagged * 10 >= points.size
    val fit = if (good.size >= 2) good else points
    val t = fit.map { it.sec }
    val ra = fit.map { it.ra }
    val dec = fit.map { it.dec }
    val x = assistantAxisStats(t, ra, exposureMs)
    val y = assistantAxisStats(t, dec, exposureMs)
    val moves = assistantMinMoves(t, dec, scale, setup.multiStar, setup.encoders)
    return AssistantReport(
        durationSec = (points.last().sec - points.first().sec).toInt(), samples = points.size,
        raDriftPxPerMin = x.trend.slope * 60, decDriftPxPerMin = y.trend.slope * 60,
        raRmsPx = x.highRms, decRmsPx = y.highRms, meanSnr = fit.sumOf { it.star.snr } / t.size,
        backlashMs = 0, backlashPx = 0.0, raMinMove = moves.ra, decMinMove = moves.dec,
        setup = setup, seeingPx = moves.seeingPx, smartDefault = moves.fallback,
        raStep = x.maxStep, decStep = y.maxStep, filteredRange = x.filteredRange,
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
    val cfg = setup
    if (cfg == null) {
        add("旧版报告未记录测量时的相机与编码器设置，仅供回看。请重新测量后应用建议。")
        return@buildList
    }
    if (!calibrated) add("先校准导星两轴，再测赤经、赤纬与极轴误差。")
    if (calibrationWarning.isNotBlank()) add(calibrationWarning)
    if (durationSec < 120 || samples - saturatedFrames < 20) add("测量不足，建议连续记录 2–10 分钟，至少 20 个有效帧。")
    if (saturated) add("导星星点饱和，换一颗稍暗的星或缩短曝光。")
    else if (saturatedFrames > 0) add("拟合已排除 $saturatedFrames 帧疑似饱和的星点。")
    if (meanSnr < 10) add("信噪比偏低，尝试换一颗较亮且未饱和的星。")
    if (meanHfd > 5 || pixelScale > 1 && meanHfd > 4.5) add("星像偏大，检查导星镜对焦与结露。")
    if (meanHfd in 0.01..1.0) add("星像过小，检查热像素和采样比例。")
    val largeBacklash = backlashState == "valid" && backlashMs > 3000
    val polarLimit = if (largeBacklash || cfg.decMode in 1..2) 10 else 5
    if (projectedArcMin?.let { it > polarLimit } == true)
        add("极轴误差投影超过 ${polarLimit}′，建议用三点对极轴复核。")
    recommendedBin()?.let { bin ->
        if (cfg.hardwareExposure) {
            val target = pixelScale / cfg.bin * bin
            add("像元比例偏小，建议新建设备档案试用硬件 Bin $bin（约 %.2f″/px），重连相机后重新校准。".format(target))
        } else {
            add("采样较密，可在「星点侦测」试用 ${bin}×$bin 检星合并。只影响软件检星，保留原像元比例。")
        }
    }
    if (!usable) return@buildList
    if (smartDefault) add("视宁度推算的最小移动量超过 1.25″，已按像元比例给出保守初值。建议检查风扰并复测。")
    val range = exposureRange()
    val cadence = if (cfg.hardwareExposure) "曝光" else "采样间隔"
    if (driftExposureSec?.let { it < 1.0 } == true)
        add("赤经变化过快，先检查跟踪速度和周期误差，复测后再延长$cadence。")
    else if (range == null) add("推荐曝光超出相机范围，请核对相机参数。")
    else {
        val interval = "%.1f–%.1f 秒".format(range.start, range.endInclusive)
        add(if (cfg.hardwareExposure) "建议导星曝光 $interval。"
            else "建议采样间隔 $interval。间隔不代表相机快门时长。")
    }
    if (cfg.encoders) add("高精度编码器模式下优先降低修正频率，通常无需软件空程补偿。")
    if (backlashState == "valid") add(when {
        cfg.encoders && backlashMs >= 100 -> "实测空程与编码器预期不符，请核对赤纬轴是否有高精度编码器并复测。"
        backlashNote.isNotBlank() -> "未能确认可靠回位或测速，请先检查星位并复测。"
        backlashMs < 100 && backlashMs + backlashErrorMs >= 100 -> "空程接近 100 ms 临界值，建议复测后再选择算法。"
        backlashMs < 100 -> "空程很小，通常无需补偿。"
        largeBacklash -> suggestDirection?.let {
            "空程超过 3 秒。按本次漂移可试用单向赤纬导星「${it.label}」。换目标或翻转后请重新测量。"
        } ?: "空程超过 3 秒，检查机械间隙。漂移方向不够稳定，暂不建议切换单向导星。"
        cfg.decMode != 0 || cfg.decAlgo == 0 -> "赤纬未使用双向修正，无需换向补偿。"
        !canApplyBacklash -> "空程超出可应用范围或不确定度较大，请复测再设置补偿。"
        else -> "如已在赤道仪端补偿，请勿重复开启软件补偿。"
    })
}
