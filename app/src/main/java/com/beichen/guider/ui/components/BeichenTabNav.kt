package com.beichen.guider.ui.components

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowDropUp
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.ControlCamera
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.R
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.ui.tourTarget
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme

/**
 * 四个平级主工作区标签（顺序：导星 → 赤道仪 → 单反 → 星图）。
 * 全部运行在单 MainActivity 内的共享页面舞台，同窗口左右横向平移切换。
 */
enum class BeichenTab(
    val index: Int,
    val label: String,
    val icon: ImageVector,
) {
    GUIDER(0, "导星", Icons.Rounded.GpsFixed),
    MOUNT(1, "赤道仪", Icons.Rounded.ControlCamera),
    DSLR(2, "主相机", Icons.Rounded.PhotoCamera),
    SKYCHART(3, "星图", Icons.Rounded.Explore);

    companion object {
        fun byIndex(i: Int): BeichenTab? = entries.firstOrNull { it.index == i }
    }
}

enum class GuideMenuAction(val title: String, val icon: ImageVector) {
    SETTINGS("导星设置", Icons.Rounded.Settings),
    STARS("星点侦测", Icons.Rounded.StarOutline),
    CALIBRATION("校准数据", Icons.Rounded.GpsFixed),
    ASSISTANT("导星助手", Icons.Rounded.AutoGraph),
}

/** 只在当前页已经是导星页时展开，切页和滑动仍然一步完成。 */
@Composable
private fun GuideMenu(expanded: Boolean, dismiss: () -> Unit, onAction: (GuideMenuAction) -> Unit) {
    val c = Beichen.colors
    DropdownMenu(
        expanded = expanded, onDismissRequest = dismiss,
        containerColor = c.surfaceElevated, shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c.borderSubtle),
    ) {
        GuideMenuAction.entries.forEach { item ->
            DropdownMenuItem(
                text = { Text(item.title, color = c.textPrimary, fontSize = 14.sp) },
                leadingIcon = { Icon(item.icon, null, tint = c.accent, modifier = Modifier.size(19.dp)) },
                onClick = { dismiss(); onAction(item) },
            )
        }
    }
}

/**
 * 嵌入 MainActivity 共享舞台的子页面生命周期与返回键契约：
 * - [onTabVisibilityChanged] 仅在当前可见页启动轮询/传感器，切走立即停止以让出赤道仪指令互斥锁并省电；
 * - [handleBackPress] 优先关闭本页内部抽屉/弹窗/目标卡片，未消费时由 MainActivity 横向滑回导星页。
 */
interface BeichenTabPage {
    fun onTabVisibilityChanged(visible: Boolean)
    fun handleBackPress(): Boolean = false
}

/**
 * MainActivity 向嵌入子页暴露的轻量回调桥，用于同步共享顶栏状态而无需重复下发 :GU# 轮询。
 */
interface BeichenMainHost {
    fun onMountStatusObserved(status: OnStepCmd.Status)
}

const val EXTRA_OPEN_TOOLS = "beichen_open_tools"
const val EXTRA_TARGET_TAB = "beichen_target_tab"

/**
 * 兼容轻量外壳 Activity 跳转回单窗口 MainActivity 指定标签页。
 */
@Suppress("DEPRECATION")
fun Activity.switchBeichenTab(
    current: BeichenTab,
    target: BeichenTab,
    openTools: Boolean = false,
) {
    if (this is MainActivity) {
        selectTab(target, animate = true)
        if (openTools) openToolsSheet()
        return
    }
    if (current == target && !openTools) return
    val intent = Intent(this, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        putExtra(EXTRA_TARGET_TAB, target.index)
        if (openTools) putExtra(EXTRA_OPEN_TOOLS, true)
    }
    startActivity(intent)
    finish()
    when {
        target.index > current.index -> overridePendingTransition(R.anim.tab_enter_from_right, R.anim.tab_exit_to_left)
        target.index < current.index -> overridePendingTransition(R.anim.tab_enter_from_left, R.anim.tab_exit_to_right)
        else -> overridePendingTransition(0, 0)
    }
}

/**
 * 横屏顶栏平级四标签切换条（导星 | 赤道仪 | 单反 | 星图），四页完全一致。
 */
