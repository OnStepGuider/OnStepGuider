package com.beichen.guider.camera.astro

import android.content.ContentValues
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import android.content.Context
import android.graphics.Bitmap
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.beichen.guider.storage.PhotoFolder
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.*

internal data class MainExposure(val exposureUs: Long, val gain: Int, val frames: Int, val depthMode: DepthMode = DepthMode.AUTO) {
    init {
        require(exposureUs in 1_000L..300_000_000L && gain >= 0 && frames in 1..999)
    }

    fun forCamera(caps: AstroCameraCapabilities) = copy(
        exposureUs = caps.clampExposureUs(exposureUs), gain = caps.clampGain(gain),
    )
}

/** Caller runs on IO. Each uninterrupted stream owns a driver and a private inbox.
 * Never use FrameHub here: guiding can change its exposure, bin, dark and pulse gate at any time. */
internal suspend fun captureMain(
    context: Context, target: AstroDeviceCandidate, settings: MainExposure, preview: Boolean,
    started: AstroStarted, received: AstroReceived,
) {
    currentCoroutineContext().ensureActive()
    val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    val dev = target.device
    ConnectionDiagnostics.astroLink(target.vendor, CameraState.OPENING, main = true, vid = target.vid, pid = target.pid)
    check(usb.deviceList[dev.deviceName]?.deviceId == dev.deviceId && usb.hasPermission(dev)) {
        ConnectionDiagnostics.astroLink(target.vendor, CameraState.USB_FAILED, main = true)
        "主相机已拔出或未授权，请重新连接"
    }
    val inbox = AstroPhotoInbox()
    val driver = astroDriver(target.vendor, inbox)
    driver.depth.mode = settings.depthMode
    target.recordUsage(true, Stage.OPEN)
    val conn = when (target.vendor) {
        AstroVendor.QHY, AstroVendor.TOUPTEK -> try {
            checkNotNull(usb.openDevice(dev)) {
                ConnectionDiagnostics.astroLink(target.vendor, CameraState.USB_FAILED, main = true)
                "主相机 USB 连接失败"
            }
        } catch (e: Exception) {
            target.recordUsage(true, Stage.FAILED)
            throw e
        }
        else -> null
    }
    var failureState = CameraState.OPEN_FAILED
    try {
        val caps = driver.open(context, dev, conn).getOrThrow()
        target.recordUsage(true, Stage.CONNECTED)
        ConnectionDiagnostics.astroLink(target.vendor, CameraState.CONNECTED, main = true)
        failureState = CameraState.START_FAILED
        val actual = settings.forCamera(caps)
        ConnectionDiagnostics.astroSettings(target.vendor, true, actual.depthMode, actual.exposureUs, actual.gain, 1)
        val pixels = caps.sensorWidth.toLong() * caps.sensorHeight
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        check(pixels in 1..Int.MAX_VALUE / 2L && pixels * 4 + 12L * 1024 * 1024 < available) {
            "主相机画幅过大，当前可用内存不足"
        }
        started(caps, actual)
        currentCoroutineContext().ensureActive()
        var startFailure: String? = null
        val ok = driver.startCapture(actual.exposureUs, actual.gain, 1,
            onFrame = { inbox.fail("主相机未返回原始帧") },
            onError = { message ->
                startFailure = message
                inbox.fail(message)
            })
        check(ok) { startFailure ?: "主相机启动曝光失败" }
        ConnectionDiagnostics.astroLink(target.vendor, CameraState.STARTED, main = true)
        failureState = CameraState.CAPTURE_FAILED
        var index = 0
        while (preview || index < actual.frames) {
            val photo = inbox.next(actual.exposureUs / 500 + 15_000L)
            currentCoroutineContext().ensureActive()
            driver.depth.observe(photo.bytes, photo.width * photo.height)
            ConnectionDiagnostics.astroFrame(target.vendor, true, photo.width, photo.height, driver.depth.current)
            received(++index, photo.copy(format = driver.depth.current), caps, actual)
            if (!preview && index == actual.frames) break
            if (preview) delay(120)
            inbox.requestNext()
        }
    } catch (e: EndPausedStream) {
        throw e // Deliberate stream boundary, not a failed or cancelled capture.
    } catch (e: Exception) {
        val state = when (e) {
            is kotlinx.coroutines.TimeoutCancellationException -> CameraState.TIMEOUT
            is kotlinx.coroutines.CancellationException -> CameraState.CANCELLED
            else -> failureState
        }
        if (state != CameraState.CANCELLED) {
            if (failureState == CameraState.OPEN_FAILED) target.recordUsage(true, Stage.FAILED)
            else if (!preview) target.recordUsage(true, Stage.CAPTURE_FAILED)
        }
        ConnectionDiagnostics.astroLink(target.vendor, state, main = true, error = e)
        throw e
    } finally {
        inbox.close()
        try { driver.close() } finally { conn?.close() }
        ConnectionDiagnostics.astroLink(target.vendor, CameraState.CLOSED, main = true)
    }
}

