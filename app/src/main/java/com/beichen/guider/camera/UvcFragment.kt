package com.beichen.guider.camera

import android.content.Context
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
 * 本实现的硬约束（V1.5.14 加固）：
 *  - 所有 native 操作串行在唯一的 HandlerThread「uvc-engine」上，绝不并发；
 *  - 预览显示面改用 SurfaceView 的 SurfaceHolder（原生 ANativeWindow 最稳），
 *    surface 销毁前先在 worker 上把预览停掉，绝不把已销毁的面交给 native；
 *  - 绝不对「刚 open 还没启动过预览」的相机调用 stopPreview；
 *  - 切换分辨率/格式只做 `stopPreview → setPreviewSize → startPreview`；
 *    失败就停在停流状态并提示，不再自动 destroy + 重开（避免重开竞态和死循环）；
 *  - 读取支持尺寸前先调用 getSupportedSize() 让 native 缓存描述符 JSON，
 *    否则 getSupportedSizeList() 会返回空表；
 *  - 帧与尺寸回调全部 try/catch，异常绝不能抛回 native 回调线程。
 *
 * 画面数据仍然走 libuvc 原始帧回调（PIXEL_FORMAT_YUV420SP，NV21 排列，Y 平面在前），
 * 交给 FrameHub 做预览与导星；预览 SurfaceView 只是给 libuvc 一个显示目标。
 */
class UvcFragment : Fragment() {

    companion object {
        @Volatile
        var onCameraStateChanged: ((Boolean, String?) -> Unit)? = null

        /**
         * 真实出帧尺寸变化回调。相机自己会按 USB 带宽/AE 偷偷换档（比如设了 1920×1080
         * 却仍在给 640×480），界面必须跟着实际帧走，不能只信设置里的值。
         */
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

    // ------------------------------------------------------------------ 期望配置（主线程写，worker 读）

    @Volatile private var wantW = 0
    @Volatile private var wantH = 0
    @Volatile private var wantMode = UvcFormats.AUTO

    // ------------------------------------------------------------------ 仅 worker 线程读写的状态

    @Volatile private var monitor: USBMonitor? = null
    private var cam: UVCCamera? = null
    private var ctrlBlock: USBMonitor.UsbControlBlock? = null
    private var openedDeviceId = -1
    @Volatile private var closingSelf = false

    /** 预览面是否有效（SurfaceHolder 已 surfaceCreated 且尚未 surfaceDestroyed） */
    @Volatile private var surfaceReady = false

    /** 当前已 startPreview 成功的实际尺寸/格式（worker 写，回调线程/主线程读） */
    @Volatile private var vOpened = false
    @Volatile private var vW = 0
    @Volatile private var vH = 0
    @Volatile private var vFmt = UvcFormats.FRAME_UNKNOWN
    @Volatile private var previewing = false

    /** 帧闸门：切换/停止期间丢弃 native 回调里残留的帧 */
    @Volatile private var acceptFrames = false

    /** 各格式支持的分辨率（从 UVC 描述符解析，仅 Java 层，缓存给主线程列 UI） */
    @Volatile private var sizesYuyv: List<Pair<Int, Int>> = emptyList()
    @Volatile private var sizesMjpeg: List<Pair<Int, Int>> = emptyList()

    @Volatile private var lastW = 0
    @Volatile private var lastH = 0
    @Volatile private var firstFrameReported = false

    // 自动请求授权节流
    private var lastPermDevId = -1
    private var lastPermAt = 0L
    private var permBlockedUntil = 0L

    private var prefs: Prefs? = null

    // ------------------------------------------------------------------ 帧回调（native 线程）

    private val frameCallback = IFrameCallback { buf: ByteBuffer? -> onNativeFrame(buf) }

    private fun onNativeFrame(buf: ByteBuffer?) {
        try {
            if (!acceptFrames) return
            val b = buf ?: return
            val w = vW
            val h = vH
            if (w <= 0 || h <= 0) return
            val need = w * h * 3 / 2
            if (b.capacity() < need) return
            val arr = ByteArray(need)
            val dup = b.duplicate()
            dup.position(0)
            dup.get(arr, 0, need)
            if (!acceptFrames) return
            if (w != lastW || h != lastH) {
                lastW = w
                lastH = h
                runCatching { onFrameSizeChanged?.invoke(w, h) }
            }
            if (!firstFrameReported) {
                firstFrameReported = true
                runCatching {
                    onCameraStateChanged?.invoke(
                        true, "UVC 首帧 ${w}×${h}（${UvcFormats.formatLabel(vFmt)}）"
                    )
                }
            }
            runCatching { FrameHub.push(arr, w, h) }
        } catch (_: Throwable) {
            // native 回调线程里绝不能把异常抛回去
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
                    closeCameraInternal(notify = true, reason = "UVC 相机已拔出")
                    ctrlBlock = null
                    openedDeviceId = -1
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
                this@UvcFragment.ctrlBlock = ctrlBlock
                openedDeviceId = device.deviceId
                openCameraInternal()
            }
        }

        override fun onDisconnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {
            // 自己 destroy 相机时 clone 的 ctrlBlock.close() 会同步回调到这里，忽略即可
            if (closingSelf) return
            if (device == null) return
            postWorker {
                if (cam != null && device.deviceId == openedDeviceId) {
                    closeCameraInternal(notify = true, reason = "UVC 连接已断开")
                    this@UvcFragment.ctrlBlock = null
                    openedDeviceId = -1
                }
            }
        }

        override fun onCancel(device: UsbDevice?) {
            permBlockedUntil = SystemClock.elapsedRealtime() + 30_000L
            postWorker { notifyUi("USB 相机授权被拒绝") }
        }
    }

