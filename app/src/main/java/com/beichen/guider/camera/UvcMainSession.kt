package com.beichen.guider.camera

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import com.beichen.guider.storage.PhotoFolder
import com.beichen.guider.storage.PhotoFolders
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

internal enum class UvcCapture { IDLE, PHOTO, RECORDING, SAVING, FOCUS }

/** UVC 只有到达时间。排除已在队列中的帧，再丢弃两帧并等待至少 250 ms。 */
internal class UvcFocusRequest(private val startUs: Long) {
    val result = CompletableDeferred<FrameHub.Frame>()
    private var lastUs = startUs
    private var frames = 0

    fun offer(nv21: ByteArray, width: Int, height: Int, timeUs: Long) {
        if (result.isCompleted || timeUs <= lastUs) return
        lastUs = timeUs
        if (++frames <= 2 || timeUs - startUs < 250_000) return
        val w = minOf(768, width)
        val h = minOf(768, height)
        val offset = (height - h) / 2 * width + (width - w) / 2
        val y = ByteArray(w * h)
        for (row in 0 until h) {
            val pos = offset + row * width
            nv21.copyInto(y, row * w, pos, pos + w)
        }
        result.complete(FrameHub.Frame(y, w, h, System.currentTimeMillis(), timeUs))
    }
}

internal data class UvcMainState(
    val stream: UvcStream? = null,
    val sizes: List<Pair<Int, Int>> = emptyList(),
    val status: String = "正在连接 UVC 主相机…",
    val capture: UvcCapture = UvcCapture.IDLE,
    val elapsed: Long = 0,
    val lastSaved: UvcSaved? = null,
    val error: Boolean = false,
) {
    val busy get() = capture != UvcCapture.IDLE
    val activityLabel get() = when (capture) {
        UvcCapture.IDLE -> null
        UvcCapture.RECORDING -> "UVC 录像 %02d:%02d".format(elapsed / 60, elapsed % 60)
        else -> status
    }
}

