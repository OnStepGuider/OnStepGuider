package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import java.util.Arrays
import kotlin.math.abs

/** 缺陷位置属于传感器的采样格。曝光、增益仅记录生成条件，不限制导星时的曝光。 */
internal class DefectMap(
    val key: DarkFrameManager.Key,
    val hot: IntArray,
    val cold: IntArray,
    val hotAggression: Int,
    val coldAggression: Int,
    val createdAt: Long,
) {
    companion object {
        /** 过密时要求降低检测强度或重新遮光拍摄，避免把大块背景当成坏点。 */
        fun maxDefects(pixels: Int) = (pixels / 100).coerceIn(8, 100_000)
    }

    private val pixels = key.planeBytes / key.stride
    val size = hot.size + cold.size
    private val positions: IntArray

    init {
        require(key.width >= 2 && key.height >= 2 && (key.wideBits == 0 || key.wideBits in 8..16))
        require(hotAggression in 0..100 && coldAggression in 0..100)
        require(size in 0..maxDefects(pixels)) { "坏点过多，请降低检测强度或重新遮光拍摄暗场" }
        positions = IntArray(size)
        var h = 0
        var c = 0
        for (n in positions.indices) {
            val i = if (c == cold.size || h < hot.size && hot[h] < cold[c]) hot[h++] else cold[c++]
            require(i in 0 until pixels && (n == 0 || i > positions[n - 1])) { "缺陷图坐标重复、乱序或越界" }
            positions[n] = i
        }
    }

    fun matches(other: DarkFrameManager.Key) = key.darkSource.isNotBlank() &&
        key.darkSource == other.darkSource && key.profile == other.profile &&
        key.width == other.width && key.height == other.height &&
        key.wideBits == other.wideBits && key.bin == other.bin

    /** PHD2 MedianBorderingPixels。只读原图，跳过其他坏点，整圈损坏才向外找。 */
    private fun replacement(frame: FrameHub.Frame, p: Int, values: IntArray): Int {
        val x = p % key.width
        val y = p / key.width
        for (radius in 1..4) {
            var count = 0
            for (row in maxOf(0, y - radius)..minOf(key.height - 1, y + radius)) {
                for (col in maxOf(0, x - radius)..minOf(key.width - 1, x + radius)) {
                    if (abs(row - y) != radius && abs(col - x) != radius) continue
                    val index = row * key.width + col
                    if (positions.binarySearch(index) >= 0) continue
                    values[count++] = if (frame.wide != null) frame.wide[index].toInt() and 65535
                                      else frame.data[index].toInt() and 255
                }
            }
            if (count > 0) {
                Arrays.sort(values, 0, count)
                return (values[(count - 1) / 2] + values[count / 2]) / 2
            }
        }
        // 大片坏区无可靠亮度，不能把原来的饱和坏点继续当导星目标。
        return 0
    }

    fun correct(frame: FrameHub.Frame, key: DarkFrameManager.Key): FrameHub.Frame {
        if (size == 0 || !matches(key) || frame.darkSource != key.darkSource ||
            frame.width != key.width || frame.height != key.height || frame.wideBits != key.wideBits ||
            frame.data.size < pixels || (frame.wide == null) != (key.wideBits == 0) ||
            frame.wide != null && frame.wide.size < pixels) return frame
        val data = frame.data.copyOf()
        val wide = frame.wide?.copyOf()
        // 保留好像素的合并前峰值。坏像素的原峰不能再被饱和检测当成真实星核。
        val peaks = frame.sourceWide?.takeIf { it.size >= pixels }?.copyOf()
        val luma = frame.sourceLuma?.takeIf { it.size >= pixels }?.copyOf()
        val values = IntArray(32)
        for (p in positions) {
            val v = replacement(frame, p, values)
            if (wide != null) {
                wide[p] = v.toShort()
                if (peaks != null) peaks[p] = wide[p]
                data[p] = (v ushr 8).toByte()
            } else {
                data[p] = v.toByte()
                if (luma != null) luma[p] = data[p]
            }
        }
        return frame.copy(data = data, wide = wide, sourceWide = peaks,
            sourceLuma = if (wide == null) luma ?: data else null)
    }
}
