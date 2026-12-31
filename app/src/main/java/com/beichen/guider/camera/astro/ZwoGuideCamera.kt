package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.SystemClock
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraPhase
import android.util.Log
import com.beichen.guider.camera.PulseCapture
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
class ZwoGuideCamera(private val photo: AstroPhotoSink? = null) : AstroGuideCamera {
    override val depth = DepthSession()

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
    private var streamWide = false
    private var photoBayer: String? = null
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

    /** 首次启动/硬停采后重启共用的回调与代次（见 [launchWorker]） */
    private var frameSink: ((AstroFrameConverter.LumaResult) -> Unit)? = null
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

            // The SDK exposes a model name but no Android device path. Never guess on a hub.
            val cameras = (0 until count).mapNotNull { idx ->
                ZwoCamera.getCameraProperty(idx)?.obj as? ASICameraProperty
            }
            val usb = appCtx.getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
            val attached = usb.deviceList.values.filter { AstroVendorRegistry.classifyDevice(it) == AstroVendor.ZWO }
            fun model(name: String?) = name.orEmpty().lowercase().filter { it.isLetterOrDigit() }.removePrefix("zwo")
            val wanted = model(device.productName)
            val prop = checkNotNull(when {
                count == 1 && attached.singleOrNull()?.deviceId == device.deviceId -> cameras.singleOrNull()
                wanted.isEmpty() || cameras.size != count -> null
                attached.singleOrNull { model(it.productName) == wanted }?.deviceId != device.deviceId -> null
                else -> cameras.singleOrNull { model(it.name) == wanted }
            }) { "无法唯一识别所选 ZWO 相机，请检查设备或断开同型号相机后重试" }

