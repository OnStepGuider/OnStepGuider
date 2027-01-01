package com.beichen.guider.dslr

import android.graphics.Bitmap
import com.beichen.guider.camera.FrameHub
import java.io.IOException
import java.io.OutputStream
import kotlin.math.pow

internal enum class StretchMode { AUTO, LINEAR, MANUAL }

/** 固定色阶使用原始 14 位 ADU，手动值在切回自动/线性时保留。 */
internal data class RawStretch(
    val mode: StretchMode = StretchMode.AUTO,
    val black: Int = 0,
    val white: Int = 4095,
    val gamma: Float = 2.2f,
) {
    fun validated(): RawStretch {
        val floor = black.coerceIn(0, FrelitRaw.MAX_VALUE - 1)
        return copy(
            black = floor, white = white.coerceIn(floor + 1, FrelitRaw.MAX_VALUE),
            gamma = if (gamma.isFinite()) gamma.coerceIn(0.5f, 4f) else 2.2f,
        )
    }
}

/**
 * FReLIT D5100 14-bit RGGB RAW 数据处理：
 * - 原始帧 4928×3264，小端 16 位右对齐，低 14 位有效（0..16383），RGGB 排列；
 * - 预览与 JPEG 共用自动色阶，星空按背景与噪声拉伸，普通场景保留灰世界白平衡与 gamma；
 * - 全幅双线性去马赛克优先，内存不足时回退 2×2 超像素半幅。
 */
object FrelitRaw {
    const val WIDTH = 4928
    const val HEIGHT = 3264
    const val RAW_BYTES = WIDTH * HEIGHT * 2
    const val MAX_VALUE = 0x3FFF

    data class Levels(
        val white: Int,
        val wbR: Float,
        val wbB: Float,
        val red: Channel? = null,
        val green: Channel? = null,
        val blue: Channel? = null,
        val skyWeight: Float = 0f,
        val black: Int = 0,
        val gamma: Float = 2.2f,
    )

    /** 参考 N.I.N.A. ImageUtility.GetStretchMap 的独立通道 MTF，参数取 ImageSettings 默认值。 */
    data class Channel(val median: Double, val mad: Double) {
        // 近乎无噪声的平场也要保留灰阶，MAD 为零时不能把中间调压到端点。
        val sigma = (1.4826 * mad).coerceAtLeast(8.0)
        private val clip = (2.8 * sigma / MAX_VALUE).coerceAtMost(0.9999)
        private val pivot = if (median > MAX_VALUE / 2.0) 1.0 - clip else clip
        // 用等价的比值形式求中间调，使 MTF(pivot) = 0.20。每通道只计算一次。
        private val gain = (0.20 / 0.80) * (1.0 - pivot) / pivot

        fun map(value: Int): Float {
            if (value == 0) return 0f
            if (value == MAX_VALUE) return 1f
            val x = (pivot + (value - median) / MAX_VALUE).coerceIn(0.0, 1.0)
            return (gain * x / (1.0 - x + gain * x)).toFloat()
        }
    }

    /** 读取 raw 中第 index 个像素的 14 位值。 */
    fun sample(raw: ByteArray, index: Int): Int {
        val o = index shl 1
        return ((raw[o].toInt() and 0xFF) or ((raw[o + 1].toInt() and 0xFF) shl 8)) and MAX_VALUE
    }

