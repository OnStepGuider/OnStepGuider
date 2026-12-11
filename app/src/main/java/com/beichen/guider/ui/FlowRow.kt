package com.beichen.guider.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import kotlin.math.max

/**
 * 会自己换行的横排容器：宽度不够就把排在后面的格子挪到下一行。
 *
 * 为什么要它：横屏右栏在真机上只有 ~400dp 宽，算法条一行放不下
 * （[RA 预测PEC] [预测权重 − 50% ＋] [反应权重 − 60% ＋] [限长 − 2500 ＋]），
 * 之前用 HorizontalScrollView，右侧的 ＋ 号和「方向」被推到屏幕外，看着像被遮挡。
 * 换成这个之后所有格子都能一眼看到，代价是多占一行高度。
 */
class FlowRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : ViewGroup(context, attrs, defStyle) {

    /** 格子之间的水平 / 垂直间距（px，由调用方按 dp 换算） */
    var hGap = 0
    var vGap = 0

    override fun generateDefaultLayoutParams(): LayoutParams =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(lp: LayoutParams): LayoutParams = MarginLayoutParams(lp)

    override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val availW = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)

        var lineW = 0
        var lineH = 0
        var totalH = 0
        var maxLineW = 0
        var any = false

        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            measureChildWithMargins(c, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val cw = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val ch = c.measuredHeight + lp.topMargin + lp.bottomMargin
            // 这一行放不下了 → 换行（单个格子比整行还宽时也只能让它独占一行）
            if (any && lineW + hGap + cw > availW) {
                totalH += lineH + vGap
                maxLineW = max(maxLineW, lineW)
                lineW = 0
                lineH = 0
            }
            if (lineW > 0) lineW += hGap
            lineW += cw
            lineH = max(lineH, ch)
            any = true
        }
        totalH += lineH
        maxLineW = max(maxLineW, lineW)

        val desiredW = maxLineW + paddingLeft + paddingRight
        val w = if (widthMode == MeasureSpec.UNSPECIFIED) desiredW else widthSize
        val desiredH = totalH + paddingTop + paddingBottom
        val h = when (heightMode) {
            MeasureSpec.EXACTLY -> heightSize
            MeasureSpec.AT_MOST -> minOf(desiredH, heightSize)
            else -> desiredH
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val right = width - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            val cw = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val ch = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > paddingLeft && x + hGap + cw > right) {
                x = paddingLeft
                y += lineH + vGap
                lineH = 0
            }
            if (x > paddingLeft) x += hGap
            c.layout(
                x + lp.leftMargin,
                y + lp.topMargin,
                x + lp.leftMargin + c.measuredWidth,
                y + lp.topMargin + c.measuredHeight,
            )
            x += cw
            lineH = max(lineH, ch)
        }
    }
}
