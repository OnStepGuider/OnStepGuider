package com.beichen.guider.guide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.beichen.guider.ui.theme.BeichenColors
import com.beichen.guider.ui.theme.toAndroidInt
import kotlin.math.abs
import kotlin.math.max

/**
 * 导星误差曲线。UVC 使用当前锁星时的角秒比例，其他来源沿用像素。
 * 青线 = 校准后的赤经误差，橙线 = 校准后的赤纬误差，
 * 上下 ±range，切换单位时清除旧点。
 */
class GuideTraceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val maxSamples = 120
    private val xErr = ArrayDeque<Float>()
    private val yErr = ArrayDeque<Float>()
    private var range = 3f
    private var unit = "px"

    private val raPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5EB8FF")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val decPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF2A555")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF1F2D44")
        strokeWidth = 1.2f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#14FFFFFF")
        strokeWidth = 1f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f, 6f), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF6F82A0")
        textSize = 20f
    }

    fun addSample(ra: Double, dec: Double, angular: Boolean = false) {
        val next = if (angular) "″" else "px"
        if (unit != next) {
            clear()
            unit = next
        }
        if (xErr.size >= maxSamples) xErr.removeFirst()
        if (yErr.size >= maxSamples) yErr.removeFirst()
        xErr.addLast(ra.toFloat())
        yErr.addLast(dec.toFloat())

        // 纵轴自适应，至少 ±3
        var peak = 3f
        for (v in xErr) peak = max(peak, abs(v))
        for (v in yErr) peak = max(peak, abs(v))
        range = peak * 1.15f
        postInvalidateOnAnimation()
    }

    fun clear() {
        xErr.clear()
        yErr.clear()
        postInvalidateOnAnimation()
    }

    fun applyTheme(p: BeichenColors) {
        raPaint.color = p.raColor.toAndroidInt()
        decPaint.color = p.decColor.toAndroidInt()
        axisPaint.color = p.surfaceHighest.toAndroidInt()
        gridPaint.color = p.borderSubtle.toAndroidInt()
        textPaint.color = p.textMuted.toAndroidInt()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        textPaint.textSize = 10f * d
        val w = width.toFloat()
        val h = height.toFloat()
        val mid = h / 2f

        // 网格参考线（±50% 刻度）+ 零误差中轴
        canvas.drawLine(0f, h * 0.25f, w, h * 0.25f, gridPaint)
        canvas.drawLine(0f, h * 0.75f, w, h * 0.75f, gridPaint)
        canvas.drawLine(0f, mid, w, mid, axisPaint)

        if (xErr.size < 2) {
            val hint = "等待导星采样"
            val tw = textPaint.measureText(hint)
            val baseline = if (h < 36f * d) mid - (textPaint.ascent() + textPaint.descent()) / 2f
                else mid - 6f * d
            canvas.drawText(hint, (w - tw) / 2f, baseline, textPaint)
            return
        }

        val step = w / (maxSamples - 1).toFloat()
        drawSeries(canvas, xErr, step, mid, raPaint)
        drawSeries(canvas, yErr, step, mid, decPaint)

        val lastX = xErr.lastOrNull() ?: 0f
        val lastY = yErr.lastOrNull() ?: 0f
        canvas.drawText(
            "RA %+.2f $unit   DEC %+.2f $unit   ±%.1f".format(lastX, lastY, range),
            4f * d, 13f * d, textPaint
        )
    }

    private fun drawSeries(
        canvas: Canvas,
        data: ArrayDeque<Float>,
        step: Float,
        mid: Float,
        paint: Paint,
    ) {
        val path = Path()
        var i = 0
        for (v in data) {
            val x = i * step
            val y = mid - (v / range) * (mid - 4f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            i++
        }
        canvas.drawPath(path, paint)
    }
}
