package com.beichen.guider.ui.components

import android.content.res.Configuration
import com.beichen.guider.ui.tourStopAnchor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenThemeState

/**
 * 全站统一双栏判定：适配小屏 16:9 横屏（592/640×360dp）、主流 20:9 横屏、平板横屏；
 * 同时让竖屏手机（320~430dp）与竖屏折叠屏/平板（600×900dp）走单栏竖屏编排。
 */
fun isTwoPaneLayout(maxWidth: Dp, maxHeight: Dp): Boolean =
    maxWidth >= 560.dp && maxWidth >= maxHeight * 1.1f

/**
 * 深空控制台通用根容器：
 * - 横屏：纯平哑光深蓝底色 + 左右对称刘海安全边距；超宽平板自动限制内容最大宽度居中
 * - 竖屏：自动适配顶部状态栏 + 底部手势/三键导航栏安全区；竖屏平板自动居中限宽不拉变形
 */
@Composable
fun BeichenScreenCanvas(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val c = Beichen.colors
    val ld = LocalLayoutDirection.current
    val cfg = LocalConfiguration.current
    val isPortrait = cfg.screenHeightDp >= cfg.screenWidthDp
    val cutout = WindowInsets.displayCutout.asPaddingValues()
    val statusPad = WindowInsets.statusBars.asPaddingValues()
    val navPad = WindowInsets.navigationBars.asPaddingValues()

    val symH = maxOf(
        cutout.calculateStartPadding(ld),
        cutout.calculateEndPadding(ld),
    )
    val baseH = if (cfg.screenWidthDp < 350) 12.dp else padding.calculateStartPadding(ld)
    val startPad = if (isPortrait) baseH else maxOf(symH, padding.calculateStartPadding(ld))
    val endPad = if (isPortrait) baseH else maxOf(symH, padding.calculateEndPadding(ld))
    val topPad = if (isPortrait) {
        maxOf(statusPad.calculateTopPadding(), cutout.calculateTopPadding()) + 6.dp
    } else {
        maxOf(cutout.calculateTopPadding(), padding.calculateTopPadding())
    }
    val bottomPad = if (isPortrait) {
        navPad.calculateBottomPadding() + 10.dp
    } else {
        maxOf(cutout.calculateBottomPadding(), padding.calculateBottomPadding())
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(c.bgCanvas)
            .padding(start = startPad, end = endPad, top = topPad, bottom = bottomPad),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = if (isPortrait) 580.dp else 1040.dp),
            content = content,
        )
    }
}

/**
 * 自适应极简无框顶栏：
 * - 横屏：标题 + 同行状态胶囊 + 操作按钮 + 夜间切钮
 * - 竖屏（窄屏 360dp）：状态点自动下沉为标题下方精简副标题，释放 ~90dp 宽度永不拥挤
 */
@Composable
fun BeichenTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    statusText: String? = null,
    statusColor: Color? = null,
    statusPulsing: Boolean = false,
    showNightToggle: Boolean = true,
    tabBar: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = Beichen.colors
    val ctx = LocalContext.current
    val screenW = LocalConfiguration.current.screenWidthDp
    val isPortrait = screenW < 600
    val compactLand = !isPortrait && screenW < 760
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (isPortrait) 48.dp else 40.dp)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconChipButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack,
            )
            Spacer(Modifier.width(10.dp))
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = c.textPrimary,
                    fontSize = if (isPortrait) 16.sp else 14.5.sp,
                    lineHeight = if (isPortrait) 19.sp else 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!isPortrait && !compactLand && !statusText.isNullOrEmpty()) {
                    Spacer(Modifier.width(10.dp))
                    StatusPill(
                        text = statusText,
                        dotColor = statusColor ?: c.textMuted,
                        pulsing = statusPulsing,
                    )
                }
            }
            if ((isPortrait || compactLand) && !statusText.isNullOrEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(top = 1.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor ?: c.textMuted)
                    )
                    Text(
                        text = statusText,
                        color = c.textSecondary,
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    color = c.textMuted,
                    fontSize = 9.sp,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                )
            }
        }

        if (!isPortrait && tabBar != null) {
            tabBar()
            Spacer(Modifier.width(8.dp))
        }

        actions()

        if (showNightToggle) {
            Spacer(Modifier.width(8.dp))
            IconChipButton(
                icon = if (BeichenThemeState.nightRed) Icons.Rounded.WbTwilight else Icons.Rounded.NightlightRound,
                contentDescription = "夜间红光模式",
                active = BeichenThemeState.nightRed,
                onClick = { BeichenThemeState.toggle(ctx) },
            )
        }
    }
}

