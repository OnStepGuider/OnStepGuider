package com.beichen.guider.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.ui.components.MountStop
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenThemeState

private data class Tool(val title: String, val hint: String, val icon: ImageVector, val open: () -> Unit)

/** 全屏工具页。宽屏左侧为拍摄准备，右侧每行一个任务组；放大字号时改为纵向滚动。 */
internal class ToolsLayout(width: Dp, height: Dp, fontScale: Float) {
    private val scale = fontScale.coerceAtLeast(1f)
    val stacked = width < 470.dp || width < 350.dp * scale
    val compact = height < 295.dp || width < 720.dp * scale
    val gap = if (height < 275.dp) 6.dp else if (compact) 10.dp else 20.dp
    val featureWidth = if (stacked) width else (width - gap) * 0.325f
    val groupWidth = if (stacked) width else width - featureWidth - gap
    val onePerLine = groupWidth < (12.dp + 52.dp * scale) * 3
    val hints = !onePerLine && groupWidth >= (138.dp + 225.dp * scale) && !compact
    val verticalIcons = !onePerLine && groupWidth < (62.dp + 56.dp * scale) * 3
    val headingHeight = (16.dp * scale + 4.dp).coerceAtLeast(if (compact) 21.dp else 24.dp)
    val rowHeight = ((height - gap * 2 - 3.dp) / 3 - headingHeight)
        .coerceIn(if (verticalIcons) 32.dp + 18.dp * scale else 48.dp, (86.dp * scale).coerceAtLeast(48.dp))
    val contentHeight = (rowHeight + headingHeight) * 3 + gap * 2
    val featureHeight = if (stacked) 154.dp else (contentHeight - (rowHeight + gap) * 2).coerceAtLeast(78.dp)
}

internal enum class ToolsPage(val title: String) {
    TOOLS("工具中心"), ABOUT("关于"), FEEDBACK("问题反馈"), WALLPAPER("选择壁纸"), SETTINGS("应用设置")
}

