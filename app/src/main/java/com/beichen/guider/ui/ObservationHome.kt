package com.beichen.guider.ui

import android.location.LocationManager
import android.os.SystemClock
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.beichen.guider.R
import com.beichen.guider.camera.UsbScan
import com.beichen.guider.polar.NinaAstro
import com.beichen.guider.sky.SkySiteFix
import com.beichen.guider.sky.currentSkySite
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.ui.components.ConsoleDialog
import com.beichen.guider.ui.components.MountStop
import com.beichen.guider.ui.components.tabTint
import com.beichen.guider.ui.components.tabTrack
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenColors
import com.beichen.guider.ui.theme.BeichenThemeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** 首页和工具页直接跟随应用正在显示的主题，包括时段切换时的过渡色。 */
internal class HorizonInk(colors: BeichenColors) {
    val night = colors.isRedMode
    val background = colors.bgCanvas
    val panel = colors.surface
    val primary = colors.textPrimary
    val secondary = colors.textSecondary
    val accent = colors.accent
    val stroke = colors.border
    val diagnostics = if (night) accent else colors.ok
    val explore = if (night) accent else colors.raColor
}

/** 整屏浮层的留白也要接收触摸，防止误触下层方向键。 */
internal fun Modifier.screenShield() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent() }
}

@Composable
internal fun Modifier.horizonAction(label: String? = null, role: Role = Role.Button, onClick: () -> Unit): Modifier {
    val input = remember { MutableInteractionSource() }
    val down by input.collectIsPressedAsState()
    val scale = animateFloatAsState(if (down) 0.96f else 1f, tween(if (down) 70 else 145), label = "按压")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .clickable(interactionSource = input, indication = androidx.compose.material3.ripple(),
            role = role, onClickLabel = label, onClick = onClick)
}

@Composable
internal fun HorizonButton(
    icon: ImageVector, label: String, ink: HorizonInk, text: Boolean = false,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    Row(
        modifier.clip(CircleShape).horizonAction(onClick = onClick)
            .heightIn(min = 40.dp).widthIn(min = 40.dp).padding(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, if (text) null else label, Modifier.size(19.dp), tint = ink.primary)
        if (text) Text(label, color = ink.primary, fontSize = 12.sp, maxLines = 1)
    }
}

/**
 * 首页是 Compose 浮层，工作区是它下方的原生 View。共用一个位移，整页首尾相接，
 * 连同各自的背景、顶栏和底栏一起平移。相机预览和页面 Fragment 始终留在原容器。
 */
@Composable
internal fun HomeSlide(
    workspace: View, toHome: Boolean, sliding: Boolean, byGesture: Boolean,
    swipe: HomeSwipe, onSettled: () -> Unit, content: @Composable () -> Unit,
) {
    val dragging = byGesture && swipe.dragging
    // 0 为工作区，1 为主页。松手时从最后一次触摸的位置继续，反向拖回也不会跳帧。
    val progress = remember(sliding, dragging) {
        Animatable(when {
            byGesture -> swipe.offset / workspace.height.coerceAtLeast(1)
            sliding && toHome -> 0f
            else -> 1f
        })
    }
    if (sliding) {
        DisposableEffect(workspace) {
            onDispose { workspace.translationY = 0f }
        }
        LaunchedEffect(workspace, toHome, dragging) {
            if (dragging) return@LaunchedEffect
            val end = if (toHome) 1f else 0f
            val remaining = kotlin.math.abs(end - progress.value)
            val duration = if (byGesture) (105 + 205 * remaining).roundToInt()
                else ((if (toHome) 360 else 410) * remaining).roundToInt()
            progress.animateTo(
                end,
                tween(duration, easing = CubicBezierEasing(0.32f, 0f, 0.16f, 1f)),
            ) {
                workspace.translationY = (value * workspace.height).roundToInt().toFloat()
            }
            onSettled()
        }
    }
    Box(Modifier.fillMaxSize().graphicsLayer {
        val distance = if (dragging) swipe.offset else (progress.value * size.height).roundToInt().toFloat()
        translationY = distance - size.height
    }.then(if (sliding) Modifier.clearAndSetSemantics {} else Modifier)) {
        content()
    }
    // 在两页之间滑动时，第二次点按不能落到移动中的手控或快门上。
    if (sliding) Box(Modifier.fillMaxSize().screenShield())
}

