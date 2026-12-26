package com.beichen.guider.camera.astro

/** Shared sensor conversions. Guide math receives unsigned 16-bit samples, preview uses the high byte. */
object AstroFrameConverter {

    data class LumaResult(
        val luma: ByteArray,
        val width: Int,
        val height: Int,
        val lsbScale: Double = 256.0,
        /** 无符号 16 位导星数据，和显示图尺寸相同 */
        val wide: ShortArray? = null,
        /** 源位深，未知宽帧使用容器位数，0 表示仅预览 */
        val wideBits: Int = 0,
        /** 仅合并时保留每格最大原始采样，导星设置可以在采集中更改。 */
        val sourceWide: ShortArray? = null,
    )

    /** 导星理想最大像素宽（过大会拖慢质心扫描且徒增 USB 带宽） */
    const val GUIDE_MAX_DIM = 1280

    /**
     * 按最大边长挑选合适的硬件 Binning（尽量把输出分辨率控制在 1280 以下以提升导星信噪比与帧率）。
     */
    fun chooseGuideBin(sensorWidth: Int, sensorHeight: Int, requestedBin: Int, supportedBins: List<Int>): Int {
        val bins = supportedBins.filter { it >= 1 }.distinct().sorted()
        if (bins.isEmpty()) return 1
        if (requestedBin > 1) {
            return if (requestedBin in bins) requestedBin else bins.minByOrNull { kotlin.math.abs(it - requestedBin) } ?: 1
        }
        val maxSide = maxOf(sensorWidth, sensorHeight)
        if (maxSide > 1600 && 2 in bins) return 2
        return if (1 in bins) 1 else bins.first()
    }

    /**
     * 把 8-bit 单色或 Bayer RAW8 转为导星亮度图：
     * - 彩色相机（isColor=true）：2×2 拜耳超像素合并（分辨率减半，彻底消除 RGGB/BGGR 棋盘纹）；
     * - 单色相机（isColor=false）：若边长 > [GUIDE_MAX_DIM] 自动 2×2 合并，否则原样输出。
     */
    fun raw8ToLuma(src: ByteArray, width: Int, height: Int, isColor: Boolean): LumaResult =
        guideLuma(src, width, height, isColor, AstroFormat("RAW8", false))

    /** 2×2 均值合并（既可用于单色降采样提信噪比，也可用于彩色 Bayer 2×2 消格纹超像素） */
    fun softwareBin2x2(src: ByteArray, width: Int, height: Int): LumaResult {
        val outW = width / 2
        val outH = height / 2
        if (outW <= 0 || outH <= 0 || src.size < width * height) {
            return LumaResult(ByteArray(0), 0, 0)
        }
        val out = ByteArray(outW * outH)
        var dstIdx = 0
        for (y in 0 until outH) {
            val row0 = (y * 2) * width
            val row1 = row0 + width
            var sx = 0
            for (x in 0 until outW) {
                val p00 = src[row0 + sx].toInt() and 0xFF
                val p01 = src[row0 + sx + 1].toInt() and 0xFF
                val p10 = src[row1 + sx].toInt() and 0xFF
                val p11 = src[row1 + sx + 1].toInt() and 0xFF
                out[dstIdx++] = ((p00 + p01 + p10 + p11 + 2) ushr 2).toByte()
                sx += 2
            }
        }
        return LumaResult(out, outW, outH, 256.0)
    }

    fun raw16ToLuma(src: ByteArray, width: Int, height: Int, isColor: Boolean): LumaResult =
        guideLuma(src, width, height, isColor, AstroFormat("RAW16", true))

    /** 24-bit RGB24 / BGR24 -> 8-bit 亮度图（Rec.601 近似，对星点质心 R/B 权重接近） */
    fun rgb24ToLuma(src: ByteArray, width: Int, height: Int, isBgr: Boolean = false): LumaResult {
        val pixels = width * height
        if (width <= 0 || height <= 0 || src.size < pixels * 3) {
            return LumaResult(ByteArray(0), 0, 0)
        }
        val out = ByteArray(pixels)
        var idx = 0
        for (i in 0 until pixels) {
            val c0 = src[idx].toInt() and 0xFF
            val c1 = src[idx + 1].toInt() and 0xFF
            val c2 = src[idx + 2].toInt() and 0xFF
            idx += 3
            val y = if (isBgr) {
                (29 * c0 + 150 * c1 + 77 * c2) ushr 8
            } else {
                (77 * c0 + 150 * c1 + 29 * c2) ushr 8
            }
            out[i] = y.toByte()
        }
        return if (maxOf(width, height) > GUIDE_MAX_DIM && width >= 4 && height >= 4) {
            softwareBin2x2(out, width, height)
        } else {
            LumaResult(out, width, height, 256.0)
        }
    }

    fun grey16ToLuma(src: ByteArray, width: Int, height: Int, sensorBits: Int,
                     alignment: WordAlignment): LumaResult =
        guideLuma(src, width, height, false, AstroFormat("Grey16", true, sensorBits, alignment))

    /** Apply the session scale before averaging. Never infer a shift from an individual image. */
    fun guideLuma(src: ByteArray, width: Int, height: Int, color: Boolean, format: AstroFormat): LumaResult {
        val stride = if (format.wide) 2 else 1
        if (width <= 0 || height <= 0 || width.toLong() * height > src.size / stride) {
            return LumaResult(ByteArray(0), 0, 0)
        }
        val bin = if ((color || maxOf(width, height) > GUIDE_MAX_DIM) && minOf(width, height) >= 4) 2 else 1
        val w = width / bin
        val h = height / bin
        val shift = format.shift
        val peaks = if (bin > 1) ShortArray(w * h) else null
        val words = ShortArray(w * h)
        val preview = ByteArray(w * h)
        fun value(i: Int): Int = if (stride == 1) (src[i].toInt() and 255) shl 8
            else (src.u16(i) shl shift).coerceAtMost(65535)
        var dst = 0
        for (y in 0 until h) {
            var i = y * bin * width
            repeat(w) {
                val v = if (bin == 1) value(i) else {
                    val a = value(i)
                    val b = value(i + 1)
                    val c = value(i + width)
                    val d = value(i + width + 1)
                    peaks!![dst] = maxOf(maxOf(a, b), maxOf(c, d)).toShort()
                    (a + b + c + d + 2) ushr 2
                }
                words[dst] = v.toShort()
                preview[dst++] = (v ushr 8).toByte()
                i += bin
            }
        }
        // wideBits is also the dark-map storage discriminator. Unknown RAW16 uses its word size.
        return LumaResult(preview, w, h, 256.0, words, format.bits ?: 16, peaks)
    }

    /** 把相机 ROI 宽度对齐到 8 的倍数、高度对齐到 2 的倍数（ZWO/PlayerOne 硬件 ROI 要求） */
    fun alignRoiDimensions(sensorW: Int, sensorH: Int, bin: Int): Pair<Int, Int> {
        val safeBin = bin.coerceAtLeast(1)
        val w = ((sensorW / safeBin) / 8) * 8
        val h = ((sensorH / safeBin) / 2) * 2
        return w.coerceAtLeast(16) to h.coerceAtLeast(16)
    }
}
