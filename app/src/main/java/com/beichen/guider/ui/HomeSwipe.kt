package com.beichen.guider.ui

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs

/** 列表还没回到顶部时，整次操作都交给它。到顶后下一次下滑才回主页。 */
internal fun Modifier.workspaceVerticalScroll(): Modifier = composed {
    val scroll = rememberScrollState()
    reserveWorkspaceDrag { scroll.canScrollBackward || scroll.isScrollInProgress }.verticalScroll(scroll)
}

/** 命中刻度尺或可滚动区域时优先保留原有手势，不消费按下事件。 */
internal fun Modifier.reserveWorkspaceDrag(reserve: () -> Boolean = { true }): Modifier = composed {
    val host = LocalView.current.context as? MainActivity ?: return@composed this
    val current by androidx.compose.runtime.rememberUpdatedState(reserve)
    pointerInput(host) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (current()) host.reserveWorkspaceDrag()
        }
    }
}

internal object HomeSwipePolicy {
    fun downward(dx: Float, dy: Float) = dy > abs(dx) * 1.25f

    fun commit(downDp: Float, heightDp: Float, velocityYDp: Float): Boolean {
        if (velocityYDp < -650f) return false
        return downDp >= minOf(heightDp * 0.22f, 108f) || (downDp >= 44f && velocityYDp >= 800f)
    }
}

/**
 * 工作区同时有原生 View 和 Compose。在 Activity 分发触摸时观察方向，
 * 确认接管才取消子控件的手势，后续事件（包括取消后的抬手）不再交给它。
 */
internal class HomeSwipe(
    private val workspace: View,
    private val canStart: (MotionEvent) -> Boolean,
    private val eligible: () -> Boolean,
    private val start: () -> Unit,
    private val release: (Boolean) -> Unit,
) {
    private enum class Phase { IDLE, WATCH, DRAG, DISCARD }
    private var phase by mutableStateOf(Phase.IDLE)
    val dragging get() = phase == Phase.DRAG
    private var downX = 0f
    private var downY = 0f
    private var velocity: VelocityTracker? = null
    private var slop = 0
    var offset by mutableFloatStateOf(0f)
        private set

    private fun stop(next: Phase) {
        velocity?.recycle()
        velocity = null
        phase = next
    }

    fun reserve() {
        if (phase == Phase.WATCH) stop(Phase.IDLE)
    }

    fun reset() {
        stop(if (dragging || phase == Phase.DISCARD) Phase.DISCARD else Phase.IDLE)
        offset = 0f
    }

    fun intercept(event: MotionEvent, cancelChild: (MotionEvent) -> Unit): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (dragging) release(false)
            stop(Phase.IDLE)
            if (canStart(event) && eligible()) {
                downX = event.rawX
                downY = event.rawY
                slop = ViewConfiguration.get(workspace.context).scaledTouchSlop
                velocity = VelocityTracker.obtain().apply { addMovement(event) }
                phase = Phase.WATCH
            }
            return false
        }
        if (phase == Phase.IDLE) return false
        val ended = action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP
        if (phase == Phase.DISCARD) {
            if (ended) stop(Phase.IDLE)
            return true
        }
        if (event.pointerCount != 1 || action == MotionEvent.ACTION_CANCEL) {
            val captured = dragging
            stop(if (captured && !ended) Phase.DISCARD else Phase.IDLE)
            if (captured) release(false)
            return captured
        }
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        velocity?.addMovement(event)
        if (!dragging) {
            if (ended) {
                reserve()
                return false
            }
            if (maxOf(abs(dx), abs(dy)) <= slop) return false
            if (!HomeSwipePolicy.downward(dx, dy) || !eligible()) {
                reserve()
                return false
            }
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                cancelChild(cancel)
            } finally {
                cancel.recycle()
            }
            phase = Phase.DRAG
            start()
        }
        val height = workspace.height.toFloat()
        offset = (dy - slop).coerceIn(0f, height)
        workspace.translationY = offset
        if (ended) {
            val density = workspace.resources.displayMetrics.density
            velocity?.computeCurrentVelocity(1000)
            val speed = (velocity?.yVelocity ?: 0f) / density
            stop(Phase.IDLE)
            release(eligible() && HomeSwipePolicy.commit(offset / density, height / density, speed))
        }
        return true
    }
}
