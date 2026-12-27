package com.beichen.guider.dslr

import android.graphics.Bitmap
import com.beichen.guider.camera.FrameHub
import java.io.IOException
import java.io.OutputStream
import kotlin.math.pow

/**
 * FReLIT D5100 14-bit RGGB RAW 数据处理：
 * - 原始帧 4928×3264，小端 16 位右对齐，低 14 位有效（0..16383），RGGB 排列；
 * - 自动色阶（按采样 99.5 分位白点 + 灰世界白平衡 + 2.2 gamma）后输出预览 / JPEG；
 * - 全幅双线性去马赛克优先，内存不足时回退 2×2 超像素半幅。
 */
object FrelitRaw {
    const val WIDTH = 4928
    const val HEIGHT = 3264
    const val RAW_BYTES = WIDTH * HEIGHT * 2
    const val MAX_VALUE = 0x3FFF

    data class Levels(val white: Int, val wbR: Float, val wbB: Float)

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

    /**
     * 采样统计白点与灰世界白平衡。步长 4 对齐 RGGB 2×2 单元。
     */
    fun analyzeLevels(raw: ByteArray, w: Int, h: Int): Levels {
        if (w < 4 || h < 4 || raw.size < w * h * 2) return Levels(1024, 1f, 1f)
        val hist = IntArray(MAX_VALUE + 1)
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
                hist[maxOf(r, g1, g2, b)]++
                count++
                x += 4
            }
            y += 4
        }
        if (count <= 0L) return Levels(1024, 1f, 1f)
        var acc = 0L
        val target = (count * 0.995).toLong().coerceAtLeast(1L)
        var white = MAX_VALUE
        for (v in 0..MAX_VALUE) {
            acc += hist[v]
            if (acc >= target) {
                white = v
                break
            }
        }
        white = white.coerceIn(1024, MAX_VALUE)
        val meanR = (sumR.toDouble() / count).coerceAtLeast(1.0)
        val meanG = (sumG.toDouble() / (count * 2)).coerceAtLeast(1.0)
        val meanB = (sumB.toDouble() / count).coerceAtLeast(1.0)
        val wbR = (meanG / meanR).toFloat().coerceIn(0.5f, 3.5f)
        val wbB = (meanG / meanB).toFloat().coerceIn(0.5f, 3.5f)
        return Levels(white, wbR, wbB)
    }

    private fun buildLut(levels: Levels, mul: Float): ByteArray {
        val lut = ByteArray(MAX_VALUE + 1)
        val white = levels.white.toFloat()
        for (v in 0..MAX_VALUE) {
            val t = (v * mul / white).coerceIn(0f, 1f)
            lut[v] = (255f * t.pow(1f / 2.2f) + 0.5f).toInt().coerceIn(0, 255).toByte()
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
        val f = if (factor < 2) 2 else factor
        val outW = w / f
        val outH = h / f
        val out = IntArray(outW * outH)
        val lutR = buildLut(levels, levels.wbR)
        val lutG = buildLut(levels, 1f)
        val lutB = buildLut(levels, levels.wbB)
        var oi = 0
        for (oy in 0 until outH) {
            val sy = oy * f
            val row = sy * w
            for (ox in 0 until outW) {
                val sx = ox * f
                val i = row + sx
                val r = lutR[sample(raw, i)].toInt() and 0xFF
                val g1 = lutG[sample(raw, i + 1)].toInt() and 0xFF
                val g2 = lutG[sample(raw, i + w)].toInt() and 0xFF
                val g = (g1 + g2) shr 1
                val b = lutB[sample(raw, i + w + 1)].toInt() and 0xFF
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
        val lutR = buildLut(levels, levels.wbR)
        val lutG = buildLut(levels, 1f)
        val lutB = buildLut(levels, levels.wbB)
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
