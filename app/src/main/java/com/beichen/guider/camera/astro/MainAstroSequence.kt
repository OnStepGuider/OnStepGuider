package com.beichen.guider.camera.astro

import com.beichen.guider.guide.CaptureDither
import com.beichen.guider.observing.CaptureRun
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias AstroStarted = suspend (AstroCameraCapabilities, MainExposure) -> Unit
internal typealias AstroReceived = suspend (Int, AstroPhoto, AstroCameraCapabilities, MainExposure) -> Unit

// Unwind the SDK callback and close the current inbox before sleeping between frames.
internal class EndPausedStream : kotlinx.coroutines.CancellationException()

/**
 * One stream owns one driver and inbox. The SDK may already be exposing the next
 * frame while we save FITS. Close the stream at each boundary, then dither, wait
 * for stable guiding and only then open a fresh stream. A callback timestamp
 * alone cannot prove that an exposure started after the mount settled.
 */
internal suspend fun captureMainSequence(
    settings: MainExposure,
    preview: Boolean,
    dither: CaptureDither?,
    run: CaptureRun? = null,
    stream: suspend (MainExposure, AstroStarted, AstroReceived) -> Unit,
    started: suspend (Int, AstroCameraCapabilities, MainExposure) -> Unit,
    received: AstroReceived,
) {
    if (preview) {
        stream(settings, { caps, actual -> started(1, caps, actual) }, received)
        return
    }
    val total = settings.frames
    var completed = 0
    while (completed < total) {
        currentCoroutineContext().ensureActive()
        run?.awaitReady()
        dither?.beforeNext(completed)
        run?.beginFrame()
        currentCoroutineContext().ensureActive()
        val offset = completed
        var end = offset + 1
        while (end < total && dither?.due(end) != true) end++
        try {
            stream(settings.copy(frames = end - offset), { caps, actual ->
                started(offset + 1, caps, actual.copy(frames = total))
                dither?.checkReady()
                run?.confirmExposure((actual.exposureUs / 1000).coerceAtLeast(1))
            }) { index, photo, caps, actual ->
                currentCoroutineContext().ensureActive()
                check(completed < end && offset + index == completed + 1) { "主相机帧序号异常" }
                dither?.checkReady()
                received(completed + 1, photo, caps, actual.copy(frames = total))
                completed++
                run?.saved(completed)
                if (completed < end && run?.tryExposing() == false) throw EndPausedStream()
            }
        } catch (_: EndPausedStream) {
            currentCoroutineContext().ensureActive()
            continue
        }
        check(completed == end) { "主相机提前停止采集" }
    }
}