    /**
     * 解析直接使用本次曝光的 RGGB 数据。每格累加全部 4×4 像素再归一到 16 位，
     * 避免取景缩图跳行漏掉星点。仅对解算器的 8 位输入做线性拉伸，不修改 RAW。
     */
    internal fun solveFrame(raw: ByteArray, w: Int, h: Int, started: Long, exposureMs: Int): FrameHub.Frame {
        require(w > 0 && h > 0 && w % 4 == 0 && h % 4 == 0 && raw.size.toLong() == w.toLong() * h * 2)
        val wide = ShortArray(w / 4 * (h / 4))
        val histogram = IntArray(65536)
        var index = 0
        for (y in 0 until h step 4) {
            for (x in 0 until w step 4) {
                var sum = 0
                for (row in 0..3) {
                    val p = (y + row) * w + x
                    sum += sample(raw, p) + sample(raw, p + 1) + sample(raw, p + 2) + sample(raw, p + 3)
                }
                val value = (sum + 2) shr 2 // (sum / 16) * 4
                histogram[value]++
                wide[index++] = value.toShort()
            }
        }
        fun quantile(rank: Int): Int {
            var count = 0
            for (v in histogram.indices) {
                count += histogram[v]
                if (count > rank) return v
            }
            return histogram.lastIndex
        }
        val black = quantile(wide.size / 100)
        val span = (quantile(wide.lastIndex - wide.size / 10000) - black).coerceAtLeast(256)
        val luma = ByteArray(wide.size) { i ->
            val v = (wide[i].toInt() and 0xffff) - black
            ((v * 255 + span / 2) / span).coerceIn(0, 255).toByte()
        }
        return FrameHub.Frame(luma, w / 4, h / 4, started + exposureMs, started,
            pixelScaleFactor = 4.0, wide = wide, wideBits = 14)
    }

    private fun valueAtRank(hist: IntArray, rank: Long): Int {
        var total = 0L
        for (v in hist.indices) {
            total += hist[v]
            if (total > rank) return v
        }
        return hist.lastIndex
    }

    /** 每 4×4 采一个 RGGB 单元估计色阶，不改动解算或 FITS 使用的原始数据。 */
    fun analyzeLevels(raw: ByteArray, w: Int, h: Int): Levels {
        if (w < 4 || h < 4 || raw.size < w * h * 2) return Levels(1024, 1f, 1f)
        val peaks = IntArray(MAX_VALUE + 1)
        val reds = IntArray(MAX_VALUE + 1)
        val greens = IntArray(MAX_VALUE + 1)
        val blues = IntArray(MAX_VALUE + 1)
        var count = 0L
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var y = 0
        while (y + 1 < h) {
            val row = y * w
            var x = 0
            while (x + 1 < w) {
                val i = row + x
                val r = sample(raw, i)
                val g1 = sample(raw, i + 1)
                val g2 = sample(raw, i + w)
                val b = sample(raw, i + w + 1)
                sumR += r
                sumG += g1 + g2
                sumB += b
                peaks[maxOf(r, g1, g2, b)]++
                reds[r]++
                greens[g1]++
                greens[g2]++
                blues[b]++
                count++
                x += 4
            }
            y += 4
        }
        val white = valueAtRank(peaks, ((count - 1) * 0.995).toLong()).coerceAtLeast(1024)
        // 复用峰值直方图计算 MAD，不排序全幅像素。中位数若含半个 ADU，所有偏差也都含半个。
        fun channel(hist: IntArray, n: Long): Channel {
            fun median(bins: IntArray) = (valueAtRank(bins, (n - 1) / 2) + valueAtRank(bins, n / 2)) / 2.0
            val center = median(hist)
            peaks.fill(0)
            for (v in hist.indices) peaks[kotlin.math.abs(v - center).toInt()] += hist[v]
            return Channel(center, median(peaks) + center % 1.0)
        }
        val red = channel(reds, count)
        val green = channel(greens, 2 * count)
        val blue = channel(blues, count)
        // 宽动态日景和接近满量程的画面渐退回普通曲线，避免掩盖真正的过曝。
        val contrastWeight = green.median / (3 * green.sigma) - 1
        val highlightWeight = (MAX_VALUE - maxOf(red.median, green.median, blue.median)) * 8 / MAX_VALUE
        val weight = minOf(contrastWeight, highlightWeight).coerceIn(0.0, 1.0).toFloat()
        val meanG = (sumG.toFloat() / (2 * count)).coerceAtLeast(1f)
        fun balance(sum: Long) = (meanG / (sum.toFloat() / count).coerceAtLeast(1f)).coerceIn(0.5f, 3.5f)
        return Levels(white, balance(sumR), balance(sumB), red, green, blue, weight)
    }

