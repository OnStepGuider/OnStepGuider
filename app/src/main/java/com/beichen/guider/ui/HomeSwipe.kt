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
import com.beichen.guider.ui.components.BeichenTab
import kotlin.math.abs

/** 列表还没回到顶部时，整次操作都交给它。到顶后下一次下滑才回主页。 */
internal fun Modifier.workspaceVerticalScroll(): Modifier = composed {
    val scroll = rememberScrollState()
    reserveWorkspaceDrag { scroll.canScrollBackward || scroll.isScrollInProgress }.verticalScroll(scroll)
}

/** 首页列表能继续往下读时，上滑优先滚动列表。横滑仍可换选中项。 */
internal fun Modifier.homeVerticalScroll(): Modifier = composed {
    val scroll = rememberScrollState()
    reserveWorkspaceDrag(verticalOnly = true) { scroll.canScrollForward || scroll.isScrollInProgress }
        .verticalScroll(scroll)
}

/** 命中刻度尺或可滚动区域时优先保留原有手势，不消费按下事件。 */
internal fun Modifier.reserveWorkspaceDrag(
    verticalOnly: Boolean = false, reserve: () -> Boolean = { true },
): Modifier = composed {
    val host = LocalView.current.context as? MainActivity ?: return@composed this
    val current by androidx.compose.runtime.rememberUpdatedState(reserve)
    pointerInput(host, verticalOnly) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (current()) host.reserveWorkspaceDrag(verticalOnly)
        }
    }
}

internal object HomeSwipePolicy {
    fun downward(dx: Float, dy: Float) = dy > abs(dx) * 1.25f

    fun horizontal(dx: Float, dy: Float) = abs(dx) > abs(dy) * 1.25f

    /** 一次只换一格，星图仍由点击直接进入，不加入上下滑动的工作区。 */
    fun neighbor(current: BeichenTab, dxDp: Float, velocityXDp: Float, rtl: Boolean): BeichenTab {
        if (current == BeichenTab.SKYCHART || abs(dxDp) < 24f) return current
        val speed = if (dxDp < 0) -velocityXDp else velocityXDp
        if (speed < -650f || (abs(dxDp) < 48f && speed < 800f)) return current
        val step = if ((dxDp < 0) != rtl) 1 else -1
        return BeichenTab.byIndex(current.index + step)?.takeUnless { it == BeichenTab.SKYCHART } ?: current
    }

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
    private val atHome: () -> Boolean,
    private val canStart: (MotionEvent) -> Boolean,
    private val eligible: () -> Boolean,
    private val start: () -> Unit,
    private val switchModule: (dxDp: Float, velocityXDp: Float) -> Unit,
    private val release: (Boolean) -> Unit,
) {
    private enum class Phase { IDLE, WATCH, DRAG, HORIZONTAL, DISCARD }
    private var phase by mutableStateOf(Phase.IDLE)
    val dragging get() = phase == Phase.DRAG
    private val captured get() = dragging || phase == Phase.HORIZONTAL
    private var fromHome = false
    private var verticalReserved = false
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

    fun reserve(verticalOnly: Boolean = false) {
        if (phase != Phase.WATCH) return
        if (verticalOnly) verticalReserved = true else stop(Phase.IDLE)
    }

    fun reset() {
        stop(if (captured || phase == Phase.DISCARD) Phase.DISCARD else Phase.IDLE)
        offset = 0f
    }

    fun intercept(event: MotionEvent, cancelChild: (MotionEvent) -> Unit): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (dragging) release(fromHome)
            stop(Phase.IDLE)
            if (canStart(event) && eligible()) {
                fromHome = atHome()
                verticalReserved = false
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
            val consume = captured
            val rollback = dragging
            stop(if (consume && !ended) Phase.DISCARD else Phase.IDLE)
            if (rollback) release(fromHome)
            return consume
        }
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        velocity?.addMovement(event)
        if (phase == Phase.WATCH) {
            if (ended) {
                reserve()
                return false
            }
            if (maxOf(abs(dx), abs(dy)) <= slop) return false
            val horizontal = fromHome && HomeSwipePolicy.horizontal(dx, dy)
            val vertical = !verticalReserved && HomeSwipePolicy.downward(dx, if (fromHome) -dy else dy)
            if ((!horizontal && !vertical) || !eligible()) {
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
            phase = if (horizontal) Phase.HORIZONTAL else Phase.DRAG
            if (dragging) start()
        }
        val density = workspace.resources.displayMetrics.density
        if (phase == Phase.HORIZONTAL) {
            if (ended) {
                velocity?.computeCurrentVelocity(1000)
                val speed = (velocity?.xVelocity ?: 0f) / density
                stop(Phase.IDLE)
                if (atHome() && eligible()) switchModule(dx / density, speed)
            }
            return true
        }
        val height = workspace.height.toFloat()
        val travel = ((if (fromHome) -dy else dy) - slop).coerceIn(0f, height)
        offset = if (fromHome) height - travel else travel
        workspace.translationY = offset
        if (ended) {
            velocity?.computeCurrentVelocity(1000)
            val speed = (velocity?.yVelocity ?: 0f) / density
            stop(Phase.IDLE)
            val commit = eligible() && HomeSwipePolicy.commit(
                travel / density, height / density, if (fromHome) -speed else speed,
            )
            // 中途出现弹层或手势距离不足时，退回开始拖动的页面。
            release(if (fromHome) !commit else commit)
        }
        return true
    }
}
