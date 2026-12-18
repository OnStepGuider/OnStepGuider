package com.beichen.guider.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.TextureView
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
 * UVC 免驱相机页 —— 直接驱动 libuvc（com.serenegiant.usb.USBMonitor + UVCCamera）。
 *
 * 为什么不再用 AUSBC 3.2.3 的 CameraFragment / CameraClient / CameraUvcStrategy：
 *  1. 格式写死：CameraUvcStrategy.createCamera() 固定 MJPEG 优先、失败回退 YUYV，
 *     没有入口改传输格式（MJPEG 压缩会劣化星点质心，YUYV 未压缩更稳）。
 *  2. 改分辨率会闪退：CameraClient.updateResolution() 是「主线程 closeCamera +
 *     500ms 后 postDelayed openCamera」，而 stopPreview() 发完消息立刻 quit 线程，
 *     旧的 native stop/destroy 与新的 open/startPreview 在不同线程并发；
 *     再叠加界面上的自动重下发、定时 retryPreview(force) 与重建 Fragment，
 *     多路 close/open 交错 → native 层崩溃（Java catch 不住）。
 *  3. 连接即闪退同源：GLES RenderManager 的 surface 生命周期与 USBMonitor 重开互相踩。
 *
 * 新实现把所有 native 操作（USB 授权后的 open、setPreviewSize、setFrameCallback、
 * setPreviewTexture、startPreview、stopPreview、destroy）全部串行在一条专用
 * HandlerThread 上，并用全局 [HW_LOCK] 保证 Fragment 重建时「旧关」与「新开」也不重叠；
 * 改分辨率/改格式只是同一条线程里的「stopPreview → setPreviewSize → startPreview」，
 * 失败才 destroy + 重新 open，不再有异步延迟重开。
 *
 * 画面数据仍然走 libuvc 原始帧回调（PIXEL_FORMAT_YUV420SP，NV21 排列，Y 平面在前），
 * 与旧实现交给 FrameHub 的字节流完全一致；预览 TextureView 只是给 libuvc 一个渲染目标
 * （界面实际显示的是 FrameHub 帧渲染出来的 liveFrame）。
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
    private var textureView: TextureView? = null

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

    @Volatile private var surfaceTexture: SurfaceTexture? = null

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
        if (!acceptFrames) return
        val b = buf ?: return
        val w = vW
        val h = vH
        if (w <= 0 || h <= 0) return
        val need = w * h * 3 / 2
        if (b.capacity() < need) return
        val arr = ByteArray(need)
        try {
            val dup = b.duplicate()
            dup.position(0)
            dup.get(arr, 0, need)
        } catch (_: Throwable) {
            return
        }
        if (!acceptFrames) return
        if (w != lastW || h != lastH) {
            lastW = w
            lastH = h
            onFrameSizeChanged?.invoke(w, h)
        }
        if (!firstFrameReported) {
            firstFrameReported = true
            onCameraStateChanged?.invoke(
                true, "UVC 首帧 ${w}×${h}（${UvcFormats.formatLabel(vFmt)}）"
            )
        }
        FrameHub.push(arr, w, h)
    }

    // ------------------------------------------------------------------ USB 监听（monitor 线程 / 主线程）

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
        val t = HandlerThread("uvc-engine")
        t.start()
        workerThread = t
        worker = Handler(t.looper)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = FrameLayout(inflater.context).apply {
            setBackgroundColor(0xFF000000.toInt())
        }
        val tv = TextureView(inflater.context)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                onSurfaceReady(st)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (surfaceTexture === st) surfaceTexture = null
                if (destroyed) return true
                // 交给 worker：先停预览，再释放 SurfaceTexture，避免 native 还往已释放的 surface 渲染
                val posted = postWorker {
                    acceptFrames = false
                    val c = cam
                    if (c != null) {
                        previewing = false
                        runCatching { c.stopPreview() }
                    }
                    runCatching { st.release() }
                }
                return !posted
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        root.addView(
            tv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            )
        )
        rootView = root
        textureView = tv
        return root
    }

    override fun onStart() {
        super.onStart()
        destroyed = false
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
        val h = worker
        val t = workerThread
        if (h != null && t != null && t.isAlive) {
            val latch = CountDownLatch(1)
            val queued = h.post {
                try {
                    closeCameraInternal(notify = false)
                    val st = surfaceTexture
                    surfaceTexture = null
                    runCatching { st?.release() }
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }
            if (queued) runCatching { latch.await(600, TimeUnit.MILLISECONDS) }
            runCatching { t.quitSafely() }
        }
        worker = null
        workerThread = null
        surfaceTexture = null
        rootView = null
        textureView = null
        onCameraStateChanged?.invoke(false, null)
        super.onDestroyView()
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
     * [force]=true：无条件关掉现有相机再按当前偏好完整重开（用于「一键连接」兜底）。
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
            if (!previewing && surfaceTexture != null) {
                acceptFrames = false
                synchronized(HW_LOCK) {
                    runCatching { c.stopPreview() }
                    if (!configureAndStart(c, wantW, wantH, wantMode)) {
                        closeCameraInternal(notify = false)
                        openCameraInternal()
                    }
                }
            }
            return
        }
        // 之前已拿到授权句柄（例如刚切分辨率/格式失败重来）：直接重开，不再弹授权框
        if (ctrlBlock != null) {
            openCameraInternal()
            if (cam != null) return
            ctrlBlock = null
            openedDeviceId = -1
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

    /** 打开 USB 设备并按当前偏好启动预览（worker 线程；需已拿到 ctrlBlock） */
    private fun openCameraInternal() {
        if (destroyed) return
        val cb = ctrlBlock ?: return
        if (cam != null) return
        if (surfaceTexture == null) {
            // TextureView 的 SurfaceTexture 还没就绪：等 onSurfaceReady 回调再开
            return
        }
        synchronized(HW_LOCK) {
            if (destroyed || cam != null) return
            acceptFrames = false
            previewing = false
            firstFrameReported = false
            lastW = 0
            lastH = 0
            val c = UVCCamera()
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
                notifyUi("UVC 启动预览失败（可能带宽不足或被其他应用占用）")
                closeCameraInternal(notify = false)
                return
            }
            notifyUi("UVC 已启动 ${vW}×${vH} ${UvcFormats.formatLabel(vFmt)}")
        }
    }

    /**
     * 在已经 open 的 UVCCamera 上按「模式 → 格式 → 尺寸」逐级尝试启动预览。
     * 成功返回 true 并更新 vW/vH/vFmt；全部失败返回 false（不动 cam 本身，由调用方决定重开或关闭）。
     */
    private fun configureAndStart(c: UVCCamera, w: Int, h: Int, mode: Int): Boolean {
        val order = UvcFormats.frameTryOrder(mode)
        for ((idx, fmt) in order.withIndex()) {
            if (idx > 0 && !UvcFormats.allowsFallback(mode)) continue
            val supported = if (fmt == UvcFormats.FRAME_MJPEG) sizesMjpeg else sizesYuyv
            val candidates = UvcFormats.sizeCandidates(w, h, supported)
            for ((cw, ch) in candidates) {
                if (destroyed) return false
                val ok = try {
                    runCatching { c.stopPreview() }
                    firstFrameReported = false
                    c.setPreviewSize(cw, ch, 10, 60, fmt, 1.0f)
                    c.setFrameCallback(frameCallback, UVCCamera.PIXEL_FORMAT_YUV420SP)
                    surfaceTexture?.let { st -> runCatching { c.setPreviewTexture(st) } }
                    runCatching { c.setAutoFocus(true) }
                    runCatching { c.setAutoWhiteBlance(true) }
                    c.startPreview()
                    runCatching { c.updateCameraParams() }
                    true
                } catch (t: Throwable) {
                    false
                }
                if (ok) {
                    vW = cw
                    vH = ch
                    vFmt = fmt
                    vOpened = true
                    previewing = true
                    acceptFrames = true
                    if (idx > 0 && mode != UvcFormats.AUTO) {
                        notifyUi("${UvcFormats.modeShort(mode)} 不可用，已自动回退到 ${UvcFormats.formatLabel(fmt)}")
                    }
                    return true
                }
            }
        }
        return false
    }

    /** 切分辨率 / 切格式：同一条线程内 stopPreview → setPreviewSize → startPreview；失败才整体重开 */
    private fun reconfigure() {
        if (destroyed) return
        val w = wantW
        val h = wantH
        val mode = wantMode
        val c = cam
        if (c == null) {
            openCameraInternal()
            return
        }
        // 预览面暂时不可用（视图正在销毁/重建）：等 onSurfaceReady 回来再切，别在没有渲染目标时 startPreview
        if (surfaceTexture == null) return
        if (w > 0 && h > 0 && w == vW && h == vH && UvcFormats.formatSatisfied(mode, vFmt)) {
            notifyUi("相机画面已是 ${w}×${h} ${UvcFormats.formatLabel(vFmt)}")
            return
        }
        acceptFrames = false
        previewing = false
        synchronized(HW_LOCK) {
            runCatching { c.stopPreview() }
            if (configureAndStart(c, w, h, mode)) {
                lastW = 0
                lastH = 0
                notifyUi("相机画面已切到 ${vW}×${vH} ${UvcFormats.formatLabel(vFmt)}")
                return
            }
            // 有些固件改尺寸/格式必须重开 USB 设备才能生效
            notifyUi("直接切换失败，正在重开相机…")
            closeCameraInternal(notify = false)
            openCameraInternal()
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
                runCatching { c?.stopPreview() }
                runCatching { c?.destroy() }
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

    private fun onSurfaceReady(st: SurfaceTexture) {
        surfaceTexture = st
        postWorker {
            if (destroyed) return@postWorker
            val c = cam
            if (c != null) {
                acceptFrames = false
                previewing = false
                synchronized(HW_LOCK) {
                    runCatching { c.stopPreview() }
                    if (!configureAndStart(c, wantW, wantH, wantMode)) {
                        closeCameraInternal(notify = false)
                        openCameraInternal()
                    }
                }
            } else {
                openCameraInternal()
            }
        }
    }

    private fun publishSizes(c: UVCCamera) {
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