@Composable
internal fun MainToolsSheet(state: MainOverlayState, cb: MainOverlayCallbacks) {
    val ink = HorizonInk(Beichen.colors)
    val page = state.toolsPath.last()
    val atRoot = page == ToolsPage.TOOLS
    // 导览会自动滚动到高亮项，单独保存用户进入导览前的位置。
    val userScroll = rememberScrollState()
    val scroll = if ((LocalContext.current as? MainActivity)?.tourSession != null) rememberScrollState() else userScroll
    val covered = state.assistantOpen || state.cameraSourceOpen ||
        state.updates?.visible == true || state.developer?.visible == true
    AnimatedVisibility(
        visible = state.toolsOpen,
        enter = fadeIn(tween(135)) + scaleIn(tween(220), initialScale = 0.965f),
        exit = fadeOut(tween(110)),
    ) {
        ToolsSurface(ink, if (atRoot) state.wallpaper else null, covered) {
            val scale = LocalDensity.current.fontScale
            val narrow = maxWidth < 640.dp * scale
            val pad = if (maxWidth < 660.dp || maxHeight < 355.dp) 12.dp else 26.dp
            val showDeveloperText = maxWidth > 850.dp * scale
            val smallStop = maxWidth < 390.dp
            Column(Modifier.fillMaxSize().padding(horizontal = pad, vertical = pad / 2)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    HorizonButton(Icons.AutoMirrored.Outlined.ArrowBack, if (atRoot) "关闭" else "返回", ink, onClick = state::backTool)
                    Text(page.title, Modifier.weight(1f).semantics { heading() },
                        color = ink.primary, fontSize = if (narrow) 17.sp else 21.sp, fontWeight = FontWeight.Bold)
                    if (atRoot) Row(Modifier.widthIn(max = (this@ToolsSurface.maxWidth - 210.dp).coerceAtLeast(48.dp))
                        .horizontalScroll(rememberScrollState())) {
                        HorizonButton(Icons.Outlined.Settings, "应用设置", ink, !narrow) {
                            state.pushTool(ToolsPage.SETTINGS)
                        }
                        state.developer?.takeIf { it.enabled }?.let { dev ->
                            HorizonButton(Icons.Outlined.Terminal, "开发者工具", ink, showDeveloperText) {
                                dev.open()
                            }
                        }
                        HorizonButton(Icons.Outlined.Wallpaper, "壁纸", ink, !narrow) { state.pushTool(ToolsPage.WALLPAPER) }
                        state.updates?.let { updates ->
                            HorizonButton(if (updates.notice) Icons.Outlined.NewReleases else Icons.Outlined.SystemUpdate,
                                if (updates.notice) "有更新" else "应用更新", ink, !narrow, Modifier.tourTarget("tool.更新")) {
                                updates.open()
                            }
                        }
                        HorizonButton(Icons.Outlined.Info, "关于", ink, !narrow) { state.pushTool(ToolsPage.ABOUT) }
                    }
                    MountStop(Modifier.padding(start = 8.dp).tourStopAnchor(), compact = smallStop)
                }
                Spacer(Modifier.height(pad / 2))
                AnimatedContent(page, Modifier.weight(1f), label = "工具子页", transitionSpec = {
                    val direction = if (targetState > initialState) 1 else -1
                    (fadeIn(tween(170, 40)) + slideInHorizontally(tween(220)) { direction * it / 14 }) togetherWith
                        fadeOut(tween(100))
                }) { detail ->
                    when (detail) {
                        ToolsPage.TOOLS -> ToolsContent(state, cb, ink, scroll)
                        ToolsPage.ABOUT -> AppAboutPage(state.updates?.local?.name) { state.pushTool(ToolsPage.FEEDBACK) }
                        ToolsPage.FEEDBACK -> FeedbackPage()
                        ToolsPage.WALLPAPER -> WallpaperPage(state) { state.openTools() }
                        ToolsPage.SETTINGS -> AppSettingsPage(state.observing, ink) { change ->
                            // 同一帧内连续操作也要以最新值为准，不能用上一帧的设置覆盖其它开关。
                            state.observing = change(state.observing)
                            cb.onSaveObserving()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolsSurface(
    ink: HorizonInk, wallpaper: WallpaperStyle?, covered: Boolean, content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().screenShield().background(ink.background)) {
        if (wallpaper?.tools == true) WallpaperBackdrop(wallpaper, ink, Modifier.matchParentSize(), tools = true)
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()
            .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier), content = content)
    }
}

@Composable
private fun ToolsContent(state: MainOverlayState, cb: MainOverlayCallbacks, ink: HorizonInk, scroll: ScrollState) {
    // 对话框、抽屉和独立页面覆盖在工具中心上，关闭子页时无需重建工具中心。
    fun launch(action: () -> Unit) {
        if (!state.toolsOpen) return
        action()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = ToolsLayout(maxWidth, maxHeight, LocalDensity.current.fontScale)
        val shape = RoundedCornerShape(if (layout.compact) 16.dp else 22.dp)
        val gap = Arrangement.spacedBy(layout.gap)
        val settings = Tool("外观配色", if (ink.night) "夜间红光" else BeichenThemeState.scheduleMode.label,
            Icons.Outlined.Palette) { state.themeDialogOpen = true }

        @Composable
        fun item(tool: Tool, color: Color, modifier: Modifier, feature: Boolean = false) {
            val vertical = layout.verticalIcons || (feature && layout.featureWidth < 330.dp && !layout.onePerLine)
            val slot = modifier.heightIn(min = layout.rowHeight)
                .tourTarget("tool." + tool.title).clip(RoundedCornerShape(16.dp))
                .then(if (feature) Modifier.background(ink.panel) else Modifier)
                .horizonAction(tool.hint) { launch(tool.open) }
            if (vertical) {
                Column(slot, horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                    Icon(tool.icon, null, Modifier.size(if (layout.compact) 20.dp else 24.dp), tint = color)
                    Text(tool.title, color = ink.primary, fontSize = if (layout.compact) 12.sp else 14.sp,
                        fontWeight = FontWeight.Medium)
                }
            } else {
                Row(slot.padding(horizontal = if (layout.compact) 4.dp else 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (layout.compact) 6.dp else 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(if (layout.compact) 28.dp else 40.dp)
                        .background(color.copy(alpha = 0.105f), RoundedCornerShape(13.dp)),
                        contentAlignment = Alignment.Center) {
                        Icon(tool.icon, null, Modifier.size(if (layout.compact) 18.dp else 22.dp), tint = color)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(tool.title, color = ink.primary, fontSize = if (layout.compact) 13.sp else 15.sp,
                            fontWeight = FontWeight.SemiBold)
                        if (layout.hints && !feature) Text(tool.hint, color = ink.secondary, fontSize = 11.sp)
                    }
                }
            }
        }

        @Composable
        fun group(title: String, tint: Color, vararg tools: Tool) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.heightIn(min = layout.headingHeight), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.semantics { heading() }, color = ink.secondary, fontSize = 12.sp, lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium)
                    HorizontalDivider(Modifier.padding(start = 13.dp), color = ink.stroke)
                }
                if (layout.onePerLine) tools.forEach { item(it, tint, Modifier.fillMaxWidth()) }
                else Row { tools.forEach { item(it, tint, Modifier.weight(1f)) } }
            }
        }

        @Composable
        fun setup() {
            Column(Modifier.width(layout.featureWidth), verticalArrangement = gap) {
                Box(Modifier.fillMaxWidth().heightIn(min = layout.featureHeight).tourTarget("tool.三点极轴")
                    .clip(shape).border(1.dp, ink.stroke, shape).horizonAction { launch(cb.onPolarAlign) }) {
                    PolarFeatureArt(Modifier.matchParentSize(), ink.night)
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Transparent, Color.Black.copy(alpha = 0.78f)))))
                    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .padding(if (layout.compact) 12.dp else 19.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("三点极轴", color = ink.primary, fontSize = if (layout.compact) 17.sp else 22.sp,
                                fontWeight = FontWeight.Bold)
                            if (!layout.compact) Text("测量极轴偏差", color = ink.secondary, fontSize = 12.sp)
                        }
                        if (!layout.compact) Icon(Icons.Outlined.NorthEast, null,
                            Modifier.background(ink.primary, CircleShape).padding(9.dp).size(18.dp), tint = ink.background)
                    }
                }
                val camera = Tool("相机来源", "连接导星相机", Icons.Outlined.CameraAlt, cb.onCameraSource)
                val profile = Tool("设备档案", "焦距与像元", Icons.Outlined.Devices, cb.onDeviceProfiles)
                if (layout.onePerLine) {
                    item(camera, ink.accent, Modifier.fillMaxWidth(), true)
                    item(profile, ink.accent, Modifier.fillMaxWidth(), true)
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(camera, ink.accent, Modifier.weight(1f), true)
                    item(profile, ink.accent, Modifier.weight(1f), true)
                }
                val budget by com.beichen.guider.observing.PhoneThermals.changes.collectAsState()
                item(Tool("观测工作台", "手机温控 · ${budget.label}", Icons.Outlined.Dashboard, cb.onObservationBoard),
                    ink.accent, Modifier.fillMaxWidth(), true)
            }
        }

        @Composable
        fun groups() {
            Column(Modifier.width(layout.groupWidth), verticalArrangement = gap) {
                group("导星检查", ink.accent,
                    Tool("星点侦测", "查看星点质量", Icons.Outlined.StarOutline, cb.onStarMonitor),
                    Tool("校准数据", "位移与夹角", Icons.Outlined.GpsFixed, cb.onCalibData),
                    Tool("导星助手", "极轴监测与空程", Icons.Outlined.AutoGraph, cb.onAssistant))
                group("故障排查", ink.diagnostics,
                    Tool("链路总览", "连接与参数", Icons.Outlined.Link, cb.onLinkSummary),
                    Tool("相机诊断", "帧率与分辨率", Icons.Outlined.MonitorHeart, cb.onCameraDiag),
                    Tool("指令监视", "赤道仪收发", Icons.Outlined.Terminal, cb.onCmdMonitor))
                group("帮助与设置", ink.explore,
                    Tool("使用引导", "分步导览", Icons.AutoMirrored.Outlined.HelpOutline, cb.onGuideIntro),
                    Tool("问题反馈", "报告故障与统计", Icons.Outlined.Feedback) {
                        state.pushTool(ToolsPage.FEEDBACK)
                    }, settings)
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = gap) {
            if (layout.stacked) {
                setup()
                groups()
            } else Row(horizontalArrangement = gap) {
                setup()
                groups()
            }
        }
    }
}
