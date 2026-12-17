package com.beichen.guider.camera

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.jiangdg.ausbc.base.CameraFragment
import com.jiangdg.ausbc.callback.IPreviewDataCallBack
import com.jiangdg.ausbc.widget.AspectRatioTextureView
import com.jiangdg.ausbc.widget.IAspectRatio
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * UVC 相机页（AUSBC 3.2.x）。
 *
 * 3.2.x 的 CameraFragment 内部已经固定好了我们想要的配置：
 *   - 策略 CameraUvcStrategy（只认 USB 摄像头，不会跑去开手机自带相机）
 *   - 预览 640×480、setRawImage(true)、GLES 渲染
 * （见 CameraFragment 的 getDefault() 字节码：setEnableGLES(true) / setRawImage(true) /
 *  setCameraStrategy(CameraUvcStrategy) / setCameraRequest(640×480)）
 *
 * 我们只需要实现三个抽象方法 + 挂一个原始帧回调，把 NV21 交给 FrameHub。
 * 3.2.x 的回调签名是 onPreviewData(byte[], DataFormat)，不带宽高，
 * 宽高由「帧字节数 = w×h×1.5」反解，并用 getCurrentPreviewSize() 交叉验证。
 */
class UvcFragment : CameraFragment() {

    companion object {
        @Volatile
        var onCameraStateChanged: ((Boolean, String?) -> Unit)? = null

        /**
         * 真实出帧尺寸变化回调。相机自己会按 USB 带宽/AE 偷偷换档（比如设了 1920×1080
         * 却仍在给 640×480），界面必须跟着实际帧走，不能只信设置里的值。
         */
        @Volatile
        var onFrameSizeChanged: ((Int, Int) -> Unit)? = null

        /** 常见 UVC 分辨率，用来从 NV21 长度反解宽高 */
        private val RESOLUTIONS = arrayOf(
            640 to 480, 320 to 240, 800 to 600, 1024 to 768,
            1280 to 720, 1280 to 960, 1600 to 1200, 1920 to 1080,
            352 to 288, 176 to 144, 160 to 120,
        )
    }

    private var rootView: FrameLayout? = null
    @Volatile private var lastW = 0
    @Volatile private var lastH = 0
    private var previewView: AspectRatioTextureView? = null

    /**
     * 是否真正吐出过一帧。AUSBC 的「Fragment 起来了」「isCameraOpened()==true」都不等于出画面
     * （USBMonitor 的授权 future 没走完时会卡在 startPreview），所以「已连接」只认这里。
     */
    @Volatile private var firstFrameReported = false

    /**
     * 切分辨率期间的帧闸门。AUSBC 的 updateResolution 是「同步 closeCamera + 主线程 500ms
     * 后 openCamera」，期间会吐出尺寸正在切换的过渡帧；再叠加界面自动重下发，多条 close/open
     * 交错会在 native 层崩溃（Java catch 不住，表现就是改分辨率闪退）。闸门在切换窗口内
     * 直接丢弃回调帧，等重开稳定后再放行，切断竞态链。
     */
    @Volatile private var suppressFrames = false
    /** 防止同一时间多次 updateResolution（AUSBC 内部无防重入） */
    private val sizeLock = Any()
    @Volatile private var sizeSwitching = false
    /** 闸门关闭后多久自动放行（给 AUSBC 500ms 重开 + 稳定留余量） */
    private val unsuppressHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val previewDataCallback = object : IPreviewDataCallBack {
        override fun onPreviewData(data: ByteArray?, format: IPreviewDataCallBack.DataFormat) {
            if (suppressFrames) return
            val arr = data ?: return
            if (arr.isEmpty()) return
            val (w, h) = sizeOf(arr.size)
            if (w != lastW || h != lastH) {
                lastW = w
                lastH = h
                onFrameSizeChanged?.invoke(w, h)
            }
            if (!firstFrameReported) {
                firstFrameReported = true
                onCameraStateChanged?.invoke(true, "UVC 首帧 ${w}×${h}")
            }
            FrameHub.push(arr, w, h)
        }
    }

    override fun getRootView(inflater: LayoutInflater, container: ViewGroup?): View {
        if (rootView == null) {
            rootView = FrameLayout(inflater.context).apply {
                setBackgroundColor(0xFF000000.toInt())
            }
        }
        return rootView!!
    }

    override fun getCameraView(): IAspectRatio {
        if (previewView == null) {
            previewView = AspectRatioTextureView(requireContext())
        }
        return previewView!!
    }

    override fun getCameraViewContainer(): ViewGroup = rootView!!

    override fun getGravity(): Int = Gravity.CENTER