            photoBayer = if (photo == null || prop.isColorCam == 0) null else when (prop.bayerPattern) {
                ASIConstants.ASI_BAYER_PATTERN.ASI_BAYER_RG -> "RGGB"
                ASIConstants.ASI_BAYER_PATTERN.ASI_BAYER_BG -> "BGGR"
                ASIConstants.ASI_BAYER_PATTERN.ASI_BAYER_GR -> "GRBG"
                ASIConstants.ASI_BAYER_PATTERN.ASI_BAYER_GB -> "GBRG"
                else -> null
            }
            val cam = ZwoCamera(prop.cameraID)
            val openRc = cam.openCamera()
            if (openRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
                ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.OPEN, openRc.intVal)
                return Result.failure(
                    IllegalStateException("ZWO openCamera 失败：${ASIConstants.ASI_ERROR_CODE.getErrorString(openRc.intVal)}")
                )
            }
            val initRc = cam.initCamera()
            if (initRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
                ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.INIT, initRc.intVal)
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
                supportsWide = prop.supportedVideoFormat?.contains(ASIConstants.ASI_IMG_TYPE.ASI_IMG_RAW16) == true,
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
        onFrame: (AstroFrameConverter.LumaResult) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        val cam = camera
        val c = caps
        if (cam == null || c == null) return false
        stopCaptureThread()

        val chosenBin = if (photo != null) 1 else AstroFrameConverter.chooseGuideBin(c.sensorWidth, c.sensorHeight, bin, c.supportedBins)
        val (roiW, roiH) = AstroFrameConverter.alignRoiDimensions(c.sensorWidth, c.sensorHeight, chosenBin)
        val raw8 = ASIConstants.ASI_IMG_TYPE.ASI_IMG_RAW8
        val raw16 = ASIConstants.ASI_IMG_TYPE.ASI_IMG_RAW16
        val wantWide = depth.mode.requestWide(photo != null, c.supportsWide, roiW.toLong() * roiH, exposureUs)
        fun select(type: Int): Boolean = runCatching {
            if (cam.setRoiFormat(roiW, roiH, chosenBin, type).intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS)
                return@runCatching false
            val result = cam.getROIFormat()
            val roi = result.obj as? com.zwo.ASIROIFormat ?: return@runCatching false
            result.errorCode.intVal == ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS &&
                roi.imgWidth == roiW && roi.imgHeight == roiH && roi.getiBin() == chosenBin && roi.imgType == type
        }.getOrDefault(false)
        streamWide = wantWide && select(raw16)
        if (!streamWide && !select(raw8)) {
            onError("ZWO 无法确认输出格式与尺寸，已停止采集")
            return false
        }
        activeBin = chosenBin
        activeRoiW = roiW
        activeRoiH = roiH
        depth.configure(AstroFormat(if (streamWide) "RAW16" else "RAW8", streamWide,
            hardwareBin = chosenBin, warning = if (!streamWide && (wantWide || depth.mode == DepthMode.HIGH))
                "高位深不可用，已回退 8 位" else null))

        val clampedExp = c.clampExposureUs(exposureUs)
        val clampedGain = c.clampGain(gain)
        currentExposureUs = clampedExp
        currentGain = clampedGain

        val expRc = cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_EXPOSURE, clampedExp, 0)
        val gainRc = cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_GAIN, clampedGain.toLong(), 0)
        if (expRc != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS)
            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.EXPOSURE, expRc)
        if (gainRc != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS)
            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.GAIN, gainRc)
        if (photo != null && (expRc != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS || gainRc != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS)) {
            onError("ZWO 设置主相机曝光或增益失败")
            return false
        }
        // 降低 USB 带宽占用，提升手机 OTG 长时间导星稳定性
        runCatching {
            cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_BANDWIDTHOVERLOAD, 40L, 0)
        }
        if (c.isColor && chosenBin >= 2) {
            runCatching { cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_MONO_BIN, 1L, 0) }
        }

        frameSink = onFrame
        errorSink = onError
        val startRc = cam.startVideoCapture()
        if (startRc.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.START, startRc.intVal)
            onError("ZWO 启动采图失败：${ASIConstants.ASI_ERROR_CODE.getErrorString(startRc.intVal)}")
            return false
        }

        running.set(true)
        launchWorker(++captureGen, freshAtMs = 0L)
        return true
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
        val frameBytes = activeRoiW * activeRoiH * (if (streamWide) 2 else 1)
        val needBayerMerge = c.isColor && activeBin == 1
        fun active(): Boolean = running.get() && captureGen == gen && camera === cam
        val worker = Thread({
            val (nativeBuf, copyBuf) = try {
                ASIImageBuffer.allocate(frameBytes) to if (photo == null) ByteArray(frameBytes) else null
            } catch (_: OutOfMemoryError) {
                onError("采集缓冲区内存不足")
                return@Thread
            }
            var consecutiveTimeouts = 0
            while (active()) {
                val waitMs = ((currentExposureUs / 1000L) * 2L + 500L).coerceIn(600L, 8000L).toInt()
                val rc = try {
                    cam.getVideoData(nativeBuf, frameBytes, waitMs)
                } catch (t: Throwable) {
                    if (active()) onError("ZWO 取帧异常：${t.message}")
                    break
                }
                // 停采后从 getVideoData 返回的残留帧直接丢，不能拿旧曝光去算脉冲后的位移
                if (!active()) break
                when (rc.intVal) {
                    ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS -> {
                        consecutiveTimeouts = 0
                        val arriveMs = SystemClock.elapsedRealtime()
                        val bb = nativeBuf.getmByteBuffer()
                        bb.rewind()
                        // 重启前就已曝光/卡在缓冲里的旧帧
                        if (arriveMs < freshAtMs) continue
                        // 若彩色相机已走 MONO_BIN 硬件合并则无需再降采样，否则 2x2 消拜耳纹
                        if (photo != null) {
                            if (active()) photo.frame(bb, activeRoiW, activeRoiH, streamWide, photoBayer)
                            continue
                        }
                        bb.get(checkNotNull(copyBuf), 0, frameBytes)
                        depth.observe(copyBuf, activeRoiW * activeRoiH)
                        val conv = AstroFrameConverter.guideLuma(copyBuf, activeRoiW, activeRoiH, needBayerMerge, depth.current)
                        if (active() && conv.width > 0 && conv.height > 0) {
                            onFrame(conv)
                        }
                    }
                    ASIConstants.ASI_ERROR_CODE.ASI_ERROR_TIMEOUT -> {
                        consecutiveTimeouts++
                        if (consecutiveTimeouts >= (if (photo == null) 6 else 2 + (currentExposureUs / 8_000_000L).toInt())) {
                            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.FRAME, rc.intVal)
                            onError("ZWO 取帧连续超时，请检查 OTG 线缆与供电")
                            consecutiveTimeouts = 0
                        }
                    }
                    ASIConstants.ASI_ERROR_CODE.ASI_ERROR_CAMERA_REMOVED,
                    ASIConstants.ASI_ERROR_CODE.ASI_ERROR_CAMERA_CLOSED -> {
                        if (active()) {
                            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.FRAME, rc.intVal)
                            onError("ZWO 相机已断开")
                        }
                        break
                    }
                    else -> {
                        if (active()) {
                            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.FRAME, rc.intVal)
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
    }

    /**
     * 硬停采：stopVideoCapture + 采集线程代次失效（线程即使还卡在 getVideoData 里，返回后也只会退出，
     * 不会再回调 onFrame）。SDK 停流失败时立刻把采集拉回来，返回 false 让上层用软闸门兜底。
     */
    @Synchronized
    override fun stopCaptureHard(): Boolean {
        val cam = camera ?: return false
        if (frameSink == null || errorSink == null || !running.get()) return false
        captureGen++
        running.set(false)
        val stopRc = runCatching { cam.stopVideoCapture() }.getOrNull()
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) runCatching { t.join(800) }
        if (stopRc?.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
            stopRc?.intVal?.let { ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.STOP, it) }
            val why = stopRc?.intVal?.let { ASIConstants.ASI_ERROR_CODE.getErrorString(it) } ?: "异常"
            Log.w(TAG, "stopVideoCapture 失败（$why），退回连续采集")
            running.set(true)
            launchWorker(++captureGen, freshAtMs = 0L)
            return false
        }
        return true
    }

    /** 重启采集（硬停采成功后）：startVideoCapture + 新采集线程，重启窗口内的旧帧丢弃 */
    @Synchronized
    override fun startCaptureAfterPulse(): Boolean {
        val cam = camera ?: return false
        if (frameSink == null || errorSink == null || running.get()) return false
        val rc = runCatching { cam.startVideoCapture() }.getOrNull()
        if (rc?.intVal != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
            rc?.intVal?.let { ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.START, it) }
            val why = rc?.intVal?.let { ASIConstants.ASI_ERROR_CODE.getErrorString(it) } ?: "异常"
            errorSink?.invoke("ZWO 重启采集失败：$why")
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
        val rc = cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_EXPOSURE, clamped, 0)
        if (rc != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS) {
            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.EXPOSURE, rc)
            return false
        }
        currentExposureUs = clamped
        return true
    }

    override fun updateGain(gain: Int): Boolean {
        val cam = camera ?: return false
        val c = caps ?: return false
        val clamped = c.clampGain(gain)
        currentGain = clamped
        val rc = cam.setControlValue(ASIConstants.ASI_CONTROL_TYPE.ASI_GAIN, clamped.toLong(), 0)
        if (rc != ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS)
            ConnectionDiagnostics.sdkFailure(vendor, photo != null, CameraPhase.GAIN, rc)
        return rc == ASIConstants.ASI_ERROR_CODE.ASI_SUCCESS
    }

    override fun updateBin(bin: Int): Boolean {
        activeBin = bin.coerceIn(1, 2)
        return true
    }

    private fun stopCaptureThread() {
        captureGen++
        running.set(false)
        val cam = camera
        if (cam != null) {
            runCatching { cam.stopVideoCapture() }
        }
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) {
            // Keep the handle alive until the last blocking SDK read has returned.
            runCatching { if (photo != null) t.join() else t.join(1200) }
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
            runCatching { cam.closeCamera() }
        }
    }
}
