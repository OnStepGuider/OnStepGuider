package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.util.Log
import com.zwo.ASICameraProperty
import com.zwo.ASIConstants
import com.zwo.ASIControlCap
import com.zwo.ASIImageBuffer
import com.zwo.ASIUSBManager
import com.zwo.ZwoCamera
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ZWO 振旺（ASI120MM / ASI220MM / ASI290MM / ASI174MM / ASI178 / ASI585 等）导星相机驱动。
 * 基于官方 zwocamera.jar + libASICamera2.so + 定制 libusb-1.0.so（arm64-v8a）。
 */
class ZwoGuideCamera : AstroGuideCamera {

    companion object {
        private const val TAG = "ZwoGuideCam"

        @Volatile
        private var sdkLoaded: Boolean? = null

        fun isSdkAvailable(): Boolean {
            sdkLoaded?.let { return it }
            val ok = try {
                // ZwoCamera 静态块会加载 libzwo_camera.so -> libASICamera2.so -> libusb-1.0.so
                Class.forName("com.zwo.ZwoCamera")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "ZWO SDK unavailable on this ABI: ${t.message}")
                false
            }
            sdkLoaded = ok
            return ok
        }
    }

    override val vendor: AstroVendor = AstroVendor.ZWO

    @Volatile
    private var camera: ZwoCamera? = null

    @Volatile
    private var caps: AstroCameraCapabilities? = null

    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null

    @Volatile
    private var currentExposureUs: Long = 1_000_000L

    @Volatile
    private var currentGain: Int = 100

    @Volatile
    private var activeRoiW: Int = 0

    @Volatile
    private var activeRoiH: Int = 0

    @Volatile
    private var activeBin: Int = 1

    @Volatile
    private var activeImgType: Int = ASIConstants.ASI_IMG_TYPE.ASI_IMG_RAW8

    override val isOpen: Boolean get() = camera != null
    override val capabilities: AstroCameraCapabilities? get() = caps

    override fun open(
        appCtx: Context,
        device: UsbDevice,
        connection: UsbDeviceConnection?,
    ): Result<AstroCameraCapabilities> {
        close()
        if (!isSdkAvailable()) {
            return Result.failure(UnsupportedOperationException("ZWO ASI SDK 仅支持 64 位 (arm64-v8a) 设备"))
        }
        return try {
            // 官方 SDK 要求在 getNumOfConnectedCameras 之前注入 ApplicationContext，
            // libASICamera2.so 会反向回调 ASIUSBManager.getUsbFD 获取已授权设备 fd。
            ASIUSBManager.initContext(appCtx.applicationContext)
            val count = ZwoCamera.getNumOfConnectedCameras()
            if (count <= 0) {
                return Result.failure(IllegalStateException("ZWO SDK 未枚举到已授权的 ASI 相机（请确认已允许 USB 权限）"))
            }

            // 优先按名称匹配当前插上的 UsbDevice，否则选第 0 台
            val targetProd = runCatching { device.productName }.getOrNull().orEmpty().lowercase()
            var pickedProp: ASICameraProperty? = null
            for (idx in 0 until count) {
                val ret = ZwoCamera.getCameraProperty(idx)
                val prop = ret?.obj as? ASICameraProperty ?: continue
                if (pickedProp == null) pickedProp = prop
                if (targetProd.isNotBlank() && prop.name?.lowercase()?.contains(targetProd) == true) {
                    pickedProp = prop
                    break
                }
            }
            val prop = pickedProp
                ?: return Result.failure(IllegalStateException("无法读取 ZWO ASI 相机属性"))

            val cam = ZwoCamera(prop.cameraID)
            val openRc = cam.openCamera()
            if (openRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
                return Result.failure(
                    IllegalStateException("ZWO openCamera 失败：${ASIConstants.ASI_ERROR_CODE.getErrorString(openRc.intVal)}")
                )
            }
            val initRc = cam.initCamera()
            if (initRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
                runCatching { cam.closeCamera() }
                return Result.failure(
                    IllegalStateException("ZWO initCamera 失败：${ASIConstants.ASI_ERROR_CODE.getErrorString(initRc.intVal)}")
                )
            }
            camera = cam

            val expCap = runCatching {
                cam.getControlCaps(ASIConstants.ASI_CONTROL_TYPE.ASI_EXPOSURE)?.obj as? ASIControlCap
            }.getOrNull()
            val gainCap = runCatching {
                cam.getControlCaps(ASIConstants.ASI_CONTROL_TYPE.ASI_GAIN)?.obj as? ASIControlCap
            }.getOrNull()

            val bins = (prop.supportBins ?: intArrayOf(1, 2))
                .filter { it in 1..4 }
                .ifEmpty { listOf(1, 2) }
            val name = prop.name?.trim().takeUnless { it.isNullOrBlank() } ?: "ZWO ASI Camera"
            val px = if (prop.pixelSize > 0.1) prop.pixelSize else (AstroVendorRegistry.guessPixelSizeUm(name) ?: 3.75)

            val c = AstroCameraCapabilities(
                vendor = AstroVendor.ZWO,
                modelName = name,
                sensorWidth = prop.maxWidth.toInt().coerceAtLeast(16),
                sensorHeight = prop.maxHeight.toInt().coerceAtLeast(16),
                pixelSizeUm = px,
                isColor = prop.isColorCam != 0,
                minExposureUs = (expCap?.minValue ?: 32L).coerceAtLeast(32L),
                maxExposureUs = (expCap?.maxValue ?: 30_000_000L).coerceAtLeast(1_000_000L),
                minGain = (gainCap?.minValue ?: 0L).toInt().coerceAtLeast(0),
                maxGain = (gainCap?.maxValue ?: 500L).toInt().coerceAtLeast(100),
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

        val chosenBin = AstroFrameConverter.chooseGuideBin(c.sensorWidth, c.sensorHeight, bin, c.supportedBins)
        val (roiW, roiH) = AstroFrameConverter.alignRoiDimensions(c.sensorWidth, c.sensorHeight, chosenBin)
        val imgType = ASIConstants.ASI_IMG_TYPE.ASI_IMG_RAW8

        activeBin = chosenBin
        activeRoiW = roiW
        activeRoiH = roiH
        activeImgType = imgType

        val roiRc = cam.setRoiFormat(roiW, roiH, chosenBin, imgType)
        if (roiRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
            onError("ZWO 设置 ROI(${roiW}x${roiH} bin$chosenBin) 失败：${ASIConstants.ASI_ERROR_CODE.getErrorString(roiRc.intVal)}")
            return false
        }

        val clampedExp = c.clampExposureUs(exposureUs)
        val clampedGain = c.clampGain(gain)
        currentExposureUs = clampedExp
        currentGain = clampedGain

        cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_EXPOSURE, clampedExp, 0)
        cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_GAIN, clampedGain.toLong(), 0)
        // 降低 USB 带宽占用，提升手机 OTG 长时间导星稳定性
        runCatching {
            cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_BANDWIDTHOVERLOAD, 40L, 0)
        }
        if (c.isColor && chosenBin >= 2) {
            runCatching { cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_MONO_BIN, 1L, 0) }
        }

        val startRc = cam.startVideoCapture()
        if (startRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
            onError("ZWO 启动采图失败：${ASIConstants.ASI_ERROR_CODE.getErrorString(startRc.intVal)}")
            return false
        }

        running.set(true)
        val frameBytes = roiW * roiH
        val worker = Thread({
            val nativeBuf = ASIImageBuffer.allocate(frameBytes)
            val copyBuf = ByteArray(frameBytes)
            var consecutiveTimeouts = 0
            while (running.get() && camera === cam) {
                val waitMs = ((currentExposureUs / 1000L) * 2L + 500L).coerceIn(600L, 8000L).toInt()
                val rc = try {
                    cam.getVideoData(nativeBuf, frameBytes, waitMs)
                } catch (t: Throwable) {
                    if (running.get()) onError("ZWO 取帧异常：${t.message}")
                    break
                }
                when (rc.intVal) {
                    ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS -> {
                        consecutiveTimeouts = 0
                        val bb = nativeBuf.getmByteBuffer()
                        bb.rewind()
                        bb.get(copyBuf, 0, frameBytes)
                        // 若彩色相机已走 MONO_BIN 硬件合并则无需再降采样，否则 2x2 消拜耳纹
                        val needBayerMerge = c.isColor && activeBin == 1
                        val conv = AstroFrameConverter.raw8ToLuma(copyBuf, roiW, roiH, isColor = needBayerMerge)
                        if (conv.width > 0 && conv.height > 0) {
                            onFrame(conv.luma, conv.width, conv.height, conv.lsbScale)
                        }
                    }
                    ASIConstants.ASI_ERROR_CODE.ASI_ERROR_TIMEOUT -> {
                        consecutiveTimeouts++
                        if (consecutiveTimeouts >= 6) {
                            onError("ZWO 取帧连续超时，请检查 OTG 线缆与供电")
                            consecutiveTimeouts = 0
                        }
                    }
                    ASIConstants.ASI_ERROR_CODE.ASI_ERROR_CAMERA_REMOVED,
                    ASIConstants.ASI_ERROR_CODE.ASI_ERROR_CAMERA_CLOSED -> {
                        if (running.get()) onError("ZWO 相机已断开")
                        break
                    }
                    else -> {
                        if (running.get()) {
                            onError("ZWO 采图错误：${ASIConstants.ASI_ERROR_CODE.getErrorString(rc.intVal)}")
                        }
                        runCatching { Thread.sleep(150) }
                    }
                }
            }
        }, "ZwoGuideCapture").apply {
            isDaemon = true
            start()
        }
        captureThread = worker
        return true
    }

    override fun updateExposureUs(exposureUs: Long): Boolean {
        val cam = camera ?: return false
        val c = caps ?: return false
        val clamped = c.clampExposureUs(exposureUs)
        currentExposureUs = clamped
        val rc = cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_EXPOSURE, clamped, 0)
        return rc == ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS
    }

    override fun updateGain(gain: Int): Boolean {
        val cam = camera ?: return false
        val c = caps ?: return false
        val clamped = c.clampGain(gain)
        currentGain = clamped
        val rc = cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_GAIN, clamped.toLong(), 0)
        return rc == ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS
    }

    override fun updateBin(bin: Int): Boolean {
        activeBin = bin.coerceIn(1, 2)
        return true
    }

    private fun stopCaptureThread() {
        running.set(false)
        val cam = camera
        if (cam != null) {
            runCatching { cam.stopVideoCapture() }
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
            runCatching { cam.closeCamera() }
        }
    }
}
