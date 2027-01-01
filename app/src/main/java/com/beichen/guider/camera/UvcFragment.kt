package com.beichen.guider.camera

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import com.beichen.guider.util.Prefs
import com.serenegiant.usb.IFrameCallback
import com.serenegiant.usb.USBMonitor
import com.serenegiant.usb.UVCCamera
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 只借用 3.2.3 的 USB 句柄管理。不能调用 register/requestPermission，旧库会创建不合规的
 * PendingIntent 和广播接收器。插拔和授权统一交给 Activity，关闭句柄仍会同步回调 onDisconnect。
 */
internal fun createUvcMonitor(context: Context, disconnected: (UsbDevice, USBMonitor.UsbControlBlock) -> Unit) =
    USBMonitor(context, object : USBMonitor.OnDeviceConnectListener {
        override fun onAttach(device: UsbDevice?) = Unit
        override fun onDetach(device: UsbDevice?) = Unit
        override fun onCancel(device: UsbDevice?) = Unit
        override fun onConnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?, createNew: Boolean) = Unit
        override fun onDisconnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
            if (device != null && ctrlBlock != null) disconnected(device, ctrlBlock)
        }
    })

/** 绑定一次物理接入。无序列号的相机仅重开 USB 句柄时沿用暗场，拔出后即使地址复用也须更换。 */
internal class UvcAttachment {
    private var deviceId: Int? = null
    var key = ""
        private set
    var darkSource = ""
        private set

    fun connect(id: Int, vendor: Int, product: Int, serial: String?) {
        val next = "$id:$vendor:$product"
        val source = DarkSource.usb(vendor, product, "uvc", serial)
        if (key == next && DarkSource.temporary(source) && DarkSource.temporary(darkSource)) return
        deviceId = id
        key = next
        darkSource = source
    }

    fun forget(id: Int? = null) {
        if (id != null && deviceId != id) return
        deviceId = null
        key = ""
        darkSource = ""
    }
}

/**
 * UVC 免驱相机页 —— 直接用 libuvc（com.serenegiant.usb.USBMonitor + UVCCamera）。
 *
 * 为什么不再用 AUSBC 3.2.3 的 CameraFragment / CameraClient / CameraUvcStrategy：
 *  1. 格式写死：CameraUvcStrategy.createCamera() 固定 MJPEG 优先、失败回退 YUYV，
 *     没有入口改传输格式（MJPEG 压缩会劣化星点质心，YUYV 未压缩更稳）。
 *  2. 改分辨率/重开会闪退：CameraClient.updateResolution() 是「主线程 closeCamera +
 *     500ms 后 postDelayed openCamera」，而 stopPreview() 发完消息立刻 quit 线程；
 *     再叠加上界面自动重下发、定时 retryPreview(force)、重建 Fragment，
 *     多路 close/open 交错 → native 层崩溃（Java catch 不住）。
 *
 * 硬件操作只在 uvc-engine 上串行执行。切换时保留 USB 授权，
 * 但不同分辨率不能复用同一个 native 预览帧池。确认收到完整帧后再保存设置。
 *
 * 画面数据仍然走 libuvc 原始帧回调（PIXEL_FORMAT_YUV420SP，NV21 排列，Y 平面在前），
 * 交给 FrameHub 做预览与导星。libuvc 需要的显示目标由流自己持有，不受切页、锁屏影响。
 */
class UvcFragment : Fragment() {

    companion object {
        internal const val MAIN_TAG = "uvc-main"

        @Volatile
        var onCameraStateChanged: ((Boolean, String?) -> Unit)? = null

        /** 两个回调都在 uvc-engine 上串行执行。仅已出帧的流确实停止时通知一次。 */
        @Volatile
        var onStreamInterrupted: (() -> Unit)? = null

        /** 新流通过验证后、任何帧交给 FrameHub 前，先让导星引擎校验相机身份和尺寸。 */
        @Volatile
        var onStreamReady: ((deviceKey: String, width: Int, height: Int) -> Unit)? = null

        /** 仅换流前取旧帧。即使没有可用帧也传 null，取消上次尚未完成的测量。 */
        @Volatile
        internal var onBeforeModeChange: ((FrameHub.Frame?, String) -> Unit)? = null

        /** 物理相机、含传输格式的帧来源及协商尺寸。包括回退，每个新流只在发布前通知一次。 */
        @Volatile
        internal var onSamplingModeReady: ((String, String, Int, Int) -> Unit)? = null

        /** 新预览通过出帧验证、设置落盘后通知界面。 */
        @Volatile
        var onFrameSizeChanged: ((Int, Int) -> Unit)? = null

        /** 串行化所有 native 相机开关/切换操作：多实例重建时旧关新开也不并发 */
        private val HW_LOCK = Any()
    }

