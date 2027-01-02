package com.beichen.guider.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ControlCamera
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.hardware.usb.UsbDevice
import com.beichen.guider.ui.components.ConsoleDialog as Dialog
import com.beichen.guider.camera.CameraModes
import com.beichen.guider.camera.ExtCam
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UsbScan
import com.beichen.guider.camera.astro.ActiveCameraProfile
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.camera.astro.CameraDriverType
import com.beichen.guider.camera.astro.CameraSourceMode
import com.beichen.guider.guide.AlgoParam
import com.beichen.guider.guide.AlgoSpecs
import com.beichen.guider.guide.AssistantReport
import com.beichen.guider.guide.GuideServer
import com.beichen.guider.guide.StarPeak
import com.beichen.guider.guide.StarSaturation
import com.beichen.guider.guide.GuideExposureOptions
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.util.Prefs
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenConfirmDialog
import com.beichen.guider.ui.components.BeichenKeypadDialog
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.BeichenTextField
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.MetricTile
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.HorizonCustomSwatches
import com.beichen.guider.ui.theme.HorizonThemeScheduleMode
import com.beichen.guider.ui.theme.ThemeSlot
import com.beichen.guider.ui.theme.formatHexColor
import com.beichen.guider.ui.theme.formatMinuteOfDay
import com.beichen.guider.ui.theme.parseHexColor
import com.beichen.guider.ui.theme.swatchNameForArgb

/**
 * 主控台 Compose 状态桥：连接 MainActivity 的原生硬件引擎与现代 Compose 抽屉/弹窗层。
 */
class MainOverlayState {
    internal var developer: DeveloperTools? = null
    internal var updates: com.beichen.guider.update.AppUpdates? = null
    internal var observing by mutableStateOf(com.beichen.guider.observing.ObservingOptions())
    internal var intro by mutableStateOf(GuideIntro())
    var assistantOpen by mutableStateOf(false)
    internal val assistant = AssistantUiState()
    var toolsOpen by mutableStateOf(false)
    internal var toolsPath by mutableStateOf(listOf(ToolsPage.TOOLS))
        private set

    /** 主页可以直达反馈。系统返回和页内返回都沿用户实际经过的页面退回。 */
    internal fun openTools(page: ToolsPage = ToolsPage.TOOLS) {
        wallpaperSlideshowPanel = false
        toolsPath = listOf(page)
        toolsOpen = true
    }

    internal fun pushTool(page: ToolsPage) {
        if (toolsOpen && toolsPath.last() != page) {
            wallpaperSlideshowPanel = false
            toolsPath = toolsPath + page
        }
    }

    internal fun backTool() {
        if (savingWallpaper) return
        if (wallpaperSlideshowPanel) {
            wallpaperSlideshowPanel = false
            return
        }
        if (toolsPath.size > 1) toolsPath = toolsPath.dropLast(1) else toolsOpen = false
    }

    internal var wallpaper by mutableStateOf<WallpaperStyle?>(null)
    internal var savingWallpaper by mutableStateOf(false)
    internal var wallpaperSlideshowPanel by mutableStateOf(false)
    var settingsOpen by mutableStateOf(false)
    var cameraSourceOpen by mutableStateOf(false)
    /** 工具中心 → 外观配色 */
    var themeDialogOpen by mutableStateOf(false)
    var trackMenuOpen by mutableStateOf(false)
    var trackingOn by mutableStateOf(true)
    var trackingRate by mutableStateOf(OnStepCmd.TrackingRate.SIDEREAL)
    var mountConnected by mutableStateOf(false)
    var initialSettingsTab by mutableIntStateOf(0)
    var settingsRevision by mutableIntStateOf(0)
    var algoRevision by mutableIntStateOf(0)
    var linkInfoText by mutableStateOf<String?>(null)
    var stopTrackConfirm by mutableStateOf(false)
    var clearCalibConfirm by mutableStateOf(false)
    var disconnectDialog by mutableStateOf(false)
    var demoInfoDialog by mutableStateOf(false)
    var algoPickerForRa by mutableStateOf<Boolean?>(null)
    var decModePickerOpen by mutableStateOf(false)

    internal val blocksHomeGesture get() = assistantOpen || toolsOpen || settingsOpen || cameraSourceOpen ||
        themeDialogOpen || trackMenuOpen || linkInfoText != null || stopTrackConfirm || clearCalibConfirm ||
        disconnectDialog || demoInfoDialog || algoPickerForRa != null || decModePickerOpen ||
        developer?.visible == true || updates?.visible == true || cameraConnectProgress.isNotEmpty()

    /** 系统返回和 Compose 返回都只收起最上面一层，保留其下的工具中心。 */
    internal fun dismissTopOverlay(): Boolean {
        when {
            developer?.visible == true -> developer?.close()
            updates?.visible == true -> updates?.close()
            themeDialogOpen -> themeDialogOpen = false
            algoPickerForRa != null -> algoPickerForRa = null
            decModePickerOpen -> decModePickerOpen = false
            demoInfoDialog -> demoInfoDialog = false
            disconnectDialog -> disconnectDialog = false
            clearCalibConfirm -> clearCalibConfirm = false
            stopTrackConfirm -> stopTrackConfirm = false
            trackMenuOpen -> trackMenuOpen = false
            linkInfoText != null -> linkInfoText = null
            cameraSourceOpen -> cameraSourceOpen = false
            settingsOpen -> settingsOpen = false
            assistantOpen -> assistantOpen = false
            toolsOpen -> backTool()
            else -> return false
        }
        return true
    }

    // 设置页实时快照字段（打开时由 MainActivity 注入）
    var demoMode by mutableStateOf(false)
    var showToolbar by mutableStateOf(true)
    var showGraph by mutableStateOf(true)
    var showScatter by mutableStateOf(true)
    var showStarImage by mutableStateOf(true)
    var showBullseye by mutableStateOf(true)
    var serverMode by mutableStateOf(true)
    var orientationMode by mutableIntStateOf(0)
    var lockOrientWhileGuiding by mutableStateOf(true)

    var focalMm by mutableStateOf("200")
    var pixelUm by mutableStateOf("3.75")
    var binning by mutableIntStateOf(1)
    var exposureSec by mutableStateOf("2.0")
    var autoExposure by mutableStateOf(false)
    var autoMinSec by mutableStateOf("1")
    var autoMaxSec by mutableStateOf("5")
    var autoTargetSnr by mutableStateOf("10")
    var exposureDarkEnabled by mutableStateOf(false)
    internal val exposureOptions get() = GuideExposureOptions.parse(autoMinSec, autoMaxSec, autoTargetSnr)
    internal val invalidExposure: Boolean get() {
        if (!autoExposure || !activeCameraProfile.supportsRealExposure) return false
        val options = exposureOptions ?: return true
        return options.minMs / 1000.0 > activeCameraProfile.maxExpSec ||
            options.maxMs / 1000.0 < activeCameraProfile.minExpSec
    }
    var astroGain by mutableStateOf("150")
    var settleMs by mutableStateOf("700")

    // 设备自适应相机画像 & 相机来源扫描快照
    var cameraSourceMode by mutableIntStateOf(0)
    var activeCameraProfile by mutableStateOf(ActiveCameraProfile.none())
    var cameraScanRevision by mutableIntStateOf(0)
    var scannedUsbDevices by mutableStateOf<List<UsbScan.DevInfo>>(emptyList())
    var scannedSystemCams by mutableStateOf<List<ExtCam.Info>>(emptyList())
    var hasCameraPerm by mutableStateOf(false)
    /** 系统是否已把 OTG 相机注册为外部相机（走 Camera2 通道，免 USB 授权框） */
    var externalCamAvailable by mutableStateOf(false)
    /** 一键连接导星相机的进度文案（空 = 未在连接中） */
    var cameraConnectProgress by mutableStateOf("")

    var lostWaitForever by mutableStateOf(true)
    var lostStopFrames by mutableStateOf("0")
    var autoLoadCalib by mutableStateOf(true)
    var calDurationMs by mutableStateOf("750")
    var decComp by mutableStateOf(true)
    var massDetect by mutableStateOf(true)
    var massPct by mutableStateOf("50")
    var starPeak by mutableStateOf<StarPeak?>(null)
    var saturationLimit by mutableStateOf("0")
    var preferredPeak by mutableStateOf("90")
    var detectFlatTop by mutableStateOf(true)
    internal val starSaturation: StarSaturation?
        get() = StarSaturation.validated(saturationLimit.toIntOrNull(), preferredPeak.toIntOrNull(), detectFlatTop)

