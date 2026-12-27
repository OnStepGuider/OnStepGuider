package com.beichen.guider.ui

import androidx.compose.ui.geometry.Rect

internal enum class TourEdge { ABOVE, BELOW, LEFT, RIGHT, NONE }

/** All dimensions are in dp. Keep the bubble next to its anchor even when the text is short. */
internal data class TourSlot(val bounds: Rect, val target: Rect?, val edge: TourEdge) {
    fun place(w: Float, h: Float): Rect {
        val center = target?.center ?: bounds.center
        val x = when (edge) {
            TourEdge.LEFT -> bounds.right - w
            TourEdge.RIGHT -> bounds.left
            else -> (center.x - w / 2).coerceIn(bounds.left, maxOf(bounds.left, bounds.right - w))
        }
        val y = when (edge) {
            TourEdge.ABOVE -> bounds.bottom - h
            TourEdge.BELOW -> bounds.top
            else -> (center.y - h / 2).coerceIn(bounds.top, maxOf(bounds.top, bounds.bottom - h))
        }
        return Rect(x, y, x + w, y + h)
    }
}

/** Split around STOP first. A large target may have to sit under the bubble, STOP never does. */
internal fun tourSlot(screen: Rect, target: Rect?, stop: Rect, width: Float, height: Float): TourSlot {
    val keepOut = stop.inflate(5f)
    val safe = if (!screen.overlaps(keepOut)) listOf(screen) else listOf(
        screen.copy(top = keepOut.bottom), screen.copy(bottom = keepOut.top),
        screen.copy(right = keepOut.left), screen.copy(left = keepOut.right),
    ).filterNot { it.isEmpty }.ifEmpty { listOf(screen) }
    fun Rect.fit() = minOf(width, this.width) * minOf(height, this.height)
    val fallback = TourSlot(safe.maxBy { it.fit() }, null, TourEdge.NONE)
    if (target == null || target.isEmpty) return fallback
    val gap = 12f
    val candidates = listOf(
        TourEdge.BELOW to screen.copy(top = target.bottom + gap),
        TourEdge.ABOVE to screen.copy(bottom = target.top - gap),
        TourEdge.RIGHT to screen.copy(left = target.right + gap),
        TourEdge.LEFT to screen.copy(right = target.left - gap),
    )
    // Touching the target-facing edge ensures the pointer doesn't point across a STOP button.
    return candidates.flatMap { (edge, room) ->
        safe.mapNotNull { area ->
            val space = room.intersect(area)
            if (space.width < minOf(254f, screen.width) || space.height < minOf(136f, screen.height)) {
                return@mapNotNull null
            }
            val aligned = when (edge) {
                TourEdge.BELOW -> space.top == room.top
                TourEdge.ABOVE -> space.bottom == room.bottom
                TourEdge.LEFT -> space.right == room.right
                TourEdge.RIGHT -> space.left == room.left
                TourEdge.NONE -> false
            } && if (edge == TourEdge.BELOW || edge == TourEdge.ABOVE) {
                target.center.x in space.left..space.right
            } else target.center.y in space.top..space.bottom
            if (aligned) TourSlot(space, target, edge) else null
        }
    }.maxByOrNull { it.bounds.fit() } ?: fallback
}
