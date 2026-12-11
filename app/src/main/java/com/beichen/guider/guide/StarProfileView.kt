package com.beichen.guider.guide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * 星点曲线：SNR（绿）与 HFD（橙）随时间的走向。
 *
 * 对应 PHD2 的「星点图 / Star profile」窗口——一看到 HFD 往上跑就知道焦点跑了，
 * SNR 掉下来是云或者露水；丢星的帧用红色竖线标出来。
 */
class StarProfileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val snrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF68D391")
        strokeWidth = 2f
    }
    private val hfdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF6AD55")
        strokeWidth = 2f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF2A3644")
        strokeWidth = 1f
    }
    private val lostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66F16D6D")
        strokeWidth = 2f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF8FA1B3")
        textSize = 20f
    }

    private var points: List<StarPoint> = emptyList()

    fun update(list: List<StarPoint>) {
        points = list
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 10f || h < 10f) return

        canvas.drawLine(0f, h * 0.5f, w, h * 0.5f, gridPaint)

        val pts = points
        if (pts.size < 2) {
            canvas.drawText("星点曲线：等待数据", 8f, h * 0.5f - 6f, labelPaint)
            return
        }

        val maxSnr = max(20.0, pts.maxOf { it.snr })
        val maxHfd = max(4.0, pts.maxOf { it.hfd })

        // 丢星帧的竖线
        for ((i, p) in pts.withIndex()) {
            if (!p.lost) continue
            val x = i * w / (pts.size - 1)
            canvas.drawLine(x, 0f, x, h, lostPaint)
        }

        // SNR 曲线（上方）
        var prevX = 0f
        var prevY = 0f
        for ((i, p) in pts.withIndex()) {
            val x = i * w / (pts.size - 1)
            val y = (h * 0.5f) - (p.snr / maxSnr).toFloat() * (h * 0.45f)
            if (i > 0) canvas.drawLine(prevX, prevY, x, y, snrPaint)
            prevX = x
            prevY = y
        }

        // HFD 曲线（下方，越低越好）
        prevX = 0f
        prevY = 0f
        for ((i, p) in pts.withIndex()) {
            val x = i * w / (pts.size - 1)
            val y = (h * 0.5f) + (p.hfd / maxHfd).toFloat() * (h * 0.42f)
            if (i > 0) canvas.drawLine(prevX, prevY, x, y, hfdPaint)
            prevX = x
            prevY = y
        }

        val last = pts.last()
        canvas.drawText("SNR %.1f".format(last.snr), 6f, 22f, labelPaint)
        canvas.drawText("HFD %.1f".format(last.hfd), w - 90f, h - 8f, labelPaint)
    }
}

/** 给面板算一个「最近一次采样多久以前」的短文本 */
fun agoText(tMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val d = (nowMs - tMs) / 1000
    return when {
        d <= 1 -> "刚刚"
        d < 60 -> "${d}s 前"
        else -> "${d / 60}min 前"
    }
}

/** 供面板显示用的取样时间（避免和 SystemClock 混用） */
fun nowElapsed(): Long = SystemClock.elapsedRealtime()