/** 描线结束后先从 Logo 过渡到壁纸，短暂保留完整壁纸，再让主页控件上浮。 */
internal object HomeReveal {
    private const val LOGO_FADE_MS = 680
    private const val WALLPAPER_MS = 1_050
    private const val CONTROLS_START_MS = WALLPAPER_MS + 100
    private const val CONTROLS_MS = 900
    const val DURATION_MS = CONTROLS_START_MS + CONTROLS_MS

    private val fade = CubicBezierEasing(0.35f, 0f, 0.30f, 1f)
    private val rise = CubicBezierEasing(0.28f, 0f, 0.22f, 1f)

    fun logoAlpha(progress: Float) = 1f - fade.transform((progress * DURATION_MS / LOGO_FADE_MS).coerceIn(0f, 1f))
    fun wallpaperAlpha(progress: Float) = fade.transform((progress * DURATION_MS / WALLPAPER_MS).coerceIn(0f, 1f))
    fun controlsAlpha(progress: Float) = rise.transform(
        ((progress * DURATION_MS - CONTROLS_START_MS) / CONTROLS_MS).coerceIn(0f, 1f)
    )
}

@Composable
internal fun rememberHomeReveal(
    logo: LaunchLogo, visible: Boolean, wallpaperReady: Boolean, onFinished: (Boolean) -> Unit,
): State<Float>? {
    val progress = remember { Animatable(0f) }
    val view = LocalView.current
    DisposableEffect(logo) { onDispose { logo.dismiss() } }
    LaunchedEffect(visible, wallpaperReady) {
        if (!visible) {
            onFinished(false)
        } else if (wallpaperReady) {
            logo.awaitDrawing(view)
            progress.animateTo(1f, tween(HomeReveal.DURATION_MS, easing = LinearEasing)) {
                logo.fade(HomeReveal.logoAlpha(value))
            }
            onFinished(true)
        }
    }
    return if (visible) progress.asState() else null
}

