package com.beichen.guider.camera

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 相机帧中转站：UVC 回调把最新一帧放这里，导星引擎按自己的节奏取。
 *
 * 帧率限到 ~4fps：640×480 的 NV21 一帧就是 460KB，30fps 全拷会把手机拖死，
 * 而导星 2 秒一帧完全够用。
 */
object FrameHub {

    data class Frame(
        val data: ByteArray,
        val width: Int,
        val height: Int,
        val timestampMs: Long,
        val seq: Long,
        /**
         * 1 个 8 位 LSB 对应多少原始 ADU：UVC 给的是相机 8 位输出，传感器的 16 位量化
         * 被右移了 8 位，所以 1 个 LSB = 256 个原始 ADU。这个数只用于把 mass、σ² 折算回
         * 原始 ADU 域算 SNR（star.cpp:365 的 gain=0.5 是 e-/原始ADU，套在 8 位域会差 256 倍）。
         * 检星算 SNR 时按它折算回原始 ADU 域，数值才和 PHD2 同一量纲。
         */
        val lsbScale: Double = 256.0,
        /** 解码缩图时每个输出像素覆盖的原图像素宽度。 */
        val pixelScaleFactor: Double = 1.0,
        /** 实际参与平均的原始帧数。0 表示非外置 UVC 来源。 */
        val uvcSamples: Int = 0,
        /**
         * 天文相机的无符号 16 位导星数据（0–65535，含 8 位输入的等比例扩展）。启用暗场时为校正后的数据。
         * 检星器优先用它算阈值/质心/HFD/SNR，避免 8 位量化把亮星削平、SNR 精度下降；
         * [data] 是同一份宽帧的 8 位预览。
         */
        val wide: ShortArray? = null,
        /** [wide] 的源位深（8–16，未知宽帧使用容器位数，0 表示没有宽帧） */
        val wideBits: Int = 0,
        /** 采集来源。无序列号的 USB 相机只在当前连接内复用暗场。 */
        val darkSource: String = "",
        /** 合并前各格峰值或暗场校正前的宽帧，供检星时按当前阈值判断。 */
        val sourceWide: ShortArray? = null,
        /** UVC 平均后、空间滤波前的峰值。扣暗场保留原峰，已知坏点使用修补值。 */
        val sourceLuma: ByteArray? = null,
    )

    /** 超过这么久没有新帧，就认为相机没在工作（拔了、供电不足、崩了） */
    private const val STALE_MS = 4000L

    /**
     * 最短出帧间隔。默认 250ms（4fps）：640×480 的 NV21 一帧 460KB，30fps 全拷会把手机拖死。
     * 但用户把「间隔」调到 0.1–0.2s 时，4fps 会把导星节奏卡住，所以按设置放宽到 100ms（10fps 上限）。
     * 由界面在曝光设置变化时调用 [configureGap] 下发。
     */
    @Volatile
    var minIntervalMs: Int = 250
        private set

    fun configureGap(exposureMs: Int) {
        synchronized(uvcLock) {
            minIntervalMs = exposureMs.coerceIn(100, 250)
            uvcEpoch = Any()
        }
    }

    // 与硬停采锁分离，不能让原生回调等待正在销毁相机的线程。
    private val uvcLock = Any()
    private var postPulse: PostPulseExposure? = null
    private class ExposureChange(now: Long, oldMs: Int, ms: Int) {
        // 长曝光切到短曝光时，队列中可能同时有已读出的旧画面和仍在曝光的画面。
        val gate = PostPulseExposure(now, oldMs.toLong() + ms)
        val deadline = now + (oldMs + 3L * ms + 1500L) * 1_000_000L
    }
    @Volatile private var exposureChange: ExposureChange? = null
    internal fun changingExposure() = exposureChange?.let { System.nanoTime() < it.deadline } == true
    @Volatile private var uvcEpoch = Any()
    @Volatile private var denoise = UvcDenoise()
    @Volatile private var collectingDark = false

    internal fun configureUvc(options: UvcDenoise, rawDark: Boolean = false) {
        synchronized(uvcLock) {
            denoise = options
            if (collectingDark && !rawDark) {
                latest = null
                lastFrameAt = 0
            }
            collectingDark = rawDark
            uvcEpoch = Any()
        }
    }

