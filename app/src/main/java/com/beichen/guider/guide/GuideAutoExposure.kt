package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.roundToInt

/** 范围与相机设置均以毫秒计。目标高于默认检星门槛 6，给视宁度波动留余量。 */
internal data class GuideExposureOptions(val minMs: Int = 1000, val maxMs: Int = 5000, val target: Double = 10.0) {
    companion object {
        // 数字键盘只接受小数点，避免系统语言将 1.005 秒格式化为 1,005。
        fun secondsText(ms: Int) = (ms / 1000.0).toString().removeSuffix(".0")

        fun milliseconds(seconds: Double) = (seconds.coerceIn(0.01, 30.0) * 1000).roundToInt()

        fun parse(min: String, max: String, snr: String): GuideExposureOptions? {
            fun ms(s: String) = s.toDoubleOrNull()?.takeIf { it in 0.01..30.0 }?.let(::milliseconds)
            val lower = ms(min) ?: return null
            val upper = ms(max) ?: return null
            val target = snr.toDoubleOrNull()?.takeIf { it in 1.0..500.0 } ?: return null
            return if (lower <= upper) GuideExposureOptions(lower, upper, target) else null
        }
    }

    /** PHD2 myframe.cpp AdjustAutoExposure。削顶时 SNR 已不可靠，优先缩短曝光。 */
    fun request(current: Int, snr: Double, saturated: Boolean, camera: IntRange): Int {
        val low = maxOf(minMs, camera.first)
        val high = minOf(maxMs, camera.last)
        if (low > high || current <= 0) return current
        if (saturated) return minOf(current, (current / 2).coerceIn(low, high))
        if (!snr.isFinite() || snr < 0) return current
        if (snr < 1.0) return high
        val ratio = target / snr
        val gain = if (ratio > 1.0) 0.20 else 0.15
        return (current * (1 + gain * (ratio * ratio - 1))).roundToInt().coerceIn(low, high)
    }
}

/** 连续两帧同向才调整，忽略 3% 以内的微小波动。饱和时不等待第二次削顶。 */
internal class GuideExposureController {
    private var previous = 0
    private var direction = 0
    private val dark = DarkExposureController()
    fun reset() {
        direction = 0
        dark.reset()
    }

    fun next(options: GuideExposureOptions, camera: IntRange, ms: Int, snr: Double, saturated: Boolean,
             darkLevels: List<Int>? = null): Int? {
        if (darkLevels != null) {
            direction = 0
            return dark.next(options, camera, ms, snr, saturated, darkLevels)
        }
        dark.reset()
        val requested = options.request(ms, snr, saturated, camera)
        val sign = requested.compareTo(ms)
        val outside = ms !in options.minMs..options.maxMs || ms !in camera
        if (sign == 0 || (!outside && abs(requested - ms) < ms * 0.03)) {
            reset()
            return null
        }
        if (!saturated && (previous != ms || sign != direction)) {
            direction = sign
            previous = ms
            return null
        }
        reset()
        return requested
    }
}

/** 只为已连接的天文导星相机提供。null 表示条件变化未尝试，false 表示相机拒绝。 */
internal class GuideExposureCamera(
    val limits: IntRange,
    val ready: () -> Boolean = { true },
    val darkLevels: (com.beichen.guider.camera.FrameHub.Frame) -> List<Int> = { emptyList() },
    val filtersTransition: Boolean = false,
    val apply: suspend (oldMs: Int, newMs: Int) -> Boolean?,
)
