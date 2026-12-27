package com.beichen.guider.ui

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.beichen.guider.databinding.ActivityMainBinding
import kotlin.math.abs

/** 把手与曲线共用一条滑轨，防止松手回弹和布局动画同时改变位置。 */
internal class GuiderHudGesture(
    private val b: ActivityMainBinding,
    private val onOffset: (Float) -> Unit,
    private val onLevel: (GuiderHudLevel) -> Unit,
) : View.OnTouchListener {
    private val configuration = ViewConfiguration.get(b.root.context)
    private val density get() = b.root.resources.displayMetrics.density
    private var track: HudStops? = null
    private var target = GuiderHudLevel.FULL
    private var animation: ValueAnimator? = null
    private var tracker: VelocityTracker? = null
    private var touched: View? = null
    private var downX = 0f
    private var downY = 0f
    private var start = 0f
    private var dragging = false
    private var rejected = false

    fun bind() {
        for (handle in listOf(b.hudHandleLand, b.hudHandlePortrait)) {
            handle.setOnClickListener { settle(cycleHudLevelOnTap(target)) }
            handle.setOnTouchListener(this)
        }
        b.graphPanel.setOnTouchListener(this)
        // 收起后，细把手周围的画面也可以向左拉开。事件继续交给原画布处理点星和双指缩放。
        b.overlay.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && track != null && target == GuiderHudLevel.COLLAPSED) {
                val safeRight = (b.rightCol.layoutParams as android.view.ViewGroup.MarginLayoutParams).marginEnd
                val distance = view.width - event.x - safeRight
                if (distance in 0f..(144f * density)) onTouch(view, event)
            } else if (touched === view) onTouch(view, event)
            false
        }
    }

    fun expand() = settle(GuiderHudLevel.FULL)
    fun restore(level: GuiderHudLevel) = settle(level)
    fun collapse() = settle(GuiderHudLevel.COLLAPSED)

    fun configure(stops: HudStops?) {
        if (stops != track) {
            track = stops
            reset()
        } else if (stops != null) {
            onOffset(b.rightCol.translationX)
        }
    }

    fun reset() {
        animation?.cancel()
        releaseTouch()
        b.rightCol.translationY = 0f
        onOffset(track?.position(target) ?: 0f)
    }

    private fun releaseTouch() {
        touched?.parent?.requestDisallowInterceptTouchEvent(false)
        touched = null
        tracker?.recycle()
        tracker = null
    }

    private fun settle(level: GuiderHudLevel, speed: Float = 0f) {
        animation?.cancel()
        val stops = track
        if (level != target) {
            target = level
            onLevel(level)
        }
        if (stops == null) {
            b.rightCol.translationY = 0f
            return
        }
        val from = b.rightCol.translationX
        val to = stops.position(level)
        if (abs(to - from) < 1f) {
            onOffset(to)
            return
        }
        animation = ValueAnimator.ofFloat(from, to).apply {
            duration = stops.durationMs(to - from, speed)
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener { onOffset(it.animatedValue as Float) }
            start()
        }
    }

    // 事件在跟手移动的子视图坐标系中。按屏幕坐标测速，避免视图位移抵消手指速度。
    private fun trackVelocity(event: MotionEvent) {
        val dx = event.rawX - event.x
        val dy = event.rawY - event.y
        event.offsetLocation(dx, dy)
        tracker?.addMovement(event)
        event.offsetLocation(-dx, -dy)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val stops = track
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (touched != null) return false
            animation?.cancel()
            touched = view
            downX = event.rawX
            downY = event.rawY
            start = b.rightCol.translationX
            dragging = false
            rejected = false
            tracker = VelocityTracker.obtain()
            trackVelocity(event)
            return true
        }
        if (touched !== view) return true
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            releaseTouch()
            settle(target)
            return true
        }

        trackVelocity(event)
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        val primary = if (stops != null) dx else dy
        val cross = if (stops != null) dy else dx
        val slop = configuration.scaledTouchSlop
        if (!dragging && !rejected && maxOf(abs(primary), abs(cross)) > slop) {
            dragging = abs(primary) >= abs(cross)
            rejected = !dragging
            if (dragging) view.parent.requestDisallowInterceptTouchEvent(true)
        }
        if (dragging) {
            if (stops != null) onOffset(stops.drag(start, dx))
            else b.rightCol.translationY = dy.coerceIn(-56f * density, 150f * density)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
            val speed = tracker?.xVelocity ?: 0f
            releaseTouch()
            when {
                rejected -> settle(target)
                !dragging -> if (view === b.graphPanel || view === b.overlay) settle(target) else view.performClick()
                stops == null -> settle(resolveNextHudLevel(target, dy, 42f * density, 135f * density))
                else -> settle(stops.settle(b.rightCol.translationX, speed, 360f * density), speed)
            }
        }
        return true
    }
}
