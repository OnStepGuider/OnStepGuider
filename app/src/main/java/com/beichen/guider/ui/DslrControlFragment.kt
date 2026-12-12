package com.beichen.guider.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.link.PtpCameraLink
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenCard
import com.beichen.guider.ui.components.BeichenConfirmDialog
import com.beichen.guider.ui.components.BeichenKeypadDialog
import com.beichen.guider.ui.components.BeichenLandscapeTabBar
import com.beichen.guider.ui.components.BeichenPortraitDock
import com.beichen.guider.ui.components.BeichenScreenCanvas
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.ui.components.BeichenTabPage
import com.beichen.guider.ui.components.BeichenTopBar
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.components.StatusPill
import com.beichen.guider.ui.components.isTwoPaneLayout
import com.beichen.guider.ui.components.switchBeichenTab
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

/**
 * 单反相机控制工作台 Fragment（USB OTG + PTP，目标机型：尼康 D610）。
 *
 * 嵌入 MainActivity 共享舞台后，切页时 PtpCameraLink 连接、定时/连拍任务和 USB 授权广播全程保活不断开。
 */
class DslrControlFragment : Fragment(), BeichenTabPage {

    companion object {
        private const val ARG_EMBEDDED = "embedded"
        private const val MIN_BURST_GAP_SEC = 2

        fun newInstance(embedded: Boolean = true): DslrControlFragment =
            DslrControlFragment().apply {
                arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
            }
    }

    private data class KeypadReq(
        val title: String,
        val initial: String,
        val allowDecimal: Boolean = true,
        val extraSymbol: String? = null,
        val onSave: (String) -> Unit,
    )

    private val embedded: Boolean
        get() = arguments?.getBoolean(ARG_EMBEDDED, true) ?: true

    private lateinit var appCtx: Context
    private lateinit var ptp: PtpCameraLink
    private var pendingDevice: UsbDevice? = null
    private var pendingAttachedBeforeCreate: UsbDevice? = null

    // ---- 协程句柄（切页保活，仅 onDestroy 清理） ----
    private var liveJob: Job? = null
    private var timerJob: Job? = null
    private var burstJob: Job? = null
    private var lastPhotoBytes: ByteArray? = null
    private var lastPhotoPath: String? = null

    // ---- Compose 可观察 UI 状态 ----
    private var connected by mutableStateOf(false)
    private var connecting by mutableStateOf(false)
    private var statusText by mutableStateOf("未连接")
    private var deviceInfoText by mutableStateOf("尚未读取设备信息")
    private var rightTabIdx by mutableIntStateOf(0)

    private var shutterReadout by mutableStateOf("—")
    private var apertureReadout by mutableStateOf("—")
    private var isoReadout by mutableStateOf("—")
    private var batteryReadout by mutableStateOf("—")

    private var shutterMinSec by mutableStateOf(1.0 / 8000.0)
    private var shutterMaxSec by mutableStateOf(30.0)
    private var shutterCapSource by mutableStateOf("默认值")
    private var shutterCapText by mutableStateOf("最小快门：连接后读取")
    private var isoSupported by mutableStateOf<List<Int>>(emptyList())

    private var shutterInput by mutableStateOf("1")
    private var isoInput by mutableStateOf("800")
    private var saveToPhone by mutableStateOf(false)
    private var delayClockInput by mutableStateOf("")
    private var burstEnabled by mutableStateOf(false)
    private var burstGapInput by mutableStateOf("2")

    private var liveRunning by mutableStateOf(false)
    private var timerRunning by mutableStateOf(false)
    private var timerButtonLabel by mutableStateOf("开始定时")
    private var timerHintText by mutableStateOf("输入 24 小时制时刻（如 22:30），到点自动触发拍摄；已过则顺延到明天。")
    private var burstRunning by mutableStateOf(false)

    private var previewBitmap by mutableStateOf<Bitmap?>(null)
    private var previewHint by mutableStateOf("未开启预览")
    private val logs = mutableStateListOf<String>()

    // 弹窗状态
    private var keypadReq by mutableStateOf<KeypadReq?>(null)
    private var deviceChooser by mutableStateOf<List<UsbDevice>?>(null)
    private var shutterWarnSec by mutableStateOf<Double?>(null)
    private var isoWarnVal by mutableStateOf<Int?>(null)
    private var photoDialogOpen by mutableStateOf(false)
    private var photoDialogBitmap by mutableStateOf<Bitmap?>(null)
    private var photoDialogState by mutableStateOf("")
    private var diagDialogText by mutableStateOf<String?>(null)

