package com.beichen.guider.camera

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.SurfaceHolder
import android.view.SurfaceView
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
 * 硬件操作只在 uvc-engine 上串行执行。切换时保留 USB 授权和 SurfaceView，
 * 但不同分辨率不能复用同一个 native 预览帧池。确认收到完整帧后再保存设置。
 *
 * 画面数据仍然走 libuvc 原始帧回调（PIXEL_FORMAT_YUV420SP，NV21 排列，Y 平面在前），
 * 交给 FrameHub 做预览与导星；预览 SurfaceView 只是给 libuvc 一个显示目标。
 */
class UvcFragment : Fragment() {

    companion object {
        @Volatile
        var onCameraStateChanged: ((Boolean, String?) -> Unit)? = null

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

    // ------------------------------------------------------------------ 视图

    private var rootView: FrameLayout? = null
    private var surfaceView: SurfaceView? = null

    // ------------------------------------------------------------------ 仅 worker 线程读写的状态

    @Volatile private var monitor: USBMonitor? = null
    private var cam: UVCCamera? = null
    private var ctrlBlock: USBMonitor.UsbControlBlock? = null
    // UsbControlBlock 只弱引用设备，销毁相机克隆句柄后 monitor 也会移除映射。
    private var openedDevice: UsbDevice? = null
    private var darkSource = ""
    private val openedDeviceId get() = openedDevice?.deviceId ?: -1
    @Volatile private var closingSelf = false

    /** 预览面是否有效（SurfaceHolder 已 surfaceCreated 且尚未 surfaceDestroyed） */
    @Volatile private var surfaceReady = false

    @Volatile private var active: UvcTrial? = null
    @Volatile private var confirmed: UvcStream? = null
    private var blocked = false
    private var pendingWrite: Set<String>? = null
    private val deviceKey get() = requireNotNull(openedDevice).let { "${it.vendorId}_${it.productId}" }

    /** 各格式支持的分辨率（从 UVC 描述符解析，仅 Java 层，缓存给主线程列 UI） */
    @Volatile private var sizesYuyv: List<Pair<Int, Int>> = emptyList()
    @Volatile private var sizesMjpeg: List<Pair<Int, Int>> = emptyList()

    // 自动请求授权节流
    private var lastPermDevId = -1
    private var lastPermAt = 0L
    private var permBlockedUntil = 0L

    private lateinit var prefs: Prefs

    // 回调线程不等待 worker。destroy() 会等待 native 回调线程退出，反向等待会死锁。
    private fun onNativeFrame(trial: UvcTrial, buf: ByteBuffer?) {
        try {
            if (active !== trial || buf == null) return
            val stream = trial.stream
            if (buf.capacity() != stream.bytes) {
                ConnectionDiagnostics.uvc(CameraState.INVALID_FRAME, stream)
                trial.acceptFrame(buf.capacity())
                return
            }
            val starting = confirmed == null
            if (starting && !trial.acceptFrame(buf.capacity())) return
            buf.duplicate().apply { clear() }.get(trial.luma)
            trial.input.push(trial.luma, stream.width, stream.height) { active === trial }
            if (starting) postWorker {
                if (active !== trial || destroyed || !surfaceReady) return@postWorker
                confirmStream(stream)
                trial.pendingRequest?.let { reconfigure(it) }
            }
        } catch (t: Throwable) {
            // 不向 native 回调线程抛异常。无有效帧时由 worker 超时回退。
            ConnectionDiagnostics.uvc(CameraState.INVALID_FRAME, trial.stream, t)
        }
    }

    // ------------------------------------------------------------------ USB 监听（USBMonitor 异步线程）

    private val usbListener = object : USBMonitor.OnDeviceConnectListener {
        override fun onAttach(device: UsbDevice?) {
            if (device == null || !isVideoDevice(device)) return
            postWorker {
                if (destroyed) return@postWorker
                if (cam == null && ctrlBlock == null) ensurePermission(device, userInitiated = false)
            }
        }

        override fun onDetach(device: UsbDevice?) {
            if (device == null) return
            postWorker {
                if (device.deviceId == openedDeviceId) {
                    ConnectionDiagnostics.uvc(CameraState.UNPLUGGED, confirmed)
                    closeCameraInternal(notify = true, reason = "UVC 相机已拔出")
                    releaseControlBlock()
                }
            }
        }

        override fun onConnect(
            device: UsbDevice?,
            ctrlBlock: USBMonitor.UsbControlBlock?,
            createNew: Boolean,
        ) {
            if (device == null || ctrlBlock == null || !isVideoDevice(device)) return
            postWorker {
                if (destroyed) return@postWorker
                if (cam != null && openedDeviceId == device.deviceId) return@postWorker
                if (cam != null) closeCameraInternal(notify = true, reason = "切换 UVC 相机")
                if (openedDeviceId != device.deviceId) {
                    releaseControlBlock()
                    darkSource = DarkSource.usb(device, "uvc")
                    blocked = false
                }
                this@UvcFragment.ctrlBlock = ctrlBlock
                openedDevice = device
                openCameraInternal()
            }
        }

        override fun onDisconnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
            // 自己 destroy 相机时 clone 的 ctrlBlock.close() 会同步回调到这里，忽略即可
            if (closingSelf) return
            if (device == null) return
            postWorker {
                if (device.deviceId == openedDeviceId && ctrlBlock === this@UvcFragment.ctrlBlock) {
                    ConnectionDiagnostics.uvc(CameraState.IO_ERROR, confirmed)
                    closeCameraInternal(notify = true, reason = "UVC 连接已断开")
                    releaseControlBlock()
                }
            }
        }

        override fun onCancel(device: UsbDevice?) {
            ConnectionDiagnostics.uvc(CameraState.PERMISSION_DENIED)
            permBlockedUntil = SystemClock.elapsedRealtime() + 30_000L
            postWorker { notifyUi("USB 相机授权被拒绝") }
        }
    }

