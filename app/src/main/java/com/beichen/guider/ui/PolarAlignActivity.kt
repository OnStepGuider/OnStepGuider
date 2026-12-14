package com.beichen.guider.ui

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.polar.CatalogPlateSolver
import com.beichen.guider.polar.DemoPlateSolver
import com.beichen.guider.polar.PolarAlignController
import com.beichen.guider.polar.PolarAlignSolver
import com.beichen.guider.polar.StarCatalogManager
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 三点极轴对准独立页面。
 * 独立 Activity 而非第五个主 tab，避免扰动现有四页横滑舞台与导星/赤道仪/星图的共享状态。
 * 通过 [Core.client] 进程单例复用已建立的赤道仪连接。
 */
class PolarAlignActivity : AppCompatActivity() {

    private val stateFlow = MutableStateFlow(PolarAlignController.State())
    private val logsFlow = MutableStateFlow<List<String>>(emptyList())
    /** 星表在 IO 线程加载，加载完成前 UI 显示进度，不阻塞 onCreate（避免模拟器 ANR） */
    private val catalogReadyFlow = MutableStateFlow(false)
    private lateinit var controller: PolarAlignController
    private var isDemo = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(this)
        val prefs = Prefs(this)
        isDemo = Core.client.demoMode
        // 演示模式用合成解析器跑通全流程；真实模式用内置亮星表的三角形匹配解析器。
        // 星表已打进 assets（开箱即用），用户也可通过右上角云图标安装更深的自定义星表覆盖。
        val solver: com.beichen.guider.polar.PlateSolver
        if (!isDemo) {
            // 关键：星表 11.7 万行的解析放到 IO 线程。之前同步解析阻塞主线程 >5s，
            // 模拟器打开本页必现 ANR，用户看到的就是"卡顿然后闪退"。
            lifecycleScope.launch(Dispatchers.IO) {
                CatalogPlateSolver.prepare(applicationContext)
                catalogReadyFlow.value = CatalogPlateSolver.isReady
            }
            solver = CatalogPlateSolver()
        } else {
            catalogReadyFlow.value = true
            solver = DemoPlateSolver()
        }
        com.beichen.guider.ui.LimitAlarm.init(this)
        controller = PolarAlignController(
            client = Core.client,
            plateSolver = solver,
            scope = lifecycleScope,
            onState = { stateFlow.value = it },
            onLog = { msg -> logsFlow.value = (logsFlow.value + msg).takeLast(40) },
            onLimitTriggered = { reason -> com.beichen.guider.ui.LimitAlarm.trigger(reason) },
        ).apply {
            // 站点经纬度由控制器在 start 时从赤道仪 :Gt/:Gg 读取并覆盖（演示模式用默认值）
            latitudeDeg = 30.0
            longitudeDeg = 118.7
            focalMm = prefs.focalMm.takeIf { it > 0 } ?: 400.0
            pixelUm = prefs.pixelUm.takeIf { it > 0 } ?: 3.75
            exposureMs = prefs.exposureMs.takeIf { it > 0 } ?: 1000
        }

        setContent {
            BeichenTheme(nightRed = BeichenThemeState.nightRed) {
                PolarAlignScreen(
                    controller = controller,
                    stateFlow = stateFlow,
                    logsFlow = logsFlow,
                    catalogReadyFlow = catalogReadyFlow,
                    isDemo = isDemo,
                    onBack = { finish() },
                )
            }
        }
    }

    override fun onDestroy() {
        if (::controller.isInitialized) controller.stop()
        super.onDestroy()
    }
}

