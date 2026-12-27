package com.beichen.guider.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenThemeState

private data class Tool(
    val title: String,
    val hint: String,
    val icon: ImageVector,
    val open: () -> Unit,
)

/** 尺寸取自抽屉实际剩余空间，不依赖机型或固定的横竖屏断点。 */
internal class ToolsLayout(width: Dp, height: Dp, fontScale: Float) {
    private val scale = fontScale.coerceAtLeast(1f)
    // 标准行除文字外需要 68dp（两侧留白、图标和间距），紧凑行需要 42dp。
    val compact = height < 310.dp || width < 500.dp || (width - 28.dp) / 3 < 70.dp + 56.dp * scale
    val gap = if (compact) 8.dp else 14.dp
    private val columnWidth = (width - gap * 2) / 3
    // 大字号优先保留分组和四字入口，放不下图标时先收起图标。
    val stacked = columnWidth < 18.dp + 52.dp * scale
    val showIcons = stacked || columnWidth >= 44.dp + 52.dp * scale
    val headingHeight = (if (compact) 26.dp else 32.dp).coerceAtLeast(18.dp * scale + 4.dp)
    val footerHeight = if (compact) 48.dp else 54.dp
    val contributorHeight = 48.dp
    // 头像、内边距和箭头约 70dp，最长昵称 8 个汉字。窄屏先释放标题占用的列宽。
    private val cardWidth = 70.dp + 96.dp * scale
    val alignContributorColumns = columnWidth >= cardWidth
    val inlineContributorTitle = width >= cardWidth * 2 + gap * 2 + 36.dp * scale
    // 给两条分隔线及像素取整留余量。更矮的窗口允许滚动，不压缩触控区。
    val rowHeight = if (stacked) 64.dp else
        ((height - headingHeight - gap * 2 - footerHeight - contributorHeight - 4.dp) / 3).coerceIn(48.dp, 84.dp)
    val showHints = stacked || (rowHeight >= 33.dp * scale + 8.dp &&
        columnWidth >= (if (compact) 44.dp else 70.dp) + 66.dp * scale)
    val showDetails = !compact && columnWidth >= 84.dp + 108.dp * scale
    val stackShortcuts = columnWidth < 66.dp + 52.dp * scale
}

