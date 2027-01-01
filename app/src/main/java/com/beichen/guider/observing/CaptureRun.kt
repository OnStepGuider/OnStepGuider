package com.beichen.guider.observing

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal enum class CapturePause { RUNNING, REQUESTED, PAUSED }

/** 一次拍摄独立的进度。目标为 0 表示不限张数，绝不推算此时的结束时间。 */
internal data class CaptureProgress(
    val id: String,
    val total: Int,
    val completed: Int = 0,
    val exposureMs: Long?,
    val gapMs: Long = 0,
    val frameStartMs: Long? = null,
    val intervalStartMs: Long? = null,
    val pause: CapturePause = CapturePause.RUNNING,
    val revision: Long = 0,
) {
    val canPause get() = total == 0 || (total > 1 && completed + (if (frameStartMs == null) 0 else 1) < total)
    val actionLabel get() = when (pause) {
        CapturePause.RUNNING -> "暂停连拍"
        CapturePause.REQUESTED -> "取消暂停"
        CapturePause.PAUSED -> "继续连拍"
    }
    val stageLabel get() = when (pause) {
        CapturePause.RUNNING -> when {
            total > 0 && completed == total -> "拍摄完成"
            frameStartMs != null -> "拍摄中"
            else -> "准备拍摄"
        }
        CapturePause.REQUESTED -> if (frameStartMs == null) "正在暂停" else "本张完成后暂停"
        CapturePause.PAUSED -> "连拍已暂停"
    }
    val countLabel get() = if (total == 0) "已拍 $completed 张" else "$completed / $total 张"

    /** 仅用已知的曝光和间隔估算，抖动、回传和写盘耗时不作承诺。 */
    fun remainingMs(nowMs: Long): Long? {
        val ms = exposureMs?.takeIf { it > 0 } ?: return null
        if (total <= completed || pause != CapturePause.RUNNING) return null
        val count = (total - completed).toLong()
        val elapsed = frameStartMs?.let { (nowMs - it).coerceIn(0, ms) } ?: 0L
        val interval = intervalStartMs?.let { gapMs - (nowMs - it).coerceIn(0, gapMs) } ?: 0L
        if (ms > Long.MAX_VALUE / count) return null
        val shooting = count * ms - elapsed
        if (interval > Long.MAX_VALUE - shooting) return null
        if (count > 1 && gapMs > (Long.MAX_VALUE - shooting - interval) / (count - 1)) return null
        return (shooting + (count - 1) * gapMs + interval).takeIf { it > 0 }
    }
}

/**
 * 只在下一张快门前等待。暂停不取消正在曝光、写盘或等待导星稳定的协程。
 * 同一动作可能同时来自应用和通知。序号使旧通知既不能重放也不能影响下一组。
 */
internal class CaptureRun(
    total: Int,
    exposureMs: Long?,
    gapMs: Long = 0,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val progress = MutableStateFlow(CaptureProgress(
        UUID.randomUUID().toString(), total, exposureMs = exposureMs, gapMs = gapMs,
    ))
    val state = progress.asStateFlow()
    val current get() = state.value

    @Synchronized
    fun toggle(id: String, revision: Long): Boolean {
        val value = current
        if (value.id != id || value.revision != revision || !value.canPause) return false
        val next = if (value.pause == CapturePause.RUNNING) CapturePause.REQUESTED else CapturePause.RUNNING
        progress.value = value.copy(pause = next, revision = revision + 1)
        return true
    }

    @Synchronized
    fun tryExposing(actualMs: Long? = null): Boolean {
        if (current.pause != CapturePause.RUNNING) return false
        progress.value = current.copy(frameStartMs = now(), intervalStartMs = null, exposureMs = actualMs ?: current.exposureMs)
        return true
    }

    suspend fun beginFrame(actualMs: Long? = null) {
        do {
            awaitReady()
        } while (!tryExposing(actualMs))
    }

    @Synchronized
    fun confirmExposure(actualMs: Long) {
        progress.value = current.copy(frameStartMs = now(), exposureMs = actualMs)
    }

    @Synchronized
    fun saved(completed: Int) {
        progress.value = current.copy(completed = completed, frameStartMs = null,
            intervalStartMs = if (current.gapMs > 0) now() else null)
    }

    /** 暂停期间算入最小拍摄间隔。恢复不会跳过尚未走完的间隔。 */
    suspend fun waitInterval() {
        val start = current.intervalStartMs ?: now()
        while (true) {
            awaitReady()
            val remaining = current.gapMs - (now() - start)
            if (remaining <= 0) return
            withTimeoutOrNull(remaining) { state.first { it.pause != CapturePause.RUNNING } } ?: return
        }
    }

    /** 必须在关闭连续采集的 SDK 流后调用，不能让暂停中的下一帧进入新序列。 */
    suspend fun awaitReady() {
        while (true) {
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (current.pause == CapturePause.RUNNING) return
                if (current.pause == CapturePause.REQUESTED) {
                    progress.value = current.copy(pause = CapturePause.PAUSED, frameStartMs = null)
                }
            }
            state.first { it.pause != CapturePause.PAUSED }
        }
    }
}