@Composable
private fun PolarAlignScreen(
    controller: PolarAlignController,
    stateFlow: StateFlow<PolarAlignController.State>,
    logsFlow: StateFlow<List<String>>,
    catalogReadyFlow: MutableStateFlow<Boolean>,
    isDemo: Boolean,
    onBack: () -> Unit,
) {
    val c = Beichen.colors
    val state by stateFlow.collectAsState()
    val logs by logsFlow.collectAsState()
    val catalogReady by catalogReadyFlow.collectAsState()

    var raText by remember { mutableStateOf("120.0") }
    var decText by remember { mutableStateOf("+55.0") }
    var spacingText by remember { mutableStateOf("15") }
    var exposureText by remember { mutableStateOf((controller.exposureMs / 1000.0).toString()) }
    var azText by remember { mutableStateOf("180.0") }
    var altText by remember { mutableStateOf("45.0") }
    var showHelp by remember { mutableStateOf(true) }
    var showStartWarning by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun beginMeasurement() {
        controller.pointSpacingDeg = spacingText.toDoubleOrNull()?.coerceIn(5.0, 40.0) ?: 15.0
        applyExposure(context, exposureText) { ms -> controller.exposureMs = ms }
        val ra = raText.toDoubleOrNull() ?: 120.0
        val dec = decText.toDoubleOrNull()?.coerceIn(-89.0, 89.0) ?: 55.0
        controller.start(ra, dec)
    }
    var showCatalog by remember { mutableStateOf(false) }
    var catalogUrl by remember { mutableStateOf(StarCatalogManager.lastUsedUrl) }
    var catalogState by remember { mutableStateOf(StarCatalogManager.state(context)) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(-1) }
    var dlMessage by remember { mutableStateOf("") }

    DisposableEffect(Unit) { onDispose { controller.stop() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bgDeep)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "返回", tint = c.textPrimary)
            }
            Text("三点极轴对准", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
            Spacer(Modifier.weight(1f))
            if (isDemo) {
                Text("演示模式", fontSize = 12.sp, color = c.accent)
                Spacer(Modifier.width(8.dp))
            }
            IconButton(onClick = {
                catalogState = StarCatalogManager.state(context)
                catalogUrl = StarCatalogManager.lastUsedUrl
                dlMessage = ""
                showCatalog = true
            }) {
                Icon(
                    Icons.Rounded.CloudDownload,
                    contentDescription = "星表下载",
                    tint = if (catalogState.installed) c.ok else c.accent,
                )
            }
        }

        if (showHelp) InfoCard(onClose = { showHelp = false })

        if (!isDemo && !catalogReady) {
            Text("星表加载中（11.7 万颗，后台解析）…", fontSize = 12.sp, color = c.accent)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
        }

        SectionHeader(title = "起始天区（靠近天极、高度 ≥15°）")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("RA（°）", raText, Modifier.weight(1f)) { raText = it }
            NumberField("Dec（°）", decText, Modifier.weight(1f)) { decText = it }
            NumberField("间隔（°）", spacingText, Modifier.weight(1f)) { spacingText = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("曝光（秒）", exposureText, Modifier.weight(1f)) { exposureText = it }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BeichenButton(
                text = "开始三点测量",
                onClick = { showStartWarning = true },
                icon = Icons.Rounded.Explore,
                variant = BeichenButtonVariant.Primary,
                modifier = Modifier.weight(1f),
                enabled = state.phase != PolarAlignController.Phase.MEASURING && catalogReady,
            )
            BeichenButton(
                text = "停止",
                onClick = { controller.stop() },
                icon = Icons.Rounded.Close,
                variant = BeichenButtonVariant.Danger,
                enabled = state.phase == PolarAlignController.Phase.MEASURING ||
                    state.phase == PolarAlignController.Phase.CORRECTING,
            )
        }

        Text(
            "测量期间会自动关闭赤道仪跟踪、并在每次 Goto 前等相机曝光结束，避免拖影；完成后自动恢复跟踪。",
            fontSize = 11.sp, color = c.textMuted, lineHeight = 16.sp,
        )

        BeichenButton(
            text = "我已结束极轴对齐工作，恢复追踪",
            onClick = {
                controller.finishAndRestoreTracking { msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    onBack()
                }
            },
            icon = Icons.Rounded.CheckCircle,
            variant = BeichenButtonVariant.Tonal,
            modifier = Modifier.fillMaxWidth(),
        )

        SectionHeader(title = "自由选天区（按方位角/高度角 Goto）")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("方位角 Az（°）", azText, Modifier.weight(1f)) { azText = it }
            NumberField("高度角 Alt（°）", altText, Modifier.weight(1f)) { altText = it }
        }
        BeichenButton(
            text = "Goto 到该天区",
            onClick = {
                val az = azText.toDoubleOrNull()?.let { ((it % 360) + 360) % 360 } ?: 180.0
                val alt = altText.toDoubleOrNull()?.coerceIn(-30.0, 90.0) ?: 45.0
                controller.gotoAltAz(az, alt)
            },
            icon = Icons.Rounded.Explore,
            variant = BeichenButtonVariant.Tonal,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.phase != PolarAlignController.Phase.MEASURING,
        )
        Text(
            "方位角：0=北 90=东 180=南 270=西。会先换算成赤道坐标再 Goto（GEM 赤道仪只认 RA/Dec）。",
            fontSize = 11.sp, color = c.textMuted, lineHeight = 16.sp,
        )

        if (state.phase == PolarAlignController.Phase.MEASURING) ProgressCard(state)

        if (state.phase == PolarAlignController.Phase.ERROR) {
            Text(
                state.message,
                color = c.danger,
                fontSize = 14.sp,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
        }

        state.result?.let { result -> ResultCard(result, state.phase, state.liveError) }

        if (state.phase == PolarAlignController.Phase.RESULT ||
            state.phase == PolarAlignController.Phase.CORRECTING) {
            BeichenButton(
                text = if (state.phase == PolarAlignController.Phase.CORRECTING) "刷新中…（实时误差）" else "进入调整模式（实时刷新）",
                onClick = { controller.startCorrection() },
                icon = Icons.Rounded.Refresh,
                variant = BeichenButtonVariant.Tonal,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isDemo) DemoAdjustCard(controller)
        }

        SectionHeader(title = "过程日志")
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(c.surface).padding(12.dp),
        ) {
            if (logs.isEmpty()) {
                Text("尚无日志", fontSize = 12.sp, color = c.textMuted)
            } else {
                logs.takeLast(12).forEach { Text(it, fontSize = 12.sp, color = c.textSecondary) }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showStartWarning) {
        AlertDialog(
            onDismissRequest = { showStartWarning = false },
            containerColor = c.surface,
            title = {
                Text("警告", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.danger)
            },
            text = {
                Text(
                    "警告：使用此功能期间，会导致赤道仪暂时停止追踪。",
                    fontSize = 15.sp, lineHeight = 22.sp, color = c.textPrimary,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showStartWarning = false
                    beginMeasurement()
                }) { Text("我知道了，开始测量") }
            },
            dismissButton = {
                TextButton(onClick = { showStartWarning = false }) { Text("取消") }
            },
        )
    }

    if (showCatalog) {
        CatalogDialog(
            context = context,
            url = catalogUrl,
            onUrlChange = { catalogUrl = it },
            state = catalogState,
            downloading = downloading,
            progress = progress,
            message = dlMessage,
            onDownload = {
                downloading = true
                dlMessage = ""
                progress = -1
                scope.launch {
                    val result = StarCatalogManager.download(context, catalogUrl) { progress = it }
                    downloading = false
                    dlMessage = result.message
                    catalogState = StarCatalogManager.state(context)
                    if (result.ok) {
                        com.beichen.guider.polar.CatalogPlateSolver.resetCache()
                        catalogReadyFlow.value = false
                        if (!isDemo) scope.launch(Dispatchers.IO) {
                            com.beichen.guider.polar.CatalogPlateSolver.prepare(context)
                            catalogReadyFlow.value = com.beichen.guider.polar.CatalogPlateSolver.isReady
                        }
                    }
                }
            },
            onDelete = {
                StarCatalogManager.delete(context)
                catalogState = StarCatalogManager.state(context)
                com.beichen.guider.polar.CatalogPlateSolver.resetCache()
                catalogReadyFlow.value = false
                if (!isDemo) scope.launch(Dispatchers.IO) {
                    com.beichen.guider.polar.CatalogPlateSolver.prepare(context)
                    catalogReadyFlow.value = com.beichen.guider.polar.CatalogPlateSolver.isReady
                }
                dlMessage = "已删除本地星表，恢复使用内置亮星表"
            },
            onDismiss = { if (!downloading) showCatalog = false },
        )
    }
}

