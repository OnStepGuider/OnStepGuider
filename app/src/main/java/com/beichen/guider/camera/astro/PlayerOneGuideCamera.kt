package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.SystemClock
import android.util.Log
import com.beichen.guider.camera.PulseCapture
import com.playeroneastronomy.camera.ConfigValue
import com.playeroneastronomy.camera.PlayerOneCamera
import com.playeroneastronomy.camera.PlayerOneCameraSdk
import com.playeroneastronomy.camera.PlayerOneUsbManager
import com.playeroneastronomy.camera.PoaConfig
import com.playeroneastronomy.camera.PoaError
import com.playeroneastronomy.camera.PoaException
import com.playeroneastronomy.camera.PoaImageFormat
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Player One 玩家一号（Ceres-M / Mars-M / Sedna-M / Xena-M / Uranus-C 等）导星相机驱动。
 * 基于官方 playerone-camera-sdk-release.aar（内置独立 SONAME libusb-1.0-po.so）。
 */
class PlayerOneGuideCamera : AstroGuideCamera {

    companion object {
        private const val TAG = "PlayerOneGuideCam"
    }

    override val vendor: AstroVendor = AstroVendor.PLAYER_ONE

    @Volatile
    private var usbManager: PlayerOneUsbManager? = null

    @Volatile
    private var camera: PlayerOneCamera? = null

    @Volatile
    private var caps: AstroCameraCapabilities? = null

    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null

    @Volatile
    private var currentExposureUs: Long = 1_000_000L

    @Volatile
    private var currentBin: Int = 1

    @Volatile
    private var activeRoiW: Int = 0

    @Volatile
    private var activeRoiH: Int = 0

    /** 首次启动/硬停采后重启共用的回调与代次（见 [launchWorker]） */
    private var frameSink: ((ByteArray, Int, Int, Double, ShortArray?, Int) -> Unit)? = null
    private var errorSink: ((String) -> Unit)? = null

    @Volatile
    private var captureGen: Int = 0

    override val isOpen: Boolean get() = camera != null
    override val capabilities: AstroCameraCapabilities? get() = caps

    override fun open(
        appCtx: Context,
        device: UsbDevice,
        connection: UsbDeviceConnection?,
    ): Result<AstroCameraCapabilities> {
        close()
        return try {
            val mgr = PlayerOneUsbManager(appCtx.applicationContext)
            usbManager = mgr
            // 刷新并向 SDK 原生层绑定已获系统授权的 0xA0A0 设备
            val usbList = mgr.refreshDevices()
            if (usbList.isEmpty()) {
                close()
                return Result.failure(IllegalStateException("Player One SDK 未发现 USB 相机（请确认已允许 USB 授权）"))
            }
            val sdkCameras = PlayerOneCameraSdk.getCameras()
            if (sdkCameras.isEmpty()) {
                close()
                return Result.failure(IllegalStateException("Player One 相机尚未完成 USB 授权绑定"))
            }

            // 优先按设备路径或 PID 精确匹配
            val picked = sdkCameras.firstOrNull { cam ->
                val p = runCatching { cam.properties }.getOrNull()
                p != null && (p.localPath == device.deviceName || p.productId == device.productId)
            } ?: sdkCameras.first()

            picked.open()
            picked.initialize()
            camera = picked

            val p = picked.properties
            val expAttr = runCatching { picked.getConfigAttributes(PoaConfig.EXPOSURE_MICROSECONDS) }.getOrNull()
            val gainAttr = runCatching { picked.getConfigAttributes(PoaConfig.GAIN) }.getOrNull()

            val name = p.cameraModelName?.trim().takeUnless { it.isNullOrBlank() } ?: "Player One Camera"
            val px = if (p.pixelSizeMicrometers > 0.1) {
                p.pixelSizeMicrometers
            } else {
                AstroVendorRegistry.guessPixelSizeUm(name) ?: 3.75
            }
            val bins = (p.bins ?: listOf(1, 2)).filter { it in 1..4 }.ifEmpty { listOf(1, 2) }

            val c = AstroCameraCapabilities(
                vendor = AstroVendor.PLAYER_ONE,
                modelName = name,
                sensorWidth = p.maxWidth.coerceAtLeast(16),
                sensorHeight = p.maxHeight.coerceAtLeast(16),
                pixelSizeUm = px,
                isColor = p.isColorCamera,
                minExposureUs = (expAttr?.minimum?.asInteger() ?: 32L).coerceAtLeast(32L),
                maxExposureUs = (expAttr?.maximum?.asInteger() ?: 30_000_000L).coerceAtLeast(1_000_000L),
                minGain = (gainAttr?.minimum?.asInteger() ?: 0L).toInt().coerceAtLeast(0),
                maxGain = (gainAttr?.maximum?.asInteger() ?: 500L).toInt().coerceAtLeast(100),
                supportedBins = bins,
            )
            caps = c
            Log.i(TAG, "Opened $name ${c.sensorWidth}x${c.sensorHeight} px=${c.pixelSizeUm}um color=${c.isColor} bins=$bins")
            Result.success(c)
        } catch (t: Throwable) {
            close()
            Result.failure(t)
        }
    }

