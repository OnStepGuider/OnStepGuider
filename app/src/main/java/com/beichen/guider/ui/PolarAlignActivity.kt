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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import com.beichen.guider.polar.astap.AstapDatabase
import com.beichen.guider.polar.astap.AstapSolver
import java.io.File
import com.beichen.guider.polar.DemoPlateSolver
import com.beichen.guider.polar.PolarAlignController
import com.beichen.guider.polar.PolarAlignSolver
import com.beichen.guider.polar.SweepDirection
import com.beichen.guider.polar.PolarExposure
import com.beichen.guider.polar.polarDirections
import com.beichen.guider.guide.GuideState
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
            prepareGuideCamera = { ms -> withContext(Dispatchers.IO) { applyExposure(applicationContext, ms) } }
            exposureMs = prefs.exposureMs.takeIf { it > 0 } ?: 1000
        }

        // 相机来源：主相机（PTP）已连接则用它拍摄星点做 plate solve，
        // 否则退回导星相机/演示模式的 FrameHub 帧。
        val ptp = Core.sharedPtp
        if (!isDemo && ptp != null && ptp.isConnected) {
            controller.frameProviderName = "主相机 · ${ptp.info?.model ?: "PTP"}"
            controller.mainCameraProvider = { captureFrameWithPtp(ptp) }
            controller.frameProvider = controller.mainCameraProvider
            logsFlow.value = logsFlow.value + "相机来源：主相机（PTP）。每次解析会拍一张并回传。"
        } else {
            controller.frameProviderName = if (isDemo) "演示星场" else "导星相机"
        }

        // 双坐标系「当前指向」后台轮询：读赤道仪自己的 :GR/:GD/:GA/:GZ，
        // 全部走 safeCmd，断链/超时只记日志不抛异常，避免把本页带崩。
        lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                if (stateFlow.value.phase == PolarAlignController.Phase.MEASURING || !Core.client.isReady()) {
                    if (!Core.client.isReady()) pointingFlow.value = null
                    kotlinx.coroutines.delay(600)
                    continue
                }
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
     * 按配置曝光并回传 JPEG，缩小到最长边 960 像素。失败时等待重拍。
     */
    private suspend fun captureFrameWithPtp(ptp: com.beichen.guider.link.PtpCameraLink): com.beichen.guider.camera.FrameHub.Frame? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                if (!ptp.isConnected) return@runCatching null
                val expSec = (controller.exposureMs.coerceAtLeast(100) / 1000.0)
                    .coerceIn(0.1, com.beichen.guider.link.PtpCameraLink.MAX_BULB_EXPOSURE_SEC)
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    logsFlow.value = (logsFlow.value + "主相机拍摄中（${expSec}s）…").takeLast(40)
                }
                if (ptp.isCaptureActive || !ptp.setShutterSeconds(expSec)) return@runCatching null
                val task = kotlinx.coroutines.currentCoroutineContext()
                if (!task.isActive) return@runCatching null
                val previousSony = ptp.sonyLastPhoto
                val baseline = if (ptp.isSonyCamera) null else ptp.captureBaseline()
                if (!task.isActive) return@runCatching null
                val started = System.currentTimeMillis()
                val resp = ptp.captureTo(com.beichen.guider.link.PtpCameraLink.StorageTarget.PHONE,
                    exposureSec = expSec, isCancelled = { !task.isActive })
                if (!resp.ok) {
                    withContext(kotlinx.coroutines.Dispatchers.Main) {
                        logsFlow.value = logsFlow.value + "主相机拍摄失败（返回 ${resp.code}）"
                    }
                    return@runCatching null
                }
                if (!task.isActive) return@runCatching null
                val jpeg = if (baseline == null) {
                    val photo = ptp.sonyLastPhoto?.takeIf { it != previousSony && it.jpeg } ?: return@runCatching null
                    contentResolver.openInputStream(android.net.Uri.parse(photo.uri))?.use { it.readBytes() }
                } else ptp.capturedJpegAfter(baseline)
                if (jpeg == null || !task.isActive) return@runCatching null
                // 同一张缓存图不能重复用于判定达标。
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(jpeg)
                if (digest.contentEquals(lastPtpDigest)) return@runCatching null
                lastPtpDigest = digest
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
                val originalWidth = opts.outWidth
                if (originalWidth < 64 || opts.outHeight < 64) return@runCatching null
                opts.inJustDecodeBounds = false
                opts.inSampleSize = 1
                while (maxOf(originalWidth, opts.outHeight) / opts.inSampleSize > 1920) opts.inSampleSize *= 2
                val bmp = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return@runCatching null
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
                if (bmp !== small) bmp.recycle()
                small.recycle()
                com.beichen.guider.camera.FrameHub.Frame(
                    data = luma, width = w, height = h,
                    timestampMs = started + controller.exposureMs,
                    seq = started,
                    pixelScaleFactor = originalWidth.toDouble() / w,
                )
            }.getOrNull()
        }

    private var lastPtpDigest: ByteArray? = null

    override fun onStop() {
        controller.stop()
        super.onStop()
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

    // 默认从当前指向开始，手动模式也允许输入近似坐标。
    var spacingText by remember { mutableStateOf("15") }          // 目标距离（沿赤经轴每次转多少度）
    var manual by remember { mutableStateOf(!isDemo && !Core.client.isReady()) }
    var direction by remember { mutableStateOf(SweepDirection.EAST) }
    var gear by remember { mutableStateOf(8) }
    var mainCamera by remember { mutableStateOf(controller.mainCameraProvider != null) }
    var hintRa by remember { mutableStateOf("") }
    var hintDec by remember { mutableStateOf("") }
    var focal by remember { mutableStateOf(controller.focalMm.toString()) }
    var pixel by remember { mutableStateOf(controller.pixelUm.toString()) }
    val busy = state.phase == PolarAlignController.Phase.MEASURING || state.phase == PolarAlignController.Phase.CORRECTING
    var exposureText by remember { mutableStateOf((controller.exposureMs / 1000.0).toString()) }
    var toleranceText by remember { mutableStateOf(controller.toleranceArcMin.toString()) }
    var refractedPole by remember { mutableStateOf(!controller.correctForRefraction) }
    var latText by remember { mutableStateOf("") }
    var lonText by remember { mutableStateOf("") }
    var pressureText by remember { mutableStateOf("1013.25") }
    var tempText by remember { mutableStateOf("15") }
    var binText by remember { mutableStateOf(controller.bin.toString()) }
    var showParams by remember { mutableStateOf(false) }          // 靛空台「参数」折叠面板
    var azText by remember { mutableStateOf("180.0") }
    var altText by remember { mutableStateOf("45.0") }
    var showHelp by remember { mutableStateOf(false) }
    var showStartWarning by remember { mutableStateOf(false) }
    var showNoCameraDialog by remember { mutableStateOf(false) }
    var showNoPointingDialog by remember { mutableStateOf(false) }

    // 相机画面：轮询 FrameHub 最新帧（plate solve 用的就是这一帧），在后台线程转 Bitmap。
    // 不占用 FrameHub.onNewFrame 回调，避免干扰导星页的渲染订阅。
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var cameraSeq by remember { mutableStateOf(-1L) }
    var cameraFresh by remember { mutableStateOf(false) }
    LaunchedEffect(mainCamera, busy) {
        previewBitmap = null
        cameraSeq = -1L
        var lastSeq = -1L
        while (true) {
            val f = when {
                isDemo -> null
                mainCamera -> controller.previewFrame.takeIf { controller.frameProvider != null }
                controller.frameProvider == null && controller.previewFrame != null && (busy || state.frameSeq != null) -> controller.previewFrame
                else -> FrameHub.latest
            }
            cameraFresh = f != null && (mainCamera || FrameHub.isCameraFresh())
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

    fun warn(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    fun validSite(): Boolean {
        if (latText.isBlank() && lonText.isBlank() && (isDemo || Core.client.isReady())) {
            controller.manualSite = false
            return true
        }
        val lat = latText.toDoubleOrNull()
        val lon = lonText.toDoubleOrNull()
        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            showParams = true
            warn("请同时填写站点纬度和经度，东经为正")
            return false
        }
        controller.manualSite = true
        controller.latitudeDeg = lat
        controller.longitudeDeg = lon
        return true
    }

    fun equipmentFree(): Boolean {
        val guide = Core.engine?.state
        if (guide != null && guide !in listOf(GuideState.IDLE, GuideState.ERROR)) {
            warn("请先停止导星、导星校准或导星助手")
            return false
        }
        if (Core.sharedPtp?.isCaptureActive == true) {
            warn("主相机正在拍摄，请等待拍摄结束")
            return false
        }
        return true
    }

    val root = remember { File(context.noBackupFilesDir, "astap") }
    val binary = remember { File(context.applicationInfo.nativeLibraryDir, "libastap_cli.so") }
    val available = remember { android.os.Build.VERSION.SDK_INT >= 26 && binary.canExecute() }
    val settings = remember { context.getSharedPreferences("polar_solver", Context.MODE_PRIVATE) }
    var database by remember {
        mutableStateOf(AstapDatabase.values().firstOrNull {
            available && it.name == settings.getString("database", "") && it.installed(root)
        })
    }
    var blind by remember { mutableStateOf(settings.getBoolean("blind", false)) }
    var showLibrary by remember { mutableStateOf(false) }
    val blindStart = database != null && !isDemo && blind
    fun beginMeasurement() {
        if (busy || !equipmentFree()) return
        if (!isDemo && !mainCamera && !FrameHub.isCameraFresh()) {
            showNoCameraDialog = true
            return
        }
        val cur = pointing.takeIf { Core.client.isReady() }
        val custom = manual && !blindStart && (hintRa.isNotBlank() || hintDec.isNotBlank() || cur == null)
        // 手动盲解不需要起点坐标，首点不会把占位值传给 ASTAP。
        val ra = if (manual && blindStart) 0.0 else if (custom) hintRa.toDoubleOrNull() else cur?.raHours?.times(15.0)
        val dec = if (manual && blindStart) 0.0 else if (custom) hintDec.toDoubleOrNull() else cur?.decDeg
        if (ra == null || dec == null || ra !in 0.0..360.0 || dec !in -89.0..89.0) {
            if (manual) warn("请填写起点赤经、赤纬（度），避免贴近天极") else showNoPointingDialog = true
            return
        }
        if (!validSite()) return
        val spacing = spacingText.toDoubleOrNull()
        val tolerance = toleranceText.toDoubleOrNull()
        val exp = PolarExposure.parseUs(exposureText, 100_000f, 30_000_000f)
        if (spacing == null || spacing !in 5.0..40.0 || tolerance == null || tolerance !in 0.0..30.0 || exp == null) {
            warn("间距 5–40°，曝光 0.1–30 秒，容差 0–30′（0 表示手动结束）")
            return
        }
        val focalMm = focal.toDoubleOrNull()
        val pixelUm = pixel.toDoubleOrNull()
        val bin = binText.toIntOrNull()
        val pressure = pressureText.toDoubleOrNull()
        val temp = tempText.toDoubleOrNull()
        if (focalMm == null || focalMm !in 1.0..30000.0 || pixelUm == null || pixelUm !in 0.1..100.0 ||
            bin == null || bin !in listOf(1, 2, 4) || pressure == null || pressure !in 0.0..1200.0 ||
            temp == null || temp !in -60.0..60.0) {
            showParams = true
            warn("请检查焦距、像元、合并倍率（1、2、4）、气压和温度")
            return
        }
        controller.manual = manual
        controller.direction = direction
        controller.gear = gear
        controller.frameProvider = if (mainCamera) controller.mainCameraProvider else null
        controller.cameraReady = if (mainCamera) {
            { Core.sharedPtp?.isConnected == true }
        } else FrameHub::isCameraFresh
        controller.frameProviderName = if (mainCamera) "主相机" else if (isDemo) "演示星场" else "导星相机"
        controller.focalMm = focalMm
        controller.pixelUm = pixelUm
        controller.pointSpacingDeg = spacing
        controller.toleranceArcMin = tolerance
        controller.correctForRefraction = !refractedPole
        controller.bin = bin
        controller.exposureMs = (exp / 1000).toInt()
        controller.refractionParams = com.beichen.guider.polar.NinaAstro.RefractionParams(
            pressureHPa = pressure, temperatureC = temp,
        )
        val engine = database?.takeUnless { isDemo }?.let {
            AstapSolver(binary, root, context.cacheDir, it, blindStart)
        }
        controller.start(ra, dec, engine)
    }
    var showCatalog by remember { mutableStateOf(false) }
    var catalogUrl by remember { mutableStateOf(StarCatalogManager.lastUsedUrl) }
    var catalogState by remember { mutableStateOf(StarCatalogManager.state(context)) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(-1) }
    var dlMessage by remember { mutableStateOf("") }

    DisposableEffect(Unit) { onDispose { controller.stop() } }

    Column(Modifier.fillMaxSize().background(c.bgDeep)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { controller.stop(); onBack() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = c.textPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text("三点极轴对准", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Text(if (isDemo) "演示模式" else if (mainCamera) "主相机 PTP" else "导星相机",
                    fontSize = 11.sp, color = c.ok, maxLines = 1)
            }
            if (busy) {
                BeichenButton("STOP 停止", onClick = { controller.stop() }, variant = BeichenButtonVariant.Danger)
            } else IconButton(onClick = {
                showLibrary = true
            }) {
                Icon(
                    Icons.Rounded.CloudDownload,
                    contentDescription = "星表下载",
                    tint = if (database != null || catalogState.installed) c.ok else c.accent,
                )
            }
        }

        val scroll = rememberScrollState()
        val previewScroll = rememberScrollState()
        LaunchedEffect(state.phase, state.action) {
            scroll.scrollTo(0)
            if (busy) previewScroll.scrollTo(0)
        }

        @Composable
        fun previewPane() {
            CameraPreviewCard(
                bitmap = previewBitmap, seq = cameraSeq, fresh = cameraFresh, isDemo = isDemo, mainCamera = mainCamera,
                geometry = state.geometry.takeIf { isDemo || (mainCamera == (controller.frameProvider != null) && state.frameSeq == cameraSeq) },
            )

            SampleSlotsCard(samples = samples)

            CurrentPointingCard(pointing = pointing)
        }

        @Composable
        fun measurementStatus() {
            if (state.phase == PolarAlignController.Phase.MEASURING) ProgressCard(state)
            if (state.action != null) {
                BeichenButton(
                    text = if (state.action == PolarAlignController.Action.RETRY) "原位重拍第 ${state.step + 1} 点"
                        else "已停稳，采集第 ${state.step + 1} 点",
                    onClick = { controller.advance() }, modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.message.isNotBlank() && state.phase != PolarAlignController.Phase.MEASURING) {
                Text(state.message, color = when {
                    state.phase == PolarAlignController.Phase.ERROR -> c.danger
                    state.autoCompleted -> c.ok
                    else -> c.textSecondary
                }, fontSize = 13.sp)
            }
            state.result?.let { result ->
                ResultCard(result, state.phase, state.liveError, state.reticle, state.nearEastWest, state.autoCompleted, state.unstable)
                if (!busy && !state.unstable && !state.nearEastWest &&
                    result.solverLabel == database?.takeUnless { isDemo }?.let { "ASTAP ${it.name}" } &&
                    mainCamera == (controller.frameProvider != null)) {
                    BeichenButton("继续实时微调", onClick = { if (equipmentFree()) controller.startCorrection() },
                        variant = BeichenButtonVariant.Tonal, modifier = Modifier.fillMaxWidth())
                }
                if (isDemo) DemoAdjustCard(controller)
            }
        }

        @Composable
        fun controls() {
            if (!isDemo && database == null && !catalogReady) {
                Text("星表加载中（11.7 万颗，后台解析）…", fontSize = 12.sp, color = c.accent)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
            }
            if (!busy) {
                SectionHeader(title = "三点极轴参数")
                @Composable
                fun choice(first: String, second: String, selected: Boolean, choose: (Boolean) -> Unit) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(first, second).forEachIndexed { i, label ->
                            BeichenButton(label, onClick = { choose(i == 1) }, modifier = Modifier.weight(1f),
                                variant = if (selected == (i == 1)) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal)
                        }
                    }
                }
                if (!isDemo) {
                    TextButton(onClick = { showLibrary = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(database?.let { "解析引擎  ASTAP ${it.name}" } ?: "解析引擎  CSV 亮星表",
                            color = c.textPrimary, modifier = Modifier.weight(1f))
                        Text("管理星库")
                    }
                    if (database != null) {
                        choice("附近解析", "首点全天盲解", blind) {
                            blind = it
                            settings.edit().putBoolean("blind", it).apply()
                        }
                    }
                }
                if (controller.mainCameraProvider != null) {
                    choice("导星相机", "主相机 PTP", mainCamera) { mainCamera = it }
                }
                choice("自动转轴", "手动采点", manual) { manual = it }
                choice("赤经向东 +", "赤经向西 −", direction == SweepDirection.WEST) {
                    direction = if (it) SweepDirection.WEST else SweepDirection.EAST
                }
                if (manual) {
                    Text(if (blindStart) "首点无需输入指向。请保持恒星跟踪、锁定赤纬，无架台时填写站点。"
                        else "请保持恒星跟踪并锁定赤纬。无架台读数时需输入近似坐标和站点。转轴后点确认。",
                        color = c.textSecondary, fontSize = 12.sp)
                    if (!blindStart) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadInput("起点赤经（°）", hintRa, Modifier.weight(1f)) { hintRa = it }
                        KeypadInput("起点赤纬（°）", hintDec, Modifier.weight(1f)) { hintDec = it }
                    }
                } else {
                    choice("慢速 48×", "半速 ½ MAX", gear == 8) { gear = if (it) 8 else 7 }
                }
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(c.surface).padding(14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Navigation, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("测量起点 · 当前视场", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c.textPrimary)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "从当前视场拍第 1 点，随后沿赤经轴每次转过「目标距离」拍第 2、3 点。" +
                            "当前指向卡片用时分秒显示赤经。",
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
                        Text("站点与环境（经纬度留空时读取架台）", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.accent)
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
                            KeypadInput("焦距 mm", focal, Modifier.weight(1f)) { focal = it }
                            KeypadInput("像元 µm", pixel, Modifier.weight(1f)) { pixel = it }
                            KeypadInput("合并 Bin", binText, Modifier.weight(1f)) { binText = it }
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
                        enabled = state.phase != PolarAlignController.Phase.MEASURING && (catalogReady || database != null),
                    )
                }
                Text("每点最多自动尝试 3 次，三点完成后持续更新误差。连续两次达标自动结束，容差填 0 可保持刷新。",
                    fontSize = 12.sp, color = c.textSecondary)

                if (!manual) {
                    SectionHeader(title = "自由选天区（按方位角/高度角 Goto）")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadInput("方位角 Az（°）", azText, Modifier.weight(1f)) { azText = it }
                        KeypadInput("高度角 Alt（°）", altText, Modifier.weight(1f)) { altText = it }
                    }
                    BeichenButton(
                        text = "Goto 到该天区",
                        onClick = {
                            val az = azText.toDoubleOrNull()
                            val alt = altText.toDoubleOrNull()
                            if (az == null || az !in 0.0..360.0 || alt == null || alt !in 0.0..90.0) {
                                warn("方位角应在 0–360°，高度角应在 0–90°")
                            } else if (validSite() && equipmentFree()) {
                                controller.manual = false
                                controller.gotoAltAz(az, alt)
                            }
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
                }
                TextButton(onClick = { showHelp = !showHelp }) { Text(if (showHelp) "收起原理" else "查看校准原理") }
                if (showHelp) InfoCard(onClose = { showHelp = false })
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

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val gap = Arrangement.spacedBy(10.dp)
            if (maxWidth >= 680.dp) {
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalArrangement = gap) {
                    Column(Modifier.weight(1f).verticalScroll(previewScroll), verticalArrangement = gap) {
                        previewPane()
                    }
                    Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = gap) {
                        measurementStatus()
                        controls()
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp), verticalArrangement = gap) {
                    measurementStatus()
                    previewPane()
                    controls()
                }
            }
        }
    }

    if (showStartWarning) {
        AlertDialog(
            onDismissRequest = { showStartWarning = false },
            containerColor = c.surface,
            title = {
                Text("确认测量路径", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.danger)
            },
            text = {
                Text(
                    (if (isDemo) "将使用模拟赤道仪和合成星场演示三点测量，不会操作真实设备。"
                    else if (manual) "请自行保持恒星跟踪。每次只转赤经轴，按提示确认停稳。应用不会发出移动指令。"
                    else "将开启恒星跟踪，从当前视场拍第 1 点，再沿赤经轴${direction.label}移动两次，每次 ${spacingText}°。请确认全程避开中天翻转、限位和碰撞，随时准备在架台上停机。") +
                        (if (mainCamera) "\n\n请启用 JPEG 并允许回传手机。主相机会反复拍摄，直到达标或手动停止。" else "") +
                        "\n\n建议选高度超过 15°、远离正东正西和天顶的星区。",
                    fontSize = 15.sp, lineHeight = 22.sp, color = c.textPrimary,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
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
                        "请确认赤道仪已连接并等待指向更新，或切换到手动采点并输入近似坐标。" +
                        "演示模式请稍等读数刷新。",
                    fontSize = 14.sp, lineHeight = 21.sp, color = c.textPrimary,
                )
            },
            confirmButton = {
                TextButton(onClick = { showNoPointingDialog = false }) { Text("我知道了") }
            },
        )
    }

    if (showLibrary) {
        val frame = when {
            isDemo -> null
            mainCamera -> controller.previewFrame.takeIf { controller.frameProvider != null }
            else -> FrameHub.latest
        }
        AstapLibraryDialog(root, available, database,
            frame?.let { (it.height * it.pixelScaleFactor).toInt() } ?: 0,
            focal.toDoubleOrNull() ?: 0.0, pixel.toDoubleOrNull() ?: 0.0, binText.toIntOrNull() ?: 0,
            onSelect = {
                database = it
                settings.edit().putString("database", it?.name).apply()
            },
            onCsv = {
                showLibrary = false
                catalogState = StarCatalogManager.state(context)
                catalogUrl = StarCatalogManager.lastUsedUrl
                dlMessage = ""
                showCatalog = true
            },
            onClose = { showLibrary = false })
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
                Text("自定义 CSV 星表", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    "仅用于 CSV 解析。要使用 ASTAP，请在解析星库中安装对应 ZIP。",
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
    mainCamera: Boolean,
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
                mainCamera && bitmap == null -> c.accent to "等待首次拍摄"
                !fresh || bitmap == null -> c.danger to "未检测到相机帧"
                else -> c.ok to "采样预览"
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
            } else if (isDemo && geometry != null) {
                Canvas(Modifier.fillMaxSize()) { drawCorrectionGeometry(geometry) }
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
                "白十字为参考星，绿圈为目标。黄色表示方位调整，蓝色表示高度调整。以连续两帧的误差为准。",
                fontSize = 11.sp, lineHeight = 16.sp, color = c.textSecondary,
            )
            if (geometry.targetOutsideImage) {
                Text("⚠ 目标位置在画面外：误差较大，请先用粗调把极轴靠近天极后复测", fontSize = 11.sp, color = c.warn)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (isDemo) "合成星场演示，三点测量后显示校正路径。"
            else if (mainCamera) "主相机每次曝光后回传照片，请使用可回传的 JPEG 格式。"
            else "测量时显示用于解析的导星画面。如无星点，请先在导星页检查相机和对焦。",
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
        if (!unstable && !nearEastWest) {
            Text(reticle?.let { polarDirections(it.eastArcMin, it.upArcMin) } ?: shown.advice(),
                fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, color = c.accent)
        }
        // 靛空台误差瞄准镜：1-2-5-10 阶梯刻度，把当前误差点画在「东/上」坐标里，移向圆心即校准
        if (reticle != null && !unstable && !nearEastWest) {
            Text("误差瞄准镜（把点移向圆心 · 正东向右/正上向上）", fontSize = 12.sp, color = c.textSecondary)
            Spacer(Modifier.height(6.dp))
            ReticleView(reticle, Modifier.fillMaxWidth().height(150.dp))
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            (shown.solverLabel ?: "最低匹配率 %.0f%%".format(shown.quality * 100)) +
                "（极轴 RA %.1f° Dec %.1f°）".format(shown.poleRaDeg, shown.poleDecDeg),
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
 */
private fun applyExposure(context: Context, ms: Int) {
    Core.astroCam?.takeIf { it.isRunning }?.let {
        check(it.updateExposureMs(ms)) { "无法设置导星相机曝光，请检查相机状态" }
    }
    val prefs = Prefs(context)
    prefs.exposureMs = ms
    com.beichen.guider.camera.FrameHub.configureGap(ms)
    com.beichen.guider.camera.FrameHub.expectedFrameGapMs = ms
}