    // ------------------------------------------------------------------ 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        destroyed = false
        prefs = Prefs(requireContext().applicationContext).also {
            wantW = it.camWidth
            wantH = it.camHeight
            wantMode = it.uvcFormat
        }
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
        postWorker { startFlow(userInitiated = false, restart = false) }
    }

    override fun onStop() {
        postWorker {
            closeCameraInternal(notify = false)
            ctrlBlock = null
            openedDeviceId = -1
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
        surfaceReady = true
        postWorker {
            if (destroyed) return@postWorker
            val c = cam
            if (c != null) {
                // 已有相机但预览面刚就绪：直接在当前相机上启动预览，不 destroy 重开
                if (!previewing) startPreviewOnExisting(c)
            } else {
                openCameraInternal()
            }
        }
    }

    /**
     * 预览面即将销毁：必须在回调返回前把 native 预览停掉（Surface 一返回就失效，
     * 还让 native 持有 ANativeWindow 就是必崩）。这里在 worker 上同步停流，最多等 700ms。
     */
    private fun onSurfaceGone(holder: SurfaceHolder) {
        surfaceReady = false
        val h = worker
        if (h == null) return
        val latch = CountDownLatch(1)
        val queued = h.post {
            try {
                val c = cam
                if (c != null && previewing) {
                    acceptFrames = false
                    previewing = false
                    synchronized(HW_LOCK) {
                        runCatching { c.stopPreview() }
                    }
                }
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
        if (d.deviceClass == UsbConstants.USB_CLASS_VIDEO) return true
        for (i in 0 until d.interfaceCount) {
            if (d.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_VIDEO) return true
        }
        return false
    }

    // ------------------------------------------------------------------ 对外接口（主线程调用）

    /** 相机报告的可用预览尺寸（按传输格式模式过滤；-1 = 用当前偏好模式） */
    fun supportedSizes(mode: Int = -1): List<Pair<Int, Int>> {
        val m = if (mode < 0) (prefs?.uvcFormat ?: wantMode) else mode
        return UvcFormats.sizesForMode(m, sizesMjpeg, sizesYuyv)
    }

    /** 当前真正在用的预览尺寸（还没开成时返回 null） */
    fun currentSize(): Pair<Int, Int>? {
        val w = vW
        val h = vH
        return if (w > 0 && h > 0) w to h else null
    }

    /** 当前真正在用的帧格式：0=YUYV，1=MJPEG，-1=未启动 */
    fun currentFormat(): Int = vFmt

    /** 偏好模式是否已被当前实际格式满足（自动模式恒 true，未启动时为 false） */
    fun formatSatisfied(mode: Int): Boolean = UvcFormats.formatSatisfied(mode, vFmt)

    /** 现在到底有没有把相机开起来并启动预览 */
    fun opened(): Boolean = vOpened

    /**
     * 同时下发分辨率与传输格式（异步，全部在 worker 线程串行执行）。
     * 返回 false 表示 worker 已经停了（Fragment 正在销毁）。
     */
    fun applyConfig(w: Int, h: Int, mode: Int): Boolean {
        wantW = w.coerceAtLeast(0)
        wantH = h.coerceAtLeast(0)
        wantMode = mode.coerceIn(UvcFormats.AUTO, UvcFormats.YUYV)
        return postWorker { reconfigure() }
    }

    /** 只改分辨率（沿用当前传输格式） */
    fun applySize(w: Int, h: Int): Boolean = applyConfig(w, h, wantMode)

    /** 只改传输格式（沿用当前期望分辨率；自动分辨率会按新格式重新挑一档） */
    fun applyFormat(mode: Int): Boolean = applyConfig(wantW, wantH, mode)

    /**
     * 手动重开一次（异步）。
     * [force]=true：无条件关掉现有相机再按当前偏好完整重开（只给用户手动重启用）。
     */
    fun retryPreview(force: Boolean = false): Boolean =
        postWorker { startFlow(userInitiated = force, restart = force) }

    // ------------------------------------------------------------------ worker 线程实现

    private fun postWorker(block: () -> Unit): Boolean {
        val h = worker ?: return false
        return h.post {
            try {
                block()
            } catch (t: Throwable) {
                notifyUi("UVC 引擎异常：${t.message}")
            }
        }
    }

    /** 上报一条状态文本；不改变「已连接」语义（MainActivity 只把它写进日志） */
    private fun notifyUi(msg: String) {
        val opened = vOpened
        onCameraStateChanged?.invoke(opened, msg)
    }

    private fun startFlow(userInitiated: Boolean, restart: Boolean) {
        if (destroyed) return
        if (restart) closeCameraInternal(notify = false)
        val c = cam
        if (c != null) {
            if (!previewing && surfaceReady) startPreviewOnExisting(c)
            return
        }
        // 之前已拿到授权句柄：直接重开，不再弹授权框
        if (ctrlBlock != null) {
            if (!surfaceReady) return // 预览面还没好：保留句柄等 surfaceCreated 再开
            openCameraInternal()
            if (cam != null) return
            ctrlBlock = null
            openedDeviceId = -1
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

    /** 打开 USB 设备并按当前偏好启动预览（worker 线程；需已拿到 ctrlBlock 与预览面） */
    private fun openCameraInternal() {
        if (destroyed) return
        val cb = ctrlBlock ?: return
        if (cam != null) return
        if (!surfaceReady) return
        synchronized(HW_LOCK) {
            if (destroyed || cam != null || !surfaceReady) return
            acceptFrames = false
            previewing = false
            firstFrameReported = false
            lastW = 0
            lastH = 0
            val c = try {
                UVCCamera()
            } catch (t: Throwable) {
                notifyUi("UVC 驱动加载失败：${t.message}")
                return
            }
            try {
                c.open(cb)
            } catch (t: Throwable) {
                runCatching { c.destroy() }
                notifyUi("打开 UVC 相机失败：${t.message}")
                return
            }
            cam = c
            publishSizes(c)
            if (!configureAndStart(c, wantW, wantH, wantMode)) {
                notifyUi("UVC 启动预览失败（分辨率/格式不被支持或带宽不足）")
                closeCameraInternal(notify = false)
                return
            }
            notifyUi("UVC 已启动 ${vW}×${vH} ${UvcFormats.formatLabel(vFmt)}")
        }
    }

    /** 已有相机、预览面变化后重新起流（不 destroy） */
    private fun startPreviewOnExisting(c: UVCCamera) {
        if (destroyed || !surfaceReady) return
        acceptFrames = false
        previewing = false
        synchronized(HW_LOCK) {
            if (destroyed || !surfaceReady || cam !== c) return
            if (!configureAndStart(c, wantW, wantH, wantMode)) {
                notifyUi("UVC 启动预览失败（分辨率/格式不被支持或带宽不足）")
            }
        }
    }

    /**
     * 在已经 open 的 UVCCamera 上按「模式 → 格式 → 尺寸」逐级尝试启动预览。
     *
     * 注意：刚 open 还没 start 过的相机绝不能先调 stopPreview；只有确认在预览中
     * （或上一次候选已尝试启动）才停流。成功更新 vW/vH/vFmt/previewing 并返回 true。
     */
    private fun configureAndStart(c: UVCCamera, w: Int, h: Int, mode: Int): Boolean {
        val holder = surfaceView?.holder ?: return false
        if (!surfaceReady) return false
        var needStop = previewing
        val baseOrder = UvcFormats.frameTryOrder(mode)
        // 用户明确指定了分辨率（如默认 1920×1080）时，优先尝试「精确支持这一档」的格式：
        // 否则自动模式下 MJPEG 先挑了个面积接近的 1280×720 并启动成功，就永远轮不到
        // 能出 1920×1080 的 YUYV，用户选的默认分辨率被悄悄降档。
        val ordered = if (w > 0 && h > 0) {
            baseOrder.sortedByDescending { fmt ->
                val sup = if (fmt == UvcFormats.FRAME_MJPEG) sizesMjpeg else sizesYuyv
                sup.contains(w to h)
            }
        } else {
            baseOrder
        }
        for ((idx, fmt) in ordered.withIndex()) {
            if (idx > 0 && !UvcFormats.allowsFallback(mode)) continue
            val supported = if (fmt == UvcFormats.FRAME_MJPEG) sizesMjpeg else sizesYuyv
            val candidates = UvcFormats.sizeCandidates(w, h, supported)
            for ((cw, ch) in candidates) {
                if (destroyed || !surfaceReady) return false
                if (cw <= 0 || ch <= 0) continue
                val ok = try {
                    if (needStop) runCatching { c.stopPreview() }
                    c.setPreviewSize(cw, ch, 10, 60, fmt, 1.0f)
                    c.setFrameCallback(frameCallback, UVCCamera.PIXEL_FORMAT_YUV420SP)
                    c.setPreviewDisplay(holder)
                    runCatching { c.setAutoFocus(true) }
                    runCatching { c.setAutoWhiteBlance(true) }
                    c.startPreview()
                    needStop = true
                    runCatching { c.updateCameraParams() }
                    true
                } catch (_: Throwable) {
                    needStop = true
                    false
                }
                if (ok) {
                    vW = cw
                    vH = ch
                    vFmt = fmt
                    vOpened = true
                    previewing = true
                    acceptFrames = true
                    if (fmt != baseOrder.first() && mode != UvcFormats.AUTO) {
                        notifyUi("${UvcFormats.modeShort(mode)} 不可用，已自动回退到 ${UvcFormats.formatLabel(fmt)}")
                    }
                    return true
                }
            }
        }
        previewing = false
        vOpened = false
        vW = 0
        vH = 0
        vFmt = UvcFormats.FRAME_UNKNOWN
        return false
    }

    /**
     * 切分辨率 / 切格式：同一条线程内 stopPreview → setPreviewSize → startPreview。
     * 失败不 destroy/重开，只停在停流状态并提示，等用户换一档再试（避免重开竞态）。
     */
    private fun reconfigure() {
        if (destroyed) return
        val w = wantW
        val h = wantH
        val mode = wantMode
        val c = cam
        if (c == null) {
            if (surfaceReady) openCameraInternal()
            return
        }
        if (!surfaceReady) return // 预览面暂不可用：等 surfaceCreated 再起流
        if (previewing && w > 0 && h > 0 && w == vW && h == vH && UvcFormats.formatSatisfied(mode, vFmt)) {
            notifyUi("相机画面已是 ${w}×${h} ${UvcFormats.formatLabel(vFmt)}")
            return
        }
        acceptFrames = false
        synchronized(HW_LOCK) {
            if (configureAndStart(c, w, h, mode)) {
                lastW = 0
                lastH = 0
                notifyUi("相机画面已切到 ${vW}×${vH} ${UvcFormats.formatLabel(vFmt)}")
            } else {
                notifyUi("切换失败：该分辨率/格式启动不了，已停流，请换一档再试")
            }
        }
    }

    private fun closeCameraInternal(notify: Boolean, reason: String? = null) {
        acceptFrames = false
        previewing = false
        synchronized(HW_LOCK) {
            closingSelf = true
            val c = cam
            cam = null
            try {
                if (c != null) {
                    runCatching { c.stopPreview() }
                    runCatching { c.destroy() }
                }
            } finally {
                closingSelf = false
            }
        }
        val was = vOpened
        vOpened = false
        vW = 0
        vH = 0
        vFmt = UvcFormats.FRAME_UNKNOWN
        firstFrameReported = false
        lastW = 0
        lastH = 0
        if (notify && was) onCameraStateChanged?.invoke(false, reason)
    }

    private fun publishSizes(c: UVCCamera) {
        // 关键：UVCCamera.open() 后 mSupportedSize 还是 null，getSupportedSizeList() 会直接返回空表；
        // 必须先调用一次 getSupportedSize() 让 native 解析描述符并缓存 JSON。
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