    override fun startCapture(
        exposureUs: Long,
        gain: Int,
        bin: Int,
        onFrame: (luma: ByteArray, width: Int, height: Int, lsbScale: Double, wide: ShortArray?, wideBits: Int) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        val cam = camera
        val c = caps
        if (cam == null || c == null) return false
        stopCaptureThread()

        return try {
            val chosenBin = AstroFrameConverter.chooseGuideBin(c.sensorWidth, c.sensorHeight, bin, c.supportedBins)
            currentBin = chosenBin
            val (roiW, roiH) = AstroFrameConverter.alignRoiDimensions(c.sensorWidth, c.sensorHeight, chosenBin)

            val fmts = runCatching { cam.properties.imageFormats }.getOrNull().orEmpty()
            val chosenFmt = when {
                !c.isColor && PoaImageFormat.MONO8 in fmts -> PoaImageFormat.MONO8
                PoaImageFormat.RAW8 in fmts -> PoaImageFormat.RAW8
                PoaImageFormat.MONO8 in fmts -> PoaImageFormat.MONO8
                else -> PoaImageFormat.RAW8
            }

            cam.setImageBin(chosenBin)
            cam.setImageFormat(chosenFmt)
            cam.setImageStartPosition(0, 0)
            cam.setImageSize(roiW, roiH)

            val clampedExp = c.clampExposureUs(exposureUs)
            val clampedGain = c.clampGain(gain)
            currentExposureUs = clampedExp

            cam.setConfig(PoaConfig.EXPOSURE_MICROSECONDS, ConfigValue.ofInteger(clampedExp), false)
            cam.setConfig(PoaConfig.GAIN, ConfigValue.ofInteger(clampedGain.toLong()), false)
            runCatching { cam.setConfig(PoaConfig.USB_BANDWIDTH_LIMIT, ConfigValue.ofInteger(40L), false) }
            if (c.isColor && chosenBin >= 2) {
                runCatching { cam.setConfig(PoaConfig.MONO_BIN, ConfigValue.ofBoolean(true), false) }
            }

            // false = 连续视频模式，低延迟持续出图
            activeRoiW = roiW
            activeRoiH = roiH
            frameSink = onFrame
            errorSink = onError
            cam.startExposure(false)
            running.set(true)
            launchWorker(++captureGen, freshAtMs = 0L)
            true
        } catch (t: Throwable) {
            onError("Player One 启动失败：${t.message}")
            false
        }
    }