/** 独立于导星 FrameHub 的彩色帧通道。媒体文件、编码器与 UI 状态只在同一工作线程更新。 */
internal class UvcMainSession(
    context: Context, val deviceId: Int, val name: String,
    private val notify: (String) -> Unit = {},
) : Closeable {
    private val app = context.applicationContext
    private val thread = HandlerThread("uvc-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val worker = handler.asCoroutineDispatcher()
    private var focusRequest: UvcFocusRequest? = null
    private val closed = AtomicBoolean()
    private val pending = AtomicBoolean()
    private val ui = MutableStateFlow(UvcMainState())
    private val image = MutableStateFlow<Bitmap?>(null)
    val state = ui.asStateFlow()
    val preview = image.asStateFlow()

    @Volatile private var nextFrameUs = 0L
    @Volatile private var source: UvcStream? = null
    @Volatile private var visible = true
    private var buffer = ByteArray(0)
    private var usbIds: Pair<Int, Int>? = null
    private var video: UvcVideo? = null
    private var photoFolder: PhotoFolder? = null
    private var startUs = 0L
    private var nextPreviewUs = 0L

    private fun post(action: () -> Unit) {
        if (!closed.get()) handler.post { if (!closed.get()) action() }
    }

    fun message(text: String) = post {
        if (source == null) ui.value = ui.value.copy(status = text, error = text.contains("失败") || text.contains("拒绝"))
    }

    fun connected(stream: UvcStream, sizes: List<Pair<Int, Int>>, usbIds: Pair<Int, Int>? = null) = post {
        if (source !== stream && ui.value.capture == UvcCapture.FOCUS) endCapture("UVC 视频流已变更")
        this.usbIds = usbIds
        source = stream
        nextFrameUs = 0
        nextPreviewUs = 0
        ui.value = ui.value.copy(stream = stream, sizes = sizes, status = "等待画面…", error = false)
        resetTimeout()
    }

    fun disconnected(reason: String) = post {
        source = null
        handler.removeCallbacks(timeout)
        image.value = null
        ui.value = ui.value.copy(stream = null, status = reason)
        endCapture(reason)
    }

    fun setVisible(show: Boolean) {
        visible = show
        if (!show) post {
            endCapture("已离开主相机页")
            handler.removeCallbacks(timeout)
            image.value = null
        } else post { if (source != null) resetTimeout() }
    }

    /** 只保留一个正在处理的帧，返回前复制完毕，绝不跨线程保留 libuvc 的缓冲区。 */
    fun frame(bytes: ByteBuffer, stream: UvcStream) {
        if (closed.get() || !visible || source !== stream || bytes.capacity() != stream.bytes) return
        val timeUs = SystemClock.elapsedRealtimeNanos() / 1_000
        if (timeUs < nextFrameUs || !pending.compareAndSet(false, true)) return
        try {
            if (buffer.size != stream.bytes) buffer = ByteArray(stream.bytes)
            bytes.duplicate().apply { clear() }.get(buffer)
            handler.post {
                try {
                    if (!closed.get() && visible && source === stream) process(stream, timeUs)
                } catch (e: Exception) {
                    fail("处理画面失败", e)
                } finally {
                    pending.set(false)
                }
            }
        } catch (e: Throwable) {
            pending.set(false)
            throw e
        }
    }

    fun takePhoto() {
        // 快门按下时固定目录，权限和可写性检查留给相机工作线程。
        val selection = runCatching { PhotoFolders.current(app) }
        post {
            if (!ready()) return@post
            photoFolder = try {
                selection.getOrThrow()?.also {
                    ui.value = ui.value.copy(capture = UvcCapture.SAVING, status = "正在检查照片目录…", error = false)
                    it.checkWritable()
                }
            } catch (e: Exception) {
                fail("未拍照 · ${e.message ?: "请检查照片目录权限"}", e)
                return@post
            }
            // 发布拍照状态前解除预览节流，避免第一张新帧被上一帧的时间窗口丢弃。
            nextFrameUs = 0
            ui.value = ui.value.copy(capture = UvcCapture.PHOTO, status = "正在拍照…", error = false)
        }
    }

    fun record() = post {
        if (!ready()) return@post
        nextFrameUs = 0
        ui.value = ui.value.copy(capture = UvcCapture.RECORDING, status = "正在录像", elapsed = 0, error = false)
    }

    fun stopRecording() = post {
        if (ui.value.capture == UvcCapture.RECORDING) endCapture()
    }

    private fun ready() = !ui.value.busy && visible && source != null && image.value != null

    fun focusReady(expected: UvcStream?, active: Boolean = false) =
        !closed.get() && visible && expected != null && source === expected && image.value != null &&
            (if (active) ui.value.capture == UvcCapture.FOCUS else !ui.value.busy)

    suspend fun <T> withFocus(expected: UvcStream, block: suspend () -> T): T {
        var acquired = false
        try {
            withContext(worker) {
                check(focusReady(expected)) { "UVC 主相机未就绪或正在拍摄" }
                ui.value = ui.value.copy(capture = UvcCapture.FOCUS, status = "正在自动调焦", error = false)
                acquired = true
            }
            return block()
        } finally {
            if (acquired) post { if (ui.value.capture == UvcCapture.FOCUS && source === expected) endCapture() }
        }
    }

    suspend fun focusFrame(expected: UvcStream): FrameHub.Frame = withContext(worker) {
        check(focusReady(expected, true) && focusRequest == null) { "UVC 画面已中断或正在取图" }
        val request = UvcFocusRequest(SystemClock.elapsedRealtimeNanos() / 1_000)
        focusRequest = request
        try {
            withTimeoutOrNull(8_000) { request.result.await() } ?: error("等待 UVC 新帧超时")
        } finally {
            focusRequest = null
        }
    }

    private val timeout = Runnable {
        image.value = null
        val reason = "相机停帧，请检查连接或重新连接"
        recordPhoto(Stage.CAPTURE_FAILED)
        endCapture(reason)
        ui.value = ui.value.copy(status = reason, error = true)
    }

    private fun resetTimeout() {
        handler.removeCallbacks(timeout)
        if (visible) handler.postDelayed(timeout, 8_000)
    }

    private fun process(stream: UvcStream, timeUs: Long) {
        resetTimeout()
        val w = stream.width
        val h = stream.height
        if (image.value == null) ui.value = ui.value.copy(status = "实时预览", error = false)
        when (ui.value.capture) {
            UvcCapture.FOCUS -> focusRequest?.offer(buffer, w, h, timeUs)
            UvcCapture.PHOTO -> try {
                saved(UvcMedia.jpeg(app, photoFolder, buffer, w, h), "照片已保存")
            } catch (e: Exception) {
                fail("照片保存失败 · ${e.message ?: "请检查目录权限和剩余空间"}", e)
            } finally {
                photoFolder = null
            }
            UvcCapture.RECORDING -> try {
                if (video == null) {
                    startUs = timeUs
                    video = UvcVideo(app, w, h)
                }
                video?.write(buffer, timeUs)
                ui.value = ui.value.copy(elapsed = (timeUs - startUs) / 1_000_000)
            } catch (e: Exception) {
                fail("录像失败，请检查存储空间或降低分辨率", e)
            }
            else -> Unit
        }
        nextFrameUs = timeUs + if (video == null) 90_000L else 30_000L
        if (timeUs >= nextPreviewUs) {
            val previewMs = com.beichen.guider.observing.PhoneThermals.current.previewGapMs
            nextPreviewUs = timeUs + maxOf(90L, previewMs) * 1000
            val step = ((maxOf(w, h) + 767) / 768).coerceAtMost(minOf(w, h))
            image.value = Bitmap.createBitmap(UvcPixels.preview(buffer, w, h, step),
                w / step, h / step, Bitmap.Config.ARGB_8888)
        }
    }

    private fun endCapture(reason: String = "") {
        val action = ui.value.capture
        if (action == UvcCapture.IDLE) return
        if (action == UvcCapture.PHOTO) photoFolder = null
        if (action == UvcCapture.FOCUS) {
            focusRequest?.result?.completeExceptionally(IllegalStateException(reason.ifEmpty { "已停止自动调焦" }))
            ui.value = ui.value.copy(capture = UvcCapture.IDLE, status = reason.ifEmpty { "实时预览" })
            return
        }
        val recorder = video
        video = null
        if (recorder == null) {
            val label = if (action == UvcCapture.PHOTO) "照片" else "视频"
            val message = listOf(reason, "未收到新帧，未保存$label").filter { it.isNotEmpty() }.joinToString(" · ")
            ui.value = ui.value.copy(capture = UvcCapture.IDLE, status = message, error = true)
            notify(message)
            return
        }
        ui.value = ui.value.copy(capture = UvcCapture.SAVING, status = "正在保存视频…")
        try {
            saved(recorder.use { it.finish() }, "视频已保存")
        } catch (e: Exception) {
            fail("视频保存失败", e)
        }
    }

    private fun recordPhoto(stage: Stage) {
        if (ui.value.capture != UvcCapture.PHOTO) return
        usbIds?.let { (vid, pid) -> EquipmentUsage.usb("UVC", true, vid, pid, stage) }
    }

    private fun saved(output: UvcSaved, message: String) {
        recordPhoto(Stage.CAPTURED)
        ui.value = ui.value.copy(capture = UvcCapture.IDLE, status = message, lastSaved = output, error = false)
        notify("$message · ${output.path}")
    }

    private fun fail(message: String, e: Exception) {
        if (ui.value.capture == UvcCapture.FOCUS) endCapture(message)
        recordPhoto(Stage.CAPTURE_FAILED)
        runCatching { video?.close() }
        video = null
        android.util.Log.w("UvcMain", message, e)
        ui.value = ui.value.copy(capture = UvcCapture.IDLE, status = message, error = true)
        notify(message)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.post {
            source = null
            handler.removeCallbacks(timeout)
            image.value = null
            ui.value = ui.value.copy(stream = null, status = "已断开")
            endCapture("相机已断开")
            thread.quitSafely()
        }
    }
}
