package com.beichen.guider.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.Navigation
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.FrameRender
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.sky.SkyMath
import com.beichen.guider.polar.CatalogPlateSolver
import com.beichen.guider.polar.DemoPlateSolver
import com.beichen.guider.polar.PolarAlignController
import com.beichen.guider.polar.PolarAlignSolver
import com.beichen.guider.polar.PolarAngleFormat
import com.beichen.guider.polar.PolarCorrectionGeometry
import com.beichen.guider.polar.PolarSample
import com.beichen.guider.polar.PolarSamplePhase
import com.beichen.guider.polar.PolarSampleSession
import com.beichen.guider.polar.PlateSolveMath
import com.beichen.guider.polar.StarCatalogManager
import com.beichen.guider.polar.adviceFor
import com.beichen.guider.polar.adviceText
import com.beichen.guider.polar.diagnosePolarFailure
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.KeypadInput
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    /** 赤道仪当前指向（双坐标系）：赤经°/赤纬° + 高度°/方位°。null=未读到 */
    data class CurrentPointing(
        val raHours: Double, val decDeg: Double, val altDeg: Double, val azDeg: Double,
    )
    private val pointingFlow = MutableStateFlow<CurrentPointing?>(null)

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

        // 相机来源：主相机（PTP）已连接则用它拍摄星点做 plate solve，
        // 否则退回导星相机/演示模式的 FrameHub 帧。
        val ptp = Core.sharedPtp
        if (!isDemo && ptp != null && ptp.isConnected) {
            controller.frameProviderName = "主相机 · ${ptp.info?.model ?: "PTP"}"
            controller.frameProvider = { captureFrameWithPtp(ptp) }
            logsFlow.value = logsFlow.value + "相机来源：主相机（PTP）。每次解析会拍一张并回传。"
        } else {
            controller.frameProviderName = if (isDemo) "演示星场" else "导星相机"
        }

        // 双坐标系「当前指向」后台轮询：读赤道仪自己的 :GR/:GD/:GA/:GZ，
        // 全部走 safeCmd，断链/超时只记日志不抛异常，避免把本页带崩。
        lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    val gr = Core.client.safeCmd(MountCmd.GET_RA, 1500)
                    val gd = Core.client.safeCmd(MountCmd.GET_DEC, 1500)
                    val ga = Core.client.safeCmd(":GA", 1500)
                    val gz = Core.client.safeCmd(":GZ", 1500)
                    val raH = gr?.let { MountCmd.parseRa(it) }
                    val dec = gd?.let { MountCmd.parseDec(it) }
                    val alt = ga?.let { MountCmd.parseDec(it) }   // :GA 也是 ±DD*MM:SS
                    val az = gz?.let { runCatching { it.trim().trimEnd('#').toDoubleOrNull() }.getOrNull() }
                    if (raH != null && dec != null) {
                        // 优先用固件回报的高度/方位；:GZ 解析不到时用站点+恒星时兜底算 Alt/Az
                        val (calcAlt, calcAz) = SkyMath.altAz(raH * 15.0, dec,
                            SkyMath.localSiderealHours(System.currentTimeMillis(), controller.longitudeDeg),
                            controller.latitudeDeg)
                        pointingFlow.value = CurrentPointing(raH, dec, alt ?: calcAlt, az ?: calcAz)
                    }
                } catch (e: Exception) {
                    // 轮询容错：赤道仪没连上或正在 GOTO 时不刷新，保留上次读数
                }
                kotlinx.coroutines.delay(1200)
            }
        }

        setContent {
            BeichenTheme(nightRed = BeichenThemeState.nightRed) {
                PolarAlignScreen(
                    controller = controller,
                    stateFlow = stateFlow,
                    logsFlow = logsFlow,
                    catalogReadyFlow = catalogReadyFlow,
                    pointingFlow = pointingFlow,
                    isDemo = isDemo,
                    onBack = { finish() },
                )
            }
        }
    }

    /**
     * 主相机（PTP）拍摄一帧并转成灰度图，供三点极轴 plate solve 使用。
     * 流程：触发拍一张（下传到手机）→ 取回原片 JPEG → 解码缩放到约 640 宽 → 灰度化。
     * 曝光时长取三点页配置的 exposureMs（与导星设置一致）；失败返回 null 由控制器兜底。
     */
    private suspend fun captureFrameWithPtp(ptp: com.beichen.guider.link.PtpCameraLink): com.beichen.guider.camera.FrameHub.Frame? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                if (!ptp.isConnected) return@runCatching null
                val expSec = (controller.exposureMs.coerceAtLeast(100) / 1000.0)
                    .coerceIn(0.1, com.beichen.guider.link.PtpCameraLink.MAX_BULB_EXPOSURE_SEC)
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    logsFlow.value = logsFlow.value + "主相机拍摄中（${expSec}s）…"
                }
                val resp = ptp.captureTo(com.beichen.guider.link.PtpCameraLink.StorageTarget.PHONE, exposureSec = expSec)
                if (!resp.ok) {
                    withContext(kotlinx.coroutines.Dispatchers.Main) {
                        logsFlow.value = logsFlow.value + "主相机拍摄失败（返回 ${resp.code}）"
                    }
                    return@runCatching null
                }
                val jpeg = ptp.latestPhotoBytes() ?: ptp.latestThumbBytes() ?: return@runCatching null
                val bmp = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@runCatching null
                // 缩放到最长边约 960，控制 plate solve 计算量（星点识别不需要原始高分辨率）
                val maxSide = 960
                val scale = minOf(maxSide.toFloat() / bmp.width, maxSide.toFloat() / bmp.height, 1f)
                val w = maxOf(64, (bmp.width * scale).toInt())
                val h = maxOf(64, (bmp.height * scale).toInt())
                val small = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
                val argb = IntArray(w * h)
                small.getPixels(argb, 0, w, 0, 0, w, h)
                val luma = ByteArray(w * h)
                for (i in argb.indices) {
                    val px = argb[i]
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    luma[i] = ((r * 299 + g * 587 + b * 114) / 1000).toByte()
                }
                bmp.recycle()
                small.recycle()
                com.beichen.guider.camera.FrameHub.Frame(
                    data = luma, width = w, height = h,
                    timestampMs = System.currentTimeMillis(),
                    seq = System.currentTimeMillis(),
                )
            }.getOrNull()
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
    pointingFlow: StateFlow<PolarAlignActivity.CurrentPointing?>,
    isDemo: Boolean,
    onBack: () -> Unit,
) {
    val c = Beichen.colors
    val state by stateFlow.collectAsState()
    val logs by logsFlow.collectAsState()
    val catalogReady by catalogReadyFlow.collectAsState()
    val pointing by pointingFlow.collectAsState()
    val samples by controller.sampleSession.samples.collectAsState()

    // 靛空台（Indigo Observatory）三点极轴参数体系：起点=赤道仪当前指向，不再手填 RA/Dec
    var spacingText by remember { mutableStateOf("15") }          // 目标距离（沿赤经轴每次转多少度）
    var moveRateText by remember { mutableStateOf("3") }          // 赤道仪移动速率（°/s，展示/记录用）
    var exposureText by remember { mutableStateOf((controller.exposureMs / 1000.0).toString()) }
    var toleranceText by remember { mutableStateOf(controller.toleranceArcMin.toString()) }
    var refractedPole by remember { mutableStateOf(!controller.correctForRefraction) }
    var latText by remember { mutableStateOf(controller.latitudeDeg.toString()) }
    var lonText by remember { mutableStateOf(controller.longitudeDeg.toString()) }
    var pressureText by remember { mutableStateOf("1013.25") }
    var tempText by remember { mutableStateOf("15") }
    var binText by remember { mutableStateOf(controller.bin.toString()) }
    var showParams by remember { mutableStateOf(false) }          // 靛空台「参数」折叠面板
    var azText by remember { mutableStateOf("180.0") }
    var altText by remember { mutableStateOf("45.0") }
    var showHelp by remember { mutableStateOf(true) }
    var showStartWarning by remember { mutableStateOf(false) }
    var showNoCameraDialog by remember { mutableStateOf(false) }
    var showNoPointingDialog by remember { mutableStateOf(false) }

    // 相机画面：轮询 FrameHub 最新帧（plate solve 用的就是这一帧），在后台线程转 Bitmap。
    // 不占用 FrameHub.onNewFrame 回调，避免干扰导星页的渲染订阅。
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var cameraSeq by remember { mutableStateOf(-1L) }
    var cameraFresh by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        var lastSeq = -1L
        while (true) {
            val f = FrameHub.latest
            cameraFresh = FrameHub.isCameraFresh()
            if (f != null && f.seq != lastSeq) {
                lastSeq = f.seq
                val bmp = withContext(Dispatchers.IO) {
                    runCatching { FrameRender.toBitmap(f) }.getOrNull()
                }
                if (bmp != null) {
                    previewBitmap = bmp
                    cameraSeq = f.seq
                }
            }
            delay(250)
        }
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun beginMeasurement() {
        // 真实模式下没有相机帧就没法 plate solve：旧代码会拿全黑图解析、必然失败且报错含糊。
        // 这里明确拦截并提示用户先去导星页打开相机，而不是静默跑飞。
        if (!isDemo && FrameHub.latest == null && controller.frameProvider == null) {
            showNoCameraDialog = true
            return
        }
        // 靛空台：起点 = 赤道仪当前指向（用户不必手填天区）。
        // 当前指向由后台轮询 :GR/:GD 得到（演示模式由 DemoHarness 提供）。
        val cur = pointing
        if (cur == null) {
            showNoPointingDialog = true
            return
        }
        controller.pointSpacingDeg = spacingText.toDoubleOrNull()?.coerceIn(5.0, 40.0) ?: 15.0
        applyExposure(context, exposureText) { ms -> controller.exposureMs = ms }
        controller.toleranceArcMin = toleranceText.toDoubleOrNull()?.coerceIn(0.0, 30.0) ?: 1.0
        controller.correctForRefraction = !refractedPole
        controller.bin = binText.toIntOrNull()?.coerceIn(1, 4) ?: 1
        // 站点：参数面板手填值优先（靛空台允许手填站点），否则用 controller 已读到的值
        latText.toDoubleOrNull()?.let { if (it in -90.0..90.0) controller.latitudeDeg = it }
        lonText.toDoubleOrNull()?.let { if (it in -180.0..180.0) controller.longitudeDeg = it }
        // 大气折射：温度/气压进 RefractionParams（演示模式控制器内部会切 GEOMETRIC）
        val pressure = pressureText.toDoubleOrNull()?.coerceIn(0.0, 10000.0) ?: 1013.25
        val temperature = tempText.toDoubleOrNull()?.coerceIn(-50.0, 60.0) ?: 15.0
        controller.refractionParams = com.beichen.guider.polar.NinaAstro.RefractionParams(
            pressureHPa = pressure, temperatureC = temperature,
        )
        // 赤经小时 → 度，作为三点测量的第一点（从赤道仪零位/当前指向开始）
        val startRaDeg = ((cur.raHours * 15.0) % 360.0 + 360.0) % 360.0
        controller.start(startRaDeg, cur.decDeg)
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
            Spacer(Modifier.width(8.dp))
            Text(controller.frameProviderName, fontSize = 11.sp, color = c.ok, maxLines = 1)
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

        CameraPreviewCard(
            bitmap = previewBitmap, seq = cameraSeq, fresh = cameraFresh, isDemo = isDemo,
            geometry = state.geometry,
        )

        SampleSlotsCard(samples = samples)

        CurrentPointingCard(pointing = pointing)

        if (!isDemo && !catalogReady) {
            Text("星表加载中（11.7 万颗，后台解析）…", fontSize = 12.sp, color = c.accent)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
        }

        // 靛空台：起点 = 赤道仪当前指向（上面「当前指向」卡片实时显示），无需手填天区
        SectionHeader(title = "三点极轴参数")
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(c.surface).padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Navigation, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("测量起点：赤道仪当前指向", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c.textPrimary)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "从当前视场拍第 1 点，随后沿赤经轴每次转过「目标距离」拍第 2、3 点。" +
                    "赤经按天文格式（时分秒）显示，当前指向见上卡片。",
                fontSize = 11.sp, lineHeight = 16.sp, color = c.textMuted,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KeypadInput("目标距离（°）", spacingText, Modifier.weight(1f)) { spacingText = it }
                KeypadInput("曝光（秒）", exposureText, Modifier.weight(1f)) { exposureText = it }
                KeypadInput("容差（′）", toleranceText, Modifier.weight(1f)) { toleranceText = it }
            }
        }

        // 靛空台「参数」折叠面板：站点与环境 / 光学 / 赤道仪轴 / 解算
        TextButton(onClick = { showParams = !showParams }, modifier = Modifier.fillMaxWidth()) {
            Text("参数（站点 / 光学 / 解算）", modifier = Modifier.weight(1f), color = c.textPrimary)
            Icon(
                if (showParams) Icons.Rounded.Close else Icons.Rounded.Tune,
                contentDescription = null,
                tint = c.textSecondary,
            )
        }
        if (showParams) {
            Column(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(c.surface).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("站点与环境", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.accent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KeypadInput("纬度（°）", latText, Modifier.weight(1f)) { latText = it }
                    KeypadInput("经度（°）", lonText, Modifier.weight(1f)) { lonText = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KeypadInput("气压（hPa）", pressureText, Modifier.weight(1f)) { pressureText = it }
                    KeypadInput("温度（℃）", tempText, Modifier.weight(1f)) { tempText = it }
                }
                Spacer(Modifier.height(2.dp))
                Text("光学", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KeypadInput("检星合并 bin", binText, Modifier.weight(1f)) { binText = it }
                    KeypadInput("移动速率（°/s）", moveRateText, Modifier.weight(1f)) { moveRateText = it }
                }
                Spacer(Modifier.height(2.dp))
                Text("天极参考", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c.textSecondary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BeichenButton(
                        text = if (refractedPole) "折射极" else "✓ 真极",
                        onClick = { refractedPole = !refractedPole },
                        variant = if (refractedPole) BeichenButtonVariant.Tonal else BeichenButtonVariant.Primary,
                        modifier = Modifier.height(34.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (refractedPole) "含大气折射抬升，低高度更贴合实际指向" else "几何天极（靛空台/NINA 默认）",
                        fontSize = 11.sp, color = c.textMuted, modifier = Modifier.weight(1f),
                    )
                }
            }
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
            KeypadInput("方位角 Az（°）", azText, Modifier.weight(1f)) { azText = it }
            KeypadInput("高度角 Alt（°）", altText, Modifier.weight(1f)) { altText = it }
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

        state.result?.let { result -> ResultCard(
            result, state.phase, state.liveError,
            state.reticle, state.nearEastWest, state.autoCompleted, state.unstable,
        ) }

        if (state.phase == PolarAlignController.Phase.RESULT ||
            state.phase == PolarAlignController.Phase.CORRECTING) {
            BeichenButton(
                text = when {
                    state.autoCompleted -> "✓ 已完成（点击可继续微调）"
                    state.phase == PolarAlignController.Phase.CORRECTING -> "刷新中…（实时误差）"
                    else -> "进入调整模式（实时刷新）"
                },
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
                    "1. 使用此功能期间，赤道仪会暂时停止追踪。\n\n" +
                        "2. 如果解析失败，赤道仪可能会自动开启追踪，请留意望远镜与周围人员的安全。",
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

    if (showNoCameraDialog) {
        AlertDialog(
            onDismissRequest = { showNoCameraDialog = false },
            containerColor = c.surface,
            title = {
                Text("未检测到相机画面", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.danger)
            },
            text = {
                Text(
                    "三点对极轴需要相机拍摄的星点来做 plate solve（自动识别视场中心的赤经赤纬），" +
                        "当前没有收到任何相机帧。\n\n请先回到「导星」页打开导星相机（UVC / 手机 / 天文相机均可），" +
                        "确认能看到星点画面后，再返回本页。演示模式不受此限制。",
                    fontSize = 14.sp, lineHeight = 21.sp, color = c.textPrimary,
                )
            },
            confirmButton = {
                TextButton(onClick = { showNoCameraDialog = false }) { Text("我知道了") }
            },
        )
    }

    if (showNoPointingDialog) {
        AlertDialog(
            onDismissRequest = { showNoPointingDialog = false },
            containerColor = c.surface,
            title = {
                Text("未读到赤道仪当前指向", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.danger)
            },
            text = {
                Text(
                    "靛空台三点极轴从赤道仪当前指向开始。当前没能从赤道仪读到赤经/赤纬（:GR/:GD）。\n\n" +
                        "请先连接赤道仪并确认指向已更新，等待上方「当前指向」卡片显示出时分秒读数后，再点开始测量。" +
                        "演示模式请稍等读数刷新。",
                    fontSize = 14.sp, lineHeight = 21.sp, color = c.textPrimary,
                )
            },
            confirmButton = {
                TextButton(onClick = { showNoPointingDialog = false }) { Text("我知道了") }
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
            "从赤道仪当前指向开始拍第 1 点，沿赤经轴每转过一段「目标距离」再拍第 2、3 点；" +
                "三点即可反解极轴指向，拟合出极轴与理论天极的高度/方位误差。赤经按天文格式（时分秒）显示，" +
                "再按误差瞄准镜提示拧高度/方位螺丝，直到误差进入容差。真实模式用内置亮星表做恒星识别（开箱即用）；" +
                "演示模式用合成数据跑通流程，不接相机。",
            fontSize = 13.sp, lineHeight = 19.sp, color = c.textSecondary,
        )
    }
}

/** 赤经 → "21h 49m 13s" */
private fun fmtRaHms(hours: Double): String {
    var h = ((hours % 24) + 24) % 24
    var hh = h.toInt()
    val mFloat = (h - hh) * 60.0
    var mm = mFloat.toInt()
    var ss = ((mFloat - mm) * 60.0).toInt()
    if (ss >= 60) { ss -= 60; mm += 1 }
    if (mm >= 60) { mm -= 60; hh += 1 }
    return "%02dh %02dm %02ds".format(hh, mm, ss)
}

/** 度 → "+33° 42′ 00″"（带符号，方位角不需要符号时用 signed=false） */
private fun fmtDms(deg: Double, signed: Boolean = true): String {
    val neg = deg < 0.0
    val a = kotlin.math.abs(deg)
    var d = a.toInt()
    val mFloat = (a - d) * 60.0
    var m = mFloat.toInt()
    var s = ((mFloat - m) * 60.0).toInt()
    if (s >= 60) { s -= 60; m += 1 }
    if (m >= 60) { m -= 60; d += 1 }
    val sign = if (!signed) "" else if (neg) "-" else "+"
    return "%s%02d° %02d′ %02d″".format(sign, d, m, s)
}

/**
 * 当前指向：双坐标系（赤道坐标 RA/Dec + 地平坐标 Alt/Az）。
 * 布局按用户参考图：实心圆形导航图标 + 标题 → 分隔线 → 2×2 网格。
 * 未连上/未读到时也保留同样的四项结构，用虚位符占位，不再只显示一行灰字。
 */
@Composable
private fun CurrentPointingCard(pointing: PolarAlignActivity.CurrentPointing?) {
    val c = Beichen.colors
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(20.dp).clip(CircleShape).background(c.accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Navigation,
                    contentDescription = null,
                    tint = c.onAccent,
                    modifier = Modifier.size(12.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text("当前指向", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))

        val known = pointing != null
        val valueColor = if (known) c.textPrimary else c.textMuted
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("赤经", fontSize = 11.sp, color = c.textMuted)
                    Text(
                        pointing?.let { fmtRaHms(it.raHours) } ?: "--h --m --s",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, color = valueColor,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text("赤纬", fontSize = 11.sp, color = c.textMuted)
                    Text(
                        pointing?.let { fmtDms(it.decDeg) } ?: "--° --′ --″",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, color = valueColor,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("高度", fontSize = 11.sp, color = c.textMuted)
                    Text(
                        pointing?.let { fmtDms(it.altDeg) } ?: "--° --′ --″",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, color = valueColor,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text("方位", fontSize = 11.sp, color = c.textMuted)
                    Text(
                        pointing?.let { fmtDms(it.azDeg, signed = false) } ?: "---° --′ --″",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, color = valueColor,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraPreviewCard(
    bitmap: Bitmap?,
    seq: Long,
    fresh: Boolean,
    isDemo: Boolean,
    geometry: PolarCorrectionGeometry? = null,
) {
    val c = Beichen.colors
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("相机画面", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
            Spacer(Modifier.width(8.dp))
            val (dotColor, statusText) = when {
                isDemo -> c.accent to "演示模式"
                !fresh || bitmap == null -> c.danger to "未检测到相机帧"
                else -> c.ok to "出帧中"
            }
            Box(
                modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor)
            )
            Spacer(Modifier.width(5.dp))
            Text(statusText, fontSize = 11.sp, color = c.textMuted)
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(8.dp))
                .background(androidx.compose.ui.graphics.Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "相机拍摄的星点画面",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
                if (geometry != null) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCorrectionGeometry(geometry)
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Info, contentDescription = null, tint = c.textMuted, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("暂无画面", fontSize = 13.sp, color = c.textMuted)
                }
            }
        }
        if (geometry != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "⊕ 参考星 → ◎ 目标位置：把参考星移进绿圈即完成极轴校准（A=先调方位后的落点，细线路径为调整顺序）",
                fontSize = 11.sp, lineHeight = 16.sp, color = c.textSecondary,
            )
            if (geometry.targetOutsideImage) {
                Text("⚠ 目标位置在画面外：误差较大，请先用粗调把极轴靠近天极后复测", fontSize = 11.sp, color = c.warn)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (isDemo) "演示模式使用合成星点，画面由解析器直接生成，无需相机。"
            else "这是导星相机刚拍下、供恒星识别（plate solve）使用的那一帧。看不到星点请先到「导星」页打开相机；画面与解析用图完全一致。",
            fontSize = 11.sp, lineHeight = 16.sp, color = c.textMuted,
        )
        if (bitmap != null && seq > 0) {
            Text("帧序号 $seq", fontSize = 10.sp, color = c.textMuted)
        }
    }
}

/**
 * 靛空台校正几何叠加：⊕ 参考星、A 方位落点、◎ 目标位置、高度落点及虚线调整路径。
 * 按 ContentScale.Fit 把图像像素映射到预览区域。
 */
private fun DrawScope.drawCorrectionGeometry(geometry: PolarCorrectionGeometry) {
    val azimuthColor = Color(0xFFFFD54F)
    val altitudeColor = Color(0xFF43D9EF)
    val targetColor = Color(0xFF62E39E)
    val referenceColor = Color.White
    val iw = geometry.width.toFloat().coerceAtLeast(1f)
    val ih = geometry.height.toFloat().coerceAtLeast(1f)
    val scale = minOf(size.width / iw, size.height / ih)
    val ox = (size.width - iw * scale) / 2f
    val oy = (size.height - ih * scale) / 2f
    fun map(p: PlateSolveMath.Xy) = Offset(
        (ox + (p.x + 0.5) * scale).toFloat(),
        (oy + (p.y + 0.5) * scale).toFloat(),
    )
    val o = map(geometry.reference)
    val a = map(geometry.azimuth)
    val t = map(geometry.target)
    val h = map(geometry.altitude)
    val stroke = 2.dp.toPx()
    fun line(from: Offset, to: Offset, color: Color, dashed: Boolean = false) {
        drawLine(Color.Black.copy(alpha = 0.8f), from, to, stroke + 2.dp.toPx())
        drawLine(
            color, from, to, stroke,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null,
        )
    }
    fun arrow(from: Offset, to: Offset, color: Color) {
        line(from, to, color)
        val delta = to - from
        val length = delta.getDistance()
        if (length > 5.dp.toPx()) {
            val unit = delta / length
            val side = Offset(-unit.y, unit.x)
            val wing = minOf(8.dp.toPx(), length * 0.3f)
            line(to, to - unit * wing + side * wing * 0.45f, color)
            line(to, to - unit * wing - side * wing * 0.45f, color)
        }
    }
    line(o, h, altitudeColor, dashed = true)
    line(h, t, azimuthColor, dashed = true)
    arrow(o, a, azimuthColor)
    arrow(a, t, altitudeColor)
    // 参考星：黑底白十字
    drawCircle(Color.Black, 6.dp.toPx(), o)
    drawLine(referenceColor, o - Offset(7.dp.toPx(), 0f), o + Offset(7.dp.toPx(), 0f), stroke)
    drawLine(referenceColor, o - Offset(0f, 7.dp.toPx()), o + Offset(0f, 7.dp.toPx()), stroke)
    // 目标位置：圆环
    drawCircle(Color.Black, 8.dp.toPx(), t, style = Stroke(4.dp.toPx()))
    drawCircle(targetColor, 8.dp.toPx(), t, style = Stroke(stroke))
    // 方位 / 高度落点
    drawCircle(Color.Black, 4.dp.toPx(), a)
    drawCircle(azimuthColor, 3.dp.toPx(), a)
    drawCircle(Color.Black, 4.dp.toPx(), h)
    drawCircle(altitudeColor, 3.dp.toPx(), h)
}

/** 采样槽：3 个测量点 + 1 个实时预览，显示每个槽的状态、解析结果与失败诊断。 */
@Composable
private fun SampleSlotsCard(samples: List<PolarSample>) {
    val c = Beichen.colors
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(14.dp),
    ) {
        Text("采样槽（三点测量 + 实时预览）", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in 0 until 3) {
                SampleSlot("第 ${i + 1} 点", samples.getOrNull(i), Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(8.dp))
        SampleSlot(
            "实时预览（修正帧）", samples.getOrNull(PolarSampleSession.PREVIEW_INDEX),
            Modifier.fillMaxWidth(),
        )
        // 任一槽失败 → 给出归类后的中文建议
        val failed = samples.firstOrNull { it.phase == PolarSamplePhase.FAILED }
        if (failed != null) {
            val details = diagnosePolarFailure(failed.failure.orEmpty(), failed.failedPhase)
            val stars = details.detectedStars?.let { "（检出 $it 颗星）" } ?: ""
            Spacer(Modifier.height(8.dp))
            Text(
                "诊断：${adviceText(adviceFor(details.reason))}$stars",
                fontSize = 12.sp, lineHeight = 17.sp, color = c.warn,
            )
        }
    }
}

@Composable
private fun SampleSlot(title: String, sample: PolarSample?, modifier: Modifier = Modifier) {
    val c = Beichen.colors
    val (statusText, statusColor) = when (sample?.phase) {
        PolarSamplePhase.COMPLETE -> "✓ 已解析" to c.ok
        PolarSamplePhase.CAPTURING -> "拍摄中…" to c.accent
        PolarSamplePhase.SOLVING -> "解析中…" to c.accent
        PolarSamplePhase.FAILED -> "✗ 失败" to c.danger
        PolarSamplePhase.CANCELLED -> "已取消" to c.textMuted
        else -> "待测" to c.textMuted
    }
    Column(
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(c.surfaceElevated).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, fontSize = 11.sp, color = c.textMuted)
        Text(statusText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = statusColor)
        val center = sample?.result?.center
        if (sample?.phase == PolarSamplePhase.COMPLETE && center != null) {
            Text(
                "RA %.2f° Dec %.2f°".format(center.raDeg, center.decDeg),
                fontSize = 10.sp, color = c.textSecondary,
            )
        }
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
    reticle: com.beichen.guider.polar.NinaCorrection.Reticle? = null,
    nearEastWest: Boolean = false,
    autoCompleted: Boolean = false,
    unstable: Boolean = false,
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
        Spacer(Modifier.height(4.dp))
        Text(
            "总误差 " + PolarAngleFormat.format(shown.totalErrorArcmin / 60.0, compact = true),
            fontSize = 11.sp, color = c.textMuted,
        )
        Spacer(Modifier.height(10.dp))
        // 靛空台误差瞄准镜：1-2-5-10 阶梯刻度，把当前误差点画在「东/上」坐标里，移向圆心即校准
        if (reticle != null) {
            Text("误差瞄准镜（把点移向圆心 · 正东向右/正上向上）", fontSize = 12.sp, color = c.textSecondary)
            Spacer(Modifier.height(6.dp))
            ReticleView(reticle, Modifier.fillMaxWidth().height(150.dp))
            Spacer(Modifier.height(8.dp))
        }
        Text(shown.advice(), fontSize = 13.sp, lineHeight = 20.sp, color = c.textPrimary)
        Spacer(Modifier.height(8.dp))
        Text(
            "拟合质量：%.0f%%（极轴 RA %.1f° Dec %.1f°）".format(
                shown.quality * 100, shown.poleRaDeg, shown.poleDecDeg),
            fontSize = 12.sp, color = c.textMuted,
        )
        if (autoCompleted) {
            Spacer(Modifier.height(8.dp))
            Text("✓ 连续两次 ≤ 容差，已达标", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.ok)
        }
        if (nearEastWest) {
            Spacer(Modifier.height(6.dp))
            Text("⚠ 视场靠近正东/正西：方位螺丝几乎不动，残差不可靠，建议换天区重测", fontSize = 12.sp, color = c.warn)
        }
        if (unstable && phase == PolarAlignController.Phase.CORRECTING) {
            Spacer(Modifier.height(6.dp))
            Text("… 估计暂不稳定，等待下一帧", fontSize = 12.sp, color = c.textMuted)
        }
    }
}

/** 误差瞄准镜：同心刻度环 + 方位/高度十字 + 当前误差点。坐标：东=右，上=上。 */
@Composable
private fun ReticleView(reticle: com.beichen.guider.polar.NinaCorrection.Reticle, modifier: Modifier) {
    val c = Beichen.colors
    Canvas(modifier = modifier.clip(RoundedCornerShape(10.dp)).background(c.surfaceElevated)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val maxR = minOf(size.width, size.height) * 0.42f
        // 三道刻度环（1×/2×/3× step）
        for (i in 1..3) {
            drawCircle(
                color = if (i == 3) c.borderAccent else c.borderSubtle,
                radius = maxR * i / 3f,
                center = androidx.compose.ui.geometry.Offset(cx, cy),
                style = Stroke(width = 1.5f),
            )
        }
        // 十字：东/西、上/下
        drawLine(c.borderSubtle, androidx.compose.ui.geometry.Offset(cx - maxR, cy), androidx.compose.ui.geometry.Offset(cx + maxR, cy), 1f)
        drawLine(c.borderSubtle, androidx.compose.ui.geometry.Offset(cx, cy - maxR), androidx.compose.ui.geometry.Offset(cx, cy + maxR), 1f)
        drawCircle(c.textMuted, radius = 2.5f, center = androidx.compose.ui.geometry.Offset(cx, cy))
        // 误差点：东向 → 右，上向 → 上（Compose y 向下，故取负）
        val px = (reticle.eastArcMin / reticle.radiusArcMin).coerceIn(-1.1, 1.1).toFloat() * maxR
        val py = -(reticle.upArcMin / reticle.radiusArcMin).coerceIn(-1.1, 1.1).toFloat() * maxR
        drawCircle(c.accent, radius = 7f, center = androidx.compose.ui.geometry.Offset(cx + px, cy + py))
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
            KeypadInput("高度误差（′）", alt, Modifier.weight(1f)) { alt = it }
            KeypadInput("方位误差（′）", az, Modifier.weight(1f)) { az = it }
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