@Composable
internal fun ObservationHome(
    covered: Boolean, version: String, onVersion: () -> Unit, onTools: () -> Unit,
    onFeedback: () -> Unit,
    wallpaper: WallpaperStyle?, reveal: State<Float>?,
    selectedTab: BeichenTab, onTab: (BeichenTab) -> Unit, site: NinaAstro.Site?,
    scanCameras: () -> List<UsbScan.DevInfo>, pickCamera: (UsbScan.DevInfo) -> Unit,
    callbacks: MainOverlayCallbacks,
) {
    val ink = HorizonInk(Beichen.colors)
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().screenShield().background(if (reveal != null) Color.Black else ink.background)) {
        // null 表示仍在读取设置，不能提前画默认星空。读取失败时加载器会返回默认样式。
        if (wallpaper != null) {
            val backdrop = Modifier.matchParentSize()
            WallpaperBackdrop(wallpaper, ink, if (reveal == null) backdrop else backdrop.drawWithContent {
                drawContent()
                drawRect(Color.Black, alpha = 1f - HomeReveal.wallpaperAlpha(reveal.value))
            })
        }
        if (covered) return@Box
        // 从第一帧就排版，避免在渐入中途才创建整套控件。透明期间屏蔽点击和读屏。
        val hidden = reveal != null && remember(reveal) {
            derivedStateOf { HomeReveal.controlsAlpha(reveal.value) < 0.1f }
        }.value
        var cameras by remember { mutableStateOf<List<UsbScan.DevInfo>?>(null) }
        val scan = { cameras = scanCameras() }
        cameras?.let { devices ->
            HomeCameraPicker(ink, devices, scan, dismiss = { cameras = null }) {
                cameras = null
                pickCamera(it)
            }
        }
        val controls = if (reveal == null) Modifier else Modifier.graphicsLayer {
            val opacity = HomeReveal.controlsAlpha(reveal.value)
            alpha = opacity
            translationY = (1f - opacity) * 14.dp.toPx()
        }.then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier)
        BoxWithConstraints(controls.fillMaxSize().safeDrawingPadding()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val compact = maxWidth < 730.dp * scale || maxHeight < 396.dp
            val showFeedbackLabel = maxWidth >= 640.dp * scale
            val stacked = maxWidth < 460.dp || maxWidth < 310.dp * scale
            val iconOnly = stacked || maxWidth < 480.dp * scale
            val side = if (compact) 14.dp else 28.dp
            val rowHeight = if (compact) 46.dp else 52.dp
            val panelWidth = if (compact) minOf(242.dp, maxWidth * 0.42f) else minOf(312.dp, maxWidth * 0.335f)
            Column(Modifier.fillMaxSize().padding(horizontal = side, vertical = if (compact) 8.dp else 14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_brand), "地平线上",
                            Modifier.size(25.dp), tint = ink.accent)
                        if (!stacked) Text("地平线上", Modifier.padding(start = 8.dp),
                            fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = ink.primary, maxLines = 1)
                        Text("V$version", Modifier.clip(CircleShape).horizonAction(onClick = onVersion)
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                            fontSize = 11.sp, color = ink.secondary, maxLines = 1)
                    }
                    HorizonButton(Icons.AutoMirrored.Outlined.HelpOutline, "使用引导", ink, !compact, onClick = callbacks.onGuideIntro)
                    HorizonButton(Icons.Outlined.Feedback, "问题反馈", ink, showFeedbackLabel, onClick = onFeedback)
                    HorizonButton(Icons.Outlined.GridView, "工具中心", ink, onClick = onTools)
                    HorizonButton(if (ink.night) Icons.Outlined.LightMode else Icons.Rounded.NightlightRound,
                        "切换夜间红光模式", ink) { BeichenThemeState.toggle(context) }
                    MountStop(Modifier.padding(start = 6.dp).reserveWorkspaceDrag(), compact = compact)
                }
                val body = Modifier.weight(1f).fillMaxWidth().padding(vertical = if (compact) 3.dp else 7.dp)
                if (stacked) {
                    Column(body.homeVerticalScroll(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        HomeClock(ink, true, site)
                        PreparationPanel(ink, callbacks, scan, true, Modifier.fillMaxWidth())
                    }
                } else {
                    Row(body, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Box(Modifier.weight(1f).homeVerticalScroll()) {
                            HomeClock(ink, compact, site)
                        }
                        Box(Modifier.width(panelWidth).homeVerticalScroll()) {
                            PreparationPanel(ink, callbacks, scan, compact, Modifier.fillMaxWidth())
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                    .background(ink.panel.copy(alpha = 0.76f))
                    .border(1.dp, ink.stroke, RoundedCornerShape(22.dp)).padding(5.dp)
                    .tabTrack(selectedTab, BeichenTab.entries.size),
                    verticalAlignment = Alignment.CenterVertically) {
                    BeichenTab.entries.forEach { tab ->
                        val selected = tab == selectedTab
                        Row(Modifier.weight(1f).heightIn(min = rowHeight).clip(RoundedCornerShape(17.dp))
                            .semantics { this.selected = selected }
                            .horizonAction(role = Role.Tab) { onTab(tab) },
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 9.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(tab.icon, if (iconOnly) tab.label else null, Modifier.size(if (compact) 19.dp else 23.dp),
                                tint = tabTint(selected, ink.accent))
                            if (!iconOnly) Text(tab.label, color = tabTint(selected, ink.primary),
                                fontSize = if (compact) 12.sp else 15.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
        }
        if (hidden) Box(Modifier.matchParentSize().screenShield())
    }
}

/** 在首页浮层之外记住手机定位。离开首页即取消请求，不借用星图站点，也不写入存储。 */
@Composable
internal fun rememberHomeSite(visible: Boolean, allowed: Boolean): NinaAstro.Site? {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var last by remember(allowed) { mutableStateOf<SkySiteFix?>(null) }
    if (!allowed) return null
    val manager = remember(context) { context.getSystemService(LocationManager::class.java) } ?: return null
    val enabled = remember(visible, manager, last) { LocationManagerCompat.isLocationEnabled(manager) }
    LaunchedEffect(last) {
        val saved = last ?: return@LaunchedEffect
        delay(saved.elapsedMs + HOME_FIX_MAX_AGE_MS + 1 - SystemClock.elapsedRealtime())
        if (last == saved) last = null
    }
    LaunchedEffect(owner, visible, manager) {
        if (!visible) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val on = LocationManagerCompat.isLocationEnabled(manager)
                last = homeSiteFix(last, null, SystemClock.elapsedRealtime(), on)
                val fix = try {
                    if (on) manager.currentSkySite() else null
                } catch (_: SecurityException) {
                    last = null
                    return@repeatOnLifecycle
                }
                last = homeSiteFix(last, fix, SystemClock.elapsedRealtime(),
                    LocationManagerCompat.isLocationEnabled(manager))
                if (fix != null && fix == last) BeichenThemeState.updateSolarSite(fix.latitude, fix.longitude)
                delay(if (fix != null) 10 * 60_000L else 60_000L)
            }
        }
    }
    return homeSiteFix(last, null, SystemClock.elapsedRealtime(), enabled)?.let {
        NinaAstro.Site(it.latitude, it.longitude)
    }
}

@Composable
private fun HomeClock(ink: HorizonInk, compact: Boolean, currentSite: NinaAstro.Site?) {
    val owner = LocalLifecycleOwner.current
    var now by remember { mutableStateOf(Date()) }
    var night by remember { mutableStateOf<ObservationNight?>(null) }
    LaunchedEffect(owner, currentSite) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                now = Date()
                val ms = now.time
                night = withContext(Dispatchers.Default) { observationNight(ms, currentSite) }
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }
    val size = with(LocalDensity.current) { (if (compact) 46.dp else 68.dp).toSp() }
    val small = if (compact) 12.sp else 14.sp
    Column(Modifier.padding(start = if (compact) 4.dp else 16.dp)) {
        Text(SimpleDateFormat("HH:mm", Locale.ROOT).format(now), color = ink.primary,
            fontSize = size, fontWeight = FontWeight.Light, letterSpacing = size * -0.045f, lineHeight = size * 1.07f)
        Text(SimpleDateFormat("M 月 d 日    EEEE", Locale.CHINA).format(now),
            Modifier.padding(start = 4.dp), color = ink.primary, fontSize = small)
        Spacer(Modifier.height(if (compact) 12.dp else 23.dp))
        @Composable
        fun status(text: String, icon: @Composable () -> Unit) {
            Row(Modifier.padding(start = 4.dp).heightIn(min = 22.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                icon()
                Text(text, color = ink.primary, fontSize = small)
            }
        }
        night?.let { data ->
            status("${data.moonName}   照亮 ${data.illuminationPercent}%") { MoonDisc(ink, data) }
            Spacer(Modifier.height(if (compact) 7.dp else 11.dp))
            status(darkWindowLabel(if (currentSite != null) data.darkWindow else null)) {
                Icon(Icons.Outlined.NightsStay, null, Modifier.size(18.dp), tint = ink.primary)
            }
        }
    }
}

@Composable
private fun MoonDisc(ink: HorizonInk, data: ObservationNight) {
    Canvas(Modifier.size(18.dp)) {
        val r = size.width / 2f
        val terminator = 1f - data.illuminationPercent / 50f
        val halfWidth = r * kotlin.math.abs(terminator)
        val side = if (data.waxing) 180f else -180f
        drawCircle(ink.secondary.copy(alpha = 0.4f))
        val lit = Path().apply {
            arcTo(Rect(0f, 0f, 2*r, 2*r), -90f, side, true)
            if (halfWidth > 0f) arcTo(Rect(r-halfWidth, 0f, r+halfWidth, 2*r),
                90f, if (terminator > 0f) -side else side, false)
            close()
        }
        drawPath(lit, ink.primary)
    }
}

@Composable
private fun PreparationPanel(ink: HorizonInk, callbacks: MainOverlayCallbacks, scan: () -> Unit,
                             compact: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(if (compact) 18.dp else 24.dp)
    Column(modifier.clip(shape).background(ink.panel.copy(alpha = 0.77f))
        .border(1.dp, ink.stroke, shape).padding(horizontal = if (compact) 12.dp else 20.dp,
            vertical = if (compact) 2.dp else 7.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("观测准备", Modifier.weight(1f), color = ink.secondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            HorizonButton(Icons.Outlined.Tune, "设备档案", ink, text = !compact, onClick = callbacks.onDeviceProfiles)
        }
        @Composable
        fun entry(label: String, icon: ImageVector, onClick: () -> Unit) {
            Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 38.dp else 49.dp)
                .clip(RoundedCornerShape(10.dp)).horizonAction(onClick = onClick),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(icon, null, Modifier.size(21.dp), tint = ink.accent)
                Text(label, Modifier.weight(1f), color = ink.primary, fontSize = if (compact) 13.sp else 15.sp,
                    fontWeight = FontWeight.Medium)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = ink.secondary)
            }
        }
        entry("连接赤道仪", Icons.Outlined.ControlCamera, callbacks.onSwitchConnect)
        HorizontalDivider(color = ink.stroke)
        entry("选择导星相机", Icons.Outlined.GpsFixed, callbacks.onCameraSource)
        HorizontalDivider(color = ink.stroke)
        entry("选择主相机", Icons.Outlined.CameraAlt, scan)
        HorizontalDivider(color = ink.stroke)
        entry("三点极轴", Icons.Outlined.Explore, callbacks.onPolarAlign)
    }
}