    /** 切换 SDK 曝光后不发布在途帧，也不以新曝光档的暗场处理旧画面。 */
    internal fun exposureChanged(source: FrameGate, ms: Int, oldMs: Int = 0) {
        synchronized(uvcLock) {
            if (source !== frameGate) return
            exposureChange = ExposureChange(System.nanoTime(), oldMs, ms)
            postPulse = null
            expectedFrameGapMs = ms
            configureGap(ms)
            latest = null
            lastFrameAt = 0
        }
    }

    /** 相机出帧的预期间隔（0 = 按当前限频算） */
    @Volatile
    var expectedFrameGapMs: Int = 0

    private fun staleMs(): Long = maxOf(STALE_MS, expectedFrameGapMs.toLong() * 2L + 500L)

    @Volatile
    var latest: Frame? = null
        private set

    /** Developer mode only. Attaching a recorder does not request any images. */
    @Volatile internal var recorder: GuideFrameRecorder? = null

    // A stream can change without resetting latest. Never keep a camera handle or UVC buffers here.
    @Volatile private var captureSource: Any? = null

    internal fun canCapture(target: GuideFrameRecorder): Boolean =
        recorder === target && captureSource != null && !remoteStopped && isCameraFresh()

    private fun invalidateCaptureSource() {
        captureSource = null
        recorder?.cancel()
    }

    /** 比较两个 UVC 档位的星场时只使用正式发布的亮场。视频流不能沿用长曝光相机的超时。 */
    internal fun latestUvcForSampling(): Frame? = synchronized(uvcLock) {
        samplingFrameLocked(System.currentTimeMillis())
    }

    private fun samplingFrameLocked(nowMs: Long): Frame? = latest?.takeIf {
        captureSource != null && !collectingDark && !remoteStopped && !publishPaused &&
            it.uvcSamples > 0 && nowMs - it.timestampMs in 0L..2_000L
    }

    @Volatile
    var consumerActive: Boolean = false

    /**
     * 暂停发布新帧（导星脉冲期间用）：相机回调照常收帧、统计照常记，但不更新 latest/seq/onNewFrame。
     *
     * PHD2 的导星时序是「曝光 → 测量 → 脉冲 → 下一帧曝光」，脉冲只发生在两次曝光之间，
     * 绝不和一帧正在进行的曝光重叠（否则下一帧星点拖影、质心被平均掉）。
     * 手机端相机是连续推流的，所以脉冲期间先暂停发布，等脉冲走完+机械稳定后再恢复；
     * 导星引擎恢复后重新取基准序号，下一帧一定是在脉冲结束后才开始曝光的新帧。
     */
    @Volatile
    var publishPaused: Boolean = false
        private set(value) {
            synchronized(uvcLock) {
                if (field != value) {
                    uvcEpoch = Any()
                    val exposure = frameGate?.continuousExposureMs ?: 0L
                    postPulse = if (!value && exposure > 0) PostPulseExposure(System.nanoTime(), exposure) else null
                }
                field = value
            }
        }

    fun pausePublishing() { publishPaused = true }

    fun resumePublishing() { publishPaused = false }

    // stop_capture 的停采独立于脉冲闸门。导星任务退出时 forceResume 不能将其误打开。
    @Volatile var remoteStopped = false
        private set
    private var stoppedSource: FrameGate? = null

    @Synchronized
    fun stopRemoteCapture() {
        if (remoteStopped) return
        val source = synchronized(uvcLock) {
            remoteStopped = true
            invalidateCaptureSource()
            uvcEpoch = Any()
            latest = null
            lastFrameAt = 0
            frameGate
        }
        // 连续流相机只停应用取帧，不能用中断拉流的方式模拟硬停采。
        if (source != null && source.continuousExposureMs <= 0 &&
            runCatching { source.stopCapture() }.getOrDefault(false)) {
            synchronized(uvcLock) {
                if (source === frameGate && remoteStopped) stoppedSource = source
            }
        }
    }

    @Synchronized
    fun resumeRemoteCapture(): Boolean {
        if (!remoteStopped) return true
        val source = synchronized(uvcLock) { stoppedSource }
        if (source != null && source === frameGate && !runCatching { source.startCapture() }.getOrDefault(false))
            return false
        synchronized(uvcLock) {
            clearRemoteStop()
            lastPushMs = 0L
            uvcEpoch = Any()
        }
        return true
    }

    private fun clearRemoteStop() {
        remoteStopped = false
        stoppedSource = null
    }

    // ---------------- 硬停采/重启（PHD2：停采 → 脉冲 → 重启采集 → 丢旧帧）

