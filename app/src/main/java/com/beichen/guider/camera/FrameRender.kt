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

    /** 显示用亮度拉伸：把 bg..white 拉到 0..255，免得暗星场一片黑或者在显示器上糊成一坨 */
    fun toBitmap(f: FrameHub.Frame, whitePoint: Int = 0): Bitmap {
        val w = f.width
        val h = f.height
        val total = w * h
        val px = IntArray(total)

        // 白点：取 99.5% 分位（少量热噪点不影响），保证星点不死白、背景又不至于全黑
        var wp = whitePoint
        if (wp <= 0) {
            val hist = IntArray(256)
            val n = minOf(total, f.data.size)
            for (i in 0 until n) hist[f.data[i].toInt() and 0xFF]++
            // 从最亮往下数，累计到 0.5% 的像素就停：这个灰度当白点
            var acc = 0
            val target = (n * 0.005).toInt().coerceAtLeast(1)
            wp = 60
            for (v in 255 downTo 0) {
                acc += hist[v]
                if (acc >= target) { wp = maxOf(60, v); break }
            }
        }
        val gain = 255.0 / wp.coerceAtLeast(60)
        val n = minOf(total, f.data.size)
        for (i in 0 until n) {
            val g = ((f.data[i].toInt() and 0xFF) * gain).toInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
