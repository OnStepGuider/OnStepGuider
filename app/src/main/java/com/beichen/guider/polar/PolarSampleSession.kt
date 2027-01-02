package com.beichen.guider.polar

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/**
 * 采样会话 —— 移植自IndigoObservatory PolarSampleSession.kt（适配地平线上的 SolveResult）。
 *
 * 5 个采样槽：0~2 为三点测量，4 为实时预览/修正帧。采样状态与界面解耦，
 * 跳转页面或重组时仍保留每个点的解析结果与失败原因，供缩略图与失败诊断使用。
 */
enum class PolarSamplePhase { EMPTY, REPOSITION, CAPTURING, SOLVING, COMPLETE, FAILED, CANCELLED }

data class PolarSample(
    val phase: PolarSamplePhase = PolarSamplePhase.EMPTY,
    val result: SolveResult? = null,
    val failure: String? = null,
    val failedPhase: PolarSamplePhase? = null,
    val capturedAt: Long? = null,
    val displaySequence: Long = 0L,
)

data class PolarResumePlan(val startIndex: Int, val reset: Boolean, val moveFirst: Boolean)

/** 断点续测计划：已完成的前 n 点可否接着测，还是需要重置回到第 1 点。 */
fun polarResumePlan(samples: List<PolarSample>, positionedPoint: Int, canResume: Boolean): PolarResumePlan {
    val completed = samples.take(3).takeWhile { it.phase == PolarSamplePhase.COMPLETE }.size
    val reset = !canResume || completed == 3 || completed < positionedPoint
    val start = if (reset) 0 else completed
    return PolarResumePlan(start, reset, !reset && start > positionedPoint)
}

/** 仅在本页、本轮测量内有效。移动或停稳尚未确认时，不猜测架台当前在哪个点。 */
internal class PolarMeasurement(
    val start: PolarAlignSolver.SkyPoint,
    val blindFirst: Boolean,
    val site: NinaAstro.Site,
    /** 本轮有架台读数时固定使用同一连接，中途掉线不能改用照片推算行程。 */
    val mountName: String?,
) {
    private var positionedPoint = -1
    private var confirmed = false
    private val positions = arrayOfNulls<PolarAlignSolver.SkyPoint>(3)
    private val decResolutions = DoubleArray(3)
    var useSolvedHint = blindFirst

    fun invalidatePosition() { confirmed = false }

    fun confirm(index: Int, mount: PolarAlignSolver.SkyPoint?, resolution: Double = 1.0) {
        positionedPoint = index
        positions[index] = mount
        confirmed = true
        decResolutions[index] = resolution
    }

    /** 重拍同一点仍从上一个已完成点算起，不能拿本次失败的读数当起点。 */
    fun travelTo(index: Int, current: PolarAlignSolver.SkyPoint, direction: SweepDirection): Double {
        return travelTo(index, current.raDeg, direction)
    }

    fun travelTo(index: Int, raDeg: Double, direction: SweepDirection): Double {
        val previous = checkNotNull(positions[index - 1]) { "缺少上一点的架台读数，请重新测量" }
        return direction.distance(previous.raDeg, raDeg)
    }

    /** 三点齐全后再检查有无超出机械行程的星场跳变。 */
    fun inconsistentPoint(fields: List<NinaPolarMath.SolvePoint>): Int? {
        if (mountName == null) return null
        return (1..2).firstOrNull { i ->
            val travel = NinaAstro.normSignedDeg(checkNotNull(positions[i]).raDeg - checkNotNull(positions[i - 1]).raDeg)
            NinaPolarMath.exceedsTravel(fields[i - 1], fields[i], travel)
        }
    }

    fun resumePlan(samples: List<PolarSample>): PolarResumePlan? =
        polarResumePlan(samples, positionedPoint, confirmed).takeIf { !it.reset && it.startIndex in 1..2 }

    fun verifyPosition(current: PolarAlignSolver.SkyPoint) {
        val saved = checkNotNull(positions.getOrNull(positionedPoint)) { "缺少上次停稳坐标，请重新测量" }
        check(abs(NinaAstro.normSignedDeg(current.raDeg - saved.raDeg)) <= 0.05 &&
            abs(current.decDeg - saved.decDeg) <= 0.05) { "架台指向与暂停时不符，请重新测量" }
    }

    fun mountDeclination(): NinaPolarMath.MountDeclination? {
        if (mountName == null || decResolutions.any { !it.isFinite() || it <= 0.0 }) return null
        val readings = positions.map { it?.decDeg ?: return null }
        if (readings.any { it !in -90.0..90.0 }) return null
        return NinaPolarMath.MountDeclination((readings.max() - readings.min()) * 3600.0, decResolutions.max())
    }
}

internal fun NinaPolarMath.MountDeclination.warningText(): String? =
    if (exceedsThreshold) "三点间架台赤纬读数相差 %.1f″，可能影响对极轴精度。".format(java.util.Locale.ROOT, spreadArcsec)
    else null

class PolarSampleSession {
    companion object {
        const val PREVIEW_INDEX = 4
        const val SLOT_COUNT = 5
    }

    private val lock = Any()
    private var displaySequence = 0L
    private val _samples = MutableStateFlow(List(SLOT_COUNT) { PolarSample() })
    val samples = _samples.asStateFlow()

    private fun update(index: Int, sample: PolarSample) = synchronized(lock) {
        if (index !in 0 until SLOT_COUNT) return
        val displayed = sample.copy(displaySequence = ++displaySequence)
        _samples.update { current -> current.toMutableList().also { it[index] = displayed } }
    }

    /** 清空全部采样槽（开始新一轮测量时调用）。 */
    fun clear() = synchronized(lock) {
        _samples.value = List(SLOT_COUNT) { PolarSample() }
    }

    fun awaitPosition(index: Int) = update(index, PolarSample(phase = PolarSamplePhase.REPOSITION))

    fun beginCapturing(index: Int) = update(index, PolarSample(phase = PolarSamplePhase.CAPTURING))

    fun beginSolving(index: Int, capturedAt: Long) =
        update(index, PolarSample(phase = PolarSamplePhase.SOLVING, capturedAt = capturedAt))

    fun complete(index: Int, result: SolveResult, capturedAt: Long) =
        update(index, PolarSample(phase = PolarSamplePhase.COMPLETE, result = result, capturedAt = capturedAt))

    fun fail(index: Int, failedPhase: PolarSamplePhase, message: String) =
        update(index, PolarSample(phase = PolarSamplePhase.FAILED, failure = message, failedPhase = failedPhase))

    fun cancel(index: Int) = update(index, PolarSample(phase = PolarSamplePhase.CANCELLED))

    /** 该采样槽对应的中文失败建议（无失败则 null）。 */
    fun adviceFor(index: Int): String? {
        val sample = _samples.value.getOrNull(index) ?: return null
        if (sample.phase != PolarSamplePhase.FAILED) return null
        val details = diagnosePolarFailure(sample.failure.orEmpty(), sample.failedPhase)
        return adviceText(adviceFor(details.reason))
    }
}