/** Downsample only the on-screen image. A percentile stretch makes dim stars visible. */
internal fun AstroPhoto.previewBitmap(): Bitmap {
    val scale = (maxOf(width, height) + 1023) / 1024
    // 彩色 RAW 按整组 Bayer 单元缩图，单色与彩色都覆盖整幅，避免抽点漏掉小星像。
    val step = if (bayer == null) scale else (scale + 1) / 2 * 2
    val w = (width + step - 1) / step
    val h = (height + step - 1) / step
    val values = IntArray(w * h)
    val histogram = IntArray(if (wide) 65536 else 256)
    for (i in values.indices) {
        val x = i % w * step
        val y = i / w * step
        val right = minOf(width, x + step)
        val bottom = minOf(height, y + step)
        val count = (right - x) * (bottom - y)
        var sum = 0L
        for (sy in y until bottom) {
            var p = sy * width + x
            for (sx in x until right) sum += sample(p++)
        }
        val v = ((sum + count / 2) / count).toInt()
        values[i] = v
        histogram[v]++
    }
    fun quantile(target: Int): Int {
        var n = 0
        for (i in histogram.indices) {
            n += histogram[i]
            if (n > target) return i
        }
        return histogram.lastIndex
    }
    val black = quantile(values.size / 100)
    val span = (quantile(values.size * 999 / 1000) - black).coerceAtLeast(1)
    for (i in values.indices) {
        val grey = ((values[i] - black) * 255 / span).coerceIn(0, 255)
        values[i] = 0xff000000.toInt() or (grey * 0x010101)
    }
    return Bitmap.createBitmap(values, w, h, Bitmap.Config.ARGB_8888)
}

internal fun AstroPhoto.saveFits(
    context: Context, model: String, settings: MainExposure, destination: PhotoFolder?,
): String {
    val name = "Astro_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(receivedMs))}.fits"
    val date = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(receivedMs - settings.exposureUs / 1000))
    fun write(out: OutputStream) {
        val buffered = out.buffered(65536)
        writeFits(buffered, model, settings.exposureUs, settings.gain, date)
        buffered.flush()
    }
    if (destination != null) return destination.save(name, "application/fits", ::write).path
    if (Build.VERSION.SDK_INT >= 29) {
        val resolver = context.contentResolver
        val folder = "${Environment.DIRECTORY_DOWNLOADS}/OnStepGuider"
        val meta = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/fits")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, meta)) { "无法创建 FITS" }
        try {
            checkNotNull(resolver.openOutputStream(uri)).use(::write)
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, ready, null, null) == 1) { "无法完成 FITS 写入" }
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return "$folder/$name"
    }
    val folder = File(checkNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DCIM)), "天文照片")
    check(folder.isDirectory || folder.mkdirs()) { "无法创建天文照片目录" }
    val file = File(folder, name)
    val tmp = File.createTempFile("astro", ".part", folder)
    try {
        tmp.outputStream().use(::write)
        check(!file.exists() && tmp.renameTo(file)) { "无法保存 FITS" }
    } finally { tmp.delete() }
    return file.absolutePath
}
