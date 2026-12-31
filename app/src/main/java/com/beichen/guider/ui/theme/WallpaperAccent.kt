package com.beichen.guider.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt

/** 壁纸原图的主色相。只取色一次，不让调暗、夜视滤镜或屏幕旋转改变结果。 */
internal object WallpaperAccent {
    // 内置 observation_horizon 的预取色，启动时不解码大图。WallpaperStoreTest 校对资源。
    const val DEFAULT = 0xFFE298AA.toInt()
    private const val SILVER = 0xFFD9DEE8.toInt()
    private const val BINS = 24

    fun fromPixels(pixels: IntArray): Int {
        val weights = FloatArray(BINS)
        val hueOffsets = FloatArray(BINS)
        val saturation = FloatArray(BINS)
        var visible = 0
        for (pixel in pixels) {
            if (pixel ushr 24 < 128) continue
            visible++
            val r = pixel shr 16 and 255
            val g = pixel shr 8 and 255
            val b = pixel and 255
            val max = maxOf(r, g, b)
            val span = max - minOf(r, g, b)
            // 深空背景、白星和灰阶没有足够的色相信息。限制高饱和小亮点的权重。
            if (max < 24 || span < 8) continue
            val hue = when (max) {
                r -> (g - b).toFloat() / span
                g -> 2f + (b - r).toFloat() / span
                else -> 4f + (r - g).toFloat() / span
            } * (BINS / 6f)
            val nearest = hue.roundToInt()
            val bin = (nearest + BINS) % BINS
            val weight = minOf(span, 40) / 40f * minOf(max, 96) / 96f
            weights[bin] += weight
            hueOffsets[bin] += weight * (hue - nearest)
            saturation[bin] += weight * span / max
        }
        if (visible == 0) return DEFAULT
        // 相邻色相一起计票，红色跨 0° 时也能合并，避免蓝橙等互补色平均成灰。
        fun left(i: Int) = (i + BINS - 1) % BINS
        fun right(i: Int) = (i + 1) % BINS
        val peak = weights.indices.maxBy { weights[left(it)] + weights[it] + weights[right(it)] }
        val l = left(peak)
        val r = right(peak)
        fun sum(values: FloatArray) = values[l] + values[peak] + values[r]
        val total = sum(weights)
        if (total < visible * .01f) return SILVER
        val center = peak + (sum(hueOffsets) - weights[l] + weights[r]) / total
        val hue = (center * (360f / BINS) + 360f) % 360f
        val sat = (.44f + .44f * sum(saturation) / total).coerceIn(.48f, .88f)
        // 保持色相，给深色面板上的文字、图标和按钮留出对比度。
        for (lightness in 62..94 step 2) {
            val accent = Color.hsl(hue, sat, lightness / 100f)
            if (accent.luminance() >= .41f) return accent.toArgb()
        }
        return SILVER
    }
}
