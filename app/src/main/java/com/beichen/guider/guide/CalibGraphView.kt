package com.beichen.guider.guide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * 校准向量图，照 PHD2「查看 → 校准数据」那张图的做法：
 * 以画面中心为原点，把「往西打脉冲星点实际走了多远」「往北走了多远」画成两根带方向箭头的向量，
 * 每打一步画一个小点，再叠一个半径为理论位移的虚线圆做对照。
 *
 * 坐标直接用相机像素坐标（x 向右、y 向下），和 PHD2 的显示一致，
 * 所以「西向向量朝右上」就说明相机 X 轴相对 RA 轴有个角度。
 */
class CalibGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var info: CalibrationInfo? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val raPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4FD1C5.toInt()
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val decPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF2A03D.toInt()
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val theoryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66AAAAAA
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    }
    private val stepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE8E8E8.toInt()
        textSize = 26f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        textSize = 24f
    }

    fun setData(d: CalibrationInfo?) {
        info = d
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = info
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f

        // 原点十字 + 参考圆
        canvas.drawLine(0f, cy, w, cy, axisPaint)
        canvas.drawLine(cx, 0f, cx, h, axisPaint)
        val r0 = min(w, h) * 0.42f
        canvas.drawCircle(cx, cy, r0, gridPaint)
        canvas.drawCircle(cx, cy, r0 * 0.5f, gridPaint)

        if (d == null) {
            hintPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("还没有校准数据", cx, cy, hintPaint)
            return
        }

        val wLen = d.lenWpx
        val nLen = d.lenNpx
        val maxLen = maxOf(wLen, nLen, d.theoryPx, 1.0)
        val scale = (r0 / maxLen).toFloat()

        // 理论位移圆（PHD2 校准目标 25px 那一圈）
        canvas.drawCircle(cx, cy, (d.theoryPx * scale).toFloat(), theoryPaint)
        hintPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(
            "虚线圆 = 理论位移 %.1f px".format(d.theoryPx),
            10f, h - 34f, hintPaint
        )

        drawVector(canvas, cx, cy, d.wDx, d.wDy, wLen, scale, d.wSteps, raPaint, "西 RA")
        if (d.decPxPerMs > 0.0) drawVector(canvas, cx, cy, d.nDx, d.nDy, nLen, scale, d.nSteps, decPaint, "北 DEC")

        // 原点
        canvas.drawCircle(cx, cy, 5f, stepPaint)

        // 夹角标注（PHD2 也是把两轴夹角直接印在图上）
        hintPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(
            if (d.decPxPerMs > 0.0) "两轴夹角 %.1f°（正常≈90°）".format(d.axisAngleDeg) else "仅校准了赤经轴",
            cx, h - 10f, hintPaint
        )
    }

    /** 用 (dx,dy) 只是取方向，长度用实测的总位移 lenPx，这样图上比例尺和数字对得上 */
    private fun drawVector(
        canvas: Canvas, cx: Float, cy: Float,
        dx: Double, dy: Double, lenPx: Double, scale: Float,
        steps: Int, paint: Paint, name: String,
    ) {
        val dir = hypot(dx, dy)
        val ux = if (dir > 1e-9) dx / dir else 1.0
        val uy = if (dir > 1e-9) dy / dir else 0.0
        val ex = cx + (ux * lenPx * scale).toFloat()
        val ey = cy + (uy * lenPx * scale).toFloat()

        canvas.drawLine(cx, cy, ex, ey, paint)

        // 箭头
        val ang = Math.atan2(uy, ux)
        val a1 = ang + Math.PI * 0.85
        val a2 = ang - Math.PI * 0.85
        val headPaint = Paint(paint).apply { style = Paint.Style.FILL }
        canvas.drawLine(ex, ey, ex + (16 * Math.cos(a1)).toFloat(), ey + (16 * Math.sin(a1)).toFloat(), headPaint)
        canvas.drawLine(ex, ey, ex + (16 * Math.cos(a2)).toFloat(), ey + (16 * Math.sin(a2)).toFloat(), headPaint)

        // 每一步一个小点（PHD2 校准图也是这个表现：一步一个点）
        val n = steps.coerceIn(1, 30)
        for (i in 1..n) {
            val t = i.toFloat() / n
            canvas.drawCircle(cx + (ex - cx) * t, cy + (ey - cy) * t, 3.2f, stepPaint)
        }

        // 标签别画到画布外面去（横屏时图窄，容易截断）
        val label = "%s %.1f px".format(name, lenPx)
        labelPaint.textAlign = Paint.Align.LEFT
        val tw = labelPaint.measureText(label)
        var lx = if (ux < 0) ex - 8f - tw else ex + 8f
        lx = lx.coerceIn(6f, (width - tw - 6f).coerceAtLeast(6f))
        canvas.drawText(label, lx, ey + if (uy > 0) 26f else -8f, labelPaint)
    }
}
