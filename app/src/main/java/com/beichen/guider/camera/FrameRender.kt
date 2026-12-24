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

    /** 显示用亮度拉伸：把 bg..white 拉到 0..255，免得暗星场一片黑或者在显示器上糊成一坨 */
    fun toBitmap(f: FrameHub.Frame, whitePoint: Int = 0): Bitmap {
        val w = f.width
        val h = f.height
        val total = w * h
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