    // ------------------------------------------------------------------ 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        destroyed = false
        prefs = Prefs(requireContext().applicationContext)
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

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = FrameLayout(inflater.context).apply {
            setBackgroundColor(0xFF000000.toInt())
        }
        val sv = SurfaceView(inflater.context)
        sv.holder.setFormat(android.graphics.PixelFormat.RGBX_8888)
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                onSurfaceReady(holder)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                onSurfaceGone(holder)
            }
        })
        root.addView(
            sv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            )
        )
        rootView = root
        surfaceView = sv
        return root
    }

    override fun onStart() {
        super.onStart()
        destroyed = false
        startWorker()
        registerMonitor()
        postWorker { startFlow(userInitiated = false) }
    }

    override fun onStop() {
        postWorker {
            closeCameraInternal(notify = false)
            releaseControlBlock()
        }
        unregisterMonitor()
        super.onStop()
    }

    override fun onDestroyView() {
        destroyed = true
        surfaceReady = false
        val h = worker
        val t = workerThread
        if (h != null && t != null && t.isAlive) {
            val latch = CountDownLatch(1)
            val queued = h.post {
                try {
                    closeCameraInternal(notify = false)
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
        rootView = null
        surfaceView = null
        onCameraStateChanged?.invoke(false, null)
        super.onDestroyView()
    }

    // ------------------------------------------------------------------ 预览面（主线程回调）

    private fun onSurfaceReady(holder: SurfaceHolder) {
        if (holder !== surfaceView?.holder) return
        surfaceReady = true
        postWorker {
            if (destroyed) return@postWorker
            openCameraInternal()
        }
    }

    /**
     * 预览面即将销毁：必须在回调返回前把 native 预览停掉（Surface 一返回就失效，
     * 还让 native 持有 ANativeWindow 就是必崩）。这里在 worker 上同步停流，最多等 700ms。
     */
    private fun onSurfaceGone(holder: SurfaceHolder) {
        if (holder !== surfaceView?.holder) return
        surfaceReady = false
        val h = worker
        if (h == null) return
        val latch = CountDownLatch(1)
        val queued = h.post {
            try {
                closeCameraInternal(notify = false)
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        if (queued) runCatching { latch.await(700, TimeUnit.MILLISECONDS) }
    }

    // ------------------------------------------------------------------ USB monitor

    private fun registerMonitor() {
        val ctx: Context = context?.applicationContext ?: return
        val m = monitor ?: runCatching { USBMonitor(ctx, usbListener) }.getOrNull()?.also { monitor = it }
        if (m != null && !m.isRegistered) {
            runCatching { m.register() }.onFailure { notifyUi("USB 监听注册失败：${it.message}") }
        }
    }

    private fun unregisterMonitor() {
        val m = monitor
        monitor = null
        if (m != null) {
            runCatching { m.unregister() }
            runCatching { m.destroy() }
        }
    }

    private fun isVideoDevice(d: UsbDevice): Boolean {
        if (com.beichen.guider.camera.astro.AstroVendorRegistry.isSupportedAstroCamera(d)) return false
        if (d.deviceClass == UsbConstants.USB_CLASS_VIDEO) return true
        for (i in 0 until d.interfaceCount) {
            if (d.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_VIDEO) return true
        }
        return false
    }

    // ------------------------------------------------------------------ 对外接口（主线程调用）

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
        onCameraStateChanged?.invoke(active != null, msg)
    }

    private fun startFlow(userInitiated: Boolean) {
        if (destroyed || active != null) return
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
            if (!surfaceReady) return // 预览面还没好：保留句柄等 surfaceCreated 再开
            openCameraInternal()
            return
        }
        if (!userInitiated) {
            // 自动流程（onStart / retryPreview(false)）只在有预览面时尝试，避免空面启动
            if (!surfaceReady) return
        }
        val m = monitor ?: return
        val devs = runCatching { m.deviceList }.getOrNull() ?: emptyList()
        val video = devs.filter { isVideoDevice(it) }
        val dev = video.firstOrNull { runCatching { m.hasPermission(it) }.getOrDefault(false) }
            ?: video.firstOrNull()
        if (dev == null) {
            if (userInitiated) notifyUi("没检测到 UVC 相机，请检查 OTG 线和相机供电")
            return
        }
        ensurePermission(dev, userInitiated)
    }

    private fun ensurePermission(dev: UsbDevice, userInitiated: Boolean) {
        val m = monitor ?: return
        if (cam != null) return
        val now = SystemClock.elapsedRealtime()
        if (!userInitiated) {
            if (now < permBlockedUntil) return
            if (dev.deviceId == lastPermDevId && now - lastPermAt < 8_000L) return
        }
        val has = runCatching { m.hasPermission(dev) }.getOrDefault(false)
        lastPermDevId = dev.deviceId
        lastPermAt = now
        if (!has) notifyUi("等待 USB 相机授权（请在系统弹窗点「确定」）…")
        val ok = runCatching { m.requestPermission(dev) }.getOrDefault(false)
        if (!ok) notifyUi("USB 授权请求发送失败，请重新插拔相机")
    }

    private fun openCameraInternal() {
        if (blocked || active != null || ctrlBlock == null || destroyed || !surfaceReady) return
        val interrupted = prefs.interruptedUvc(deviceKey)
        val request = prefs.uvcStartupConfig(interrupted.isNotEmpty())
        if (interrupted.isNotEmpty() || request != UvcConfig(prefs.camWidth, prefs.camHeight, prefs.uvcFormat)) {
            notifyUi("上次 UVC 设置未验证，使用自动分辨率恢复预览")
        }
        startStream(UvcAttempt(request, interrupted = interrupted))
    }

    private fun reconfigure(request: UvcConfig) {
        if (destroyed || ctrlBlock == null || !surfaceReady) return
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
        startStream(UvcAttempt(request, old))
    }

    /** 一个 native 实例只启动一条流。destroy 内部已经 stopPreview 并等待采集线程结束。 */
    private fun startStream(attempt: UvcAttempt) {
        val cb = ctrlBlock ?: return
        val holder = surfaceView?.holder ?: return
        if (!surfaceReady || destroyed || !holder.surface.isValid) return
        synchronized(HW_LOCK) {
            if (destroyed || !surfaceReady || !holder.surface.isValid) return
            try {
                val replacing = active != null
                releaseCamera()
                if (replacing && !destroyed && surfaceReady) FrameHub.reset()
                if (destroyed || !surfaceReady || !holder.surface.isValid) return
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
                if (destroyed || !surfaceReady || !holder.surface.isValid) return
                val trial = UvcTrial(stream, "${darkSource}_${stream.format}")
                c.setFrameCallback(IFrameCallback { buf -> onNativeFrame(trial, buf) }, UVCCamera.PIXEL_FORMAT_YUV420SP)
                c.setPreviewDisplay(holder)
                runCatching { c.setAutoFocus(true) }
                runCatching { c.setAutoWhiteBlance(true) }
                active = trial
                c.startPreview()
                ConnectionDiagnostics.uvc(CameraState.STARTED, stream)
                runCatching { c.updateCameraParams() }
                postWorker(delayMs = 6_000L) {
                    if (!destroyed && surfaceReady && active === trial && confirmed == null) {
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
        val saved = prefs.confirmUvc(deviceKey, stream.config)
        pendingWrite = null
        confirmed = stream
        ConnectionDiagnostics.uvc(CameraState.CONNECTED, stream)
        onFrameSizeChanged?.invoke(stream.width, stream.height)
        notifyUi("UVC 首帧 ${stream.width}×${stream.height}（${UvcFormats.formatLabel(stream.format)}）")
        if (!saved) notifyUi("UVC 设置保存失败")
    }

    private fun recoverStream(attempt: UvcAttempt, reason: String) {
        val fallback = attempt.fallback()
        if (fallback != null && !destroyed && surfaceReady) {
            ConnectionDiagnostics.uvc(CameraState.FALLBACK)
            notifyUi("UVC 切换失败（$reason），正在恢复预览")
            startStream(fallback)
        } else {
            // 普通超时或拒绝不是进程崩溃，不永久屏蔽该档。停止自动重试，等待用户重连。
            blocked = true
            closeCameraInternal(notify = false)
            notifyUi("UVC 预览失败（$reason），请重新连接相机")
        }
    }

    private fun releaseControlBlock() {
        val cb = ctrlBlock
        ctrlBlock = null
        runCatching { cb?.close() }
        openedDevice = null
    }

    private fun releaseCamera() {
        val previous = active
        active = null
        previous?.input?.detach()
        confirmed = null
        val c = cam ?: return
        cam = null
        closingSelf = true
        try {
            c.destroy()
        } finally {
            closingSelf = false
        }
    }

    private fun closeCameraInternal(notify: Boolean, reason: String? = null) {
        val was = active != null
        synchronized(HW_LOCK) {
            releaseCamera()
            pendingWrite?.let { prefs.cancelUvcPending(deviceKey, it) }
            pendingWrite = null
        }
        if (notify && was) onCameraStateChanged?.invoke(false, reason)
        if (was) ConnectionDiagnostics.uvc(CameraState.CLOSED)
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
