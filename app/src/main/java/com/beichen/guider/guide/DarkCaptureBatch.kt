package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** 在 IO 线程一次合成并落盘一档。中断不覆盖未完成档，切档不改用户保存的曝光。 */
internal suspend fun captureDarkBatch(
    cacheDir: File,
    original: DarkFrameManager.Key,
    levels: List<Int>,
    count: Int,
    active: () -> Boolean,
    change: (Int) -> Boolean,
    latestSeq: () -> Long,
    nextFrame: suspend (after: Long, ms: Int, timeoutMs: Long) -> FrameHub.Frame,
    store: (DarkFrameManager.MasterDark) -> Boolean,
    restoreFailed: () -> Unit,
    progress: suspend (level: Int, sample: Int) -> Unit = { _, _ -> },
) {
    require(count in 3..60 && levels.isNotEmpty())
    val context = currentCoroutineContext()
    fun verify() {
        context.ensureActive()
        check(active()) { "相机已断开或采集参数已改变" }
    }
    var previous = original.exposureMs
    var restore = false
    try {
        for ((index, ms) in levels.withIndex()) {
            verify()
            if (previous != ms) {
                restore = true
                check(change(ms)) { "相机未确认 ${ms} ms 曝光" }
                restore = ms != original.exposureMs
            }
            val key = original.copy(exposureMs = ms)
            var after = latestSeq()
            // SDK 可能仍在完成上一次曝光，切档后还须丢弃过渡帧。
            val firstWait = maxOf(10_000L, previous + 3L * ms + 5000)
            previous = ms
            DarkFrameStack(cacheDir, key).use { stack ->
                progress(index, 0)
                while (stack.count < count) {
                    verify()
                    val timeout = if (stack.count == 0) firstWait else maxOf(10_000L, 2L * ms + 3000)
                    val frame = nextFrame(after, ms, timeout)
                    verify()
                    check(frame.seq > after) { "暗场帧未更新" }
                    after = frame.seq
                    stack.add(frame)
                    progress(index, stack.count)
                }
                val master = stack.combine()
                verify()
                check(store(master)) { "无法保存 ${ms} ms 暗场，请检查存储空间" }
            }
        }
    } finally {
        // 即使协程已取消也执行。change 必须在相机锁内验证原设备会话。
        if (restore && !runCatching { change(original.exposureMs) }.getOrDefault(false)) restoreFailed()
    }
}
