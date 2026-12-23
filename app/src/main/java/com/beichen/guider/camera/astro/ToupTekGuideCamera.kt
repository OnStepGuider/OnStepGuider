package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * ToupTek（图谱及 RisingCam / Altair / Ogma / 欧尼等贴牌生态）导星相机驱动。
 * 通过 Android USB fd 直通官方 libtoupcam.so，自动输出无填充 8-bit 灰度帧直推 FrameHub。
 */
class ToupTekGuideCamera(private val onNotice: (String) -> Unit = {}) : AstroGuideCamera {

    companion object {
        private const val TAG = "ToupTekGuideCam"
    }

    override val vendor: AstroVendor = AstroVendor.TOUPTEK

    @Volatile
    private var handle: Long = 0L

    @Volatile
    private var caps: AstroCameraCapabilities? = null

    // 取帧、恢复和关机串行化。即使关闭时正在 WaitImage，也不会释放仍在使用的句柄。
    private val sdk = ReentrantLock(true)
    @Volatile private var captureThread: Thread? = null
    @Volatile private var failed = false
    @Volatile private var stream: ToupTekStream? = null
    val recovering get() = stream?.recovering == true

    @Volatile
    private var currentExposureUs: Long = 1_000_000L

    val exposureMs get() = (currentExposureUs + 999L) / 1000L
    override val isOpen: Boolean get() = handle != 0L && !failed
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
        failed = false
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
        if (captureThread != null) return false

        val chosenBin = AstroFrameConverter.chooseGuideBin(c.sensorWidth, c.sensorHeight, bin, c.supportedBins)
        ToupcamGuideJni.nativeSetBinning(h, chosenBin)
        val clampedExp = c.clampExposureUs(exposureUs)
        if (!ToupcamGuideJni.nativeSetExposureUs(h, clampedExp)) {
            failed = true
            onError("ToupTek 设置曝光失败")
            return false
        }
        currentExposureUs = clampedExp
        ToupcamGuideJni.nativeSetGain(h, c.clampGain(gain))

        if (!ToupcamGuideJni.nativeStartPull(h)) {
            failed = true
            onError("ToupTek 启动拉流失败")
            return false
        }

        val session = ToupTekStream(SystemClock::elapsedRealtime)
        stream = session
        val worker = Thread({
            val pixels = ByteArray((c.sensorWidth * c.sensorHeight).coerceAtLeast(640 * 480))
            val dims = IntArray(2)
            fun active() = captureThread === Thread.currentThread() && handle == h
            val failure = try {
                session.run(
                    active = ::active,
                    exposureMs = { exposureMs },
                    pull = {
                        sdk.withLock {
                            if (active()) ToupcamGuideJni.nativeWaitGrey8(h, ToupTekStream.POLL_MS, pixels, dims)
                            else 0
                        }
                    },
                    restart = {
                        sdk.withLock {
                            if (!active()) return@withLock false
                            ToupcamGuideJni.nativeStop(h)
                            active() && ToupcamGuideJni.nativeStartPull(h)
                        }
                    },
                    publish = {
                        val frame = AstroFrameConverter.raw8ToLuma(pixels, dims[0], dims[1], isColor = false)
                        if (active()) onFrame(frame.luma, frame.width, frame.height, frame.lsbScale)
                    },
                    notice = { if (active()) onNotice(it) },
                )
            } catch (e: Exception) {
                "ToupTek 取帧异常：${e.message}"
            }
            if (failure != null && active()) {
                failed = true
                onError(failure)
            }
        }, "ToupTekGuideCapture")
        worker.isDaemon = true
        captureThread = worker
        worker.start()
        return true
    }

    override fun updateExposureUs(exposureUs: Long): Boolean = sdk.withLock {
        val clamped = caps?.clampExposureUs(exposureUs) ?: return false
        if (!isOpen || !ToupcamGuideJni.nativeSetExposureUs(handle, clamped)) return false
        currentExposureUs = clamped
        true
    }

    override fun updateGain(gain: Int): Boolean = sdk.withLock {
        val clamped = caps?.clampGain(gain) ?: return false
        isOpen && ToupcamGuideJni.nativeSetGain(handle, clamped)
    }

    override fun updateBin(bin: Int): Boolean = sdk.withLock {
        isOpen && ToupcamGuideJni.nativeSetBinning(handle, bin)
    }

    override fun close() {
        captureThread = null
        stream = null
        sdk.withLock {
            val h = handle
            handle = 0L
            caps = null
            if (h != 0L) ToupcamGuideJni.nativeClose(h)
        }
    }
}
