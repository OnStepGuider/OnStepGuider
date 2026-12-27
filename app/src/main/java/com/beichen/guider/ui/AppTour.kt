package com.beichen.guider.ui

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.beichen.guider.ui.components.*
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** 普通浮窗会按可用高度裁掉沉浸式顶栏。独立全屏窗口也能隔离触摸、按键和无障碍焦点。 */
@Composable
private fun TourWindow(onBack: () -> Unit, content: @Composable () -> Unit) {
    val host = LocalView.current.context
    val latestContent by rememberUpdatedState(content)
    val latestBack by rememberUpdatedState(onBack)
    DisposableEffect(host) {
        val dialog = ComponentDialog(host, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0f)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            if (Build.VERSION.SDK_INT >= 28) {
                attributes = attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            WindowInsetsControllerCompat(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        dialog.setContentView(ComposeView(host).apply {
            setContent {
                BackHandler { latestBack() }
                latestContent()
            }
        })
        dialog.setOnCancelListener { latestBack() }
        dialog.show()
        onDispose { dialog.dismiss() }
    }
}

@Composable
internal fun AppTour(
    session: TourSession,
    status: GuideIntro,
    root: View,
    viewFor: (String) -> View?,
    visit: (Int) -> Unit,
    close: () -> Unit,
    action: (Boolean) -> Unit,
) {
    fun dismiss() {
        if (session.directory && session.fromStep) session.directory = false else close()
    }
    TourWindow(::dismiss) {
        BeichenTheme(manageWindow = false) {
            if (session.directory) {
                TourDirectory(session, status, visit, action, ::dismiss)
            } else {
                val index = session.index
                val next = { visit(index + 1) }
                TourSpotlight(session, root, viewFor, next) {
                    TourBubble(
                        session, previous = { visit(index - 1) }, next = next, close = close,
                        directory = {
                            session.fromStep = true
                            session.directory = true
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TourSpotlight(
    session: TourSession, root: View, viewFor: (String) -> View?, next: () -> Unit,
    content: @Composable () -> Unit,
) {
    val step = session.step
    val dialog = LocalView.current
    var bounds by remember(step) { mutableStateOf<Rect?>(null) }
    val sky = step.target.startsWith("sky.")
    var stopBounds by remember(sky) { mutableStateOf<Rect?>(null) }
    DisposableEffect(step, root, dialog) {
        val hostPos = IntArray(2)
        val dialogPos = IntArray(2)
        val observer = root.viewTreeObserver
        val track = ViewTreeObserver.OnPreDrawListener {
            root.rootView.getLocationOnScreen(hostPos)
            dialog.rootView.getLocationOnScreen(dialogPos)
            val delta = Offset((hostPos[0] - dialogPos[0]).toFloat(), (hostPos[1] - dialogPos[1]).toFloat())
            bounds = session.bounds(viewFor(step.target))?.translate(delta)
            stopBounds = (session.stopAnchor.visibleTourBounds()
                ?: viewFor("stop")?.visibleTourBounds())?.translate(delta)
            true
        }
        observer.addOnPreDrawListener(track)
        root.postInvalidateOnAnimation()
        onDispose { if (observer.isAlive) observer.removeOnPreDrawListener(track) }
    }

    val density = LocalDensity.current
    val focus = bounds?.inflate(with(density) { 4.dp.toPx() })
    val isStop = step.target == "stop" || step.target == "sky.stop"
    Canvas(Modifier.fillMaxSize()) {
        val dim = Color.Black.copy(alpha = 0.64f)
        if (focus == null) drawRect(dim) else {
            val cutout = Path().apply { addRoundRect(RoundRect(focus, CornerRadius(13.dp.toPx()))) }
            clipPath(cutout, ClipOp.Difference) { drawRect(dim) }
        }
    }
    // 普通高亮只翻页。STOP 独立置顶，永远不能把操作转发给下层的快门或 GOTO。
    if (focus != null && !isStop) with(density) {
        Box(Modifier.absoluteOffset { IntOffset(focus.left.roundToInt(), focus.top.roundToInt()) }
            .size(focus.width.toDp(), focus.height.toDp())
            .semantics { contentDescription = "高亮：" + step.title }
            .clickable(role = Role.Button, onClickLabel = "继续导览", onClick = next))
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()
        .onGloballyPositioned { origin = it.positionInWindow() }) {
        fun Rect.localDp() = translate(-origin).let {
            Rect(it.left / density.density, it.top / density.density,
                it.right / density.density, it.bottom / density.density)
        }
        val w = maxWidth.value
        val h = maxHeight.value
        val anchor = stopBounds?.localDp()
        val sw = maxOf(64f, anchor?.width ?: 0f)
        val sh = 40f
        val x = ((anchor?.center?.x ?: (w - sw / 2 - 12)) - sw / 2).coerceIn(0f, (w - sw).coerceAtLeast(0f))
        val y = (anchor?.let { it.center.y - sh / 2 } ?: if (sky) h - sh - 10 else 6f)
            .coerceIn(0f, (h - sh).coerceAtLeast(0f))
        val stop = Rect(x, y, x + sw, y + sh)
        val target = if (isStop) stop else focus?.localDp()
        val scale = density.fontScale.coerceIn(1f, 1.45f)
        val width = 322f * scale
        val slot = tourSlot(Rect(10f, 8f, w - 10f, h - 8f), target, stop, width, 170f * scale)
        // The destination view may not be laid out until the next frame. Don't flash a
        // centered card while waiting, but keep navigation available if it never appears.
        key(step.target) {
            var fallback by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(280); fallback = true }
            AnimatedVisibility(focus != null || fallback, enter = fadeIn(tween(125)), exit = fadeOut(tween(80))) {
                AnchoredBubble(slot, width, content)
            }
        }
        MountStop(Modifier.absoluteOffset(x.dp, y.dp).size(sw.dp, sh.dp).semantics {
            if (isStop && focus != null) contentDescription = "高亮：" + step.title
        }, compact = sw < 64 * density.fontScale)
    }
}

// Measure text first so the very first drawn frame already points at the control.
@Composable
private fun AnchoredBubble(slot: TourSlot, width: Float, content: @Composable () -> Unit) {
    val c = Beichen.colors
    val surface = if (c.isRedMode) c.surfaceElevated else lerp(c.surfaceElevated, Color(0xFF202C3B), 0.58f)
    Layout(modifier = Modifier.fillMaxSize(), content = {
        Box(Modifier.drawBehind {
            val target = slot.target ?: return@drawBehind
            val card = slot.place(size.width / density, size.height / density)
            val inset = 24.dp.toPx()
            val cx = ((target.center.x - card.left) * density).coerceIn(inset, maxOf(inset, size.width - inset))
            val cy = ((target.center.y - card.top) * density).coerceIn(inset, maxOf(inset, size.height - inset))
            val center = when (slot.edge) {
                TourEdge.ABOVE -> Offset(cx, size.height)
                TourEdge.BELOW -> Offset(cx, 0f)
                TourEdge.LEFT -> Offset(size.width, cy)
                TourEdge.RIGHT -> Offset(0f, cy)
                TourEdge.NONE -> return@drawBehind
            }
            rotate(when (slot.edge) {
                TourEdge.ABOVE -> 180f
                TourEdge.LEFT -> 90f
                TourEdge.RIGHT -> -90f
                else -> 0f
            }, center) {
                val half = 9.dp.toPx()
                drawPath(Path().apply {
                    moveTo(center.x - half, center.y + 1f)
                    lineTo(center.x, center.y - half * 0.85f)
                    lineTo(center.x + half, center.y + 1f)
                    close()
                }, surface)
            }
        }.background(surface, RoundedCornerShape(19.dp))) { content() }
    }) { items, constraints ->
        val w = minOf(width, slot.bounds.width).dp.roundToPx()
        val bubble = items.single().measure(Constraints(minWidth = w, maxWidth = w,
            maxHeight = slot.bounds.height.dp.roundToPx()))
        val card = slot.place(bubble.width / density, bubble.height / density)
        layout(constraints.maxWidth, constraints.maxHeight) {
            bubble.place(card.left.dp.roundToPx(), card.top.dp.roundToPx())
        }
    }
}

@Composable
private fun TourBubble(
    session: TourSession, previous: () -> Unit, next: () -> Unit, close: () -> Unit, directory: () -> Unit,
) {
    val c = Beichen.colors
    val step = session.step
    val chapter = session.plan.chapterOf(step)
    val number = chapter.stops.indexOf(step) + 1
    val last = session.index == session.plan.stops.lastIndex
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth.value < 285 * fontScale
        val margin = if (compact) 12.dp else 18.dp
        Column(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 9.dp)) {
            key(step.target) {
                val scroll = rememberScrollState()
                Column(Modifier.weight(1f, fill = false)
                    .verticalScroll(scroll).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Row(Modifier.padding(start = margin, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(step.title, fontSize = 17.sp, lineHeight = 22.sp, color = c.textPrimary,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).semantics { heading() })
                        TourIcon(Icons.Rounded.Close, "跳过", close)
                    }
                    Text(step.body, fontSize = 14.sp, lineHeight = 21.sp, color = lerp(c.textSecondary, c.textPrimary, 0.42f),
                        modifier = Modifier.padding(horizontal = margin))
                }
                if (scroll.canScrollForward) Text("上滑阅读更多", color = c.textSecondary, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.End).padding(end = margin))
            }
            Row(Modifier.padding(start = margin - 5.dp, end = margin - 4.dp, top = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = directory)
                    .heightIn(min = 44.dp).padding(horizontal = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.List, if (compact) "目录" else null,
                        tint = c.textSecondary, modifier = Modifier.size(18.dp))
                    if (!compact) Text("目录", fontSize = 13.sp, color = c.textSecondary)
                    Text("$number / ${chapter.stops.size}", fontSize = 12.sp, color = c.textSecondary,
                        modifier = Modifier.semantics { stateDescription = chapter.title })
                }
                Spacer(Modifier.weight(1f))
                if (session.index > 0) {
                    TourIcon(Icons.AutoMirrored.Rounded.ArrowBack, "上一步", previous)
                    Spacer(Modifier.width(5.dp))
                }
                TourPrimary(if (last) "完成" else "下一步", next, compact)
            }
        }
    }
}

@Composable
private fun TourIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Beichen.colors.textSecondary, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun TourPrimary(label: String, onClick: () -> Unit, compact: Boolean = false) {
    val c = Beichen.colors
    val fill = if (c.isRedMode || c.onAccent.luminance() > 0.5f) c.accentFill else lerp(c.accentFill, c.textPrimary, 0.32f)
    Box(Modifier.heightIn(min = 44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Row(Modifier.background(fill, CircleShape).heightIn(min = 37.dp)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(label, fontSize = 14.sp, color = c.onAccent, fontWeight = FontWeight.SemiBold)
            if (!compact) Icon(Icons.AutoMirrored.Rounded.ArrowForward, null,
                tint = c.onAccent, modifier = Modifier.size(17.dp))
        }
    }
}

@Composable
private fun TourDirectory(
    session: TourSession, status: GuideIntro, visit: (Int) -> Unit, action: (Boolean) -> Unit, back: () -> Unit,
) {
    val c = Beichen.colors
    val plan = session.plan
    val groups = listOf("准备设备", "开始观测", "拍摄与维护")
    val end = if (c.isRedMode) c.surface else lerp(c.bgDeep, Color(0xFF1A2739), 0.68f)
    val bg = Brush.linearGradient(listOf(c.bgDeep, end))
    BoxWithConstraints(Modifier.fillMaxSize().background(bg).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        val wide = maxWidth.value >= 225f + 285f * LocalDensity.current.fontScale
        val roomy = maxWidth >= 700.dp && wide
        val stacked = maxWidth.value < 435f * LocalDensity.current.fontScale
        val short = maxHeight < 356.dp
        val inset = if (roomy) 34.dp else 18.dp
        Column(Modifier.widthIn(max = 980.dp).heightIn(max = 560.dp).fillMaxSize()
            .padding(vertical = if (short) 6.dp else 14.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = inset, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("使用引导", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = c.textPrimary,
                    modifier = Modifier.weight(1f).semantics { heading() })
                TourIcon(Icons.Rounded.Close, if (session.fromStep) "返回" else "关闭", back)
                Spacer(Modifier.width(8.dp))
                MountStop()
            }
            Column(Modifier.weight(1f).fillMaxWidth().padding(vertical = 5.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = inset, vertical = if (short) 6.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically)) {
                val sections = plan.chapters.withIndex().chunked(3)
                sections.withIndex().chunked(if (wide) 3 else 1).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (roomy) 30.dp else 15.dp)) {
                        row.forEach { (group, chapters) ->
                            Column(Modifier.weight(1f)) {
                                Text(groups.getOrElse(group) { "更多" }, color = c.accent, fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 5.dp).semantics { heading() })
                                chapters.forEach { (i, chapter) ->
                                    val current = session.step in chapter.stops
                                    Row(Modifier.fillMaxWidth().heightIn(min = if (short) 44.dp else 50.dp)
                                        .clip(RoundedCornerShape(9.dp)).semantics { selected = current }
                                        .clickable(role = Role.Button) { visit(plan.stops.indexOf(chapter.stops.first())) },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(if (roomy) 10.dp else 6.dp)) {
                                        Text((i + 1).toString().padStart(2, '0'),
                                            color = if (current) c.accent else c.textSecondary, fontSize = 12.sp)
                                        Text(chapter.title, fontSize = 15.sp, color = c.textPrimary,
                                            modifier = Modifier.weight(1f))
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                                            tint = c.textSecondary, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                if (!status.canTryDemo) {
                    Text(status.instruction, fontSize = 13.sp, lineHeight = 19.sp, color = c.textSecondary)
                }
            }
            Column(Modifier.padding(horizontal = inset, vertical = if (short) 0.dp else 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (stacked) 8.dp else 14.dp)) {
                    TourPrimary(if (session.index == 0) "从头开始" else "继续导览", { visit(session.index) }, stacked)
                    if (status.canTryDemo) TourAction("无设备演示", Icons.Rounded.PlayCircleOutline) { action(true) }
                    if (!stacked) {
                        Spacer(Modifier.weight(1f))
                        TourAction(status.action, Icons.AutoMirrored.Rounded.ArrowForward) { action(false) }
                    }
                }
                if (stacked) TourAction(status.action, Icons.AutoMirrored.Rounded.ArrowForward) { action(false) }
            }
        }
    }
}

@Composable
private fun TourAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    val c = Beichen.colors
    Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(icon, null, tint = c.textSecondary, modifier = Modifier.size(18.dp))
        Text(label, fontSize = 14.sp, color = c.textPrimary)
    }
}
