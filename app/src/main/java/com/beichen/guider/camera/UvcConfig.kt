package com.beichen.guider.camera

/** 主线程只替换快照。进入后台可保留已开始的观测，不能弹 USB 授权或擅自打开新设备。 */
internal data class UvcLifecycle(
    val selected: Boolean = false,
    val started: Boolean = false,
    val backgroundGuiding: Boolean = false,
    val deviceId: Int? = null,
) {
    fun owns(id: Int) = selected && deviceId == id
    val canOpen get() = selected && started
    val keepStream get() = selected && (started || backgroundGuiding)
}

/** 用户偏好与实际协商的流分开记录。自动档即使出的是 640×480，也仍然保存为自动。 */
internal data class UvcConfig(val width: Int, val height: Int, val mode: Int) {
    companion object {
        val AUTO = UvcConfig(0, 0, UvcFormats.AUTO)

        // libuvc 3.2.3 的 copyToSurface 在处理完余行后仍按原始高度每轮复制 8 行。
        // 高度不对齐时可能越界。yuyv2iyuv420SP 每次读写 4 个像素，没有处理尾部余数。
        fun safeSize(w: Int, h: Int) = w in 4..4096 && h in 8..4096 && w % 4 == 0 && h % 8 == 0
    }

    fun startup(interrupted: Boolean, legacySelection: Boolean): UvcConfig {
        val valid = (width == 0 && height == 0) || safeSize(width, height)
        return if (interrupted || legacySelection || !valid) AUTO else this
    }

    /** 有描述符时只试明示的组合。完全没有描述符时才允许探测常用档。 */
    fun candidates(mjpeg: List<Pair<Int, Int>>, yuyv: List<Pair<Int, Int>>): List<UvcStream> {
        val known = mjpeg.isNotEmpty() || yuyv.isNotEmpty()
        val mj = mjpeg.filter { safeSize(it.first, it.second) }
        val yy = yuyv.filter { safeSize(it.first, it.second) }
        val sizes = UvcFormats.sizesForMode(mode, mj, yy)
        val explicit = safeSize(width, height) && (!known || (width to height) in sizes)
        val target = if (explicit) width to height else CameraModes.pickAuto(sizes)
        val order = UvcFormats.frameTryOrder(mode)
        return order.flatMap { fmt ->
            val supported = if (fmt == UvcFormats.FRAME_MJPEG) mj else yy
            if (known && supported.isEmpty()) return@flatMap emptyList()
            val options = if (target != null && (!known || target in supported)) {
                UvcFormats.sizeCandidates(target.first, target.second, supported)
            } else UvcFormats.sizeCandidates(0, 0, supported)
            options.map { (w, h) ->
                val savedMode = if (UvcFormats.formatSatisfied(mode, fmt)) mode else UvcFormats.AUTO
                val saved = if (explicit && w == width && h == height) copy(mode = savedMode)
                    else UvcConfig(0, 0, savedMode)
                UvcStream(w, h, fmt, saved)
            }
        }.sortedByDescending { (it.width to it.height) == target }
    }
}

internal data class UvcStream(val width: Int, val height: Int, val format: Int, val config: UvcConfig) {
    val bytes = width * height * 3 / 2
    val key = key(width, height, format)
    companion object {
        fun key(width: Int, height: Int, format: Int) = "${width}x${height}:$format"
    }

    fun fixedConfig() = UvcConfig(width, height,
        if (format == UvcFormats.FRAME_MJPEG) UvcFormats.MJPEG else UvcFormats.YUYV)

    fun sameStream(other: UvcStream) =
        width == other.width && height == other.height && format == other.format
}

/** 首次打开失败仅回退一次。切换失败优先恢复已经验证的实际尺寸和格式。 */
internal class UvcAttempt(
    val request: UvcConfig,
    private val previous: UvcStream? = null,
    private val recovering: Boolean = false,
    val interrupted: Set<String> = emptySet(),
    private val mainCamera: Boolean = false,
) {
    fun candidates(mjpeg: List<Pair<Int, Int>>, yuyv: List<Pair<Int, Int>>): List<UvcStream> {
        if (recovering && previous != null) return listOf(previous)
        // 主相机首次连接优先在 1080p 范围内选细节较多的档位，保留导星的小画幅默认值。
        if (mainCamera && request == UvcConfig.AUTO && interrupted.isEmpty()) {
            val size = (mjpeg + yuyv).filter { (w, h) ->
                UvcConfig.safeSize(w, h) && w <= 1920 && h <= 1080
            }.maxByOrNull { (w, h) -> w * h }
            if (size != null) return UvcConfig(size.first, size.second, UvcFormats.AUTO).candidates(mjpeg, yuyv)
        }
        if (interrupted.isEmpty()) return request.candidates(mjpeg, yuyv)

        // 自动档也可能选中上次导致进程退出的组合。先剔除，再按剩余描述符挑档。
        val known = mjpeg.isNotEmpty() || yuyv.isNotEmpty()
        val mj = mjpeg.filterNot { (w, h) -> UvcStream.key(w, h, UvcFormats.FRAME_MJPEG) in interrupted }
        val yy = yuyv.filterNot { (w, h) -> UvcStream.key(w, h, UvcFormats.FRAME_YUYV) in interrupted }
        if (known && mj.isEmpty() && yy.isEmpty()) return emptyList()
        return request.candidates(mj, yy).filterNot { it.key in interrupted }
            // 锁定真正恢复出帧的组合，防止下次自动选择又回到异常档。
            .map { it.copy(config = it.fixedConfig()) }
    }

    fun fallback(): UvcAttempt? = when {
        recovering -> null
        previous != null -> UvcAttempt(previous.config, previous, recovering = true)
        request != UvcConfig.AUTO || mainCamera && interrupted.isEmpty() ->
            UvcAttempt(UvcConfig.AUTO, recovering = true, interrupted = interrupted)
        else -> null
    }
}

/** 每次启动都创建独立的回调和计数器。只有本次流连续交付完整帧才确认配置。 */
internal class UvcTrial(val stream: UvcStream, val source: String = "") {
    val input by lazy { FrameHub.UvcInput(darkSource = source) }
    // 原生回调串行复用，仅取亮度，平均器在本次回调内完成读取。
    val luma by lazy(LazyThreadSafetyMode.NONE) { ByteArray(stream.width * stream.height) }
    // 仅 worker 访问；未验证时连续点选只执行最后一档。
    var pendingRequest: UvcConfig? = null

    // 原始回调时间独立于导星间隔、多帧平均和脉冲停发。常规 UVC 以视频帧率连续回调。
    @Volatile private var lastRawMs = -1L
    @Volatile var validatingResume = false

    fun stalled(nowMs: Long): Boolean {
        val last = lastRawMs
        return last >= 0 && nowMs - last >= 8_000L
    }

    fun recordRaw(nowMs: Long): Boolean {
        val resumed = stalled(nowMs)
        lastRawMs = nowMs
        return resumed
    }

    // 仅本次流的 native 回调线程访问。
    private var frames = 0
    fun acceptFrame(bytes: Int): Boolean {
        if (frames == 3) return false
        if (bytes != stream.bytes) {
            frames = 0
            return false
        }
        return ++frames == 3
    }
}
