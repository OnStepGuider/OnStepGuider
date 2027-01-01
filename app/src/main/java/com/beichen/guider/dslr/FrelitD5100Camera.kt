package com.beichen.guider.dslr

import android.content.Context
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.storage.PhonePhoto
import com.beichen.guider.storage.PhotoFolder
import com.indigo.mobileobservatory.camera.frelit.D5100
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

/** 一次 FReLIT 全幅 RAW14 拍摄的产物（JPEG 预览 + FITS 原始数据）。 */
internal class FrelitPhoto(
    val jpegFile: PhonePhoto,
    val fitsFile: PhonePhoto?,
    val fitsError: String?,
    val effectiveUs: Float,
    val captureMs: Long,
    val width: Int,
    val height: Int,
)

/** 同一条串行 USB 通道，实机实现只通过 FReLIT 的整帧采集接口读图。 */
internal interface FrelitSensor : Closeable {
    fun heartbeat()
    fun effectiveUs(requestedUs: Long): Float
    fun capture(us: Long, gain: Int, cancel: AtomicBoolean, dst: ByteArray): Boolean
}

private class D5100Sensor(private val camera: D5100) : FrelitSensor {
    override fun heartbeat() = camera.heartbeat()
    override fun effectiveUs(requestedUs: Long) = camera.effectiveUs(requestedUs)
    override fun capture(us: Long, gain: Int, cancel: AtomicBoolean, dst: ByteArray) =
        camera.capture(us, gain, cancel, 0, 0, FrelitRaw.WIDTH, FrelitRaw.HEIGHT, dst)
    override fun close() = camera.close()
}

/**
 * 尼康 D5100（仅 VID 04B0 / PID 0429，固件 v1.01b）FReLIT 1.3.0 原生驱动的 Kotlin 桥接。
 *
 * - 所有 USB 调用在单一后台线程串行执行；空闲时每 4 秒心跳一次。
 * - 原始帧 4928×3264 RGGB14（小端 16 位右对齐），满幅 32,169,984 字节。
 * - 曝光请求 232 µs – 3600 s；增益 0–300（默认 100）。
 * - 驱动会在相机 RAM 中运行 FR80 程序并临时修改机身设置，断开时由原生层统一恢复。
 */
