package com.beichen.guider.camera.astro

/**
 * 图谱相机「软件触发」取帧状态机：每次单独触发一条曝光（`TOUPCAM_OPTION_TRIGGER = 1`）。
 *
 * 为什么不用连续视频流：实测图谱相机在视频模式下会成段随机“卡死”（SDK 调用仍返回成功，
 * 但不再有帧到达）；同一句柄上 Stop/Start 重启流还容易再次触发卡死，长曝光下 Stop 还会阻塞
 * 约 5 秒。触发模式下曝光之间没有流在跑，实测几乎不卡。卡住时先原地重触发，再不行才重启流，
 * 仍不行就返回原因由调用方退回连续视频模式（兜底，不让相机彻底不出图）。
 *
 * 与 [ToupTekStream] 一样，同一条取帧线程驱动；本类只做时序决策，不直接碰 SDK。
 */
internal class ToupTekTriggerStream(
    private val nowMs: () -> Long,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    companion object {
        const val POLL_MS = 250

        /** nativeWaitGrey8：TOUPCAM_EVENT_TRIGGERFAIL / TRIGGER_FAIL */
        const val TRIGGER_FAILED = -5

        /** 一帧没等到的余量（读出 + 传输 + SDK 调度） */
        const val SETTLE_MS = 1_200L

        /** 漏一帧后先原地重触发几次，再考虑重启采集流 */
        const val RETRY_BEFORE_RESTART = 1

        /** 重启采集流仍不出帧就停下，交给调用方退回连续视频模式 */
        const val MAX_RESTARTS = 1

        /** 触发后远早于曝光结束冒出来的帧，最多丢几次就按正常帧收下，避免死循环 */
        private const val MAX_EARLY_REJECTS = 8
    }

    @Volatile
    var recovering = false
        private set

    /**
     * 主动关闭返回 null；无法在触发模式下恢复时返回原因（调用方据此退回连续视频模式）。
     */
    fun run(
        active: () -> Boolean,
        exposureMs: () -> Long,
        trigger: () -> Boolean,
        cancelTrigger: () -> Unit = {},
        pull: () -> Int,
        restartStream: () -> Boolean,
        publish: () -> Unit,
        notice: (String) -> Unit,
        accept: () -> Boolean = { true },
    ): String? {
        var misses = 0
        var restarts = 0
        while (active()) {
            val exposure = exposureMs()
            val triggeredAt = nowMs()
            val trigOk = trigger()
            var got = false
            var triggerFailed = !trigOk
            var earlyRejects = 0

            if (trigOk) {
                val deadline = triggeredAt + exposure + SETTLE_MS
                while (active()) {
                    val r = pull()
                    if (!active()) break
                    val now = nowMs()
                    when {
                        r == ToupTekStream.DISCONNECTED ->
                            return "ToupTek 已断开，请检查 USB 连接和供电"
                        r in -3..-1 ->
                            return "ToupTek 图像缓冲区或尺寸异常（$r）"
                        r > 0 -> {
                            val elapsed = now - triggeredAt
                            // 触发后远早于曝光结束就返回的，是上一轮残留在 SDK 队列里的旧帧
                            if (elapsed * 2 < exposure && earlyRejects < MAX_EARLY_REJECTS) {
                                earlyRejects++
                                pause(5)
                                continue
                            }
                            if (recovering && !accept()) {
                                // 重启/重试后的首帧明显发黑：当这次没出帧，下一轮重新触发
                                cancelTrigger()
                                break
                            }
                            got = true
                            break
                        }
                        r == TRIGGER_FAILED -> {
                            triggerFailed = true
                            break
                        }
                        now >= deadline -> break
                        else -> pause(if (r < 0) 30L else 5L)
                    }
                }
            }
            if (!active()) break

            if (got) {
                if (recovering) notice("ToupTek 触发取帧已恢复")
                recovering = false
                misses = 0
                restarts = 0
                publish()
                continue
            }

            misses++
            recovering = true
            val waited = nowMs() - triggeredAt
            val reason = when {
                triggerFailed -> "触发失败"
                earlyRejects > 0 && waited < exposure + SETTLE_MS -> "残帧已丢弃"
                else -> "${waited} ms 未出帧"
            }
            if (misses <= RETRY_BEFORE_RESTART) {
                notice("ToupTek $reason，重试触发（第 $misses 次）")
                cancelTrigger()
                pause(if (triggerFailed) 50L else 5L)
                continue
            }
            if (restarts >= MAX_RESTARTS) {
                return "ToupTek $reason（已重试 $misses 次并重启采集流 $restarts 次）"
            }
            restarts++
            notice("ToupTek $reason，正在重启触发采集（$restarts/$MAX_RESTARTS）")
            if (!active()) break
            if (!restartStream()) {
                return if (active()) "ToupTek 重启采集失败，请检查 USB 连接和供电" else null
            }
            misses = 0
            pause(50)
        }
        return null
    }
}
