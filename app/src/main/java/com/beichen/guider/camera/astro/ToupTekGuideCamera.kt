package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.SystemClock
import android.util.Log
import com.beichen.guider.camera.PulseCapture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ToupTek（图谱及 RisingCam / Altair / Ogma / 欧尼等贴牌生态）导星相机驱动。
 * 通过 Android USB fd 直通官方 libtoupcam.so，自动输出无填充 8-bit 灰度帧直推 FrameHub。
 */
class ToupTekGuideCamera : AstroGuideCamera {

    companion object {
        private const val TAG = "ToupTekGuideCam"
    }

    override val vendor: AstroVendor = AstroVendor.TOUPTEK

    @Volatile
    private var handle: Long = 0L

    @Volatile
    private var caps: AstroCameraCapabilities? = null

    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null

    @Volatile
    private var currentExposureUs: Long = 1_000_000L

    private var frameBufCap: Int = 640 * 480

    /** 首次启动/硬停采后重启共用的回调与代次（见 [launchWorker]） */
    private var frameSink: ((ByteArray, Int, Int, Double) -> Unit)? = null
    private var errorSink: ((String) -> Unit)? = null

    @Volatile
    private var captureGen: Int = 0

    override val isOpen: Boolean get() = handle != 0L
    override val capabilities: AstroCameraCapabilities? get() = caps

    override fun open(
        appCtx: Context,
        device: UsbDevice,
        connection: UsbDeviceConnection?,
    ): Result<AstroCameraCapabilities> {
        close()
        if (!ToupcamGuideJni.isAvailable()) {
            return Result.failure(UnsupportedOperationException("ToupTek SDK 仅支持 64 位 (arm64-v8a) 设备"))
        }
        val fd = connection?.fileDescriptor ?: -1
        if (fd < 0) {
            return Result.failure(IllegalStateException("无法获取 ToupTek USB 文件描述符（请检查 USB 授权）"))
        }
        val h = ToupcamGuideJni.nativeOpen(fd, device.vendorId, device.productId)
        if (h == 0L) {
            return Result.failure(IllegalStateException("Toupcam_Open 失败（VID 0x%04X PID 0x%04X）".format(device.vendorId, device.productId)))
        }
        handle = h

        val rawName = runCatching { ToupcamGuideJni.nativeGetModelName(h) }.getOrNull().orEmpty()
        val prodName = runCatching { device.productName }.getOrNull().orEmpty()
        val modelName = rawName.ifBlank { prodName.ifBlank { "ToupTek Camera" } }
        val q = ToupcamGuideJni.nativeQueryCaps(h)
        val w = q.getOrElse(0) { 1280 }.coerceAtLeast(16)
        val ht = q.getOrElse(1) { 960 }.coerceAtLeast(16)
        val isColor = q.getOrElse(2) { 0 } != 0
        val pxNm = q.getOrElse(3) { 0 }
        val pxUm = if (pxNm > 100) pxNm / 1000.0 else (AstroVendorRegistry.guessPixelSizeUm(modelName) ?: 3.75)
        val minExp = q.getOrElse(4) { 1000 }.toLong().coerceAtLeast(100L)
        val maxExp = q.getOrElse(5) { 5_000_000 }.toLong().coerceAtLeast(minExp)
        val minGain = q.getOrElse(6) { 100 }.coerceAtLeast(0)
        val maxGain = q.getOrElse(7) { 1000 }.coerceAtLeast(minGain)

        val c = AstroCameraCapabilities(
            vendor = AstroVendor.TOUPTEK,
            modelName = modelName,
            sensorWidth = w,
            sensorHeight = ht,
            pixelSizeUm = pxUm,
            isColor = isColor,
            minExposureUs = minExp,
            maxExposureUs = maxExp,
            minGain = minGain,
            maxGain = maxGain,
            supportedBins = listOf(1, 2),
        )
        caps = c
        Log.i(TAG, "Opened $modelName ${w}x${ht} px=${pxUm}um color=$isColor exp=[$minExp..$maxExp]us gain=[$minGain..$maxGain]")
        return Result.success(c)
    }

    override fun startCapture(
        exposureUs: Long,
        gain: Int,
        bin: Int,
        onFrame: (luma: ByteArray, width: Int, height: Int, lsbScale: Double) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        val h = handle
        val c = caps
        if (h == 0L || c == null) return false
        stopCaptureThread()

        val chosenBin = AstroFrameConverter.chooseGuideBin(c.sensorWidth, c.sensorHeight, bin, c.supportedBins)
        ToupcamGuideJni.nativeSetBinning(h, chosenBin)
        val clampedExp = c.clampExposureUs(exposureUs)
        currentExposureUs = clampedExp
        ToupcamGuideJni.nativeSetExposureUs(h, clampedExp)
        ToupcamGuideJni.nativeSetGain(h, c.clampGain(gain))

        if (!ToupcamGuideJni.nativeStartPull(h)) {
            onError("ToupTek 启动拉流失败")
            return false
        }

        frameBufCap = (c.sensorWidth * c.sensorHeight).coerceAtLeast(640 * 480)
        frameSink = onFrame
        errorSink = onError
        running.set(true)
        launchWorker(++captureGen, freshAtMs = 0L)
        return true
    }

