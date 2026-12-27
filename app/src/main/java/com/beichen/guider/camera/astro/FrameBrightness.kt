package com.beichen.guider.camera.astro

/**
 * 8-bit 灰度帧亮度统计（0–255，可抽样）。纯算法、无 Android 依赖。
 *
 * 用途：
 * - 均值用来判断「画面亮度是否突然变化」（图谱导星相机隔几秒变暗/对比度变高的诊断）；
 * - 中位 / 99% 分位 / 最大值用来区分是背景整体被压低（黑电平漂移），还是星点/热噪变化。
 */
object FrameBrightness {

    data class Stats(
        val samples: Int,
        val mean: Double,
        val median: Int,
        val p99: Int,
        val max: Int,
    ) {
        companion object {
            val EMPTY = Stats(0, 0.0, 0, 0, 0)
        }
    }

    /** 默认抽样步长：小帧逐像素，大帧每 4 像素取 1 个，保证统计开销可忽略 */
    fun defaultStep(count: Int): Int = if (count > 65_536) 4 else 1

    /** 两帧都必须来自导星亮度转换，显示拉伸不得参与恢复判断。 */
    internal fun isDarkRestart(previousMean: Double, next: AstroFrameConverter.LumaResult): Boolean =
        previousMean > 8.0 && measure(next.luma).mean < previousMean * 0.3

    /** 仅首帧全量扫描，避免 8 位抽样漏掉微弱信号。 */
    internal fun wideRange(words: ShortArray): IntRange? {
        if (words.isEmpty()) return null
        var low = 65535
        var high = 0
        for (word in words) {
            val v = word.toInt() and 65535
            low = minOf(low, v)
            high = maxOf(high, v)
        }
        return low..high
    }

    fun measure(
        data: ByteArray,
        from: Int = 0,
        count: Int = data.size - from,
        step: Int = defaultStep(count),
    ): Stats {
        if (count <= 0 || from < 0 || from >= data.size) return Stats.EMPTY
        val end = minOf(data.size, from + count)
        val st = if (step < 1) 1 else step
        val hist = IntArray(256)
        var sum = 0L
        var n = 0
        var i = from
        while (i < end) {
            val v = data[i].toInt() and 0xFF
            hist[v]++
            sum += v
            n++
            i += st
        }
        if (n == 0) return Stats.EMPTY
        var maxV = 0
        for (v in 255 downTo 0) {
            if (hist[v] > 0) {
                maxV = v
                break
            }
        }
        fun pct(p: Double): Int {
            val target = (n * p + 0.5).toInt().coerceIn(1, n)
            var acc = 0
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= target) return v
            }
            return 255
        }
        return Stats(
            samples = n,
            mean = sum.toDouble() / n,
            median = pct(0.5),
            p99 = pct(0.99),
            max = maxV,
        )
    }

    /** 相对基准均值的变化百分比（四舍五入，正数=变亮，负数=变暗） */
    fun changePercent(baselineMean: Double, mean: Double): Int {
        if (baselineMean <= 0.0) return 0
        return Math.round((mean - baselineMean) / baselineMean * 100.0).toInt()
    }

    /**
     * 是否算「明显亮度突变」：均值相对基准变化超过 thresholdPercent。
     * 基准太暗（< 4）时噪声占比大，不判定为突变，避免误报刷日志；
     * 由亮变接近全黑（当前均值 < 4）仍按大跌幅正常判定。
     */
    fun isNoticeableShift(
        baselineMean: Double,
        mean: Double,
        thresholdPercent: Int = 25,
    ): Boolean {
        if (baselineMean < 4.0) return false
        return kotlin.math.abs(changePercent(baselineMean, mean)) >= thresholdPercent
    }
}
