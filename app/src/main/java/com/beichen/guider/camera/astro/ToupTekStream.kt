package com.beichen.guider.camera.astro

/** 同一条取帧线程负责恢复采集。普通等待按实际耗时累计，不按 SDK 返回次数计。 */
internal class ToupTekStream(
    private val nowMs: () -> Long,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    companion object {
        const val DISCONNECTED = -4 // nativeWaitGrey8 收到 TOUPCAM_EVENT_DISCONNECTED
        const val POLL_MS = 250
        const val MAX_RESTARTS = 2
    }

    @Volatile var recovering = false
        private set

    /** 主动关闭返回 null，永久故障返回需要提示用户的原因。 */
    /**
     * @param accept 重启恢复后首帧的准入检查（false = 这帧不要，继续等下一帧完整曝光）。
     *        用于丢掉重启后偶尔出现的残帧/发黑帧，避免预览忽然黑一下。
     */
    fun run(
        active: () -> Boolean,
        exposureMs: () -> Long,
        pull: () -> Int,
        restart: () -> Boolean,
        publish: () -> Unit,
        notice: (String) -> Unit,
        accept: () -> Boolean = { true },
    ): String? {
        var since = nowMs()
        var lastExposure = exposureMs()
        var failures = 0
        var attempts = 0
        while (active()) {
            val result = pull()
            if (!active()) break
            val now = nowMs()
            val exposure = exposureMs()
            if (lastExposure != exposure) {
                since = now
                lastExposure = exposure
            }
            val elapsed = now - since
            when {
                result == DISCONNECTED -> return "ToupTek 已断开，请检查 USB 连接和供电"
                result in -3..-1 -> return "ToupTek 图像缓冲区或尺寸异常（$result）"
                result > 0 -> {
                    // 拉流重启时，过早返回的是上次采集留下的缓存图。
                    if (recovering && elapsed < exposure) continue
                    if (recovering && !accept()) continue
                    if (recovering) notice("ToupTek 已恢复出帧，重启后等待 ${elapsed} ms")
                    recovering = false
                    since = now
                    failures = 0
                    attempts = 0
                    publish()
                    continue
                }
                result < 0 -> failures++
            }
            if (failures < 3 && elapsed < maxOf(4_000L, 2 * exposure + 1_500L)) {
                // 某些 SDK 会立即报告 E_PENDING 或 I/O 错误，避免空转。
                pause(if (result < 0) 100L else 5L)
                continue
            }
            val reason = if (result < 0) "取帧失败 0x%08X".format(result) else "${elapsed} ms 未出帧"
            if (attempts >= MAX_RESTARTS) {
                return "ToupTek $reason，已尝试恢复 $attempts 次，请检查供电并重新连接"
            }
            recovering = true
            attempts++
            notice("ToupTek $reason，曝光 ${exposure} ms，正在恢复采集（$attempts/$MAX_RESTARTS）")
            if (!active()) break
            if (!restart()) return if (active()) "ToupTek 无法恢复采集，请检查 USB 连接和供电" else null
            since = nowMs()
            failures = 0
        }
        return null
    }
}