    internal fun loadSaturation(value: StarSaturation) {
        saturationLimit = value.limitPercent.toString()
        preferredPeak = value.preferredPercent.toString()
        detectFlatTop = value.detectFlatTop
    }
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
    /** UVC 传输格式：0 自动(MJPEG 优先) / 1 MJPEG / 2 YUYV，对应 Prefs.uvcFormat */
    var camFormat by mutableIntStateOf(UvcFormats.AUTO)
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
    val onLinkSummary: () -> Unit,
    val onAssistant: () -> Unit,
    val onMeasure: (seconds: Int, backlash: Boolean) -> Unit,
    val onFinishSampling: () -> Unit,
    val onAbortAssistant: () -> Unit,
    val onMonitorEnabled: (Boolean) -> Unit,
    val onAssistantEncoders: (Boolean) -> Unit,
    val onApplyAssistant: (AssistantReport, String) -> Unit,
    val onPolarAlign: () -> Unit,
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
    val onGuideIntro: () -> Unit = {},
    val onObservationBoard: () -> Unit = {},
    val onSaveObserving: () -> Unit = {},
    val onIntroAction: (demo: Boolean) -> Unit = {},
    val onChangeOrientationQuick: (Int) -> Unit = {},
    val onToggleTrackingFromMenu: (Boolean) -> Unit = {},
    val onSelectTrackingRate: (OnStepCmd.TrackingRate) -> Unit = {},
    val onLockFromTrackMenu: () -> Unit = {},
    val onChangeCameraSourceMode: (Int) -> Unit = {},
    val onRefreshCameraScan: () -> Unit = {},
    val onConnectAstroDevice: (UsbDevice, AstroVendor) -> Unit = { _, _ -> },
    val onRequestUsbPermission: (UsbDevice) -> Unit = {},
    val onConnectUvcCamera: (UsbDevice) -> Unit = {},
    val onConnectPtpCamera: (UsbDevice) -> Unit = {},
    val onOneTapConnectCamera: () -> Unit = {},
    val onConnectSystemCamera: (String) -> Unit = {},
    val onRequestSystemCameraPermission: () -> Unit = {},
    val onCopyUsbDiagnostics: () -> Unit = {},
    val onDisconnectGuideCamera: () -> Unit = {},
    val onSelectAlgo: (forRa: Boolean, algoIdx: Int) -> Unit = { _, _ -> },
    val onSelectDecMode: (modeIdx: Int) -> Unit = {},
    /** 设置页里切换 UVC 传输格式时回调（刷新该格式下可选分辨率） */
    val onUvcFormatChanged: (Int) -> Unit = {},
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

/**
 * 主控台右侧精简双轴算法摘要条（把 7 组高频不常用的步进器收进算法抽屉，把首屏让给误差曲线与 RMS 主数字）。
 */
@Composable
fun MainAlgoSummaryChip(
    prefs: Prefs,
    revision: Int,
    onOpenAlgo: () -> Unit,
) {
    @Suppress("UNUSED_VARIABLE")
    val rev = revision
    val algoNames = remember { listOf("无", "滞后", "低通", "低通2", "抵抗", "PEC", "ZF") }

    fun axisSummary(axis: String): String {
        val algo = if (axis == "RA") prefs.raAlgo else prefs.decAlgo
        val name = algoNames[algo.coerceIn(0, 6)]
        val specs = AlgoSpecs.of(algo)
        if (specs.isEmpty()) return name
        val p0 = specs[0].format(AlgoSpecs.read(prefs, axis, algo, 0))
        val p1 = if (specs.size > 1) "·${specs[1].format(AlgoSpecs.read(prefs, axis, algo, 1))}" else ""
        return "$name $p0$p1"
    }

    BeichenTheme {
        val c = Beichen.colors
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenAlgo),
            shape = RoundedCornerShape(12.dp),
            color = c.surface.copy(alpha = 0.52f),
            border = BorderStroke(0.8.dp, c.border),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                val stacked = maxWidth < (66 + 265 * scale).dp
                val action = if (maxWidth < (150 * scale).dp) "›" else "调参 ›"
                @Composable
                fun axis(name: String, modifier: Modifier = Modifier) {
                    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            .background(if (name == "RA") c.raColor else c.decColor))
                        Spacer(Modifier.width(4.dp))
                        Text("$name ${axisSummary(name)}", color = c.textSecondary,
                            style = TextStyle(fontSize = 10.5.sp, lineHeight = 14.sp,
                                fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (stacked) 3.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (stacked) {
                        Column(Modifier.weight(1f)) {
                            axis("RA")
                            axis("DEC")
                        }
                    } else {
                        axis("RA", Modifier.weight(1f))
                        axis("DEC", Modifier.weight(1f))
                    }
                    Text(action, color = c.accent, fontSize = 10.5.sp,
                        lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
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
            shape = RoundedCornerShape(14.dp),
            color = c.surfaceInput,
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 轴标题行置顶，让下方的 2 列步进器享有整行宽度，数值完整不截断
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onPickAlgo)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(accentColor)
                )
                Text(
                    text = axisLabel,
                    color = c.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp,
                )
            }
            Text(
                text = "$algoName ▾",
                color = c.accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp),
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
        shape = RoundedCornerShape(12.dp),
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
                        fontSize = 10.sp,
                        maxLines = 1,
                    )
                    Text(
                        text = cell.value,
                        color = c.textPrimary,
                        style = TextStyle(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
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
                Text("+", color = c.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = cell.onClick),
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceElevated,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(cell.label, color = c.textMuted, fontSize = 10.sp)
            Text(
                text = "${cell.value} ▾",
                color = c.textPrimary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * 主控台全屏 Compose 浮层：
 * - 夜间红光护眼滤镜（不拦截触摸事件，覆盖旧 View 区域）
 * - 全屏「工具中心」及其上方的子菜单
 * - 现代右侧滑出「导星参数设置」抽屉（含内置横屏数字键盘）
 * - 现代确认弹窗与链路状态弹窗
 */
@Composable
fun MainConsoleOverlayHost(
    state: MainOverlayState,
    cb: MainOverlayCallbacks,
    prefs: Prefs? = null,
    algoCb: AlgoStripCallbacks? = null,
    home: @Composable () -> Unit = {},
) {
    BeichenTheme {
        BackHandler(
            enabled = state.assistantOpen || state.toolsOpen || state.settingsOpen || state.cameraSourceOpen ||
                state.trackMenuOpen || state.themeDialogOpen || state.algoPickerForRa != null || state.decModePickerOpen
        ) { state.dismissTopOverlay() }
        Box(modifier = Modifier.fillMaxSize()) {
            home()
            // 天文夜间红光滤镜层（纯视觉叠加，不消费触控）
            if (BeichenThemeState.nightRed) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x36A80814))
                )
            }

            MainToolsSheet(state, cb)
            BeichenSideSheet(
                visible = state.assistantOpen,
                title = "导星助手",
                width = 430.dp,
                compactOnShortScreens = true,
                onDismiss = { state.assistantOpen = false },
            ) {
                GuideAssistantBody(state.intro, state.assistant, cb)
            }

            state.updates?.let { AppUpdateSheet(it, state.developer) }
            state.developer?.let { DeveloperSheet(it) }

            // 外观与主题色弹窗（工具中心 → 外观配色）
            if (state.themeDialogOpen) {
                Dialog(onDismissRequest = { state.themeDialogOpen = false }) {
                    val c = Beichen.colors
                    Surface(
                        modifier = Modifier.widthIn(min = 320.dp, max = 460.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = c.surface,
                    ) {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column {
                                    Text(
                                        "外观与主题色",
                                        color = c.textPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        BeichenThemeState.statusDescription(),
                                        color = c.textMuted,
                                        fontSize = 11.sp,
                                    )
                                }
                                IconButton(onClick = { state.themeDialogOpen = false }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "关闭",
                                        tint = c.textSecondary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            HorizonThemeSettingsCard()
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                BeichenButton(
                                    "完成",
                                    variant = BeichenButtonVariant.Primary,
                                    onClick = { state.themeDialogOpen = false },
                                )
                            }
                        }
                    }
                }
            }

            // 参数设置抽屉
            BeichenSideSheet(
                visible = state.settingsOpen,
                title = "导星参数设置",
                width = 460.dp,
                onDismiss = { state.settingsOpen = false },
            ) {
                MainSettingsSheetBody(state, cb, prefs, algoCb)
            }

            // 导星相机来源与手动识别抽屉（支持 ZWO / Player One / ToupTek / UVC / 系统相机）
            BeichenSideSheet(
                visible = state.cameraSourceOpen,
                title = "相机来源与识别",
                onDismiss = { state.cameraSourceOpen = false },
            ) {
                CameraSourceSheetBody(state, cb)
            }

            // 链路与校准信息窗
            state.linkInfoText?.let { info ->
                Dialog(onDismissRequest = { state.linkInfoText = null }) {
                    val c = Beichen.colors
                    Surface(
                        modifier = Modifier.widthIn(min = 300.dp, max = 440.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = c.surface,
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("链路与校准总览", color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Surface(
                                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                                shape = RoundedCornerShape(12.dp),
                                color = c.surfaceInput,
                            ) {
                                Text(
                                    text = info,
                                    color = c.textSecondary,
                                    style = TextStyle(
                                        fontSize = 11.sp,
                                        lineHeight = 17.sp,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                BeichenButton("知道了", variant = BeichenButtonVariant.Primary, onClick = { state.linkInfoText = null })
                            }
                        }
                    }
                }
            }

            // 追踪二级菜单（开关 + 恒星/月球/太阳/King 速率；锁定时由顶栏拦截禁止打开）
            if (state.trackMenuOpen) {
                TrackingMenuDialog(
                    state = state,
                    onToggleTracking = { enable -> cb.onToggleTrackingFromMenu(enable) },
                    onSelectRate = { rate -> cb.onSelectTrackingRate(rate) },
                    onLockNow = {
                        state.trackMenuOpen = false
                        cb.onLockFromTrackMenu()
                    },
                    onDismiss = { state.trackMenuOpen = false },
                )
            }

            // 停止跟踪确认
            if (state.stopTrackConfirm) {
                BeichenConfirmDialog(
                    title = "停止恒星时跟踪 (:Td#)",
                    message = "关闭赤道仪电机跟踪后星点将开始漂移。\n如仅暂停导星修正，点击「停止导星」即可。",
                    confirmText = "确认停转",
                    danger = true,
                    onConfirm = cb.onStopTrackingConfirmed,
                    onDismiss = { state.stopTrackConfirm = false },
                )
            }

            // 清除校准二次确认（防夜间误触）
            if (state.clearCalibConfirm) {
                BeichenConfirmDialog(
                    title = "清除当前校准数据",
                    message = "清除后下次导星需要重新执行赤经/赤纬校准步骤，确定要清除吗？",
                    confirmText = "确认清除",
                    danger = true,
                    onConfirm = {
                        cb.onClearCalibration()
                        state.settingsOpen = false
                    },
                    onDismiss = { state.clearCalibConfirm = false },
                )
            }

            // 已连接时的切换/断开选择弹窗
            if (state.disconnectDialog) {
                Dialog(onDismissRequest = { state.disconnectDialog = false }) {
                    val c = Beichen.colors
                    Surface(
                        modifier = Modifier.widthIn(min = 280.dp, max = 360.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = c.surface,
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

            // RA / DEC 导星算法选择弹窗（全平台 Compose 适配横竖屏，彻底修复竖屏旧弹窗 0 宽空白）
            state.algoPickerForRa?.let { forRa ->
                val currentAlgo = if (forRa) (prefs?.raAlgo ?: state.raAlgo) else (prefs?.decAlgo ?: state.decAlgo)
                AlgoPickerDialog(
                    title = if (forRa) "RA 导星算法" else "DEC 导星算法",
                    selectedIndex = currentAlgo.coerceIn(0, 6),
                    forRa = forRa,
                    onSelect = { idx ->
                        if (forRa) state.raAlgo = idx else state.decAlgo = idx
                        cb.onSelectAlgo(forRa, idx)
                        state.algoPickerForRa = null
                    },
                    onDismiss = { state.algoPickerForRa = null },
                )
            }

            // DEC 导星方向选择弹窗
            if (state.decModePickerOpen) {
                val curMode = (prefs?.decGuideMode ?: state.decGuideMode).coerceIn(0, 3)
                DecModePickerDialog(
                    selectedIndex = curMode,
                    onSelect = { idx ->
                        state.decGuideMode = idx
                        cb.onSelectDecMode(idx)
                        state.decModePickerOpen = false
                    },
                    onDismiss = { state.decModePickerOpen = false },
                )
            }
        }
    }
}

@Composable
private fun MainSettingsSheetBody(
    state: MainOverlayState,
    cb: MainOverlayCallbacks,
    prefs: Prefs?,
    algoCb: AlgoStripCallbacks?,
) {
    val c = Beichen.colors
    val ctx = LocalContext.current
    var tabIdx by remember(state.settingsRevision) { mutableIntStateOf(state.initialSettingsTab) }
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

    val decModeNames = listOf("双向", "仅北", "仅南", "关闭")

    Column(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            BeichenSegmentedControl(
                items = listOf("光学", "算法", "选星", "丢星", "显示"),
                selectedModifier = Modifier.tourTarget(listOf("optics", "algorithm", "stars", "lost", "display")[tabIdx]),
                icons = if (maxWidth.value >= 180 + 125 * scale) listOf(
                    Icons.Rounded.CameraAlt, Icons.Rounded.Tune, Icons.Rounded.StarOutline,
                    Icons.Rounded.Science, Icons.Rounded.DisplaySettings,
                ) else null,
                selectedIndex = tabIdx,
                onSelect = { tabIdx = it },
                height = 36.dp,
                underlined = true,
            )
        }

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
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (tab) {
                        0 -> {
                            val profile = state.activeCameraProfile
                            val f = state.focalMm.toDoubleOrNull() ?: 200.0
                            val p = state.pixelUm.toDoubleOrNull() ?: 3.75
                            val scale = if (f > 1.0 && p > 0.1) 206.2648 * p * state.binning / f else 2.0

                            // 当前设备自适应状态栏：清楚区分原厂天文 SDK / UVC 免驱 / 系统相机，一键切换/手动识别
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        state.settingsOpen = false
                                        cb.onCameraSource()
                                    },
                                shape = RoundedCornerShape(14.dp),
                                color = c.surfaceElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (profile.driverType == CameraDriverType.ASTRO_SDK) c.borderAccent else c.borderSubtle,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = profile.driverType.badgeLabel,
                                                color = if (profile.driverType == CameraDriverType.ASTRO_SDK) c.accent else c.textSecondary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            Text(
                                                text = profile.modelName,
                                                color = c.textPrimary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                        }
                                        Text(
                                            text = profile.sensorSummary,
                                            color = c.textMuted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                        )
                                    }
                                    Text(
                                        text = "切换 / 识别 ›",
                                        color = c.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            // 英雄数字读数卡（大号主数字 + 光学摘要，不用强调色）
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = c.surfaceElevated,
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "%.2f ″/px".format(scale),
                                        color = c.textPrimary,
                                        style = TextStyle(
                                            fontSize = 24.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                    Text(
                                        text = "等效像元比例 · %.0fmm · %.2fµm · Bin%d".format(f, p, state.binning),
                                        color = c.textSecondary,
                                        style = TextStyle(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                                    )
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeypadValueField(
                                    label = "导星镜焦距",
                                    value = state.focalMm,
                                    unit = "mm",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("导星镜焦距（mm）", state.focalMm) { state.focalMm = it } },
                                )
                                KeypadValueField(
                                    label = if (profile.sdkPixelSizeUm != null) "相机像元 (驱动)" else "相机像元",
                                    value = state.pixelUm,
                                    unit = "µm",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("像元尺寸（µm）", state.pixelUm) { state.pixelUm = it } },
                                )
                            }

                            // 若连接了主流天文相机且 SDK 读出的像元与当前填写不一致，提供一键同步按钮
                            val sdkPx = profile.sdkPixelSizeUm
                            if (sdkPx != null && kotlin.math.abs(sdkPx - p) > 0.05) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { state.pixelUm = "%.2f".format(java.util.Locale.US, sdkPx) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = c.accentSoft,
                                ) {
                                    Text(
                                        text = "检测到 ${profile.vendorTag} 真实像元 %.2fµm，点此一键同步".format(sdkPx),
                                        color = c.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            val binChoices = profile.supportedBins.ifEmpty { listOf(1, 2) }
                            Text(
                                text = when {
                                    profile.vendorTag == AstroVendor.QHY.shortTag -> "软件 Binning"
                                    profile.driverType == CameraDriverType.ASTRO_SDK -> "硬件 Binning"
                                    else -> "相机 Binning"
                                },
                                color = c.textMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            BeichenSegmentedControl(
                                items = binChoices.map { "Bin ${it}×${it}" },
                                selectedIndex = binChoices.indexOf(state.binning).let { if (it >= 0) it else 0 },
                                onSelect = { idx -> state.binning = binChoices[idx] },
                                height = 34.dp,
                            )

                            // 按设备类型自适应：主流天文相机显示真实硬件曝光 + 硬件增益；UVC/其它仅保留脉冲静置
                            if (profile.supportsRealExposure && profile.supportsHardwareGain) {
                                SectionHeader(
                                    title = "${profile.vendorTag} 相机硬件参数",
                                    subtitle = "支持真实传感器曝光与增益控制",
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    KeypadValueField(
                                        label = if (state.autoExposure) "起始曝光" else "硬件曝光",
                                        value = state.exposureSec,
                                        unit = "s",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            askNumber(
                                                "硬件曝光（秒，%.2f~%.0f）".format(profile.minExpSec, profile.maxExpSec),
                                                state.exposureSec,
                                            ) { state.exposureSec = it }
                                        },
                                    )
                                    KeypadValueField(
                                        label = "硬件增益",
                                        value = state.astroGain,
                                        unit = "",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            askNumber(
                                                "硬件增益 Gain（${profile.minGain}~${profile.maxGain}）",
                                                state.astroGain,
                                                allowDec = false,
                                            ) { state.astroGain = it }
                                        },
                                    )
                                    KeypadValueField(
                                        label = "脉冲静置",
                                        value = state.settleMs,
                                        unit = "ms",
                                        modifier = Modifier.weight(1f),
                                        onClick = { askNumber("脉冲后静置（ms）", state.settleMs, allowDec = false) { state.settleMs = it } },
                                    )
                                }
                            } else {
                                KeypadValueField(
                                    label = "脉冲静置",
                                    value = state.settleMs,
                                    unit = "ms",
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { askNumber("脉冲后静置（ms）", state.settleMs, allowDec = false) { state.settleMs = it } },
                                )
                            }

                            if (profile.supportsRealExposure) {
                                BeichenSwitchRow(
                                    title = "导星自动曝光",
                                    subtitle = if (state.exposureDarkEnabled) "仅在范围内已拍暗场的曝光档之间切换。没有匹配档时保持当前曝光。"
                                        else "锁定主星后按信噪比调节。丢星或抖动时暂停。",
                                    checked = state.autoExposure,
                                    onCheckedChange = { state.autoExposure = it },
                                )
                                if (state.autoExposure) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        KeypadValueField("最短曝光", state.autoMinSec, unit = "s", modifier = Modifier.weight(1f),
                                            onClick = { askNumber("最短曝光（0.01–30 秒）", state.autoMinSec) { state.autoMinSec = it } })
                                        KeypadValueField("最长曝光", state.autoMaxSec, unit = "s", modifier = Modifier.weight(1f),
                                            onClick = { askNumber("最长曝光（0.01–30 秒）", state.autoMaxSec) { state.autoMaxSec = it } })
                                        KeypadValueField("目标 SNR", state.autoTargetSnr, unit = "", modifier = Modifier.weight(1f),
                                            onClick = { askNumber("目标信噪比（建议高于检星门槛）", state.autoTargetSnr) { state.autoTargetSnr = it } })
                                    }
                                }
                            }

                            // 仅在使用 UVC 免驱相机时才展示 UVC 专属画面设置（避免接入 ZWO/玩家一号/图谱时误导）
                            if (profile.supportsUvcResolution) {
                                val camText = buildString {
                                    if (state.camSelW > 0 && state.camSelH > 0) {
                                        append(CameraModes.label(state.camSelW to state.camSelH))
                                    } else {
                                        val autoPick = CameraModes.pickAuto(state.camSupportedSizes)
                                        append("自动 → ${autoPick?.let { "${it.first}×${it.second}" } ?: "≤640×480"}")
                                    }
                                    if (state.camActualSize.first > 0) {
                                        append("  (${state.camActualSize.first}×${state.camActualSize.second})")
                                    }
                                }
                                SectionHeader(title = "UVC 相机画面（仅 UVC 免驱模式）")
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { camPickerOpen = true },
                                    shape = RoundedCornerShape(12.dp),
                                    color = c.surfaceInput,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = camText,
                                            color = c.textPrimary,
                                            style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text("分辨率 ▾", color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { camPickerOpen = true },
                                    shape = RoundedCornerShape(12.dp),
                                    color = c.surfaceInput,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "传输格式  ${UvcFormats.modeLabel(state.camFormat)}",
                                            color = c.textPrimary,
                                            style = TextStyle(fontSize = 11.sp),
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text("选择 ▾", color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }

                            SectionHeader(title = "赤道仪脉冲导星速率")

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { cb.onRefreshGuideRate() },
                                    shape = RoundedCornerShape(12.dp),
                                    color = c.surfaceInput,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Rounded.Speed, null, tint = c.textSecondary, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "${state.rateText} · ${state.rateVerdict}",
                                            color = if (state.rateInRange) c.textPrimary else c.warn,
                                            style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text("重读", color = c.accent, fontSize = 10.sp)
                                    }
                                }
                                BeichenButton(
                                    text = "说明",
                                    variant = BeichenButtonVariant.Ghost,
                                    height = 34.dp,
                                    onClick = cb.onShowRateHelp,
                                )
                            }
                        }

                        1 -> {
                            if (prefs != null && algoCb != null) {
                                SectionHeader(title = "实时步进微调")
                                MainAlgoControlCard(
                                    prefs = prefs,
                                    revision = state.algoRevision,
                                    cb = algoCb,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeypadValueField(
                                    label = "Dec 空程",
                                    value = state.decBacklashMs,
                                    unit = "ms",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("Dec 空程补偿（ms）", state.decBacklashMs, allowDec = false) { state.decBacklashMs = it } },
                                )
                                KeypadValueField(
                                    label = "蜗轮周期",
                                    value = state.pecPeriodSec,
                                    unit = "s",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("蜗轮周期（秒）", state.pecPeriodSec) { state.pecPeriodSec = it } },
                                )
                                KeypadValueField(
                                    label = "校准步长",
                                    value = state.calDurationMs,
                                    unit = "ms",
                                    modifier = Modifier.weight(1f),
                                    onClick = { askNumber("校准步长（ms，0=自动）", state.calDurationMs, allowDec = false) { state.calDurationMs = it } },
                                )
                            }

                            BeichenSwitchRow("ResistSwitch 快速换向", state.decFastSwitch, { state.decFastSwitch = it })
                            BeichenSwitchRow("自动复用上次校准", state.autoLoadCalib, { state.autoLoadCalib = it })
                            BeichenSwitchRow("赤纬补偿 (1/cos δ)", state.decComp, { state.decComp = it })
                            BeichenSwitchRow("启用脉冲输出", state.guideOutput, { state.guideOutput = it })
                            BeichenSwitchRow("GOTO、停泊或停止跟踪时停导星", state.stopOnGoto, { state.stopOnGoto = it })
                            BeichenSwitchRow("中天翻转后反向赤纬", state.reverseDecAfterFlip, { state.reverseDecAfterFlip = it })

                            // 破坏性操作收进算法页底部并带二次确认，避免与保存并排误触
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(c.borderSubtle)
                            )
                            BeichenButton(
                                text = "清除当前校准数据",
                                icon = Icons.Rounded.DeleteSweep,
                                variant = BeichenButtonVariant.DangerGhost,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { state.clearCalibConfirm = true },
                            )
                        }

                        2 -> {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(state.starPeak?.detail ?: "主星峰值 —", modifier = Modifier.weight(1f),
                                    color = c.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                BeichenButton("恢复默认", { state.loadSaturation(StarSaturation()) },
                                    variant = BeichenButtonVariant.Ghost, height = 34.dp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val auto = state.saturationLimit.toIntOrNull() == 0
                                KeypadValueField(
                                    label = "饱和阈值",
                                    value = if (auto) "自动" else state.saturationLimit,
                                    unit = if (auto) "约 98%" else "%",
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        askNumber("饱和阈值（2–100%，0 自动）", if (auto) "" else state.saturationLimit, false) {
                                            state.saturationLimit = it
                                        }
                                    },
                                )
                                KeypadValueField(
                                    label = "自动选星亮度上限",
                                    value = state.preferredPeak, unit = "%",
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        askNumber("优先亮度上限（1–99%）", state.preferredPeak, false) { state.preferredPeak = it }
                                    },
                                )
                            }
                            Text("优先选上限以下的星。需要选更亮的星时，仍排除饱和星。",
                                color = c.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
                            BeichenSwitchRow(
                                title = "星点顶部削平检测",
                                subtitle = "星核最亮的三个像素几乎相等时，也判为饱和。关闭后仍检查亮度阈值。",
                                checked = state.detectFlatTop,
                                onCheckedChange = { state.detectFlatTop = it },
                            )
                        }

                        3 -> {
                            SectionHeader(title = "丢星保护与质量突变")
                            BeichenSwitchRow(
                                title = "丢星后持续等待",
                                subtitle = "仅提示丢星，不主动中止导星循环",
                                checked = state.lostWaitForever,
                                onCheckedChange = { state.lostWaitForever = it },
                            )
                            if (!state.lostWaitForever) {
                                KeypadValueField(
                                    label = "连续丢星停止阈值",
                                    value = state.lostStopFrames,
                                    unit = "帧",
                                    onClick = { askNumber("连续丢星停止帧数 (3~60)", state.lostStopFrames, allowDec = false) { state.lostStopFrames = it } },
                                )
                            }
                            BeichenSwitchRow(
                                title = "星点通量突变检测",
                                subtitle = "过云或遮挡时暂停修正脉冲",
                                checked = state.massDetect,
                                onCheckedChange = { state.massDetect = it },
                            )
                            if (state.massDetect) {
                                KeypadValueField(
                                    label = "通量变化容差",
                                    value = state.massPct,
                                    unit = "%",
                                    onClick = { askNumber("质量变化容差（%）", state.massPct) { state.massPct = it } },
                                )
                            }
                        }

                        else -> {
                            BeichenSwitchRow(
                                title = "导星中锁定当前方向",
                                subtitle = "防止手机平放托盘时误翻转",
                                checked = state.lockOrientWhileGuiding,
                                onCheckedChange = { state.lockOrientWhileGuiding = it },
                            )
                            BeichenSwitchRow(
                                title = "天文夜间红光模式",
                                checked = BeichenThemeState.nightRed,
                                onCheckedChange = { BeichenThemeState.setNightRed(ctx, it) },
                            )
                            SectionHeader(title = "主控台模块")
                            BeichenSwitchRow("误差曲线图", state.showGraph, { state.showGraph = it })
                            BeichenSwitchRow("误差散点图", state.showScatter, { state.showScatter = it })
                            BeichenSwitchRow("星点放大图", state.showStarImage, { state.showStarImage = it })
                            BeichenSwitchRow("相机靶心线", state.showBullseye, { state.showBullseye = it })
                            BeichenSwitchRow(
                                title = "PHD2 兼容服务器",
                                subtitle = "TCP 端口 ${GuideServer.PORT}",
                                checked = state.serverMode,
                                onCheckedChange = { state.serverMode = it },
                            )
                        }
                    }
                }
            }

            // 选星页的开关靠近底部，保持说明与开关的对比度。
            if (tabIdx != 2) Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(24.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, c.surface)
                        )
                    )
            )
        }

        Spacer(Modifier.height(8.dp))

        if (state.invalidExposure) {
            Text("光学 · 曝光范围需在 0.01–30 秒内、从短到长且与相机范围重叠，目标 SNR 为 1–500",
                color = c.danger, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.clickable { tabIdx = 0 }.padding(bottom = 6.dp))
        }
        if (state.starSaturation == null) {
            val error = if (state.saturationLimit.toIntOrNull() !in 2..100 && state.saturationLimit.toIntOrNull() != 0)
                "饱和阈值应为 2–100%，输入 0 恢复自动"
            else "亮度上限应为 1–99%，且低于饱和阈值"
            Text("选星 · $error", color = c.danger, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.clickable { tabIdx = 2 }.padding(bottom = 6.dp))
        }
        // 底部固定保存栏（仅保留取消与保存，消除破坏性按钮误触）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            BeichenButton(
                text = "取消",
                variant = BeichenButtonVariant.Ghost,
                onClick = { state.settingsOpen = false },
            )
            BeichenButton(
                text = "保存并应用",
                variant = BeichenButtonVariant.Primary,
                enabled = state.starSaturation != null && !state.invalidExposure,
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
                shape = RoundedCornerShape(20.dp),
                color = c.surface,
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("UVC 相机画面", color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("传输格式", color = c.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    listOf(UvcFormats.AUTO, UvcFormats.MJPEG, UvcFormats.YUYV).forEach { m ->
                        val active = state.camFormat == m
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    if (state.camFormat != m) {
                                        state.camFormat = m
                                        cb.onUvcFormatChanged(m)
                                    }
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) c.surfaceHighest else c.surfaceElevated,
                        ) {
                            Text(
                                text = UvcFormats.modeLabel(m),
                                color = if (active) c.accent else c.textPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("分辨率（${UvcFormats.modeShort(state.camFormat)} 下相机支持）", color = c.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    val options = buildList {
                        add((0 to 0) to "自动（≤640×480 挑一档）")
                        state.camSupportedSizes.forEach { add(it to CameraModes.label(it)) }
                    }
                    options.forEach { (sz, label) ->
                        val active = state.camSelW == sz.first && state.camSelH == sz.second
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    state.camSelW = sz.first
                                    state.camSelH = sz.second
                                    camPickerOpen = false
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) c.surfaceHighest else c.surfaceElevated,
                        ) {
                            Text(
                                text = label,
                                color = if (active) c.accent else c.textPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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

/**
 * 追踪二级菜单：
 * - 顶部状态条（电机跟踪开关已移到工具菜单，此处只保留状态显示）
 * - 2×2 跟踪速率卡片（恒星 :TQ# / 月球 :TL# / 太阳 :TS# / King :TK#）
 * - 底部快捷「锁定防误触」按钮（锁后关闭本菜单并锁定顶栏追踪胶囊与方向键）
 */
@Composable
private fun TrackingMenuDialog(
    state: MainOverlayState,
    onToggleTracking: (Boolean) -> Unit,
    onSelectRate: (OnStepCmd.TrackingRate) -> Unit,
    onLockNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        val c = Beichen.colors
        val trackingOn = state.trackingOn
        val currentRate = state.trackingRate
        Surface(
            modifier = Modifier.widthIn(min = 296.dp, max = 388.dp),
            shape = RoundedCornerShape(22.dp),
            color = c.surface,
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 标题与状态徽标
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "赤道仪追踪",
                            color = c.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = if (state.mountConnected) {
                                if (trackingOn) "跟踪运行中 · ${currentRate.label}" else "电机跟踪已停止"
                            } else {
                                "未连接赤道仪（连接后下发）"
                            },
                            color = if (trackingOn && state.mountConnected) c.accent else c.textMuted,
                            fontSize = 11.sp,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (state.mountConnected && trackingOn) c.accentSoft else c.surfaceInput,
                    ) {
                        Text(
                            text = when {
                                !state.mountConnected -> "○ 未连接"
                                trackingOn -> "● ${currentRate.shortLabel}"
                                else -> "○ 待命"
                            },
                            color = if (state.mountConnected && trackingOn) c.accent else c.textMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                // 启动 / 停止追踪 两个主操作按钮（无论按哪个都会给出 Toast 反馈）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BeichenButton(
                        text = "启动追踪",
                        icon = Icons.Rounded.PlayArrow,
                        variant = BeichenButtonVariant.Primary,
                        height = 40.dp,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                        onClick = { onToggleTracking(true) },
                    )
                    BeichenButton(
                        text = "停止追踪",
                        icon = Icons.Rounded.StopCircle,
                        variant = BeichenButtonVariant.Danger,
                        height = 40.dp,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                        onClick = { onToggleTracking(false) },
                    )
                }

                // 四种 OnStep 追踪速率 2×2 网格
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "跟踪速率",
                        color = c.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val rates = listOf(
                        Triple(OnStepCmd.TrackingRate.SIDEREAL, Icons.Rounded.AutoAwesome, c.accent),
                        Triple(OnStepCmd.TrackingRate.LUNAR, Icons.Rounded.NightlightRound, c.raColor),
                        Triple(OnStepCmd.TrackingRate.SOLAR, Icons.Rounded.WbSunny, c.warn),
                        Triple(OnStepCmd.TrackingRate.KING, Icons.Rounded.WbTwilight, c.ok),
                    )
                    rates.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { (rate, icon, tint) ->
                                val selected = currentRate == rate
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { onSelectRate(rate) },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) c.accentSoft else c.surfaceInput,
                                    border = if (selected) BorderStroke(1.2.dp, c.accent) else null,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = null,
                                                tint = if (selected) c.accent else tint,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = rate.label,
                                                color = if (selected) c.textPrimary else c.textSecondary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                            )
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.CheckCircle,
                                                    contentDescription = null,
                                                    tint = c.accent,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = rate.desc,
                                            color = c.textMuted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 底部操作：锁定防误触 + 关闭
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BeichenButton(
                        text = "锁定防误触",
                        icon = Icons.Rounded.Lock,
                        variant = BeichenButtonVariant.Tonal,
                        height = 38.dp,
                        fontSize = 11.5.sp,
                        modifier = Modifier.weight(1f),
                        onClick = onLockNow,
                    )
                    BeichenButton(
                        text = "关闭",
                        variant = BeichenButtonVariant.Ghost,
                        height = 38.dp,
                        fontSize = 11.5.sp,
                        onClick = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PtpCameraRow(model: String, deviceId: Int, authorized: Boolean, onConnect: () -> Unit) {
    val c = Beichen.colors
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surfaceElevated).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(model, color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            val permission = if (authorized) "已授权" else "待授权"
            Text("USB PTP · $permission · #$deviceId", color = c.textSecondary, fontSize = 10.5.sp)
        }
        BeichenButton(
            text = "连接主相机",
            variant = BeichenButtonVariant.Tonal,
            height = 34.dp,
            fontSize = 11.sp,
            onClick = onConnect,
        )
    }
}

/**
 * 现代 Compose 导星相机来源与手动识别抽屉：
 * - 支持自动识别（ZWO / Player One / ToupTek / UVC / Camera2）与手动切换策略；
 * - 支持对未收录 VID/PID 的贴牌或新款 USB 相机一键「手动指定厂商驱动」强制打开；
 * - 延迟请求系统相机权限：仅在用户主动选择「系统/手机相机」时才向系统申请 CAMERA 权限。
 */
@Composable
private fun CameraSourceSheetBody(
    state: MainOverlayState,
    cb: MainOverlayCallbacks,
) {
    val c = Beichen.colors
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE")
    val rev = state.cameraScanRevision
    val profile = state.activeCameraProfile
    val mode = CameraSourceMode.fromId(state.cameraSourceMode)
    var manualExpandId by remember { mutableStateOf<Int?>(null) }
    var advancedExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1) 当前激活相机状态卡
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = c.surfaceElevated,
                border = BorderStroke(
                    1.dp,
                    if (profile.isConnected) c.borderAccent else c.borderSubtle,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${profile.driverType.badgeLabel} · ${profile.modelName}",
                            color = c.textPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            text = profile.sensorSummary,
                            color = c.textSecondary,
                            fontSize = 10.5.sp,
                            maxLines = 2,
                        )
                    }
                    if (profile.isConnected && profile.driverType != CameraDriverType.DEMO) {
                        BeichenButton(
                            text = "断开",
                            variant = BeichenButtonVariant.DangerGhost,
                            height = 30.dp,
                            fontSize = 11.sp,
                            onClick = { cb.onDisconnectGuideCamera() },
                        )
                    }
                }
            }

            // 已有遥控驱动的机身直接进入主相机，避免误选 UVC 或天文相机驱动。
            state.scannedUsbDevices.forEach { info ->
                val model = info.ptpName ?: return@forEach
                PtpCameraRow(model, info.device.deviceId, UsbScan.hasPermission(ctx, info.device)) {
                    cb.onConnectPtpCamera(info.device)
                }
            }

            // 1.5) 一键连接主操作：普通用户只需要这一个按钮
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = c.accentSoft,
                border = BorderStroke(1.dp, c.borderAccent),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            tint = c.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (state.cameraConnectProgress.isNotEmpty()) state.cameraConnectProgress else "一键连接导星相机",
                                color = c.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "自动扫描 → 授权 → 打开 → 等待出画面，点一次即可",
                                color = c.textSecondary,
                                fontSize = 10.5.sp,
                            )
                        }
                    }
                    BeichenButton(
                        text = if (profile.isConnected) "重新连接相机" else "一键连接相机",
                        icon = Icons.Rounded.PlayArrow,
                        variant = BeichenButtonVariant.Primary,
                        modifier = Modifier.fillMaxWidth(),
                        height = 40.dp,
                        onClick = { cb.onOneTapConnectCamera() },
                    )
                }
            }

            // 高级选项折叠开关
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { advancedExpanded = !advancedExpanded },
                shape = RoundedCornerShape(12.dp),
                color = c.surfaceElevated,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = c.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "高级：手动识别 / 识别策略 / 系统相机",
                        color = c.textSecondary,
                        fontSize = 11.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (advancedExpanded) "收起 ▴" else "展开 ▾",
                        color = c.accent,
                        fontSize = 11.sp,
                    )
                }
            }

            if (advancedExpanded) {
            // 2) 自动识别 / 手动指定通道策略
            SectionHeader(title = "识别策略", subtitle = mode.desc)
            BeichenSegmentedControl(
                items = CameraSourceMode.entries.map { it.shortLabel },
                selectedIndex = mode.id,
                onSelect = { idx ->
                    state.cameraSourceMode = idx
                    cb.onChangeCameraSourceMode(idx)
                },
                height = 34.dp,
            )

            // 3) USB 设备列表（主流天文相机 + UVC + 手动指定厂商驱动）
            val usbList = state.scannedUsbDevices.filter { it.ptpName == null }
            SectionHeader(
                title = "USB 相机（${state.scannedUsbDevices.size}）",
                subtitle = "支持 ZWO / 玩家一号 / 图谱 / QHY5-II、5L-II 及 UVC",
            )
            if (state.scannedUsbDevices.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = c.surfaceInput,
                ) {
                    Text(
                        text = "未扫描到 USB 设备。\n插上相机后点下方「重新扫描」；若无反应请检查 OTG 线缆或使用带供电 HUB。",
                        color = c.textMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else if (usbList.isEmpty()) {
                Text("单反或微单请在上方连接主相机。", color = c.textSecondary, fontSize = 11.sp)
            } else {
                usbList.forEach { info ->
                    val authorized = UsbScan.hasPermission(ctx, info.device)
                    val av = info.astroVendor
                    val isUvc = info.uvcCamera
                    val title = listOfNotNull(info.manufacturer, info.product)
                        .joinToString(" ")
                        .ifBlank { av?.displayName ?: "USB 设备" }
                    val tagText = when {
                        av == AstroVendor.QHY -> "QHY5-II / 5L-II · USB 直连（实验性）"
                        av != null -> "${av.displayName} · 原厂 SDK"
                        isUvc -> "USB 免驱 UVC 相机"
                        else -> "未分类 USB 设备（可手动指定驱动）"
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (av != null) c.borderAccent else c.borderSubtle,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(11.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = title,
                                    color = c.textPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                )
                                Text(
                                    text = if (authorized) "已授权" else "未授权",
                                    color = if (authorized) c.ok else c.warn,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Text(
                                text = "$tagText · VID 0x%04X PID 0x%04X".format(info.vid, info.pid),
                                color = c.textSecondary,
                                style = TextStyle(fontSize = 10.5.sp, fontFeatureSettings = "tnum"),
                            )
                            if (isUvc) {
                                Text(
                                    text = "可用于导星，或在主相机页拍照、录像",
                                    color = c.textSecondary,
                                    fontSize = 10.sp,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (!authorized && av == null && !isUvc) {
                                    BeichenButton(
                                        text = "授权",
                                        variant = BeichenButtonVariant.Tonal,
                                        height = 32.dp,
                                        fontSize = 11.sp,
                                        onClick = {
                                            state.cameraSourceOpen = false
                                            cb.onRequestUsbPermission(info.device)
                                        },
                                    )
                                }
                                if (av != null) {
                                    BeichenButton(
                                        text = "选择用途 · ${av.shortTag}",
                                        variant = BeichenButtonVariant.Primary,
                                        height = 32.dp,
                                        fontSize = 11.sp,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            state.cameraSourceOpen = false
                                            cb.onConnectAstroDevice(info.device, av)
                                        },
                                    )
                                } else if (isUvc) {
                                    BeichenButton(
                                        text = "选择用途 · UVC",
                                        variant = BeichenButtonVariant.Primary,
                                        height = 32.dp,
                                        fontSize = 11.sp,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            state.cameraSourceOpen = false
                                            cb.onConnectUvcCamera(info.device)
                                        },
                                    )
                                }
                                val expanded = manualExpandId == info.device.deviceId
                                BeichenButton(
                                    text = if (expanded) "收起" else "手动识别 ▾",
                                    variant = BeichenButtonVariant.Ghost,
                                    height = 32.dp,
                                    fontSize = 10.5.sp,
                                    onClick = {
                                        manualExpandId = if (expanded) null else info.device.deviceId
                                    },
                                )
                            }
                            if (manualExpandId == info.device.deviceId) {
                                Text(
                                    text = "若该设备为贴牌/新款天文相机，可手动指定对应厂商驱动尝试打开：",
                                    color = c.textMuted,
                                    fontSize = 10.sp,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    AstroVendor.entries.filter { it != AstroVendor.QHY }.forEach { v ->
                                        BeichenButton(
                                            text = v.shortTag,
                                            variant = BeichenButtonVariant.Tonal,
                                            height = 30.dp,
                                            fontSize = 10.5.sp,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                state.cameraSourceOpen = false
                                                cb.onConnectAstroDevice(info.device, v)
                                            },
                                        )
                                    }
                                    BeichenButton(
                                        text = "UVC",
                                        variant = BeichenButtonVariant.Outlined,
                                        height = 30.dp,
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            state.cameraSourceOpen = false
                                            cb.onConnectUvcCamera(info.device)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4) 系统 / 手机相机（Camera2）——仅在需要时按需申请系统相机权限
            SectionHeader(title = "系统 / 手机相机（Camera2）", subtitle = "无需 USB 授权，按需申请相机权限")
            if (!state.hasCameraPerm) {
                BeichenButton(
                    text = "申请相机权限并扫描系统相机",
                    icon = Icons.Rounded.CameraAlt,
                    variant = BeichenButtonVariant.Outlined,
                    modifier = Modifier.fillMaxWidth(),
                    height = 36.dp,
                    fontSize = 11.5.sp,
                    onClick = {
                        state.cameraSourceOpen = false
                        cb.onRequestSystemCameraPermission()
                    },
                )
            } else if (state.scannedSystemCams.isEmpty()) {
                Text("未发现可用的系统相机", color = c.textMuted, fontSize = 11.sp)
            } else {
                state.scannedSystemCams.forEach { camInfo ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceInput,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${camInfo.facingText}相机 (ID ${camInfo.id})",
                                    color = c.textPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "最大分辨率 ${camInfo.maxText}",
                                    color = c.textMuted,
                                    fontSize = 10.sp,
                                )
                            }
                            BeichenButton(
                                text = "打开",
                                variant = BeichenButtonVariant.Tonal,
                                height = 30.dp,
                                fontSize = 11.sp,
                                onClick = {
                                    state.cameraSourceOpen = false
                                    cb.onConnectSystemCamera(camInfo.id)
                                },
                            )
                        }
                    }
                }
            }
            } // end if (advancedExpanded)
        }

        // 底部固定操作栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BeichenButton(
                text = "重新扫描",
                icon = Icons.Rounded.Refresh,
                variant = BeichenButtonVariant.Primary,
                modifier = Modifier.weight(1f),
                height = 38.dp,
                onClick = { cb.onRefreshCameraScan() },
            )
            BeichenButton(
                text = "复制诊断",
                icon = Icons.Rounded.BugReport,
                variant = BeichenButtonVariant.Outlined,
                height = 38.dp,
                onClick = { cb.onCopyUsbDiagnostics() },
            )
        }
    }
}

