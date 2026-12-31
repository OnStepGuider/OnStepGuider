package com.beichen.guider.camera.astro

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.util.Log
import com.beichen.guider.camera.FrameGate
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.DarkSource

internal fun AstroDeviceCandidate.recordUsage(main: Boolean, stage: Stage) =
    EquipmentUsage.usb(vendor.name, main, vid, pid, stage)

/**
 * 统一天文导星相机控制器（ZWO ASI / Player One / ToupTek / QHY）：
 * - 负责 USB 枚举扫描、权限检查、UsbDeviceConnection 生命周期托管；
 * - 根据 [AstroVendorRegistry] 自动创建对应厂商驱动并将 16 位导星数据和 8 位预览直推 [FrameHub]；
 * - 支持在线调整真实硬件曝光（ms -> us）与增益，无需中断导星闭环；
 * - 作为 [FrameGate] 接入导星脉冲的「硬停采 → 脉冲 → 重启采集」时序：
 *   ZWO / Player One 真停采，图谱连续采集并过滤脉冲期间的帧，QHY 暂停发布。
 */
class AstroCameraController(private val appCtx: Context) : FrameGate {

    override val label: String
        get() = "天文相机${activeCaps?.vendor?.let { "（${it.shortTag}）" } ?: ""}"

    companion object {
        private const val TAG = "AstroCamCtrl"
    }

    @Volatile
    var onStateChanged: ((opened: Boolean, caps: AstroCameraCapabilities?, message: String?) -> Unit)? = null

    @Volatile
    var onFrameSizeChanged: ((width: Int, height: Int) -> Unit)? = null

    /** 同一 USB 会话内的采集恢复进度，不能当成重新连接来重置预览和选星。 */
    @Volatile var onCaptureNotice: ((String) -> Unit)? = null

    @Volatile private var activeCamera: AstroGuideCamera? = null
    @Volatile private var activeDevice: UsbDevice? = null
    private var activeConnection: UsbDeviceConnection? = null
    @Volatile private var activeCaps: AstroCameraCapabilities? = null
    private var lastFrameW: Int = 0
    @Volatile private var receivedGuideFrame = false
    private var lastFrameH: Int = 0

    val isRunning: Boolean get() = activeCamera?.isOpen == true
    override val continuousExposureMs: Long get() = (activeCamera as? ToupTekGuideCamera)?.exposureMs ?: 0L
    val recovering: Boolean get() = (activeCamera as? ToupTekGuideCamera)?.recovering == true
    val format get() = activeCamera?.depth?.current
    val currentCaps: AstroCameraCapabilities? get() = activeCaps
    val currentDevice: UsbDevice? get() = activeDevice

    /** 扫描当前 USB 总线上已支持的天文导星相机 */
    fun scanCandidates(): List<AstroDeviceCandidate> {
        val mgr = appCtx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        return mgr.deviceList.values.mapNotNull { dev ->
            val vendor = AstroVendorRegistry.classifyDevice(dev) ?: return@mapNotNull null
            val name = runCatching { dev.productName }.getOrNull().takeUnless { it.isNullOrBlank() }
                ?: "${vendor.displayName} (0x%04X:0x%04X)".format(dev.vendorId, dev.productId)
            AstroDeviceCandidate(dev, vendor, dev.vendorId, dev.productId, name)
        }
    }

    /** 查找第一个已支持的天文导星相机 */
    fun findFirstCandidate(): AstroDeviceCandidate? = scanCandidates().firstOrNull()