@Composable
private fun HomeCameraPicker(
    ink: HorizonInk, devices: List<UsbScan.DevInfo>, refresh: () -> Unit, dismiss: () -> Unit,
    choose: (UsbScan.DevInfo) -> Unit,
) {
    ConsoleDialog(dismiss) {
        Column(Modifier.widthIn(max = 380.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(ink.panel).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (devices.isEmpty()) "未检测到主相机" else "选择主相机",
                color = ink.primary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (devices.isEmpty()) {
                Text("请用 OTG 数据线连接相机并开机。尼康 Z30 请选择 USB → MTP/PTP，其他单反或微单请切到联机拍摄模式。天文和 UVC 相机连接时选择「作为主相机」。",
                    color = ink.secondary, fontSize = 14.sp, lineHeight = 22.sp)
            }
            for (info in devices) {
                val name = info.ptpName ?: info.product ?: info.astroVendor?.displayName ?: "USB 相机"
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.stroke)
                    .horizonAction { choose(info) }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("$name  ·  USB #${info.device.deviceId}", Modifier.weight(1f),
                        color = ink.primary, fontSize = 14.sp)
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = ink.accent)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                HorizonButton(Icons.Outlined.Close, "取消", ink, true, onClick = dismiss)
                HorizonButton(Icons.Outlined.Refresh, "重新扫描", ink, true, onClick = refresh)
            }
        }
    }
}
