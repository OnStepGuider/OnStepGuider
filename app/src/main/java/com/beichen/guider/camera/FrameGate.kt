package com.beichen.guider.camera

/**
 * 相机硬停采/重启闸门：对应 PHD2 脉冲时序里的「停采 → 发脉冲 → 重启采集 → 丢弃旧帧」。
 *
 * PHD2 每次脉冲都发生在两次曝光之间：相机停采后传感器不再曝光，短脉冲期间不会把
 * 正在读出的星点糊成拖影，脉冲结束后才重新开始一帧新曝光。手机端相机大多是连续推流，
 * 仅靠 [FrameHub.pausePublishing] 的软件闸门只能保证「暂停期间不发布」，传感器其实还在曝光；
 * 支持硬停采的相机源（天文 SDK 相机、演示相机）注册本接口后，脉冲期间会真正停采。
 *
 * 约定：
 * - [stopCapture] 返回 true 才代表已确认停采，调用方随后必须调用 [startCapture]；
 * - 返回 false 表示本相机源不支持或停采失败，此时相机源必须保证采集仍在正常运行，
 *   调用方退回软件闸门（暂停发布）兜底，也不会再调 [startCapture]；
 * - [startCapture] 重启后，相机源自己必须把「重启前就已经在曝光/缓冲里的旧帧」丢掉，
 *   保证恢复发布后拿到的第一帧是在重启之后才开始曝光的新帧。
 */
interface FrameGate {
    /** 日志/报错里用的相机源名字（如 "ZWO"、"演示相机"） */
    val label: String

    /** 大于 0 时保持连续取帧。只给预览显示跨越脉冲的曝光，测量必须等下一次完整曝光。 */
    val continuousExposureMs: Long get() = 0L

    /** 停止采集并确认（停流 + 采集线程退出/失效）。true=已停采；false=未停（采集保持原样） */
    fun stopCapture(): Boolean

    /** 重启采集（仅在 [stopCapture] 返回 true 后调用）。true=已重新开始出帧 */
    fun startCapture(): Boolean
}

/** 稳定结束时传感器可能还在曝光。先舍弃在途帧，再确认留足一次完整曝光的时间。 */
internal class PostPulseExposure(private val resumedNs: Long, private val exposureMs: Long) {
    private var first = true

    fun ready(nowNs: Long, currentExposureMs: Long): Boolean {
        if (first) {
            first = false
            return false
        }
        return nowNs - resumedNs >= maxOf(exposureMs, currentExposureMs) * 1_000_000L
    }
}

/** 硬停采相关的纯计算常量（抽出来方便单测，不依赖 Android） */
object PulseCapture {
    /**
     * 重启采集后多久以内到达的帧一律当旧帧丢弃。
     *
     * 重启后的第一帧新曝光至少要等完整曝光时长才会到；而停采前就卡在 SDK/USB 缓冲里的
     * 残留帧几乎立刻就被取出来。取曝光时长的一半（夹在 10–100ms）当分界：
     * - 20ms 短曝光：10ms 内到的一律丢，新帧约 20ms 到，不受影响；
     * - 2s 长曝光：100ms 内到的是残留帧，新帧约 2s 才到，全部保留。
     */
    fun staleWindowMs(exposureUs: Long): Long =
        (exposureUs.coerceAtLeast(0L) / 1000L / 2L).coerceIn(10L, 100L)
}
