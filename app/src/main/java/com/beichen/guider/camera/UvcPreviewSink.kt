package com.beichen.guider.camera

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.beichen.guider.diagnostics.ConnectionDiagnostics

/**
 * libuvc 3.2.3 的 startPreview 需要有效的 ANativeWindow，且即使只用 NV21
 * 回调，也会同步向窗口写 RGBA 帧。窗口与这次流同寿命，不绑定 Activity 的可见性。
 */
internal class UvcPreviewSink(private val stream: UvcStream) : AutoCloseable {
    // libuvc 强制按采集分辨率写窗口。1080p 一张 RGBA 约 7.9 MiB，消费端无需同时持有两张。
    private val reader = ImageReader.newInstance(stream.width, stream.height, PixelFormat.RGBA_8888, 1)
    private val drain = HandlerThread("uvc-preview-drain")
    private var closed = false
    val surface: Surface get() = reader.surface

    init {
        try {
            // 不能复用 uvc-engine。它在 destroy() 中等原生线程退出，此时仍须让出窗口缓冲区。
            drain.start()
            reader.setOnImageAvailableListener({ discardPreview() }, Handler(drain.looper))
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    @Synchronized
    private fun discardPreview() {
        if (closed) return
        try {
            // 不读像素、不复制、不等待下一帧，每取一张立刻归还，直到队列为空。
            while (true) {
                val image = reader.acquireNextImage() ?: break
                image.close()
            }
        } catch (e: RuntimeException) {
            ConnectionDiagnostics.uvc(ConnectionDiagnostics.CameraState.INVALID_FRAME, stream, e)
        }
    }

    /** 仅在相机 destroy() 完成后关闭。ImageReader 负责释放自己的 Surface。 */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            reader.close()
        } finally {
            drain.quitSafely()
        }
    }
}
