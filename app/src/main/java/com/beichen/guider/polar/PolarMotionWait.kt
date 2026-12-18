package com.beichen.guider.polar

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 赤道仪转动等待 —— 移植自IndigoObservatory PolarMotionWait.kt。
 * 等待赤道仪进入 / 结束「正在转动」状态，超时分级返回，避免个别固件无响应把流程卡死。
 */
enum class PolarMoveOutcome { COMPLETE, NOT_STARTED, TIMED_OUT }

/**
 * @param busy 轮询赤道仪是否仍在转动
 * @param distanceDeg 预计转动角度（度）
 * @param rateDegPerSec 预计转动速率（度/秒）
 */
suspend fun awaitPolarMove(
    busy: () -> Boolean,
    distanceDeg: Double,
    rateDegPerSec: Double,
): PolarMoveOutcome {
    // 先等赤道仪「开始转动」：5s 内未启动则判定未启动
    val started = withTimeoutOrNull(5000L) {
        while (!busy()) delay(100L)
        true
    } ?: false
    if (!started) return PolarMoveOutcome.NOT_STARTED

    // 转动超时 = 距离 / 速率 × 3 倍余量，钳制在 20s ~ 300s
    val timeout = if (rateDegPerSec > 0.0) {
        (distanceDeg / rateDegPerSec * 3000).toLong().coerceIn(20_000L, 300_000L)
    } else {
        300_000L
    }
    return if (withTimeoutOrNull(timeout) { while (busy()) delay(250L); true } == true) {
        PolarMoveOutcome.COMPLETE
    } else {
        PolarMoveOutcome.TIMED_OUT
    }
}
