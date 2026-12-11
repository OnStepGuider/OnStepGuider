package com.beichen.guider.ui

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalParking
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RotateLeft
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenCard
import com.beichen.guider.ui.components.BeichenConfirmDialog
import com.beichen.guider.ui.components.BeichenKeypadDialog
import com.beichen.guider.ui.components.BeichenScreenCanvas
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenTopBar
import com.beichen.guider.ui.components.HoldActionButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.MetricTile
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.configureAstroWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

/**
 * 赤道仪控制中心（Compose 现代化版）。
 *
 * 完整保留全部 OnStep / OnStepX 固件协议与防卡顿策略（:GU 快速轮询、按需全量读回、坏指令黑名单），
 * 以「左侧导航栏 + 宽敞卡片工作区 + 内置数字键盘 + 底部指令日志条」呈现。
 */
class MountControlActivity : AppCompatActivity() {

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

    private enum class NavTab(val label: String, val sub: String, val icon: ImageVector) {
        SITE_STATUS("状态与站点", "位置 / 时间 / 速度", Icons.Rounded.MyLocation),
        MERIDIAN_LIMITS("中天与限位", "翻转 / 角度保护", Icons.Rounded.SyncAlt),
        HOME_PARK("零位与停放", "Home / Park", Icons.Rounded.Home),
        FOCUSER_ROTATOR("调焦与旋转", "电调焦 / 电旋转", Icons.Rounded.CenterFocusStrong),
    }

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

    // 站点与时间
    private var latInput by mutableStateOf("33.65")
    private var lonInput by mutableStateOf("-118.30")
    private var utcInput by mutableStateOf("-08")
    private var dateInput by mutableStateOf("")
    private var timeInput by mutableStateOf("")
    private var mountSiteSummary by mutableStateOf("赤道仪回读：尚未读取")
    private var locating by mutableStateOf(false)

    // GOTO 速度
    private var speedPreset by mutableIntStateOf(-1)
    private var speedNote by mutableStateOf("读取中…")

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

    // 日志与弹窗
    private val logs = mutableStateListOf("操作日志：这里显示每条指令的下发与回包")
    private var keypadReq by mutableStateOf<KeypadRequest?>(null)
    private var confirmReq by mutableStateOf<ConfirmRequest?>(null)

    private val deadCmds = HashMap<String, Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAstroWindow(keepScreenOn = true)
        BeichenThemeState.init(this)

        dateInput = dateText()
        timeInput = timeText()
        loadSiteFromPrefs()

        setContent {
            BeichenTheme {
                MountControlScreen()
            }
        }

