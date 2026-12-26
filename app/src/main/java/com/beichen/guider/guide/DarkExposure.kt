package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 批量采集按实际毫秒排序。同一档或相差 1 ms 会互相匹配，禁止重复采集。 */
internal object DarkExposurePlan {
    private val seconds = Regex("""(?:[0-9]+(?:\.[0-9]{1,3})?|\.[0-9]{1,3})""")
    private val separator = Regex("""\s*[,，;；、]\s*|\s+""")

    fun parseSeconds(text: String, limits: IntRange): List<Int> {
        val values = text.trim().split(separator).map {
            require(seconds.matches(it)) { "请输入秒数，最多保留三位小数，多档用逗号或空格分隔" }
            (it.toDouble() * 1000).roundToInt()
        }
        return validate(values, limits)
    }

    fun validate(milliseconds: List<Int>, limits: IntRange): List<Int> {
        require(milliseconds.size in 1..12) { "每次请选择 1–12 个曝光档" }
        val range = maxOf(10, limits.first)..minOf(30_000, limits.last)
        require(!range.isEmpty()) { "相机没有可用的曝光范围" }
        val sorted = milliseconds.sorted()
        require(sorted.all { it in range }) { "曝光须在 ${range.first}–${range.last} 毫秒内" }
        require(sorted.zipWithNext().all { (a, b) -> b - a > 1 }) { "请去掉重复或仅相差 1 毫秒的曝光档" }
        return sorted
    }
}

/**
 * PHD2 依据 SNR 比值的平方估计理想曝光。档位稀疏时，若先平滑再四舍五入，
 * 请求可能一直落回原档。因此直接在对数曝光上选最近档，加滞回并要求连续两次确认。
 * 与 PHD2 SelectDark 的向上取整不同，本控制器改变相机曝光，始终使用匹配档扣暗场。
 */
internal class DarkExposureController {
    private var previousMs = 0
    private var pending = 0
    private var clippedMs = Int.MAX_VALUE
    private var recoveredMs = 0
    private var signalAfterClip = 0.0

    fun reset() {
        pending = 0
        clippedMs = Int.MAX_VALUE
        recoveredMs = 0
        signalAfterClip = 0.0
    }

    fun next(options: GuideExposureOptions, camera: IntRange, ms: Int, snr: Double,
             saturated: Boolean, available: List<Int>): Int? {
        val range = maxOf(options.minMs, camera.first)..minOf(options.maxMs, camera.last)
        var levels = available.filter { it in range }
        if (ms <= 0 || levels.isEmpty() || !saturated && (!snr.isFinite() || snr < 0)) {
            reset()
            return null
        }
        if (saturated) {
            reset()
            clippedMs = ms
            // 过曝时 SNR 不可靠，尽量减半。没有更短的可用档时绝不反向增加。
            return levels.filter { it < ms }.minByOrNull { abs(it - ms / 2) }
        }
        if (clippedMs != Int.MAX_VALUE) {
            // 用首个恢复正常的档位作为上限，避免逐一重试紧挨着过曝档的其他高档。
            // SNR 按 sqrt(t) 归一化，信号下降 20% 以上、重新锁定或原档已正常才重试。
            val signal = snr / sqrt(ms.toDouble())
            if (ms >= clippedMs || signal < signalAfterClip * 0.8) reset()
            else {
                if (recoveredMs == 0) {
                    recoveredMs = ms
                    signalAfterClip = signal
                }
                levels = levels.filter { it <= recoveredMs }
                if (levels.isEmpty()) return null
            }
        }
        val ideal = if (snr < 1) range.last.toDouble() else {
            val ratio = options.target / snr
            (ms * ratio * ratio).coerceIn(range.first.toDouble(), range.last.toDouble())
        }
        val target = levels.minBy { abs(ln(it / ideal)) }
        // 已经匹配暗场时，理想曝光跨过两档间距的 60% 才切换。缺档时允许主动靠到最近档。
        val matched = ms in range && levels.any { abs(it - ms) <= 1 }
        if (target == ms ||
            matched && (abs(target - ms) <= 1 || abs(ln(ideal / ms)) < 0.6 * abs(ln(target.toDouble() / ms)))) {
            pending = 0
            return null
        }
        // 未匹配时两次有效测量即可切到可用档，避免在分界点附近始终无暗场。
        if (previousMs != ms || pending !in levels || matched && pending.compareTo(ms) != target.compareTo(ms)) {
            previousMs = ms
            pending = target
            return null
        }
        pending = 0
        return target
    }
}
