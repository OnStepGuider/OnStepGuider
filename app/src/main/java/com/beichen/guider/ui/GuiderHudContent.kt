package com.beichen.guider.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import com.beichen.guider.R
import kotlin.math.roundToInt

/**
 * 横屏外框始终按全展尺寸排版。全展到半展之间仅调整曲线卡片内部的尺寸，
 * 半展到收起只平移和裁切。外层预览和底部 Compose 控件不跟着手指反复测量。
 */
class GuiderHudContent(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val chart by lazy { findViewById<View>(R.id.graphPanel) }
    private val algorithm by lazy { findViewById<View>(R.id.algoStrip) }
    private val controls by lazy { findViewById<View>(R.id.bottomSection) }
    private val crop = Rect()
    private var fullChartHeight = 0
    private var track: HudStops? = null
    private var offset = 0f
    private var showChart = true

    internal fun configure(stops: HudStops?, graphEnabled: Boolean) {
        track = stops
        showChart = graphEnabled
        if (stops == null) {
            clipBounds = null
            chart.alpha = 1f
            algorithm.alpha = 1f
            controls.alpha = 1f
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        fullChartHeight = chart.measuredHeight
    }

    private fun measureChart(w: Int, h: Int) {
        if (chart.measuredWidth != w || chart.measuredHeight != h) {
            chart.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // 新的导星读数也可能触发布局，先还原曲线占位，避免底部控件随之跳动。
        if (track != null) measureChart(r - l, fullChartHeight)
        super.onLayout(changed, l, t, r, b)
        slideTo(offset)
    }

    internal fun slideTo(x: Float) {
        offset = x
        val stops = track ?: return
        if (width != stops.fullWidth || height == 0) return
        val fraction = (x / stops.half).coerceIn(0f, 1f)
        val compactHeight = minOf(height, (148 * resources.displayMetrics.density).roundToInt())
        val w = width - minOf(stops.half, x).roundToInt()
        val h = fullChartHeight + ((compactHeight - fullChartHeight) * fraction).roundToInt()
        val top = ((height - compactHeight) * fraction / 2f).roundToInt()
        val footerAlpha = (1f - fraction * 2f).coerceAtLeast(0f)
        val footerVisibility = if (footerAlpha == 0f) INVISIBLE else VISIBLE
        algorithm.visibility = footerVisibility
        controls.visibility = footerVisibility
        algorithm.alpha = footerAlpha
        controls.alpha = footerAlpha
        chart.alpha = if (showChart) 1f else fraction
        chart.visibility = if (showChart || fraction > 0f) VISIBLE else INVISIBLE
        if (chart.left != 0 || chart.top != top || chart.width != w || chart.height != h) {
            measureChart(w, h)
            chart.layout(0, top, w, top + h)
        }
        // 保留屏幕右侧的安全留白，不让滑出的按钮残留在挖孔区。
        crop.set(0, 0, width - x.roundToInt(), height)
        clipBounds = crop
        visibility = if (x >= stops.end) INVISIBLE else VISIBLE
    }
}