@Composable
internal fun MainToolsSheet(state: MainOverlayState, cb: MainOverlayCallbacks) {
    var about by remember(state.toolsOpen) { mutableStateOf(false) }
    val backToTools = { about = false }
    BackHandler(state.toolsOpen && about, backToTools)
    BeichenSideSheet(
        visible = state.toolsOpen,
        title = if (about) "关于" else "工具中心",
        width = 640.dp,
        compactOnShortScreens = true,
        onBack = if (about) backToTools else null,
        headerActions = {
            if (!about) {
                state.updates?.let { updates ->
                    BeichenButton(
                        text = if (updates.notice) "有更新" else "应用更新",
                        modifier = Modifier.tourTarget("tool.更新"),
                        variant = if (updates.notice) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                        horizontalPadding = 8.dp,
                        onClick = { state.toolsOpen = false; updates.open() },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                BeichenButton("关于", { about = true }, Modifier.widthIn(min = 64.dp), horizontalPadding = 8.dp)
            }
        },
        onDismiss = { state.toolsOpen = false },
    ) {
        val toolsScroll = rememberScrollState()
        if (about) AppAboutPage(state.updates?.local?.name)
        else MainToolsSheetBody(state, cb, toolsScroll)
    }
}

@Composable
private fun MainToolsSheetBody(state: MainOverlayState, cb: MainOverlayCallbacks, toolsScroll: ScrollState) {
    val c = Beichen.colors
    val context = LocalContext.current
    // 抽屉淡出期间仍在组合树中，避免连点打开第二个工具。
    fun openTool(open: () -> Unit) {
        if (!state.toolsOpen) return
        state.toolsOpen = false
        open()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = ToolsLayout(maxWidth, maxHeight, LocalDensity.current.fontScale)

        @Composable
        fun Group(title: String, color: Color, vararg tools: Tool, modifier: Modifier) {
            Column(modifier) {
                Text(
                    title, color = color, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp,
                    modifier = Modifier.semantics { heading() }.heightIn(min = layout.headingHeight),
                )
                Surface(
                    shape = RoundedCornerShape(14.dp), color = c.surfaceElevated,
                    border = BorderStroke(1.dp, c.borderSubtle),
                ) {
                    Column {
                        tools.forEachIndexed { index, tool ->
                            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = c.border)
                            ToolRow(tool, color, layout) { openTool(tool.open) }
                        }
                    }
                }
            }
        }

        @Composable
        fun Groups(modifier: Modifier) {
            Group("拍摄准备", c.accent,
                Tool("三点极轴", "测量极轴偏差", Icons.Rounded.Explore, cb.onPolarAlign),
                Tool("相机来源", "连接导星相机", Icons.Rounded.CameraAlt, cb.onCameraSource),
                Tool("设备档案", "焦距与像元", Icons.Rounded.Devices, cb.onDeviceProfiles),
                modifier = modifier,
            )
            Group("导星检查", c.raColor,
                Tool("星点侦测", "查看星点质量", Icons.Rounded.StarOutline, cb.onStarMonitor),
                Tool("校准数据", "位移与夹角", Icons.Rounded.GpsFixed, cb.onCalibData),
                Tool("导星助手", "极轴监测与空程", Icons.Rounded.AutoGraph, cb.onAssistant),
                modifier = modifier,
            )
            Group("故障排查", c.decColor,
                Tool("链路总览", "连接与参数", Icons.Rounded.Link, cb.onLinkSummary),
                Tool("相机诊断", "帧率与分辨率", Icons.Rounded.MonitorHeart, cb.onCameraDiag),
                Tool("指令监视", "赤道仪收发", Icons.Rounded.Terminal, cb.onCmdMonitor),
                modifier = modifier,
            )
        }

        @Composable
        fun Shortcuts(modifier: Modifier) {
            val slot = modifier.heightIn(min = layout.footerHeight)
            ToolShortcut("使用引导", Icons.AutoMirrored.Rounded.HelpOutline, "分步导览与演示",
                slot.tourTarget("tool.使用引导"), layout.showDetails) { openTool(cb.onGuideIntro) }
            ToolShortcut("观测仿真", Icons.Rounded.Science, "离线双镜", slot.tourTarget("tool.观测仿真"), layout.showDetails) {
                openTool { context.startActivity(Intent(context, ObservatoryActivity::class.java)) }
            }
            ToolShortcut("外观配色", Icons.Rounded.Palette,
                if (c.isRedMode) "夜间红光" else BeichenThemeState.scheduleMode.label, slot, layout.showDetails) {
                openTool { state.themeDialogOpen = true }
            }
        }

        val gap = Arrangement.spacedBy(layout.gap)
        Column(Modifier.fillMaxWidth().verticalScroll(toolsScroll), gap) {
            state.developer?.takeIf { it.enabled }?.let { dev ->
                ToolShortcut("开发者工具", Icons.Rounded.Terminal,
                    if (dev.recording) "● 正在记录" else "设备、选星与诊断包",
                    Modifier.fillMaxWidth().heightIn(min = layout.footerHeight), true) { openTool(dev::open) }
            }
            if (layout.stacked) Groups(Modifier.fillMaxWidth())
            else Row(Modifier.fillMaxWidth(), gap) { Groups(Modifier.weight(1f)) }
            if (layout.stackShortcuts) Shortcuts(Modifier.fillMaxWidth())
            else Row(Modifier.fillMaxWidth(), gap) { Shortcuts(Modifier.weight(1f)) }
            AppContributors(layout)
        }
    }
}

@Composable
private fun ToolRow(tool: Tool, tint: Color, layout: ToolsLayout, onClick: () -> Unit) {
    val c = Beichen.colors
    val compact = layout.compact
    Row(
        modifier = Modifier.tourTarget("tool." + tool.title).fillMaxWidth().heightIn(min = layout.rowHeight)
            .clickable(role = Role.Button, onClickLabel = if (layout.showHints) null else tool.hint, onClick = onClick)
            .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        if (layout.showIcons) Box(
            modifier = if (compact) Modifier.size(20.dp) else
                Modifier.size(34.dp).background(tint.copy(alpha = 0.1f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(tool.icon, null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(tool.title, color = c.textPrimary, fontWeight = FontWeight.SemiBold,
                fontSize = if (compact) 13.sp else 14.sp, lineHeight = 18.sp)
            if (layout.showHints) Text(tool.hint, color = c.textSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun ToolShortcut(
    title: String, icon: ImageVector, detail: String, modifier: Modifier, showDetail: Boolean, onClick: () -> Unit,
) {
    val c = Beichen.colors
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(c.surfaceInput)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (showDetail) 12.dp else 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (showDetail) 8.dp else 4.dp),
    ) {
        Icon(icon, null, tint = c.textSecondary, modifier = Modifier.size(18.dp))
        Text(title, color = c.textPrimary, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        if (showDetail) Text(detail, color = c.textSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.textSecondary, modifier = Modifier.size(18.dp))
    }
}