@Composable
private fun CatalogDialog(
    context: Context,
    url: String,
    onUrlChange: (String) -> Unit,
    state: StarCatalogManager.CatalogState,
    downloading: Boolean,
    progress: Int,
    message: String,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Beichen.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CloudDownload, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("星表数据", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "App 已内置 mag≤9 亮星表（约 11.7 万颗），真实解析开箱即用，无需下载。"
                        + "如需更深星表（暗星更多、小视场更稳），可在此填入直链下载覆盖。下载后保存在 App 私有目录，离线复用。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = c.textSecondary,
                )
                // 当前状态
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(c.surfaceElevated).padding(10.dp),
                ) {
                    Text(
                        if (state.installed) "已安装 · ${StarCatalogManager.formatSize(state.bytes)}" else "未安装",
                        fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        color = if (state.installed) c.ok else c.textMuted,
                    )
                    Text(
                        state.file.absolutePath,
                        fontSize = 11.sp, color = c.textMuted,
                    )
                }
                OutlinedTextField(
                    value = url,
                    onValueChange = onUrlChange,
                    label = { Text("星表下载地址（直链）", fontSize = 12.sp) },
                    singleLine = true,
                    enabled = !downloading,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = c.textPrimary),
                )
                if (downloading) {
                    if (progress >= 0) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = c.accent,
                        )
                        Text("下载中 $progress%", fontSize = 12.sp, color = c.textSecondary)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
                        Text("连接中…", fontSize = 12.sp, color = c.textSecondary)
                    }
                }
                if (message.isNotEmpty()) {
                    Text(message, fontSize = 12.sp, color = c.textSecondary)
                }
                Text(
                    "提示：拿到星表地址后填入上方输入框再点下载；也可由开发者把地址写死为默认值，打开即预填。",
                    fontSize = 11.sp, color = c.textMuted, lineHeight = 16.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDownload, enabled = !downloading && url.isNotBlank()) {
                Text(if (downloading) "下载中…" else "下载")
            }
        },
        dismissButton = {
            Row {
                if (state.installed && !downloading) {
                    TextButton(onClick = onDelete) { Text("删除", color = c.danger) }
                }
                TextButton(onClick = onDismiss, enabled = !downloading) { Text("关闭") }
            }
        },
    )
}

