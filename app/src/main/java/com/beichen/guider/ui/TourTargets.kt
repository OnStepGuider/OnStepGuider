package com.beichen.guider.ui

import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView

internal class TourSession(
    val plan: TourPlan,
    val returnTab: Int,
    val returnHud: GuiderHudLevel,
    index: Int,
    directory: Boolean,
    val returnHome: Boolean = false,
    val returnTools: Boolean = false,
) {
    var index by mutableIntStateOf(index)
    var directory by mutableStateOf(directory)
    var fromStep = false
    val step get() = plan.stops[index]
    val target get() = if (directory) null else step.target
    var anchor: TourAnchor? = null
    var stopAnchor: LayoutCoordinates? = null
}

// 星图与抽屉有自己的 STOP。导览窗口在同一位置提供真实的停止操作。
internal fun Modifier.tourStopAnchor(sky: Boolean = false) = composed {
    val session = (LocalView.current.context as? MainActivity)?.tourSession ?: return@composed this
    val step = session.step
    val relevant = if (sky) step.target.startsWith("sky.") else
        step.settingsTab != null || step.assistantTab != null || step.target.startsWith("tool.")
    if (!relevant) return@composed this
    var coords by remember(session) { mutableStateOf<LayoutCoordinates?>(null) }
    DisposableEffect(session) {
        onDispose { if (session.stopAnchor === coords) session.stopAnchor = null }
    }
    onGloballyPositioned {
        coords = it
        session.stopAnchor = it
    }
}

// 不同 Compose 根共享 Activity 的窗口。只保留当前目标，在绘制前跟随抽屉动画和滚动位置。
internal class TourAnchor(val target: String, val coords: LayoutCoordinates)

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.tourTarget(id: String) = composed {
    val session = (LocalView.current.context as? MainActivity)?.tourSession
    if (session?.target != id) return@composed this
    val requester = remember { BringIntoViewRequester() }
    var anchor by remember(session, id) { mutableStateOf<TourAnchor?>(null) }
    DisposableEffect(session, id) {
        onDispose { if (session.anchor === anchor) session.anchor = null }
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    LaunchedEffect(anchor, configuration.screenWidthDp, configuration.screenHeightDp) {
        if (anchor != null) requester.bringIntoView()
    }
    bringIntoViewRequester(requester).onGloballyPositioned { coords ->
        if (anchor?.coords !== coords) anchor = TourAnchor(id, coords)
        session.anchor = anchor
    }
}

/** 原生控件与 Compose 统一使用 Activity 窗口坐标，只高亮实际可见的部分。 */
internal fun View.visibleTourBounds(): Rect? {
    if (!isShown) return null
    val clip = android.graphics.Rect()
    if (!getLocalVisibleRect(clip)) return null
    val origin = IntArray(2)
    getLocationInWindow(origin)
    return Rect((origin[0] + clip.left).toFloat(), (origin[1] + clip.top).toFloat(),
        (origin[0] + clip.right).toFloat(), (origin[1] + clip.bottom).toFloat())
}

internal fun LayoutCoordinates?.visibleTourBounds(): Rect? =
    this?.takeIf { it.isAttached }?.boundsInWindow()?.takeUnless { it.isEmpty }

internal fun TourSession.bounds(native: View?): Rect? = native?.visibleTourBounds()
    ?: anchor?.takeIf { it.target == target }?.coords.visibleTourBounds()
