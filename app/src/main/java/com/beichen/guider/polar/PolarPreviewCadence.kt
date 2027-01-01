package com.beichen.guider.polar

/** 只给空闲的 UVC 预览限速。使用单调时钟，掉帧后直接取最新画面，不追赶漏掉的周期。 */
internal class PolarPreviewCadence {
    private var periodMs = 0
    private var nextMs = 0L

    /** 首帧立即显示。确认新间隔后从头计时。传 0 可随时切到解算帧或其他相机。 */
    fun remainingMs(nowMs: Long, intervalMs: Int): Long {
        if (periodMs != intervalMs) {
            nextMs = if (periodMs == 0 || intervalMs == 0) 0L else nowMs + intervalMs
            periodMs = intervalMs
        }
        return (nextMs - nowMs).coerceAtLeast(0L)
    }

    fun presented(nowMs: Long) {
        nextMs = if (periodMs > 0) nowMs + periodMs else 0L
    }
}
