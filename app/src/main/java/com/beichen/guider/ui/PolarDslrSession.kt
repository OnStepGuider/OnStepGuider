package com.beichen.guider.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.dslr.FrelitD5100Camera
import com.beichen.guider.link.PtpCameraLink
import com.beichen.guider.link.SonyRemote
import com.beichen.guider.polar.PolarCaptureFailure
import com.beichen.guider.polar.PolarExposure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 在主相机页发起 USB 读取前打时间戳，避免转轴期间的图像参与下一点解算。 */
internal class PolarLiveImage(val jpeg: ByteArray, val preview: Bitmap, val requestedAt: Long) {
    fun fresh(now: Long = System.currentTimeMillis()) = now - requestedAt in 0L..2500L
}

internal suspend fun StateFlow<PolarLiveImage?>.nextPolarImage(after: Long): PolarLiveImage? =
    withTimeoutOrNull(5000) {
        first { it == null || (it.requestedAt > after && it.fresh()) }
    }

/** 三点极轴与星图居中共用主相机连接，绝不另开一条 USB 会话。 */
internal sealed class PolarDslrSession {
    val live = MutableStateFlow<PolarLiveImage?>(null)
    private val focusLock = AtomicBoolean()
    protected val focusing get() = focusLock.get()
    abstract val model: String
    open val sony get() = false
    open val canon get() = false
    open val fuji get() = false
    open val directRaw get() = false
    open val supportsLive get() = !directRaw
    open val connected get() = Core.polarDslr.value === this
    abstract val reading: Boolean
    protected abstract val cameraBusy: Boolean
    val occupied get() = focusing || cameraBusy
    abstract val viewing: () -> Boolean
    open val toggleView: () -> Unit = {}

    fun ready(liveView: Boolean) = connected && !occupied &&
        (!liveView || (supportsLive && viewing() && live.value?.fresh() == true))

    open fun release() { live.value = null }

    open fun checkFocusReady() {
        check(ready(false)) { "请先结束主相机拍摄、定时或解算任务" }
    }

    // 两次曝光之间也保留机身，不能让极轴解算或定时任务插入一张照片。
    suspend fun <T> withFocus(block: suspend () -> T): T {
        checkFocusReady()
        check(focusLock.compareAndSet(false, true)) { "主相机已在自动调焦" }
        return try {
            check(connected && !cameraBusy) { "主相机已断开或正在拍摄" }
            block()
        } finally {
            focusLock.set(false)
        }
    }

    abstract suspend fun sample(
        resolver: ContentResolver, exposureMs: Int, liveWidth: Int?, focus: Boolean = false, log: (String) -> Unit,
    ): FrameHub.Frame
}