    /** 当前相机源注册的硬停采闸门；null = 只能走软件闸门（UVC / QHY / Camera2 等） */
    @Volatile
    var frameGate: FrameGate? = null
        private set

    /** 本次脉冲是否已确认硬停采（true 时 restartCaptureAfterPulse 必须重启相机源） */
    @Volatile
    private var captureStoppedForPulse: Boolean = false

    /** 最近一次硬停采/重启的结果说明（诊断用：走了哪条路、有没有重启失败） */
    @Volatile
    var lastGateNote: String = ""
        private set

    /** 相机源启动采集成功后注册硬停采闸门（演示相机 / 天文 SDK 相机） */
    fun setFrameGate(g: FrameGate) {
        synchronized(uvcLock) {
            if (frameGate !== g) {
                invalidateCaptureSource()
                clearRemoteStop()
                exposureChange = null
            }
            postPulse = null
            frameGate = g
        }
    }

    /** 相机源关闭时注销；只清自己注册的那一个，避免误清新的相机源 */
    fun clearFrameGate(g: FrameGate) {
        synchronized(uvcLock) {
            if (frameGate === g) {
                invalidateCaptureSource()
                clearRemoteStop()
                frameGate = null
                postPulse = null
                exposureChange = null
            }
        }
    }

    /**
     * 脉冲前停采：先关软件发布闸门（任何情况下都生效），再请相机源真正停采并确认。
     *
     * @return true = 已确认硬停采（传感器不再曝光，脉冲结束后会重启采集）；
     *         false = 没有闸门或停采失败，脉冲期间由软件闸门兜底（不发布新帧）
     */
    @Synchronized
    fun stopCaptureForPulse(): Boolean {
        publishPaused = true
        val g = frameGate
        if (g == null) {
            captureStoppedForPulse = false
            lastGateNote = "软闸门（相机源未接硬停采）"
            return false
        }
        if (g.continuousExposureMs > 0) {
            captureStoppedForPulse = false
            lastGateNote = "${g.label} 连续采集，修正期间仅预览，停稳后等待完整曝光"
            return false
        }
        val ok = runCatching { g.stopCapture() }.getOrDefault(false)
        captureStoppedForPulse = ok
        lastGateNote = if (ok) "硬停采已确认：${g.label}" else "软闸门（${g.label} 停采失败/不支持）"
        return ok
    }

    /**
     * 脉冲结束（含稳定等待）后重启采集并恢复发布。
     * 之前若硬停采成功，这里会重启相机源；重启后到达的旧帧由相机源丢弃，发布闸门要等重启指令发出后才打开。
     *
     * @return true = 硬停采链路正常（无需重启，或重启成功）；false = 重启失败（已写进 [lastError]）
     */
    @Synchronized
    fun restartCaptureAfterPulse(): Boolean {
        val needRestart = captureStoppedForPulse
        captureStoppedForPulse = false
        var ok = true
        if (needRestart) {
            val g = frameGate
            ok = g != null && runCatching { g.startCapture() }.getOrDefault(false)
            if (!ok) {
                val msg = "${g?.label ?: "相机"} 停采后重启采集失败，请检查 USB 线/供电（必要时重连相机）"
                lastError = msg
                lastGateNote = "重启失败：${g?.label ?: "相机"}"
            } else {
                lastGateNote = "已重启采集：${g?.label ?: "相机"}"
            }
        }
        publishPaused = false
        return ok
    }

    /**
     * 强制回到「采集 + 发布」状态（导星停止/异常/切换页面兜底）：
     * 不管当前是硬停采中还是软件暂停中，都必须把相机源拉回来并打开发布闸门，不能把画面冻死。
     */
    @Synchronized
    fun forceResume() {
        if (captureStoppedForPulse) {
            restartCaptureAfterPulse()
        }
        captureStoppedForPulse = false
        publishPaused = false
    }

    /** 单测用：清掉推送节流时间，让下一次 push 立刻生效 */
    internal fun resetPushThrottleForTest() {
        lastPushMs = 0L
    }

    /** 单测用：清掉闸门与暂停状态（不触碰相机源） */
    internal fun resetGateStateForTest() {
        invalidateCaptureSource()
        clearRemoteStop()
        frameGate = null
        postPulse = null
        exposureChange = null
        expectedFrameGapMs = 0
        captureStoppedForPulse = false
        publishPaused = false
        lastPushMs = 0L
        latest = null
        lastFrameAt = 0
        lastError = null
        lastGateNote = ""
    }

    @Volatile
    var lastFrameAt: Long = 0L
        private set

