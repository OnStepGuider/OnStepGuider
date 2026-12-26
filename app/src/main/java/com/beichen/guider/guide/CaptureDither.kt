package com.beichen.guider.guide

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 每次启动连拍时固定一份设置。位移和稳定阈值都用导星相机像素。 */
internal data class DitherOptions(
    val enabled: Boolean = false,
    val every: Int = 2,
    val amount: Double = 3.0,
    val raOnly: Boolean = false,
    val pixels: Double = 1.0,
    val seconds: Int = 5,
    val timeout: Int = 90,
) {
    init {
        require(every in 1..999 && amount in 0.5..30.0 && pixels in 0.1..10.0)
        require(seconds in 1..120 && timeout in 5..600 && seconds < timeout)
    }
    val settle get() = SettleRequest(pixels, seconds.toDouble(), timeout.toDouble())
}

/** 只在已确认完成的两张亮场之间移动。total=0 表示无限连拍。 */
internal class CaptureDither(
    private val options: DitherOptions,
    private val total: Int,
    private val ready: () -> Unit,
    private val move: suspend (DitherOptions) -> Unit,
    private val status: suspend (String) -> Unit = {},
    private val awaitFrame: suspend () -> Unit = {},
) {
    val enabled = options.enabled && (total == 0 || total > options.every)
    private var last = 0

    fun due(completed: Int) = enabled && completed > last && completed % options.every == 0 &&
        (total == 0 || completed < total)

    fun checkReady() {
        if (enabled) ready()
    }

    suspend fun beforeNext(completed: Int) {
        currentCoroutineContext().ensureActive()
        if (!enabled || total > 0 && completed >= total) return
        awaitFrame()
        checkReady()
        if (!due(completed)) return
        status("已完成 $completed 张 · 正在抖动，等待导星稳定（最多 ${options.timeout} 秒）")
        currentCoroutineContext().ensureActive()
        move(options)
        currentCoroutineContext().ensureActive()
        checkReady()
        last = completed
        status("导星已稳定 · 准备第 ${completed + 1} 张")
    }
}