    private val permAction = "com.beichen.guider.PTP_USB_PERMISSION"
    private var receiverRegistered = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != permAction) return
            val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted && dev != null) {
                log("USB 授权成功，正在连接…")
                doConnect(dev)
            } else {
                log("USB 授权被拒绝")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appCtx = requireContext().applicationContext
        BeichenThemeState.init(appCtx)

        ptp = PtpCameraLink(appCtx)
        runCatching {
            ContextCompat.registerReceiver(
                appCtx,
                usbReceiver,
                IntentFilter(permAction),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }

        pendingAttachedBeforeCreate?.let { dev ->
            pendingAttachedBeforeCreate = null
            onUsbDeviceAttached(dev)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            BeichenTheme {
                DslrScreen()
            }
        }
    }

    /** 收到系统 USB_DEVICE_ATTACHED 或兼容 Intent 传入的 PTP 单反设备 */
    fun onUsbDeviceAttached(dev: UsbDevice) {
        if (!::ptp.isInitialized) {
            pendingAttachedBeforeCreate = dev
            return
        }
        log("系统已将 USB 设备交给北辰：VID %04X PID %04X".format(dev.vendorId, dev.productId))
        requestOrConnect(dev)
    }

    override fun onTabVisibilityChanged(visible: Boolean) {
        // 单反走独立 USB PTP 链路，不轮询 OnStep；切页时保持 PtpCameraLink、定时与连拍不断开。
    }

    override fun handleBackPress(): Boolean {
        when {
            keypadReq != null -> { keypadReq = null; return true }
            deviceChooser != null -> { deviceChooser = null; return true }
            shutterWarnSec != null -> { shutterWarnSec = null; return true }
            isoWarnVal != null -> { isoWarnVal = null; return true }
            photoDialogOpen -> { photoDialogOpen = false; return true }
            diagDialogText != null -> { diagDialogText = null; return true }
        }
        return false
    }

    override fun onDestroy() {
        timerJob?.cancel()
        burstJob?.cancel()
        liveJob?.cancel()
        if (receiverRegistered && ::appCtx.isInitialized) {
            runCatching { appCtx.unregisterReceiver(usbReceiver) }
            receiverRegistered = false
        }
        if (::ptp.isInitialized) {
            Thread {
                runCatching { ptp.endLiveView() }
                runCatching { ptp.disconnect() }
            }.start()
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ Compose 主工作台

    @Composable
    private fun DslrScreen() {
        val c = Beichen.colors
        if (!embedded) {
            BackHandler(
                enabled = keypadReq == null && deviceChooser == null && shutterWarnSec == null &&
                    isoWarnVal == null && !photoDialogOpen && diagDialogText == null
            ) {
                activity?.switchBeichenTab(BeichenTab.DSLR, BeichenTab.GUIDER)
            }
        }

        val pageContent: @Composable () -> Unit = {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val twoPane = isTwoPaneLayout(maxWidth, maxHeight)
                val compactTab = maxWidth < 760.dp
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (embedded) {
                        DslrEmbeddedHeader()
                    } else {
                        val isNarrow = LocalConfiguration.current.screenWidthDp < 600
                        BeichenTopBar(
                            title = "单反",
                            statusText = statusText,
                            statusColor = when {
                                connected -> c.ok
                                connecting -> c.warn
                                else -> c.textMuted
                            },
                            statusPulsing = liveRunning || burstRunning || connecting,
                            tabBar = {
                                BeichenLandscapeTabBar(
                                    active = BeichenTab.DSLR,
                                    compact = compactTab,
                                    onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.DSLR, tab) },
                                )
                            },
                            actions = {
                                if (isNarrow || compactTab) {
                                    IconChipButton(
                                        icon = if (connected) Icons.Rounded.LinkOff else Icons.Rounded.Link,
                                        contentDescription = if (connected) "断开相机" else "连接相机",
                                        active = connected,
                                        onClick = { onConnectClick() },
                                    )
                                } else {
                                    BeichenButton(
                                        text = if (connected) "断开相机" else if (connecting) "连接中…" else "连接相机",
                                        icon = if (connected) Icons.Rounded.LinkOff else Icons.Rounded.Link,
                                        variant = BeichenButtonVariant.Tonal,
                                        loading = connecting,
                                        height = 34.dp,
                                        onClick = { onConnectClick() },
                                    )
                                }
                            },
                        )
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        if (!twoPane) {
                            DslrPortraitBody(availHeight = maxHeight)
                        } else {
                            DslrLandscapeBody()
                        }
                    }

                    if (!embedded && !twoPane) {
                        BeichenPortraitDock(
                            active = BeichenTab.DSLR,
                            onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.DSLR, tab) },
                            onMore = { activity?.switchBeichenTab(BeichenTab.DSLR, BeichenTab.GUIDER, openTools = true) },
                        )
                    }
                }
            }
        }

        if (embedded) {
            val cfg = LocalConfiguration.current
            val isPortrait = cfg.screenHeightDp >= cfg.screenWidthDp
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(c.bgCanvas),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = if (isPortrait) 580.dp else 1040.dp),
                ) {
                    pageContent()
                }
            }
        } else {
            BeichenScreenCanvas {
                pageContent()
            }
        }

        // ---- 各类 Compose 现代弹窗 ----

        keypadReq?.let { req ->
            BeichenKeypadDialog(
                title = req.title,
                initialValue = req.initial,
                allowSign = false,
                allowDecimal = req.allowDecimal,
                extraSymbol = req.extraSymbol,
                onConfirm = req.onSave,
                onDismiss = { keypadReq = null },
            )
        }

        deviceChooser?.let { devs ->
            SimpleChoiceDialog(
                title = "选择 USB 单反相机",
                items = devs.mapIndexed { i, d -> "${i + 1}. VID %04X · PID %04X".format(d.vendorId, d.productId) },
                onPick = { idx ->
                    deviceChooser = null
                    requestOrConnect(devs[idx])
                },
                onDismiss = { deviceChooser = null },
            )
        }

        shutterWarnSec?.let { sec ->
            ShutterWarningDialog(
                sec = sec,
                minSec = shutterMinSec,
                source = shutterCapSource,
                onForceWrite = {
                    shutterWarnSec = null
                    writeShutter(sec)
                },
                onWriteMin = {
                    shutterWarnSec = null
                    shutterInput = shutterMinSec.toString()
                    writeShutter(shutterMinSec)
                },
                onDismiss = { shutterWarnSec = null },
            )
        }

        isoWarnVal?.let { iso ->
            BeichenConfirmDialog(
                title = "ISO 不在支持列表",
                message = "相机支持：${isoSupported.joinToString(" / ")}。\n输入的 ISO $iso 可能被机身拒绝，是否仍要尝试写入？",
                confirmText = "仍要写入",
                onConfirm = { writeIso(iso) },
                onDismiss = { isoWarnVal = null },
            )
        }

        if (photoDialogOpen) {
            PhotoViewerDialog()
        }

        diagDialogText?.let { txt ->
            DiagnosticDialog(txt) { diagDialogText = null }
        }
    }

    @Composable
    private fun DslrEmbeddedHeader() {
        val c = Beichen.colors
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "单反控制",
                color = c.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            StatusPill(
                text = statusText,
                dotColor = when {
                    connected -> c.ok
                    connecting -> c.warn
                    else -> c.textMuted
                },
                pulsing = liveRunning || burstRunning || connecting,
            )
            Spacer(Modifier.weight(1f))
            BeichenButton(
                text = if (connected) "断开相机" else if (connecting) "连接中…" else "连接相机",
                icon = if (connected) Icons.Rounded.LinkOff else Icons.Rounded.Link,
                variant = BeichenButtonVariant.Tonal,
                loading = connecting,
                height = 32.dp,
                onClick = { onConnectClick() },
            )
        }
    }

    @Composable
    private fun DslrLandscapeBody() {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BeichenCard(
                modifier = Modifier
                    .weight(1.18f)
                    .fillMaxHeight(),
                padding = PaddingValues(10.dp),
            ) {
                DslrViewfinderCanvas(Modifier.fillMaxWidth().weight(1f))
                Spacer(Modifier.height(8.dp))
                DslrToolsRow(vertical = false)
            }

            BeichenCard(
                modifier = Modifier
                    .weight(0.85f)
                    .fillMaxHeight(),
                padding = PaddingValues(12.dp),
            ) {
                DslrControlTabsSection(Modifier.fillMaxWidth().weight(1f))
                Spacer(Modifier.height(8.dp))
                DslrShutterDock(shutterSize = 56.dp)
            }
        }
    }

    @Composable
    private fun DslrPortraitBody(availHeight: androidx.compose.ui.unit.Dp = 700.dp) {
        val compactH = availHeight < 620.dp
        val vfMaxH = (availHeight * 0.34f).coerceIn(136.dp, 240.dp)
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (compactH) 8.dp else 10.dp),
        ) {
            BeichenCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(if (compactH) 8.dp else 10.dp),
            ) {
                DslrViewfinderCanvas(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 132.dp, max = vfMaxH)
                        .aspectRatio(1.5f, matchHeightConstraintsFirst = true)
                )
                Spacer(Modifier.height(if (compactH) 6.dp else 8.dp))
                DslrToolsRow(vertical = !compactH)
            }

            BeichenCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                padding = PaddingValues(if (compactH) 10.dp else 12.dp),
            ) {
                DslrControlTabsSection(Modifier.fillMaxWidth().weight(1f))
            }

            DslrShutterDock(shutterSize = if (compactH) 54.dp else 64.dp)
        }
    }

    @Composable
    private fun DslrViewfinderCanvas(modifier: Modifier) {
        val c = Beichen.colors
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(16.dp))
                .background(c.surfaceInput)
                .clickable { if (connected) showLastPhoto() },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = previewBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "单反画面",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        tint = c.textMuted,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = previewHint,
                        color = c.textMuted,
                        fontSize = 11.sp,
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 8.dp, end = 8.dp),
                shape = RoundedCornerShape(999.dp),
                color = c.surfaceGlass,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (liveRunning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(c.danger)
                            )
                            Text("LIVE", color = c.danger, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    HudReadout("快门", shutterReadout)
                    HudReadout("光圈", apertureReadout)
                    HudReadout("ISO", isoReadout)
                    HudReadout("电量", batteryReadout)
                }
            }

            if (bmp != null) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(8.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = c.surfaceGlass,
                ) {
                    Text(
                        text = previewHint,
                        color = c.textSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun DslrToolsRow(vertical: Boolean) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DslrToolBtn(
                label = if (liveRunning) "停预览" else "预览",
                icon = if (liveRunning) Icons.Rounded.VideocamOff else Icons.Rounded.Videocam,
                active = liveRunning,
                vertical = vertical,
                modifier = Modifier.weight(1f),
                onClick = { guard { toggleLive() } },
            )
            DslrToolBtn("照片", Icons.Rounded.PhotoLibrary, Modifier.weight(1f), vertical = vertical) { guard { showLastPhoto() } }
            DslrToolBtn("对焦", Icons.Rounded.CenterFocusWeak, Modifier.weight(1f), vertical = vertical) { guard { runOp("自动对焦", "对焦指令已发送") { ptp.autoFocus() } } }
            DslrToolBtn("刷新", Icons.Rounded.Refresh, Modifier.weight(1f), vertical = vertical) { guard { refreshAll() } }
            DslrToolBtn("诊断", Icons.Rounded.BugReport, Modifier.weight(1f), vertical = vertical) { showDiag() }
        }
    }

    @Composable
    private fun DslrControlTabsSection(modifier: Modifier) {
        val c = Beichen.colors
        Column(modifier = modifier) {
            BeichenSegmentedControl(
                items = listOf("曝光", "定时", "设备"),
                icons = listOf(Icons.Rounded.Tune, Icons.Rounded.Schedule, Icons.Rounded.Camera),
                selectedIndex = rightTabIdx,
                onSelect = { rightTabIdx = it },
                height = 36.dp,
            )
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                AnimatedContent(
                    targetState = rightTabIdx,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
                    label = "dslrTab",
                ) { idx ->
                    when (idx) {
                        0 -> ExposureTab()
                        1 -> ScheduleTab()
                        else -> InfoAndLogTab()
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(18.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, c.surface)))
                )
            }
        }
    }

    @Composable
    private fun DslrShutterDock(shutterSize: androidx.compose.ui.unit.Dp) {
        val c = Beichen.colors
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = c.surface,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            burstRunning -> "连拍运行中"
                            burstEnabled -> "连续间隔模式"
                            else -> "单张快门"
                        },
                        color = c.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${shutterInput}s · ISO $isoInput · ${if (saveToPhone) "下载手机" else "SD 卡"}",
                        color = c.textMuted,
                        style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    modifier = Modifier
                        .size(shutterSize)
                        .clip(CircleShape)
                        .clickable { guard { onCaptureClick() } },
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(
                        2.dp,
                        if (burstRunning) c.danger else c.textPrimary.copy(alpha = 0.72f),
                    ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp)
                            .clip(CircleShape)
                            .background(if (burstRunning) c.danger else c.accentFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (burstRunning) Icons.Rounded.Stop else Icons.Rounded.Camera,
                            contentDescription = if (burstRunning) "停止连拍" else "触发快门",
                            tint = if (burstRunning) Color.White else c.onAccent,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun HudReadout(label: String, value: String) {
        val c = Beichen.colors
        val empty = value == "—"
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, color = c.textMuted, fontSize = 9.5.sp)
            Text(
                text = value,
                color = if (empty) c.textDisabled else c.textPrimary,
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
            )
        }
    }

    @Composable
    private fun DslrToolBtn(
        label: String,
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        modifier: Modifier = Modifier,
        active: Boolean = false,
        vertical: Boolean = false,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        Surface(
            modifier = modifier
                .height(if (vertical) 50.dp else 36.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(12.dp),
            color = if (active) c.surfaceHighest else c.surfaceElevated,
        ) {
            if (vertical) {
                Column(
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 4.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = if (active) c.accent else c.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = label,
                        color = if (active) c.accent else c.textPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = if (active) c.accent else c.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = label,
                        color = if (active) c.accent else c.textPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    @Composable
    private fun ExposureTab() {
        val c = Beichen.colors
        val shutterPresets = listOf("0.004" to "1/250", "0.0167" to "1/60", "1" to "1s", "5" to "5s", "15" to "15s", "30" to "30s")
        val isoPresets = if (isoSupported.isNotEmpty()) isoSupported.take(10) else listOf(100, 200, 400, 800, 1600, 3200, 6400)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("快门", color = c.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = "${shutterInput}s",
                        color = c.textPrimary,
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    )
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(end = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        shutterPresets.forEach { (secStr, label) ->
                            QuickChip(label = label, selected = shutterInput == secStr) {
                                shutterInput = secStr
                                if (connected) applyShutter()
                            }
                        }
                        QuickChip(label = "自定义…", selected = shutterPresets.none { it.first == shutterInput }) {
                            keypadReq = KeypadReq("快门时间（秒）", shutterInput) { v ->
                                shutterInput = v
                                if (connected) applyShutter()
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(24.dp)
                            .height(32.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, c.surface)))
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("ISO", color = c.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = isoInput,
                        color = c.textPrimary,
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    )
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(end = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        isoPresets.forEach { iso ->
                            QuickChip(label = "$iso", selected = isoInput == iso.toString()) {
                                isoInput = iso.toString()
                                if (connected) applyIso()
                            }
                        }
                        QuickChip(label = "自定义…", selected = isoPresets.none { it.toString() == isoInput }) {
                            keypadReq = KeypadReq("ISO 感光度", isoInput, allowDecimal = false) { v ->
                                isoInput = v
                                if (connected) applyIso()
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(24.dp)
                            .height(32.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, c.surface)))
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("存储位置", color = c.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                BeichenSegmentedControl(
                    items = listOf("相机 SD 卡", "下载到手机"),
                    selectedIndex = if (saveToPhone) 1 else 0,
                    onSelect = { saveToPhone = it == 1 },
                    height = 34.dp,
                )
            }
        }
    }

    @Composable
    private fun ScheduleTab() {
        val c = Beichen.colors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(title = "定时触发拍摄", subtitle = "24 小时制目标时刻")
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KeypadValueField(
                    label = "触发时刻 (HH:mm)",
                    value = delayClockInput.ifEmpty { "22:00" },
                    modifier = Modifier.weight(1f),
                    onClick = {
                        keypadReq = KeypadReq("定时时刻 (HH:mm)", delayClockInput, allowDecimal = false, extraSymbol = ":") {
                            delayClockInput = it
                        }
                    },
                )
                BeichenButton(
                    text = timerButtonLabel,
                    variant = if (timerRunning) BeichenButtonVariant.Danger else BeichenButtonVariant.Outlined,
                    height = 36.dp,
                    onClick = { guard { toggleTimer() } },
                )
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = c.surfaceInput,
                border = BorderStroke(1.dp, c.borderSubtle),
            ) {
                Text(
                    text = timerHintText,
                    color = c.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }

            SectionHeader(title = "连续间隔拍摄", subtitle = "最小间隔 2 秒，避免相机写入堵塞")
            BeichenSwitchRow(
                title = "启用连续拍摄模式",
                subtitle = "开启后点击下方「开始连续拍摄」或定时到点时按间隔持续拍摄",
                checked = burstEnabled,
                onCheckedChange = { burstEnabled = it },
            )
            KeypadValueField(
                label = "连拍间隔（秒，≥ 2）",
                value = burstGapInput,
                unit = "s",
                onClick = { keypadReq = KeypadReq("连拍间隔（秒）", burstGapInput) { burstGapInput = it } },
            )
        }
    }

    @Composable
    private fun InfoAndLogTab() {
        val c = Beichen.colors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(title = "相机设备信息")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = c.surfaceInput,
                border = BorderStroke(1.dp, c.borderSubtle),
            ) {
                Text(
                    text = deviceInfoText,
                    color = c.textSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }

            SectionHeader(title = "PTP 操作日志", subtitle = "最近 ${logs.size} 条记录")
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = c.surfaceInput,
                border = BorderStroke(1.dp, c.borderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (logs.isEmpty()) {
                        Text("暂无日志", color = c.textMuted, fontSize = 10.sp)
                    } else {
                        logs.takeLast(30).reversed().forEach { line ->
                            Text(
                                text = line,
                                color = c.textSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun QuickChip(label: String, selected: Boolean, onClick: () -> Unit) {
        val c = Beichen.colors
        Surface(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(12.dp),
            color = if (selected) c.surfaceHighest else c.surfaceElevated,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (selected) c.accent else c.textSecondary,
                    style = TextStyle(
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }

    @Composable
    private fun SimpleChoiceDialog(
        title: String,
        items: List<String>,
        onPick: (Int) -> Unit,
        onDismiss: () -> Unit,
    ) {
        val c = Beichen.colors
        Dialog(onDismissRequest = onDismiss) {
            Surface(
                modifier = Modifier.widthIn(min = 280.dp, max = 380.dp),
                shape = RoundedCornerShape(18.dp),
                color = c.surface,
                border = BorderStroke(1.dp, c.border),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(title, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    items.forEachIndexed { idx, label ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPick(idx) },
                            shape = RoundedCornerShape(10.dp),
                            color = c.surfaceElevated,
                            border = BorderStroke(1.dp, c.borderSubtle),
                        ) {
                            Text(
                                text = label,
                                color = c.textPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        BeichenButton("取消", variant = BeichenButtonVariant.Ghost, onClick = onDismiss)
                    }
                }
            }
        }
    }

    @Composable
    private fun ShutterWarningDialog(
        sec: Double,
        minSec: Double,
        source: String,
        onForceWrite: () -> Unit,
        onWriteMin: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        val c = Beichen.colors
        Dialog(onDismissRequest = onDismiss) {
            Surface(
                modifier = Modifier.widthIn(min = 300.dp, max = 430.dp),
                shape = RoundedCornerShape(18.dp),
                color = c.surface,
                border = BorderStroke(1.dp, c.border),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("快门时间超出相机能力", color = c.warn, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "相机最小快门为 ${fmtSec(minSec)}（$minSec 秒，来源：$source）。\n输入的 $sec 秒更快，机身可能拒绝写入或强制钳制。",
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    ) {
                        BeichenButton("取消", variant = BeichenButtonVariant.Ghost, onClick = onDismiss)
                        BeichenButton("写入 ${fmtSec(minSec)}", variant = BeichenButtonVariant.Tonal, onClick = onWriteMin)
                        BeichenButton("仍要写入", variant = BeichenButtonVariant.Primary, onClick = onForceWrite)
                    }
                }
            }
        }
    }

    @Composable
    private fun PhotoViewerDialog() {
        val c = Beichen.colors
        Dialog(
            onDismissRequest = { photoDialogOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.86f)
                    .fillMaxHeight(0.88f),
                shape = RoundedCornerShape(18.dp),
                color = c.surface,
                border = BorderStroke(1.dp, c.border),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("最新照片预览", color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(photoDialogState, color = c.textMuted, fontSize = 11.sp)
                        }
                        BeichenButton(
                            text = "保存到手机",
                            icon = Icons.Rounded.Save,
                            variant = BeichenButtonVariant.Tonal,
                            height = 32.dp,
                            onClick = { saveLastPhotoBytes() },
                        )
                        Spacer(Modifier.width(6.dp))
                        BeichenButton(
                            text = "关闭",
                            variant = BeichenButtonVariant.Primary,
                            height = 32.dp,
                            onClick = { photoDialogOpen = false },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        val b = photoDialogBitmap
                        if (b != null) {
                            Image(
                                bitmap = b.asImageBitmap(),
                                contentDescription = "照片大图",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text("加载中…", color = c.textMuted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DiagnosticDialog(text: String, onDismiss: () -> Unit) {
        val c = Beichen.colors
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .fillMaxHeight(0.84f),
                shape = RoundedCornerShape(18.dp),
                color = c.surface,
                border = BorderStroke(1.dp, c.border),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "PTP 协议诊断报告",
                            color = c.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        BeichenButton(
                            text = "复制全部",
                            icon = Icons.Rounded.ContentCopy,
                            variant = BeichenButtonVariant.Tonal,
                            height = 32.dp,
                            onClick = {
                                val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("北辰单反诊断报告", text))
                                toast("诊断报告已复制")
                            },
                        )
                        Spacer(Modifier.width(6.dp))
                        BeichenButton("关闭", variant = BeichenButtonVariant.Primary, height = 32.dp, onClick = onDismiss)
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceInput,
                        border = BorderStroke(1.dp, c.borderSubtle),
                    ) {
                        SelectionContainer {
                            Text(
                                text = text,
                                color = c.textSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 16.sp,
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 业务逻辑（100% 保留原有 PTP 行为）

    private fun log(msg: String) {
        logs.add("› $msg")
        while (logs.size > 100) logs.removeAt(0)
    }

    private fun guard(block: () -> Unit) {
        if (!ptp.isConnected) {
            toast("请先连接相机"); return
        }
        block()
    }

    private fun toast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun onConnectClick() {
        if (ptp.isConnected) {
            timerJob?.cancel(); burstJob?.cancel(); liveJob?.cancel()
            timerJob = null; burstJob = null; liveJob = null
            liveRunning = false; timerRunning = false; burstRunning = false
            timerButtonLabel = "开始定时"
            previewHint = "未开启预览"
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { ptp.endLiveView() }
                    ptp.disconnect()
                }
                connected = false
                statusText = "已断开"
                log("已断开相机连接")
            }
            return
        }
        lifecycleScope.launch {
            val devices = withContext(Dispatchers.IO) { ptp.scan() }
            if (devices.isEmpty()) {
                toast("未找到相机，请确认相机设为 PTP 模式并已开机")
                log("扫描：无候选 USB 相机设备（检查 OTG 线与 PTP 模式）")
                return@launch
            }
            if (devices.size == 1) {
                requestOrConnect(devices[0])
            } else {
                deviceChooser = devices
            }
        }
    }

    private fun requestOrConnect(dev: UsbDevice) {
        pendingDevice = dev
        if (ptp.hasPermission(dev)) {
            doConnect(dev); return
        }
        val mgr = appCtx.getSystemService(Context.USB_SERVICE) as UsbManager
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(appCtx, dev.deviceId, Intent(permAction).setPackage(appCtx.packageName), flags)
        runCatching { mgr.requestPermission(dev, pi) }
        log("已发起系统 USB 授权请求…")
    }

    private fun doConnect(dev: UsbDevice) {
        connecting = true
        statusText = "连接中（等待就绪）…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { ptp.connect(dev) }
            connecting = false
            if (result.startsWith("OK:")) {
                connected = true
                statusText = "已连接"
                log(result.removePrefix("OK:"))
                val info = ptp.info
                deviceInfoText = if (info != null) {
                    buildString {
                        appendLine("${info.manufacturer} ${info.model}".trim())
                        appendLine("固件 ${info.deviceVersion}  序列号 ${info.serialNumber}")
                        append("VendorExt ${info.vendorExtensionId} · ${if (info.isNikon) "尼康" else "其他厂商"}")
                    }
                } else {
                    buildString {
                        appendLine("设备信息未返回，但 PTP 会话已建立")
                        ptp.connectedDevice?.let { appendLine("VID %04X PID %04X".format(it.vendorId, it.productId)) }
                        append(if (ptp.isNikonCamera) "尼康设备 · 已尝试进入电脑控制模式" else "非尼康设备")
                    }
                }
                refreshAll()
            } else {
                connected = false
                statusText = "连接失败"
                log("连接失败：$result")
                toast(result)
            }
        }
    }

    private fun refreshAll() {
        lifecycleScope.launch {
            statusText = "读取参数…"
            val snap = withContext(Dispatchers.IO) { ptp.snapshot() }
            statusText = "已连接"
            val s = snap.status
            shutterReadout = s.shutter
            apertureReadout = s.aperture
            isoReadout = s.iso
            batteryReadout = if (s.battery > 0) "${s.battery}%" else "—"

            val range = snap.shutterRange
            shutterMinSec = range.minSec ?: (1.0 / 8000.0)
            shutterMaxSec = range.maxSec ?: 30.0
            shutterCapSource = range.source
            isoSupported = snap.isoValues
            shutterCapText = "最小快门 ${fmtSec(shutterMinSec)} · 来源：$shutterCapSource"
            log("参数：快门 ${s.shutter} / 光圈 ${s.aperture} / ISO ${s.iso} / 电量 ${s.battery}%")
            log("能力：最小快门 ${fmtSec(shutterMinSec)}（$shutterCapSource），ISO ${isoSupported.size} 档")
        }
    }

    private fun fmtSec(sec: Double): String = if (sec > 0 && sec < 1) {
        "1/${(1.0 / sec).toLong()}"
    } else {
        "${sec}s"
    }

    private fun applyShutter() {
        val sec = shutterInput.trim().toDoubleOrNull()
        if (sec == null || sec <= 0) {
            toast("请输入大于 0 的快门秒数"); return
        }
        if (sec < shutterMinSec) {
            shutterWarnSec = sec
        } else {
            writeShutter(sec)
        }
    }

    private fun writeShutter(sec: Double) {
        lifecycleScope.launch {
            statusText = "写入快门…"
            val ok = withContext(Dispatchers.IO) { ptp.setShutterSeconds(sec) }
            statusText = "已连接"
            if (ok) {
                log("快门已写入 ${fmtSec(sec)}（$sec 秒）")
                toast("快门已写入 ${fmtSec(sec)}")
                refreshAll()
            } else {
                log("快门写入失败，可点诊断查看响应码")
                toast("快门写入失败")
            }
        }
    }

    private fun applyIso() {
        val iso = isoInput.trim().toIntOrNull()
        if (iso == null || iso <= 0) {
            toast("请输入有效的 ISO 数值"); return
        }
        if (isoSupported.isNotEmpty() && iso !in isoSupported) {
            isoWarnVal = iso
        } else {
            writeIso(iso)
        }
    }

    private fun writeIso(iso: Int) {
        lifecycleScope.launch {
            statusText = "写入 ISO…"
            val ok = withContext(Dispatchers.IO) { ptp.setIso(iso) }
            statusText = "已连接"
            if (ok) {
                log("ISO 已写入 $iso")
                toast("ISO 已写入 $iso")
                refreshAll()
            } else {
                log("ISO 写入失败，可点诊断查看响应码")
                toast("ISO 写入失败")
            }
        }
    }

    private fun parseClock(raw: String): Pair<Int, Int>? {
        val t = raw.trim().replace('：', ':').replace(' ', ':').replace('.', ':')
        val m = Regex("^(\\d{1,2}):(\\d{1,2})$").matchEntire(t)
        if (m != null) {
            val h = m.groupValues[1].toIntOrNull() ?: return null
            val mi = m.groupValues[2].toIntOrNull() ?: return null
            return if (h in 0..23 && mi in 0..59) h to mi else null
        }
        val digits = t.filter { it.isDigit() }
        if (digits.length in 3..4) {
            val h = digits.dropLast(2).toIntOrNull() ?: return null
            val mi = digits.takeLast(2).toIntOrNull() ?: return null
            return if (h in 0..23 && mi in 0..59) h to mi else null
        }
        return null
    }

    private fun toggleTimer() {
        if (timerJob != null) {
            timerJob?.cancel(); timerJob = null
            timerRunning = false
            timerButtonLabel = "开始定时"
            timerHintText = "输入 24 小时制时刻（如 22:30），到点自动触发拍摄；已过则顺延到明天。"
            log("定时已取消"); return
        }
        val clock = parseClock(delayClockInput.ifEmpty { "22:00" })
        if (clock == null) {
            toast("请输入具体时刻，如 22:30"); return
        }
        val hhmm = "%02d:%02d".format(clock.first, clock.second)
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, clock.first)
            set(Calendar.MINUTE, clock.second)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val tomorrow = target.timeInMillis <= System.currentTimeMillis()
        if (tomorrow) target.add(Calendar.DAY_OF_YEAR, 1)
        val endAt = target.timeInMillis
        val whenText = (if (tomorrow) "明天" else "今天") + " " + hhmm
        timerRunning = true
        timerButtonLabel = "取消定时"
        timerHintText = "已设定：$whenText 触发拍摄。请保持 App 在前台运行。"
        log("定时拍照已设定：$whenText")
        timerJob = lifecycleScope.launch {
            while (isActive) {
                val left = endAt - System.currentTimeMillis()
                if (left <= 0) break
                val sec = left / 1000
                val cd = "%02d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)
                timerButtonLabel = "取消 ($cd)"
                delay(1000)
            }
            if (!isActive) return@launch
            timerJob = null
            timerRunning = false
            timerButtonLabel = "开始定时"
            timerHintText = "$hhmm 已触发拍摄"
            log("到达设定时刻 $hhmm，触发拍摄")
            if (burstEnabled) startBurst() else captureOnce()
        }
    }

    private fun toggleLive() {
        if (liveJob != null) {
            liveJob?.cancel(); liveJob = null
            liveRunning = false
            previewHint = "实时预览已停止"
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { runCatching { ptp.endLiveView() } }
                log("实时预览已关闭")
            }
            return
        }
        liveRunning = true
        previewHint = "正在开启实时取景…"
        liveJob = lifecycleScope.launch {
            val started = withContext(Dispatchers.IO) { runCatching { ptp.startLiveView() }.getOrNull() }
            if (started == null || !started.ok) {
                liveJob = null
                liveRunning = false
                previewHint = "开启失败：机身可能不支持实时取景（0x%04X）".format(started?.code ?: 0)
                toast("实时预览开启失败")
                return@launch
            }
            var frames = 0
            try {
                while (isActive) {
                    val result = withContext(Dispatchers.IO) {
                        val raw = runCatching { ptp.getLiveViewFrame() }.getOrNull()
                        val jpg = ptp.extractJpeg(raw)
                        if (jpg == null) null else {
                            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                            val b = BitmapFactory.decodeByteArray(jpg, 0, jpg.size, opts)
                            if (b == null) null else Pair(b, jpg.size)
                        }
                    }
                    if (result != null) {
                        val (bmp, size) = result
                        previewBitmap = bmp
                        frames++
                        previewHint = "实时预览 · 第 $frames 帧 · ${size / 1024} KB"
                    } else {
                        previewHint = "等待取景帧…"
                    }
                    delay(100)
                }
            } catch (t: Throwable) {
                previewHint = "实时预览中断：${t.message ?: "USB 可能已断开"}"
            } finally {
                Thread { runCatching { ptp.endLiveView() } }.start()
                if (liveJob != null) {
                    liveJob = null
                    liveRunning = false
                }
            }
        }
    }

    private fun showLastPhoto() {
        photoDialogOpen = true
        photoDialogBitmap = previewBitmap
        photoDialogState = "正在读取相机最新照片…"
        lifecycleScope.launch {
            val local = lastPhotoPath?.let { File(it) }?.takeIf { it.exists() }
            if (local != null) {
                val pair = withContext(Dispatchers.IO) {
                    val b = BitmapFactory.decodeFile(local.absolutePath)
                    if (b == null) null else Pair(b, local.readBytes())
                }
                if (pair != null) {
                    lastPhotoBytes = pair.second
                    photoDialogBitmap = pair.first
                    photoDialogState = "刚拍摄 · ${local.name}"
                    return@launch
                }
            }
            val small = withContext(Dispatchers.IO) {
                val t = runCatching { ptp.latestThumbBytes() }.getOrNull()
                t?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            if (small != null) {
                photoDialogBitmap = small
                photoDialogState = "缩略图 · 正在加载大图…"
            }
            val pair = withContext(Dispatchers.IO) {
                val full = runCatching { ptp.latestPhotoBytes() }.getOrNull()
                if (full == null) null else {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    val b = BitmapFactory.decodeByteArray(full, 0, full.size, opts)
                    if (b == null) null else Pair(b, full)
                }
            }
            if (pair != null) {
                val (big, full) = pair
                lastPhotoBytes = full
                photoDialogBitmap = big
                previewBitmap = big
                previewHint = "最新照片 · ${full.size / 1024} KB"
                photoDialogState = "相机最新照片 · ${full.size / 1024} KB"
            } else {
                photoDialogState = if (small != null) "仅取到缩略图（机身拒绝全图下载）" else "未取到照片"
                if (small == null) toast("未取到照片，相机可能不支持对象下载")
            }
        }
    }

    private fun saveLastPhotoBytes() {
        val bytes = lastPhotoBytes
        if (bytes == null) {
            toast("照片尚未读取完成"); return
        }
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) {
                val dir = File(appCtx.getExternalFilesDir(Environment.DIRECTORY_DCIM), "单反照片")
                dir.mkdirs()
                val f = File(dir, "PREVIEW_%d.jpg".format(System.currentTimeMillis()))
                f.writeBytes(bytes)
                f.name
            }
            toast("已保存：$name")
        }
    }

    private fun loadLatestPreview() {
        lifecycleScope.launch {
            delay(900)
            val local = lastPhotoPath?.let { File(it) }?.takeIf { it.exists() }
            if (local != null) {
                val b = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(local.absolutePath) }
                if (b != null) {
                    previewBitmap = b
                    previewHint = "刚拍摄 · ${local.name}（点击画面查看大图）"
                    return@launch
                }
            }
            val b = withContext(Dispatchers.IO) {
                val t = runCatching { ptp.latestThumbBytes() }.getOrNull()
                t?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            if (b != null) {
                previewBitmap = b
                previewHint = "刚拍摄（缩略图 · 点击画面查看大图）"
            } else {
                previewHint = "拍摄完成，点「最新照片」读取"
            }
        }
    }

    private fun onCaptureClick() {
        if (burstEnabled || burstRunning) {
            startBurst()
        } else {
            captureOnce()
        }
    }

    private fun startBurst() {
        if (burstJob != null) {
            burstJob?.cancel(); burstJob = null
            burstRunning = false
            statusText = "已连接"
            log("连拍已停止"); return
        }
        val raw = burstGapInput.trim().toDoubleOrNull() ?: 2.0
        val gap = maxOf(MIN_BURST_GAP_SEC.toDouble(), raw)
        burstGapInput = gap.toString()
        burstRunning = true
        log("连拍开始：间隔 $gap 秒（再点下方按钮停止）")
        burstJob = lifecycleScope.launch {
            var n = 1
            while (isActive) {
                statusText = "连拍第 $n 张…"
                doCapture()
                log("已触发第 $n 张")
                n++
                delay((gap * 1000).toLong())
            }
        }
    }

    private fun captureOnce() {
        lifecycleScope.launch {
            doCapture()
            log("已触发拍照")
        }
    }

    private suspend fun doCapture() {
        val phone = saveToPhone
        val target = if (phone) PtpCameraLink.StorageTarget.PHONE else PtpCameraLink.StorageTarget.CAMERA_SD
        val r = withContext(Dispatchers.IO) { ptp.captureTo(target) }
        if (r.ok) {
            log("快门已触发（目标：${if (phone) "手机" else "相机 SD 卡"}）")
            if (phone) downloadToPhone()
            loadLatestPreview()
        } else {
            when (r.code) {
                0x2005 -> toast("该命令相机不支持，可查看诊断")
                0x2002 -> toast("相机拒绝指令，请确认 PTP 模式并有存储卡")
                else -> toast("拍照失败 0x%04X".format(r.code))
            }
            log("拍照返回 0x%04X".format(r.code))
        }
    }

    private suspend fun downloadToPhone() {
        val dir = File(appCtx.getExternalFilesDir(Environment.DIRECTORY_DCIM), "单反照片")
        val saved = withContext(Dispatchers.IO) { ptp.downloadNewObjects(dir, 1) }
        if (saved.isEmpty()) {
            log("未取回照片：相机可能不支持对象下载，照片保留在机身内")
        } else {
            lastPhotoPath = saved.last()
            log("已保存到手机：${saved.last()}")
        }
    }

    private fun runOp(name: String, successMsg: String, op: () -> PtpCameraLink.Response) {
        lifecycleScope.launch {
            statusText = "$name…"
            val r = withContext(Dispatchers.IO) { op() }
            statusText = "已连接"
            if (r.ok || r.code == PtpCameraLink.RC_OK) {
                log("$successMsg（响应 0x%04X）".format(r.code))
                toast(successMsg)
            } else {
                log("$name 失败：响应 0x%04X".format(r.code))
                toast("$name 失败 0x%04X".format(r.code))
            }
        }
    }

    private fun showDiag() {
        toast("正在探测相机协议…")
        lifecycleScope.launch {
            diagDialogText = withContext(Dispatchers.IO) { ptp.diagnosticText() }
        }
    }
}