    /** 线性和手动都使用固定映射，不随前后两张的天空亮度重新计算白平衡。 */
    internal fun displayLevels(raw: ByteArray, w: Int, h: Int, stretch: RawStretch): Levels =
        when (stretch.mode) {
            StretchMode.AUTO -> analyzeLevels(raw, w, h)
            StretchMode.LINEAR -> Levels(MAX_VALUE, 1f, 1f, gamma = 1f)
            StretchMode.MANUAL -> stretch.validated().let {
                Levels(it.white, 1f, 1f, black = it.black, gamma = it.gamma)
            }
        }

    private fun buildLut(levels: Levels, mul: Float, channel: Channel?): ByteArray {
        val lut = ByteArray(MAX_VALUE + 1)
        val span = (levels.white - levels.black).coerceAtLeast(1).toFloat()
        val exponent = 1f / levels.gamma
        val weight = levels.skyWeight
        for (v in 0..MAX_VALUE) {
            val value = v * mul
            val normal = if (weight < 1f) ((value - levels.black) / span).coerceIn(0f, 1f).pow(exponent) else 0f
            val sky = if (weight > 0f && channel != null) channel.map(v) else 0f
            val t = normal * (1f - weight) + sky * weight
            lut[v] = (255f * t + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return lut
    }

    /** 预览用降采样：factor 必须为偶数 ≥2，保证 RGGB 相位对齐。 */
    fun previewArgb(
        raw: ByteArray,
        w: Int,
        h: Int,
        factor: Int,
        levels: Levels = analyzeLevels(raw, w, h),
    ): IntArray {
        val f = factor.coerceAtLeast(2)
        require(f % 2 == 0)
        val outW = w / f
        val outH = h / f
        val out = IntArray(outW * outH)
        val lutR = buildLut(levels, levels.wbR, levels.red)
        val lutG = buildLut(levels, 1f, levels.green)
        val lutB = buildLut(levels, levels.wbB, levels.blue)
        val cells = (f / 2) * (f / 2)
        var oi = 0
        for (oy in 0 until outH) {
            val sy = oy * f
            val row = sy * w
            for (ox in 0 until outW) {
                val sx = ox * f
                // 先在线性域合并所有同色采样，再查表；不能只取每格左上角的 2×2。
                var red = 0
                var green = 0
                var blue = 0
                for (dy in 0 until f step 2) {
                    val start = row + dy * w + sx
                    for (dx in 0 until f step 2) {
                        val i = start + dx
                        red += sample(raw, i)
                        green += sample(raw, i + 1) + sample(raw, i + w)
                        blue += sample(raw, i + w + 1)
                    }
                }
                val r = lutR[(red + cells / 2) / cells].toInt() and 0xFF
                val g = lutG[(green + cells) / (2 * cells)].toInt() and 0xFF
                val b = lutB[(blue + cells / 2) / cells].toInt() and 0xFF
                out[oi++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    /** 全幅双线性去马赛克，返回 ARGB_8888 像素数组。 */
    fun fullArgb(
        raw: ByteArray,
        w: Int,
        h: Int,
        levels: Levels = analyzeLevels(raw, w, h),
    ): IntArray {
        val out = IntArray(w * h)
        renderRows(raw, w, h, levels) { y, row -> row.copyInto(out, y * w) }
        return out
    }

    /** 编码时逐行写进 Bitmap，避免 1600 万像素的 IntArray 和 Bitmap 同时常驻。 */
    private fun renderRows(raw: ByteArray, w: Int, h: Int, levels: Levels, emit: (Int, IntArray) -> Unit) {
        val lutR = buildLut(levels, levels.wbR, levels.red)
        val lutG = buildLut(levels, 1f, levels.green)
        val lutB = buildLut(levels, levels.wbB, levels.blue)
        val out = IntArray(w)
        fun fillRow(y: Int, dst: IntArray) {
            var o = y * w * 2
            for (x in 0 until w) {
                dst[x] = ((raw[o].toInt() and 0xFF) or ((raw[o + 1].toInt() and 0xFF) shl 8)) and MAX_VALUE
                o += 2
            }
        }
        var prev = IntArray(w)
        var cur = IntArray(w)
        var next = IntArray(w)
        fillRow(0, cur)
        fillRow(if (h > 1) 1 else 0, next)
        System.arraycopy(cur, 0, prev, 0, w) // 顶边复制首行

        for (y in 0 until h) {
            val rLut = lutR
            val gLut = lutG
            val bLut = lutB
            if ((y and 1) == 0) {
                // 偶数行：R G R G ...
                for (x in 0 until w) {
                    val xl = if (x > 0) x - 1 else 0
                    val xr = if (x < w - 1) x + 1 else w - 1
                    val r: Int
                    val g: Int
                    val b: Int
                    if ((x and 1) == 0) {
                        // R 位
                        r = cur[x]
                        g = (cur[xl] + cur[xr] + prev[x] + next[x]) shr 2
                        b = (prev[xl] + prev[xr] + next[xl] + next[xr]) shr 2
                    } else {
                        // G 位（R 行）
                        g = cur[x]
                        r = (cur[xl] + cur[xr]) shr 1
                        b = (prev[x] + next[x]) shr 1
                    }
                    out[x] = (0xFF shl 24) or
                        ((rLut[r].toInt() and 0xFF) shl 16) or
                        ((gLut[g].toInt() and 0xFF) shl 8) or
                        (bLut[b].toInt() and 0xFF)
                }
            } else {
                // 奇数行：G B G B ...
                for (x in 0 until w) {
                    val xl = if (x > 0) x - 1 else 0
                    val xr = if (x < w - 1) x + 1 else w - 1
                    val r: Int
                    val g: Int
                    val b: Int
                    if ((x and 1) == 0) {
                        // G 位（B 行）
                        g = cur[x]
                        r = (prev[x] + next[x]) shr 1
                        b = (cur[xl] + cur[xr]) shr 1
                    } else {
                        // B 位
                        b = cur[x]
                        g = (cur[xl] + cur[xr] + prev[x] + next[x]) shr 2
                        r = (prev[xl] + prev[xr] + next[xl] + next[xr]) shr 2
                    }
                    out[x] = (0xFF shl 24) or
                        ((rLut[r].toInt() and 0xFF) shl 16) or
                        ((gLut[g].toInt() and 0xFF) shl 8) or
                        (bLut[b].toInt() and 0xFF)
                }
            }
            emit(y, out)
            // 三行缓存轮转：旧 prev 缓冲区复用为下一行的 next
            val reuse = prev
            prev = cur
            cur = next
            next = reuse
            if (y + 2 < h) {
                fillRow(y + 2, next)
            } else {
                System.arraycopy(cur, 0, next, 0, w)
            }
        }
    }

    /** 直接写文件流。内存紧张时 JPEG 可以半幅，FITS 始终保留全幅原始值。 */
    internal fun writeJpeg(raw: ByteArray, w: Int, h: Int, levels: Levels, quality: Int, out: OutputStream) {
        val bitmap = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            Bitmap.createBitmap(previewArgb(raw, w, h, 2, levels), w / 2, h / 2, Bitmap.Config.ARGB_8888)
        }
        try {
            if (bitmap.width == w) {
                renderRows(raw, w, h, levels) { y, row -> bitmap.setPixels(row, 0, w, 0, y, w, 1) }
            }
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw IOException("JPEG 编码失败")
        } finally {
            bitmap.recycle()
        }
    }

    /** 2×2 超像素快速预览/半幅编码（factor=2 即 2464×1632）。 */
    fun superPixelArgb(raw: ByteArray, w: Int, h: Int, levels: Levels = analyzeLevels(raw, w, h)): IntArray =
        previewArgb(raw, w, h, 2, levels)
}