    // ------------------------------------------------------------------ 线程与生命周期

    private var workerThread: HandlerThread? = null
    @Volatile private var worker: Handler? = null
    @Volatile private var destroyed = false
    @Volatile private var cameraState = UvcLifecycle()
    private var mainChannel = false
    @Volatile private var output: UvcMainSession? = null
    private val canOpen get() = !destroyed && cameraState.canOpen
    internal val keepStream get() = !destroyed && cameraState.keepStream

    // ------------------------------------------------------------------ 仅 worker 线程读写的状态

    @Volatile private var monitor: USBMonitor? = null
    private var cam: UVCCamera? = null
    private var previewSink: UvcPreviewSink? = null
    private var ctrlBlock: USBMonitor.UsbControlBlock? = null
    // UsbControlBlock 只弱引用设备，销毁相机克隆句柄后 monitor 也会移除映射。
    private var openedDevice: UsbDevice? = null
    // 同一 USB 连接切换分辨率、回退格式时，不重复累计连接次数。
    private var connectionStage: Stage? = null
    private val attachment = UvcAttachment()
    private val openedDeviceId get() = openedDevice?.deviceId ?: -1
    @Volatile private var closingSelf = false

    @Volatile private var active: UvcTrial? = null
    @Volatile private var confirmed: UvcStream? = null
    private var blocked = false
    private var pendingWrite: Set<String>? = null
    private val deviceKey get() = requireNotNull(openedDevice).let {
        (if (mainChannel) "main_" else "") + "${it.vendorId}_${it.productId}"
    }

    /** 各格式支持的分辨率（从 UVC 描述符解析，仅 Java 层，缓存给主线程列 UI） */
    @Volatile private var sizesYuyv: List<Pair<Int, Int>> = emptyList()
    @Volatile private var sizesMjpeg: List<Pair<Int, Int>> = emptyList()

    private lateinit var prefs: Prefs
    private lateinit var appContext: Context

    // 回调线程不等待 worker。destroy() 会等待 native 回调线程退出，反向等待会死锁。
    private fun onNativeFrame(trial: UvcTrial, buf: ByteBuffer?) {
        try {
            if (active !== trial || !keepStream || buf == null) return
            val stream = trial.stream
            if (buf.capacity() != stream.bytes) {
                ConnectionDiagnostics.uvc(CameraState.INVALID_FRAME, stream)
                trial.acceptFrame(buf.capacity())
                return
            }
            // 某些驱动会停发几十秒却不报告 USB 断开。复流时先冻结旧参考，
            // 不在 native 回调线程等待 worker，期间到达的帧也不能抢先发布。
            if (trial.validatingResume) return
            if (trial.recordRaw(SystemClock.elapsedRealtime()) && confirmed != null && !mainChannel) {
                trial.validatingResume = true
                postWorker {
                    try {
                        if (active === trial && keepStream) {
                            ConnectionDiagnostics.uvc(CameraState.TIMEOUT, stream)
                            onStreamInterrupted?.invoke()
                        }
                    } finally {
                        trial.validatingResume = false
                    }
                }
                return
            }
            val starting = confirmed == null
            if (starting && !trial.acceptFrame(buf.capacity())) return
            if (mainChannel) {
                if (starting) postWorker {
                    if (active !== trial || !keepStream) return@postWorker
                    confirmStream(stream)
                    trial.pendingRequest?.let { reconfigure(it) }
                } else output?.frame(buf, stream)
                return
            }
            buf.duplicate().apply { clear() }.get(trial.luma)
            if (starting) {
                // acceptFrame 达到 3 后拒绝继续写 luma，直到 worker 用 confirmed 放行后续回调。
                postWorker {
                    if (active !== trial || !keepStream) return@postWorker
                    onSamplingModeReady?.invoke(attachment.darkSource, trial.source, stream.width, stream.height)
                    onStreamReady?.invoke(attachment.key, stream.width, stream.height)
                    trial.input.push(trial.luma, stream.width, stream.height) { active === trial && keepStream }
                    confirmStream(stream)
                    trial.pendingRequest?.let { reconfigure(it) }
                }
            } else {
                trial.input.push(trial.luma, stream.width, stream.height) { active === trial && keepStream }
            }
        } catch (t: Throwable) {
            // 不向 native 回调线程抛异常。无有效帧时由 worker 超时回退。
            ConnectionDiagnostics.uvc(CameraState.INVALID_FRAME, trial.stream, t)
        }
    }