    override fun initData() {
        super.initData()
        // super 里已经建好 client（UVC 策略 + rawImage），这里挂回调拿 NV21
        addPreviewDataCallBack(previewDataCallback)
        // 不在这里上报「已连接」：Fragment 初始化 ≠ 相机真的出帧。
        // 真正的「已连接」由 previewDataCallback 收到首帧时上报，避免假连接。
    }

    // ---------------------------------------------------------------- 分辨率（AUSBC 官方接口）

    /**
     * 相机报告的可用预览尺寸（去重、按面积升序）。
     * 3.2.3 的 CameraFragment.getAllPreviewSizes(Double?) 直接读 UVC 描述符，传 null = 不限比例。
     */
    fun supportedSizes(): List<Pair<Int, Int>> = try {
        (getAllPreviewSizes(null) ?: emptyList())
            .map { it.width to it.height }
            .filter { it.first > 0 && it.second > 0 }
            .distinct()
            .sortedBy { it.first.toLong() * it.second }
    } catch (_: Throwable) {
        emptyList()
    }

    /** 当前真正在用的预览尺寸（还没开成时返回 null） */
    fun currentSize(): Pair<Int, Int>? = try {
        getCurrentPreviewSize()?.let { s ->
            if (s.width > 0 && s.height > 0) s.width to s.height else null
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * 切分辨率。走 AUSBC 自己的 updateResolution：内部是
     * 「改 request 的 previewWidth/Height → stopPreviewInternal → startPreviewInternal」，
     * 重启由框架负责，不碰它私有的 mUVCCamera，最安全。
     */
    fun applySize(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        synchronized(sizeLock) {
            if (sizeSwitching) {
                // 上一次切换还没走完（AUSBC 是 500ms 异步重开），忽略这次，避免并发 close/open 崩溃
                return false
            }
            sizeSwitching = true
        }
        // 先关帧闸门：从这一刻起过渡帧不再往 FrameHub / 尺寸回调走，切断竞态链
        suppressFrames = true
        unsuppressHandler.removeCallbacksAndMessages(null)
        return try {
            updateResolution(w, h)   // 内部 closeCamera + 500ms 后主线程 openCamera
            // 1.6s 后放行：给 500ms 重开 + 首帧稳定留足余量；期间即使有旧帧也被丢弃
            unsuppressHandler.postDelayed({
                suppressFrames = false
                synchronized(sizeLock) { sizeSwitching = false }
            }, 1600L)
            true
        } catch (_: Throwable) {
            // 同步 closeCamera 抛异常也要恢复，否则闸门永久关闭
            unsuppressHandler.postDelayed({
                suppressFrames = false
                synchronized(sizeLock) { sizeSwitching = false }
            }, 1600L)
            false
        }
    }

    override fun onDestroyView() {
        suppressFrames = true
        unsuppressHandler.removeCallbacksAndMessages(null)
        synchronized(sizeLock) { sizeSwitching = false }
        firstFrameReported = false
        onCameraStateChanged?.invoke(false, null)
        super.onDestroyView()
    }

    /** 现在到底有没有真的打开相机（AUSBC 自己的状态，比我们猜的可靠） */
    fun opened(): Boolean = try {
        isCameraOpened()
    } catch (_: Throwable) {
        false
    }

    /**
     * 手动重开一次。
     * 典型场景：插上相机时还没授权 → AUSBC 打开失败后不会自己重试；
     * 授权拿到后用户点「用这个出画面」，靠这个把相机真正拉起来。
     *
     * [force]=true 时无视 isCameraOpened()：AUSBC 有时把状态置为 opened 但 USBMonitor 的
     * 授权 future 没走完，实际一帧不出。此时必须 close→open 走一遍完整连接流程。
     */
    fun retryPreview(force: Boolean = false): Boolean = try {
        if (force || !isCameraOpened()) {
            closeCamera()
            firstFrameReported = false
            openCamera(getCameraView())
        }
        true
    } catch (_: Throwable) {
        false
    }

    /** NV21 一帧字节数 = w*h*1.5，据此反解宽高 */
    private fun sizeOf(len: Int): Pair<Int, Int> {
        val current = try {
            getCurrentPreviewSize()
        } catch (_: Throwable) {
            null
        }
        if (current != null && current.width > 0 && current.height > 0 &&
            current.width * current.height * 3 / 2 == len
        ) {
            return current.width to current.height
        }
        for ((w, h) in RESOLUTIONS) {
            if (w * h * 3 / 2 == len) return w to h
        }
        // 兜底：按 4:3 反解
        val pixels = len * 2.0 / 3.0
        val h = sqrt(pixels / (4.0 / 3.0)).roundToInt()
        val w = (h * 4.0 / 3.0).roundToInt()
        return w to h
    }
}