        lifecycleScope.launch {
            refreshStatus(false)
            delay(800)
            refreshStatus(true)
        }
        startPoll()
    }

    // ------------------------------------------------------------------ Compose 主界面

    @Composable
    private fun MountControlScreen() {
        val c = Beichen.colors
        BeichenScreenCanvas {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BeichenTopBar(
                    title = "赤道仪控制中心",
                    subtitle = "ONSTEPX MOUNT CONTROL",
                    onBack = { finish() },
                    statusText = if (connected) "已连接 · v$gvn" else "未连接",
                    statusColor = if (connected) c.ok else c.danger,
                    statusPulsing = connected && slewing,
                    actions = {
                        BeichenButton(
                            text = "刷新全部",
                            icon = Icons.Rounded.Refresh,
                            variant = BeichenButtonVariant.Tonal,
                            height = 32.dp,
                            onClick = {
                                deadCmds.clear()
                                log("手动刷新：清空跳过列表，重试全部读回")
                                lifecycleScope.launch { refreshStatus(true) }
                            },
                        )
                    },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 左侧导航栏（紧凑高度 + 支持滚动，确保 360dp 横屏下 4 项与底部状态全部完整可见）
                    BeichenCard(
                        modifier = Modifier
                            .width(156.dp)
                            .fillMaxHeight(),
                        padding = PaddingValues(6.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            NavTab.entries.forEach { tab ->
                                val selected = tab == currentTab
                                val bg by animateColorAsState(
                                    if (selected) c.accentSoft else Color.Transparent,
                                    tween(160),
                                    label = "navBg",
                                )
                                val bd by animateColorAsState(
                                    if (selected) c.borderAccent else Color.Transparent,
                                    tween(160),
                                    label = "navBd",
                                )
                                val fg by animateColorAsState(
                                    if (selected) c.accent else c.textSecondary,
                                    tween(160),
                                    label = "navFg",
                                )
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { currentTab = tab },
                                    shape = RoundedCornerShape(10.dp),
                                    color = bg,
                                    border = BorderStroke(1.dp, bd),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = null,
                                            tint = fg,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Column {
                                            Text(
                                                text = tab.label,
                                                color = if (selected) c.textPrimary else c.textSecondary,
                                                fontSize = 11.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 1,
                                            )
                                            Text(
                                                text = tab.sub,
                                                color = c.textMuted,
                                                fontSize = 9.sp,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(2.dp))

                            // 左下角实时简要状态块
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = c.surfaceInput,
                                border = BorderStroke(1.dp, c.borderSubtle),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = if (tracking) "● 恒星跟踪中" else "○ 未跟踪",
                                        color = if (tracking) c.ok else c.textMuted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = when {
                                            slewing -> "GOTO 转动中…"
                                            parked -> "已停放（Parked）"
                                            errCode != 0 -> "错误码 $errCode"
                                            else -> "赤道仪待命"
                                        },
                                        color = if (errCode != 0) c.danger else c.textSecondary,
                                        fontSize = 9.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    // 右侧主工作区
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        AnimatedContent(
                            targetState = currentTab,
                            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
                            label = "mountTabContent",
                        ) { tab ->
                            when (tab) {
                                NavTab.SITE_STATUS -> SiteAndStatusTab()
                                NavTab.MERIDIAN_LIMITS -> MeridianAndLimitsTab()
                                NavTab.HOME_PARK -> HomeAndParkTab()
                                NavTab.FOCUSER_ROTATOR -> FocuserAndRotatorTab()
                            }
                        }
                    }
                }

                // 底部紧凑实时日志栏（2 行，等宽字体）
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = c.surface,
                    border = BorderStroke(1.dp, c.borderSubtle),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val tail = logs.takeLast(2)
                        tail.forEachIndexed { i, line ->
                            Text(
                                text = line,
                                color = if (i == tail.lastIndex) c.textPrimary else c.textMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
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

    // ------------------------------------------------------------------ Tab 1: 状态与站点

    @Composable
    private fun SiteAndStatusTab() {
        val c = Beichen.colors
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 左卡片：时间与位置（支持一键 GPS 校订）
            BeichenCard(
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SectionHeader(
                        title = "观测站点与时间",
                        subtitle = "经度按 OnStep 惯例：西经为正、东经为负",
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadValueField(
                            label = "纬度 (°)",
                            value = latInput,
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("纬度（度）", latInput) { latInput = it } },
                        )
                        KeypadValueField(
                            label = "经度 (° 西正东负)",
                            value = lonInput,
                            modifier = Modifier.weight(1f),
                            onClick = { openKeypad("经度（西正东负）", lonInput) { lonInput = it } },
                        )
                        KeypadValueField(
                            label = "UT1 偏移",
                            value = utcInput,
                            modifier = Modifier.weight(0.75f),
                            onClick = { openKeypad("UT1 偏移（如 -08）", utcInput, allowDecimal = false) { utcInput = it } },
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadValueField(
                            label = "日期 (MM/DD/YY)",
                            value = dateInput,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                openKeypad("日期 (MM/DD/YY)", dateInput, allowSign = false, allowDecimal = false, extraSymbol = "/") {
                                    dateInput = it
                                }
                            },
                        )
                        KeypadValueField(
                            label = "本地时间 (HH:MM:SS)",
                            value = timeInput,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                openKeypad("本地时间 (HH:MM:SS)", timeInput, allowSign = false, allowDecimal = false, extraSymbol = ":") {
                                    timeInput = it
                                }
                            },
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton(
                            text = if (locating) "正在 GPS 定位…" else "一键定位校订",
                            icon = Icons.Rounded.MyLocation,
                            variant = BeichenButtonVariant.Primary,
                            loading = locating,
                            modifier = Modifier.weight(1f),
                            onClick = { oneKeyCalibrate() },
                        )
                        BeichenButton(
                            text = "上传到赤道仪",
                            icon = Icons.Rounded.CloudUpload,
                            variant = BeichenButtonVariant.Tonal,
                            modifier = Modifier.weight(1f),
                            onClick = { uploadSite() },
                        )
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = c.surfaceInput,
                        border = BorderStroke(1.dp, c.borderSubtle),
                    ) {
                        Text(
                            text = mountSiteSummary,
                            color = c.textSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 15.sp,
                            modifier = Modifier.padding(9.dp),
                        )
                    }
                }
            }

            // 右卡片：实时遥测 + GOTO 速度档（可滚动且紧凑排布，360dp 屏高两块同时可见）
            Column(
                modifier = Modifier
                    .weight(0.98f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BeichenCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(10.dp),
                ) {
                    SectionHeader(title = "赤道仪实时遥测", subtitle = "固件 v$gvn · ${if (tracking) "跟踪中" else "未跟踪"} · ${if (errCode == 0) "无错误" else "错误 #$errCode"}")
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetricTile("赤经 RA", raText, modifier = Modifier.weight(1f))
                        MetricTile("赤纬 DEC", decText, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetricTile("高度 ALT", altText, modifier = Modifier.weight(1f))
                        MetricTile("方位 AZ", azText, modifier = Modifier.weight(1f))
                    }
                }

                BeichenCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(10.dp),
                ) {
                    SectionHeader(
                        title = "GOTO 转动速度",
                        subtitle = speedNote,
                        trailing = {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = null,
                                tint = c.accent,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                    )
                    Spacer(Modifier.height(7.dp))
                    BeichenSegmentedControl(
                        items = listOf("最快", "较快", "默认", "较慢", "最慢"),
                        selectedIndex = (speedPreset - 1).coerceIn(-1, 4),
                        onSelect = { idx -> setSpeed((idx + 1).toString()) },
                        height = 34.dp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "倍率 200% / 150% / 100% / 75% / 50%（:SX93,n#）",
                        color = c.textMuted,
                        fontSize = 9.sp,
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
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_LOCATION,
            )
            toast("授予手机定位权限后，再按一次「一键定位校订」")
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

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION && hasLocationPermission()) toast("定位权限已授予，请再按一次「一键定位校订」")
    }

    @Suppress("MissingPermission")
    private suspend fun currentLocation(): Location? {
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return null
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
        val lonEast = loc.longitude
        val lonForMount = -lonEast

        latInput = String.format(Locale.US, "%.5f", lat)
        lonInput = String.format(Locale.US, "%.5f", lonForMount)
        dateInput = dateText()
        timeInput = timeText()
        val offH = -java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3_600_000.0
        utcInput = if (offH >= 0) String.format(Locale.US, "+%02d", offH.toInt())
        else String.format(Locale.US, "%03d", offH.toInt())

        log(
            String.format(
                Locale.US,
                "定位：%.5f° / %.5f°（赤道仪口径 %.5f°），精度 %.0f m",
                lat, lonEast, lonForMount, loc.accuracy,
            )
        )

        if (!guard()) return
        log("一键校订：正在下发 5 条指令（纬度/经度/UT1/日期/时间）…")
        saveSiteToPrefs(latInput, lonInput, utcInput)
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
            mountSiteSummary = "赤道仪回读：纬度 ${gLat ?: "—"}  经度 ${gLon ?: "—"}\nUT1 ${gUtc ?: "—"}  时间 ${gTime ?: "—"}  日期 ${gDate ?: "—"}"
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
        val lat = latInput.trim()
        val lon = lonInput.trim()
        val utc = utcInput.trim()
        val date = dateInput.trim()
        val time = timeInput.trim()
        if (lat.isEmpty() || lon.isEmpty() || utc.isEmpty()) {
            toast("纬度 / 经度 / UT1 偏移不能为空")
            return
        }
        if (!guard()) return
        log("上传站点：正在下发 5 条指令…")
        saveSiteToPrefs(lat, lon, utc)
        lifecycleScope.launch {
            val list = listOf(":St$lat", ":Sg$lon", ":SG$utc", ":SC$date", ":SL$time")
            for ((i, c) in list.withIndex()) {
                runCatching { Core.client.fire(c) }
                if (i < list.size - 1) delay(60)
            }
            log("上传站点：5 条已写出，正在回读校验…")
            delay(400)
            val gLat = cmdOrNull(":Gt")
            val gLon = cmdOrNull(":Gg")
            val gUtc = cmdOrNull(":GG")
            val gDate = cmdOrNull(":GC")
            val gTime = cmdOrNull(":GL")
            mountSiteSummary = "赤道仪回读：纬度 ${gLat ?: "—"}  经度 ${gLon ?: "—"}\nUT1 ${gUtc ?: "—"}  时间 ${gTime ?: "—"}  日期 ${gDate ?: "—"}"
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
            prefs().edit().putInt("mflip_pause", if (on) 1 else 0).apply()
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
        lifecycleScope.launch {
            while (isActive) {
                refreshStatus(false)
                delay(2500)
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

    private fun prefs() = getSharedPreferences("guider_prefs", MODE_PRIVATE)

    private fun loadSiteFromPrefs() {
        val p = prefs()
        latInput = p.getString("site_lat", "33.65") ?: "33.65"
        lonInput = p.getString("site_lon", "-118.30") ?: "-118.30"
        utcInput = p.getString("site_utc", "-08") ?: "-08"
        flipPause = when (p.getInt("mflip_pause", -1)) {
            1 -> true
            0 -> false
            else -> null
        }
    }

    private fun saveSiteToPrefs(lat: String, lon: String, utc: String) {
        prefs().edit().putString("site_lat", lat).putString("site_lon", lon).putString("site_utc", utc).apply()
    }

    private fun log(s: String) {
        logs.add(s)
        while (logs.size > 40) logs.removeAt(0)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    companion object {
        private const val REQ_LOCATION = 9001
    }
}
