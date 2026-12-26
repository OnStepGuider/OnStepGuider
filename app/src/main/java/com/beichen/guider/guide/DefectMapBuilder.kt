package com.beichen.guider.guide

import kotlin.math.pow
import kotlin.math.sqrt

/** 只分析已合成的遮光暗场。参考 PHD2 image_math.cpp 的 DefectMapBuilder 和 MedianFilter。 */
internal object DefectMapBuilder {
    private const val RADIUS = 15

    @JvmOverloads
    fun build(
        master: DarkFrameManager.MasterDark,
        hotAggression: Int = 10,
        coldAggression: Int = 10,
        checkActive: () -> Unit = {},
    ): DefectMap {
        val key = master.key
        require(hotAggression in 0..100 && coldAggression in 0..100) { "冷热像素灵敏度须在 0–100 之间" }
        require(master.frameCount > 0 && key.width >= 2 && key.height >= 2 &&
            (key.wideBits == 0 || key.wideBits in 8..16) && master.data.size == key.planeBytes) {
            "主暗场的尺寸、位深或数据无效，请重新拍摄"
        }
        val pixels = key.width * key.height
        val image = Plane(master.data, key.wideBits != 0)
        val sigma = image.standardDeviation(pixels, checkActive)
        // 上游先筛出偏差 > 0.125σ 的候选，再按各自激进度筛选。极暗平场忽略 1 LSB 波动。
        val quantum = if (key.wideBits == 0) 1 else 1 shl (16 - key.wideBits)
        fun threshold(aggression: Int) = maxOf(2 * quantum, (sigma * 0.125).toInt() + 1,
            (sigma * 2.0.pow(3.0 - 0.06 * aggression)).toInt())
        val hotLimit = threshold(hotAggression)
        val coldLimit = threshold(coldAggression)
        val limit = DefectMap.maxDefects(pixels)
        val hot = IntArray(limit)
        val cold = IntArray(limit)
        var hotCount = 0
        var coldCount = 0
        val histogram = Histogram(key.wideBits != 0)
        for (y in 0 until key.height) {
            checkActive()
            val top = maxOf(0, y - RADIUS)
            val bottom = minOf(key.height - 1, y + RADIUS)
            val rows = bottom - top + 1
            histogram.clear()
            // 左端从 0 开始。之后每移一个像素，只处理进出 31×31 窗口的两列。
            var left = 0
            var right = -1
            for (x in 0 until key.width) {
                if (left < x - RADIUS) {
                    for (row in top..bottom) histogram.add(image[row * key.width + left], -1)
                    left++
                }
                while (right < x + RADIUS && right + 1 < key.width) {
                    right++
                    for (row in top..bottom) histogram.add(image[row * key.width + right], 1)
                }
                val i = y * key.width + x
                val delta = image[i] - histogram.median(rows * (right - left + 1))
                if (delta < hotLimit && -delta < coldLimit) continue
                require(hotCount + coldCount < limit) { "异常像素过多，请降低灵敏度或检查遮光后重拍暗场" }
                // 按坐标保留同偏差的所有坏点，包括成簇削顶的像素。
                if (delta > 0) hot[hotCount++] = i else cold[coldCount++] = i
            }
        }
        checkActive()
        return DefectMap(key, hot.copyOf(hotCount), cold.copyOf(coldCount),
            hotAggression, coldAggression, System.currentTimeMillis())
    }

    private class Plane(private val data: ByteArray, private val wide: Boolean) {
        operator fun get(i: Int): Int {
            if (!wide) return data[i].toInt() and 255
            val offset = i * 2
            return (data[offset].toInt() and 255) or ((data[offset + 1].toInt() and 255) shl 8)
        }

        fun standardDeviation(pixels: Int, checkActive: () -> Unit): Double {
            var mean = 0.0
            var sum = 0.0
            for (i in 0 until pixels) {
                if (i % 16384 == 0) checkActive()
                val value = get(i)
                val difference = value - mean
                mean += difference / (i + 1)
                sum += difference * (value - mean)
            }
            return sqrt(sum / pixels)
        }
    }

    /** 两级计数保留低位，偶数个样本取排序后下标 n/2，与 PHD2 的 histo_median 一致。 */
    private class Histogram(wide: Boolean) {
        private val shift = if (wide) 8 else 4
        private val buckets = IntArray(1 shl shift)
        private val counts = IntArray(1 shl (2 * shift))

        fun clear() {
            buckets.fill(0)
            counts.fill(0)
        }

        fun add(value: Int, delta: Int) {
            buckets[value ushr shift] += delta
            counts[value] += delta
        }

        fun median(size: Int): Int {
            var rank = size / 2
            var index = 0
            while (rank >= buckets[index]) rank -= buckets[index++]
            index = index shl shift
            while (rank >= counts[index]) rank -= counts[index++]
            return index
        }
    }
}
