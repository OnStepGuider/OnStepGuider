package com.beichen.guider.dslr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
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
        val lutR = buildLut(levels, levels.wbR)
        val lutG = buildLut(levels, 1f)
        val lutB = buildLut(levels, levels.wbB)
        val out = IntArray(w * h)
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
            val base = y * w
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
                    out[base + x] = (0xFF shl 24) or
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
                    out[base + x] = (0xFF shl 24) or
                        ((rLut[r].toInt() and 0xFF) shl 16) or
                        ((gLut[g].toInt() and 0xFF) shl 8) or
                        (bLut[b].toInt() and 0xFF)
                }
            }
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
        return out
    }

    private fun compressArgb(argb: IntArray, w: Int, h: Int, quality: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
        try {
            val baos = ByteArrayOutputStream(8 * 1024 * 1024)
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            return baos.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    /** 编码 JPEG：优先全幅双线性去马赛克，内存不足时回退 2×2 超像素半幅。 */
    fun encodeJpeg(raw: ByteArray, w: Int = WIDTH, h: Int = HEIGHT, quality: Int = 92): ByteArray {
        val levels = analyzeLevels(raw, w, h)
        try {
            return compressArgb(fullArgb(raw, w, h, levels), w, h, quality)
        } catch (_: OutOfMemoryError) {
            // 进入半幅回退前尽量让大数组先被回收
            System.gc()
        }
        return compressArgb(previewArgb(raw, w, h, 2, levels), w / 2, h / 2, quality)
    }

    /** 由 JPEG 生成预览缩略图。 */
    fun decodePreview(jpeg: ByteArray, maxWidth: Int = 1600): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= maxWidth && sample < 8) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, decodeOpts)
    }

    /** 2×2 超像素快速预览/半幅编码（factor=2 即 2464×1632）。 */
    fun superPixelArgb(raw: ByteArray, w: Int, h: Int, levels: Levels = analyzeLevels(raw, w, h)): IntArray =
        previewArgb(raw, w, h, 2, levels)
}