@Composable
fun BeichenLandscapeTabBar(
    active: BeichenTab,
    onSelect: (BeichenTab) -> Unit,
    glass: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    iconsOnly: Boolean = false,
    iconPadding: Int = 8,
    onGuideAction: ((GuideMenuAction) -> Unit)? = null,
) {
    BeichenTheme {
        val c = Beichen.colors
        var menuOpen by remember(active) { mutableStateOf(false) }
        Surface(
            modifier = modifier.tourTarget("tabs").height(34.dp),
            shape = RoundedCornerShape(999.dp),
            color = if (glass) c.surface.copy(alpha = 0.56f) else c.surfaceInput,
            border = BorderStroke(0.8.dp, if (glass) c.border else c.borderSubtle),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 3.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BeichenTab.entries.forEach { tab ->
                    val selected = tab == active
                    val menu = onGuideAction?.takeIf { selected && tab == BeichenTab.GUIDER }
                    Surface(
                        modifier = Modifier
                            .tourTarget(tab.tourId)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClickLabel = if (menu != null) "展开导星菜单" else null) {
                                if (menu != null) menuOpen = true else if (!selected) onSelect(tab)
                            },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) c.accentSoft else Color.Transparent,
                        border = if (selected) BorderStroke(0.8.dp, c.borderAccent.copy(alpha = 0.45f)) else null,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = if (compact) iconPadding.dp else 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = if (selected) c.accent else c.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            if (!iconsOnly && (!compact || selected)) {
                                Text(
                                    text = tab.label,
                                    color = if (selected) c.accent else c.textSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                            if (menu != null) {
                                Icon(Icons.Rounded.ArrowDropDown, null, tint = c.accent, modifier = Modifier.size(12.dp))
                                GuideMenu(menuOpen, { menuOpen = false }, menu)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 竖屏底部常驻 Dock（导星 | 赤道仪 | 单反 | 星图 | 更多），四页完全一致。
 * 支持点击切换，也支持在 Dock 条上左右轻扫快速切到相邻标签页（不干扰星图/取景框手势）。
 */
@Composable
fun BeichenPortraitDock(
    active: BeichenTab,
    onSelect: (BeichenTab) -> Unit,
    onMore: () -> Unit,
    glass: Boolean = false,
    modifier: Modifier = Modifier,
    onGuideAction: ((GuideMenuAction) -> Unit)? = null,
) {
    BeichenTheme {
        val c = Beichen.colors
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .height(58.dp)
                .pointerInput(active) {
                    var totalDrag = 0f
                    var triggered = false
                    detectHorizontalDragGestures(
                        onDragStart = {
                            totalDrag = 0f
                            triggered = false
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            if (triggered) return@detectHorizontalDragGestures
                            totalDrag += dragAmount
                            if (totalDrag <= -48f) {
                                BeichenTab.byIndex(active.index + 1)?.let { next ->
                                    triggered = true
                                    onSelect(next)
                                }
                            } else if (totalDrag >= 48f) {
                                BeichenTab.byIndex(active.index - 1)?.let { prev ->
                                    triggered = true
                                    onSelect(prev)
                                }
                            }
                        },
                    )
                },
            shape = RoundedCornerShape(18.dp),
            color = if (glass) c.surface.copy(alpha = 0.56f) else c.surface,
            border = BorderStroke(0.8.dp, if (glass) c.border else c.borderSubtle),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BeichenTab.entries.forEach { tab ->
                    val selected = tab == active
                    DockNavItem(
                        label = tab.label,
                        icon = tab.icon,
                        selected = selected,
                        modifier = Modifier.weight(1f).tourTarget(tab.tourId),
                        guideMenu = onGuideAction?.takeIf { selected && tab == BeichenTab.GUIDER },
                        onClick = { if (!selected) onSelect(tab) },
                    )
                }
                DockNavItem(
                    label = "更多",
                    icon = Icons.Rounded.GridView,
                    selected = false,
                    modifier = Modifier.weight(1f).tourTarget("tools"),
                    onClick = onMore,
                )
            }
        }
    }
}

private val BeichenTab.tourId get() = when (this) {
    BeichenTab.GUIDER -> "guide.menu"
    BeichenTab.MOUNT -> "nav.mount"
    BeichenTab.DSLR -> "nav.camera"
    BeichenTab.SKYCHART -> "nav.sky"
}

@Composable
private fun DockNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    guideMenu: ((GuideMenuAction) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = Beichen.colors
    var open by remember(selected) { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = if (guideMenu != null) "展开导星菜单" else null) {
                if (guideMenu != null) open = true else onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) c.accent else c.textSecondary,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    color = if (selected) c.accent else c.textMuted,
                    fontSize = 10.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
                if (guideMenu != null) Icon(Icons.Rounded.ArrowDropUp, null, tint = c.accent, modifier = Modifier.size(12.dp))
            }
        }
        if (guideMenu != null) GuideMenu(open, { open = false }, guideMenu)
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(18.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(c.accent)
            )
        }
    }
}
