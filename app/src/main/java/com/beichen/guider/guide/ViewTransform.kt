package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.max

/**
 * 相机画面的「缩放 + 平移」变换（双指缩放、双指拖动）。
 *
 * 坐标系约定：
 *  - 每帧按等比放大铺满控件（CENTER_CROP），得到 fit 矩形（未缩放时的画面矩形，
 *    left/top 为负表示画面溢出被裁掉的部分）；这样宽屏下画面铺满四周，不留黑边；
 *  - 屏幕上一点 = (fit.left + fx*fit.w/frameW) * scale + tx，y 同理；
 *    这跟「把 ImageView 的 pivot 设成 (0,0)、再 setScale/translation」完全一致，
 *    所以叠加层和画面视图用的是同一套数字，缩放到哪，星点圈就画到哪。
 *  - 缩放以双指焦点为中心（焦点下的像素不动）；
 *  - 平移有边界：CENTER_CROP 下画面始终不小于视口，不许拖出黑边。
 *
 * 纯几何、不依赖 Android，方便单测（ViewTransformTest）。
 */
class ViewTransform {

    var viewW = 0
        private set
    var viewH = 0
        private set
    var frameW = 0
        private set
    var frameH = 0
        private set

    var scale = 1f
        private set
    var tx = 0f
        private set
    var ty = 0f
        private set

    val maxScale = 10f
    val minScale = 1f

    /** 未缩放时的等比铺满矩形（控件坐标；left/top 可为负，表示溢出被裁掉的部分） */
    data class Fit(val left: Float, val top: Float, val w: Float, val h: Float)

    fun setViewport(w: Int, h: Int) {
        if (w == viewW && h == viewH) return
        viewW = w
        viewH = h
        clamp()
    }

    fun setFrame(w: Int, h: Int) {
        if (w == frameW && h == frameH) return
        frameW = w
        frameH = h
        clamp()
    }

    val isIdentity: Boolean
        get() = abs(scale - 1f) < 0.01f && abs(tx) < 0.5f && abs(ty) < 0.5f

    fun fit(): Fit {
        if (viewW <= 0 || viewH <= 0) return Fit(0f, 0f, 0f, 0f)
        if (frameW <= 0 || frameH <= 0) return Fit(0f, 0f, viewW.toFloat(), viewH.toFloat())
        // CENTER_CROP：取较大缩放比，画面等比放大到铺满控件，多出的部分居中裁掉。
        // left/top 因此可能是负数（画面边缘落在控件之外），这正是「铺满、无黑边」的映射。
        val s = max(viewW.toFloat() / frameW, viewH.toFloat() / frameH)
        val w = frameW * s
        val h = frameH * s
        return Fit((viewW - w) / 2f, (viewH - h) / 2f, w, h)
    }

    /** 相机像素 (fx, fy) → 控件坐标 */
    fun toViewX(fx: Double): Float {
        val f = fit()
        val sx = if (frameW > 0) f.w / frameW else 1f
        return (f.left + fx.toFloat() * sx) * scale + tx
    }

    fun toViewY(fy: Double): Float {
        val f = fit()
        val sy = if (frameH > 0) f.h / frameH else 1f
        return (f.top + fy.toFloat() * sy) * scale + ty
    }

    /** 控件坐标 → 相机像素（点击选星用） */
    fun toFrameX(vx: Float): Double {
        val f = fit()
        val sx = if (frameW > 0 && f.w > 0) f.w / frameW else 1f
        if (sx == 0f || scale <= 0f) return 0.0
        return (((vx - tx) / scale - f.left) / sx).toDouble()
    }

    fun toFrameY(vy: Float): Double {
        val f = fit()
        val sy = if (frameH > 0 && f.h > 0) f.h / frameH else 1f
        if (sy == 0f || scale <= 0f) return 0.0
        return (((vy - ty) / scale - f.top) / sy).toDouble()
    }

    /** 双指缩放：焦点 (focusX, focusY) 下的画面内容保持不动 */
    fun applyZoom(factor: Float, focusX: Float, focusY: Float) {
        if (factor <= 0f || factor.isNaN()) return
        val z0 = scale
        val z1 = (z0 * factor).coerceIn(minScale, maxScale)
        if (abs(z1 - z0) < 0.0005f) return
        val baseX = (focusX - tx) / z0
        val baseY = (focusY - ty) / z0
        scale = z1
        tx = focusX - baseX * z1
        ty = focusY - baseY * z1
        clamp()
    }

    fun pan(dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        tx += dx
        ty += dy
        clamp()
    }

    fun reset() {
        scale = 1f
        tx = 0f
        ty = 0f
    }

    /** 画面比视口小时居中；比视口大时不许拖出黑边 */
    private fun clamp() {
        val f = fit()
        if (f.w <= 0f || f.h <= 0f) {
            tx = 0f
            ty = 0f
            return
        }
        val sw = f.w * scale
        val sh = f.h * scale
        val vw = viewW.toFloat()
        val vh = viewH.toFloat()

        tx = if (sw <= vw) {
            (vw - sw) / 2f - f.left * scale
        } else {
            val lo = vw - (f.left * scale + sw)   // 右边缘贴住视口右边
            val hi = -f.left * scale               // 左边缘贴住视口左边
            tx.coerceIn(lo, hi)
        }
        ty = if (sh <= vh) {
            (vh - sh) / 2f - f.top * scale
        } else {
            val lo = vh - (f.top * scale + sh)
            val hi = -f.top * scale
            ty.coerceIn(lo, hi)
        }
    }
}