@Composable
private fun InfoCard(onClose: () -> Unit) {
    val c = Beichen.colors
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp), tint = c.accent)
            Spacer(Modifier.width(8.dp))
            Text("原理", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = c.textSecondary)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "赤道仪绕极轴旋转时，星点会在天球上画圆；三点即可反解极轴指向。" +
                "沿赤经轴每隔 15° 拍三张并解析，拟合出极轴与理论天极的高度/方位误差，" +
                "再按提示拧高度/方位螺丝，直到误差 <1′。真实模式用内置亮星表做恒星识别（开箱即用）；" +
                "演示模式用合成数据跑通流程，不接相机。",
            fontSize = 13.sp, lineHeight = 19.sp, color = c.textSecondary,
        )
    }
}

@Composable
private fun ProgressCard(state: PolarAlignController.State) {
    val c = Beichen.colors
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(14.dp),
    ) {
        Text(state.message, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.textPrimary)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (i in 1..3) {
                val done = i <= state.step
                Box(
                    modifier = Modifier.size(36.dp).clip(CircleShape)
                        .background(if (done) c.accentFill else c.surfaceElevated),
                    contentAlignment = Alignment.Center,
                ) {
                    if (done) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(20.dp))
                    } else {
                        Text("$i", color = c.textSecondary, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultCard(
    result: PolarAlignSolver.Result,
    phase: PolarAlignController.Phase,
    live: PolarAlignSolver.Result?,
) {
    val c = Beichen.colors
    val shown = live ?: result
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(16.dp),
    ) {
        Text(
            if (phase == PolarAlignController.Phase.CORRECTING) "实时误差" else "测量结果",
            fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.textPrimary,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricBox("总误差", "%.1f′".format(shown.totalErrorArcmin), Modifier.weight(1f))
            MetricBox("高度", "%+.1f′".format(shown.altitudeErrorArcmin), Modifier.weight(1f))
            MetricBox("方位", "%+.1f′".format(shown.azimuthErrorArcmin), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Text(shown.advice(), fontSize = 13.sp, lineHeight = 20.sp, color = c.textPrimary)
        Spacer(Modifier.height(8.dp))
        Text(
            "拟合质量：%.0f%%（极轴 RA %.1f° Dec %.1f°）".format(
                shown.quality * 100, shown.poleRaDeg, shown.poleDecDeg),
            fontSize = 12.sp, color = c.textMuted,
        )
    }
}

@Composable
private fun MetricBox(label: String, value: String, modifier: Modifier = Modifier) {
    val c = Beichen.colors
    Column(
        modifier = modifier.clip(RoundedCornerShape(10.dp))
            .background(c.surfaceElevated).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.accent)
        Text(label, fontSize = 12.sp, color = c.textMuted)
    }
}

@Composable
private fun DemoAdjustCard(controller: PolarAlignController) {
    val c = Beichen.colors
    var alt by remember { mutableStateOf("12") }
    var az by remember { mutableStateOf("8") }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(14.dp),
    ) {
        Text("演示：模拟拧螺丝", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
        Spacer(Modifier.height(4.dp))
        Text("输入新的注入误差点「应用」，观察误差是否跟随变化", fontSize = 12.sp, color = c.textMuted)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("高度误差（′）", alt, Modifier.weight(1f)) { alt = it }
            NumberField("方位误差（′）", az, Modifier.weight(1f)) { az = it }
        }
        Spacer(Modifier.height(8.dp))
        BeichenButton(
            text = "应用到演示",
            onClick = { controller.demoSetError(alt.toDoubleOrNull() ?: 12.0, az.toDoubleOrNull() ?: 8.0) },
            icon = Icons.Rounded.Tune,
            variant = BeichenButtonVariant.Tonal,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 应用曝光设置：写入 Prefs、更新 UVC/手机相机的出帧间隔，并把真实硬件曝光下发给天文相机。
 * @param onMs 回传实际采用的毫秒值，供控制器判断「Goto 前是否要等曝光」
 */
private fun applyExposure(context: Context, secondsText: String, onMs: (Int) -> Unit) {
    val sec = secondsText.toDoubleOrNull()?.coerceIn(0.1, 60.0) ?: 1.0
    val ms = (sec * 1000).toInt().coerceIn(100, 60_000)
    val prefs = Prefs(context)
    prefs.exposureMs = ms
    com.beichen.guider.camera.FrameHub.configureGap(ms)
    com.beichen.guider.camera.FrameHub.expectedFrameGapMs = ms
    // 天文相机走真实硬件曝光；UVC/手机相机只按上面的出帧间隔节流（其 SDK 无曝光接口）
    Thread { runCatching { Core.astroCam?.updateExposureMs(ms) } }.start()
    onMs(ms)
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    val c = Beichen.colors
    Column(modifier) {
        Text(label, fontSize = 12.sp, color = c.textMuted)
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