    @Volatile
    var lastError: String? = null

    /**
     * 有新帧发布时回调（在相机线程上调用，UI 侧要自己切线程）。
     * 界面用它把「我们真正拿到的这一帧」画出来，而不是让 UVC 的实时预览一直滚 30fps ——
     * 这样设了 5 秒曝光，画面就真的 5 秒换一张（PHD2 也是显示它抓下来的帧）。
     */
    @Volatile
    var onNewFrame: ((Frame) -> Unit)? = null

    /** 仅用于显示，不能用于选星、测量或更新 latest。 */
    @Volatile
    var onPreviewOnly: ((Frame) -> Unit)? = null

    /** 预处理同时获得两个像素平面。采集暗场时旁路，预览和导星消费相同的结果。 */
    @Volatile
    var framePreprocess: ((Frame) -> Frame)? = null

    private var seq = 0L
    private var lastPushMs = 0L

    // ---------------- 相机到帧统计（诊断用，统计的是「相机真的送来多少帧」，不受下面 4fps 节流影响）

    /** 相机实测：平均间隔、抖动、最长间隔、帧尺寸 */
    data class Stats(
        val fps: Double,
        val avgMs: Double,
        val maxMs: Long,
        val width: Int,
        val height: Int,
        val frames: Long,
    )

    @Volatile
    private var arriveLastMs = 0L
    @Volatile
    private var arriveEmaMs = 0.0
    @Volatile
    private var arriveMaxMs = 0L
    @Volatile
    private var arriveCount = 0L
    @Volatile
    private var lastWidth = 0
    @Volatile
    private var lastHeight = 0

    fun stats(): Stats {
        val fps = if (arriveEmaMs > 0.5) 1000.0 / arriveEmaMs else 0.0
        return Stats(fps, arriveEmaMs, arriveMaxMs, lastWidth, lastHeight, arriveCount)
    }

    fun resetStats() {
        arriveLastMs = 0L
        arriveEmaMs = 0.0
        arriveMaxMs = 0L
        arriveCount = 0L
    }

    fun push(
        data: ByteArray, width: Int, height: Int, lsbScale: Double = 256.0,
        wide: ShortArray? = null, wideBits: Int = 0,
        darkSource: String = "",
        sourceWide: ShortArray? = null,
        active: () -> Boolean = { true },
    ) {
        if (width <= 0 || height <= 0 || !active()) return
        val gate = frameGate
        val epoch = uvcEpoch
        val now = System.currentTimeMillis()
        recordArrival(width, height, now)
        val exposure = gate?.continuousExposureMs ?: 0L
        if (remoteStopped || (publishPaused && exposure == 0L) || now - lastPushMs < minIntervalMs) return
        lastPushMs = now
        val arrivedNs = System.nanoTime()
        // 切换档位的旧帧在扣暗场前就要丢弃，连续采集的预览分支也不能显示它。
        if (exposureChange != null) synchronized(uvcLock) {
            if (epoch !== uvcEpoch || gate !== frameGate ||
                exposureChange?.gate?.ready(arrivedNs, exposure) == false) return
        }
        val raw = Frame(data, width, height, now, 0L, lsbScale, wide = wide, wideBits = wideBits,
            darkSource = darkSource, sourceWide = sourceWide)
        val processed = if (collectingDark) raw else framePreprocess?.invoke(raw) ?: raw
        // 相机可能复用亮度缓冲。已扣暗场的亮度平面由预处理独占，无需再次拷贝。
        val pixels = if (processed.data === data) data.copyOf() else processed.data
        val source = if (processed.sourceLuma === data) data.copyOf(width * height) else processed.sourceLuma
        val request = recorder?.activeRequest
        val published = synchronized(uvcLock) {
            if (epoch !== uvcEpoch || gate !== frameGate || !active()) return
            if (publishPaused || postPulse?.ready(arrivedNs, exposure) == false) {
                if (exposure > 0L) onPreviewOnly?.invoke(processed.copy(data = pixels, sourceLuma = source, seq = seq))
                return
            }
            postPulse = null
            publish(processed.copy(data = pixels, sourceLuma = source, seq = ++seq)).also {
                exposureChange = null
            }
        }
        // Copy outside the publication lock but before the producer can reuse its buffers.
        request?.capture(raw, processed, published.seq)
    }