    /**
     * 打开并启动指定天文导星相机（需已具备 Android USB 权限）。
     * 调用方应在后台线程（Dispatchers.IO / 独立工作线程）调用。
     */
    @Synchronized
    fun openAndStart(
        candidate: AstroDeviceCandidate,
        exposureMs: Int,
        gain: Int,
        bin: Int,
    ): Boolean {
        closeInternal(notify = false)
        ConnectionDiagnostics.astroLink(candidate.vendor, CameraState.OPENING, vid = candidate.vid, pid = candidate.pid)
        val mgr = appCtx.getSystemService(Context.USB_SERVICE) as? UsbManager
        if (mgr == null || !mgr.hasPermission(candidate.device)) {
            ConnectionDiagnostics.astroLink(candidate.vendor,
                if (mgr == null) CameraState.USB_FAILED else CameraState.PERMISSION_DENIED)
            onStateChanged?.invoke(false, null, "天文相机 ${candidate.productName} 尚未获得 USB 权限")
            return false
        }

        // QHY 和 ToupTek 由控制器持有 USB 连接；ZWO / PlayerOne 由各自 SDK 内部 openDevice，
        // 避免重复 openDevice 导致接口被抢占。
        candidate.recordUsage(false, Stage.OPEN)
        val conn: UsbDeviceConnection? = if (candidate.vendor == AstroVendor.TOUPTEK || candidate.vendor == AstroVendor.QHY) {
            runCatching { mgr.openDevice(candidate.device) }.getOrNull() ?: run {
                candidate.recordUsage(false, Stage.FAILED)
                ConnectionDiagnostics.astroLink(candidate.vendor, CameraState.USB_FAILED)
                onStateChanged?.invoke(false, null, "无法打开 ${candidate.vendor.shortTag} USB 连接（可能被占用）")
                return false
            }
        } else {
            null
        }

        val driver = astroDriver(candidate.vendor) { message ->
            Log.i(TAG, message)
            onCaptureNotice?.invoke(message)
        }

        driver.depth.mode = com.beichen.guider.util.Prefs(appCtx).guideDepthMode
        val openRes = driver.open(appCtx, candidate.device, conn)
        val caps = openRes.getOrElse { err ->
            candidate.recordUsage(false, Stage.FAILED)
            ConnectionDiagnostics.astroLink(candidate.vendor, CameraState.OPEN_FAILED, error = err)
            runCatching { conn?.close() }
            val msg = "${candidate.vendor.shortTag} 打开失败：${err.message ?: err.javaClass.simpleName}"
            Log.w(TAG, msg, err)
            FrameHub.lastError = msg
            onStateChanged?.invoke(false, null, msg)
            return false
        }

        activeCamera = driver
        receivedGuideFrame = false
        activeDevice = candidate.device
        activeConnection = conn
        activeCaps = caps
        if (driver.vendor == AstroVendor.TOUPTEK) {
            FrameHub.reset()
            FrameHub.lastError = null
            FrameHub.setFrameGate(this)
        }
        lastFrameW = 0
        lastFrameH = 0

        val expUs = exposureMs.coerceIn(10, 30_000).toLong() * 1000L
        val clampedGain = caps.clampGain(gain)
        ConnectionDiagnostics.astroLink(driver.vendor, CameraState.CONNECTED)
        ConnectionDiagnostics.astroSettings(driver.vendor, false, driver.depth.mode, expUs, clampedGain, bin)
        val source = DarkSource.usb(candidate.device, caps.modelName)
        var darkSource: String? = null
        val summary = "已连接 ${caps.vendor.shortTag} ${caps.modelName}（${caps.sensorWidth}×${caps.sensorHeight}, %.2fµm, 曝光 ${exposureMs}ms, 增益 $clampedGain）"
            .format(caps.pixelSizeUm)
        val started = driver.startCapture(
            exposureUs = expUs,
            gain = clampedGain,
            bin = bin,
            onFrame = frame@{ result ->
                if (activeCamera !== driver) return@frame
                val (luma, w, h, lsbScale, wide, wideBits) = result
                val firstQhyFrame = driver.vendor == AstroVendor.QHY && lastFrameW == 0
                if (w != lastFrameW || h != lastFrameH) {
                    lastFrameW = w
                    lastFrameH = h
                    onFrameSizeChanged?.invoke(w, h)
                }
                val format = driver.depth.current
                val key = darkSource ?: run {
                    val id = if (DarkSource.temporary(source) || format.bits == null ||
                        (format.output == "RAW16" && format.bits != 16 && format.alignment == WordAlignment.UNKNOWN))
                        DarkSource.temporary() else DarkSource.stable("$source:${format.darkTag}")
                    darkSource = id
                    onCaptureNotice?.invoke("${format.description} · 16 位导星")
                    id
                }
                if (wide == null || wideBits !in 8..16 || wide.size < w * h) {
                    ConnectionDiagnostics.astroLink(driver.vendor, CameraState.INVALID_FRAME)
                    FrameHub.lastError = "天文相机缺少 16 位导星数据"
                    return@frame
                }
                FrameHub.push(luma, w, h, lsbScale, wide, wideBits,
                    darkSource = key, sourceWide = result.sourceWide) { activeCamera === driver }
                ConnectionDiagnostics.astroFrame(driver.vendor, false, w, h, format, wideBits)
                if (!receivedGuideFrame && activeCamera === driver) {
                    receivedGuideFrame = true
                    candidate.recordUsage(false, Stage.CONNECTED)
                }
                if (firstQhyFrame && activeCamera === driver) onStateChanged?.invoke(true, caps, summary)
            },
            onError = error@{ errMsg ->
                if (activeCamera !== driver) return@error
                ConnectionDiagnostics.astroLink(driver.vendor, CameraState.CAPTURE_FAILED)
                FrameHub.lastError = errMsg
                if (!driver.isOpen && (driver.vendor == AstroVendor.QHY || driver.vendor == AstroVendor.TOUPTEK)) {
                    // 在采集线程结束后释放 USB 连接，不能在该线程等待自身。
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        synchronized(this) {
                            if (activeCamera === driver) {
                                candidate.recordUsage(false, if (receivedGuideFrame) Stage.LOST else Stage.FAILED)
                                closeInternal(notify = false)
                                FrameHub.reset()
                                onStateChanged?.invoke(false, caps, errMsg)
                            }
                        }
                    }
                    return@error
                }
                Log.w(TAG, "Capture error: $errMsg")
                onStateChanged?.invoke(driver.isOpen, activeCaps, errMsg)
            },
        )
        if (!started) {
            candidate.recordUsage(false, Stage.FAILED)
            ConnectionDiagnostics.astroLink(driver.vendor, CameraState.START_FAILED)
            closeInternal(notify = false)
            val reason = if (driver.vendor == AstroVendor.TOUPTEK) FrameHub.lastError else null
            onStateChanged?.invoke(false, null, reason ?: "${caps.modelName} 启动采图失败")
            return false
        }