/**
 * 状态胶囊（呼吸指示点 + 单行文字）。
 */
@Composable
fun StatusPill(
    text: String,
    dotColor: Color,
    pulsing: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = Beichen.colors
    val alpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "pulse")
        val a by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "dotAlpha",
        )
        a
    } else 1f

    Surface(
        modifier = modifier
            .height(26.dp)
            .let { m -> if (onClick != null) m.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick) else m },
        shape = RoundedCornerShape(999.dp),
        color = c.surface,
        border = BorderStroke(0.8.dp, c.borderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = alpha))
            )
            Text(
                text = text,
                color = c.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 现代曜石哑光卡片容器（极细 0.8dp 描边 + 克制明度台阶）。
 */
@Composable
fun BeichenCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    accentBorder: Boolean = false,
    padding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Beichen.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = if (elevated) c.surfaceElevated else c.surface,
        border = BorderStroke(
            width = if (accentBorder) 1.dp else 0.8.dp,
            color = if (accentBorder) c.borderAccent else c.borderSubtle,
        ),
    ) {
        Column(
            modifier = Modifier.padding(padding),
            content = content,
        )
    }
}

/**
 * 分区标题行（去装饰竖条，纯靠字重与留白建立清爽层级）。
 */
@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = Beichen.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = c.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    color = c.textMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

/**
 * 按钮样式枚举。
 */
enum class BeichenButtonVariant { Primary, Tonal, Outlined, Danger, DangerGhost, Ghost }

/**
 * 统一按钮（克制强调色、12dp 统一圆角、支持图标与加载态）。
 */
