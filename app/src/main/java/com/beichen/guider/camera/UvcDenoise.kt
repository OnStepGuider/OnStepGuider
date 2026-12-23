package com.beichen.guider.camera

/** 仅用于外置 UVC。预览白点不属于采集参数，调亮度不应清空累积。 */
internal data class UvcDenoise(
    val frames: Int = 4,
    val hotPixels: Boolean = true,
    val median: Boolean = false,
) {
    init { require(frames == 1 || frames == 4 || frames == 8) }
}

/** 每条流由自己的相机回调线程写入。只保留一个亮度和，永远不持有相机缓冲区。 */
internal class UvcAverage {
    private var sums = ShortArray(0)
    private var count = 0
    private var first = 0L
    private var lastOutput: Long? = null
    private var generation: Any? = null
    private var w = 0
    private var h = 0

    data class Sample(val luma: ByteArray, val frames: Int)

    fun offer(
        data: ByteArray, width: Int, height: Int, now: Long,
        gap: Int, limit: Int, epoch: Any,
    ): Sample? {
        val size = width * height
        if (width <= 0 || height <= 0 || size <= 0 || size > data.size) return null
        if (generation !== epoch || w != width || h != height) {
            // 首次连接立即送预览；脉冲、暗场和配置切换后从新来的第一帧起重新计时。
            lastOutput = if (generation == null || limit == 1) null else now
            generation = epoch
            w = width
            h = height
            count = 0
            if (limit == 1 || sums.size != size) sums = ShortArray(0)
        }
        val elapsed = now - (lastOutput ?: (now - gap))
        if (elapsed in 0L until gap.toLong()) {
            // 为窗口末尾的最新一帧留一个位置。高帧率下均匀抽样，避免只取开头几帧。
            if (count >= limit - 1 || elapsed * limit < (count + 1) * gap) return null
            if (count == 0) {
                first = now
                if (sums.size != size) sums = ShortArray(size)
                for (i in 0 until size) sums[i] = (data[i].toInt() and 255).toShort()
            } else {
                for (i in 0 until size) sums[i] = (sums[i] + (data[i].toInt() and 255)).toShort()
            }
            count++
            return null
        }
        lastOutput = now
        val n = if (count > 0 && now - first in 0L..gap.toLong()) count + 1 else 1
        count = 0
        val out = data.copyOf(size)
        if (n > 1) {
            for (i in out.indices) out[i] = ((sums[i] + (out[i].toInt() and 255) + n / 2) / n).toByte()
        }
        return Sample(out, n)
    }
}

/** 读原图写新图，边缘不外推。热像素模式只替换周围八点近似平坦的孤立亮峰。 */
internal object UvcSpatialFilter {
    fun apply(src: ByteArray, w: Int, h: Int, options: UvcDenoise): ByteArray {
        if ((!options.hotPixels && !options.median) || w < 3 || h < 3) return src
        val dst = src.copyOf()
        for (y in 1 until h - 1) {
            for (i in y * w + 1 until (y + 1) * w - 1) {
                val e = src[i].toInt() and 255
                // 默认模式下先用左邻点排除绝大多数背景，避免整幅图逐像素排序。
                val d = src[i - 1].toInt() and 255
                if (!options.median && e - d < 24) continue
                val a = src[i - w - 1].toInt() and 255
                val b = src[i - w].toInt() and 255
                val c = src[i - w + 1].toInt() and 255
                val f = src[i + 1].toInt() and 255
                val g = src[i + w - 1].toInt() and 255
                val j = src[i + w].toInt() and 255
                val k = src[i + w + 1].toInt() and 255
                val lo1 = minOf(a, b, c)
                val hi1 = maxOf(a, b, c)
                val lo3 = minOf(g, j, k)
                val hi3 = maxOf(g, j, k)
                if (!options.median) {
                    val high = maxOf(hi1, hi3, maxOf(d, f))
                    val low = minOf(lo1, lo3, minOf(d, f))
                    if (e - high < 24 || (high - low) * 5 > e - low) continue
                }
                // 每行排序后，第五小必是「低列最大、中列中值、高列最小」三者的中值。
                val lo2 = minOf(d, e, f)
                val hi2 = maxOf(d, e, f)
                val mid = middle(a + b + c - lo1 - hi1, d + e + f - lo2 - hi2, g + j + k - lo3 - hi3)
                dst[i] = middle(maxOf(lo1, lo2, lo3), mid, minOf(hi1, hi2, hi3)).toByte()
            }
        }
        return dst
    }

    private fun middle(a: Int, b: Int, c: Int) = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
}
