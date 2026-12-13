package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.util.Log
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
        onFrame: (luma: ByteArray, width: Int, height: Int, lsbScale: Double) -> Unit,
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
            cam.startExposure(false)
            running.set(true)

            val frameBytes = roiW * roiH
            val worker = Thread({
                val directBuf = ByteBuffer.allocateDirect(frameBytes)
                val copyBuf = ByteArray(frameBytes)
                var consecutiveTimeouts = 0
                while (running.get() && camera === cam) {
                    val waitMs = ((currentExposureUs / 1000L) * 2L + 500L).coerceIn(600L, 8000L).toInt()
                    try {
                        directBuf.clear()
                        cam.getImageData(directBuf, waitMs)
                        consecutiveTimeouts = 0
                        directBuf.rewind()
                        directBuf.get(copyBuf, 0, frameBytes)
                        val needBayerMerge = c.isColor && currentBin == 1
                        val conv = AstroFrameConverter.raw8ToLuma(copyBuf, roiW, roiH, isColor = needBayerMerge)
                        if (conv.width > 0 && conv.height > 0) {
                            onFrame(conv.luma, conv.width, conv.height, conv.lsbScale)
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
                            if (running.get()) {
                                onError("Player One 采图错误：${e.message ?: err?.name ?: "未知"}")
                            }
                            break
                        }
                    } catch (t: Throwable) {
                        if (running.get()) onError("Player One 取帧异常：${t.message}")
                        break
                    }
                }
            }, "PlayerOneGuideCapture").apply {
                isDaemon = true
                start()
            }
            captureThread = worker
            true
        } catch (t: Throwable) {
            onError("Player One 启动失败：${t.message}")
            false
        }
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
