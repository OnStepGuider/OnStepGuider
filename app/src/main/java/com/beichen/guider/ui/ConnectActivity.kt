package com.beichen.guider.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.link.BleUartLink
import com.beichen.guider.link.BtSppLink
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.link.TcpLink
import com.beichen.guider.link.UsbSerialLink
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenCard
import com.beichen.guider.ui.components.BeichenScreenCanvas
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenTextField
import com.beichen.guider.ui.components.KeypadInput
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.BeichenTopBar
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.components.isTwoPaneLayout
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.applyOrientationPreference
import com.beichen.guider.ui.theme.configureAstroWindow
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ConnectActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

    private sealed class Target {
        data class Usb(val device: UsbDevice) : Target()
        data class Spp(val address: String, val name: String) : Target()
        data class Ble(val address: String, val name: String) : Target()
        object None : Target()
    }

    private data class DevItem(
        val badge: String,
        val title: String,
        val sub: String,
    )

    private val transportNames = listOf("WiFi", "USB 串口", "蓝牙 SPP", "BLE")
    private val transportIcons = listOf(
        Icons.Rounded.Wifi,
        Icons.Rounded.Usb,
        Icons.Rounded.Bluetooth,
        Icons.Rounded.BluetoothSearching,
    )
    private val bauds = listOf(9600, 19200, 38400, 57600, 115200)

    // ---- Compose 可观察 UI 状态 ----
    private var transportIdx by mutableIntStateOf(0)
    private var hostInput by mutableStateOf("192.168.0.1")
    private var portInput by mutableStateOf("9999")
    private var selectedBaudIdx by mutableIntStateOf(0)
    private var selectedDevIdx by mutableIntStateOf(-1)
    private var tipText by mutableStateOf("")
    private var tipIsError by mutableStateOf(false)
    private var scanning by mutableStateOf(false)
    private var connecting by mutableStateOf(false)
    private var connectedLabel by mutableStateOf("")
    private var helpDialogOpen by mutableStateOf(false)
    private var demoMode by mutableStateOf(false)

    private val devs = mutableStateListOf<DevItem>()
    private val usbDevices = ArrayList<UsbDevice>()
    private val bleAddresses = ArrayList<String>()
    private val sppAddresses = ArrayList<String>()
    private var target: Target = Target.None
    private var pendingBleScan = false

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            if (pendingBleScan) startBleScan() else startClassicDiscovery()
        } else {
            tip("蓝牙权限被拒绝，无法扫描或连接", error = true)
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted) {
                doConnect()
            } else {
                tip("USB 权限被拒绝，无法打开串口", error = true)
            }
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.beichen.guider.USB_PERMISSION"
        /** 连接页切换了演示模式；MainActivity.onResume 消费此标志并重新应用演示模式。 */
        var demoModeChanged = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(this)
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)

        prefs = Prefs(this)
        hostInput = prefs.host
        portInput = prefs.port.toString()
        selectedBaudIdx = bauds.indexOf(prefs.baud).coerceAtLeast(0)
        connectedLabel = if (Core.client.isReady()) Core.client.linkName else ""
        demoMode = prefs.demoMode

        ContextCompat.registerReceiver(
            this,
            usbPermissionReceiver,
            IntentFilter(ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        setContent {
            BeichenTheme {
                ConnectScreen()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScan()
        try {
            unregisterReceiver(usbPermissionReceiver)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ Compose 界面

    @Composable
    private fun ConnectScreen() {
        val c = Beichen.colors
        BeichenScreenCanvas {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BeichenTopBar(
                    title = "连接赤道仪",
                    onBack = { finish() },
                    statusText = when {
                        connecting -> "连接中"
                        connectedLabel.isNotEmpty() -> connectedLabel
                        else -> "未连接"
                    },
                    statusColor = when {
                        connecting -> c.warn
                        connectedLabel.isNotEmpty() -> c.ok
                        else -> c.textMuted
                    },
                    statusPulsing = connecting || connectedLabel.isNotEmpty(),
                    actions = {
                        if (connectedLabel.isNotEmpty()) {
                            IconChipButton(
                                icon = Icons.Rounded.LinkOff,
                                contentDescription = "断开连接",
                                onClick = {
                                    Core.disconnect()
                                    connectedLabel = ""
                                    tip("已断开连接")
                                },
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        IconChipButton(
                            icon = Icons.Rounded.HelpOutline,
                            contentDescription = "连接帮助",
                            onClick = { helpDialogOpen = true },
                        )
                        Spacer(Modifier.width(8.dp))
                        IconChipButton(
                            icon = Icons.Rounded.Science,
                            contentDescription = if (demoMode) "关闭演示模式" else "开启演示模式",
                            active = demoMode,
                            onClick = { toggleDemoMode() },
                        )
                    },
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    val twoPane = isTwoPaneLayout(maxWidth, maxHeight)
                    if (!twoPane) {
                        ConnectPortraitBody(compactH = maxHeight < 620.dp, showSummary = maxHeight >= 320.dp)
                    } else {
                        ConnectLandscapeBody(compactW = maxWidth < 700.dp)
                    }
                }
            }

            if (helpDialogOpen) {
                ConnectHelpDialog(onDismiss = { helpDialogOpen = false })
            }
        }
    }

    /** 演示模式开关：从设置弹窗迁到连接页顶栏，点击即可切换；返回主界面后由 MainActivity 应用。 */
    private fun toggleDemoMode() {
        val next = !demoMode
        demoMode = next
        prefs.demoMode = next
        demoModeChanged = true
        if (next) {
            // 开演示模式：清掉真实赤道仪连接态，避免两套状态并存
            Core.disconnect()
            connectedLabel = ""
            tip("已开启演示模式：合成星场 + 模拟赤道仪，返回导星页即可体验")
        } else {
            tip("已关闭演示模式，返回导星页将连接真实设备")
        }
    }

    private fun switchTransport(idx: Int) {
        if (idx != transportIdx) {
            stopScan()
            transportIdx = idx
            devs.clear()
            selectedDevIdx = -1
            target = Target.None
            tipText = ""
            tipIsError = false
        }
    }

    @Composable
    private fun ConnectLandscapeBody(compactW: Boolean = false) {
        val c = Beichen.colors
        val labels = if (compactW) listOf("WiFi", "USB", "SPP", "BLE") else transportNames
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 左侧：传输方式 + 参数 + 连接按钮
            BeichenCard(
                modifier = Modifier
                    .weight(0.50f)
                    .fillMaxHeight(),
                padding = PaddingValues(if (compactW) 12.dp else 16.dp),
            ) {
                SectionHeader(title = "通信方式")
                Spacer(Modifier.height(10.dp))

                BeichenSegmentedControl(
                    items = labels,
                    icons = transportIcons,
                    selectedIndex = transportIdx,
                    onSelect = { switchTransport(it) },
                )

                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AnimatedContent(
                        targetState = transportIdx,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                        label = "transportPanel",
                    ) { idx ->
                        when (idx) {
                            0 -> WifiForm()
                            1 -> UsbForm()
                            2 -> BtForm(isBle = false)
                            else -> BtForm(isBle = true)
                        }
                    }

                    if (tipText.isNotEmpty()) {
                        TipBanner()
                    }
                }

                Spacer(Modifier.height(10.dp))

                ConnectPrimaryButton(height = 46.dp)
            }

            // 右侧：WiFi 链路状态 或 扫描到的设备列表
            BeichenCard(
                modifier = Modifier
                    .weight(0.50f)
                    .fillMaxHeight(),
                padding = PaddingValues(16.dp),
            ) {
                if (transportIdx == 0) {
                    WifiHelperPanel(clickableHero = true)
                } else {
                    DeviceListPanel()
                }
            }
        }
    }

    @Composable
    private fun ConnectPortraitBody(compactH: Boolean, showSummary: Boolean) {
        val c = Beichen.colors
        val shortTransports = listOf("WiFi", "USB", "SPP", "BLE")
        val mountConnected = connectedLabel.isNotEmpty()
        val cardPad = if (compactH) 12.dp else 16.dp
        val gap = if (compactH) 8.dp else 12.dp
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                // 短屏的顶栏已有连接状态，优先露出通信参数与连接按钮。
                if (showSummary) BeichenCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(cardPad),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(if (mountConnected) c.okSoft else c.surfaceElevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = if (mountConnected) c.ok else c.textPrimary,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    connecting -> "正在握手连接…"
                                    mountConnected -> "赤道仪已连接"
                                    else -> "设备未连接"
                                },
                                color = c.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (mountConnected) connectedLabel else "$hostInput:$portInput",
                                color = c.textMuted,
                                style = TextStyle(fontSize = 12.sp, fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // ② 通信方式分段选择
                BeichenSegmentedControl(
                    items = shortTransports,
                    icons = transportIcons,
                    selectedIndex = transportIdx,
                    onSelect = { switchTransport(it) },
                    height = 42.dp,
                )

                // ③ 连接参数卡片
                BeichenCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(16.dp),
                ) {
                    AnimatedContent(
                        targetState = transportIdx,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                        label = "transportPanelPortrait",
                    ) { idx ->
                        when (idx) {
                            0 -> WifiForm()
                            1 -> UsbForm()
                            2 -> BtForm(isBle = false)
                            else -> BtForm(isBle = true)
                        }
                    }
                    if (tipText.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        TipBanner()
                    }
                }

                // ④ 链路状态（WiFi）或扫描到的设备列表（USB / 蓝牙）
                BeichenCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { if (transportIdx != 0) it.heightIn(min = 200.dp, max = 280.dp) else it },
                    padding = PaddingValues(16.dp),
                ) {
                    if (transportIdx == 0) {
                        WifiHelperPanel(clickableHero = false)
                    } else {
                        DeviceListPanel()
                    }
                }
            }

            // ⑤ 吸底主操作按钮（拇指可达区）
            ConnectPrimaryButton(height = if (compactH) 46.dp else 52.dp)
        }
    }

    @Composable
    private fun TipBanner() {
        val c = Beichen.colors
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = if (tipIsError) c.dangerSoft else c.surfaceInput,
        ) {
            Text(
                text = tipText,
                color = if (tipIsError) c.danger else c.textSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(10.dp),
            )
        }
    }

    @Composable
    private fun ConnectPrimaryButton(height: androidx.compose.ui.unit.Dp) {
        BeichenButton(
            text = when {
                connecting -> "正在握手…"
                connectedLabel.isNotEmpty() -> "重新连接"
                else -> "连接赤道仪"
            },
            icon = Icons.Rounded.Link,
            variant = BeichenButtonVariant.Primary,
            loading = connecting,
            enabled = !connecting,
            height = height,
            fontSize = 14.sp,
            modifier = Modifier.fillMaxWidth(),
            onClick = { doConnect() },
        )
    }

    @Composable
    private fun WifiForm() {
        var editHost by remember { mutableStateOf(false) }
        if (editHost) {
            // 独立连接页保留粘贴和主机名输入，在键盘上方单独编辑地址。
            Dialog(
                onDismissRequest = { editHost = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                val focus = remember { FocusRequester() }
                var draft by remember { mutableStateOf(hostInput) }
                Row(
                    modifier = Modifier.imePadding().padding(8.dp).widthIn(max = 480.dp)
                        .background(Beichen.colors.surface, RoundedCornerShape(12.dp)).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BeichenTextField(
                        draft, { draft = it }, Modifier.weight(1f).focusRequester(focus),
                        placeholder = "IP 或主机名", monospace = true
                    )
                    BeichenButton("取消", onClick = { editHost = false }, variant = BeichenButtonVariant.Tonal)
                    BeichenButton("确定", onClick = { hostInput = draft.trim(); editHost = false },
                        variant = BeichenButtonVariant.Primary)
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KeypadValueField("赤道仪 IP", hostInput, { editHost = true }, Modifier.weight(0.68f))
                KeypadInput("端口", portInput, Modifier.weight(0.32f),
                    allowSign = false, allowDecimal = false
                ) { portInput = it }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BeichenButton(
                    text = "自动网关",
                    icon = Icons.Rounded.Router,
                    variant = BeichenButtonVariant.Tonal,
                    height = 36.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val gw = wifiGateway(applicationContext)
                        if (gw == null) {
                            tip("未读到 IPv4 网关：请先连接赤道仪 WiFi 热点", error = true)
                        } else {
                            hostInput = gw
                            tip("已填入网关 $gw")
                        }
                    },
                )
                QuickIpChip("192.168.0.1") { hostInput = "192.168.0.1"; portInput = "9999" }
                QuickIpChip("192.168.4.1") { hostInput = "192.168.4.1"; portInput = "9999" }
            }
        }
    }

    @Composable
    private fun QuickIpChip(ip: String, onClick: () -> Unit) {
        val c = Beichen.colors
        val active = hostInput.trim() == ip
        Surface(
            modifier = Modifier
                .height(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(12.dp),
            color = if (active) c.surfaceHighest else c.surfaceElevated,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = ip,
                    color = if (active) c.accent else c.textSecondary,
                    style = TextStyle(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }

    @Composable
    private fun UsbForm() {
        val c = Beichen.colors
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "波特率",
                color = c.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            BeichenSegmentedControl(
                items = bauds.map { it.toString() },
                selectedIndex = selectedBaudIdx,
                onSelect = { selectedBaudIdx = it },
                height = 36.dp,
            )
            BeichenButton(
                text = "扫描 USB 设备",
                icon = Icons.Rounded.Search,
                variant = BeichenButtonVariant.Tonal,
                height = 38.dp,
                modifier = Modifier.fillMaxWidth(),
                onClick = { scanUsb() },
            )
        }
    }

    @Composable
    private fun BtForm(isBle: Boolean) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BeichenButton(
                text = if (isBle) {
                    if (scanning) "正在扫描 BLE…" else "扫描 BLE 设备"
                } else {
                    if (scanning) "正在搜索蓝牙…" else "搜索已配对 / 附近蓝牙"
                },
                icon = if (isBle) Icons.Rounded.BluetoothSearching else Icons.Rounded.Search,
                variant = BeichenButtonVariant.Tonal,
                loading = scanning,
                height = 38.dp,
                modifier = Modifier.fillMaxWidth(),
                onClick = { requestBtAndScan(ble = isBle) },
            )
        }
    }

    @Composable
    private fun ColumnScope.WifiHelperPanel(clickableHero: Boolean = true) {
        val c = Beichen.colors
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiNet = cm?.let { TcpLink.wifiNetwork(it) }
        val gw = wifiGateway(applicationContext)
        val localIp = cm?.let {
            wifiNet?.let { n ->
                it.getLinkProperties(n)?.linkAddresses
                    ?.firstOrNull { a -> a.address is java.net.Inet4Address }
                    ?.address?.hostAddress
            }
        }
        val mountConnected = connectedLabel.isNotEmpty()

        SectionHeader(title = "链路状态")
        Spacer(Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LinkLampRow(
                label = "手机 WiFi",
                value = if (wifiNet != null) (localIp ?: "已连接") else "未开启",
                dotColor = if (wifiNet != null) c.ok else c.textMuted,
            )
            LinkLampRow(
                label = "网关地址",
                value = gw ?: "—",
                dotColor = if (gw != null) c.ok else c.textMuted,
            )
            LinkLampRow(
                label = "赤道仪通道",
                value = when {
                    connecting -> "握手中…"
                    mountConnected -> connectedLabel
                    else -> "等待连接"
                },
                dotColor = when {
                    connecting -> c.warn
                    mountConnected -> c.ok
                    else -> c.textMuted
                },
            )
        }

        if (clickableHero) {
            Spacer(Modifier.weight(1f))

            // TRITON 风格主状态圆钮（横屏右卡快捷触发；竖屏已有顶部 Hero 卡 + 底部主按钮，此处不再重复）
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = !connecting) {
                        if (mountConnected) {
                            Core.disconnect()
                            connectedLabel = ""
                            tip("已断开连接")
                        } else {
                            doConnect()
                        }
                    },
                shape = RoundedCornerShape(16.dp),
                color = c.surfaceElevated,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (mountConnected) c.okSoft else c.surfaceHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            tint = if (mountConnected) c.ok else c.textPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                connecting -> "正在连接赤道仪…"
                                mountConnected -> "赤道仪已连接"
                                else -> "设备未连接"
                            },
                            color = c.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = when {
                                connecting -> "$hostInput:$portInput"
                                mountConnected -> "点击断开 · $connectedLabel"
                                else -> "点击立即连接 $hostInput:$portInput"
                            },
                            color = c.textMuted,
                            style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun LinkLampRow(label: String, value: String, dotColor: androidx.compose.ui.graphics.Color) {
        val c = Beichen.colors
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.surfaceInput)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                color = c.textMuted,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                color = if (value == "—") c.textDisabled else c.textPrimary,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun ConnectHelpDialog(onDismiss: () -> Unit) {
        val c = Beichen.colors
        Dialog(onDismissRequest = onDismiss) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = c.surface,
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("连接指引", color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    GuideStepRow("1", "WiFi：先连赤道仪热点（如 ONSTEP），AP 默认 192.168.0.1:9999，应用自动绑定 WiFi 防止切到流量。")
                    GuideStepRow("2", "USB OTG：支持 CH340 / CP210x / FTDI / ESP32 CDC，默认波特率 9600。")
                    GuideStepRow("3", "蓝牙：经典 SPP 需先在系统蓝牙配对；BLE 自动匹配 Nordic UART。")
                    GuideStepRow("4", "握手时会发送 :GU# 探测固件在线应答。")
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        BeichenButton("知道了", variant = BeichenButtonVariant.Primary, onClick = onDismiss)
                    }
                }
            }
        }
    }

    @Composable
    private fun GuideStepRow(num: String, text: String) {
        val c = Beichen.colors
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(c.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = num,
                    color = c.accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = text,
                color = c.textSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }

    @Composable
    private fun ColumnScope.DeviceListPanel() {
        val c = Beichen.colors
        SectionHeader(
            title = "发现的设备",
            subtitle = if (devs.isEmpty()) "尚未扫描到目标设备" else "共 ${devs.size} 个设备，点击选中",
            trailing = {
                if (devs.isNotEmpty()) {
                    Text(
                        text = "${devs.size} 项",
                        color = c.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
        )
        Spacer(Modifier.height(10.dp))

        if (devs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Radar,
                        contentDescription = null,
                        tint = c.textMuted,
                        modifier = Modifier.size(34.dp),
                    )
                    Text(
                        text = if (scanning) "正在扫描周围设备…" else "请点击左侧扫描按钮查找设备",
                        color = c.textMuted,
                        fontSize = 12.sp,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                contentPadding = PaddingValues(bottom = 4.dp),
            ) {
                itemsIndexed(devs) { index, item ->
                    val selected = index == selectedDevIdx
                    val bg by animateColorAsState(
                        if (selected) c.surfaceHighest else c.surfaceElevated,
                        label = "devBg",
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onDeviceClicked(index) },
                        shape = RoundedCornerShape(12.dp),
                        color = bg,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) c.accentSoft else c.surfaceInput,
                            ) {
                                Text(
                                    text = item.badge,
                                    color = if (selected) c.accent else c.textSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    color = c.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.sub,
                                    color = c.textMuted,
                                    style = TextStyle(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "已选中",
                                    tint = c.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 交互与硬件逻辑（100% 保留原有能力）

    private fun onDeviceClicked(position: Int) {
        selectedDevIdx = position
        when (transportIdx) {
            1 -> {
                val d = usbDevices.getOrNull(position) ?: return
                target = Target.Usb(d)
                tip("已选：${d.productName ?: d.deviceName}")
                requestUsbPermission(d)
            }
            2 -> {
                val addr = sppAddresses.getOrNull(position) ?: return
                val name = devs.getOrNull(position)?.title ?: addr
                target = Target.Spp(addr, name)
                tip("已选：$name（点击左下角「连接赤道仪」）")
            }
            3 -> {
                val addr = bleAddresses.getOrNull(position) ?: return
                val name = devs.getOrNull(position)?.title ?: addr
                target = Target.Ble(addr, name)
                tip("已选：$name（点击左下角「连接赤道仪」）")
            }
        }
    }

    private fun scanUsb() {
        devs.clear()
        usbDevices.clear()
        selectedDevIdx = -1
        target = Target.None

        val devices = UsbSerialLink.listDevices(applicationContext)
        if (devices.isEmpty()) {
            tip("没有找到串口类 USB 设备：检查 OTG 线、以及 CH340/CP210x 驱动芯片是否被系统识别", error = true)
            return
        }
        devices.forEach { d ->
            usbDevices.add(d)
            val name = d.productName ?: d.deviceName
            devs.add(DevItem("USB", name, "VID:PID ${d.vendorId}:${d.productId}  ${d.deviceName}"))
        }
        tip("找到 ${devices.size} 个 USB 串口设备，请点击选中并授予 USB 权限")
    }

    private fun requestBtAndScan(ble: Boolean) {
        pendingBleScan = ble
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            if (ble) startBleScan() else startClassicDiscovery()
        } else {
            btPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        stopScan()
        devs.clear()
        bleAddresses.clear()
        selectedDevIdx = -1
        target = Target.None

        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val scanner = manager?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            tip("这台手机没有可用的 BLE 扫描器", error = true)
            return
        }
        scanning = true
        tip("BLE 扫描中（约 8 秒）…")
        scanner.startScan(leScanCallback)
        lifecycleScope.launch {
            delay(8000)
            stopScan()
            if (devs.isEmpty()) tip("未扫到 BLE 设备，请确认模块已上电", error = true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startClassicDiscovery() {
        stopScan()
        devs.clear()
        sppAddresses.clear()
        selectedDevIdx = -1
        target = Target.None

        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapterBt = manager?.adapter
        if (adapterBt == null) {
            tip("本机没有蓝牙模块", error = true); return
        }
        if (!adapterBt.isEnabled) {
            tip("请先打开手机系统蓝牙", error = true); return
        }

        adapterBt.bondedDevices?.forEach { d ->
            if (d.bondState == BluetoothDevice.BOND_BONDED) {
                sppAddresses.add(d.address)
                devs.add(DevItem("已配对", d.name ?: "未知设备", d.address))
            }
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(this, discoveryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scanning = true
        adapterBt.startDiscovery()
        tip("搜索中…（HC-05 / HC-06 需先在系统设置里配对）")
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        scanning = false
        try {
            val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter?.bluetoothLeScanner?.stopScan(leScanCallback)
            manager?.adapter?.cancelDiscovery()
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(discoveryReceiver)
        } catch (_: Exception) {
        }
    }

    private val discoveryReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                    device ?: return
                    if (sppAddresses.contains(device.address)) return
                    sppAddresses.add(device.address)
                    devs.add(DevItem("未配对", device.name ?: "未知设备", device.address))
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    scanning = false
                    tip("搜索结束，共找到 ${devs.size} 个设备")
                }
            }
        }
    }

    private val leScanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            if (bleAddresses.contains(address)) return
            bleAddresses.add(address)
            val name = result.scanRecord?.deviceName ?: device.name ?: "(无名设备)"
            devs.add(DevItem("BLE", name, address))
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            tip("BLE 扫描失败，错误码 $errorCode", error = true)
        }
    }

    private fun doConnect() {
        when (transportIdx) {
            0 -> {
                val host = hostInput.trim()
                val port = portInput.trim().toIntOrNull() ?: 9999
                if (host.isEmpty()) {
                    tip("请先填写赤道仪 IP 地址", error = true); return
                }
                prefs.host = host
                prefs.port = port
                connectLink(TcpLink(host, port, applicationContext))
            }
            1 -> {
                val t = target
                if (t !is Target.Usb) {
                    tip("请先在右侧列表选一个 USB 串口设备", error = true); return
                }
                prefs.baud = bauds.getOrElse(selectedBaudIdx) { 9600 }
                val manager = getSystemService(Context.USB_SERVICE) as UsbManager
                if (!manager.hasPermission(t.device)) {
                    requestUsbPermission(t.device)
                    return
                }
                connectLink(
                    UsbSerialLink(
                        applicationContext,
                        prefs.baud,
                        t.device.vendorId,
                        t.device.productId,
                    )
                )
            }
            2, 3 -> {
                val t = target
                if (t is Target.Spp) connectLink(BtSppLink(t.address, t.name))
                else if (t is Target.Ble) {
                    prefs.bleAddress = t.address
                    connectLink(BleUartLink(applicationContext, t.address, t.name))
                } else tip("请先在右侧列表选一个蓝牙设备", error = true)
            }
        }
    }

    private fun requestUsbPermission(device: UsbDevice) {
        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        val pi = PendingIntent.getBroadcast(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.requestPermission(device, pi)
        tip("等待系统 USB 授权…")
    }

    private fun connectLink(link: OnStepLink) {
        stopScan()
        tip("正在连接 ${link.displayName} …")
        connecting = true

        lifecycleScope.launch {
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
                connectedLabel = ""
                val diag = if (transportIdx == 0) "\n${TcpLink.wifiDiag(applicationContext)}\n${wifiHint(err)}" else ""
                tip("连接失败：${friendlyErr(err)}$diag", error = true)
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

            if (probe != null) {
                connectedLabel = link.displayName
                tip("赤道仪应答：$probe")
                Toast.makeText(this@ConnectActivity, "已连接：${link.displayName}", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                val extra = if (transportIdx == 0) "\n${TcpLink.wifiDiag(applicationContext)}" else ""
                tip("链路已建立但赤道仪没有应答：请核对波特率 / 端口号 / 是否选错设备$extra", error = true)
            }
        }
    }

    private fun friendlyErr(err: String): String = when {
        err.contains("timeout", true) || err.contains("timed out", true) ->
            "连接超时（地址/网段不对，或手机没连到赤道仪的 WiFi）"
        err.contains("refused", true) ->
            "端口被拒绝（赤道仪该端口未开启，OnStep WiFi 默认 9999）"
        err.contains("unreachable", true) || err.contains("ENETUNREACH", true) ->
            "网络不可达（手机不在该 WiFi 网段）"
        err.contains("Failed to connect", true) ->
            "连不上（请检查 IP、端口与 WiFi 热点）"
        else -> err
    }

    private fun wifiHint(err: String): String = when {
        err.contains("timeout", true) || err.contains("Failed to connect", true) ->
            "提示：请确认手机已连接赤道仪热点，并可点击「填入当前 WiFi 网关」自动填入地址。"
        else -> ""
    }

    private fun wifiGateway(context: Context): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val net = TcpLink.wifiNetwork(cm) ?: return null
        val routes = cm.getLinkProperties(net)?.routes ?: return null
        val v4 = routes.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }
            ?: routes.firstOrNull { it.gateway is java.net.Inet4Address }
        return v4?.gateway?.hostAddress
    }

    private fun tip(s: String, error: Boolean = false) {
        tipText = s
        tipIsError = error
    }
}
