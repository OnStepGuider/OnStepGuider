package com.beichen.guider.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.beichen.guider.camera.CameraModes
import com.beichen.guider.guide.AlgoParam
import com.beichen.guider.guide.AlgoSpecs
import com.beichen.guider.guide.GuideServer
import com.beichen.guider.util.Prefs
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenConfirmDialog
import com.beichen.guider.ui.components.BeichenKeypadDialog
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.MetricTile
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState

/**
 * 主控台 Compose 状态桥：连接 MainActivity 的原生硬件引擎与现代 Compose 抽屉/弹窗层。
 */
class MainOverlayState {
    var toolsOpen by mutableStateOf(false)
    var settingsOpen by mutableStateOf(false)
    var settingsRevision by mutableIntStateOf(0)
    var linkInfoText by mutableStateOf<String?>(null)
    var stopTrackConfirm by mutableStateOf(false)
    var disconnectDialog by mutableStateOf(false)
    var demoInfoDialog by mutableStateOf(false)

    // 设置页实时快照字段（打开时由 MainActivity 注入）
    var demoMode by mutableStateOf(false)
    var showToolbar by mutableStateOf(true)
    var showGraph by mutableStateOf(true)
    var showScatter by mutableStateOf(true)
    var showStarImage by mutableStateOf(true)
    var showBullseye by mutableStateOf(true)
    var serverMode by mutableStateOf(true)

    var focalMm by mutableStateOf("200")
    var pixelUm by mutableStateOf("3.75")
    var binning by mutableIntStateOf(1)
    var exposureSec by mutableStateOf("2.0")
    var settleMs by mutableStateOf("700")

    var lostWaitForever by mutableStateOf(false)
    var lostStopFrames by mutableStateOf("12")
    var autoLoadCalib by mutableStateOf(true)
    var calDurationMs by mutableStateOf("750")
    var decComp by mutableStateOf(true)
    var massDetect by mutableStateOf(true)
    var massPct by mutableStateOf("50")
    var guideOutput by mutableStateOf(true)
    var stopOnGoto by mutableStateOf(true)
    var reverseDecAfterFlip by mutableStateOf(true)
    var decBacklashMs by mutableStateOf("0")

    var raAlgo by mutableIntStateOf(1)
    var decAlgo by mutableIntStateOf(4)
    var decGuideMode by mutableIntStateOf(0)
    var decFastSwitch by mutableStateOf(true)
    var pecPeriodSec by mutableStateOf("200")

    var camSelW by mutableIntStateOf(0)
    var camSelH by mutableIntStateOf(0)
    var camSupportedSizes by mutableStateOf<List<Pair<Int, Int>>>(emptyList())
    var camActualSize by mutableStateOf(0 to 0)
    var rateText by mutableStateOf("1.00×（15.04″/s）")
    var rateVerdict by mutableStateOf("正常")
    var rateInRange by mutableStateOf(true)
}

/**
 * 主控台 Compose 回调集合（解耦 UI 与 MainActivity 实现）。
 */
data class MainOverlayCallbacks(
    val onCameraSource: () -> Unit,
    val onStarMonitor: () -> Unit,
    val onCalibData: () -> Unit,
    val onAssistant: () -> Unit,
    val onDeviceProfiles: () -> Unit,
    val onRecalibrate: () -> Unit,
    val onClearCalibration: () -> Unit,
    val onClearStars: () -> Unit,
    val onCmdMonitor: () -> Unit,
    val onCameraDiag: () -> Unit,
    val onStopTrackingConfirmed: () -> Unit,
    val onResumeSidereal: () -> Unit,
    val onSwitchConnect: () -> Unit,
    val onDisconnectMount: () -> Unit,
    val onRefreshGuideRate: () -> Unit,
    val onShowRateHelp: () -> Unit,
    val onSaveSettings: (MainOverlayState) -> Unit,
    val onToggleDemoQuick: (Boolean) -> Unit,
)