    private fun onControlBlockClosed(device: UsbDevice, block: USBMonitor.UsbControlBlock) {
        if (closingSelf) return
        postWorker {
            if (device.deviceId == openedDeviceId && block === ctrlBlock) {
                recordInterruption()
                ConnectionDiagnostics.uvc(CameraState.IO_ERROR, confirmed)
                closeCameraInternal(notify = true, reason = "UVC 连接已断开")
                releaseControlBlock()
            }
        }
    }

    // ------------------------------------------------------------------ 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainChannel = tag == MAIN_TAG
        destroyed = false
        appContext = requireContext().applicationContext
        prefs = Prefs(appContext)
        startWorker()
    }

    private fun startWorker() {
        val old = workerThread
        if (old != null && old.isAlive) return
        val t = HandlerThread("uvc-engine")
        t.start()
        workerThread = t
        worker = Handler(t.looper)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        FrameLayout(inflater.context)

    override fun onStart() {
        super.onStart()
        destroyed = false
        startWorker()
        updateState(cameraState.copy(started = true))
    }

    override fun onStop() {
        updateState(cameraState.copy(started = false))
        super.onStop()
    }

    override fun onDestroyView() {
        destroyed = true
        cameraState = cameraState.copy(started = false, backgroundGuiding = false)
        val h = worker
        val t = workerThread
        if (h != null && t != null && t.isAlive) {
            val latch = CountDownLatch(1)
            val queued = h.post {
                try {
                    releaseSession()
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }
            if (queued) runCatching { latch.await(800, TimeUnit.MILLISECONDS) }
            runCatching { t.quitSafely() }
        }
        worker = null
        workerThread = null
        if (!mainChannel) onCameraStateChanged?.invoke(false, null)
        super.onDestroyView()
    }

    private fun updateState(next: UvcLifecycle) {
        val old = cameraState
        if (old == next) return
        cameraState = next
        postWorker {
            // 快速切回前台时，过时的 onStop 不得关闭已继续使用的流。
            if (cameraState !== next || destroyed) return@postWorker
            if (openedDevice != null && !next.owns(openedDeviceId)) releaseSession()
            when {
                !next.keepStream || (!next.canOpen && active == null) -> releaseSession()
                !next.started -> ConnectionDiagnostics.uvc(CameraState.SOFT_PAUSE, confirmed)
                else -> {
                    if (!old.started && active != null) ConnectionDiagnostics.uvc(CameraState.RESUMED, confirmed)
                    startFlow(userInitiated = false)
                }
            }
        }
    }

    // ------------------------------------------------------------------ USB monitor

    // 所有权顺序：停止原生线程和离屏窗口，再释放 USB 句柄，最后销毁监听器。
    private fun releaseSession() {
        try {
            closeCameraInternal(notify = false)
        } finally {
            releaseControlBlock()
            val previous = monitor
            monitor = null
            runCatching { previous?.destroy() }
            // 待机释放句柄时 Activity 仍监听拔出广播，真正拔出时会取消选择 UVC。
            if (!cameraState.selected || destroyed) {
                attachment.forget()
            }
        }
    }

    /** 拔出后即使很快重新选中同一 USB 地址，也不能沿用旧的临时暗场。 */
    internal fun deviceDetached(id: Int) {
        postWorker {
            attachment.forget(id)
            if (id == openedDeviceId) {
                recordInterruption()
                ConnectionDiagnostics.uvc(CameraState.UNPLUGGED, confirmed)
                releaseSession()
            }
        }
    }

    private fun isVideoDevice(d: UsbDevice): Boolean {
        if (!ownsDevice(d.deviceId)) return false
        if (com.beichen.guider.camera.astro.AstroVendorRegistry.isSupportedAstroCamera(d)) return false
        if (d.deviceClass == UsbConstants.USB_CLASS_VIDEO) return true
        for (i in 0 until d.interfaceCount) {
            if (d.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_VIDEO) return true
        }
        return false
    }

    // ------------------------------------------------------------------ 对外接口（主线程调用）

    /** 由相机选择决定取流，不能根据某个页面是否可见判断用户已断开相机。 */
    fun setCameraEnabled(enabled: Boolean, deviceId: Int? = null) =
        updateState(cameraState.copy(selected = enabled, deviceId = if (enabled) deviceId else null))

    internal fun bindMain(session: UvcMainSession?) {
        check(mainChannel)
        output = session
        setCameraEnabled(session != null, session?.deviceId)
    }

    /** 换用途时先等旧通道的 USB 句柄释放，再在另一个 worker 上打开同一设备。 */
    internal suspend fun awaitRelease() {
        val h = worker ?: return
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        if (h.post { done.complete(Unit) }) done.await()
    }

    fun setBackgroundGuiding(enabled: Boolean) = updateState(cameraState.copy(backgroundGuiding = enabled))

    /** 拔出广播可能先到 USBMonitor，也可能先到 Activity，保留目标到用户切换相机。 */
    fun ownsDevice(deviceId: Int): Boolean = cameraState.owns(deviceId)

    /** 相机报告的可用预览尺寸（按传输格式模式过滤；-1 = 用当前偏好模式） */
    fun supportedSizes(mode: Int = -1): List<Pair<Int, Int>> {
        val m = if (mode < 0) prefs.uvcFormat else mode
        return UvcFormats.sizesForMode(m, sizesMjpeg, sizesYuyv)
            .filter { UvcConfig.safeSize(it.first, it.second) }
    }

    fun currentSize(): Pair<Int, Int>? = confirmed?.let { it.width to it.height }
    fun currentFormat(): Int = confirmed?.format ?: UvcFormats.FRAME_UNKNOWN
    fun opened(): Boolean = active != null

    fun applyConfig(w: Int, h: Int, mode: Int): Boolean {
        val request = UvcConfig(w, h, mode.coerceIn(UvcFormats.AUTO, UvcFormats.YUYV))
        return postWorker { reconfigure(request) }
    }

    fun retryPreview(userInitiated: Boolean = false): Boolean =
        postWorker { startFlow(userInitiated) }

    // ------------------------------------------------------------------ worker 线程实现

    private fun postWorker(delayMs: Long = 0, block: () -> Unit): Boolean {
        val h = worker ?: return false
        return h.postDelayed({
            try {
                block()
            } catch (t: Throwable) {
                notifyUi("UVC 引擎异常：${t.message}")
            }
        }, delayMs)
    }

    /** 仅用于状态提示，是否真的出画面以帧回调为准。 */
    private fun notifyUi(msg: String) {
        if (mainChannel) output?.message(msg) else onCameraStateChanged?.invoke(active != null, msg)
    }

    private fun startFlow(userInitiated: Boolean) {
        if (!canOpen) return
        val running = active
        if (running != null) {
            // 只有用户明确重连且原始视频已停发时才销毁原生句柄，后台轮询不能反复重启。
            val stream = confirmed
            if (userInitiated && stream != null && running.stalled(SystemClock.elapsedRealtime())) {
                startStream(UvcAttempt(stream.config, stream))
            }
            return
        }
        if (blocked && ctrlBlock != null) {
            if (!userInitiated) return
            // 单档相机若因进程中断耗尽候选，允许用户明确点连接后再试一次自动档。
            blocked = false
            val interrupted = prefs.interruptedUvc(deviceKey)
            if (interrupted.isNotEmpty() &&
                UvcAttempt(UvcConfig.AUTO, interrupted = interrupted).candidates(sizesMjpeg, sizesYuyv).isEmpty()
            ) {
                startStream(UvcAttempt(UvcConfig.AUTO))
                return
            }
        }
        // 之前已拿到授权句柄：直接重开，不再弹授权框
        if (ctrlBlock != null) {
            openCameraInternal()
            return
        }
        // 角色选择已经申请过 CAMERA 和 USB 权限。仅在前台复核所选设备，不在重试时再弹系统框。
        val dev = UsbScan.currentDevice(appContext, cameraState.deviceId)?.takeIf(::isVideoDevice)
        if (dev == null) {
            if (userInitiated) notifyUi("没检测到所选 UVC 相机，请检查 OTG 线和相机供电")
            return
        }
        if (!UsbScan.hasPermission(appContext, dev)) {
            ConnectionDiagnostics.uvc(CameraState.PERMISSION_DENIED)
            notifyUi("UVC 授权失效，请在相机来源重新选择设备并授权")
            return
        }
        // USBMonitor.register/requestPermission 会走旧版 PendingIntent。openDevice 本身只需要系统授权。
        val block = try {
            val m = monitor ?: createUvcMonitor(appContext, ::onControlBlockClosed).also { monitor = it }
            m.openDevice(dev) ?: error("未取得 USB 句柄")
        } catch (e: Exception) {
            ConnectionDiagnostics.uvc(CameraState.USB_FAILED)
            notifyUi("打开 UVC 相机失败，请检查授权和设备占用（${e.javaClass.simpleName}）")
            return
        }
        if (!canOpen || !ownsDevice(dev.deviceId)) {
            runCatching { block.close() }
            return
        }
        blocked = false
        attachment.connect(dev.deviceId, dev.vendorId, dev.productId, runCatching { dev.serialNumber }.getOrNull())
        openedDevice = dev
        ctrlBlock = block
        openCameraInternal()
    }

    private fun openCameraInternal() {
        if (blocked || active != null || ctrlBlock == null || !canOpen) return
        val interrupted = prefs.interruptedUvc(deviceKey)
        val request = if (mainChannel) prefs.mainUvcConfig(deviceKey, interrupted.isNotEmpty())
            else prefs.uvcStartupConfig(interrupted.isNotEmpty())
        if (interrupted.isNotEmpty() || !mainChannel && request != UvcConfig(prefs.camWidth, prefs.camHeight, prefs.uvcFormat)) {
            notifyUi("上次 UVC 设置未验证，使用自动分辨率恢复预览")
        }
        startStream(UvcAttempt(request, interrupted = interrupted, mainCamera = mainChannel))
    }

    private fun reconfigure(request: UvcConfig) {
        if (!canOpen || ctrlBlock == null) return
        val old = confirmed
        val trial = active ?: return
        if (old == null) {
            // 等待出帧期间只保留最后一次选择，避免 start 后立刻 stop。
            trial.pendingRequest = request
            return
        }
        val target = request.candidates(sizesMjpeg, sizesYuyv).firstOrNull()
        if (target != null && old.sameStream(target)) {
            if (old.config != target.config) confirmStream(target)
            return
        }
        blocked = false
        if (!mainChannel) onBeforeModeChange?.invoke(trial.input.snapshotForModeChange(old.width, old.height), attachment.darkSource)
        startStream(UvcAttempt(request, old))
    }

    private fun recordConnection(stage: Stage) {
        val device = openedDevice ?: return
        connectionStage = stage
        EquipmentUsage.usb("UVC", mainChannel, device.vendorId, device.productId, stage)
    }

    private fun recordInterruption() {
        when (connectionStage) {
            Stage.OPEN -> recordConnection(Stage.FAILED)
            Stage.CONNECTED -> recordConnection(Stage.LOST)
            else -> Unit
        }
        connectionStage = null
    }

    /** 一个 native 实例只启动一条流。destroy 内部已经 stopPreview 并等待采集线程结束。 */
    private fun startStream(attempt: UvcAttempt) {
        val cb = ctrlBlock ?: return
        synchronized(HW_LOCK) {
            if (!canOpen) return
            try {
                val replacing = active != null
                releaseCamera()
                if (replacing && canOpen && !mainChannel) FrameHub.reset()
                if (!canOpen) return
                if (connectionStage == null) recordConnection(Stage.OPEN)
                val c = UVCCamera()
                cam = c
                ConnectionDiagnostics.uvc(CameraState.OPENING)
                c.open(cb)
                publishSizes(c)
                val choices = attempt.candidates(sizesMjpeg, sizesYuyv)
                val stream = choices.firstOrNull { candidate ->
                    // 只在 setPreviewSize 同步拒绝时尝试下一档，绝不对未起流的实例反复 stop。
                    pendingWrite = attempt.interrupted
                    check(prefs.markUvcPending(deviceKey, attempt.interrupted + candidate.key)) {
                        "无法保存 UVC 恢复标记"
                    }
                    try {
                        c.setPreviewSize(candidate.width, candidate.height, 10, 60, candidate.format, 1.0f)
                        true
                    } catch (_: IllegalArgumentException) {
                        ConnectionDiagnostics.uvc(CameraState.STREAM_REJECTED, candidate)
                        false
                    }
                } ?: error("没有支持的安全分辨率或传输格式")
                if (!canOpen) {
                    closeCameraInternal(notify = false)
                    return
                }
                val trial = UvcTrial(stream, "${attachment.darkSource}_${stream.format}")
                // 3.2.3 的 YUV420SP (4) 实际调用 yuyv2iyuv420SP，色度为 VU。
                c.setFrameCallback(IFrameCallback { buf -> onNativeFrame(trial, buf) }, UVCCamera.PIXEL_FORMAT_YUV420SP)
                val sink = UvcPreviewSink(stream)
                previewSink = sink
                check(sink.surface.isValid) { "UVC 离屏窗口不可用" }
                c.setPreviewDisplay(sink.surface)
                runCatching { c.setAutoFocus(true) }
                runCatching { c.setAutoWhiteBlance(true) }
                active = trial
                c.startPreview()
                ConnectionDiagnostics.uvc(CameraState.STARTED, stream)
                runCatching { c.updateCameraParams() }
                postWorker(delayMs = 6_000L) {
                    if (keepStream && active === trial && confirmed == null) {
                        ConnectionDiagnostics.uvc(CameraState.TIMEOUT, stream)
                        recoverStream(attempt, "等待有效帧超时")
                    }
                }
            } catch (t: Throwable) {
                ConnectionDiagnostics.uvc(CameraState.START_FAILED, active?.stream, t)
                recoverStream(attempt, t.message ?: "启动失败")
            }
        }
    }

    private fun confirmStream(stream: UvcStream) {
        val saved = if (mainChannel) prefs.confirmMainUvc(deviceKey, stream.fixedConfig())
            else prefs.confirmUvc(deviceKey, stream.config)
        pendingWrite = null
        confirmed = stream
        if (connectionStage == Stage.OPEN) recordConnection(Stage.CONNECTED)
        ConnectionDiagnostics.uvc(CameraState.CONNECTED, stream)
        if (mainChannel) {
            output?.connected(active?.stream ?: stream, supportedSizes(UvcFormats.AUTO),
                openedDevice?.let { it.vendorId to it.productId })
        } else {
            onFrameSizeChanged?.invoke(stream.width, stream.height)
            notifyUi("UVC 首帧 ${stream.width}×${stream.height}（${UvcFormats.formatLabel(stream.format)}）")
        }
        if (!saved) notifyUi("UVC 设置保存失败")
    }

    private fun recoverStream(attempt: UvcAttempt, reason: String) {
        val fallback = attempt.fallback()
        if (fallback != null && canOpen) {
            ConnectionDiagnostics.uvc(CameraState.FALLBACK)
            notifyUi("UVC 切换失败（$reason），正在恢复预览")
            startStream(fallback)
        } else {
            // 普通超时或拒绝不是进程崩溃，不永久屏蔽该档。停止自动重试，等待用户重连。
            blocked = true
            if (canOpen) recordInterruption()
            closeCameraInternal(notify = false)
            notifyUi("UVC 预览失败（$reason），请重新连接相机")
        }
    }

    private fun releaseControlBlock() {
        val cb = ctrlBlock
        ctrlBlock = null
        connectionStage = null
        runCatching { cb?.close() }
        openedDevice = null
    }

    private fun releaseCamera() {
        val previous = active
        active = null
        if (!mainChannel) previous?.input?.detach()
        val wasStreaming = confirmed != null
        confirmed = null
        if (wasStreaming) {
            if (mainChannel) output?.disconnected("等待 UVC 画面…")
            else runCatching { onStreamInterrupted?.invoke() }
        }
        val c = cam ?: return
        cam = null
        closingSelf = true
        try {
            c.destroy()
        } finally {
            closingSelf = false
            previewSink?.close()
            previewSink = null
        }
    }

    private fun closeCameraInternal(notify: Boolean, reason: String? = null) {
        val previous = active?.stream
        synchronized(HW_LOCK) {
            releaseCamera()
            pendingWrite?.let { prefs.cancelUvcPending(deviceKey, it) }
            pendingWrite = null
        }
        if (notify && previous != null) {
            if (mainChannel) output?.message(reason ?: "UVC 相机已断开")
            else onCameraStateChanged?.invoke(false, reason)
        }
        if (previous != null) ConnectionDiagnostics.uvc(CameraState.CLOSED, previous)
    }

    private fun publishSizes(c: UVCCamera) {
        runCatching { c.getSupportedSize() }
        sizesYuyv = readSizes(c, UVCCamera.FRAME_FORMAT_YUYV)
        sizesMjpeg = readSizes(c, UVCCamera.FRAME_FORMAT_MJPEG)
    }

    private fun readSizes(c: UVCCamera, fmt: Int): List<Pair<Int, Int>> {
        val raw: List<com.serenegiant.usb.Size> = try {
            c.getSupportedSizeList(fmt) ?: emptyList()
        } catch (_: Throwable) {
            return emptyList()
        }
        return raw.map { it.width to it.height }
            .filter { it.first > 0 && it.second > 0 }
            .distinct()
            .sortedBy { it.first.toLong() * it.second }
    }
}
