package com.beichen.guider.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalParking
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RotateLeft
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.link.TcpLink
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenCard
import com.beichen.guider.ui.components.BeichenConfirmDialog
import com.beichen.guider.ui.components.BeichenKeypadDialog
import com.beichen.guider.ui.components.BeichenLandscapeTabBar
import com.beichen.guider.ui.components.BeichenMainHost
import com.beichen.guider.ui.components.BeichenPortraitDock
import com.beichen.guider.ui.components.BeichenScreenCanvas
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.ui.components.BeichenTabPage
import com.beichen.guider.ui.components.BeichenTopBar
import com.beichen.guider.ui.components.HoldActionButton
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.MetricTile
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.components.StatusPill
import com.beichen.guider.ui.components.isTwoPaneLayout
import com.beichen.guider.ui.components.switchBeichenTab
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

/**
 * 赤道仪控制中心 Fragment（嵌入 MainActivity 共享舞台，也兼容轻量 MountControlActivity 外壳）。
 *
 * 完整保留全部 OnStep / OnStepX 固件协议与防卡顿策略（:GU 快速轮询、按需全量读回、坏指令黑名单），
 * 并且严格遵守轮询互斥：仅在当前页可见且宿主处于 Started 状态时运行轮询。
 */
class MountControlFragment : Fragment(), BeichenTabPage {

    private data class KeypadRequest(
        val title: String,
        val initial: String,
        val allowSign: Boolean = true,
        val allowDecimal: Boolean = true,
        val extraSymbol: String? = null,
        val onSave: (String) -> Unit,
    )

    private data class ConfirmRequest(
        val title: String,
        val message: String,
        val danger: Boolean = false,
        val onConfirm: () -> Unit,
    )

    private enum class NavTab(val label: String, val icon: ImageVector) {
        SITE_STATUS("站点", Icons.Rounded.MyLocation),
        MERIDIAN_LIMITS("限位", Icons.Rounded.SyncAlt),
        HOME_PARK("停放", Icons.Rounded.Home),
        FOCUSER_ROTATOR("配件", Icons.Rounded.CenterFocusStrong),
    }

    private val embedded: Boolean
        get() = arguments?.getBoolean(ARG_EMBEDDED, true) ?: true

    // ---- 轮询互斥状态 ----
    private var tabVisible: Boolean = false
    private var hostStarted: Boolean = false

    // ---- Compose 可观察状态 ----
    private var currentTab by mutableStateOf(NavTab.SITE_STATUS)
    private var connected by mutableStateOf(false)
    private var tracking by mutableStateOf(false)
    private var slewing by mutableStateOf(false)
    private var parked by mutableStateOf(false)
    private var gvn by mutableStateOf("—")
    private var errCode by mutableIntStateOf(0)
    private var raText by mutableStateOf("—")
    private var decText by mutableStateOf("—")
    private var altText by mutableStateOf("—")
    private var azText by mutableStateOf("—")

    // 站点与时间（人类直觉：无符号数值 + N/S、E/W 分段，下发时自动换算 OnStep 协议符号）
    private var latInput by mutableStateOf("33.65")
    private var latNorth by mutableStateOf(true)
    private var lonInput by mutableStateOf("118.30")
    private var lonEast by mutableStateOf(true)
    private var utcInput by mutableStateOf("-08")
    private var dateInput by mutableStateOf("")
    private var timeInput by mutableStateOf("")
    private var mountSiteSummary by mutableStateOf("")
    private var locating by mutableStateOf(false)

    // GOTO 速度
    private var speedPreset by mutableIntStateOf(-1)
    private var speedNote by mutableStateOf("待读取")

    // 中天与限位
    private var autoFlip by mutableStateOf(false)
    private var autoFlipKnown by mutableStateOf(false)
    private var flipPause by mutableStateOf<Boolean?>(null)
    private var overheadInput by mutableStateOf("80")
    private var horizonInput by mutableStateOf("-20")
    private var merEInput by mutableStateOf("3.8")
    private var merWInput by mutableStateOf("3.8")

    // 电调焦与电旋转
    private var focusPos by mutableStateOf("—")
    private var rotAngle by mutableStateOf("—")

    // ---- 一级主界面连接与实时读数状态 ----
    private var transportMode by mutableIntStateOf(0) // 0=Wi-Fi / 1=蓝牙 / 2=USB
    private var hostInput by mutableStateOf("192.168.0.1")
    private var portInput by mutableStateOf("9999")
    private var connecting by mutableStateOf(false)
    private var connectHint by mutableStateOf("")
    private var infoPage by mutableIntStateOf(0) // 0=设备信息 6 卡 / 1=天球指向 6 卡
    private var mountLatReadout by mutableStateOf("N/A")
    private var mountLonReadout by mutableStateOf("N/A")
    private var mountDateReadout by mutableStateOf("N/A")
    private var mountTimeReadout by mutableStateOf("N/A")
    private var trackingRateText by mutableStateOf("恒星")

    // 日志抽屉、高级设置二级抽屉与弹窗
    private val logs = mutableStateListOf<String>()
    private var logSheetOpen by mutableStateOf(false)
    private var settingsSheetOpen by mutableStateOf(false)
    private var keypadReq by mutableStateOf<KeypadRequest?>(null)
    private var confirmReq by mutableStateOf<ConfirmRequest?>(null)