/**
 * 主控台顶栏右侧的「夜间红光模式」Compose 胶囊按钮。
 */
@Composable
fun MainNightModeChip() {
    val ctx = LocalContext.current
    BeichenTheme {
        IconChipButton(
            icon = if (BeichenThemeState.nightRed) Icons.Rounded.WbTwilight else Icons.Rounded.NightlightRound,
            contentDescription = "切换夜间红光模式",
            active = BeichenThemeState.nightRed,
            size = 32.dp,
            onClick = { BeichenThemeState.toggle(ctx) },
        )
    }
}

/**
 * 主控台右侧规范化双轴导星算法控台（Compose 网格版）：
 * - RA（青色标识）/ DEC（琥珀标识）清晰分区
 * - 所有参数采用一体式步进胶囊 [ − | 参数 数值 | + ]，严格 2 列对齐，彻底消除 FlowRow 参差换行
 */
data class AlgoStripCallbacks(
    val onChooseAlgo: (forRa: Boolean) -> Unit,
    val onBumpParam: (axis: String, algo: Int, idx: Int, spec: AlgoParam, dir: Int) -> Unit,
    val onParamHelp: (axis: String, algo: Int, idx: Int, spec: AlgoParam) -> Unit,
    val onBumpLimit: (axis: String, dir: Int) -> Unit,
    val onLimitHelp: (axis: String) -> Unit,
    val onChooseDecMode: () -> Unit,
)

private sealed class AxisGridCell {
    data class Stepper(
        val label: String,
        val value: String,
        val onMinus: () -> Unit,
        val onPlus: () -> Unit,
        val onInfo: () -> Unit,
    ) : AxisGridCell()

    data class Picker(
        val label: String,
        val value: String,
        val onClick: () -> Unit,
    ) : AxisGridCell()
}

@Composable
fun MainAlgoControlCard(
    prefs: Prefs,
    revision: Int,
    cb: AlgoStripCallbacks,
) {
    // 订阅 revision 确保每次参数变更/算法切换立即重绘
    @Suppress("UNUSED_VARIABLE")
    val rev = revision
    val algoNames = remember { listOf("不修正", "滞后", "低通", "低通2", "抵抗切换", "预测PEC", "ZFilter") }
    val modeNames = remember { listOf("自动", "仅北", "仅南", "关闭") }

    BeichenTheme {
        val c = Beichen.colors

        fun buildCells(axis: String): List<AxisGridCell> {
            val algo = if (axis == "RA") prefs.raAlgo else prefs.decAlgo
            val list = ArrayList<AxisGridCell>()
            AlgoSpecs.of(algo).forEachIndexed { idx, spec ->
                val cur = AlgoSpecs.read(prefs, axis, algo, idx)
                val shortLabel = when (spec.label) {
                    "最小移动" -> "最小"
                    "预测权重" -> "预测"
                    "反应权重" -> "反应"
                    "斜率权重" -> "斜率"
                    "等效曝光" -> "曝光"
                    else -> spec.label
                }
                list.add(
                    AxisGridCell.Stepper(
                        label = shortLabel,
                        value = spec.format(cur),
                        onMinus = { cb.onBumpParam(axis, algo, idx, spec, -1) },
                        onPlus = { cb.onBumpParam(axis, algo, idx, spec, +1) },
                        onInfo = { cb.onParamHelp(axis, algo, idx, spec) },
                    )
                )
            }
            val limit = if (axis == "RA") prefs.maxRaPulseMs else prefs.maxDecPulseMs
            list.add(
                AxisGridCell.Stepper(
                    label = "限长",
                    value = "$limit",
                    onMinus = { cb.onBumpLimit(axis, -1) },
                    onPlus = { cb.onBumpLimit(axis, +1) },
                    onInfo = { cb.onLimitHelp(axis) },
                )
            )
            if (axis == "DEC") {
                list.add(
                    AxisGridCell.Picker(
                        label = "方向",
                        value = modeNames[prefs.decGuideMode.coerceIn(0, 3)],
                        onClick = cb.onChooseDecMode,
                    )
                )
            }
            return list
        }

        val raCells = buildCells("RA")
        val decCells = buildCells("DEC")

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = c.surface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                AxisControlRow(
                    axisLabel = "RA",
                    algoName = algoNames[prefs.raAlgo.coerceIn(0, 6)],
                    accentColor = c.raColor,
                    cells = raCells,
                    onPickAlgo = { cb.onChooseAlgo(true) },
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(c.bgCanvas.copy(alpha = 0.7f))
                )
                AxisControlRow(
                    axisLabel = "DEC",
                    algoName = algoNames[prefs.decAlgo.coerceIn(0, 6)],
                    accentColor = c.decColor,
                    cells = decCells,
                    onPickAlgo = { cb.onChooseAlgo(false) },
                )
            }
        }
    }
}

