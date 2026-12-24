package com.beichen.guider.dslr

import android.content.Context
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import com.indigo.mobileobservatory.camera.frelit.D5100
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
class FrelitPhoto(
    val jpegFile: File,
    val fitsFile: File?,
    val fitsError: String?,
    val jpegBytes: ByteArray,
    val preview: Bitmap?,
    val effectiveUs: Float,
    val captureMs: Long,
    val width: Int,
    val height: Int,
)

/**
 * 尼康 D5100（仅 VID 04B0 / PID 0429，固件 v1.01b）FReLIT 1.3.0 原生驱动的 Kotlin 桥接。
 *
 * - 所有 USB 调用在单一后台线程串行执行；空闲时每 4 秒心跳一次。
 * - 原始帧 4928×3264 RGGB14（小端 16 位右对齐），满幅 32,169,984 字节。
 * - 曝光请求 232 µs – 3600 s；增益 0–300（默认 100）。
 * - 驱动会在相机 RAM 中运行 FR80 程序并临时修改机身设置，断开时由原生层统一恢复。
 */
class FrelitD5100Camera private constructor(
    val deviceId: Int,
    private val camera: D5100,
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
            return FrelitD5100Camera(device.deviceId, d)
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
    private var previewBuf: ByteArray? = null
    private var photoBuf: ByteArray? = null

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
            checkUsable()
            val buf = previewBuf ?: ByteArray(RAW_BYTES).also { previewBuf = it }
            val ok = camera.capture(us, g, cancel, 0, 0, WIDTH, HEIGHT, buf)
            if (!ok || cancel.get()) return@Callable null
            var factor = 2
            while (WIDTH / factor > previewWidth && factor < 32) factor += 2
            val argb = FrelitRaw.previewArgb(buf, WIDTH, HEIGHT, factor)
            Bitmap.createBitmap(argb, WIDTH / factor, HEIGHT / factor, Bitmap.Config.ARGB_8888)
        })
    }

    /**
     * 拍摄一张全幅 RAW14 并保存为 JPEG + FITS（阻塞，需在 IO 线程调用）。
     * 取消或失败返回 null；取消时相机自行返回空闲并丢弃该帧。
     */
    fun capturePhoto(
        exposureUs: Long,
        gain: Int,
        outDir: File,
        cancel: AtomicBoolean,
        saveFits: Boolean = true,
        jpegQuality: Int = 92,
    ): FrelitPhoto? {
        val us = exposureUs.coerceIn(MIN_EXPOSURE_US, MAX_EXPOSURE_US)
        val g = clampGain(gain)
        return runOnWorker(Callable {
            checkUsable()
            val buf = photoBuf ?: ByteArray(RAW_BYTES).also { photoBuf = it }
            val started = SystemClock.elapsedRealtime()
            val ok = camera.capture(us, g, cancel, 0, 0, WIDTH, HEIGHT, buf)
            if (!ok || cancel.get()) return@Callable null
            val captureMs = SystemClock.elapsedRealtime() - started
            val effectiveUs = effectiveUs(us)

            outDir.mkdirs()
            val stampFormat = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
            val stamp = stampFormat.format(Date())
            val base = "FRELIT_$stamp"
            val jpgFile = File(outDir, "$base.jpg")
            val fitsFile = File(outDir, "$base.fits")

            var fitsPath: File? = null
            var fitsError: String? = null
            if (saveFits) {
                try {
                    val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }
                        .format(Date())
                    FrelitFits.write(buf, WIDTH, HEIGHT, fitsFile, effectiveUs / 1e6, g, iso)
                    fitsPath = fitsFile
                } catch (t: Throwable) {
                    fitsError = t.message ?: t.javaClass.simpleName
                    Log.w(TAG, "FITS write failed", t)
                }
            }

            val jpeg = FrelitRaw.encodeJpeg(buf, WIDTH, HEIGHT, jpegQuality)
            val tmp = File(outDir, "$base.jpg.part")
            FileOutputStream(tmp).use { it.write(jpeg) }
            if (jpgFile.exists()) jpgFile.delete()
            if (!tmp.renameTo(jpgFile)) {
                tmp.copyTo(jpgFile, overwrite = true)
                tmp.delete()
            }
            val preview = FrelitRaw.decodePreview(jpeg, 1600)
            Log.i(
                TAG,
                "capture ok: req=${us}us eff=${"%.1f".format(Locale.US, effectiveUs)}us gain=$g " +
                    "jpeg=${jpeg.size / 1024}KB fits=${fitsPath?.length() ?: 0} captureMs=$captureMs",
            )
            FrelitPhoto(jpgFile, fitsPath, fitsError, jpeg, preview, effectiveUs, captureMs, WIDTH, HEIGHT)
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
        previewBuf = null
        photoBuf = null
        Log.i(TAG, "D5100 session closed")
    }
}