internal class FrelitPolarSession(
    private val camera: FrelitD5100Camera,
    private val busy: () -> Boolean,
    override val viewing: () -> Boolean,
    private val prepareGain: suspend () -> Int,
) : PolarDslrSession() {
    private val active = AtomicReference<AtomicBoolean?>(null)
    override val model = "Nikon D5100 · FReLIT RAW14"
    override val directRaw = true
    override val reading get() = focusing || active.get() != null
    override val cameraBusy get() = active.get() != null || busy()
    override val connected get() = super.connected && camera.usable

    override fun release() {
        active.get()?.set(true)
        super.release()
    }

    override suspend fun sample(
        resolver: ContentResolver, exposureMs: Int, liveWidth: Int?, focus: Boolean, log: (String) -> Unit,
    ): FrameHub.Frame {
        if (liveWidth != null) throw PolarCaptureFailure("FReLIT 请使用 RAW14 拍摄，无法订阅 PTP 取景。")
        val cancel = AtomicBoolean()
        if (!active.compareAndSet(null, cancel)) throw PolarCaptureFailure("D5100 正在读取上一帧。")
        try {
            val gain = withContext(Dispatchers.Main) {
                if (!connected || busy() || focusing != focus) throw PolarCaptureFailure("D5100 已断开或正在拍摄。")
                val gain = prepareGain()
                if (!connected || busy() || viewing() || cancel.get()) throw PolarCaptureFailure("D5100 未就绪，请检查取景与连接。")
                gain
            }
            log("D5100 · 直读 RAW14（${exposureMs / 1000.0}s，增益 $gain）")
            val frame = coroutineScope {
                // SDK 是阻塞调用。取消 await 时先通知相机，再等待它退出，才允许下一次曝光。
                val shot = async(Dispatchers.IO) { camera.captureForSolve(exposureMs, gain, cancel) }
                try {
                    shot.await()
                } finally {
                    if (!shot.isCompleted) cancel.set(true)
                }
            }
            currentCoroutineContext().ensureActive()
            if (!connected || cancel.get()) throw PolarCaptureFailure("D5100 连接已变更，已丢弃本次曝光。")
            if (frame == null) throw PolarCaptureFailure("未收到 D5100 的 RAW14 帧，请检查 USB 连接。")
            log("已收到 RAW14，解析尺寸 ${frame.width} × ${frame.height}")
            return frame
        } catch (e: CancellationException) {
            throw e
        } catch (e: PolarCaptureFailure) {
            throw e
        } catch (e: Exception) {
            throw PolarCaptureFailure("D5100 读取失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            active.compareAndSet(cancel, null)
        }
    }
}

/** 从调整快门到 JPEG 解码，只有一个解算请求能占用相机。读取期间机身本身仍可能空闲。 */
internal class PtpSampleGate(private val busy: () -> Boolean) {
    private val active = AtomicBoolean()
    val reading get() = active.get()
    val cameraBusy get() = busy()
    val occupied get() = reading || cameraBusy

    suspend fun <T> capture(block: suspend () -> T): T {
        if (!active.compareAndSet(false, true)) throw PolarCaptureFailure("相机正在读取上一帧。")
        try {
            if (cameraBusy) throw PolarCaptureFailure("机身正忙，请等拍摄或定时任务结束。")
            return block()
        } finally {
            active.set(false)
        }
    }
}

/** 部分机身写入成功只表示选中了邻近档位。测焦时每张曝光前都要实际读回。 */
internal suspend fun confirmFocusShutter(exposureMs: Int, read: () -> Double?): Double {
    var actual: Double? = null
    repeat(3) { attempt ->
        if (attempt != 0) delay(100)
        currentCoroutineContext().ensureActive()
        val current = read()?.takeIf { it.isFinite() && it > 0 }
        if (current != null && PolarExposure.matchesReadback(exposureMs * 1000f, (current * 1e6).toFloat())) return current
        actual = current
    }
    val status = actual?.let { "机身当前为 ${it}s" } ?: "无法读取机身快门"
    throw PolarCaptureFailure("未触发快门。$status，请在机身切到 M 档并确认 ${exposureMs} ms，或选择其他调焦曝光档位。")
}

/** 取景模式订阅同一条 JPEG 流，拍照模式先结束取景。 */
internal class PtpPolarSession(
    private val ptp: PtpCameraLink,
    busy: () -> Boolean,
    override val viewing: () -> Boolean,
    override val toggleView: () -> Unit,
    private val beforeShot: suspend () -> Unit,
    private val onFocusShutter: (Double) -> Unit,
) : PolarDslrSession() {
    override val model get() = ptp.info?.model?.takeIf { it.isNotBlank() } ?: "PTP"
    override val sony get() = ptp.isSonyCamera
    override val canon get() = ptp.isCanonCamera
    override val fuji get() = ptp.isFujiCamera
    override val supportsLive get() = !ptp.isTetherCamera || ptp.tetherLiveViewSupported
    override val connected get() = super.connected && ptp.isConnected
    private val gate = PtpSampleGate { busy() || ptp.isCaptureActive }
    override val reading get() = focusing || gate.reading
    override val cameraBusy get() = gate.occupied
    private val canShoot get() = connected && !gate.cameraBusy
    private var lastDigest: ByteArray? = null

    override fun checkFocusReady() {
        super.checkFocusReady()
        check(!sony || ptp.sonyDestination != SonyRemote.Destination.CARD) {
            "索尼当前仅存机身，请在主相机存储设置中启用手机回传"
        }
    }

    override suspend fun sample(
        resolver: ContentResolver, exposureMs: Int, liveWidth: Int?, focus: Boolean, log: (String) -> Unit,
    ): FrameHub.Frame = withContext(Dispatchers.IO) {
        if (!connected) throw PolarCaptureFailure("机身已断开，请停止测量后重新连接。")
        if (gate.occupied || focusing != focus) throw PolarCaptureFailure("机身正忙，请等拍摄或定时任务结束。")
        try {
            if (liveWidth != null) {
                if (!supportsLive) throw PolarCaptureFailure("机身不支持 USB 取景，请改用拍照回传。")
                val image = live.nextPolarImage(System.currentTimeMillis())
                    ?: throw PolarCaptureFailure("取景画面未更新，请检查 USB 连接和机身取景状态。")
                if (!ready(true)) throw PolarCaptureFailure("实时取景已停止，请重新开启取景。")
                decodeNew(image.jpeg, image.requestedAt, 0, liveWidth)
            } else gate.capture {
                if (focusing != focus) throw PolarCaptureFailure("机身正忙，请稍后重试。")
                withContext(Dispatchers.Main) { if (canShoot) beforeShot() }
                if (!canShoot || viewing()) throw PolarCaptureFailure("机身未就绪，请确认已退出实时取景且 USB 仍连接。")
                val seconds = exposureMs / 1000.0
                log("$model · 设置快门 ${seconds}s")
                val written = ptp.setShutterSeconds(seconds)
                if (focus) {
                    val confirmed = confirmFocusShutter(exposureMs) {
                        if (!connected) throw PolarCaptureFailure("核对快门时主相机已断开")
                        ptp.currentTimedShutterSeconds()
                    }
                    withContext(Dispatchers.Main) { if (connected) onFocusShutter(confirmed) }
                } else if (!written) {
                    val actual = ptp.currentTimedShutterSeconds()
                    if (!sony) ptp.lastWriteInfo().takeIf { it.isNotBlank() }?.let(log)
                    if (actual == null || !PolarExposure.matchesReadback(exposureMs * 1000f, (actual * 1e6).toFloat())) {
                        val readout = actual?.let { "机身当前为 ${it}s。" }.orEmpty()
                        throw PolarCaptureFailure("未触发快门。无法设置 ${seconds}s，${readout}请在机身切到 M 档并将快门调到 ${seconds}s。")
                    }
                    log("机身快门读回为 ${actual}s，沿用机身设置")
                }
                if (sony && ptp.sonyDestination == SonyRemote.Destination.CARD) {
                    throw PolarCaptureFailure("索尼当前仅存机身，未触发快门。请在「主相机 → 存储」选择包含手机的档位，或在机身开启电脑回传。")
                }
                val task = currentCoroutineContext()
                task.ensureActive()
                if (!connected) throw PolarCaptureFailure("设置快门期间 USB 连接已断开。")
                val previousSony = ptp.sonyLastPhoto
                val baseline = if (ptp.isSonyCamera) null else ptp.captureBaseline()
                task.ensureActive()
                if (!canShoot) throw PolarCaptureFailure("机身连接中断或正在拍摄，本次未触发快门。")
                log("单反拍摄中（${seconds}s）…")
                val started = System.currentTimeMillis()
                val resp = ptp.captureTo(PtpCameraLink.StorageTarget.PHONE,
                    exposureSec = seconds, isCancelled = { !task.isActive || !connected })
                task.ensureActive()
                if (!resp.ok) {
                    val reason = ptp.lastError().takeIf { ptp.isTetherCamera && it.isNotBlank() } ?: ptp.sonyTransferMessage ?: when (resp.code) {
                        PtpCameraLink.RC_DEVICE_BUSY -> "机身正忙，请等拍摄或对焦完成。"
                        PtpCameraLink.RC_LOCAL_IO, PtpCameraLink.RC_SESSION_NOT_OPEN -> "USB 通信中断，请重新连接单反。"
                        else -> if (fuji) "请检查富士 USB 联机拍摄、M 档、单拍、手动对焦和 JPEG 画质。"
                            else "机身拒绝拍摄，请检查 M 档、手动对焦及存储卡。"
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
                        throw PolarCaptureFailure(when {
                            !connected -> "读取照片时 USB 已断开。"
                            canon -> ptp.lastError().ifBlank { "未读到佳能本次拍摄的 JPEG，请检查写卡状态和画质。" }
                            fuji -> ptp.lastError().ifBlank { "未收到富士本次拍摄的 JPEG，请检查 USB 联机模式和 JPEG 画质。" }
                            else -> baseline.lookup.failure()
                        })
                    }
                    got
                }
                task.ensureActive()
                log("已收到 JPEG（${jpeg.size / 1024} KB）")
                decodeNew(jpeg, started, exposureMs, null, focus)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PolarCaptureFailure) {
            throw e
        } catch (e: Exception) {
            throw PolarCaptureFailure("取图失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun decodeNew(jpeg: ByteArray, started: Long, exposureMs: Int, liveWidth: Int?, focus: Boolean = false): FrameHub.Frame {
        val digest = MessageDigest.getInstance("SHA-256").digest(jpeg)
        if (digest.contentEquals(lastDigest)) throw PolarCaptureFailure("收到的是上一帧重复图像，请等机身更新后重试。")
        val frame = (if (focus) decodeFocusJpeg(jpeg, started, exposureMs)
            else decodePolarJpeg(jpeg, started, exposureMs, liveWidth))
            ?: throw PolarCaptureFailure("收到图像但无法解码，请检查 JPEG 是否完整。")
        if (!connected) throw PolarCaptureFailure("机身已断开，本次图像未用于解算。")
        lastDigest = digest
        return frame
    }
}

/** 测焦保留原始像素尺度，仅解码中央区域，避免全幅 JPEG 占满内存。 */
@Suppress("DEPRECATION")
internal fun decodeFocusJpeg(jpeg: ByteArray, started: Long, exposureMs: Int): FrameHub.Frame? {
    val decoder = BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size, false) ?: return null
    try {
        val w = minOf(decoder.width, 768)
        val h = minOf(decoder.height, 768)
        if (minOf(w, h) < 64) return null
        val x = (decoder.width - w) / 2
        val y = (decoder.height - h) / 2
        val bitmap = decoder.decodeRegion(Rect(x, y, x + w, y + h), null) ?: return null
        return bitmap.toLumaFrame(started, exposureMs, 1.0)
    } finally {
        decoder.recycle()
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
    if (bmp !== small) bmp.recycle()
    return small.toLumaFrame(started, exposureMs, (liveWidth ?: originalWidth).toDouble() / w)
}

private fun Bitmap.toLumaFrame(started: Long, exposureMs: Int, scale: Double): FrameHub.Frame {
    val w = width
    val h = height
    val argb = IntArray(w * h)
    try { getPixels(argb, 0, w, 0, 0, w, h) } finally { recycle() }
    val luma = ByteArray(w * h) { i ->
        val px = argb[i]
        val r = (px shr 16) and 0xFF
        val g = (px shr 8) and 0xFF
        val b = px and 0xFF
        ((r * 299 + g * 587 + b * 114) / 1000).toByte()
    }
    return FrameHub.Frame(luma, w, h, started + exposureMs, started,
        pixelScaleFactor = scale)
}
