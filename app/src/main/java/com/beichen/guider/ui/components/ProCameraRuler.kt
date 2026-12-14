package com.beichen.guider.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 专业相机滑动刻度尺选项。
 */
@Immutable
data class CameraDialOption(
    val value: String,
    val tickLabel: String,
    val displayValue: String = tickLabel,
    val unit: String = "",
)

/**
 * 在选项列表里查找与当前字符串值最接近的刻度索引（供自定义输入同步刻度尺位置）。
 */
fun findNearestDialIndex(
    options: List<CameraDialOption>,
    currentValue: String,
): Int {
    if (options.isEmpty()) return 0
    val exact = options.indexOfFirst { it.value == currentValue }
    if (exact >= 0) return exact
    val num = currentValue.trim().toDoubleOrNull() ?: return 0
    var bestIdx = 0
    var bestDist = Double.MAX_VALUE
    options.forEachIndexed { idx, opt ->
        val optNum = opt.value.trim().toDoubleOrNull() ?: return@forEachIndexed
        val dist = if (num > 0.0 && optNum > 0.0) {
            abs(kotlin.math.ln(num) - kotlin.math.ln(optNum))
        } else {
            abs(num - optNum)
        }
        if (dist < bestDist) {
            bestDist = dist
            bestIdx = idx
        }
    }
    return bestIdx
}

/**
 * 竖屏专业相机横向滑动刻度尺（参考图 1 风格）：
 * - 居中固定主题色指针 + 可左右拖动/点击直达的精密游标刻度
 * - 每档之间绘 4 根细分小刻度，拖动越过档位提供轻微触觉反馈
 * - 拖动中仅回调 [onPreviewIndex] 实时更新大号读数；松手或点击直达时才回调 [onCommitIndex] 下发相机指令
 */
@Composable
fun HorizontalCameraRuler(
    options: List<CameraDialOption>,
    selectedIndex: Int,
    onPreviewIndex: (Int) -> Unit,
    onCommitIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 68.dp,
    stepSpacing: Dp = 54.dp,
    translucent: Boolean = false,
) {
    if (options.isEmpty()) return
    val c = Beichen.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val safeSelected = selectedIndex.coerceIn(0, options.lastIndex)
    val latestOptions by rememberUpdatedState(options)
    val latestOnPreview by rememberUpdatedState(onPreviewIndex)
    val latestOnCommit by rememberUpdatedState(onCommitIndex)

    val stepPx = with(density) { stepSpacing.toPx() }
    val posAnim = remember(options.size) { Animatable(safeSelected.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var lastHapticIdx by remember(options.size) { mutableIntStateOf(safeSelected) }

    LaunchedEffect(safeSelected, options) {
        if (!dragging) {
            lastHapticIdx = safeSelected
            posAnim.animateTo(
                targetValue = safeSelected.toFloat(),
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
            )
        }
    }

    val textPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            fontFeatureSettings = "tnum"
        }
    }

    val trackBg = if (translucent) c.surfaceElevated.copy(alpha = 0.44f) else c.surfaceElevated
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        shape = RoundedCornerShape(14.dp),
        color = trackBg,
        border = BorderStroke(0.8.dp, if (translucent) c.border else c.borderSubtle),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(14.dp))
                .pointerInput(options, stepPx) {
                    detectTapGestures { offset ->
                        val centerX = size.width / 2f
                        val deltaSteps = (offset.x - centerX) / stepPx
                        val target = (posAnim.value + deltaSteps)
                            .roundToInt()
                            .coerceIn(0, latestOptions.lastIndex)
                        if (target != lastHapticIdx) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lastHapticIdx = target
                        }
                        scope.launch {
                            posAnim.animateTo(
                                target.toFloat(),
                                spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.85f),
                            )
                        }
                        latestOnPreview(target)
                        latestOnCommit(target)
                    }
                }
                .pointerInput(options, stepPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = true },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val maxPos = latestOptions.lastIndex.toFloat()
                            val next = (posAnim.value - dragAmount / stepPx).coerceIn(0f, maxPos)
                            scope.launch { posAnim.snapTo(next) }
                            val snapped = next.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            if (snapped != lastHapticIdx) {
                                lastHapticIdx = snapped
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnPreview(snapped)
                            }
                        },
                        onDragEnd = {
                            dragging = false
                            val target = posAnim.value.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            scope.launch {
                                posAnim.animateTo(
                                    target.toFloat(),
                                    spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.85f),
                                )
                            }
                            latestOnPreview(target)
                            latestOnCommit(target)
                        },
                        onDragCancel = {
                            dragging = false
                            val target = posAnim.value.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            scope.launch { posAnim.animateTo(target.toFloat()) }
                            latestOnPreview(target)
                        },
                    )
                },
        ) {
            val pos = posAnim.value
            val activeIdx = pos.roundToInt().coerceIn(0, options.lastIndex)
            val surfaceBg = c.surfaceElevated
            val majorColor = c.textSecondary.copy(alpha = 0.65f)
            val minorColor = c.textMuted.copy(alpha = 0.32f)
            val accentColor = c.accent
            val labelNormalArgb = c.textMuted.toArgb()
            val labelActiveArgb = c.accent.toArgb()

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cx = w / 2f
                val tickTop = 12.dp.toPx()
                val majorLen = 14.dp.toPx()
                val minorLen = 7.dp.toPx()
                val subDivs = 4
                val subStepPx = stepPx / subDivs

                // 绘制全部刻度与数字标签
                for (i in options.indices) {
                    val x = cx + (i - pos) * stepPx
                    if (x < -stepPx || x > w + stepPx) continue

                    val isCenter = i == activeIdx && abs(i - pos) < 0.35f
                    val distFrac = (abs(x - cx) / (w * 0.52f)).coerceIn(0f, 1f)
                    val fade = 1f - distFrac * 0.65f

                    // 主刻度
                    if (!isCenter) {
                        drawLine(
                            color = majorColor.copy(alpha = majorColor.alpha * fade),
                            start = Offset(x, tickTop),
                            end = Offset(x, tickTop + majorLen),
                            strokeWidth = 1.4.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }

                    // 档位间 4 根细分小刻度
                    if (i < options.lastIndex) {
                        for (s in 1 until subDivs) {
                            val sx = x + s * subStepPx
                            if (sx < 0f || sx > w) continue
                            val sFade = 1f - (abs(sx - cx) / (w * 0.52f)).coerceIn(0f, 1f) * 0.7f
                            drawLine(
                                color = minorColor.copy(alpha = minorColor.alpha * sFade),
                                start = Offset(sx, tickTop + 3.dp.toPx()),
                                end = Offset(sx, tickTop + 3.dp.toPx() + minorLen),
                                strokeWidth = 1.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    // 刻度下方数值标签
                    drawIntoCanvas { canvas ->
                        textPaint.textSize = (if (isCenter) 12.dp else 11.dp).toPx()
                        textPaint.isFakeBoldText = isCenter
                        textPaint.color = if (isCenter) labelActiveArgb else labelNormalArgb
                        textPaint.alpha = ((if (isCenter) 1f else fade) * 255f).roundToInt().coerceIn(40, 255)
                        canvas.nativeCanvas.drawText(
                            options[i].tickLabel,
                            x,
                            h - 12.dp.toPx(),
                            textPaint,
                        )
                    }
                }

                // 居中固定主题色指针
                val needleW = 2.4.dp.toPx()
                val needleH = 18.dp.toPx()
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset(cx - needleW / 2f, tickTop - 2.dp.toPx()),
                    size = Size(needleW, needleH),
                    cornerRadius = CornerRadius(needleW / 2f, needleW / 2f),
                )

                // 左右边缘平滑渐隐遮罩
                if (!translucent) {
                    val fadeW = 28.dp.toPx()
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(surfaceBg, Color.Transparent),
                            startX = 0f,
                            endX = fadeW,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(fadeW, h),
                    )
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, surfaceBg),
                            startX = w - fadeW,
                            endX = w,
                        ),
                        topLeft = Offset(w - fadeW, 0f),
                        size = Size(fadeW, h),
                    )
                }
            }
        }
    }
}

