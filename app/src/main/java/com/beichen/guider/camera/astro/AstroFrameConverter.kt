package com.beichen.guider.camera.astro

/**
 * 天文相机原始帧 -> 导星引擎所需 8-bit 亮度帧（w * h）的高效纯算法转换器。
 *
 * 设计要点：
 * - 单色 RAW8 / Y8 零拷贝直出（若尺寸过大可做 2×2 软件合并，既减噪声又稳亚像素质心）；
 * - 彩色 Bayer RAW8 采用 2×2 像素块等权合成亮度，消除星点上的拜耳棋盘格波纹；
 * - RAW16 取高 8 位（>> 8）映射到 0..255，保持与 FrameHub.lsbScale = 256.0 同一量纲；
 * - RGB24 采用整数 Rec.601 权重 (77*R + 150*G + 29*B) >> 8。
 */
object AstroFrameConverter {

    data class LumaResult(
        val luma: ByteArray,
        val width: Int,
        val height: Int,
        val lsbScale: Double = 256.0,
        /** 12/14/16 位模式下的 16 位域亮度帧（与 luma 同尺寸），非宽帧为 null */
        val wide: ShortArray? = null,
        /** 宽帧源位深（12/14/16；0 = 非宽帧） */
        val wideBits: Int = 0,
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
    fun raw8ToLuma(src: ByteArray, width: Int, height: Int, isColor: Boolean): LumaResult {
        if (width <= 0 || height <= 0 || src.size < width * height) {
            return LumaResult(ByteArray(0), 0, 0)
        }
        if (isColor && width >= 4 && height >= 4) {
            return softwareBin2x2(src, width, height)
        }
        if (maxOf(width, height) > GUIDE_MAX_DIM && width >= 4 && height >= 4) {
            return softwareBin2x2(src, width, height)
        }
        val needed = width * height
        val out = if (src.size == needed) src.copyOf() else src.copyOfRange(0, needed)
        return LumaResult(out, width, height, 256.0)
    }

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

    /** 16-bit Little-Endian RAW16 -> 8-bit 亮度图（取高 8 位，lsbScale=256.0） */
    fun raw16ToLuma(src: ByteArray, width: Int, height: Int, isColor: Boolean): LumaResult {
        val pixels = width * height
        if (width <= 0 || height <= 0 || src.size < pixels * 2) {
            return LumaResult(ByteArray(0), 0, 0)
        }
        val raw8 = ByteArray(pixels)
        for (i in 0 until pixels) {
            // Little-endian u16 高字节即为 >> 8
            raw8[i] = src[i * 2 + 1]
        }
        return raw8ToLuma(raw8, width, height, isColor)
    }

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

    /**
     * ToupTek Grey16（小端 u16）-> 8 位预览帧 + 16 位域宽帧。
     *
     * ToupTek SDK 的 16 位 Grey 输出对 12bit 传感器是左对齐的（raw12 << 4，满阱 65520，
     * SharpAstro 实测 829 万像素全部是 16 的倍数）；少数情况下若读到的是右对齐 raw12（0–4095），
     * 这里自动识别并左移 4 位统一到 16 位域，检星器只需按「16 位域」算 SNR/HFD/饱和。
     * 8 位预览帧取高字节（raw12 >> 4），与 8bit 模式画面一致；分辨率超 [GUIDE_MAX_DIM] 时
     * 8 位/16 位都做同样的 2×2 平均，保证宽帧和 luma 尺寸、坐标完全对应。
     */
    fun grey16ToLuma(src: ByteArray, width: Int, height: Int, sensorBits: Int = 12): LumaResult {
        val pixels = width * height
        if (width <= 0 || height <= 0 || src.size < pixels * 2) {
            return LumaResult(ByteArray(0), 0, 0)
        }
        val bits = sensorBits.coerceIn(8, 16)
        val rightMax = if (bits >= 16) 65535 else (1 shl bits) - 1
        var maxV = 0
        var sawNonMultiple16 = false
        for (i in 0 until pixels) {
            val v = (src[i * 2].toInt() and 0xFF) or ((src[i * 2 + 1].toInt() and 0xFF) shl 8)
            if (v > maxV) maxV = v
            if ((v and 0x0F) != 0) sawNonMultiple16 = true
        }
        // 左对齐：值都是 16 的倍数且通常 > rightMax；右对齐：有非 16 倍数的低 4 位且 max ≤ rightMax
        val rightAligned = bits < 16 && maxV <= rightMax && sawNonMultiple16
        val wideFull = ShortArray(pixels)
        val dataFull = ByteArray(pixels)
        val shift = if (rightAligned) 16 - bits else 0
        for (i in 0 until pixels) {
            val v = (src[i * 2].toInt() and 0xFF) or ((src[i * 2 + 1].toInt() and 0xFF) shl 8)
            val w = if (shift > 0) (v shl shift) and 0xFFFF else v
            wideFull[i] = w.toShort()
            dataFull[i] = (w ushr 8).toByte()
        }
        if (maxOf(width, height) > GUIDE_MAX_DIM && width >= 4 && height >= 4) {
            val outW = width / 2
            val outH = height / 2
            val wide = ShortArray(outW * outH)
            val luma = ByteArray(outW * outH)
            var dst = 0
            for (y in 0 until outH) {
                val row0 = (y * 2) * width
                val row1 = row0 + width
                var x = 0
                while (x < outW * 2) {
                    val sum = (wideFull[row0 + x].toInt() and 0xFFFF) +
                        (wideFull[row0 + x + 1].toInt() and 0xFFFF) +
                        (wideFull[row1 + x].toInt() and 0xFFFF) +
                        (wideFull[row1 + x + 1].toInt() and 0xFFFF)
                    val avg = (sum + 2) ushr 2
                    wide[dst] = avg.toShort()
                    luma[dst] = (avg ushr 8).toByte()
                    dst++
                    x += 2
                }
            }
            return LumaResult(luma, outW, outH, 256.0, wide = wide, wideBits = bits)
        }
        return LumaResult(dataFull, width, height, 256.0, wide = wideFull, wideBits = bits)
    }

    /** 把相机 ROI 宽度对齐到 8 的倍数、高度对齐到 2 的倍数（ZWO/PlayerOne 硬件 ROI 要求） */
    fun alignRoiDimensions(sensorW: Int, sensorH: Int, bin: Int): Pair<Int, Int> {
        val safeBin = bin.coerceAtLeast(1)
        val w = ((sensorW / safeBin) / 8) * 8
        val h = ((sensorH / safeBin) / 2) * 2
        return w.coerceAtLeast(16) to h.coerceAtLeast(16)
    }
}