class FrelitD5100Camera internal constructor(
    val deviceId: Int,
    private val camera: FrelitSensor,
    private val stretch: () -> RawStretch = { RawStretch() },
) : Closeable {

    companion object {
        const val TAG = "FReLIT"
        const val WIDTH = FrelitRaw.WIDTH
        const val HEIGHT = FrelitRaw.HEIGHT
        const val RAW_BYTES = FrelitRaw.RAW_BYTES
        const val VID_NIKON = 0x04B0
        const val PID_D5100 = 0x0429
        const val MIN_EXPOSURE_US = 232L
        const val MAX_EXPOSURE_US = 3_600_000_000L
        const val MIN_EXPOSURE_SEC = 0.000232
        const val MAX_EXPOSURE_SEC = 3600.0
        const val DEFAULT_GAIN = 100
        const val MIN_GAIN = 0
        const val MAX_GAIN = 300

        fun isD5100(vid: Int, pid: Int): Boolean = vid == VID_NIKON && pid == PID_D5100

        fun matches(device: UsbDevice): Boolean = isD5100(device.vendorId, device.productId)

        fun clampExposureUs(seconds: Double): Long =
            (seconds * 1_000_000.0).roundToLong().coerceIn(MIN_EXPOSURE_US, MAX_EXPOSURE_US)

        fun clampGain(value: Int): Int = value.coerceIn(MIN_GAIN, MAX_GAIN)

        /** 打开已授权的 D5100。失败时抛出带可读原因的 IOException。 */
        fun open(context: Context, device: UsbDevice): FrelitD5100Camera {
            val mgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager
                ?: throw IOException("无法获取 USB 服务")
            if (!mgr.hasPermission(device)) throw IOException("尚未授予该 USB 设备访问权限")
            val d = try {
                D5100.open(mgr, device)
            } catch (e: Throwable) {
                throw IOException(friendlyOpenError(e), e)
            }
            Log.i(TAG, "D5100 FReLIT 1.3.0 open OK: 4928x3264 RGGB14, serial=${d.javaClass.simpleName}")
            val prefs = com.beichen.guider.util.Prefs(context)
            return FrelitD5100Camera(device.deviceId, D5100Sensor(d)) { prefs.rawStretch }
        }

        private fun friendlyOpenError(e: Throwable): String {
            val raw = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return when {
                raw.contains("Firmware mismatch", ignoreCase = true) ->
                    "机身固件不匹配：仅支持尼康 D5100 固件 v1.01b（$raw）"
                raw.contains("not found", ignoreCase = true) || raw.contains("Expected Nikon D5100") ->
                    "未找到尼康 D5100（VID 04B0 / PID 0429）"
                raw.contains("unsupported endpoints", ignoreCase = true) ->
                    "D5100 USB 高速 PTP 接口端点不匹配（需 Bulk IN 0x81 / OUT 0x02，包长 512）"
                raw.contains("already in use", ignoreCase = true) || raw.contains("busy", ignoreCase = true) ->
                    "D5100 正被其他应用占用或仍在清理，请断开重试"
                raw.contains("Permission", ignoreCase = true) || raw.contains("SecurityException") ->
                    "尚未授予该 USB 设备访问权限"
                else -> "FReLIT 打开失败：$raw"
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FReLIT-D5100-USB").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "FReLIT-D5100-Heartbeat").apply { isDaemon = true }
    }
    private var heartbeatFuture: ScheduledFuture<*>? = null
    private val heartbeatQueued = AtomicBoolean(false)

    @Volatile private var closed = false
    @Volatile private var failed = false
    internal val usable get() = !closed && !failed
    // 预览、成片和解算都在 worker 内用完原始数据，只有独立的处理结果能离开线程。
    private var rawBuf: ByteArray? = null

    /** 心跳/传输发生不可恢复错误时回调（在后台线程触发）。 */
    @Volatile var onLinkLost: ((String) -> Unit)? = null

    init {
        heartbeatFuture = scheduler.scheduleWithFixedDelay({
            if (closed || failed) return@scheduleWithFixedDelay
            if (heartbeatQueued.compareAndSet(false, true)) {
                worker.execute {
                    try {
                        if (!closed && !failed) camera.heartbeat()
                    } catch (t: Throwable) {
                        failed = true
                        Log.e(TAG, "heartbeat failed", t)
                        onLinkLost?.invoke(t.message ?: "心跳失败")
                    } finally {
                        heartbeatQueued.set(false)
                    }
                }
            }
        }, 4, 4, TimeUnit.SECONDS)
    }

    private fun <T> runOnWorker(task: Callable<T>): T {
        if (closed) throw IOException("D5100 会话已关闭")
        val future = worker.submit(task)
        try {
            return future.get()
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is IOException) throw cause
            throw IOException(cause?.message ?: "D5100 USB 操作失败", cause)
        }
    }

    /** 只有驱动通信失败才断开相机。取消时严禁把复用缓冲区里的上次曝光交给调用者。 */
    private fun readRaw(us: Long, gain: Int, cancel: AtomicBoolean): ByteArray? {
        checkUsable()
        if (cancel.get()) return null
        val buf = rawBuf ?: ByteArray(RAW_BYTES).also { rawBuf = it }
        val ok = try {
            camera.capture(us, gain, cancel, buf)
        } catch (e: IOException) {
            failed = true
            onLinkLost?.invoke(e.message ?: "RAW14 读取失败")
            throw e
        }
        return if (ok && !cancel.get() && !closed) buf else null
    }

    /** 解析不写盘，不走 PTP 文件列表、JPEG 或主相机的旧预览。 */
    internal fun captureForSolve(exposureMs: Int, gain: Int, cancel: AtomicBoolean): FrameHub.Frame? {
        val us = (exposureMs * 1000L).coerceIn(MIN_EXPOSURE_US, MAX_EXPOSURE_US)
        return runOnWorker(Callable {
            val started = System.currentTimeMillis()
            val buf = readRaw(us, clampGain(gain), cancel) ?: return@Callable null
            FrelitRaw.solveFrame(buf, WIDTH, HEIGHT, started, (us / 1000L).toInt())
                .takeUnless { cancel.get() || closed }
        })
    }

    /** 查询量化后的实际曝光时间（微秒），不发 USB 命令。 */
    fun effectiveUs(requestedUs: Long): Float =
        try {
            camera.effectiveUs(requestedUs.coerceIn(MIN_EXPOSURE_US, MAX_EXPOSURE_US))
        } catch (t: Throwable) {
            requestedUs.toFloat()
        }

    /**
     * 拍摄一帧降采样预览（阻塞，需在 IO 线程调用）。取消或失败返回 null。
     * @param previewWidth 期望最大宽度，实际按 2 的偶数倍降采样（例如 1280 → 1232×816）。
     */
    fun previewFrame(exposureUs: Long, gain: Int, cancel: AtomicBoolean, previewWidth: Int = 1280): Bitmap? {
        val us = exposureUs.coerceIn(MIN_EXPOSURE_US, MAX_EXPOSURE_US)
        val g = clampGain(gain)
        return runOnWorker(Callable {
            val buf = readRaw(us, g, cancel) ?: return@Callable null
            var factor = 2
            while (WIDTH / factor > previewWidth && factor < 32) factor += 2
            val levels = FrelitRaw.displayLevels(buf, WIDTH, HEIGHT, stretch())
            val argb = FrelitRaw.previewArgb(buf, WIDTH, HEIGHT, factor, levels)
            Bitmap.createBitmap(argb, WIDTH / factor, HEIGHT / factor, Bitmap.Config.ARGB_8888)
        })
    }

    /**
     * 拍摄一张全幅 RAW14 并保存为 JPEG + FITS（阻塞，需在 IO 线程调用）。
     * 取图取消返回 null；收到完整帧后尽量保留原图，写入异常不影响相机会话。
     */
    internal fun capturePhoto(
        exposureUs: Long,
        gain: Int,
        outDir: File,
        cancel: AtomicBoolean,
        saveFits: Boolean = true,
        jpegQuality: Int = 92,
        folder: PhotoFolder? = null,
        onPreview: (Bitmap) -> Unit = {},
    ): FrelitPhoto? {
        val us = exposureUs.coerceIn(MIN_EXPOSURE_US, MAX_EXPOSURE_US)
        val g = clampGain(gain)
        return runOnWorker(Callable {
            if (cancel.get()) return@Callable null
            folder?.checkWritable()
            val started = SystemClock.elapsedRealtime()
            val observed = Date()
            val buf = readRaw(us, g, cancel) ?: return@Callable null
            val captureMs = SystemClock.elapsedRealtime() - started
            val effectiveUs = effectiveUs(us)
            // 同一张的预览、全幅 JPEG 和低内存半幅 JPEG 使用同一份设置。
            val levels = FrelitRaw.displayLevels(buf, WIDTH, HEIGHT, stretch())
            val preview = runCatching {
                val argb = FrelitRaw.previewArgb(buf, WIDTH, HEIGHT, 4, levels)
                Bitmap.createBitmap(argb, WIDTH / 4, HEIGHT / 4, Bitmap.Config.ARGB_8888)
            }.onFailure { Log.w(TAG, "RAW preview failed", it) }.getOrNull()
            if (cancel.get() || closed) preview?.recycle()
            else preview?.let(onPreview)

            if (folder == null && !outDir.isDirectory && !outDir.mkdirs()) throw IOException("已收到 RAW14，无法创建手机照片目录")
            val stampFormat = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
            val stamp = stampFormat.format(observed)
            val base = "FRELIT_$stamp"
            fun save(name: String, mime: String, write: (OutputStream) -> Unit): PhonePhoto {
                if (folder != null) return folder.save(name, mime, write)
                val file = File(outDir, name)
                writeFrelitFile(file, write)
                return PhonePhoto.local(file)
            }

            var fits: PhonePhoto? = null
            var fitsError: String? = null
            if (saveFits) {
                try {
                    val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }
                        .format(observed)
                    fits = save("$base.fits", "application/fits") {
                        FrelitFits.write(buf, WIDTH, HEIGHT, it, effectiveUs / 1e6, g, iso)
                    }
                } catch (t: Throwable) {
                    fitsError = t.message ?: t.javaClass.simpleName
                    Log.w(TAG, "FITS write failed", t)
                }
            }

            val jpeg = try {
                save("$base.jpg", "image/jpeg") {
                    FrelitRaw.writeJpeg(buf, WIDTH, HEIGHT, levels, jpegQuality, it)
                }
            } catch (e: Throwable) {
                val saved = fits?.let { "FITS 已保存至 ${it.path}" }
                    ?: fitsError?.let { "FITS 写入也失败：$it" } ?: "请检查手机存储空间"
                throw IOException("已收到 RAW14，JPEG 写入失败（$saved）：${e.message}", e)
            }
            Log.i(
                TAG,
                "capture ok: req=${us}us eff=${"%.1f".format(Locale.US, effectiveUs)}us gain=$g " +
                    "jpeg=${jpeg.size / 1024}KB fits=${fits?.size ?: 0} captureMs=$captureMs",
            )
            FrelitPhoto(jpeg, fits, fitsError, effectiveUs, captureMs, WIDTH, HEIGHT)
        })
    }

    private fun checkUsable() {
        if (closed) throw IOException("D5100 会话已关闭")
        if (failed) throw IOException("D5100 USB 通信已中断，请重新连接")
    }

    /** 取消当前曝光并释放 USB。请先对传入 capture 的 cancel 标志置 true。 */
    override fun close() {
        if (closed) return
        closed = true
        runCatching { heartbeatFuture?.cancel(false) }
        runCatching { scheduler.shutdownNow() }
        try {
            worker.submit {
                try {
                    camera.close()
                } catch (t: Throwable) {
                    Log.w(TAG, "close error: ${t.message}")
                }
            }.get(10, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            Log.w(TAG, "close wait: ${t.message}")
        }
        worker.shutdown()
        rawBuf = null
        Log.i(TAG, "D5100 session closed")
    }
}