/**
 * 横屏专业相机纵向滑动刻度尺（参考图 2 专业摄影界面侧边滚轮风格）：
 * - 居中固定横向主题色指针 + 纵向平滑拖动/点击刻度
 * - 拖动实时预览，松手或点击直达提交 PTP 指令
 */
@Composable
fun VerticalCameraRuler(
    options: List<CameraDialOption>,
    selectedIndex: Int,
    onPreviewIndex: (Int) -> Unit,
    onCommitIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 76.dp,
    stepSpacing: Dp = 44.dp,
    translucent: Boolean = false,
) {
    if (options.isEmpty()) return
    val c = Beichen.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val safeSelected = selectedIndex.coerceIn(0, options.lastIndex)
    val latestOptions by rememberUpdatedState(options)
    val latestOnPreview by rememberUpdatedState(onPreviewIndex)
    val latestOnCommit by rememberUpdatedState(onCommitIndex)

    val stepPx = with(density) { stepSpacing.toPx() }
    val posAnim = remember(options.size) { Animatable(safeSelected.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var lastHapticIdx by remember(options.size) { mutableIntStateOf(safeSelected) }

    LaunchedEffect(safeSelected, options) {
        if (!dragging) {
            lastHapticIdx = safeSelected
            posAnim.animateTo(
                targetValue = safeSelected.toFloat(),
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
            )
        }
    }

    val textPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.RIGHT
            fontFeatureSettings = "tnum"
        }
    }

    val vTrackBg = if (translucent) c.surface.copy(alpha = 0.44f) else c.surface.copy(alpha = 0.92f)
    Surface(
        modifier = modifier
            .width(width)
            .fillMaxHeight(),
        shape = RoundedCornerShape(14.dp),
        color = vTrackBg,
        border = BorderStroke(0.8.dp, if (translucent) c.border else c.borderSubtle),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(14.dp))
                .pointerInput(options, stepPx) {
                    detectTapGestures { offset ->
                        val centerY = size.height / 2f
                        val deltaSteps = (offset.y - centerY) / stepPx
                        val target = (posAnim.value + deltaSteps)
                            .roundToInt()
                            .coerceIn(0, latestOptions.lastIndex)
                        if (target != lastHapticIdx) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lastHapticIdx = target
                        }
                        scope.launch {
                            posAnim.animateTo(
                                target.toFloat(),
                                spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.85f),
                            )
                        }
                        latestOnPreview(target)
                        latestOnCommit(target)
                    }
                }
                .pointerInput(options, stepPx) {
                    detectVerticalDragGestures(
                        onDragStart = { dragging = true },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            val maxPos = latestOptions.lastIndex.toFloat()
                            val next = (posAnim.value - dragAmount / stepPx).coerceIn(0f, maxPos)
                            scope.launch { posAnim.snapTo(next) }
                            val snapped = next.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            if (snapped != lastHapticIdx) {
                                lastHapticIdx = snapped
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnPreview(snapped)
                            }
                        },
                        onDragEnd = {
                            dragging = false
                            val target = posAnim.value.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            scope.launch {
                                posAnim.animateTo(
                                    target.toFloat(),
                                    spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.85f),
                                )
                            }
                            latestOnPreview(target)
                            latestOnCommit(target)
                        },
                        onDragCancel = {
                            dragging = false
                            val target = posAnim.value.roundToInt().coerceIn(0, latestOptions.lastIndex)
                            scope.launch { posAnim.animateTo(target.toFloat()) }
                            latestOnPreview(target)
                        },
                    )
                },
        ) {
            val pos = posAnim.value
            val activeIdx = pos.roundToInt().coerceIn(0, options.lastIndex)
            val surfaceBg = c.surface
            val majorColor = c.textSecondary.copy(alpha = 0.65f)
            val minorColor = c.textMuted.copy(alpha = 0.32f)
            val accentColor = c.accent
            val labelNormalArgb = c.textMuted.toArgb()
            val labelActiveArgb = c.accent.toArgb()

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cy = h / 2f
                val tickRight = w - 8.dp.toPx()
                val majorLen = 13.dp.toPx()
                val minorLen = 6.dp.toPx()
                val subDivs = 4
                val subStepPx = stepPx / subDivs

                for (i in options.indices) {
                    val y = cy + (i - pos) * stepPx
                    if (y < -stepPx || y > h + stepPx) continue

                    val isCenter = i == activeIdx && abs(i - pos) < 0.35f
                    val distFrac = (abs(y - cy) / (h * 0.52f)).coerceIn(0f, 1f)
                    val fade = 1f - distFrac * 0.65f

                    if (!isCenter) {
                        drawLine(
                            color = majorColor.copy(alpha = majorColor.alpha * fade),
                            start = Offset(tickRight - majorLen, y),
                            end = Offset(tickRight, y),
                            strokeWidth = 1.4.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }

                    if (i < options.lastIndex) {
                        for (s in 1 until subDivs) {
                            val sy = y + s * subStepPx
                            if (sy < 0f || sy > h) continue
                            val sFade = 1f - (abs(sy - cy) / (h * 0.52f)).coerceIn(0f, 1f) * 0.7f
                            drawLine(
                                color = minorColor.copy(alpha = minorColor.alpha * sFade),
                                start = Offset(tickRight - minorLen, sy),
                                end = Offset(tickRight, sy),
                                strokeWidth = 1.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    drawIntoCanvas { canvas ->
                        textPaint.textSize = (if (isCenter) 11.5.dp else 10.dp).toPx()
                        textPaint.isFakeBoldText = isCenter
                        textPaint.color = if (isCenter) labelActiveArgb else labelNormalArgb
                        textPaint.alpha = ((if (isCenter) 1f else fade) * 255f).roundToInt().coerceIn(40, 255)
                        val fm = textPaint.fontMetrics
                        val baseline = y - (fm.ascent + fm.descent) / 2f
                        canvas.nativeCanvas.drawText(
                            options[i].tickLabel,
                            tickRight - majorLen - 6.dp.toPx(),
                            baseline,
                            textPaint,
                        )
                    }
                }

                val needleH = 2.4.dp.toPx()
                val needleW = 16.dp.toPx()
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset(tickRight - needleW, cy - needleH / 2f),
                    size = Size(needleW, needleH),
                    cornerRadius = CornerRadius(needleH / 2f, needleH / 2f),
                )

                if (!translucent) {
                    val fadeH = 24.dp.toPx()
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(surfaceBg, Color.Transparent),
                            startY = 0f,
                            endY = fadeH,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(w, fadeH),
                    )
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, surfaceBg),
                            startY = h - fadeH,
                            endY = h,
                        ),
                        topLeft = Offset(0f, h - fadeH),
                        size = Size(w, fadeH),
                    )
                }
            }
        }
    }
}