/**
 * 完整外观主题设置卡：
 * 1) 默认跟随壁纸，也可选择锁定配色、日出日落或三时段
 * 2) 中部时段槽位选择器：点击任意时段（含「⇄ 互换」快捷操作）即可独立定制该时段的主题色
 * 3) 底部 10 色天文色板 + 自定义 #RRGGBB 输入，实时作用于当前选中的时段
 */
@Composable
private fun HorizonThemeSettingsCard() {
    val c = Beichen.colors
    val ctx = LocalContext.current
    val curMode = BeichenThemeState.scheduleMode
    val activeSlot = BeichenThemeState.activeSlot()
    val solar = BeichenThemeState.solarWindow

    var editingSlot by remember(curMode) { mutableStateOf(activeSlot) }

    val editingColorArgb = BeichenThemeState.colorForSlot(editingSlot)
    var hexInput by remember(editingSlot, editingColorArgb) {
        mutableStateOf(formatHexColor(editingColorArgb))
    }
    val parsedHex = remember(hexInput) { parseHexColor(hexInput) }

    val sunriseStr = formatMinuteOfDay(solar.sunriseMin)
    val sunsetStr = formatMinuteOfDay(solar.sunsetMin)
    val sunsetStartStr = formatMinuteOfDay(solar.sunsetStartMin)
    val sunsetEndStr = formatMinuteOfDay(solar.sunsetEndMin)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = c.surfaceElevated,
        border = BorderStroke(0.8.dp, c.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val wallpaper = HorizonThemeScheduleMode.WALLPAPER
            val following = curMode == wallpaper
            val shape = RoundedCornerShape(10.dp)
            Row(
                modifier = Modifier.fillMaxWidth().clip(shape)
                    .background(if (following) c.accentSoft else c.surfaceInput)
                    .border(1.dp, if (following) c.borderAccent else c.borderSubtle, shape)
                    .clickable { BeichenThemeState.setScheduleMode(ctx, wallpaper) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val swatch = if (c.isRedMode) c.accent else Color(BeichenThemeState.wallpaperAccentArgb)
                Box(Modifier.size(22.dp).background(swatch, CircleShape))
                Column(Modifier.weight(1f)) {
                    Text(wallpaper.label, color = if (following) c.accent else c.textPrimary,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(wallpaper.subtitle, color = c.textSecondary, fontSize = 11.sp)
                }
                if (following) Icon(Icons.Rounded.Check, "已选中", tint = c.accent, modifier = Modifier.size(18.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val modes = listOf(
                    Triple(HorizonThemeScheduleMode.LOCKED, Icons.Rounded.Lock, "锁定配色"),
                    Triple(HorizonThemeScheduleMode.DAY_NIGHT, Icons.Rounded.WbTwilight, "日出日落"),
                    Triple(HorizonThemeScheduleMode.THREE_PERIOD, Icons.Rounded.Schedule, "三时段"),
                )
                modes.forEach { (mode, icon, label) ->
                    val selected = curMode == mode
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { BeichenThemeState.setScheduleMode(ctx, mode) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) c.accentSoft else c.surfaceInput,
                        border = BorderStroke(
                            width = if (selected) 1.dp else 0.8.dp,
                            color = if (selected) c.borderAccent else c.borderSubtle,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (selected) c.accent else c.textMuted,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = label,
                                color = if (selected) c.accent else c.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // 模式说明与太阳时刻来源提示
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when (curMode) {
                        HorizonThemeScheduleMode.WALLPAPER -> "在工具中心的「壁纸」中更换图片"
                        HorizonThemeScheduleMode.LOCKED -> "固定单一主题色，不随时间切换"
                        HorizonThemeScheduleMode.DAY_NIGHT -> {
                            val src = if (solar.fromLocation) "当地太阳时刻" else "标准日出日落"
                            "$src · 日出 $sunriseStr / 日落 $sunsetStr"
                        }
                        HorizonThemeScheduleMode.THREE_PERIOD -> {
                            val src = if (solar.fromLocation) "当地太阳时刻" else "标准三时段"
                            "$src · 白天 / 日落 / 夜晚"
                        }
                    },
                    color = c.textMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (curMode == HorizonThemeScheduleMode.DAY_NIGHT) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(c.surfaceInput)
                            .clickable { BeichenThemeState.swapTwoPeriodColors(ctx) }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = "互换昼夜配色",
                            tint = c.accent,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "互换",
                            color = c.accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // 2. 时段槽位卡片（点击某时段即选中该时段进行自由配色）
            when (curMode) {
                HorizonThemeScheduleMode.WALLPAPER -> return@Column
                HorizonThemeScheduleMode.LOCKED -> {
                    ThemePeriodSlotCard(
                        title = "锁定主题色",
                        timeRange = "全天固定",
                        icon = Icons.Rounded.Lock,
                        colorArgb = BeichenThemeState.lockedAccentArgb,
                        isEditing = true,
                        isLiveNow = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { editingSlot = ThemeSlot.LOCKED_SINGLE },
                    )
                }
                HorizonThemeScheduleMode.DAY_NIGHT -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemePeriodSlotCard(
                            title = "白天",
                            timeRange = "$sunriseStr–$sunsetStr",
                            icon = Icons.Rounded.WbSunny,
                            colorArgb = BeichenThemeState.twoDayAccentArgb,
                            isEditing = editingSlot == ThemeSlot.TWO_DAY,
                            isLiveNow = activeSlot == ThemeSlot.TWO_DAY,
                            modifier = Modifier.weight(1f),
                            onClick = { editingSlot = ThemeSlot.TWO_DAY },
                        )
                        ThemePeriodSlotCard(
                            title = "夜晚",
                            timeRange = "$sunsetStr–$sunriseStr",
                            icon = Icons.Rounded.NightlightRound,
                            colorArgb = BeichenThemeState.twoNightAccentArgb,
                            isEditing = editingSlot == ThemeSlot.TWO_NIGHT,
                            isLiveNow = activeSlot == ThemeSlot.TWO_NIGHT,
                            modifier = Modifier.weight(1f),
                            onClick = { editingSlot = ThemeSlot.TWO_NIGHT },
                        )
                    }
                }
                HorizonThemeScheduleMode.THREE_PERIOD -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemePeriodSlotCard(
                            title = "白天",
                            timeRange = "$sunriseStr–$sunsetStartStr",
                            icon = Icons.Rounded.WbSunny,
                            colorArgb = BeichenThemeState.threeDayAccentArgb,
                            isEditing = editingSlot == ThemeSlot.THREE_DAY,
                            isLiveNow = activeSlot == ThemeSlot.THREE_DAY,
                            modifier = Modifier.weight(1f),
                            onClick = { editingSlot = ThemeSlot.THREE_DAY },
                        )
                        ThemePeriodSlotCard(
                            title = "日落",
                            timeRange = "$sunsetStartStr–$sunsetEndStr",
                            icon = Icons.Rounded.WbTwilight,
                            colorArgb = BeichenThemeState.threeSunsetAccentArgb,
                            isEditing = editingSlot == ThemeSlot.THREE_SUNSET,
                            isLiveNow = activeSlot == ThemeSlot.THREE_SUNSET,
                            modifier = Modifier.weight(1f),
                            onClick = { editingSlot = ThemeSlot.THREE_SUNSET },
                        )
                        ThemePeriodSlotCard(
                            title = "夜晚",
                            timeRange = "$sunsetEndStr–$sunriseStr",
                            icon = Icons.Rounded.NightlightRound,
                            colorArgb = BeichenThemeState.threeNightAccentArgb,
                            isEditing = editingSlot == ThemeSlot.THREE_NIGHT,
                            isLiveNow = activeSlot == ThemeSlot.THREE_NIGHT,
                            modifier = Modifier.weight(1f),
                            onClick = { editingSlot = ThemeSlot.THREE_NIGHT },
                        )
                    }
                }
            }

            // 3. 通用 10 色天文色板 + #RRGGBB 输入（作用于当前选中的时段槽位）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "为「${editingSlot.label}」选择主题色",
                        color = c.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "恢复默认",
                        color = c.textMuted,
                        fontSize = 10.5.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { BeichenThemeState.resetModeDefaults(ctx, curMode) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
                HorizonCustomSwatches.chunked(5).forEach { rowSwatches ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowSwatches.forEach { swatch ->
                            val isSelected =
                                (editingColorArgb and 0x00FFFFFF) == (swatch.argb and 0x00FFFFFF)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) c.surfaceHighest else c.surfaceInput)
                                    .clickable {
                                        hexInput = formatHexColor(swatch.argb)
                                        BeichenThemeState.setSlotColor(ctx, editingSlot, swatch.argb)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Color(swatch.argb)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = swatch.name,
                                            tint = Color(0xFF121315),
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(parsedHex ?: editingColorArgb))
                    )
                    BeichenTextField(
                        value = hexInput,
                        onValueChange = { raw ->
                            val cleaned = raw.uppercase()
                                .filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }
                                .take(7)
                            hexInput = cleaned
                        },
                        placeholder = "#FF814B",
                        monospace = true,
                        modifier = Modifier.weight(1f),
                    )
                    BeichenButton(
                        text = "应用",
                        variant = BeichenButtonVariant.Primary,
                        enabled = parsedHex != null,
                        height = 38.dp,
                        onClick = {
                            parsedHex?.let {
                                BeichenThemeState.setSlotColor(ctx, editingSlot, it)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ThemePeriodSlotCard(
    title: String,
    timeRange: String,
    icon: ImageVector,
    colorArgb: Int,
    isEditing: Boolean,
    isLiveNow: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = Beichen.colors
    val slotColor = Color(colorArgb)
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(11.dp),
        color = if (isEditing) c.surfaceHighest else c.surfaceInput,
        border = BorderStroke(
            width = if (isEditing) 1.2.dp else 0.8.dp,
            color = if (isEditing) slotColor.copy(alpha = 0.85f) else c.borderSubtle,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = slotColor,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = title,
                        color = c.textPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                if (isLiveNow) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(slotColor.copy(alpha = 0.18f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "当前",
                            color = slotColor,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(slotColor)
                )
                Text(
                    text = swatchNameForArgb(colorArgb),
                    color = if (isEditing) c.textPrimary else c.textSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = timeRange,
                color = c.textMuted,
                style = TextStyle(fontSize = 9.sp, fontFeatureSettings = "tnum"),
                maxLines = 1,
            )
        }
    }
}

/**
 * RA / DEC 导星算法选择弹窗：竖屏单列清爽直排、横屏自动双列紧凑展示，随当前主题实时着色。
 */
@Composable
private fun AlgoPickerDialog(
    title: String,
    selectedIndex: Int,
    forRa: Boolean,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Beichen.colors
    // 预测 PEC 只给 RA 用：DEC 弹窗里直接不提供这一项（PHD2 / 靛空台同样只允许 RA 选 PPEC）
    val options = remember(forRa) {
        listOf(
            0 to ("不修正" to "仅监测误差，不输出该轴脉冲"),
            1 to ("滞后" to "经典 Hysteresis，平滑抗视宁抖动（RA 推荐）"),
            2 to ("低通" to "一阶低通滤波，抑制高频误差"),
            3 to ("低通2" to "二阶低通滤波，响应更平滑"),
            4 to ("抵抗切换" to "抑制反复换向，抗赤纬空程（DEC 推荐）"),
            5 to ("预测PEC（仅 RA 可用）" to "实时学习蜗轮周期误差并提前预测修正"),
            6 to ("ZFilter" to "等效曝光低通滤波，适合长曝光导星"),
        ).filter { forRa || it.first != 5 }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 290.dp, max = 420.dp),
            shape = RoundedCornerShape(18.dp),
            color = c.surface,
            border = BorderStroke(0.8.dp, c.border),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    color = c.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                options.forEach { (idx, label) ->
                    val (name, desc) = label
                    val active = idx == selectedIndex
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(idx) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) c.accentSoft else c.surfaceElevated,
                        border = BorderStroke(
                            width = if (active) 1.dp else 0.8.dp,
                            color = if (active) c.borderAccent else c.borderSubtle,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    color = if (active) c.accent else c.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = desc,
                                    color = c.textMuted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (active) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = c.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    BeichenButton("取消", variant = BeichenButtonVariant.Ghost, onClick = onDismiss)
                }
            }
        }
    }
}

/**
 * DEC 导星方向选择弹窗（自动双向 / 仅北 / 仅南 / 关闭）。
 */
@Composable
private fun DecModePickerDialog(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Beichen.colors
    val options = remember {
        listOf(
            "自动（双向修正）" to "南北双方向均可输出赤纬修正",
            "仅北" to "只向北输出修正，避免空程来回换向",
            "仅南" to "只向南输出修正，避免空程来回换向",
            "关闭" to "不输出赤纬导星脉冲",
        )
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 280.dp, max = 380.dp),
            shape = RoundedCornerShape(18.dp),
            color = c.surface,
            border = BorderStroke(0.8.dp, c.border),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "DEC 导星方向",
                    color = c.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                options.forEachIndexed { idx, (name, desc) ->
                    val active = idx == selectedIndex
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(idx) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) c.accentSoft else c.surfaceElevated,
                        border = BorderStroke(
                            width = if (active) 1.dp else 0.8.dp,
                            color = if (active) c.borderAccent else c.borderSubtle,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    color = if (active) c.accent else c.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = desc,
                                    color = c.textMuted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (active) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = c.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    BeichenButton("取消", variant = BeichenButtonVariant.Ghost, onClick = onDismiss)
                }
            }
        }
    }
}