    /**
     * 按当前 ROI/曝光起一条采集线程（首次启动与硬停采后重启共用）。
     * [freshAtMs] > 0 时，早于该时刻取回的帧一律当作「重启前就已经在曝光/缓冲」的旧帧丢弃。
     */
    private fun launchWorker(gen: Int, freshAtMs: Long) {
        val cam = camera ?: return
        val c = caps ?: return
        val onFrame = frameSink ?: return
        val onError = errorSink ?: return
        val frameBytes = activeRoiW * activeRoiH
        val needBayerMerge = c.isColor && currentBin == 1
        fun active(): Boolean = running.get() && captureGen == gen && camera === cam
        val worker = Thread({
            val directBuf = ByteBuffer.allocateDirect(frameBytes)
            val copyBuf = ByteArray(frameBytes)
            var consecutiveTimeouts = 0
            while (active()) {
                val waitMs = ((currentExposureUs / 1000L) * 2L + 500L).coerceIn(600L, 8000L).toInt()
                try {
                    directBuf.clear()
                    cam.getImageData(directBuf, waitMs)
                    // 停采后从 getImageData 返回的残留帧直接丢，不能拿旧曝光去算脉冲后的位移
                    if (!active()) break
                    val arriveMs = SystemClock.elapsedRealtime()
                    consecutiveTimeouts = 0
                    directBuf.rewind()
                    directBuf.get(copyBuf, 0, frameBytes)
                    if (arriveMs < freshAtMs) continue  // 重启前就已曝光/缓冲的旧帧
                    val conv = AstroFrameConverter.raw8ToLuma(copyBuf, activeRoiW, activeRoiH, isColor = needBayerMerge)
                    if (active() && conv.width > 0 && conv.height > 0) {
                        onFrame(conv.luma, conv.width, conv.height, conv.lsbScale, null, 0)
                    }
                } catch (e: PoaException) {
                    val err = runCatching { e.error }.getOrNull()
                    if (err == PoaError.TIMEOUT) {
                        consecutiveTimeouts++
                        if (consecutiveTimeouts >= 6) {
                            onError("Player One 取帧连续超时，请检查 OTG 供电")
                            consecutiveTimeouts = 0
                        }
                    } else {
                        if (active()) {
                            onError("Player One 采图错误：${e.message ?: err?.name ?: "未知"}")
                        }
                        break
                    }
                } catch (t: Throwable) {
                    if (active()) onError("Player One 取帧异常：${t.message}")
                    break
                }
            }
        }, "PlayerOneGuideCapture").apply {
            isDaemon = true
            start()
        }
        captureThread = worker
    }

    /**
     * 硬停采：stopExposure + 采集线程代次失效（旧线程返回后只会退出，不再回调 onFrame）。
     * SDK 抛异常时立刻把采集拉回来，返回 false 让上层用软闸门兜底。
     */
    @Synchronized
    override fun stopCaptureHard(): Boolean {
        val cam = camera ?: return false
        if (frameSink == null || errorSink == null || !running.get()) return false
        captureGen++
        running.set(false)
        val stopRc = runCatching { cam.stopExposure() }
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) runCatching { t.join(800) }
        if (stopRc.isFailure) {
            Log.w(TAG, "stopExposure 失败（${stopRc.exceptionOrNull()?.message}），退回连续采集")
            running.set(true)
            launchWorker(++captureGen, freshAtMs = 0L)
            return false
        }
        return true
    }

    /** 重启采集（硬停采成功后）：startExposure + 新采集线程，重启窗口内的旧帧丢弃 */
    @Synchronized
    override fun startCaptureAfterPulse(): Boolean {
        val cam = camera ?: return false
        if (frameSink == null || errorSink == null || running.get()) return false
        val rc = runCatching { cam.startExposure(false) }
        if (rc.isFailure) {
            errorSink?.invoke("Player One 重启采集失败：${rc.exceptionOrNull()?.message ?: "异常"}")
            return false
        }
        val freshAt = SystemClock.elapsedRealtime() + PulseCapture.staleWindowMs(currentExposureUs)
        running.set(true)
        launchWorker(++captureGen, freshAtMs = freshAt)
        return true
    }

    override fun updateExposureUs(exposureUs: Long): Boolean {
        val cam = camera ?: return false
        val c = caps ?: return false
        val clamped = c.clampExposureUs(exposureUs)
        currentExposureUs = clamped
        return runCatching {
            cam.setConfig(PoaConfig.EXPOSURE_MICROSECONDS, ConfigValue.ofInteger(clamped), false)
            true
        }.getOrDefault(false)
    }

    override fun updateGain(gain: Int): Boolean {
        val cam = camera ?: return false
        val c = caps ?: return false
        val clamped = c.clampGain(gain)
        return runCatching {
            cam.setConfig(PoaConfig.GAIN, ConfigValue.ofInteger(clamped.toLong()), false)
            true
        }.getOrDefault(false)
    }

    override fun updateBin(bin: Int): Boolean {
        currentBin = bin.coerceIn(1, 2)
        return true
    }

    private fun stopCaptureThread() {
        captureGen++
        running.set(false)
        val cam = camera
        if (cam != null) {
            runCatching { cam.stopExposure() }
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
        val cam = camera
        camera = null
        caps = null
        if (cam != null) {
            runCatching { cam.close() }
        }
        val mgr = usbManager
        usbManager = null
        if (mgr != null) {
            runCatching { mgr.close() }
        }
    }
}
