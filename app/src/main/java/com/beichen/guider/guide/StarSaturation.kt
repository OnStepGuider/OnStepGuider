package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub

/** 导星专用。0 保持原有 250 / 64000 门槛，手动百分比按相机实际输出位深换算。 */
internal data class StarSaturation(
    val limitPercent: Int = 0,
    val preferredPercent: Int = 90,
    val detectFlatTop: Boolean = true,
) {
    fun threshold(frame: FrameHub.Frame): Int {
        if (limitPercent == 0) return if (frame.widePixels == null) 250 else 64000
        // 向上取整到第一个满足百分比的原始采样值，再还原为检星域。
        return ((frame.sourceMax * limitPercent + 99) / 100) * frame.sourceStep
    }

    companion object {
        fun validated(limit: Int?, preferred: Int?, flat: Boolean): StarSaturation? {
            if (limit == null || preferred == null || (limit != 0 && limit !in 2..100)) return null
            if (preferred !in 1 until (if (limit == 0) 98 else limit)) return null
            return StarSaturation(limit, preferred, flat)
        }
    }
}

/** 和本次星点测量同帧的原始峰值。显示在相机的 ADU 范围内，和预览拉伸无关。 */
data class StarPeak(val value: Int, val fullScale: Int) {
    val percent: Double get() = value * 100.0 / fullScale
    val label: String get() = "峰值 %d · %.1f%%".format(value, percent)
    val detail: String get() = "主星峰值 %d / %d  (%.1f%%)".format(value, fullScale, percent)
}

internal val FrameHub.Frame.widePixels: ShortArray?
    get() = wide?.takeIf { it.size >= width * height }

private val FrameHub.Frame.sourceBits: Int
    get() = if (widePixels == null) 8 else wideBits.takeIf { it in 8..16 } ?: 16

private val FrameHub.Frame.sourceMax: Int get() = (1 shl sourceBits) - 1
internal val FrameHub.Frame.sourceStep: Int get() = if (widePixels == null) 1 else 1 shl (16 - sourceBits)

/** 采样满量程在检星域中的值。普通 Y8 为 255，RAW8 为 65280，RAW12 为 65520。 */
internal val FrameHub.Frame.sourceFullScale: Int get() = sourceMax * sourceStep

internal fun FrameHub.Frame.starPeak(value: Int): StarPeak {
    val max = sourceMax
    return StarPeak((value / sourceStep).coerceIn(0, max), max)
}

/** 亮度上限只决定优先顺序。没有较暗的合格星时也绝不使用饱和星。 */
internal fun FrameHub.Frame.autoGuideCandidates(stars: List<Star>, preferredPercent: Int = 90): List<Star> {
    val usable = stars.filterNot { it.saturated || it.clippedCore }
    return usable.filter { preferredPeak(it, preferredPercent) }.ifEmpty { usable }
}

internal fun FrameHub.Frame.preferredPeak(star: Star, preferredPercent: Int): Boolean {
    val peak = star.sourcePeak ?: starPeak(star.peak)
    return peak.value * 100 < peak.fullScale * preferredPercent
}