        ConnectionDiagnostics.astroLink(driver.vendor, CameraState.STARTED)
        if (driver.vendor != AstroVendor.QHY) {
            Log.i(TAG, summary)
            onStateChanged?.invoke(true, caps, summary)
        }
        if (driver.vendor != AstroVendor.TOUPTEK) FrameHub.setFrameGate(this)
        return true
    }

    @Synchronized
    override fun stopCapture(): Boolean {
        val cam = activeCamera ?: return false
        val ok = runCatching { cam.stopCaptureHard() }.getOrDefault(false)
        ConnectionDiagnostics.astroLink(cam.vendor, if (ok) CameraState.PAUSED else CameraState.SOFT_PAUSE)
        Log.i(TAG, "pulse hard-stop ${if (ok) "OK" else "fallback(soft)"} (${activeCaps?.vendor?.shortTag ?: "?"})")
        return ok
    }

    @Synchronized
    override fun startCapture(): Boolean {
        val cam = activeCamera ?: return false
        val ok = runCatching { cam.startCaptureAfterPulse() }.getOrDefault(false)
        ConnectionDiagnostics.astroLink(cam.vendor, if (ok) CameraState.RESUMED else CameraState.RESUME_FAILED)
        Log.i(TAG, "pulse restart-capture ${if (ok) "OK" else "FAILED"} (${activeCaps?.vendor?.shortTag ?: "?"})")
        return ok
    }

    @Synchronized
    fun updateExposureMs(exposureMs: Int): Boolean {
        val cam = activeCamera ?: return false
        val expUs = exposureMs.coerceIn(10, 30_000).toLong() * 1000L
        return cam.updateExposureUs(expUs).also {
            ConnectionDiagnostics.astroSettings(cam.vendor, false, cam.depth.mode, exposureUs = expUs, accepted = it)
        }
    }

    @Synchronized
    fun updateGain(gain: Int): Boolean {
        val cam = activeCamera ?: return false
        return cam.updateGain(gain).also {
            ConnectionDiagnostics.astroSettings(cam.vendor, false, cam.depth.mode, gain = gain, accepted = it)
        }
    }

    @Synchronized
    fun updateBin(bin: Int): Boolean {
        val cam = activeCamera ?: return false
        return cam.updateBin(bin).also {
            ConnectionDiagnostics.astroSettings(cam.vendor, false, cam.depth.mode, bin = bin, accepted = it)
        }
    }

    /** USB 物理拔出回调：若正是当前在线导星相机，立即停流并释放句柄 */
    @Synchronized
    fun onUsbDetached(device: UsbDevice): Boolean {
        val cur = activeDevice ?: return false
        if (cur.deviceId != device.deviceId) return false
        activeCamera?.let {
            EquipmentUsage.usb(it.vendor.name, false, cur.vendorId, cur.productId,
                if (receivedGuideFrame) Stage.LOST else Stage.FAILED)
            ConnectionDiagnostics.astroLink(it.vendor, CameraState.UNPLUGGED)
        }
        val name = activeCaps?.modelName ?: "天文导星相机"
        val toup = activeCaps?.takeIf { it.vendor == AstroVendor.TOUPTEK }
        closeInternal(notify = false)
        onStateChanged?.invoke(false, toup, "$name 已拔出")
        return true
    }

    @Synchronized
    fun close() {
        closeInternal(notify = true)
    }

    private fun closeInternal(notify: Boolean) {
        val hadCamera = activeCamera != null
        val cam = activeCamera
        // 先注销本控制器的硬停采闸门，再关相机，避免导星侧在关设备过程中再发停采/重启
        FrameHub.clearFrameGate(this)
        activeCamera = null
        activeDevice = null
        activeCaps = null
        lastFrameW = 0
        lastFrameH = 0
        if (cam != null) {
            runCatching { cam.close() }
            ConnectionDiagnostics.astroLink(cam.vendor, CameraState.CLOSED)
        }
        val conn = activeConnection
        activeConnection = null
        if (conn != null) {
            runCatching { conn.close() }
        }
        if (notify && hadCamera) {
            onStateChanged?.invoke(false, null, null)
        }
    }
}
