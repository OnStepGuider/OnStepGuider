package com.beichen.guider.guide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.FrameRender
import com.beichen.guider.ui.theme.BeichenColors
import com.beichen.guider.ui.theme.toAndroidInt
import kotlin.math.max
import kotlin.math.min

/**
 * 星点图：PHD2 右侧那个 100×100 的星点放大窗。
 * 从最新一帧里裁出锁定星点周围 100×100 像素，拉满整块视图，
 * 中间画十字和锁定圈，看星点形状（对焦、拖线）一眼就知道。
 */
class StarImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    companion object {
        private const val CROP = 100
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF8FA1B3")
        textSize = 24f
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#80F6AD55")
        strokeWidth = 1.5f
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFF6AD55")
        strokeWidth = 2f
    }

    private var star: Star? = null
    private var frame: FrameHub.Frame? = null
    private var cacheKey = ""
    private var bitmap: Bitmap? = null

    /** 底部那行读数（主星 SNR / HFD / 用星数），由界面每帧写进来 */
    private var info = ""

    /** 主星丢了：画红框 + 红字，和 PHD2 丢星时整块变暗红一个意思 */
    private var lost = false

    private val lostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFF5555")
        textSize = 22f
    }
    private val lostFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFFF5555")
        strokeWidth = 3f
    }

    private var mutedTextColor: Int = Color.parseColor("#FF736F68")

    fun applyTheme(p: BeichenColors) {
        mutedTextColor = p.textMuted.toAndroidInt()
        textPaint.color = p.textSecondary.toAndroidInt()
        crossPaint.color = p.accent.copy(alpha = 0.55f).toAndroidInt()
        ringPaint.color = p.accent.toAndroidInt()
        lostPaint.color = p.danger.toAndroidInt()
        lostFramePaint.color = p.danger.toAndroidInt()
        postInvalidateOnAnimation()
    }

    fun updateInfo(text: String, starLost: Boolean) {
        info = text
        lost = starLost
        postInvalidateOnAnimation()
    }

    fun update(starStar: Star?, f: FrameHub.Frame?) {
        star = starStar
        frame = f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        // 正方形居中区域
        val side = min(w, h)
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        val rect = Rect(left.toInt(), top.toInt(), (left + side).toInt(), (top + side).toInt())

        val f = frame
        val s = star
        if (f == null || s == null) {
            val d = resources.displayMetrics.density
            textPaint.textSize = 9.5f * d
            textPaint.color = mutedTextColor
            val lbl = "等待锁星"
            val tw = textPaint.measureText(lbl)
            canvas.drawText(lbl, left + (side - tw) / 2f, top + side / 2f + 3f * d, textPaint)
            if (info.isNotEmpty()) {
                canvas.drawText(info, left + 4f * d, top + side - 6f * d, lostPaint.takeIf { lost } ?: textPaint)
            }
            if (lost) canvas.drawRect(rect, lostFramePaint)
            return
        }

        val bmp = ensureBitmap(f, s)
        if (bmp != null) {
            // 关键：位图本身就是裁好的 100×100，源矩形只能是整张图（0,0,CROP,CROP）。
            // 之前这里传的是「在整帧里的坐标」，源矩形落在 100×100 位图外面，Android 直接什么都不画，
            // 于是星点图只剩十字和圈、看不到星 —— 就是这个 bug。
            srcRect.set(0, 0, CROP, CROP)
            canvas.drawBitmap(bmp, srcRect, rect, null)
        }

        // 十字 + 锁定圈
        val cx = left + side / 2f
        val cy = top + side / 2f
        canvas.drawLine(left, cy, left + side, cy, crossPaint)
        canvas.drawLine(cx, top, cx, top + side, crossPaint)
        canvas.drawCircle(cx, cy, side * 0.18f, ringPaint)

        canvas.drawText("100×100  SNR %.1f".format(s.snr), left + 6f, top + 20f, textPaint)

        // 底部：HFD / 质量 / 用星数（星点侦测的读数，PHD2 状态栏那几项）
        if (info.isNotEmpty()) {
            canvas.drawText(info, left + 6f, top + side - 8f, if (lost) lostPaint else textPaint)
        }
        if (lost) canvas.drawRect(rect, lostFramePaint)
    }

    private val srcRect = Rect()

    /** 在 [s] 周围裁成 100×100 的 ARGB 位图，同一帧同一位置只做一次。 */
    private fun ensureBitmap(f: FrameHub.Frame, s: Star): Bitmap? {
        val half = CROP / 2
        val cx = s.x.toInt().coerceIn(half, max(half, f.width - half))
        val cy = s.y.toInt().coerceIn(half, max(half, f.height - half))
        val key = "${f.seq}:$cx:$cy:${f.width}"
        if (cacheKey == key) return bitmap
        cacheKey = key

        val x0 = cx - half
        val y0 = cy - half
        val pixels = FrameRender.astroPixels(f, x0, y0, CROP, CROP) ?: lumaCrop(f, x0, y0)
        val old = bitmap
        val nb = Bitmap.createBitmap(pixels, CROP, CROP, Bitmap.Config.ARGB_8888)
        bitmap = nb
        old?.recycle()
        return nb
    }

    private fun lumaCrop(f: FrameHub.Frame, x0: Int, y0: Int): IntArray {
        val pixels = IntArray(CROP * CROP)
        val hist = IntArray(256)
        for (row in 0 until CROP) {
            val sy = y0 + row
            if (sy < 0 || sy >= f.height) continue
            val base = sy * f.width
            for (col in 0 until CROP) {
                val sx = x0 + col
                if (sx < 0 || sx >= f.width) continue
                val v = f.data[base + sx].toInt() and 0xFF
                hist[v]++
                pixels[row * CROP + col] = v
            }
        }

        // 白点：取裁块里第 10 亮的像素（避开单个热噪点），星点就不会被整体压暗
        var acc = 0
        var white = 60
        for (v in 255 downTo 0) {
            acc += hist[v]
            if (acc >= 10) { white = max(60, v); break }
        }
        val gain = 255.0 / white

        for (i in pixels.indices) {
            val g = (pixels[i] * gain).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }

        return pixels
    }
}
