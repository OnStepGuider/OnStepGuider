package com.beichen.guider.camera

import android.graphics.Bitmap

/**
 * 把 FrameHub 的 NV21 帧画成灰度位图，给界面当「相机画面」用。
 *
 * 为什么不用 AUSBC 自带的 TextureView 预览：那个预览是相机直出的实时流（30fps），
 * 和「曝光时间」完全脱钩 —— 设 5 秒曝光，画面照样一秒滚 30 次，看着像设置没生效。
 * PHD2 显示的是它自己抓下来的那一帧，所以这里也照这个口径：
 * **画面 = FrameHub 真正交给导星的帧**，叠加/节流多少毫秒，画面就多少毫秒换一张。
 */
object FrameRender {

    /** 8 位输出里 ≥ 这个值视为被削平的饱和像素（亮星平台 / 热噪点） */
    private const val SAT_LEVEL = 250

    /**
     * 自动白点（whitePoint ≤ 0 时用）：取 99.5% 分位，保证星点不死白、背景又不至于全黑。
     *
     * 饱和像素（≥[SAT_LEVEL]）不参与分位统计：一颗大亮星的饱和平台如果刚好占到画面 0.5% 上下，
     * 白点会在「星晕边缘」和「255」之间跳变 → 整帧显示增益跟着骤降，画面毫无征兆地变暗、
     * 对比度显得更高（星点仍在）。排除饱和像素后白点只随星晕平滑变化，不会再被平台大小左右。
     * 剩余非饱和像素少于 20%（画面本身过曝或全黑）时才退回全体统计。
     */
    fun autoWhitePoint(data: ByteArray, count: Int = data.size): Int {
        val n = minOf(count, data.size)
        if (n <= 0) return 60
        val hist = IntArray(256)
        var unsat = 0
        for (i in 0 until n) {
            val v = data[i].toInt() and 0xFF
            if (v < SAT_LEVEL) {
                hist[v]++
                unsat++
            }
        }
        if (unsat < n / 5) {
            val all = IntArray(256)
            for (i in 0 until n) all[data[i].toInt() and 0xFF]++
            return percentile995(all, n)
        }
        return percentile995(hist, unsat)
    }

    /** 从最亮往下数，累计到 0.5% 的像素就停：这个灰度当白点（下限 60） */
    private fun percentile995(hist: IntArray, total: Int): Int {
        var acc = 0
        val target = (total * 0.005).toInt().coerceAtLeast(1)
        for (v in 255 downTo 0) {
            acc += hist[v]
            if (acc >= target) return maxOf(60, v)
        }
        return 60
    }

    internal data class PreviewRange(val black: Int, val white: Int) {
        fun grey(value: Int): Int = ((value - black) * 255 / (white - black)).coerceIn(0, 255)
    }

    /**
     * 天文相机先在无符号 16 位域内找背景和噪声范围，最后一步才量化到屏幕灰度。
     * 取中间 68% 的样本估计底噪，极亮星和热像素不会决定显示增益。
     * 只读取处理后的宽帧，不会把拉伸后的值送回检星、暗场、饱和判定或解算。
     */
    internal fun astroRange(words: ShortArray, count: Int, bits: Int): PreviewRange {
        val n = minOf(count, words.size)
        val hist = IntArray(1 shl 16)
        var usable = 0
        for (i in 0 until n) {
            val value = words[i].toInt() and 0xffff
            if (value < (SAT_LEVEL shl 8)) {
                hist[value]++
                usable++
            }
        }
        if (usable == 0 || usable < n / 5) return PreviewRange(0, 65535)
        val lowRank = (usable * 0.16).toInt()
        val midRank = usable / 2
        val highRank = (usable * 0.84).toInt()
        var low = -1
        var mid = -1
        var high = 0
        var cumulative = 0
        for (v in hist.indices) {
            cumulative += hist[v]
            if (low == -1 && cumulative > lowRank) low = v
            if (mid == -1 && cumulative > midRank) mid = v
            if (cumulative > highRank) {
                high = v
                break
            }
        }
        val step = 1 shl (16 - (bits.takeIf { it in 8..16 } ?: 16))
        val noise = maxOf(mid - low, high - mid, step)
        return PreviewRange((mid - 2 * noise).coerceAtLeast(0), (mid + 10 * noise).coerceAtMost(65535))
    }

    /** 主画面与锁星放大窗共用宽帧显示，裁块只复制窗口覆盖的像素。 */
    internal fun astroPixels(
        f: FrameHub.Frame, x: Int = 0, y: Int = 0, width: Int = f.width, height: Int = f.height,
    ): IntArray? {
        val source = f.wide ?: return null
        if (f.uvcSamples != 0 || source.size < f.width * f.height) return null
        val count = width * height
        val words = if (x == 0 && y == 0 && width == f.width && height == f.height) source else {
            val crop = ShortArray(count)
            val columns = minOf(width, f.width - x)
            for (row in 0 until minOf(height, f.height - y)) {
                val start = (row + y) * f.width + x
                source.copyInto(crop, row * width, start, start + columns)
            }
            crop
        }
        val range = astroRange(words, count, f.wideBits)
        return IntArray(count) { i ->
            val g = range.grey(words[i].toInt() and 0xffff)
            0xff000000.toInt() or (g * 0x010101)
        }
    }

    /** UVC 和手动白点沿用原来的亮度映射。 */
    fun toBitmap(f: FrameHub.Frame, whitePoint: Int = 0): Bitmap {
        val w = f.width
        val h = f.height
        val total = w * h
        if (whitePoint <= 0) astroPixels(f)?.let {
            return Bitmap.createBitmap(it, w, h, Bitmap.Config.ARGB_8888)
        }
        val px = IntArray(total)
        val n = minOf(total, f.data.size)

        // 白点：传了固定白点（UVC 降噪面板）就用固定值，否则按 99.5% 分位自动定
        val wp = if (whitePoint > 0) whitePoint else autoWhitePoint(f.data, n)
        val gain = 255.0 / wp.coerceAtLeast(60)
        for (i in 0 until n) {
            val g = ((f.data[i].toInt() and 0xFF) * gain).toInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
