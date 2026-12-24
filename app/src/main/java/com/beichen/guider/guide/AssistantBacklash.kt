package com.beichen.guider.guide

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.*

internal data class StarFrame(val star: Star, val timeMs: Long, val width: Int, val height: Int)

internal data class BacklashRun(val report: AssistantReport, val finalFrame: StarFrame?)

/** Bound commanded travel, verify every measurement and never blind-pulse after losing a star. */
internal suspend fun runAssistantBacklash(
    report: AssistantReport, start: StarFrame, w: DoubleArray, n: DoubleArray,
    maxPulseMs: Int, calStepMs: Int, stage: (String) -> Unit,
    move: suspend (Char, Int, StarFrame, Double) -> StarFrame?,
): BacklashRun {
    val rate = hypot(n[0], n[1])
    val limit = min(2000, maxPulseMs)
    val pulse = max(BacklashConst.NORTH_PULSE_MS, calStepMs).coerceAtMost(limit)
    val trace = mutableListOf<Double>()
    var northSteps = 0
    fun fail(note: String, safe: StarFrame? = null) = BacklashRun(
        report.copy(backlashState = "failed", backlashNote = note,
            trace = trace.toList(), pulseMs = pulse, northSteps = northSteps), safe)
    if (!report.usable || !soundAxes(w,n)) return fail("未满足校准、星点质量或两分钟采样要求，已跳过", start)
    if (pulse < 200 || pulse * rate < 0.5) return fail("脉冲限长或校准速率过低，无法分辨空程", start)
    val clearMs = (5 / rate).roundToInt().coerceIn(100, limit)
    val threshold = min(BacklashConst.EXPECTED_DISTANCE_PX, max(0.5, clearMs * rate * 0.8))
    val steps = ceil(BacklashConst.MIN_NORTH_MS.toDouble() / pulse).toInt().coerceAtLeast(3)
    var cur = start
    fun inside(ms: Int): Boolean {
        val x = cur.star.x + n[0] * ms
        val y = cur.star.y + n[1] * ms
        return x in 15.0..(cur.width - 15.0) && y in 15.0..(cur.height - 15.0)
    }
    if (!inside(0) || !inside(steps * pulse + clearMs * 4)) return fail("北向画幅余量不足，请改选靠近中心的星", start)

    fun position(f: StarFrame): Double {
        val corr = projectErrorToAxes(w, n, f.star.x - start.star.x, f.star.y - start.star.y)
        return -corr[1] - report.decDriftPxPerMin * (f.timeMs - start.timeMs) / 60000.0
    }
    suspend fun advance(dir: Char, ms: Int): Boolean {
        currentCoroutineContext().ensureActive()
        val signed = if (dir == 'n') ms else -ms
        if (!inside(signed)) return false
        val next = move(dir, ms, cur, ms * rate) ?: return false
        if (next.timeMs <= cur.timeMs || next.width != start.width || next.height != start.height) return false
        val dx = next.star.x - cur.star.x
        val dy = next.star.y - cur.star.y
        val along = (dx*n[0] + dy*n[1]) / rate * sign(signed.toDouble())
        val across = (dy*n[0] - dx*n[1]) / rate
        if (along < -2.0 || along > ms * rate * 2 + 2 || abs(across) > max(4.0, ms * rate * 0.5)) return false
        cur = next
        return true
    }
    val stopped = "星点、画幅或赤道仪状态异常，已停止脉冲，请检查星位"
    var consecutive = 0
    var attempts = 0
    while (consecutive < BacklashConst.MIN_COUNT) {
        if (++attempts > BacklashConst.MAX_CLEARING_STEPS || cur.timeMs - start.timeMs > BacklashConst.CLEAR_TIMEOUT_MS)
            return fail("北向未稳定咬合，请检查导星档位和机械空程")
        stage("清除赤纬空程 · 第 $attempts 步")
        val prev = position(cur)
        if (!inside(steps * pulse + clearMs) || !advance('n', clearMs)) return fail(stopped)
        consecutive = if (position(cur) - prev >= threshold) consecutive + 1 else 0
    }
    val zero = position(cur)
    trace.add(0.0)
    repeat(steps) {
        stage("北向测速 · ${it+1}/$steps")
        if (!advance('n', pulse)) return fail(stopped)
        trace.add(position(cur) - zero)
        northSteps++
    }
    val north = trace.zipWithNext { a, b -> b - a }
    repeat(steps) {
        stage("南向回程 · ${it+1}/$steps")
        if (!advance('s', pulse)) return fail(stopped)
        trace.add(position(cur) - zero)
    }
    val result = computeBacklashFromTraces(north, trace.drop(steps), pulse, 0.0)
    if (!result.valid) return fail(result.note)

    // The mount is engaged south. Stop at the original Dec instead of reversing again.
    var remaining = position(cur)
    var tries = 0
    while (remaining > 2 && tries++ < 12) {
        stage("回到赤纬起点 · $tries")
        val ms = (remaining / result.northRatePxPerMs).roundToInt().coerceIn(20, limit)
        if (!advance('s', ms)) return fail(stopped)
        val now = position(cur)
        if (now >= remaining) break
        remaining = now
    }
    val returned = abs(remaining) <= 2
    val note = if (returned) result.note else "未能回到赤纬起点，请重新选星"
    return BacklashRun(report.copy(backlashState = "valid", backlashNote = note, backlashMs = result.backlashMs,
        backlashErrorMs = result.uncertaintyMs, backlashPx = result.backlashPx, pulseMs = pulse,
        northSteps = steps, trace = trace.toList()), cur.takeIf { returned })
}