    private val uvcWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "uvc-denoise").apply { isDaemon = true }
    }

    /** 一个流一个累积器。空间滤波移出 USB 回调，处理不完就跳过，禁止排队回放旧帧。 */
    internal class UvcInput(private val worker: Executor = uvcWorker, private val darkSource: String = "") {
        private val average = UvcAverage()
        private val busy = AtomicBoolean()
        private val streamId = Any()

        /** A delayed close from the previous device must not cancel the replacement's request. */
        fun detach() = synchronized(uvcLock) {
            if (captureSource === streamId) invalidateCaptureSource()
        }

        /** 在 detach/reset 前调用。UvcAverage 已将像素复制到独立数组，切流后可继续只读。 */
        fun snapshotForModeChange(width: Int, height: Int, nowMs: Long = System.currentTimeMillis()): Frame? =
            synchronized(uvcLock) {
                if (captureSource !== streamId) return@synchronized null
                samplingFrameLocked(nowMs)?.takeIf {
                    it.darkSource == darkSource && it.width == width && it.height == height
                }
            }

        fun push(data: ByteArray, width: Int, height: Int, active: () -> Boolean) {
            val now = System.currentTimeMillis()
            val epoch = uvcEpoch
            if (!active()) return
            recordArrival(width, height, now)
            if (remoteStopped || publishPaused) return
            val options = denoise
            val raw = collectingDark
            val sample = average.offer(data, width, height, now, minIntervalMs,
                if (raw) 1 else options.frames, epoch) ?: return
            if (!busy.compareAndSet(false, true)) return
            worker.execute {
                try {
                    if (epoch !== uvcEpoch || !active()) return@execute
                    val frame = Frame(sample.luma, width, height, now, 0L, uvcSamples = sample.frames,
                        darkSource = darkSource)
                    val corrected = if (raw) frame else framePreprocess?.invoke(frame) ?: frame
                    val pixels = if (raw) sample.luma else UvcSpatialFilter.apply(corrected.data, width, height, options)
                    val request = recorder?.activeRequest
                    val published = synchronized(uvcLock) {
                        // 脉冲、切流或拍暗场可能发生在滤波过程中，不能把旧图交给下一次测量。
                        if (epoch !== uvcEpoch || publishPaused || !active()) return@execute
                        publish(corrected.copy(data = pixels, seq = ++seq,
                            sourceLuma = corrected.sourceLuma ?: sample.luma.takeIf { !raw && options.median }), streamId)
                    }
                    request?.capture(frame, published, published.seq)
                } finally {
                    busy.set(false)
                }
            }
        }
    }

    private fun recordArrival(width: Int, height: Int, now: Long) {
        // 先记到达间隔（送帧速率 = 相机真正跑出来的帧率），再做限频
        arriveCount++
        lastWidth = width
        lastHeight = height
        if (arriveLastMs > 0) {
            val dt = now - arriveLastMs
            if (dt in 1..10_000) {
                arriveEmaMs = if (arriveEmaMs <= 0.0) dt.toDouble() else arriveEmaMs * 0.85 + dt * 0.15
                if (dt > arriveMaxMs) arriveMaxMs = dt.toLong()
            } else if (dt > 10_000) {
                // 中间断过（拔线/重开），重新起算
                arriveEmaMs = 0.0
                arriveMaxMs = 0
            }
        }
        arriveLastMs = now
    }

    private fun publish(f: Frame, source: Any = f.darkSource): Frame {
        if (captureSource != source) invalidateCaptureSource()
        latest = f
        lastFrameAt = f.timestampMs
        captureSource = source
        onNewFrame?.invoke(f)
        return f
    }

    fun isCameraFresh(): Boolean = System.currentTimeMillis() - lastFrameAt < staleMs()

    /** 图谱在脉冲和稳定等待期间照常取帧，但这些帧不参与导星。 */
    fun isStreamFresh(): Boolean = System.currentTimeMillis() - arriveLastMs < staleMs()

    fun frameWaitMs(defaultMs: Long): Long {
        val exposure = frameGate?.continuousExposureMs ?: 0L
        val transition = exposureChange?.let { (it.deadline - System.nanoTime()) / 1_000_000L } ?: 0L
        return maxOf(defaultMs, transition, if (exposure > 0) 2 * exposure + 1_500L else 0L)
    }

    fun reset() {
        synchronized(uvcLock) {
            invalidateCaptureSource()
            clearRemoteStop()
            uvcEpoch = Any()
            postPulse = null
            exposureChange = null
            latest = null
            lastFrameAt = 0
            lastPushMs = 0
            resetStats()
        }
    }
}