@Composable
fun BeichenButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: BeichenButtonVariant = BeichenButtonVariant.Tonal,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    height: Dp = 38.dp,
    fontSize: TextUnit = 12.sp,
    horizontalPadding: Dp = 12.dp,
) {
    val c = Beichen.colors
    val bgColor = when (variant) {
        BeichenButtonVariant.Primary -> c.accentFill
        BeichenButtonVariant.Tonal -> c.surfaceElevated
        BeichenButtonVariant.Outlined -> Color.Transparent
        BeichenButtonVariant.Danger -> c.dangerSoft
        BeichenButtonVariant.DangerGhost -> Color.Transparent
        BeichenButtonVariant.Ghost -> Color.Transparent
    }
    val fgColor = when (variant) {
        BeichenButtonVariant.Primary -> c.onAccent
        BeichenButtonVariant.Tonal -> c.textPrimary
        BeichenButtonVariant.Outlined -> c.textPrimary
        BeichenButtonVariant.Danger -> c.danger
        BeichenButtonVariant.DangerGhost -> c.danger
        BeichenButtonVariant.Ghost -> c.textSecondary
    }
    val border = when (variant) {
        BeichenButtonVariant.Tonal -> BorderStroke(0.8.dp, c.borderSubtle)
        BeichenButtonVariant.Outlined -> BorderStroke(1.dp, c.border)
        BeichenButtonVariant.Danger -> BorderStroke(1.dp, c.dangerBorder)
        else -> null
    }
    val alpha = if (enabled && !loading) 1f else 0.45f

    Surface(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled && !loading, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = bgColor.copy(alpha = bgColor.alpha * alpha),
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = fgColor,
                )
                Spacer(Modifier.width(6.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fgColor.copy(alpha = alpha),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = text,
                color = fgColor.copy(alpha = alpha),
                fontSize = fontSize,
                lineHeight = fontSize * 1.22f,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 圆形亮灭图标按钮（熄灭时 surface-2 + 次要灰图标，点亮时 surface-3 + accent 亮态，不滥用实心大块）。
 */
@Composable
fun IconChipButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    danger: Boolean = false,
    size: Dp = 36.dp,
) {
    val c = Beichen.colors
    val bg by animateColorAsState(
        when {
            danger -> c.dangerSoft
            active -> c.accentSoft
            else -> c.surfaceElevated
        },
        label = "chipBg",
    )
    val tint by animateColorAsState(
        when {
            danger -> c.danger
            active -> c.accent
            else -> c.textSecondary
        },
        label = "chipTint",
    )
    val borderColor = when {
        danger -> c.dangerBorder
        active -> c.borderAccent.copy(alpha = 0.55f)
        else -> c.borderSubtle
    }

    Surface(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = bg,
        border = BorderStroke(0.8.dp, borderColor),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * 按住触发、松手/取消必停的安全点动按钮（无描边，按下时亮态 surface-3 + accent）。
 */
@Composable
fun HoldActionButton(
    text: String,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 38.dp,
) {
    val c = Beichen.colors
    var pressed by remember { mutableStateOf(false) }
    val bg by animateColorAsState(if (pressed) c.surfaceHighest else c.surfaceElevated, label = "holdBg")
    val fg by animateColorAsState(if (pressed) c.accent else c.textPrimary, label = "holdFg")

    Surface(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    onHoldStart()
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        pressed = false
                        onHoldEnd()
                    }
                }
            },
        shape = RoundedCornerShape(12.dp),
        color = bg.copy(alpha = if (enabled) 1f else 0.4f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg.copy(alpha = if (enabled) 1f else 0.5f),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = text,
                color = fg.copy(alpha = if (enabled) 1f else 0.5f),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * 现代分段选择器：
 * - underlined = false（默认）：曜石胶囊槽 + 极细描边
 * - underlined = true：极简下划线标签栏（匹配「曝光 | 定时 | 设备」风格）
 */
@Composable
fun BeichenSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icons: List<ImageVector>? = null,
    height: Dp = 36.dp,
    underlined: Boolean = false,
    selectedModifier: Modifier = Modifier,
) {
    val c = Beichen.colors
    if (underlined) {
        Column(modifier = modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items.forEachIndexed { idx, label ->
                    val selected = idx == selectedIndex
                    val fg by animateColorAsState(
                        if (selected) c.textPrimary else c.textMuted,
                        tween(160),
                        label = "segLineFg",
                    )
                    val lineColor by animateColorAsState(
                        if (selected) c.accent else Color.Transparent,
                        tween(160),
                        label = "segLineBar",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(if (selected) selectedModifier else Modifier)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelect(idx) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 6.dp),
                        ) {
                            icons?.getOrNull(idx)?.let { ic ->
                                Icon(
                                    imageVector = ic,
                                    contentDescription = null,
                                    tint = if (selected) c.accent else c.textMuted,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Text(
                                text = label,
                                color = fg,
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(0.56f)
                                .height(2.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(lineColor)
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.8.dp)
                    .background(c.borderSubtle)
            )
        }
        return
    }

    Surface(
        modifier = modifier.height(height),
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceInput,
        border = BorderStroke(0.8.dp, c.borderSubtle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                val bg by animateColorAsState(
                    if (selected) c.surfaceHighest else Color.Transparent,
                    tween(160),
                    label = "segBg",
                )
                val fg by animateColorAsState(
                    if (selected) c.accent else c.textSecondary,
                    tween(160),
                    label = "segFg",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(if (selected) selectedModifier else Modifier)
                        .clip(RoundedCornerShape(9.dp))
                        .background(bg)
                        .clickable { onSelect(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 6.dp),
                    ) {
                        icons?.getOrNull(idx)?.let { ic ->
                            Icon(
                                imageVector = ic,
                                contentDescription = null,
                                tint = fg,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        Text(
                            text = label,
                            color = fg,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 紧凑凹陷式文本输入框（适合横屏控制台，不浪费垂直高度）。
 */
@Composable
fun BeichenTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    suffix: String? = null,
    monospace: Boolean = false,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val c = Beichen.colors
    Column(modifier = modifier) {
        if (!label.isNullOrEmpty()) {
            Text(
                text = label,
                color = c.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp),
            shape = RoundedCornerShape(12.dp),
            color = c.surfaceInput,
            border = BorderStroke(1.dp, c.border),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            text = placeholder,
                            color = c.textDisabled,
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        enabled = enabled,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = c.textPrimary,
                            fontSize = 12.sp,
                            fontFeatureSettings = if (monospace) "tnum" else null,
                            fontWeight = FontWeight.Medium,
                        ),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = keyboardOptions,
                        keyboardActions = keyboardActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!suffix.isNullOrEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = suffix,
                        color = c.textMuted,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

/**
 * 遥测指标卡片小格（tnum 等宽数字；hero 模式将大号读数置顶、标签在下）。
 */
@Composable
fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    hero: Boolean = false,
    placeholder: Boolean = false,
) {
    val c = Beichen.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceElevated,
        border = BorderStroke(0.8.dp, c.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = if (hero) 12.dp else 10.dp,
                vertical = if (hero) 8.dp else 6.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (hero) {
                Text(
                    text = value,
                    color = when {
                        placeholder -> c.textDisabled
                        valueColor != null -> valueColor
                        else -> c.textPrimary
                    },
                    style = TextStyle(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = label,
                    color = c.textMuted,
                    fontSize = 10.sp,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = label,
                    color = c.textMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
                Text(
                    text = value,
                    color = when {
                        placeholder -> c.textDisabled
                        valueColor != null -> valueColor
                        else -> c.textPrimary
                    },
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 紧凑开关行（类似 Flutter SwitchListTile）。
 */
@Composable
fun BeichenSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val c = Beichen.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = c.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    color = c.textMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.onAccent,
                checkedTrackColor = c.accentFill,
                uncheckedThumbColor = c.textSecondary,
                uncheckedTrackColor = c.surfaceElevated,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * 横竖屏自适应抽屉面板：
 * - 横屏（宽 ≥ 600dp）：右侧滑出 SideSheet
 * - 竖屏（宽 < 600dp）：底部弹出 BottomSheet，支持 Half (56% 高，可边调参边看视窗与 RMS) / Expanded (88% 高) 点击把手切换
 */
@Composable
fun BeichenSideSheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    width: Dp = 360.dp,
    compactOnShortScreens: Boolean = false,
    headerActions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Beichen.colors
    var expandedPortrait by remember(visible) { mutableStateOf(false) }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150)),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.54f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        ) {
            val isPortraitSheet = maxWidth <= maxHeight
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val largeType = fontScale > 1.15f
            // 小屏特大字号时收窄空白，保留 STOP 和关闭按钮的原始触控范围。
            val compactHeader = compactOnShortScreens && maxHeight < 350.dp && fontScale >= 1.5f
            val dividerGap = if (compactHeader) 2.dp else 10.dp
            val sheetWidth = if (largeType) minOf(maxWidth * 0.86f, maxOf(width, 460.dp))
                else minOf(maxWidth * 0.75f, width)
            if (isPortraitSheet) {
                val sheetFraction = if (expandedPortrait) 0.88f else 0.58f
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(180)),
                        exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(150)),
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(sheetFraction)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                            color = c.surface,
                            border = BorderStroke(0.8.dp, c.borderSubtle),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                // 顶部拖拽/高度切换把手（点击在 58% 半屏与 88% 全展之间切换）
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { expandedPortrait = !expandedPortrait }
                                        .padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(36.dp)
                                            .height(4.dp)
                                            .clip(CircleShape)
                                            .background(c.textDisabled)
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = title,
                                        color = c.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MountStop(Modifier.padding(end = 6.dp).tourStopAnchor())
                                    headerActions()
                                    Spacer(Modifier.width(6.dp))
                                    IconChipButton(
                                        icon = Icons.Rounded.Close,
                                        contentDescription = "关闭",
                                        size = 32.dp,
                                        onClick = onDismiss,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(c.borderSubtle)
                                )
                                Spacer(Modifier.height(10.dp))
                                content()
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = slideInHorizontally(tween(220)) { it / 2 } + fadeIn(tween(180)),
                        exit = slideOutHorizontally(tween(180)) { it / 2 } + fadeOut(tween(150)),
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(sheetWidth)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                            shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
                            color = c.surface,
                            border = BorderStroke(0.8.dp, c.borderSubtle),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp, vertical = if (compactHeader) 6.dp else 14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = title,
                                        color = c.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MountStop(Modifier.padding(end = 6.dp).tourStopAnchor())
                                    headerActions()
                                    Spacer(Modifier.width(6.dp))
                                    IconChipButton(
                                        icon = Icons.Rounded.Close,
                                        contentDescription = "关闭",
                                        onClick = onDismiss,
                                    )
                                }
                                Spacer(Modifier.height(dividerGap))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(c.borderSubtle)
                                )
                                Spacer(Modifier.height(dividerGap))
                                content()
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 现代深空确认弹窗（替代系统原始 AlertDialog）。
 */
@Composable
fun BeichenConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "确认执行",
    cancelText: String = "取消",
    danger: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Beichen.colors
    ConsoleDialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 280.dp, max = 420.dp),
            shape = RoundedCornerShape(18.dp),
            color = c.surface,
            border = BorderStroke(0.8.dp, c.border),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = title,
                    color = c.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = message,
                    color = c.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    BeichenButton(
                        text = cancelText,
                        variant = BeichenButtonVariant.Tonal,
                        onClick = onDismiss,
                    )
                    BeichenButton(
                        text = confirmText,
                        variant = if (danger) BeichenButtonVariant.Danger else BeichenButtonVariant.Primary,
                        onClick = {
                            onDismiss()
                            onConfirm()
                        },
                    )
                }
            }
        }
    }
}

/**
 * 横屏专用内置数字键盘弹窗（避免系统软键盘占满横屏，并方便输入负号/小数点/冒号/斜杠）。
 */
@Composable
fun BeichenKeypadDialog(
    title: String,
    initialValue: String,
    allowSign: Boolean = true,
    allowDecimal: Boolean = true,
    extraSymbol: String? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Beichen.colors
    var buf by remember(initialValue) { mutableStateOf(initialValue) }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val compact = maxHeight < 340.dp
            val inset = if (compact) 8.dp else 14.dp
            val gap = if (compact) 4.dp else 8.dp
            val titleHeight = 26.dp
            val displayHeight = if (compact) 40.dp else 44.dp
            val keyHeight = ((maxHeight - inset * 2 - titleHeight - displayHeight - gap * 5) / 4)
                .coerceIn(0.dp, 44.dp)
            val keyFont = with(androidx.compose.ui.platform.LocalDensity.current) {
                minOf(14f, (keyHeight * 0.68f).toSp().value).sp
            }
            Surface(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = c.surface,
                border = BorderStroke(0.8.dp, c.border),
            ) {
                Column(
                    modifier = Modifier.padding(inset),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    Text(
                        text = title,
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.heightIn(max = titleHeight),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MountStop()
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(displayHeight),
                            shape = RoundedCornerShape(12.dp),
                            color = c.surfaceInput,
                            border = BorderStroke(1.dp, c.borderAccent),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                Text(
                                    text = buf.ifEmpty { "0" },
                                    color = c.textPrimary,
                                    style = TextStyle(
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    modifier = Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    fun append(ch: String) {
                        if (allowDecimal && ch.first().isDigit() && (buf == "0" || buf == "-0")) {
                            buf = buf.dropLast(1)
                        }
                        if (buf.length + ch.length <= 16) buf += ch
                    }

                    @Composable
                    fun KeyRow(vararg items: Pair<String, () -> Unit>) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(keyHeight),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items.forEach { (label, act) ->
                                val isConfirm = label == "确定"
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(onClick = act),
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isConfirm) c.accentFill else c.surfaceElevated,
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label,
                                            color = if (isConfirm) c.onAccent else c.textPrimary,
                                            fontSize = keyFont,
                                            lineHeight = keyFont * 1.18f,
                                            maxLines = 1,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    KeyRow(
                        "7" to { append("7") },
                        "8" to { append("8") },
                        "9" to { append("9") },
                        "⌫" to { if (buf.isNotEmpty()) buf = buf.dropLast(1) },
                    )
                    KeyRow(
                        "4" to { append("4") },
                        "5" to { append("5") },
                        "6" to { append("6") },
                        "清空" to { buf = "" },
                    )
                    KeyRow(
                        "1" to { append("1") },
                        "2" to { append("2") },
                        "3" to { append("3") },
                        (extraSymbol ?: if (allowSign) "±" else "还原") to {
                            when {
                                extraSymbol != null -> append(extraSymbol)
                                allowSign -> buf = if (buf.startsWith("-")) buf.drop(1) else "-$buf"
                                else -> buf = initialValue
                            }
                        },
                    )
                    KeyRow(
                        "0" to { append("0") },
                        (if (allowDecimal) "." else "00") to {
                            if (allowDecimal) {
                                if (!buf.contains(".")) append(".")
                            } else {
                                append("00")
                            }
                        },
                        "取消" to onDismiss,
                        "确定" to {
                            val out = if (buf == "-" || buf.isEmpty()) "0" else buf
                            onConfirm(out)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun KeypadInput(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    allowSign: Boolean = true,
    allowDecimal: Boolean = true,
    extraSymbol: String? = null,
    onOpen: () -> Unit = {},
    onConfirm: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    KeypadValueField(label, value, { onOpen(); editing = true }, modifier)
    if (editing) {
        BeichenKeypadDialog(
            title = label, initialValue = value,
            allowSign = allowSign, allowDecimal = allowDecimal, extraSymbol = extraSymbol,
            onConfirm = onConfirm, onDismiss = { editing = false }
        )
    }
}

/** 由外层管理键盘弹窗时使用的数值显示框。 */
@Composable
fun KeypadValueField(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unit: String? = null,
) {
    val c = Beichen.colors
    Column(modifier = modifier) {
        Text(
            text = label,
            color = c.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(12.dp),
            color = c.surfaceInput,
            border = BorderStroke(1.dp, c.border),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = value.ifEmpty { "—" },
                    color = if (value.isEmpty()) c.textDisabled else c.textPrimary,
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!unit.isNullOrEmpty()) {
                    Text(
                        text = unit,
                        color = c.textMuted,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

