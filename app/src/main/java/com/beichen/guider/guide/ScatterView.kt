package com.beichen.guider.guide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.beichen.guider.ui.theme.BeichenColors
import com.beichen.guider.ui.theme.toAndroidInt
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 散点图：PHD2「显示散点图」那个面板。
 * 每个采样点画在 (赤经误差, 赤纬误差) 平面上，参考圈与曲线共用单位，
 * 点越往里聚说明越稳；偏心/拖尾说明有系统漂移。
 */
class ScatterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val maxPoints = 400
    private val pts = ArrayDeque<Pair<Float, Float>>()
    private var unit = "px"

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF1F2D44")
        strokeWidth = 1f
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FF1D2B40")
        strokeWidth = 1f
    }
    private val ringTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF6F82A0")
        textSize = 18f
    }
    private val raPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5EB8FF")
        strokeWidth = 1.6f
    }
    private val decPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF2A555")
        strokeWidth = 1.6f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF9AABC2")
        textSize = 18f
    }

    fun addPoint(ra: Double, dec: Double, angular: Boolean = false) {
        val next = if (angular) "″" else "px"
        if (unit != next) {
            clear()
            unit = next
        }
        if (pts.size >= maxPoints) pts.removeFirst()
        pts.addLast(ra.toFloat() to dec.toFloat())
        postInvalidateOnAnimation()
    }

    fun clear() {
        pts.clear()
        postInvalidateOnAnimation()
    }

    fun applyTheme(p: BeichenColors) {
        axisPaint.color = p.surfaceHighest.toAndroidInt()
        ringPaint.color = p.border.toAndroidInt()
        ringTextPaint.color = p.textMuted.toAndroidInt()
        raPaint.color = p.raColor.toAndroidInt()
        decPaint.color = p.decColor.toAndroidInt()
        textPaint.color = p.textSecondary.toAndroidInt()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val d = resources.displayMetrics.density
        val radius = min(w, h) / 2f - 10f * d

        canvas.drawLine(0f, cy, w, cy, axisPaint)
        canvas.drawLine(cx, 0f, cx, h, axisPaint)

        // 自适应量程：至少 2，最大点撑到 1.1 倍
        var peak = 2f
        for (p in pts) peak = max(peak, max(abs(p.first), abs(p.second)))
        val range = peak * 1.1f
        val pxPerUnit = radius / range

        textPaint.textSize = 8.5f * d
        ringTextPaint.textSize = 7.5f * d

        val rings = floatArrayOf(0.5f, 1f, 1.5f, 2f)
        val compact = radius < 44f * d
        for (r in rings) {
            if (r > range) break
            canvas.drawCircle(cx, cy, r * pxPerUnit, ringPaint)
            if (!compact || r == 1f) {
                val lbl = if (r % 1f == 0f) r.toInt().toString() else "%.1f".format(r)
                val tx = cx + r * pxPerUnit + 2f * d
                if (tx + ringTextPaint.measureText(lbl) < w - 3f * d) {
                    canvas.drawText(lbl, tx, cy - 2f * d, ringTextPaint)
                }
            }
        }

        var first = true
        var sx = 0.0f
        var sy = 0.0f
        var sxx = 0.0f
        var syy = 0.0f
        var n = 0
        for (p in pts) {
            val x = cx + p.first * pxPerUnit
            val y = cy - p.second * pxPerUnit
            canvas.drawCircle(x, y, 2.2f, raPaint)
            if (first) {
                canvas.drawLine(cx, cy, x, y, decPaint)
                first = false
            }
            sx += p.first
            sy += p.second
            sxx += p.first * p.first
            syy += p.second * p.second
            n++
        }

        val rmsRa = if (n > 0) sqrt(sxx / n) else 0f
        val rmsDec = if (n > 0) sqrt(syy / n) else 0f
        val rmsTot = if (n > 0) sqrt((sxx + syy) / n) else 0f
        val pad = 4f * d
        val topY = 10f * d
        val botY = h - 4f * d
        val available = w - 2 * pad
        fun drawLine(text: String, y: Float) {
            textPaint.textSize = 8.5f * d
            val tw = textPaint.measureText(text)
            if (tw > available) textPaint.textSize *= available / tw
            canvas.drawText(text, (w - textPaint.measureText(text)) / 2, y, textPaint)
        }
        val axes = if (compact) "R %.2f D %.2f" else "RA %.2f  DEC %.2f"
        val total = "总 %.2f".format(rmsTot)
        val summary = "$total  ±%.1f$unit".format(range)
        drawLine(if (textPaint.measureText(summary) <= available) summary else "$total $unit", botY)
        drawLine(axes.format(rmsRa, rmsDec), topY)
    }
}
