package com.beichen.guider.camera.astro

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import com.beichen.guider.guide.StarSaturation
import kotlin.math.sqrt

/** 中央原图采样区域。clipped 是满量程像素数，未知有效位深时不能用直方图最大值代替。 */
internal data class AstroImageQuality(
    val width: Int, val height: Int,
    val stars: Int, val meanHfrPx: Double?, val sigmaHfrPx: Double?,
    val median: Double, val fullScale: Int?, val clipped: Int?,
)

/**
 * 仅限一次主相机会话的串行后台调用。复用独立检测器，局部 Frame 不订阅也不发布到导星流。
 * HFR 均值和样本标准差参考 N.I.N.A. StarDetection.cs (217bd4c9) 的统计口径。
 * 质心和半通量插值沿用 App 检星器，排除饱和星，统一换算回未合并的主相机像素。
 */
internal class AstroImageAnalyzer {
    private val detector = StarDetector().apply { minHfd = 0.9 }
    private val histogram = IntArray(65536)

    fun measure(photo: AstroPhoto, color: Boolean = photo.bayer != null): AstroImageQuality {
        val scale = if (color && minOf(photo.width, photo.height) >= 4) 2 else 1
        // 限制检星图至 384²，Bayer 以完整 2×2 单元转亮度。使用中心区域便于连续比较焦点。
        val w = minOf(photo.width / scale, 384) * scale
        val h = minOf(photo.height / scale, 384) * scale
        val x0 = (photo.width - w) / (2 * scale) * scale
        val y0 = (photo.height - h) / (2 * scale) * scale
        val stride = if (photo.wide) 2 else 1
        val crop = ByteArray(w * h * stride)
        var usedBits = 0
        histogram.fill(0)
        for (y in 0 until h) {
            val first = (y0 + y) * photo.width + x0
            photo.bytes.copyInto(crop, y * w * stride, first * stride, (first + w) * stride)
            for (i in first until first + w) {
                val word = photo.sample(i)
                usedBits = usedBits or word
                histogram[word]++
            }
        }
        // 样本仅用于否决不一致的声明，不能由亮度猜测有效位深或排列。
        val format = photo.format?.takeIf { it.wide == photo.wide && it.warning == null }
        val bits = if (!photo.wide) 8 else format?.bits?.takeIf { depth ->
            depth == 16 || when (format.alignment) {
                WordAlignment.RIGHT -> usedBits < (1 shl depth)
                WordAlignment.LEFT -> Integer.numberOfTrailingZeros(usedBits) >= 16 - depth
                WordAlignment.UNKNOWN -> false
            }
        }
        val shift = if (photo.wide && bits != null && format?.alignment == WordAlignment.LEFT) 16 - bits else 0
        val max = bits?.let { (1 shl it) - 1 }
        val median = median(w * h) / (1 shl shift)
        val clipped = max?.let { histogram[it shl shift] }
        val hfr = if (clipped == w * h || minOf(w, h) < 32 * scale) emptyList() else {
            val rawFormat = if (bits == null) AstroFormat("RAW16", true)
                else format ?: AstroFormat("RAW8", false)
            val image = AstroFrameConverter.guideLuma(crop, w, h, scale == 2, rawFormat)
            val local = FrameHub.Frame(image.luma, image.width, image.height, photo.receivedMs, 0L,
                wide = image.wide, wideBits = image.wideBits, sourceWide = image.sourceWide)
            detector.saturation = StarSaturation(limitPercent = 100, detectFlatTop = bits == null)
            detector.detect(local, maxStars = 160)
                .filterNot { it.saturated || it.clippedCore }
                .map { it.hfd * scale / 2.0 }
        }
        val mean = hfr.takeIf { it.isNotEmpty() }?.average()
        val sigma = if (mean == null || hfr.size < 2) null else
            sqrt(hfr.sumOf { (it - mean) * (it - mean) } / (hfr.size - 1))
        return AstroImageQuality(w, h, hfr.size, mean, sigma, median, max, clipped)
    }

    private fun median(size: Int): Double {
        var sum = 0
        var lower = -1
        for (value in histogram.indices) {
            sum += histogram[value]
            if (sum > (size - 1) / 2 && lower < 0) lower = value
            if (sum > size / 2) return 0.5 * (lower + value)
        }
        error("empty histogram")
    }
}
