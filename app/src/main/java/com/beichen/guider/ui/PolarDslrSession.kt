package com.beichen.guider.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.link.PtpCameraLink
import com.beichen.guider.link.SonyRemote
import com.beichen.guider.polar.PolarCaptureFailure
import com.beichen.guider.polar.PolarExposure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/** 在主相机页发起 USB 读取前打时间戳，避免转轴期间的图像参与下一点解算。 */
internal class PolarLiveImage(val jpeg: ByteArray, val preview: Bitmap, val requestedAt: Long) {
    fun fresh(now: Long = System.currentTimeMillis()) = now - requestedAt in 0L..2500L
}

internal suspend fun StateFlow<PolarLiveImage?>.nextPolarImage(after: Long): PolarLiveImage? =
    withTimeoutOrNull(5000) {
        first { it == null || (it.requestedAt > after && it.fresh()) }
    }

/** USB 由主相机页独占。取景模式订阅同一条 JPEG 流，拍照模式先结束取景。 */
internal class PolarDslrSession(
    private val ptp: PtpCameraLink,
    private val busy: () -> Boolean,
    val viewing: () -> Boolean,
    val toggleView: () -> Unit,
    private val beforeShot: suspend () -> Unit,
) {
    val live = MutableStateFlow<PolarLiveImage?>(null)
    val model get() = ptp.info?.model?.takeIf { it.isNotBlank() } ?: "PTP"
    val sony get() = ptp.isSonyCamera
    val connected get() = Core.polarDslr.value === this && ptp.isConnected
    val occupied get() = busy() || ptp.isCaptureActive
    private var lastDigest: ByteArray? = null

    fun ready(liveView: Boolean) = connected && !occupied &&
        (!liveView || (viewing() && live.value?.fresh() == true))

    suspend fun sample(
        resolver: ContentResolver, exposureMs: Int, liveWidth: Int?, log: (String) -> Unit,
    ): FrameHub.Frame = withContext(Dispatchers.IO) {
        if (!connected) throw PolarCaptureFailure("机身已断开，请停止测量后重新连接。")
        if (occupied) throw PolarCaptureFailure("机身正忙，请等拍摄或定时任务结束。")
        try {
            if (liveWidth != null) {
                val image = live.nextPolarImage(System.currentTimeMillis())
                    ?: throw PolarCaptureFailure("取景画面未更新，请检查 USB 连接和机身取景状态。")
                if (!ready(true)) throw PolarCaptureFailure("实时取景已停止，请重新开启取景。")
                decodeNew(image.jpeg, image.requestedAt, 0, liveWidth)
            } else {
                withContext(Dispatchers.Main) { if (connected && !occupied) beforeShot() }
                if (!ready(false) || viewing()) throw PolarCaptureFailure("机身未就绪，请确认已退出实时取景且 USB 仍连接。")
                val seconds = exposureMs / 1000.0
                log("$model · 设置快门 ${seconds}s")
                if (!ptp.setShutterSeconds(seconds)) {
                    val actual = ptp.currentTimedShutterSeconds()
                    if (!sony) ptp.lastWriteInfo().takeIf { it.isNotBlank() }?.let(log)
                    if (actual == null || !PolarExposure.matchesReadback(exposureMs * 1000f, (actual * 1e6).toFloat())) {
                        val readout = actual?.let { "机身当前为 ${it}s。" }.orEmpty()
                        throw PolarCaptureFailure("未触发快门。无法设置 ${seconds}s，${readout}请在机身切到 M 档并将快门调到 ${seconds}s。")
                    }
                    log("机身快门读回为 ${actual}s，沿用机身设置")
                }
                if (sony && ptp.sonyDestination == SonyRemote.Destination.CARD) {
                    throw PolarCaptureFailure("索尼当前仅存卡，未触发快门。请在机身将遥控保存目的地改为「电脑+拍摄装置」或「仅电脑」。")
                }
                val task = currentCoroutineContext()
                task.ensureActive()
                if (!connected) throw PolarCaptureFailure("设置快门期间 USB 连接已断开。")
                val previousSony = ptp.sonyLastPhoto
                val baseline = if (ptp.isSonyCamera) null else ptp.captureBaseline()
                task.ensureActive()
                if (!ready(false)) throw PolarCaptureFailure("机身连接中断或正在拍摄，本次未触发快门。")
                log("单反拍摄中（${seconds}s）…")
                val started = System.currentTimeMillis()
                val resp = ptp.captureTo(PtpCameraLink.StorageTarget.PHONE,
                    exposureSec = seconds, isCancelled = { !task.isActive || !connected })
                task.ensureActive()
                if (!resp.ok) {
                    val reason = ptp.sonyTransferMessage ?: when (resp.code) {
                        PtpCameraLink.RC_DEVICE_BUSY -> "机身正忙，请等写卡或对焦完成。"
                        PtpCameraLink.RC_LOCAL_IO, PtpCameraLink.RC_SESSION_NOT_OPEN -> "USB 通信中断，请重新连接单反。"
                        else -> "机身拒绝拍摄，请检查 M 档、手动对焦及存储卡。"
                    }
                    throw PolarCaptureFailure("拍摄失败（0x%04X）".format(resp.code) + reason)
                }
                if (!connected) throw PolarCaptureFailure("回传前 USB 连接已断开。")
                log("快门指令完成，等待本次 JPEG…")
                val jpeg = if (baseline == null) {
                    val photo = ptp.sonyLastPhoto?.takeIf { it != previousSony }
                        ?: throw PolarCaptureFailure("未收到索尼新照片，请检查机身遥控保存目的地是否包含电脑。")
                    if (!photo.jpeg) throw PolarCaptureFailure("仅收到非 JPEG 文件，请在机身将遥控传输格式设为 JPEG。")
                    resolver.openInputStream(Uri.parse(photo.uri))?.use { it.readBytes() }
                        ?: throw PolarCaptureFailure("手机无法打开本次回传的 JPEG，请检查存储空间。")
                } else {
                    val remaining = (started + exposureMs - System.currentTimeMillis()).coerceIn(0L, exposureMs.toLong())
                    val got = ptp.capturedJpegAfter(baseline, remaining + 10000) { connected }
                    if (got == null) {
                        ptp.lastTransferSummary().takeIf { it.isNotBlank() }?.let { log("取图诊断：$it") }
                        throw PolarCaptureFailure(if (connected) baseline.lookup.failure() else "读取照片时 USB 已断开。")
                    }
                    got
                }
                task.ensureActive()
                log("已收到 JPEG（${jpeg.size / 1024} KB）")
                decodeNew(jpeg, started, exposureMs, null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PolarCaptureFailure) {
            throw e
        } catch (e: Exception) {
            throw PolarCaptureFailure("取图失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun decodeNew(jpeg: ByteArray, started: Long, exposureMs: Int, liveWidth: Int?): FrameHub.Frame {
        val digest = MessageDigest.getInstance("SHA-256").digest(jpeg)
        if (digest.contentEquals(lastDigest)) throw PolarCaptureFailure("收到的是上一帧重复图像，请等机身更新后重试。")
        val frame = decodePolarJpeg(jpeg, started, exposureMs, liveWidth)
            ?: throw PolarCaptureFailure("收到图像但无法解码，请检查 JPEG 是否完整。")
        if (!connected) throw PolarCaptureFailure("机身已断开，本次图像未用于解算。")
        lastDigest = digest
        return frame
    }
}

/** 取景 JPEG 已由机身缩图，按该视场对应的原图宽度换算像素尺度。 */
internal fun decodePolarJpeg(
    jpeg: ByteArray, started: Long, exposureMs: Int, liveWidth: Int? = null,
): FrameHub.Frame? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
    val originalWidth = opts.outWidth
    if (originalWidth < 64 || opts.outHeight < 64 || (liveWidth != null && liveWidth < 64)) return null
    opts.inJustDecodeBounds = false
    opts.inSampleSize = 1
    while (maxOf(originalWidth, opts.outHeight) / opts.inSampleSize > 1920) opts.inSampleSize *= 2
    val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
    val scale = minOf(960f / maxOf(bmp.width, bmp.height), 1f)
    val w = maxOf(1, (bmp.width * scale).toInt())
    val h = maxOf(1, (bmp.height * scale).toInt())
    val small = Bitmap.createScaledBitmap(bmp, w, h, true)
    val argb = IntArray(w * h)
    small.getPixels(argb, 0, w, 0, 0, w, h)
    if (bmp !== small) bmp.recycle()
    small.recycle()
    val luma = ByteArray(w * h) { i ->
        val px = argb[i]
        val r = (px shr 16) and 0xFF
        val g = (px shr 8) and 0xFF
        val b = px and 0xFF
        ((r * 299 + g * 587 + b * 114) / 1000).toByte()
    }
    return FrameHub.Frame(luma, w, h, started + exposureMs, started,
        pixelScaleFactor = (liveWidth ?: originalWidth).toDouble() / w)
}