    private val deadCmds = HashMap<String, Int>()
    private var pollJob: Job? = null

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasLocationPermission()) {
            toast("定位权限已授予，请再按一次「一键定位同步」")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(requireContext())
        if (!embedded) tabVisible = true
        dateInput = dateText()
        timeInput = timeText()
        loadSiteFromPrefs()
        val p = Prefs(requireContext())
        hostInput = p.host
        portInput = p.port.toString()
        connected = Core.client.isReady()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            BeichenTheme {
                MountControlScreen()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hostStarted = true
        syncPolling()
    }

    override fun onStop() {
        hostStarted = false
        syncPolling()
        super.onStop()
    }

    override fun onTabVisibilityChanged(visible: Boolean) {
        if (tabVisible == visible) return
        tabVisible = visible
        if (visible) {
            dateInput = dateText()
            timeInput = timeText()
            context?.let {
                val p = Prefs(it)
                hostInput = p.host
                portInput = p.port.toString()
            }
            connected = Core.client.isReady()
        }
        syncPolling()
    }

    override fun handleBackPress(): Boolean {
        if (keypadReq != null) {
            keypadReq = null
            return true
        }
        if (confirmReq != null) {
            confirmReq = null
            return true
        }
        if (settingsSheetOpen) {
            settingsSheetOpen = false
            return true
        }
        if (logSheetOpen) {
            logSheetOpen = false
            return true
        }
        return false
    }

    private fun syncPolling() {
        if (hostStarted && tabVisible) {
            startPoll()
        } else {
            pollJob?.cancel()
            pollJob = null
        }
    }

    // ------------------------------------------------------------------ Compose 主界面

    @Composable
    private fun MountControlScreen() {
        val c = Beichen.colors
        if (!embedded) {
            BackHandler(enabled = !logSheetOpen && !settingsSheetOpen && keypadReq == null && confirmReq == null) {
                activity?.switchBeichenTab(BeichenTab.MOUNT, BeichenTab.GUIDER)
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
                    if (!embedded) {
                        BeichenTopBar(
                            title = "赤道仪",
                            statusText = if (connected) "v$gvn · ${if (tracking) "跟踪中" else "待命"}" else "未连接",
                            statusColor = when {
                                errCode != 0 -> c.danger
                                connected -> c.ok
                                else -> c.textMuted
                            },
                            statusPulsing = connected && slewing,
                            tabBar = {
                                BeichenLandscapeTabBar(
                                    active = BeichenTab.MOUNT,
                                    compact = compactTab,
                                    onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.MOUNT, tab) },
                                )
                            },
                            actions = {
                                IconChipButton(
                                    icon = Icons.Rounded.ReceiptLong,
                                    contentDescription = "指令日志",
                                    active = logSheetOpen,
                                    onClick = { logSheetOpen = true },
                                )
                                Spacer(Modifier.width(8.dp))
                                IconChipButton(
                                    icon = Icons.Rounded.Settings,
                                    contentDescription = "赤道仪高级设置",
                                    active = settingsSheetOpen,
                                    onClick = { settingsSheetOpen = true },
                                )
                            },
                        )
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        if (!twoPane) {
                            MountPrimaryPortraitBody(compactH = maxHeight < 580.dp)
                        } else {
                            MountPrimaryLandscapeBody()
                        }
                    }

                    if (!embedded && !twoPane) {
                        BeichenPortraitDock(
                            active = BeichenTab.MOUNT,
                            onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.MOUNT, tab) },
                            onMore = { activity?.switchBeichenTab(BeichenTab.MOUNT, BeichenTab.GUIDER, openTools = true) },
                        )
                    }
                }
            }

            // 二级抽屉：赤道仪高级设置（完整收纳站点/限位/停放/配件四类低频配置）
            BeichenSideSheet(
                visible = settingsSheetOpen,
                title = "赤道仪高级设置",
                width = 440.dp,
                headerActions = {
                    IconChipButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "刷新全部",
                        size = 32.dp,
                        onClick = { refreshAllManually() },
                    )
                },
                onDismiss = { settingsSheetOpen = false },
            ) {
                MountAdvancedSettingsSheetBody()
            }

            // 指令日志滑出抽屉（按需查看，不长期占屏幕底部）
            BeichenSideSheet(
                visible = logSheetOpen,
                title = "指令日志",
                width = 380.dp,
                onDismiss = { logSheetOpen = false },
            ) {
                if (logs.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无指令记录", color = c.textMuted, fontSize = 12.sp)
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        logs.asReversed().forEachIndexed { idx, line ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = c.surfaceInput,
                            ) {
                                Text(
                                    text = line,
                                    color = if (idx == 0) c.textPrimary else c.textSecondary,
                                    style = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                        }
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

        // 内置数字键盘弹窗
        keypadReq?.let { req ->
            BeichenKeypadDialog(
                title = req.title,
                initialValue = req.initial,
                allowSign = req.allowSign,
                allowDecimal = req.allowDecimal,
                extraSymbol = req.extraSymbol,
                onConfirm = req.onSave,
                onDismiss = { keypadReq = null },
            )
        }

        // 危险动作确认弹窗
        confirmReq?.let { req ->
            BeichenConfirmDialog(
                title = req.title,
                message = req.message,
                danger = req.danger,
                onConfirm = req.onConfirm,
                onDismiss = { confirmReq = null },
            )
        }
    }

    private fun refreshAllManually() {
        deadCmds.clear()
        log("手动刷新全部状态")
        lifecycleScope.launch { refreshStatus(true) }
    }

    private fun openAdvancedSettings(tab: NavTab) {
        currentTab = tab
        settingsSheetOpen = true
    }

    private fun openConnectActivity() {
        val ctx = context ?: return
        startActivity(Intent(ctx, ConnectActivity::class.java))
    }

    private fun formatSiteCoordinateBadge(): String {
        val latMag = latInput.trim().toDoubleOrNull()
        val lonMag = lonInput.trim().toDoubleOrNull()
        if (latMag == null || lonMag == null) return "未设置站点"
        fun dms(v: Double): String {
            val a = abs(v)
            val d = a.toInt()
            val m = ((a - d) * 60.0).toInt().coerceIn(0, 59)
            return "%d°%02d′".format(Locale.US, d, m)
        }
        val lonStr = "${dms(lonMag)}${if (lonEast) "E" else "W"}"
        val latStr = "${dms(latMag)}${if (latNorth) "N" else "S"}"
        return "$lonStr  $latStr"
    }

    /** 一级主屏原地直连 Wi-Fi 赤道仪（无需跳转连接页）；蓝牙 / USB 引导至扫描配对页 */
    private fun onHeroPowerClick() {
        if (connecting) return
        if (connected) {
            confirm(
                title = "断开赤道仪连接",
                message = "确定要断开当前连接（${Core.activeLinkName}）吗？",
                danger = true,
            ) {
                Core.disconnect()
                connected = false
                tracking = false
                slewing = false
                parked = false
                connectHint = ""
                mountLatReadout = "N/A"
                mountLonReadout = "N/A"
                mountDateReadout = "N/A"
                mountTimeReadout = "N/A"
                raText = "—"
                decText = "—"
                altText = "—"
                azText = "—"
                log("已主动断开赤道仪")
            }
            return
        }
        if (transportMode != 0) {
            openConnectActivity()
            return
        }
        val ctx = context?.applicationContext ?: return
        val host = hostInput.trim()
        val port = portInput.trim().toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            toast("请填写正确的 IP 地址与端口")
            return
        }
        Prefs(ctx).apply {
            this.host = host
            this.port = port
        }
        connecting = true
        connectHint = "正在连接 $host:$port…"
        log("直连 Wi-Fi 赤道仪 $host:$port")
        lifecycleScope.launch {
            val link = TcpLink(host, port, ctx)
            val err = withContext(Dispatchers.IO) {
                try {
                    Core.connect(link)
                    null
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
            }
            if (err != null) {
                Core.disconnect()
                connecting = false
                connected = false
                connectHint = "连接失败：$err"
                log("Wi-Fi 连接失败：$err")
                toast("连接失败：$err")
                return@launch
            }
            val probe = withTimeoutOrNull(4000) {
                try {
                    Core.client.cmd(OnStepCmd.STATUS, 3000)
                } catch (_: Exception) {
                    null
                }
            }
            connecting = false
            connected = Core.client.isReady()
            if (probe != null) {
                connectHint = ""
                log("已连接 ${link.displayName}")
                refreshStatus(true)
            } else {
                connectHint = "已建链但无应答，请核对端口或前往连接页排查"
                log("TCP 已建链但 :GU# 无应答")
            }
        }
    }

    private fun toggleTrackingQuick() {
        if (!guard()) return
        val targetOn = !tracking
        val cmd = if (targetOn) ":Te" else ":Td"
        log(if (targetOn) "开启恒星跟踪 (:Te#)" else "停止电机跟踪 (:Td#)")
        lifecycleScope.launch {
            runCatching { Core.client.fire(cmd) }
            delay(350)
            refreshStatus(false)
        }
    }

    // ------------------------------------------------------------------ 一级主视图（参考 TRITON GOTO：连接 + 常用状态）

    @Composable
    private fun MountPrimaryPortraitBody(compactH: Boolean = false) {
        val gap = if (compactH) 10.dp else 13.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            MountLocationBar()
            MountConnectConfigSection()
            MountManualGotoCard(compact = compactH)
            MountDeviceInfoSection(compact = compactH)
        }
    }

    @Composable
    private fun MountPrimaryLandscapeBody() {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MountLocationBar()
                MountConnectConfigSection()
                MountManualGotoCard(compact = true)
            }

            Column(
                modifier = Modifier
                    .weight(1.05f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MountDeviceInfoSection(compact = true)
            }
        }
    }

    /** 顶部本地位置与一键定位同步条 */
    @Composable
    private fun MountLocationBar() {
        val c = Beichen.colors
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable { oneKeyCalibrate() },
            shape = RoundedCornerShape(14.dp),
            color = c.surface,
            border = BorderStroke(0.8.dp, c.borderSubtle),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocationOn,
                    contentDescription = null,
                    tint = c.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "本地位置",
                    color = c.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (locating) "定位同步中…" else formatSiteCoordinateBadge(),
                    color = c.textSecondary,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (locating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = c.accent,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "一键定位同步",
                        tint = c.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }

    /** 连接配置区：Wi-Fi / 蓝牙 / USB 切换 + 分色标签双拼输入条（参考 TRITON GOTO） */
    @Composable
    private fun MountConnectConfigSection() {
        val c = Beichen.colors
        val transports = listOf("Wi-Fi", "蓝牙", "USB")

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "连接配置",
                    color = c.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    transports.forEachIndexed { idx, label ->
                        val active = transportMode == idx
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { transportMode = idx }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (active) c.accent else c.textMuted.copy(alpha = 0.55f))
                            )
                            Text(
                                text = label,
                                color = if (active) c.textPrimary else c.textMuted,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            if (transportMode == 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SplitBadgeInput(
                        badge = "IP",
                        value = hostInput,
                        modifier = Modifier.weight(1.38f),
                        onClick = {
                            openKeypad("赤道仪 Wi-Fi IP", hostInput, allowSign = false, allowDecimal = false, extraSymbol = ".") {
                                hostInput = it
                                context?.let { ctx -> Prefs(ctx).host = it }
                            }
                        },
                    )
                    SplitBadgeInput(
                        badge = "端口",
                        value = portInput,
                        modifier = Modifier.weight(0.92f),
                        onClick = {
                            openKeypad("TCP 端口（默认 9999）", portInput, allowSign = false, allowDecimal = false) {
                                portInput = it
                                it.toIntOrNull()?.let { p -> context?.let { ctx -> Prefs(ctx).port = p } }
                            }
                        },
                    )
                }
            } else {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { openConnectActivity() },
                    shape = RoundedCornerShape(12.dp),
                    color = c.surface,
                    border = BorderStroke(0.8.dp, c.borderSubtle),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (transportMode == 1) Icons.Rounded.Bluetooth else Icons.Rounded.Usb,
                            contentDescription = null,
                            tint = c.accent,
                            modifier = Modifier.size(17.dp),
                        )
                        Text(
                            text = if (transportMode == 1) "扫描经典蓝牙 / BLE 低功耗赤道仪" else "扫描 OTG USB 串口赤道仪",
                            color = c.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "扫描配对 ›",
                            color = c.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }

    /** 双色拼接输入胶囊（左侧主题色标签 + 右侧等宽数值，对齐参考图 IP / 端口） */
    @Composable
    private fun SplitBadgeInput(
        badge: String,
        value: String,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        Surface(
            modifier = modifier
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(10.dp),
            color = c.surface,
            border = BorderStroke(0.8.dp, c.borderSubtle),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .background(c.accentFill)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badge,
                        color = c.onAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = value,
                        color = c.textPrimary,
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
     * 手动坐标 GOTO 卡片（取代原来占地方的「大号已连接/未连接」英雄卡片）。
     * - 顶部：一行紧凑的连接状态 + 右侧连接/断开按钮（保留直连能力，不再用硕大徽标占屏）。
     * - 主体：仅保留地平坐标分组（目标高度角 + 目标方位角）走 :Sa/:Sz + :MA。
     *   按用户要求已删除赤道坐标（赤经/赤纬）功能。
     *   高度角/方位角输入实时校验：方位角 0~360，高度角参考赤道仪内部限位（:Gh/:Go）。
     */
    @Composable
    private fun MountManualGotoCard(compact: Boolean) {
        val c = Beichen.colors
        val scope = rememberCoroutineScope()
        var altText by remember { mutableStateOf("0") }
        var azText by remember { mutableStateOf("0") }
        // 赤道仪内部限位：最低高度角(:Gh) / 最高高度角(:Go)，连接后异步读取
        var minAlt by remember { mutableStateOf(0.0) }
        var maxAlt by remember { mutableStateOf(90.0) }

        // 设置类命令固件会回一个裸 "1"（成功）/"0"（拒绝）。
        // 之前这里用 fire() 只写不读，回包滞留串口缓冲区会把后续 :GR/:GD 粘脏，
        // 固件拒绝 :Sz/:Sr 时也完全看不到，表现就是「指向不对但高度角看着对」。
        suspend fun setTargetOrToast(cmd: String, label: String): Boolean {
            val reply = Core.client.safeCmd(cmd, 1800)
            if (reply == "1") return true
            toast("$label 被赤道仪拒绝（返回 ${reply ?: "无应答"}）")
            return false
        }

        suspend fun startGotoOrToast(cmd: String, isHorizontal: Boolean): Boolean {
            val reply = Core.client.safeCmd(cmd, 3000)
            val result = MountCmd.gotoResult(reply ?: "")
            if (result == MountCmd.GotoResult.STARTED) return true
            if (result == null) {
                toast("${if (isHorizontal) ":MA" else ":MS"} 没有收到回包，请打开指令监视确认")
            } else {
                val reason = when (result) {
                    MountCmd.GotoResult.BELOW_HORIZON -> "目标低于地平限位"
                    MountCmd.GotoResult.OVERHEAD -> "目标超过天顶限位"
                    MountCmd.GotoResult.STANDBY -> "赤道仪待机，请先解冻/启动跟踪"
                    MountCmd.GotoResult.PARKED -> "赤道仪处于停放状态，请先解除停放"
                    MountCmd.GotoResult.GOTO_IN_PROGRESS -> "已有 GOTO 正在执行"
                    MountCmd.GotoResult.LIMIT_ERROR -> "目标超出限位"
                    MountCmd.GotoResult.HARDWARE_FAULT -> "赤道仪硬件故障"
                    MountCmd.GotoResult.ALREADY_MOVING -> "赤道仪正在移动"
                    else -> "固件返回 ${result.name}"
                }
                toast("GOTO 未启动：$reason")
            }
            return false
        }

        // 地平坐标：:Sa + :Sz 等应答，再 :MA（仅地平式赤道仪支持）
        fun gotoHorizontal() {
            if (!guard()) return
            val a = altText.toDoubleOrNull()
            val z = azText.toDoubleOrNull()
            if (a == null || z == null) { toast("高度角与方位角都要填有效数字"); return }
            // 输入兜底校验（输入时已实时拦截，这里再守一道，防止粘贴/恢复状态绕过）
            if (z < 0.0 || z > 360.0) {
                toast3s("仅限 0–360°，你也不想让望远镜转成直升机吧")
                return
            }
            if (a < minAlt || a > maxAlt) {
                toast3s("高度角超出赤道仪内部限位（$minAlt° ~ $maxAlt°）")
                return
            }
            scope.launch {
                runCatching {
                    if (!setTargetOrToast(MountCmd.setTargetAlt(a), "高度角")) return@launch
                    if (!setTargetOrToast(MountCmd.setTargetAz(z), "方位角")) return@launch
                    if (!startGotoOrToast(MountCmd.GOTO_ALTAZ, true)) return@launch
                    log("指向：地平坐标 Alt %+.1f° Az %.1f° (:MA)（发往固件 ${MountCmd.setTargetAz(z)}）".format(a, z))
                }.onFailure { toast("指向指令失败：${it.message}") }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
            shape = RoundedCornerShape(16.dp),
            color = c.surface,
            border = BorderStroke(0.8.dp, c.borderSubtle),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 紧凑连接状态行（取代硕大徽标）
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(9.dp).clip(CircleShape)
                            .background(if (connected) c.ok else c.textMuted)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = when {
                            connecting -> "正在连接赤道仪…"
                            connected -> "已连接 · ${Core.activeLinkName}"
                            else -> "未连接赤道仪"
                        },
                        color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    BeichenButton(
                        text = if (connected) "断开" else "连接",
                        onClick = { onHeroPowerClick() },
                        variant = if (connected) BeichenButtonVariant.Danger else BeichenButtonVariant.Primary,
                        modifier = Modifier.height(34.dp),
                    )
                }

                Text("手动坐标", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.textSecondary)

                // 连接后读取赤道仪内部高度限位：:Gh 最低 / :Go 最高
                LaunchedEffect(connected) {
                    if (!connected) return@LaunchedEffect
                    val lo = runCatching { Core.client.safeCmd(MountCmd.GET_HORIZON, 1500)?.trim()?.toDoubleOrNull() }.getOrNull()
                    val hi = runCatching { Core.client.safeCmd(MountCmd.GET_OVERHEAD, 1500)?.trim()?.toDoubleOrNull() }.getOrNull()
                    if (lo != null) minAlt = lo
                    if (hi != null) maxAlt = hi
                    log("高度角限位读取：最低 ${lo ?: minAlt}° 最高 ${hi ?: maxAlt}°")
                }

                // 地平坐标系：Alt + Az 两个输入，共用一个「指向」
                Surface(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
                    shape = RoundedCornerShape(12.dp),
                    color = c.surfaceInput,
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 高度角实时校验：参考赤道仪内部限位 :Gh ~ :Go
                        ManualCoordField("目标高度角（°）", altText) { v ->
                            altText = v
                            val a = v.toDoubleOrNull()
                            if (a != null && (a < minAlt || a > maxAlt)) {
                                toast3s("高度角仅限 $minAlt° ~ $maxAlt°（赤道仪内部限位）")
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // 方位角实时校验：只允许 0~360，越界弹「直升机」提示
                            Box(Modifier.weight(1f)) {
                                ManualCoordField("目标方位角（°）", azText) { v ->
                                    azText = v
                                    val z = v.toDoubleOrNull()
                                    if (z != null && (z < 0.0 || z > 360.0)) {
                                        toast3s("仅限 0–360°，你也不想让望远镜转成直升机吧")
                                    }
                                }
                            }
                            BeichenButton(
                                text = "指向",
                                onClick = { gotoHorizontal() },
                                variant = BeichenButtonVariant.Tonal,
                                modifier = Modifier.height(44.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    /** 手动坐标输入框：左侧固定标签、右侧输入区（与用户给的示意图一致）。
     *  标签和输入值水平排列，不再有浮动 label 压住文字的问题。 */
    @Composable
    private fun ManualCoordField(label: String, value: String, onValueChange: (String) -> Unit) {
        val c = Beichen.colors
        Surface(
            color = c.surfaceElevated.copy(alpha = 0.55f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, c.textSecondary.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    color = c.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = 96.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        textStyle = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.textPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    /** 设备信息标题行 + 2×3 现代大水印状态卡片（HorizontalPager 原生跟手左右滑 + 底部指示条点击切换） */
    @Composable
    private fun MountDeviceInfoSection(compact: Boolean) {
        val c = Beichen.colors
        val cardH = if (compact) 82.dp else 90.dp
        val pagerState = rememberPagerState(initialPage = infoPage, pageCount = { 2 })
        val scope = rememberCoroutineScope()
        infoPage = pagerState.currentPage

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (pagerState.currentPage == 0) "设备信息" else "实时天球指向",
                    color = c.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconChipButton(
                    icon = Icons.Rounded.ReceiptLong,
                    contentDescription = "指令日志",
                    active = logSheetOpen,
                    size = 34.dp,
                    onClick = { logSheetOpen = true },
                )
                IconChipButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "刷新状态",
                    size = 34.dp,
                    onClick = { refreshAllManually() },
                )
                IconChipButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = "赤道仪高级设置（站点/限位/停放/配件）",
                    active = settingsSheetOpen,
                    size = 34.dp,
                    onClick = { settingsSheetOpen = true },
                )
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth(),
                pageSpacing = 12.dp,
            ) { page ->
                if (page == 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkStatusCard(
                                title = "经度",
                                value = if (connected && mountLonReadout != "N/A") mountLonReadout else "N/A",
                                watermarkText = if (lonEast) "E" else "W",
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.SITE_STATUS) },
                            )
                            WatermarkStatusCard(
                                title = "纬度",
                                value = if (connected && mountLatReadout != "N/A") mountLatReadout else "N/A",
                                watermarkText = if (latNorth) "N" else "S",
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.SITE_STATUS) },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkStatusCard(
                                title = "日期",
                                value = if (connected && mountDateReadout != "N/A") mountDateReadout else "N/A",
                                watermarkIcon = Icons.Rounded.CalendarToday,
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.SITE_STATUS) },
                            )
                            WatermarkStatusCard(
                                title = "时间",
                                value = if (connected && mountTimeReadout != "N/A") mountTimeReadout else "N/A",
                                watermarkIcon = Icons.Rounded.Schedule,
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.SITE_STATUS) },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkStatusCard(
                                title = "停放",
                                value = when {
                                    !connected -> "N/A"
                                    parked -> "已停放"
                                    else -> "未停放"
                                },
                                watermarkText = "P",
                                highlighted = connected && parked,
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.HOME_PARK) },
                            )
                            WatermarkStatusCard(
                                title = "跟踪",
                                value = when {
                                    !connected -> "N/A"
                                    slewing -> "GOTO 中"
                                    tracking -> "$trackingRateText 跟踪"
                                    else -> "已停止"
                                },
                                watermarkIcon = Icons.Rounded.PlayArrow,
                                highlighted = connected && tracking,
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { toggleTrackingQuick() },
                            )
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkStatusCard(
                                title = "赤经 RA",
                                value = if (connected && raText != "—") raText else "N/A",
                                watermarkText = "RA",
                                highlighted = connected && raText != "—",
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { refreshAllManually() },
                            )
                            WatermarkStatusCard(
                                title = "赤纬 DEC",
                                value = if (connected && decText != "—") decText else "N/A",
                                watermarkText = "DE",
                                highlighted = connected && decText != "—",
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { refreshAllManually() },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkStatusCard(
                                title = "高度 ALT",
                                value = if (connected && altText != "—") altText else "N/A",
                                watermarkText = "AL",
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { refreshAllManually() },
                            )
                            WatermarkStatusCard(
                                title = "方位 AZ",
                                value = if (connected && azText != "—") azText else "N/A",
                                watermarkText = "AZ",
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { refreshAllManually() },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkStatusCard(
                                title = "GOTO 速度",
                                value = if (connected && speedPreset in 1..5) presetName(speedPreset) else "N/A",
                                watermarkIcon = Icons.Rounded.Speed,
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.SITE_STATUS) },
                            )
                            WatermarkStatusCard(
                                title = "限位 / 配件",
                                value = "天顶 ${overheadInput}° · 调焦 $focusPos",
                                watermarkIcon = Icons.Rounded.Tune,
                                height = cardH,
                                modifier = Modifier.weight(1f),
                                onClick = { openAdvancedSettings(NavTab.MERIDIAN_LIMITS) },
                            )
                        }
                    }
                }
            }

            // 底部两格页码指示条（对齐参考图：支持点击在「设备信息 / 实时天球指向」间平滑切换）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(0, 1).forEach { idx ->
                    val active = pagerState.currentPage == idx
                    Box(
                        modifier = Modifier
                            .width(if (active) 22.dp else 10.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) c.accent else c.textMuted.copy(alpha = 0.45f))
                            .clickable { scope.launch { pagerState.animateScrollToPage(idx) } }
                    )
                }
            }
        }
    }

    /** 现代大水印状态卡片（参考图左下读数 + 右下圆形柔和水印图标） */
    @Composable
    private fun WatermarkStatusCard(
        title: String,
        value: String,
        modifier: Modifier = Modifier,
        watermarkText: String? = null,
        watermarkIcon: ImageVector? = null,
        highlighted: Boolean = false,
        height: androidx.compose.ui.unit.Dp = 82.dp,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        val empty = value == "N/A" || value == "—"
        Surface(
            modifier = modifier
                .height(height)
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(16.dp),
            color = c.surface,
            border = BorderStroke(
                width = 0.8.dp,
                color = if (highlighted) c.borderAccent.copy(alpha = 0.45f) else c.borderSubtle,
            ),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 右下角柔和圆形大水印
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 8.dp, y = 10.dp)
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(
                            if (highlighted) c.accent.copy(alpha = 0.14f)
                            else c.surfaceElevated.copy(alpha = 0.9f)
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (watermarkText != null) {
                        Text(
                            text = watermarkText,
                            color = if (highlighted) c.accent.copy(alpha = 0.5f) else c.bgCanvas.copy(alpha = 0.85f),
                            fontSize = if (watermarkText.length > 1) 20.sp else 28.sp,
                            fontWeight = FontWeight.Black,
                        )
                    } else if (watermarkIcon != null) {
                        Icon(
                            imageVector = watermarkIcon,
                            contentDescription = null,
                            tint = if (highlighted) c.accent.copy(alpha = 0.5f) else c.bgCanvas.copy(alpha = 0.85f),
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }

                // 左上标题 + 实测数值
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        color = c.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        text = value,
                        color = when {
                            empty -> c.textMuted
                            highlighted -> c.accent
                            else -> c.textPrimary
                        },
                        style = TextStyle(
                            fontSize = 14.5.sp,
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

    // ------------------------------------------------------------------ 二级高级设置抽屉（完整保留 站点/限位/停放/配件）

    @Composable
    private fun MountAdvancedSettingsSheetBody() {
        val c = Beichen.colors
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BeichenSegmentedControl(
                items = NavTab.entries.map { it.label },
                icons = NavTab.entries.map { it.icon },
                selectedIndex = NavTab.entries.indexOf(currentTab),
                onSelect = { currentTab = NavTab.entries[it] },
                height = 38.dp,
                underlined = true,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
                    label = "mountAdvancedTab",
                ) { tab ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when (tab) {
                            NavTab.SITE_STATUS -> {
                                BeichenCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    padding = PaddingValues(14.dp),
                                ) {
                                    SectionHeader(title = "站点与时间")
                                    Spacer(Modifier.height(10.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Bottom,
                                    ) {
                                        KeypadValueField(
                                            label = "纬度",
                                            value = latInput,
                                            unit = "°",
                                            modifier = Modifier.weight(1f),
                                            onClick = { openKeypad("纬度（度）", latInput, allowSign = false) { latInput = it } },
                                        )
                                        BeichenSegmentedControl(
                                            items = listOf("N", "S"),
                                            selectedIndex = if (latNorth) 0 else 1,
                                            onSelect = { latNorth = it == 0 },
                                            modifier = Modifier.width(84.dp),
                                            height = 38.dp,
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Bottom,
                                    ) {
                                        KeypadValueField(
                                            label = "经度",
                                            value = lonInput,
                                            unit = "°",
                                            modifier = Modifier.weight(1f),
                                            onClick = { openKeypad("经度（度）", lonInput, allowSign = false) { lonInput = it } },
                                        )
                                        BeichenSegmentedControl(
                                            items = listOf("E", "W"),
                                            selectedIndex = if (lonEast) 0 else 1,
                                            onSelect = { lonEast = it == 0 },
                                            modifier = Modifier.width(84.dp),
                                            height = 38.dp,
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Bottom,
                                    ) {
                                        KeypadValueField(
                                            label = "时区偏移",
                                            value = utcInput,
                                            modifier = Modifier.width(86.dp),
                                            onClick = { openKeypad("UT1 偏移", utcInput, allowDecimal = false) { utcInput = it } },
                                        )
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(38.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            color = c.surfaceInput,
                                            border = BorderStroke(0.8.dp, c.borderSubtle),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(horizontal = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = "$dateInput $timeInput",
                                                    color = c.textPrimary,
                                                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                                                    maxLines = 1,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clickable {
                                                            openKeypad("本地时间", timeInput, allowSign = false, allowDecimal = false, extraSymbol = ":") {
                                                                timeInput = it
                                                            }
                                                        },
                                                )
                                                IconChipButton(
                                                    icon = Icons.Rounded.Refresh,
                                                    contentDescription = "同步手机时间",
                                                    size = 26.dp,
                                                    onClick = {
                                                        dateInput = dateText()
                                                        timeInput = timeText()
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    if (mountSiteSummary.isNotEmpty()) {
                                        Spacer(Modifier.height(8.dp))
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(10.dp),
                                            color = c.surfaceInput,
                                        ) {
                                            Text(
                                                text = mountSiteSummary,
                                                color = c.textSecondary,
                                                style = TextStyle(fontSize = 10.5.sp, lineHeight = 15.sp, fontFeatureSettings = "tnum"),
                                                modifier = Modifier.padding(10.dp),
                                            )
                                        }
                                    }
                                }

                                BeichenCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    padding = PaddingValues(14.dp),
                                ) {
                                    SectionHeader(
                                        title = "GOTO 速度",
                                        trailing = {
                                            Text(
                                                text = speedNote,
                                                color = c.textMuted,
                                                style = TextStyle(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                                            )
                                        },
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    BeichenSegmentedControl(
                                        items = listOf("最快", "较快", "默认", "较慢", "最慢"),
                                        selectedIndex = (speedPreset - 1).coerceIn(-1, 4),
                                        onSelect = { idx -> setSpeed((idx + 1).toString()) },
                                        height = 38.dp,
                                    )
                                }
                            }

                            NavTab.MERIDIAN_LIMITS -> {
                                BeichenCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                                    SectionHeader(title = "子午线中天翻转")
                                    Spacer(Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("自动中天翻转", color = c.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                        BeichenSegmentedControl(
                                            items = listOf("开", "关"),
                                            selectedIndex = if (!autoFlipKnown) -1 else if (autoFlip) 0 else 1,
                                            onSelect = { applyAutoFlip(it == 0) },
                                            modifier = Modifier.width(116.dp),
                                            height = 34.dp,
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("翻转前零位暂停", color = c.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                        BeichenSegmentedControl(
                                            items = listOf("开", "关"),
                                            selectedIndex = when (flipPause) {
                                                true -> 0
                                                false -> 1
                                                null -> -1
                                            },
                                            onSelect = { setFlipPause(it == 0) },
                                            modifier = Modifier.width(116.dp),
                                            height = 34.dp,
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    BeichenButton(
                                        text = "立即执行中天翻转",
                                        icon = Icons.Rounded.SyncAlt,
                                        variant = BeichenButtonVariant.Tonal,
                                        height = 42.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = { flipNow() },
                                    )
                                }

                                BeichenCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                                    SectionHeader(title = "角度限位保护")
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        KeypadValueField("天顶限位", overheadInput, { openKeypad("天顶限位 (60~90°)", overheadInput, allowSign = false, allowDecimal = false) { overheadInput = it } }, Modifier.weight(1f), unit = "°")
                                        KeypadValueField("地平限位", horizonInput, { openKeypad("地平限位 (-30~+30°)", horizonInput, allowDecimal = false) { horizonInput = it } }, Modifier.weight(1f), unit = "°")
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        KeypadValueField("中天东限位", merEInput, { openKeypad("中天东限位（度）", merEInput) { merEInput = it } }, Modifier.weight(1f), unit = "°")
                                        KeypadValueField("中天西限位", merWInput, { openKeypad("中天西限位（度）", merWInput) { merWInput = it } }, Modifier.weight(1f), unit = "°")
                                    }
                                }
                            }

                            NavTab.HOME_PARK -> {
                                BeichenCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                                    SectionHeader(title = "机械零位 (Home)")
                                    Spacer(Modifier.height(10.dp))
                                    BeichenButton(
                                        text = "移动到机械零位",
                                        icon = Icons.Rounded.Home,
                                        variant = BeichenButtonVariant.Primary,
                                        height = 44.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = { confirm("移动到零位", "赤道仪将转回机械 Home 位置，请确认线缆无缠绕。") { fire(":hC", "已执行：移动到零位") } },
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    BeichenButton(
                                        text = "指定当前朝向为零位",
                                        icon = Icons.Rounded.RestartAlt,
                                        variant = BeichenButtonVariant.Tonal,
                                        height = 44.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = { confirm("指定当前朝向为零位", "把当前指向认定为零位（Home）。若镜筒不在零位会破坏指向模型。", danger = true) { fire(":hF", "已执行：指定当前朝向为零位") } },
                                    )
                                }
                                BeichenCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                                    SectionHeader(title = "停放管理 (Park)")
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        BeichenButton(
                                            text = "停放",
                                            icon = Icons.Rounded.LocalParking,
                                            variant = BeichenButtonVariant.Primary,
                                            height = 44.dp,
                                            modifier = Modifier.weight(1f),
                                            onClick = { confirm("停放赤道仪", "镜筒将转到预设停放姿态并停止跟踪。") { fire(":hP", "已执行：停放") } },
                                        )
                                        BeichenButton(
                                            text = "解除停放",
                                            icon = Icons.Rounded.Tune,
                                            variant = BeichenButtonVariant.Tonal,
                                            height = 44.dp,
                                            modifier = Modifier.weight(1f),
                                            onClick = { fire(":hR", "已执行：解除停放") },
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    BeichenButton(
                                        text = "将当前位置设为停放位",
                                        icon = Icons.Rounded.CloudUpload,
                                        variant = BeichenButtonVariant.Tonal,
                                        height = 44.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = { confirm("覆写停放位置", "把当前位置写入停放位？若位置不安全可能导致撞镜。", danger = true) { fire(":hQ", "已执行：当前位置已设为停放位") } },
                                    )
                                }
                            }

                            NavTab.FOCUSER_ROTATOR -> {
                                BeichenCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                                    SectionHeader(title = "电动调焦器")
                                    Spacer(Modifier.height(10.dp))
                                    MetricTile("当前位置", focusPos, hero = true, placeholder = focusPos == "—", modifier = Modifier.fillMaxWidth())
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        HoldActionButton("缩回 −", { fire(":F-") }, { fire(":FQ"); pollFocus() }, Modifier.weight(1f), Icons.Rounded.Remove, height = 48.dp)
                                        HoldActionButton("伸出 +", { fire(":F+") }, { fire(":FQ"); pollFocus() }, Modifier.weight(1f), Icons.Rounded.Add, height = 48.dp)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    BeichenButton("停止调焦", { fire(":FQ", "已发 :FQ#：调焦停"); pollFocus() }, Modifier.fillMaxWidth(), BeichenButtonVariant.Danger, Icons.Rounded.Stop, height = 42.dp)
                                }
                                BeichenCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                                    SectionHeader(title = "电动旋转器")
                                    Spacer(Modifier.height(10.dp))
                                    MetricTile("当前角度", rotAngle, hero = true, placeholder = rotAngle == "—", modifier = Modifier.fillMaxWidth())
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        BeichenButton("左转 0.5°", { fire(":rr-0.5", "旋转 −0.5°") }, Modifier.weight(1f), BeichenButtonVariant.Tonal, Icons.Rounded.RotateLeft, height = 44.dp)
                                        BeichenButton("右转 0.5°", { fire(":rr+0.5", "旋转 +0.5°") }, Modifier.weight(1f), BeichenButtonVariant.Tonal, Icons.Rounded.RotateRight, height = 44.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            when (currentTab) {
                NavTab.SITE_STATUS -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BeichenButton(
                            text = if (locating) "定位中…" else "一键定位同步",
                            icon = Icons.Rounded.MyLocation,
                            variant = BeichenButtonVariant.Primary,
                            loading = locating,
                            height = 46.dp,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1.35f),
                            onClick = { oneKeyCalibrate() },
                        )
                        BeichenButton(
                            text = "手动写入",
                            icon = Icons.Rounded.CloudUpload,
                            variant = BeichenButtonVariant.Tonal,
                            height = 46.dp,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(0.95f),
                            onClick = { uploadSite() },
                        )
                    }
                }
                NavTab.MERIDIAN_LIMITS -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BeichenButton(
                            text = "读取当前值",
                            icon = Icons.Rounded.Download,
                            variant = BeichenButtonVariant.Tonal,
                            height = 44.dp,
                            modifier = Modifier.weight(1f),
                            onClick = { lifecycleScope.launch { readLimits() } },
                        )
                        BeichenButton(
                            text = "上传限位",
                            icon = Icons.Rounded.CloudUpload,
                            variant = BeichenButtonVariant.Primary,
                            height = 44.dp,
                            modifier = Modifier.weight(1.2f),
                            onClick = { setLimits() },
                        )
                    }
                }
                else -> Unit
            }
        }
    }

    // ------------------------------------------------------------------ Tab 1: 状态与站点

    @Composable
    private fun SiteAndStatusTab() {
        val c = Beichen.colors
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BeichenCard(
                modifier = Modifier
                    .weight(1.08f)
                    .fillMaxHeight(),
                padding = PaddingValues(12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    SectionHeader(title = "站点与时间")

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        KeypadValueField(
                            label = "纬度",
                            value = latInput,
                            unit = "°",
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("纬度（度）", latInput, allowSign = false) { latInput = it } },
                        )
                        BeichenSegmentedControl(
                            items = listOf("N", "S"),
                            selectedIndex = if (latNorth) 0 else 1,
                            onSelect = { latNorth = it == 0 },
                            modifier = Modifier.width(74.dp),
                            height = 38.dp,
                        )
                        KeypadValueField(
                            label = "时区偏移",
                            value = utcInput,
                            modifier = Modifier.width(78.dp),
                            onClick = { openKeypad("UT1 偏移", utcInput, allowDecimal = false) { utcInput = it } },
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        KeypadValueField(
                            label = "经度",
                            value = lonInput,
                            unit = "°",
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("经度（度）", lonInput, allowSign = false) { lonInput = it } },
                        )
                        BeichenSegmentedControl(
                            items = listOf("E", "W"),
                            selectedIndex = if (lonEast) 0 else 1,
                            onSelect = { lonEast = it == 0 },
                            modifier = Modifier.width(74.dp),
                            height = 38.dp,
                        )
                        Spacer(Modifier.width(78.dp))
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceInput,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.Schedule, null, tint = c.textMuted, modifier = Modifier.size(16.dp))
                            Text(
                                text = "$dateInput   $timeInput",
                                color = c.textPrimary,
                                style = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        openKeypad("本地时间", timeInput, allowSign = false, allowDecimal = false, extraSymbol = ":") {
                                            timeInput = it
                                        }
                                    },
                            )
                            IconChipButton(
                                icon = Icons.Rounded.Refresh,
                                contentDescription = "同步手机时间",
                                size = 28.dp,
                                onClick = {
                                    dateInput = dateText()
                                    timeInput = timeText()
                                },
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton(
                            text = if (locating) "定位中…" else "一键定位同步",
                            icon = Icons.Rounded.MyLocation,
                            variant = BeichenButtonVariant.Primary,
                            loading = locating,
                            height = 36.dp,
                            modifier = Modifier.weight(1.15f),
                            onClick = { oneKeyCalibrate() },
                        )
                        BeichenButton(
                            text = "手动写入",
                            icon = Icons.Rounded.CloudUpload,
                            variant = BeichenButtonVariant.Tonal,
                            height = 36.dp,
                            modifier = Modifier.weight(0.85f),
                            onClick = { uploadSite() },
                        )
                    }

                    if (mountSiteSummary.isNotEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = c.surfaceInput,
                        ) {
                            Text(
                                text = mountSiteSummary,
                                color = c.textSecondary,
                                style = TextStyle(fontSize = 10.sp, lineHeight = 15.sp, fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BeichenCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(12.dp),
                ) {
                    SectionHeader(title = "实时指向")
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = "RA",
                            value = if (raText == "—") "--h --m" else raText,
                            hero = true,
                            placeholder = raText == "—",
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "DEC",
                            value = if (decText == "—") "+--° --′" else decText,
                            hero = true,
                            placeholder = decText == "—",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = "ALT",
                            value = if (altText == "—") "--° --′" else altText,
                            hero = true,
                            placeholder = altText == "—",
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "AZ",
                            value = if (azText == "—") "---° --′" else azText,
                            hero = true,
                            placeholder = azText == "—",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                BeichenCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(12.dp),
                ) {
                    SectionHeader(
                        title = "GOTO 速度",
                        trailing = {
                            Text(
                                text = speedNote,
                                color = c.textMuted,
                                style = TextStyle(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                            )
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    BeichenSegmentedControl(
                        items = listOf("最快", "较快", "默认", "较慢", "最慢"),
                        selectedIndex = (speedPreset - 1).coerceIn(-1, 4),
                        onSelect = { idx -> setSpeed((idx + 1).toString()) },
                        height = 36.dp,
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ Tab 2: 中天与限位

    @Composable
    private fun MeridianAndLimitsTab() {
        val c = Beichen.colors
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BeichenCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SectionHeader(
                        title = "子午线中天翻转",
                        subtitle = "控制赤道仪过中天行为与手动翻转",
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("自动中天翻转", color = c.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (autoFlipKnown) (if (autoFlip) "固件当前：开" else "固件当前：关") else "固件当前：未读取",
                                color = c.textMuted,
                                fontSize = 10.sp,
                            )
                        }
                        BeichenSegmentedControl(
                            items = listOf("开", "关"),
                            selectedIndex = if (!autoFlipKnown) -1 else if (autoFlip) 0 else 1,
                            onSelect = { applyAutoFlip(it == 0) },
                            modifier = Modifier.width(120.dp),
                            height = 34.dp,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("翻转前在零位暂停", color = c.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "固件无回读，按本地上次下发记录",
                                color = c.textMuted,
                                fontSize = 10.sp,
                            )
                        }
                        BeichenSegmentedControl(
                            items = listOf("开", "关"),
                            selectedIndex = when (flipPause) {
                                true -> 0
                                false -> 1
                                null -> -1
                            },
                            onSelect = { setFlipPause(it == 0) },
                            modifier = Modifier.width(120.dp),
                            height = 34.dp,
                        )
                    }

                    Spacer(Modifier.height(4.dp))

                    BeichenButton(
                        text = "立即执行中天翻转 (:MN#)",
                        icon = Icons.Rounded.SyncAlt,
                        variant = BeichenButtonVariant.Outlined,
                        height = 40.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { flipNow() },
                    )
                }
            }

            BeichenCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SectionHeader(
                        title = "赤道仪角度限位保护",
                        subtitle = "防打腿与过低目标保护（:So / :Sh / :SXE9 / :SXEA）",
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadValueField(
                            label = "天顶限位 (60~90)",
                            value = overheadInput,
                            unit = "°",
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("天顶限位 (60~90°)", overheadInput, allowSign = false, allowDecimal = false) { overheadInput = it } },
                        )
                        KeypadValueField(
                            label = "地平限位 (-30~+30)",
                            value = horizonInput,
                            unit = "°",
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("地平限位 (-30~+30°)", horizonInput, allowDecimal = false) { horizonInput = it } },
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadValueField(
                            label = "中天东限位",
                            value = merEInput,
                            unit = "°",
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("中天东限位（度）", merEInput) { merEInput = it } },
                        )
                        KeypadValueField(
                            label = "中天西限位",
                            value = merWInput,
                            unit = "°",
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("中天西限位（度）", merWInput) { merWInput = it } },
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton(
                            text = "读取当前值",
                            icon = Icons.Rounded.Download,
                            variant = BeichenButtonVariant.Tonal,
                            modifier = Modifier.weight(1f),
                            onClick = { lifecycleScope.launch { readLimits() } },
                        )
                        BeichenButton(
                            text = "上传全部限位",
                            icon = Icons.Rounded.CloudUpload,
                            variant = BeichenButtonVariant.Primary,
                            modifier = Modifier.weight(1f),
                            onClick = { setLimits() },
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Tab 3: 零位与停放

    @Composable
    private fun HomeAndParkTab() {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BeichenCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                SectionHeader(title = "机械零位（Home）", subtitle = "冷启动与指向基准位置")
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BeichenButton(
                        text = "移动到机械零位 (:hC#)",
                        icon = Icons.Rounded.Home,
                        variant = BeichenButtonVariant.Primary,
                        height = 42.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            confirm("移动到零位", "赤道仪将转回机械 Home 位置，请确认线缆无缠绕。") {
                                fire(":hC", "已执行：移动到零位")
                            }
                        },
                    )
                    BeichenButton(
                        text = "指定当前朝向为零位 (:hF#)",
                        icon = Icons.Rounded.RestartAlt,
                        variant = BeichenButtonVariant.Outlined,
                        height = 42.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            confirm(
                                "指定当前朝向为零位",
                                "把「当前指向」认定为零位（Home）。若镜筒不在零位会破坏指向模型，上电冷启动也从这里起算。",
                                danger = true,
                            ) {
                                fire(":hF", "已执行：指定当前朝向为零位")
                            }
                        },
                    )
                }
            }

            BeichenCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                SectionHeader(title = "停放管理（Park）", subtitle = "收镜停放与恢复观测")
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton(
                            text = "停放 (:hP#)",
                            icon = Icons.Rounded.LocalParking,
                            variant = BeichenButtonVariant.Primary,
                            height = 42.dp,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                confirm("停放赤道仪", "镜筒将转到预设停放姿态并停止跟踪。") {
                                    fire(":hP", "已执行：停放")
                                }
                            },
                        )
                        BeichenButton(
                            text = "解除停放 (:hR#)",
                            icon = Icons.Rounded.Tune,
                            variant = BeichenButtonVariant.Tonal,
                            height = 42.dp,
                            modifier = Modifier.weight(1f),
                            onClick = { fire(":hR", "已执行：解除停放") },
                        )
                    }
                    BeichenButton(
                        text = "将当前位置设为停放位 (:hQ#)",
                        icon = Icons.Rounded.CloudUpload,
                        variant = BeichenButtonVariant.Outlined,
                        height = 42.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            confirm(
                                "覆写停放位置",
                                "把「当前位置」写入停放位？若位置不安全可能导致撞镜。",
                                danger = true,
                            ) {
                                fire(":hQ", "已执行：当前位置已设为停放位")
                            }
                        },
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ Tab 4: 调焦与旋转

    @Composable
    private fun FocuserAndRotatorTab() {
        val c = Beichen.colors
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BeichenCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                SectionHeader(title = "电动调焦器（Focuser）", subtitle = "按住移动、松手自动停并回读位置")
                Spacer(Modifier.height(12.dp))
                MetricTile("当前调焦位置 (:FG#)", focusPos, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HoldActionButton(
                        text = "缩回 −",
                        icon = Icons.Rounded.Remove,
                        height = 46.dp,
                        modifier = Modifier.weight(1f),
                        onHoldStart = { fire(":F-") },
                        onHoldEnd = { fire(":FQ"); pollFocus() },
                    )
                    HoldActionButton(
                        text = "伸出 +",
                        icon = Icons.Rounded.Add,
                        height = 46.dp,
                        modifier = Modifier.weight(1f),
                        onHoldStart = { fire(":F+") },
                        onHoldEnd = { fire(":FQ"); pollFocus() },
                    )
                }
                Spacer(Modifier.height(8.dp))
                BeichenButton(
                    text = "紧急停止调焦 (:FQ#)",
                    icon = Icons.Rounded.Stop,
                    variant = BeichenButtonVariant.Danger,
                    height = 38.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { fire(":FQ", "已发 :FQ#：调焦停"); pollFocus() },
                )
            }

            BeichenCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                SectionHeader(title = "电动旋转器（Rotator）", subtitle = "构图角度微调与零点归零")
                Spacer(Modifier.height(12.dp))
                MetricTile("当前旋转角度 (:rG#)", rotAngle, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton(
                        text = "左转 0.5°",
                        icon = Icons.Rounded.RotateLeft,
                        variant = BeichenButtonVariant.Tonal,
                        height = 44.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { fire(":rr-0.5", "旋转 −0.5°（:rr-0.5#）") },
                    )
                    BeichenButton(
                        text = "右转 0.5°",
                        icon = Icons.Rounded.RotateRight,
                        variant = BeichenButtonVariant.Tonal,
                        height = 44.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { fire(":rr+0.5", "旋转 +0.5°（:rr+0.5#）") },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton(
                        text = "停止旋转 (:rQ#)",
                        icon = Icons.Rounded.Stop,
                        variant = BeichenButtonVariant.Danger,
                        height = 38.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { fire(":rQ", "已发 :rQ#：旋转停") },
                    )
                    BeichenButton(
                        text = "角度归零 (:rZ#)",
                        icon = Icons.Rounded.RestartAlt,
                        variant = BeichenButtonVariant.Outlined,
                        height = 38.dp,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            confirm("旋转角度归零", "把当前位置设为旋转 0°？会改写绝对角度基准。", danger = true) {
                                fire(":rZ", "已发 :rZ#：旋转角度归零")
                            }
                        },
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "若固件未启用电调焦或电旋转，连续 2 次无应答会自动跳过轮询，避免阻塞其它控制命令。",
                    color = c.textMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                )
            }
        }
    }

    // ------------------------------------------------------------------ 硬件协议与业务逻辑（100% 保留原有行为）

    private fun openKeypad(
        title: String,
        initial: String,
        allowSign: Boolean = true,
        allowDecimal: Boolean = true,
        extraSymbol: String? = null,
        onSave: (String) -> Unit,
    ) {
        keypadReq = KeypadRequest(title, initial, allowSign, allowDecimal, extraSymbol, onSave)
    }

    private fun confirm(title: String, message: String, danger: Boolean = false, ok: () -> Unit) {
        confirmReq = ConfirmRequest(title, message, danger, ok)
    }

    private fun oneKeyCalibrate() {
        if (locating) {
            toast("正在定位…"); return
        }
        if (!hasLocationPermission()) {
            locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            toast("授予手机定位权限后，再按一次「一键定位同步」")
            return
        }
        locating = true
        log("一键校订：正在获取手机定位…")
        lifecycleScope.launch {
            val loc = currentLocation()
            locating = false
            if (loc == null) {
                log("一键校订失败：手机未返回定位（室内或无信号时可先开地图定位一次）")
                toast("定位失败，请先确认手机已开启定位")
                return@launch
            }
            applyLocation(loc)
        }
    }

    private fun hasLocationPermission(): Boolean {
        val ctx = context ?: return false
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    @Suppress("MissingPermission")
    private suspend fun currentLocation(): Location? {
        val lm = context?.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        runCatching {
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(p)) lm.getLastKnownLocation(p)?.let { return it }
            }
        }
        return withTimeoutOrNull(8000) {
            suspendCancellableCoroutine<Location?> { cont ->
                var done = false
                val listener = object : android.location.LocationListener {
                    override fun onLocationChanged(location: Location) {
                        if (!done) {
                            done = true
                            if (cont.isActive) cont.resumeWith(Result.success(location))
                        }
                    }
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                    @Deprecated("API<30")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                }
                runCatching {
                    var asked = false
                    for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                        if (lm.isProviderEnabled(p)) {
                            lm.requestLocationUpdates(p, 0L, 0f, listener, android.os.Looper.getMainLooper())
                            asked = true
                        }
                    }
                    cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                    if (!asked) {
                        done = true
                        if (cont.isActive) cont.resumeWith(Result.success(null))
                    }
                }.onFailure {
                    done = true
                    if (cont.isActive) cont.resumeWith(Result.success(null))
                }
            }
        }
    }

    private fun applyLocation(loc: Location) {
        val lat = loc.latitude
        val lonEastDeg = loc.longitude
        val lonForMount = -lonEastDeg

        latNorth = lat >= 0.0
        latInput = String.format(Locale.US, "%.4f", abs(lat))
        lonEast = lonEastDeg >= 0.0
        lonInput = String.format(Locale.US, "%.4f", abs(lonEastDeg))
        dateInput = dateText()
        timeInput = timeText()
        val offH = -java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3_600_000.0
        utcInput = if (offH >= 0) String.format(Locale.US, "+%02d", offH.toInt())
        else String.format(Locale.US, "%03d", offH.toInt())

        log(
            String.format(
                Locale.US,
                "定位：%.4f°%s / %.4f°%s（精度 %.0f m）",
                abs(lat), if (latNorth) "N" else "S",
                abs(lonEastDeg), if (lonEast) "E" else "W",
                loc.accuracy,
            )
        )

        if (!guard()) return
        log("一键校订：下发 5 条站点与时间指令…")
        saveSiteToPrefs(
            String.format(Locale.US, "%.5f", lat),
            String.format(Locale.US, "%.5f", lonForMount),
            utcInput,
        )
        lifecycleScope.launch {
            val latCmd = formatDms(lat, 2)
            val lonCmd = formatDms(lonForMount, 3)
            val list = listOf(":St$latCmd", ":Sg$lonCmd", ":SG${utcInput.trim()}", ":SC${dateInput.trim()}", ":SL${timeInput.trim()}")
            for ((i, c) in list.withIndex()) {
                runCatching { Core.client.fire(c) }
                if (i < list.size - 1) delay(60)
            }
            log("一键校订：5 条已写出，正在回读核对…")
            delay(400)
            val gLat = cmdOrNull(":Gt")
            val gLon = cmdOrNull(":Gg")
            val gUtc = cmdOrNull(":GG")
            val gDate = cmdOrNull(":GC")
            val gTime = cmdOrNull(":GL")
            mountSiteSummary = "回读：${gLat ?: "—"} / ${gLon ?: "—"}  UT1 ${gUtc ?: "—"}  ${gTime ?: "—"}"
            log("赤道仪读回：纬度 ${gLat ?: "无"} / 经度 ${gLon ?: "无"} / UT1 ${gUtc ?: "无"} / 日期 ${gDate ?: "无"} / 时间 ${gTime ?: "无"}")
            refreshStatus(false)
        }
    }

    private fun formatDms(deg: Double, width: Int): String {
        val sign = if (deg < 0) "-" else "+"
        val a = abs(deg)
        val d = a.toInt()
        val m = ((a - d) * 60).toInt().coerceIn(0, 59)
        return String.format(Locale.US, "%s%0${width}d*%02d", sign, d, m)
    }

    private fun dateText(): String {
        val c = Calendar.getInstance()
        return String.format(
            Locale.US, "%02d/%02d/%02d",
            c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.YEAR) % 100,
        )
    }

    private fun timeText(): String {
        val c = Calendar.getInstance()
        return String.format(
            Locale.US, "%02d:%02d:%02d",
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND),
        )
    }

    private fun uploadSite() {
        val latMag = latInput.trim().toDoubleOrNull()
        val lonMag = lonInput.trim().toDoubleOrNull()
        val utc = utcInput.trim()
        val date = dateInput.trim()
        val time = timeInput.trim()
        if (latMag == null || lonMag == null || utc.isEmpty()) {
            toast("请填写有效的经纬度与时区偏移")
            return
        }
        val latSigned = if (latNorth) abs(latMag) else -abs(latMag)
        val lonForMount = if (lonEast) -abs(lonMag) else abs(lonMag)
        if (!guard()) return
        log("上传站点：${String.format(Locale.US, "%.4f°%s", abs(latMag), if (latNorth) "N" else "S")} / ${String.format(Locale.US, "%.4f°%s", abs(lonMag), if (lonEast) "E" else "W")}")
        saveSiteToPrefs(
            String.format(Locale.US, "%.5f", latSigned),
            String.format(Locale.US, "%.5f", lonForMount),
            utc,
        )
        lifecycleScope.launch {
            val latCmd = formatDms(latSigned, 2)
            val lonCmd = formatDms(lonForMount, 3)
            val list = listOf(":St$latCmd", ":Sg$lonCmd", ":SG$utc", ":SC$date", ":SL$time")
            for ((i, c) in list.withIndex()) {
                runCatching { Core.client.fire(c) }
                if (i < list.size - 1) delay(60)
            }
            delay(400)
            val gLat = cmdOrNull(":Gt")
            val gLon = cmdOrNull(":Gg")
            val gUtc = cmdOrNull(":GG")
            val gDate = cmdOrNull(":GC")
            val gTime = cmdOrNull(":GL")
            mountSiteSummary = "回读：${gLat ?: "—"} / ${gLon ?: "—"}  UT1 ${gUtc ?: "—"}  ${gTime ?: "—"}"
            log("读回：纬度 ${gLat ?: "无"} / 经度 ${gLon ?: "无"} / UT1 ${gUtc ?: "无"} / 日期 ${gDate ?: "无"} / 时间 ${gTime ?: "无"}")
            refreshStatus(false)
        }
    }

    private suspend fun refreshSpeed() {
        val cur = cmdOrNull(":GX92", 1200)?.toDoubleOrNull()
        val base = cmdOrNull(":GX93", 1200)?.toDoubleOrNull()
        if (cur != null && base != null && base > 0.0) {
            val ratio = cur / base
            speedPreset = when {
                ratio < 0.58 -> 1
                ratio < 0.80 -> 2
                ratio < 1.22 -> 3
                ratio < 1.75 -> 4
                else -> 5
            }
        }
        val name = presetName(speedPreset)
        val pct = when (speedPreset) {
            1 -> "200%"; 2 -> "150%"; 3 -> "100%"; 4 -> "75%"; 5 -> "50%"; else -> "—"
        }
        speedNote = if (speedPreset < 0) "读取中…" else "$name（$pct 基准）"
        val rawRate = cmdOrNull(":GX97")?.toDoubleOrNull()
        val rateTxt = when {
            rawRate == null -> "速率未回报"
            rawRate <= 0.0 || rawRate > 20.0 -> String.format(Locale.US, "速率异常(%.1f°/s)", rawRate)
            else -> String.format(Locale.US, "%.1f °/s", rawRate)
        }
        speedNote = if (speedPreset < 0) rateTxt else "$name（$pct 基准） · $rateTxt"
    }

    private fun presetName(n: Int): String = when (n) {
        1 -> "最快"; 2 -> "较快"; 3 -> "默认"; 4 -> "较慢"; 5 -> "最慢"; else -> "未知"
    }

    private fun setSpeed(n: String) {
        if (!guard()) return
        val want = n.toIntOrNull() ?: return
        if (want !in 1..5) return
        speedPreset = want
        log("GOTO 速度 → ${presetName(want)}：已发送 :SX93,$n#")
        lifecycleScope.launch {
            runCatching { Core.client.fire(":SX93,$n") }
            delay(500)
            refreshSpeed()
        }
    }

    private fun applyAutoFlip(on: Boolean) {
        if (!guard()) return
        if (autoFlipKnown && autoFlip == on) return
        autoFlip = on
        autoFlipKnown = true
        log("自动中天翻转 → ${if (on) "开" else "关"}（:SX95,${if (on) 1 else 0}#）")
        lifecycleScope.launch {
            cmdOrNull(":SX95,${if (on) 1 else 0}")
            delay(200)
            cmdOrNull(":GX95")?.let { autoFlip = it.trim() != "0" }
        }
    }

    private fun setFlipPause(on: Boolean) {
        if (!guard()) return
        if (flipPause == on) return
        lifecycleScope.launch {
            val r = cmdOrNull(":SX98,${if (on) 1 else 0}")
            log("翻转前在零位暂停 → ${if (on) "开" else "关"}（:SX98,${if (on) 1 else 0}#，应答 ${r ?: "无"}）")
            flipPause = on
            prefs()?.edit()?.putInt("mflip_pause", if (on) 1 else 0)?.apply()
        }
    }

    private fun pollFocus() {
        lifecycleScope.launch {
            delay(500)
            repeat(3) { i ->
                cmdOrNull(":FG", 900)?.let { raw ->
                    focusPos = raw
                    if (i > 0) return@launch
                }
                delay(600)
            }
        }
    }

    private fun flipNow() {
        confirm("立即中天翻转", "发送 :MN#：就地转到同一坐标的另一侧，镜筒将大幅转动。", danger = true) {
            fire(":MN", "已发 :MN#：立即翻转")
        }
    }

    private fun setLimits() {
        val oh = overheadInput.trim().toIntOrNull()
        val ho = horizonInput.trim().toIntOrNull()
        val e = merEInput.trim().toDoubleOrNull()
        val w = merWInput.trim().toDoubleOrNull()
        if (oh == null || oh < 60 || oh > 90) { toast("天顶限位范围 60~90"); return }
        if (ho == null || ho < -30 || ho > 30) { toast("地平限位范围 −30~+30"); return }
        if (e == null || w == null) { toast("中天东/西需填写数字（度）"); return }
        if (abs(e) > 360.0 || abs(w) > 360.0) { toast("中天东西限位范围 ±360 度"); return }
        if (!guard()) return
        val eu = (e * 4.0).toInt()
        val wu = (w * 4.0).toInt()
        log("下发限位：天顶 $oh / 地平 $ho / 中天东 $e° / 西 $w°（固件值 $eu / $wu）")
        lifecycleScope.launch {
            val r1 = cmdOrNull(":So$oh")
            val r2 = cmdOrNull(":Sh$ho")
            val r3 = cmdOrNull(":SXE9,$eu")
            val r4 = cmdOrNull(":SXEA,$wu")
            log("限位下发完成：天顶($r1) 地平($r2) 中天东($r3) 西($r4)（1=成功）")
        }
    }

    private suspend fun readLimits() {
        if (!guard()) return
        val oh = cmdOrNull(":Go")
        val ho = cmdOrNull(":Gh")
        val me = cmdOrNull(":GXE9")
        val mw = cmdOrNull(":GXEA")
        oh?.trimEnd('*')?.toIntOrNull()?.let { overheadInput = it.toString() }
        ho?.replace("+", "")?.trimEnd('*')?.toIntOrNull()?.let { horizonInput = it.toString() }
        me?.toIntOrNull()?.let { merEInput = String.format(Locale.US, "%.1f", it / 4.0) }
        mw?.toIntOrNull()?.let { merWInput = String.format(Locale.US, "%.1f", it / 4.0) }
        log("限位读回：天顶 $oh / 地平 $ho / 中天东 ${me ?: "—"} / 西 ${mw ?: "—"}")
    }

    private fun guard(): Boolean {
        if (!Core.client.isReady()) {
            toast("请先连接赤道仪")
            return false
        }
        return true
    }

    private fun fire(cmd: String, msg: String? = null) {
        if (!guard()) return
        lifecycleScope.launch {
            runCatching { Core.client.fire(cmd) }
            if (msg != null) log(msg)
        }
    }

    private fun startPoll() {
        if (pollJob?.isActive == true) return
        pollJob = lifecycleScope.launch {
            refreshStatus(false)
            delay(500)
            refreshStatus(true)
            while (isActive) {
                delay(2500)
                refreshStatus(false)
            }
        }
    }

    private suspend fun refreshStatus(full: Boolean) {
        val ready = Core.client.isReady()
        connected = ready
        if (!ready) return

        cmdOrNull(OnStepCmd.STATUS, 700)?.let { raw ->
            runCatching { OnStepCmd.parseStatus(raw) }.getOrNull()?.let { st ->
                tracking = st.tracking
                slewing = st.slewing
                parked = st.parked
                errCode = st.errorCode ?: 0
                trackingRateText = st.trackingRate.shortLabel
                (activity as? BeichenMainHost)?.onMountStatusObserved(st)
            }
        }
        if (!full) return

        cmdOrNull(OnStepCmd.RA)?.let { raText = it }
        cmdOrNull(OnStepCmd.DEC)?.let { decText = it }
        cmdOrNull(":GA")?.let { altText = it }
        cmdOrNull(":GZ")?.let { azText = it }
        if (gvn == "—") cmdOrNull(OnStepCmd.VERSION)?.let { gvn = it }
        cmdOrNull(":GX95")?.let {
            autoFlip = it.trim() != "0"
            autoFlipKnown = true
        }
        refreshSpeed()
        cmdOrNull(":FG")?.let { focusPos = it }
        cmdOrNull(":rG")?.let { rotAngle = it }
        val gLat = cmdOrNull(":Gt") ?: "—"
        val gLon = cmdOrNull(":Gg") ?: "—"
        val gUtc = cmdOrNull(":GG") ?: "—"
        val gTime = cmdOrNull(":GL") ?: "—"
        val gDate = cmdOrNull(":GC") ?: "—"
        mountLatReadout = if (gLat != "—") gLat else "N/A"
        mountLonReadout = if (gLon != "—") gLon else "N/A"
        mountTimeReadout = if (gTime != "—") gTime else "N/A"
        mountDateReadout = if (gDate != "—") gDate else "N/A"
        mountSiteSummary = "赤道仪回读：纬度 $gLat  经度 $gLon\nUT1 $gUtc  本地时间 $gTime  日期 $gDate"
    }

    private suspend fun cmdOrNull(cmd: String, timeoutMs: Long = 1200): String? {
        if ((deadCmds[cmd] ?: 0) >= 2) return null
        return try {
            Core.client.cmd(cmd, timeoutMs).trim().ifEmpty { null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val n = (deadCmds[cmd] ?: 0) + 1
            deadCmds[cmd] = n
            if (n == 2) log("$cmd 连续两次无回包，后续自动跳过（点「刷新全部」可重试）")
            null
        }
    }

    private fun prefs() = context?.getSharedPreferences("guider_prefs", Context.MODE_PRIVATE)

    private fun loadSiteFromPrefs() {
        val p = prefs() ?: return
        val rawLat = p.getString("site_lat", "33.65") ?: "33.65"
        val rawLon = p.getString("site_lon", "-118.30") ?: "-118.30"
        val latVal = rawLat.toDoubleOrNull()
        if (latVal != null) {
            latNorth = latVal >= 0.0
            latInput = String.format(Locale.US, "%.2f", abs(latVal))
        } else {
            latNorth = !rawLat.startsWith("-")
            latInput = rawLat.removePrefix("-").removePrefix("+")
        }
        val lonVal = rawLon.toDoubleOrNull()
        if (lonVal != null) {
            lonEast = lonVal <= 0.0
            lonInput = String.format(Locale.US, "%.2f", abs(lonVal))
        } else {
            lonEast = rawLon.startsWith("-")
            lonInput = rawLon.removePrefix("-").removePrefix("+")
        }
        utcInput = p.getString("site_utc", "-08") ?: "-08"
        flipPause = when (p.getInt("mflip_pause", -1)) {
            1 -> true
            0 -> false
            else -> null
        }
    }

    private fun saveSiteToPrefs(lat: String, lon: String, utc: String) {
        prefs()?.edit()?.putString("site_lat", lat)?.putString("site_lon", lon)?.putString("site_utc", utc)?.apply()
    }

    private fun log(s: String) {
        logs.add(s)
        while (logs.size > 40) logs.removeAt(0)
    }

    private fun toast(s: String) {
        context?.let { Toast.makeText(it, s, Toast.LENGTH_SHORT).show() }
    }

    // 实时输入校验用的提示：精确 3 秒后消失；相同文案在显示期间去重，避免边输入边刷屏
    private val toastHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastToastText: String? = null
    private var toastCleanup: Runnable? = null

    private fun toast3s(s: String) {
        val ctx = context ?: return
        if (s == lastToastText) return
        lastToastText = s
        toastCleanup?.let { toastHandler.removeCallbacks(it) }
        val t = Toast.makeText(ctx, s, Toast.LENGTH_LONG)
        t.show()
        val cleanup = Runnable {
            t.cancel()
            lastToastText = null
            toastCleanup = null
        }
        toastCleanup = cleanup
        toastHandler.postDelayed(cleanup, 3000L)
    }

    companion object {
        private const val ARG_EMBEDDED = "embedded"

        fun newInstance(embedded: Boolean = true): MountControlFragment =
            MountControlFragment().apply {
                arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
            }
    }
}
