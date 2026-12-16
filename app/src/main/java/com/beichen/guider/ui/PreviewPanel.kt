package com.beichen.guider.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs

internal enum class PreviewPanel {
    CLEAN, QUICK, FULL;

    fun tap() = if (this == FULL) CLEAN else FULL

    /** 坐标均为 dp。避开系统手势区，短划切一档，长划直达。 */
    fun swipe(fromRight: Float, systemEdge: Float, dx: Float, dy: Float): PreviewPanel {
        val edge = maxOf(systemEdge + 6f, 24f)
        if (fromRight < edge || abs(dx) < maxOf(32f, abs(dy) * 1.5f)) return this
        if (dx < 0 && fromRight > edge + 144f) return this
        return when {
            dx <= -92f -> FULL
            dx >= 92f -> CLEAN
            dx < 0 -> if (this == CLEAN) QUICK else FULL
            else -> if (this == FULL) QUICK else CLEAN
        }
    }
}

// 仅挂在画布上。刻度尺、按钮和输入控件在上层，拥有自己的完整手势。
internal fun Modifier.previewGesture(level: PreviewPanel, systemEdge: Float, changePanel: (PreviewPanel) -> Unit) =
    semantics {
        onClick(if (level == PreviewPanel.FULL) "净屏取景" else "展开参数") { changePanel(level.tap()); true }
    }.pointerInput(level, systemEdge) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val right = (size.width - down.position.x) / density
            var moved = false
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed) break
                val delta = change.position - down.position
                if (delta.getDistance() > viewConfiguration.touchSlop) moved = true
                if (!change.pressed) {
                    val next = if (!moved && change.uptimeMillis - down.uptimeMillis < 500) level.tap()
                        else level.swipe(right, systemEdge, delta.x / density, delta.y / density)
                    if (next != level) {
                        change.consume()
                        changePanel(next)
                    }
                    break
                }
            }
        }
    }
