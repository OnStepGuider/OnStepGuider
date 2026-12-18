package com.beichen.guider.polar

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 采样会话 —— 移植自IndigoObservatory PolarSampleSession.kt（适配地平线上的 SolveResult）。
 *
 * 5 个采样槽：0~2 为三点测量，4 为实时预览/修正帧。采样状态与界面解耦，
 * 跳转页面或重组时仍保留每个点的解析结果与失败原因，供缩略图与失败诊断使用。
 */
enum class PolarSamplePhase { EMPTY, CAPTURING, SOLVING, COMPLETE, FAILED, CANCELLED }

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
