package com.beichen.guider.camera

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
        minIntervalMs = exposureMs.coerceIn(100, 250)
    }

    /** 相机出帧的预期间隔（0 = 按当前限频算） */
    @Volatile
    var expectedFrameGapMs: Int = 0

    private fun staleMs(): Long = maxOf(STALE_MS, expectedFrameGapMs.toLong() * 2L + 500L)

    @Volatile
    var latest: Frame? = null
        private set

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

    fun pausePublishing() { publishPaused = true }

    fun resumePublishing() { publishPaused = false }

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

    /**
     * 帧预处理钩子（暗场减法）：相机送来的原始帧在入 latest/onNewFrame 之前先过一遍。
     * 返回处理后的 data；由导星页在启用暗场时注入。签名 (data,w,h)->data。
     */
    @Volatile
    var framePreprocess: ((ByteArray, Int, Int) -> ByteArray)? = null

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

    fun push(data: ByteArray, width: Int, height: Int, lsbScale: Double = 256.0) {
        if (width <= 0 || height <= 0) return
        val now = System.currentTimeMillis()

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

        // 脉冲/校准等待期间不发布新帧：恢复后下一帧（相机 ≤33ms 内会送来新帧）才是脉冲之后的新曝光。
        // 放在 minIntervalMs 判断之前，这样恢复发布的瞬间不会被旧节流时间挡住。
        if (publishPaused) return

        // 与旧版「叠加」不同：这里永远是单帧直出，不跨帧累积（累积会在星点移动时叠出鬼影，用户已否决）
        if (now - lastPushMs < minIntervalMs) return
        lastPushMs = now
        seq++
        // 暗场减法：在帧入库前处理，保证 latest / onNewFrame / 检星拿到的是同一份「减暗场后」的帧。
        val processed = framePreprocess?.invoke(data, width, height) ?: data
        val f = Frame(processed.copyOf(), width, height, now, seq, lsbScale)
        latest = f
        lastFrameAt = now
        onNewFrame?.invoke(f)
    }

    fun isCameraFresh(): Boolean = System.currentTimeMillis() - lastFrameAt < staleMs()

    fun reset() {
        latest = null
        lastFrameAt = 0
        resetStats()
    }
}