@Composable
private fun AxisControlRow(
    axisLabel: String,
    algoName: String,
    accentColor: Color,
    cells: List<AxisGridCell>,
    onPickAlgo: () -> Unit,
) {
    val c = Beichen.colors
    val rows = cells.chunked(2)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧固定宽度轴与算法选择块（无边框哑光 + 彩色圆点亮灭指示）
        Surface(
            modifier = Modifier
                .width(82.dp)
                .height((rows.size * 24 + (rows.size - 1).coerceAtLeast(0) * 5).coerceAtLeast(38).dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onPickAlgo),
            shape = RoundedCornerShape(10.dp),
            color = c.surfaceElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(accentColor)
                    )
                    Text(
                        text = axisLabel,
                        color = c.textSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "$algoName ▾",
                    color = c.textPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 右侧严格对齐的 2 列无边框步进器网格
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    pair.forEach { cell ->
                        when (cell) {
                            is AxisGridCell.Stepper -> UnifiedStepperPill(cell, Modifier.weight(1f))
                            is AxisGridCell.Picker -> UnifiedPickerPill(cell, Modifier.weight(1f))
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedStepperPill(cell: AxisGridCell.Stepper, modifier: Modifier = Modifier) {
    val c = Beichen.colors
    Surface(
        modifier = modifier.fillMaxHeight(),
        shape = RoundedCornerShape(8.dp),
        color = c.surfaceElevated,
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .fillMaxHeight()
                    .clickable(onClick = cell.onMinus),
                contentAlignment = Alignment.Center,
            ) {
                Text("−", color = c.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(onClick = cell.onInfo)
                    .padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = cell.label,
                        color = c.textMuted,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                    Text(
                        text = cell.value,
                        color = c.textPrimary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .fillMaxHeight()
                    .clickable(onClick = cell.onPlus),
                contentAlignment = Alignment.Center,
            ) {
                Text("+", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun UnifiedPickerPill(cell: AxisGridCell.Picker, modifier: Modifier = Modifier) {
    val c = Beichen.colors
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = cell.onClick),
        shape = RoundedCornerShape(8.dp),
        color = c.surfaceElevated,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(cell.label, color = c.textMuted, fontSize = 9.sp)
            Text(
                text = "${cell.value} ▾",
                color = c.accent,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * 主控台全屏 Compose 浮层：
 * - 夜间红光护眼滤镜（不拦截触摸事件，覆盖旧 View 区域）
 * - 现代右侧滑出「工具中心」抽屉
 * - 现代右侧滑出「导星参数设置」抽屉（含内置横屏数字键盘）
 * - 现代确认弹窗与链路状态弹窗
 */
@Composable
fun MainConsoleOverlayHost(
    state: MainOverlayState,
    cb: MainOverlayCallbacks,
) {
    BeichenTheme {
        BackHandler(enabled = state.toolsOpen || state.settingsOpen) {
            state.toolsOpen = false
            state.settingsOpen = false
        }
        Box(modifier = Modifier.fillMaxSize()) {
            // 天文夜间红光滤镜层（纯视觉叠加，不消费触控）
            if (BeichenThemeState.nightRed) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x36A80814))
                )
            }

            // 工具抽屉
            BeichenSideSheet(
                visible = state.toolsOpen,
                title = "工具中心",
                width = 370.dp,
                onDismiss = { state.toolsOpen = false },
            ) {
                MainToolsSheetBody(state, cb)
            }

            // 参数设置抽屉
            BeichenSideSheet(
                visible = state.settingsOpen,
                title = "导星与系统参数",
                width = 450.dp,
                onDismiss = { state.settingsOpen = false },
            ) {
                MainSettingsSheetBody(state, cb)
            }

            // 链路与校准信息窗
            state.linkInfoText?.let { info ->
                Dialog(onDismissRequest = { state.linkInfoText = null }) {
                    val c = Beichen.colors
                    Surface(
                        modifier = Modifier.widthIn(min = 300.dp, max = 440.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = c.surface,
                        border = BorderStroke(1.dp, c.border),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("链路与校准总览", color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = c.surfaceInput,
                                border = BorderStroke(1.dp, c.borderSubtle),
                            ) {
                                Text(
                                    text = info,
                                    color = c.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 17.sp,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                BeichenButton("知道了", variant = BeichenButtonVariant.Primary, onClick = { state.linkInfoText = null })
                            }
                        }
                    }
                }
            }

            // 停止跟踪确认
            if (state.stopTrackConfirm) {
                BeichenConfirmDialog(
                    title = "停止恒星时跟踪 (:Td#)",
                    message = "这会关闭赤道仪电机跟踪，星点将开始漂移。\n如果只是想暂停导星修正，点主控台「停止导星」即可，不必关闭跟踪。",
                    confirmText = "确认停转",
                    danger = true,
                    onConfirm = cb.onStopTrackingConfirmed,
                    onDismiss = { state.stopTrackConfirm = false },
                )
            }

            // 已连接时的切换/断开选择弹窗
            if (state.disconnectDialog) {
                Dialog(onDismissRequest = { state.disconnectDialog = false }) {
                    val c = Beichen.colors
                    Surface(
                        modifier = Modifier.widthIn(min = 280.dp, max = 360.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = c.surface,
                        border = BorderStroke(1.dp, c.border),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("赤道仪已连接", color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text("请选择要执行的操作：", color = c.textSecondary, fontSize = 12.sp)
                            BeichenButton(
                                text = "更换连接方式 / 重新配置",
                                variant = BeichenButtonVariant.Tonal,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    state.disconnectDialog = false
                                    cb.onSwitchConnect()
                                },
                            )
                            BeichenButton(
                                text = "断开当前赤道仪连接",
                                icon = Icons.Rounded.LinkOff,
                                variant = BeichenButtonVariant.Danger,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    state.disconnectDialog = false
                                    cb.onDisconnectMount()
                                },
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                BeichenButton("取消", variant = BeichenButtonVariant.Ghost, onClick = { state.disconnectDialog = false })
                            }
                        }
                    }
                }
            }

            // 演示模式说明弹窗
            if (state.demoInfoDialog) {
                BeichenConfirmDialog(
                    title = "演示模式运行中",
                    message = "当前使用程序合成星场 + 模拟赤道仪，无需连接真实硬件即可直接体验选星、校准、导星与星图流程。\n\n如需连接真实设备，可在此直接关闭演示模式。",
                    confirmText = "关闭演示模式",
                    cancelText = "继续演示",
                    onConfirm = { cb.onToggleDemoQuick(false) },
                    onDismiss = { state.demoInfoDialog = false },
                )
            }
        }
    }
}

@Composable
private fun MainToolsSheetBody(
    state: MainOverlayState,
    cb: MainOverlayCallbacks,
) {
    val ctx = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(title = "设备与相机")
        ToolGridRow(
            ToolItem("相机来源", "USB / Camera2", Icons.Rounded.CameraAlt) { state.toolsOpen = false; cb.onCameraSource() },
            ToolItem("设备配置", "光学档案切换", Icons.Rounded.Devices) { state.toolsOpen = false; cb.onDeviceProfiles() },
        )
        ToolGridRow(
            ToolItem("相机诊断", "实测帧率/尺寸", Icons.Rounded.BugReport) { state.toolsOpen = false; cb.onCameraDiag() },
            ToolItem("指令监视", "原始收发/延迟", Icons.Rounded.Terminal) { state.toolsOpen = false; cb.onCmdMonitor() },
        )

        SectionHeader(title = "导星与校准")
        ToolGridRow(
            ToolItem("星点侦测", "多星质心监视", Icons.Rounded.StarOutline) { state.toolsOpen = false; cb.onStarMonitor() },
            ToolItem("校准数据", "矢量/正交检查", Icons.Rounded.GpsFixed) { state.toolsOpen = false; cb.onCalibData() },
        )
        ToolGridRow(
            ToolItem("导星助手", "漂移与空程测量", Icons.Rounded.AutoGraph) { state.toolsOpen = false; cb.onAssistant() },
            ToolItem("重新校准", "强制重跑校准", Icons.Rounded.Refresh) { state.toolsOpen = false; cb.onRecalibrate() },
        )
        ToolGridRow(
            ToolItem("清除校准", "作废当前校准", Icons.Rounded.DeleteSweep) { state.toolsOpen = false; cb.onClearCalibration() },
            ToolItem("清除星点", "重新锁星", Icons.Rounded.DeleteSweep) { state.toolsOpen = false; cb.onClearStars() },
        )

        SectionHeader(title = "赤道仪与快捷开关")
        ToolGridRow(
            ToolItem("停止跟踪", "发 :Td# 停转", Icons.Rounded.StopCircle, danger = true) {
                state.toolsOpen = false
                state.stopTrackConfirm = true
            },
            ToolItem("恢复恒星时", "发 :TQ# 跟踪", Icons.Rounded.PlayArrow) {
                state.toolsOpen = false
                cb.onResumeSidereal()
            },
        )

        BeichenSwitchRow(
            title = "夜间红光护眼模式",
            subtitle = "全站切换暗红配色与红光滤镜，保护暗适应视力",
            checked = BeichenThemeState.nightRed,
            onCheckedChange = { BeichenThemeState.setNightRed(ctx, it) },
        )
        BeichenSwitchRow(
            title = "离线演示模式",
            subtitle = "合成星场 + 虚拟赤道仪，无需硬件演练全流程",
            checked = state.demoMode,
            onCheckedChange = {
                state.demoMode = it
                cb.onToggleDemoQuick(it)
            },
        )
    }
}

private data class ToolItem(
    val title: String,
    val sub: String,
    val icon: ImageVector,
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
private fun ToolGridRow(a: ToolItem, b: ToolItem) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ToolTile(a, Modifier.weight(1f))
        ToolTile(b, Modifier.weight(1f))
    }
}

@Composable
private fun ToolTile(item: ToolItem, modifier: Modifier = Modifier) {
    val c = Beichen.colors
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = item.onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (item.danger) c.dangerSoft else c.surfaceElevated,
        border = BorderStroke(1.dp, if (item.danger) c.danger.copy(alpha = 0.45f) else c.borderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = if (item.danger) c.danger else c.accent,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = if (item.danger) c.danger else c.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = item.sub,
                    color = c.textMuted,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MainSettingsSheetBody(
    state: MainOverlayState,
    cb: MainOverlayCallbacks,
) {
    val c = Beichen.colors
    val ctx = LocalContext.current
    var tabIdx by remember(state.settingsRevision) { mutableIntStateOf(0) }
    var keypadTitle by remember { mutableStateOf<String?>(null) }
    var keypadInit by remember { mutableStateOf("") }
    var keypadAllowDec by remember { mutableStateOf(true) }
    var keypadOnSave by remember { mutableStateOf<(String) -> Unit>({}) }
    var camPickerOpen by remember { mutableStateOf(false) }

    fun askNumber(title: String, value: String, allowDec: Boolean = true, onSave: (String) -> Unit) {
        keypadTitle = title
        keypadInit = value
        keypadAllowDec = allowDec
        keypadOnSave = onSave
    }

    val algoNames = listOf("不修正", "滞后", "低通", "低通2", "抵抗切换", "预测PEC", "ZFilter")
    val decModeNames = listOf("双向", "仅北", "仅南", "关闭")

    Column(modifier = Modifier.fillMaxSize()) {
        BeichenSegmentedControl(
            items = listOf("光学", "算法", "丢星", "显示"),
            icons = listOf(Icons.Rounded.CameraAlt, Icons.Rounded.Tune, Icons.Rounded.Science, Icons.Rounded.DisplaySettings),
            selectedIndex = tabIdx,
            onSelect = { tabIdx = it },
            height = 34.dp,
        )

        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AnimatedContent(
                targetState = tabIdx,
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                label = "settingsTab",
            ) { tab ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (tab) {
                        0 -> {
                            val f = state.focalMm.toDoubleOrNull() ?: 200.0
                            val p = state.pixelUm.toDoubleOrNull() ?: 3.75
                            val scale = if (f > 1.0 && p > 0.1) 206.2648 * p * state.binning / f else 2.0
                            MetricTile(
                                label = "实时等效像元比例",
                                value = "%.2f ″/px  (%.0fmm · %.2fµm · B%d)".format(scale, f, p, state.binning),
                                valueColor = c.accent,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeypadValueField(
                                    label = "导星镜焦距",
                                    value = state.focalMm,
                                    unit = "mm",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("导星镜焦距（mm）", state.focalMm) { state.focalMm = it } },
                                )
                                KeypadValueField(
                                    label = "相机像元",
                                    value = state.pixelUm,
                                    unit = "µm",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("像元尺寸（µm）", state.pixelUm) { state.pixelUm = it } },
                                )
                            }

                            Text("相机 Binning", color = c.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            BeichenSegmentedControl(
                                items = listOf("Bin 1×1", "Bin 2×2", "Bin 4×4"),
                                selectedIndex = when (state.binning) {
                                    2 -> 1
                                    4 -> 2
                                    else -> 0
                                },
                                onSelect = { state.binning = listOf(1, 2, 4)[it] },
                                height = 32.dp,
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeypadValueField(
                                    label = "单帧间隔",
                                    value = state.exposureSec,
                                    unit = "秒",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("单帧间隔（秒，0.1~30）", state.exposureSec) { state.exposureSec = it } },
                                )
                                KeypadValueField(
                                    label = "脉冲后静置",
                                    value = state.settleMs,
                                    unit = "ms",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("脉冲后静置（ms）", state.settleMs, allowDec = false) { state.settleMs = it } },
                                )
                            }

                            val camText = buildString {
                                if (state.camSelW > 0 && state.camSelH > 0) {
                                    append(CameraModes.label(state.camSelW to state.camSelH))
                                } else {
                                    val autoPick = CameraModes.pickAuto(state.camSupportedSizes)
                                    append("自动 → ${autoPick?.let { "${it.first}×${it.second}" } ?: "≤640×480"}")
                                }
                                if (state.camActualSize.first > 0) {
                                    append("  (实测 ${state.camActualSize.first}×${state.camActualSize.second})")
                                }
                            }
                            SectionHeader(title = "UVC 相机分辨率与速率")
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { camPickerOpen = true },
                                shape = RoundedCornerShape(10.dp),
                                color = c.surfaceInput,
                                border = BorderStroke(1.dp, c.border),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(camText, color = c.textPrimary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                                    Text("选择 ▾", color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { cb.onRefreshGuideRate() },
                                    shape = RoundedCornerShape(10.dp),
                                    color = c.surfaceInput,
                                    border = BorderStroke(1.dp, c.borderSubtle),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Rounded.Speed, null, tint = c.accent, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "${state.rateText} · ${state.rateVerdict}",
                                            color = if (state.rateInRange) c.textPrimary else c.warn,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text("重读", color = c.accent, fontSize = 10.sp)
                                    }
                                }
                                BeichenButton(
                                    text = "速率说明",
                                    variant = BeichenButtonVariant.Ghost,
                                    height = 34.dp,
                                    onClick = cb.onShowRateHelp,
                                )
                            }
                        }

                        1 -> {
                            SectionHeader(title = "PHD2 导星算法（双轴独立）")
                            ChoiceRow("RA 算法", algoNames, state.raAlgo) { state.raAlgo = it }
                            ChoiceRow("DEC 算法", algoNames, state.decAlgo) { state.decAlgo = it }
                            ChoiceRow("DEC 导星方向", decModeNames, state.decGuideMode) { state.decGuideMode = it }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeypadValueField(
                                    label = "Dec 空程补偿",
                                    value = state.decBacklashMs,
                                    unit = "ms",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("Dec 空程补偿（ms）", state.decBacklashMs, allowDec = false) { state.decBacklashMs = it } },
                                )
                                KeypadValueField(
                                    label = "预测PEC 蜗轮周期",
                                    value = state.pecPeriodSec,
                                    unit = "s",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("蜗轮周期（秒）", state.pecPeriodSec) { state.pecPeriodSec = it } },
                                )
                                KeypadValueField(
                                    label = "校准步长 (0=自动)",
                                    value = state.calDurationMs,
                                    unit = "ms",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("校准步长（ms，0=自动）", state.calDurationMs, allowDec = false) { state.calDurationMs = it } },
                                )
                            }

                            BeichenSwitchRow("ResistSwitch 快速换向", state.decFastSwitch, { state.decFastSwitch = it })
                            BeichenSwitchRow("自动复用上次校准数据", state.autoLoadCalib, { state.autoLoadCalib = it }, subtitle = "设备与导星速率不变时跳过重校")
                            BeichenSwitchRow("启用赤纬补偿 (1/cos δ)", state.decComp, { state.decComp = it }, subtitle = "高赤纬自动拉长 RA 脉冲（超 60° 限幅）")
                            BeichenSwitchRow("启用导星脉冲输出", state.guideOutput, { state.guideOutput = it }, subtitle = "关闭后仅计算误差、不发脉冲")
                            BeichenSwitchRow("赤道仪 Goto 时自动停止导星", state.stopOnGoto, { state.stopOnGoto = it })
                            BeichenSwitchRow("中天翻转后反向输出赤纬", state.reverseDecAfterFlip, { state.reverseDecAfterFlip = it })
                        }

                        2 -> {
                            SectionHeader(title = "丢星保护与质量突变检测")
                            BeichenSwitchRow(
                                title = "丢星后一直等待（PHD2 默认策略）",
                                subtitle = "只提示丢星但不主动中止导星循环",
                                checked = state.lostWaitForever,
                                onCheckedChange = { state.lostWaitForever = it },
                            )
                            if (!state.lostWaitForever) {
                                KeypadValueField(
                                    label = "连续丢星多少帧自动停止（3~60）",
                                    value = state.lostStopFrames,
                                    unit = "帧",
                                    onClick = { askNumber("连续丢星停止帧数", state.lostStopFrames, allowDec = false) { state.lostStopFrames = it } },
                                )
                            }
                            BeichenSwitchRow(
                                title = "星点质心质量变化检测",
                                subtitle = "过云/遮挡导致通量突变时暂停修正",
                                checked = state.massDetect,
                                onCheckedChange = { state.massDetect = it },
                            )
                            if (state.massDetect) {
                                KeypadValueField(
                                    label = "质量变化容差（PHD2 默认 50%）",
                                    value = state.massPct,
                                    unit = "%",
                                    onClick = { askNumber("质量变化容差（%）", state.massPct) { state.massPct = it } },
                                )
                            }
                        }

                        else -> {
                            SectionHeader(title = "主题与工作模式")
                            BeichenSwitchRow(
                                title = "天文夜间红光模式",
                                subtitle = "深红低刺激视觉主题，保护暗适应视力",
                                checked = BeichenThemeState.nightRed,
                                onCheckedChange = { BeichenThemeState.setNightRed(ctx, it) },
                            )
                            BeichenSwitchRow(
                                title = "演示模式（合成星场 + 模拟赤道仪）",
                                subtitle = "无需连接硬件即可体验完整校准与导星闭环",
                                checked = state.demoMode,
                                onCheckedChange = { state.demoMode = it },
                            )
                            SectionHeader(title = "主控台模块显示")
                            BeichenSwitchRow("显示连接/导星工具栏", state.showToolbar, { state.showToolbar = it })
                            BeichenSwitchRow("显示误差曲线图", state.showGraph, { state.showGraph = it })
                            BeichenSwitchRow("显示误差散点图", state.showScatter, { state.showScatter = it })
                            BeichenSwitchRow("显示 100×100 星点放大图", state.showStarImage, { state.showStarImage = it })
                            BeichenSwitchRow("相机叠加靶心线", state.showBullseye, { state.showBullseye = it })
                            BeichenSwitchRow(
                                title = "启用 PHD2 兼容服务器模式",
                                subtitle = "监听 TCP 端口 ${GuideServer.PORT}，供外部拍摄软件联动",
                                checked = state.serverMode,
                                onCheckedChange = { state.serverMode = it },
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 底部固定保存栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BeichenButton(
                text = "清除校准",
                variant = BeichenButtonVariant.Outlined,
                onClick = {
                    cb.onClearCalibration()
                    state.settingsOpen = false
                },
            )
            Spacer(Modifier.weight(1f))
            BeichenButton(
                text = "取消",
                variant = BeichenButtonVariant.Ghost,
                onClick = { state.settingsOpen = false },
            )
            BeichenButton(
                text = "保存并应用",
                variant = BeichenButtonVariant.Primary,
                onClick = {
                    cb.onSaveSettings(state)
                    state.settingsOpen = false
                },
            )
        }
    }

    keypadTitle?.let { t ->
        BeichenKeypadDialog(
            title = t,
            initialValue = keypadInit,
            allowSign = false,
            allowDecimal = keypadAllowDec,
            onConfirm = keypadOnSave,
            onDismiss = { keypadTitle = null },
        )
    }

    if (camPickerOpen) {
        Dialog(onDismissRequest = { camPickerOpen = false }) {
            Surface(
                modifier = Modifier.widthIn(min = 280.dp, max = 380.dp),
                shape = RoundedCornerShape(18.dp),
                color = c.surface,
                border = BorderStroke(1.dp, c.border),
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("选择 UVC 相机分辨率", color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    val options = buildList {
                        add((0 to 0) to "自动（优先 ≤640×480 最稳档位）")
                        state.camSupportedSizes.forEach { add(it to CameraModes.label(it)) }
                    }
                    options.forEach { (sz, label) ->
                        val active = state.camSelW == sz.first && state.camSelH == sz.second
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    state.camSelW = sz.first
                                    state.camSelH = sz.second
                                    camPickerOpen = false
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) c.accentSoft else c.surfaceInput,
                            border = BorderStroke(1.dp, if (active) c.borderAccent else c.borderSubtle),
                        ) {
                            Text(
                                text = label,
                                color = if (active) c.accent else c.textPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val c = Beichen.colors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = c.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        val chunked = if (options.size <= 4) listOf(options) else listOf(options.take(4), options.drop(4))
        var offset = 0
        chunked.forEach { rowItems ->
            val start = offset
            val localSel = if (selectedIndex in start until start + rowItems.size) selectedIndex - start else -1
            BeichenSegmentedControl(
                items = rowItems,
                selectedIndex = localSel,
                onSelect = { onSelect(start + it) },
                height = 32.dp,
            )
            offset += rowItems.size
        }
    }
}