    /**
     * 按当前 ROI/曝光起一条采集线程（首次启动与硬停采后重启共用）。
     * [freshAtMs] > 0 时，早于该时刻取回的帧一律当作「重启前就已经在曝光/缓冲」的旧帧丢弃。
     */
    private fun launchWorker(gen: Int, freshAtMs: Long) {
        val h = handle
        val onFrame = frameSink ?: return
        val onError = errorSink ?: return
        if (h == 0L) return
        val bufCap = frameBufCap
        fun active(): Boolean = running.get() && captureGen == gen && handle == h
        val worker = Thread({
            val rawBuf = ByteArray(bufCap)
            val dims = IntArray(2)
            var consecutiveTimeouts = 0
            while (active()) {
                val waitMs = ((currentExposureUs / 1000L) + 800L).coerceIn(500L, 4000L).toInt()
                val n = try {
                    ToupcamGuideJni.nativeWaitGrey8(h, waitMs, rawBuf, dims)
                } catch (t: Throwable) {
                    if (active()) onError("ToupTek 取帧异常：${t.message}")
                    break
                }
                if (!active()) break
                if (n > 0 && dims[0] > 0 && dims[1] > 0) {
                    consecutiveTimeouts = 0
                    val arriveMs = SystemClock.elapsedRealtime()
                    if (arriveMs < freshAtMs) continue  // 重启前就已曝光/缓冲的旧帧
                    // libtoupcam 已输出 8-bit 灰度帧（彩机自动去拜耳），仅对超大分辨率做 2x2 降采样
                    val conv = AstroFrameConverter.raw8ToLuma(rawBuf, dims[0], dims[1], isColor = false)
                    if (active() && conv.width > 0 && conv.height > 0) {
                        onFrame(conv.luma, conv.width, conv.height, conv.lsbScale)
                    }
                } else if (n == 0) {
                    consecutiveTimeouts++
                    if (consecutiveTimeouts >= 8) {
                        onError("ToupTek 长时间未出帧，请检查 OTG 供电")
                        consecutiveTimeouts = 0
                    }
                } else {
                    if (active()) {
                        onError("ToupTek 帧读取错误 ($n)")
                    }
                    break
                }
            }
        }, "ToupTekGuideCapture").apply {
            isDaemon = true
            start()
        }
        captureThread = worker
    }

    /**
     * 硬停采：Toupcam_Stop + 采集线程代次失效（旧线程返回后只会退出，不再回调 onFrame）。
     */
    @Synchronized
    override fun stopCaptureHard(): Boolean {
        val h = handle
        if (h == 0L || frameSink == null || errorSink == null || !running.get()) return false
        captureGen++
        running.set(false)
        runCatching { ToupcamGuideJni.nativeStop(h) }
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) runCatching { t.join(800) }
        return true
    }

    /** 重启采集（硬停采成功后）：Toupcam_StartPullModeWithCallback + 新采集线程，重启窗口内的旧帧丢弃 */
    @Synchronized
    override fun startCaptureAfterPulse(): Boolean {
        val h = handle
        if (h == 0L || frameSink == null || errorSink == null || running.get()) return false
        if (!ToupcamGuideJni.nativeStartPull(h)) {
            errorSink?.invoke("ToupTek 重启拉流失败，请检查 USB 线/供电")
            return false
        }
        val freshAt = SystemClock.elapsedRealtime() + PulseCapture.staleWindowMs(currentExposureUs)
        running.set(true)
        launchWorker(++captureGen, freshAtMs = freshAt)
        return true
    }

    override fun updateExposureUs(exposureUs: Long): Boolean {
        val h = handle
        val c = caps ?: return false
        if (h == 0L) return false
        val clamped = c.clampExposureUs(exposureUs)
        currentExposureUs = clamped
        return ToupcamGuideJni.nativeSetExposureUs(h, clamped)
    }

    override fun updateGain(gain: Int): Boolean {
        val h = handle
        val c = caps ?: return false
        if (h == 0L) return false
        return ToupcamGuideJni.nativeSetGain(h, c.clampGain(gain))
    }

    override fun updateBin(bin: Int): Boolean {
        val h = handle
        if (h == 0L) return false
        return ToupcamGuideJni.nativeSetBinning(h, bin)
    }

    private fun stopCaptureThread() {
        captureGen++
        running.set(false)
        val h = handle
        if (h != 0L) {
            runCatching { ToupcamGuideJni.nativeStop(h) }
        }
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(1200) }
        }
    }

    override fun close() {
        stopCaptureThread()
        frameSink = null
        errorSink = null
        val h = handle
        handle = 0L
        caps = null
        if (h != 0L) {
            runCatching { ToupcamGuideJni.nativeClose(h) }
        }
    }
}
