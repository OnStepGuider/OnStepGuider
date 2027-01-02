package com.beichen.guider.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.core.content.edit
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.FrameRender
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.sky.SkyMath
import com.beichen.guider.polar.CatalogPlateSolver
import com.beichen.guider.polar.astap.AstapDatabase
import com.beichen.guider.polar.astap.AstapInstaller
import com.beichen.guider.polar.astap.LibraryState
import com.beichen.guider.polar.astap.AstapSolver
import java.io.File
import com.beichen.guider.polar.DemoPlateSolver
import com.beichen.guider.polar.PolarAlignController
import com.beichen.guider.polar.PolarAlignSolver
import com.beichen.guider.polar.SweepDirection
import com.beichen.guider.polar.PolarExposure
import com.beichen.guider.polar.PolarPreviewCadence
import com.beichen.guider.polar.polarCommand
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
import com.beichen.guider.ui.components.HoldActionButton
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
import kotlinx.coroutines.flow.update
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
        val solver = if (isDemo) DemoPlateSolver() else CatalogPlateSolver()
        com.beichen.guider.ui.LimitAlarm.init(this)
        controller = PolarAlignController(
            client = Core.client,
            plateSolver = solver,
            scope = lifecycleScope,
            onState = { stateFlow.value = it },
            onLog = { msg -> logsFlow.update { (it + msg).takeLast(40) } },
            onLimitTriggered = { reason -> com.beichen.guider.ui.LimitAlarm.trigger(reason) },
        ).apply {
            focalMm = prefs.focalMm.takeIf { it > 0 } ?: 400.0
            pixelUm = prefs.pixelUm.takeIf { it > 0 } ?: 3.75
            bin = prefs.binning.takeIf { it in listOf(1, 2, 4) } ?: 1
            prepareGuideCamera = { ms -> withContext(Dispatchers.IO) { applyExposure(applicationContext, ms) } }
            exposureMs = prefs.exposureMs.takeIf { it > 0 } ?: 1000
        }

        // 双坐标系「当前指向」后台轮询：读赤道仪自己的 :GR/:GD/:GA/:GZ，
        // 开始测量或修正后让出串口，不再继续本轮剩余的坐标查询。
        lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                val phase = stateFlow.value.phase
                if (phase == PolarAlignController.Phase.MEASURING || phase == PolarAlignController.Phase.CORRECTING ||
                    !Core.client.isReady()) {
                    if (!Core.client.isReady()) pointingFlow.value = null
                    kotlinx.coroutines.delay(600)
                    continue
                }
                try {
                    val gr = Core.client.polarCommand(MountCmd.GET_RA)
                    if (phase != stateFlow.value.phase) continue
                    val gd = Core.client.polarCommand(MountCmd.GET_DEC)
                    if (phase != stateFlow.value.phase) continue
                    val ga = Core.client.polarCommand(":GA")
                    if (phase != stateFlow.value.phase) continue
                    val gz = Core.client.polarCommand(":GZ")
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
                    pointingFlow = pointingFlow,
                    isDemo = isDemo,
                    onOpenDslr = { setResult(OPEN_DSLR); finish() },
                    onBack = { finish() },
                )
            }
        }
    }

    companion object {
        const val OPEN_DSLR = RESULT_FIRST_USER
    }
    override fun onStop() {
        controller.stop()
        // 切到后台（Home/锁屏）时下层 MainActivity 也会 onStop → UVC 相机被释放。
        // 测量已随 onStop 停止，标记一下；回到前台时直接退出本页回到导星页让相机重新打开，
        // 避免停在一个取不到帧的极轴页面上。
        if (!isFinishing && !isChangingConfigurations) leftForBackground = true
        super.onStop()
    }

    private var leftForBackground = false

    override fun onStart() {
        super.onStart()
        if (leftForBackground) {
            leftForBackground = false
            Toast.makeText(this, "已返回导星页，相机会重新连接，请重新开始三点极轴", Toast.LENGTH_LONG).show()
            finish()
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
    logsFlow: MutableStateFlow<List<String>>,
    pointingFlow: StateFlow<PolarAlignActivity.CurrentPointing?>,
    isDemo: Boolean,
    onOpenDslr: () -> Unit,
    onBack: () -> Unit,
) {
    val c = Beichen.colors
    val state by stateFlow.collectAsState()
    val logs by logsFlow.collectAsState()
    val pointing by pointingFlow.collectAsState()
    val samples by controller.sampleSession.samples.collectAsState()
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("polar_solver", Context.MODE_PRIVATE) }
    val session by Core.polarDslr.collectAsState()
    val dslr = session?.takeIf { !isDemo && it.connected }
    var mainCamera by remember { mutableStateOf(!isDemo && settings.getBoolean("use_dslr", dslr != null)) }
    var preferLive by remember { mutableStateOf(settings.getBoolean("dslr_live", false)) }
    val directRaw = mainCamera && dslr?.directRaw == true
    // 更换机身后保留用户取景偏好，当前机身未提供取景时走拍照回传。
    val supportsLive = dslr?.supportsLive != false
    val liveView = mainCamera && preferLive && supportsLive
    val refreshKey = if (mainCamera && !liveView) "auto_refresh_dslr" else "auto_refresh"
    var automaticRefresh by remember(refreshKey) {
        mutableStateOf(settings.getBoolean(refreshKey, !mainCamera || liveView))
    }
    var liveWidth by remember { mutableStateOf(settings.getString("dslr_width", "").orEmpty()) }
    var measuredSession by remember { mutableStateOf<PolarDslrSession?>(null) }
    var measuredLive by remember { mutableStateOf(false) }
    var guideIsUvc by remember { mutableStateOf((FrameHub.latest?.uvcSamples ?: 0) > 0) }
    val uvcGuide = !isDemo && !mainCamera && guideIsUvc
    val sameCamera = if (mainCamera) dslr != null && measuredSession === dslr && measuredLive == liveView
        else controller.frameProvider == null && controller.uvcGuide == uvcGuide
    var uvcIntervalMs by remember {
        mutableIntStateOf(settings.getInt("uvc_interval_ms", controller.exposureMs).coerceIn(100, 30_000))
    }
    val uvcSeconds = PolarExposure.secondsText(uvcIntervalMs * 1000f)
    val sourceName = when {
        isDemo -> "演示模式"
        directRaw -> "D5100 · RAW14 直读"
        liveView -> "单反 · 实时取景"
        mainCamera -> "单反 · 拍照回传"
        uvcGuide -> "UVC 导星相机"
        else -> "导星相机"
    }

    // 默认从当前指向开始，手动模式也允许输入近似坐标。
    var spacingText by remember { mutableStateOf("15") }          // 目标距离（沿赤经轴每次转多少度）
    var manual by remember { mutableStateOf(!isDemo && !Core.client.isReady()) }
    var direction by remember { mutableStateOf(SweepDirection.EAST) }
    var gear by remember { mutableStateOf(8) }
    var hintRa by remember { mutableStateOf("") }
    var hintDec by remember { mutableStateOf("") }
    val guideFocal = remember { mutableStateOf(controller.focalMm.toString()) }
    val guidePixel = remember { mutableStateOf(controller.pixelUm.toString()) }
    val dslrFocal = remember { mutableStateOf(settings.getString("dslr_focal", "").orEmpty()) }
    val dslrPixel = remember { mutableStateOf(settings.getString("dslr_pixel", "").orEmpty()) }
    var focal by if (mainCamera) dslrFocal else guideFocal
    var pixel by if (mainCamera) dslrPixel else guidePixel
    val busy = state.phase == PolarAlignController.Phase.MEASURING || state.phase == PolarAlignController.Phase.CORRECTING
    var exposureText by remember { mutableStateOf((controller.exposureMs / 1000.0).toString()) }
    var toleranceText by remember { mutableStateOf(controller.toleranceArcMin.toString()) }
    var refractedPole by remember { mutableStateOf(!controller.correctForRefraction) }
    var pressureText by remember { mutableStateOf("1013.25") }
    var tempText by remember { mutableStateOf("15") }
    // 导星相机沿用设备档案，主相机的原图合并倍率与 JPEG 回传缩放独立。
    val guideBin = remember { mutableStateOf(controller.bin.toString()) }
    val mainBin = remember { mutableStateOf(settings.getString("dslr_bin", "1") ?: "1") }
    var binText by if (mainCamera) mainBin else guideBin
    var showParams by remember { mutableStateOf(false) }          // 「参数」折叠面板
    var azText by remember { mutableStateOf("180.0") }
    var altText by remember { mutableStateOf("45.0") }
    var showHelp by remember { mutableStateOf(false) }
    var showStartWarning by remember { mutableStateOf(false) }
    var showResumeWarning by remember { mutableStateOf(false) }
    var showNoCameraDialog by remember { mutableStateOf(false) }
    var showJpegHelp by remember { mutableStateOf(false) }
    var showNoPointingDialog by remember { mutableStateOf(false) }

    // 空闲时取最新画面，测量时优先显示实际解算帧。只限制本页渲染，不降低全局出帧率。
    // 不占用 FrameHub.onNewFrame 回调，避免干扰导星页的渲染订阅。
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var cameraSeq by remember { mutableStateOf(-1L) }
    var cameraFresh by remember { mutableStateOf(false) }
    var startedViewHere by remember { mutableStateOf<PolarDslrSession?>(null) }
    DisposableEffect(dslr, liveView) {
        onDispose {
            if (dslr != null && startedViewHere === dslr) {
                if (dslr.connected && dslr.viewing()) dslr.toggleView()
                startedViewHere = null
            }
        }
    }
    val correcting = state.phase == PolarAlignController.Phase.CORRECTING || state.geometry != null
    LaunchedEffect(mainCamera, liveView, dslr, busy, sameCamera, correcting) {
        previewBitmap = null
        cameraFresh = false
        cameraSeq = -1L
        var lastSeq = -1L
        val cadence = PolarPreviewCadence()
        while (true) {
            // 微调时叠加标记必须使用解算对应的帧，空闲时直接复用主相机的取景预览。
            if (liveView && (!correcting || !sameCamera || controller.previewFrame == null)) {
                val current = dslr?.live?.value?.takeIf { it.fresh() }
                cameraFresh = current != null
                previewBitmap = current?.preview
                cameraSeq = current?.requestedAt ?: -1L
                delay(150)
                continue
            }
            val guide = if (isDemo || mainCamera) null else FrameHub.latest
            if (guide != null) guideIsUvc = guide.uvcSamples > 0
            val solved = controller.previewFrame.takeIf {
                !isDemo && sameCamera && (mainCamera || busy || state.frameSeq != null)
            }
            val f = solved ?: guide
            cameraFresh = f != null && (mainCamera || FrameHub.isCameraFresh())
            val interval = if (solved == null && cameraFresh && guideIsUvc) uvcIntervalMs else 0
            val remaining = cadence.remainingMs(SystemClock.elapsedRealtime(), interval)
            if (remaining == 0L && f != null && f.seq != lastSeq && (cameraFresh || solved != null)) {
                val bmp = withContext(Dispatchers.IO) {
                    val whitePoint = if (f.uvcSamples > 0) Prefs(context).uvcWhitePoint else 0
                    runCatching { FrameRender.toBitmap(f, whitePoint) }.getOrNull()
                }
                if (bmp != null && (interval == 0 || interval == uvcIntervalMs)) {
                    previewBitmap = bmp
                    cameraSeq = f.seq
                    lastSeq = f.seq
                    cadence.presented(SystemClock.elapsedRealtime())
                }
            }
            // 长间隔仍须及时察觉断流、改值或新的解算帧。
            val untilNext = cadence.remainingMs(SystemClock.elapsedRealtime(), interval)
            delay(if (interval == 0) 250L else untilNext.coerceIn(50L, 250L))
        }
    }

    val scope = rememberCoroutineScope()

    fun warn(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    var siteLat by remember { mutableStateOf("") }
    var siteLon by remember { mutableStateOf("") }

    fun validSite(): Boolean {
        controller.manualSite = false
        if (isDemo || !manual) return true
        if (siteLat.isBlank() && siteLon.isBlank() && Core.client.isReady()) return true
        val lat = siteLat.toDoubleOrNull()
        val lon = siteLon.toDoubleOrNull()
        if (lat == null || lat !in -90.0..90.0 || lon == null || lon !in -180.0..180.0) {
            warn("请填写站点纬度（−90° 至 90°）和经度（−180° 至 180°，东经为正）")
            return false
        }
        controller.latitudeDeg = lat
        controller.longitudeDeg = lon
        controller.manualSite = true
        return true
    }

    fun equipmentFree(): Boolean {
        val guide = Core.engine?.state
        if (guide != null && guide !in listOf(GuideState.IDLE, GuideState.ERROR)) {
            warn("请先停止导星、导星校准或导星助手")
            return false
        }
        if (!isDemo && dslr?.occupied == true) {
            warn("请先结束主相机拍摄或定时任务")
            return false
        }
        return true
    }

    val root = remember { File(context.noBackupFilesDir, "astap") }
    val binary = remember { File(context.applicationInfo.nativeLibraryDir, "libastap_cli.so") }
    val available = remember { android.os.Build.VERSION.SDK_INT >= 26 && binary.canExecute() }
    var savedDatabase by remember {
        val name = settings.getString("database", "")
        mutableStateOf(AstapDatabase.values().firstOrNull { it.name == name })
    }
    var database by remember { mutableStateOf<AstapDatabase?>(null) }
    var checking by remember { mutableStateOf(!isDemo && available && savedDatabase != null) }
    var checkMessage by remember { mutableStateOf("正在检查本地星库…") }
    var libraryWarning by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val db = savedDatabase
        if (checking && db != null) {
            try {
                when (AstapInstaller(root).inspect(db) { checkMessage = it }) {
                    LibraryState.READY, LibraryState.RECOVERED -> database = db
                    LibraryState.ABSENT -> libraryWarning = "未找到上次使用的 $db，请在管理星库中检查"
                    LibraryState.DAMAGED -> libraryWarning = "$db 文件不完整，请在管理星库中重新导入或下载"
                }
            } catch (e: java.io.IOException) {
                libraryWarning = "$db 读取失败，请检查存储空间"
            } finally {
                checking = false
            }
        }
    }
    var blind by remember { mutableStateOf(settings.getBoolean("blind", false)) }
    var showLibrary by remember { mutableStateOf(false) }
    var builtinOnly by remember { mutableStateOf(settings.getBoolean("builtin_only", false)) }
    var catalogRevision by remember { mutableStateOf(0) }
    var catalog by remember(database, builtinOnly, catalogRevision) {
        mutableStateOf<CatalogPlateSolver.CatalogStatus?>(null)
    }
    LaunchedEffect(checking, database, builtinOnly, catalogRevision) {
        if (!isDemo && !checking && database == null) {
            catalog = CatalogPlateSolver.prepare(context, useCustom = !builtinOnly, reload = catalogRevision > 0)
        }
    }
    val solverReady = isDemo || database != null || catalog?.ready == true
    val solverLabel = if (isDemo) null else database?.let { "ASTAP ${it.name}" } ?: catalog?.name
    val solverStatus = if (checking) checkMessage else database?.let { "已启用 ASTAP ${it.name}" } ?: catalog?.note ?: "正在加载星表…"
    val blindStart = database != null && !isDemo && blind
    fun beginMeasurement() {
        if (busy || !solverReady || !equipmentFree()) return
        val camera = if (mainCamera) dslr else null
        if (mainCamera && camera?.ready(liveView) != true) {
            warn(if (liveView) "请先连接单反并开启实时取景，等待画面稳定" else "请先连接单反并确认机身空闲")
            return
        }
        val sensorWidth = if (liveView) liveWidth.toIntOrNull() else null
        if (liveView && (sensorWidth == null || sensorWidth !in 64..100000)) {
            warn("请输入取景范围对应的原图宽度（像素）")
            return
        }
        if (!isDemo && !mainCamera && !guideReady(uvcGuide)) {
            showNoCameraDialog = true
            return
        }
        val cur = pointing.takeIf { Core.client.isReady() }
        // 赤道仪未校准 / 归位 / Home 时 :GR/:GD 会回报 +90° 占位值：它不能当作真实起点。
        val curValid = cur != null && cur.raHours in 0.0..24.0 && cur.decDeg in -89.0..89.0
        val hintRaNum = hintRa.trim().toDoubleOrNull()
        val hintDecNum = hintDec.trim().toDoubleOrNull()
        val hintValid = hintRaNum != null && hintDecNum != null &&
            hintRaNum in 0.0..360.0 && hintDecNum in -89.0..89.0
        // 起点坐标只作解析器的搜索初值，对齐 NINA TPPA：由画面星图解析决定真实指向。
        // 近似起点（手填）> 赤道仪有效指向；都没有时传 NaN，让首点走全天盲解。
        val ra: Double
        val dec: Double
        if (hintValid) {
            ra = hintRaNum!!
            dec = hintDecNum!!
        } else if (curValid) {
            ra = cur!!.raHours * 15.0
            dec = cur.decDeg
        } else {
            ra = Double.NaN
            dec = Double.NaN
        }
        if (!manual && !Core.client.isReady()) {
            // 自动转轴本身就必须连接赤道仪（要发转轴指令）；这与起点指向是否可读是两回事。
            showNoPointingDialog = true
            return
        }
        if (isDemo && !curValid) {
            warn("演示赤道仪读数刷新中，请稍后再试")
            return
        }
        if (!validSite()) return
        val spacing = spacingText.toDoubleOrNull()
        val tolerance = toleranceText.toDoubleOrNull()
        // 实时取景的曝光由机身控制，使用停稳后新请求的帧及其采样时间。
        val exposureMs = when {
            liveView -> 0
            uvcGuide -> uvcIntervalMs
            else -> PolarExposure.parseMs(exposureText)
        }
        if (spacing == null || spacing !in 5.0..40.0 || tolerance == null || tolerance !in 0.0..30.0 || exposureMs == null) {
            val timing = if (uvcGuide) "采样间隔" else "曝光"
            warn("间距 5–40°，${timing} 0.1–30 秒，容差 0–30′（0 表示手动结束）")
            return
        }
        val focalMm = focal.toDoubleOrNull()
        val pixelUm = pixel.toDoubleOrNull()
        val bin = if (liveView || directRaw) 1 else binText.toIntOrNull()
        val pressure = pressureText.toDoubleOrNull()
        val temp = tempText.toDoubleOrNull()
        if (focalMm == null || focalMm !in 1.0..30000.0 || pixelUm == null || pixelUm !in 0.1..100.0 ||
            bin == null || bin !in listOf(1, 2, 4) || pressure == null || pressure !in 0.0..1200.0 ||
            temp == null || temp !in -60.0..60.0) {
            showParams = !mainCamera
            warn(if (liveView || directRaw) "请填写主镜焦距和单反像元尺寸" else "请检查焦距、像元、合并倍率（1、2、4）")
            return
        }
        controller.manual = manual
        controller.direction = direction
        controller.gear = gear
        measuredSession = camera
        measuredLive = liveView
        if (camera != null) {
            settings.edit().putString("dslr_focal", focal).putString("dslr_pixel", pixel)
                .putString("dslr_bin", binText).apply {
                    if (liveView) putString("dslr_width", liveWidth)
                }.apply()
        }
        controller.uvcGuide = uvcGuide
        controller.frameProvider = if (camera == null) null else {
            { camera.sample(context.contentResolver, exposureMs, sensorWidth) { msg ->
                logsFlow.update { (it + msg).takeLast(40) }
            } }
        }
        controller.cameraReady = { camera?.ready(liveView) ?: guideReady(uvcGuide) }
        controller.frameProviderName = sourceName
        controller.cameraFailureHint = when {
            liveView -> "请检查 USB 连接及实时取景是否仍在更新"
            camera?.fuji == true -> "请检查富士 USB 联机模式、单拍、手动对焦及 JPEG 画质"
            else -> "请检查 USB 连接，确认机身没有其他拍摄任务"
        }
        controller.focalMm = focalMm
        controller.pixelUm = pixelUm
        controller.pointSpacingDeg = spacing
        controller.toleranceArcMin = tolerance
        controller.automaticRefresh = automaticRefresh
        controller.correctForRefraction = !refractedPole
        controller.bin = bin
        controller.exposureMs = exposureMs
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
                Text(sourceName,
                    fontSize = 11.sp, color = c.ok, maxLines = 1)
            }
            if (busy) {
                BeichenButton("STOP 停止", onClick = { controller.stop() }, variant = BeichenButtonVariant.Danger)
            } else if (!isDemo && state.resumePlan == null) IconButton(enabled = !checking, onClick = {
                showLibrary = true
            }) {
                Icon(
                    Icons.Rounded.CloudDownload,
                    contentDescription = "管理星库",
                    tint = if (solverReady) c.ok else c.accent,
                )
            }
        }

        val scroll = rememberScrollState()
        val previewScroll = rememberScrollState()
        LaunchedEffect(state.phase, state.action, state.resumePlan) {
            scroll.scrollTo(0)
            if (busy) previewScroll.scrollTo(0)
        }

        @Composable
        fun previewPane() {
            CameraPreviewCard(
                bitmap = previewBitmap, seq = cameraSeq, fresh = cameraFresh, isDemo = isDemo, mainCamera = mainCamera,
                liveView = liveView, dslrConnected = dslr != null, directRaw = directRaw,
                uvcIntervalSeconds = uvcSeconds.takeIf { uvcGuide },
                onJpegHelp = { showJpegHelp = true },
                geometry = state.geometry.takeIf { isDemo || (sameCamera && state.frameSeq == cameraSeq) },
            )

            SampleSlotsCard(samples = samples)

            CurrentPointingCard(pointing = pointing)
        }

        @Composable
        fun measurementStatus() {
            if (state.phase == PolarAlignController.Phase.MEASURING) ProgressCard(state)
            if (state.canJog) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (toward in SweepDirection.entries) {
                        HoldActionButton(
                            text = "按住${toward.label}",
                            onHoldStart = { controller.beginJog(toward) },
                            onHoldEnd = { controller.endJog(toward) },
                            enabled = state.jogging == null || state.jogging == toward,
                            modifier = Modifier.weight(1f), height = 44.dp,
                        )
                        if (toward == SweepDirection.EAST) BeichenButton(
                            "停轴", { controller.endJog() }, variant = BeichenButtonVariant.Danger,
                            enabled = state.jogging != null,
                        )
                    }
                }
                Text("48× · 松手停轴，每次最多约 8 秒。可多次按住，到位后再采点。",
                    color = c.textSecondary, fontSize = 12.sp)
            }
            if (state.action != null) {
                BeichenButton(
                    text = if (state.action == PolarAlignController.Action.RETRY) "原位重拍第 ${state.step + 1} 点"
                        else "已停稳，采集第 ${state.step + 1} 点",
                    onClick = { controller.advance() }, enabled = state.jogging == null, modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.message.isNotBlank() && state.phase != PolarAlignController.Phase.MEASURING) {
                Text(state.message, color = when {
                    state.phase == PolarAlignController.Phase.ERROR -> c.danger
                    state.autoCompleted -> c.ok
                    else -> c.textSecondary
                }, fontSize = 13.sp)
            }
            state.resumePlan?.let { plan ->
                val point = plan.startIndex + 1
                Text("已保留前 ${plan.startIndex} 点 · " +
                    if (plan.moveFirst) "继续后将沿赤经轴${controller.direction.label}转 ${controller.pointSpacingDeg}°"
                    else "已到第 $point 点，继续时原位重拍",
                    color = c.textPrimary, fontSize = 14.sp)
                BeichenButton("继续第 $point 点", onClick = { showResumeWarning = true },
                    enabled = solverReady && sameCamera && (!mainCamera || dslr?.ready(liveView) == true),
                    modifier = Modifier.fillMaxWidth())
                BeichenButton("放弃本轮，重新设置", onClick = { controller.discardMeasurement() },
                    variant = BeichenButtonVariant.Tonal, modifier = Modifier.fillMaxWidth())
            }
            state.declinationWarning?.let { Text(it, fontSize = 13.sp, color = c.warn) }
            state.result?.let { result ->
                if (!busy && !state.unstable && !state.nearEastWest &&
                    solverReady && result.solverLabel == solverLabel &&
                    sameCamera && (!mainCamera || dslr?.ready(liveView) == true)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton("刷新一次", onClick = { if (equipmentFree()) controller.startCorrection(single = true) },
                            modifier = Modifier.weight(1f))
                        BeichenButton("连续微调", onClick = { if (equipmentFree()) controller.startCorrection() },
                            variant = BeichenButtonVariant.Tonal, modifier = Modifier.weight(1f))
                    }
                }
                ResultCard(result, state.phase, state.liveError, state.reticle, state.nearEastWest, state.autoCompleted, state.unstable)
                if (isDemo) DemoAdjustCard(controller)
            }
        }

        @Composable
        fun controls() {
            if (!busy && state.resumePlan == null) {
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
                    choice("导星相机", "单反 / 微单", mainCamera) {
                        mainCamera = it
                        settings.edit().putBoolean("use_dslr", it).apply()
                    }
                    if (mainCamera) {
                        if (supportsLive) choice("拍照回传", "实时取景", liveView) {
                            preferLive = it
                            settings.edit().putBoolean("dslr_live", it).apply()
                        } else if (!directRaw) {
                            Text("机身未提供 USB 取景，使用拍照回传。", color = c.textSecondary, fontSize = 12.sp)
                        }
                        if (dslr == null) {
                            BeichenButton("前往主相机连接单反", onClick = onOpenDslr,
                                modifier = Modifier.fillMaxWidth(), variant = BeichenButtonVariant.Tonal)
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (dslr.occupied) "${dslr.model} · 拍摄或定时任务中" else "${dslr.model} · 已连接",
                                    color = if (dslr.occupied) c.warn else c.ok, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                if (liveView) TextButton(enabled = !dslr.occupied, onClick = {
                                    if (dslr.connected && !dslr.occupied) {
                                        startedViewHere = if (dslr.viewing()) null else dslr
                                        dslr.toggleView()
                                    }
                                }) { Text(if (dslr.viewing()) "关闭取景" else "开启取景") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KeypadInput("焦距 mm", focal, Modifier.weight(1f)) { focal = it }
                                KeypadInput("像元 µm", pixel, Modifier.weight(1f)) { pixel = it }
                                if (liveView) {
                                    KeypadInput("原图宽度 px", liveWidth, Modifier.weight(1f), allowSign = false,
                                        allowDecimal = false) { liveWidth = it }
                                } else if (!directRaw) {
                                    KeypadInput("合并 Bin", binText, Modifier.weight(1f)) { binText = it }
                                }
                            }
                            if (liveView) Text("请关闭数码变焦，填写取景范围对应的原图宽度。例如原图 6000 × 4000，填 6000。",
                                fontSize = 12.sp, color = c.textSecondary)
                        }
                    }
                    libraryWarning?.let { Text(it, color = c.warn, fontSize = 12.sp) }
                    TextButton(enabled = !checking, onClick = { showLibrary = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(solverStatus, color = if (solverReady) c.ok else c.warn,
                            modifier = Modifier.weight(1f), fontSize = 13.sp)
                        Text("管理星库")
                    }
                    if (!solverReady && catalog == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
                    } else if (!solverReady) {
                        TextButton(onClick = { catalogRevision++ }) { Text("重新加载星表") }
                    }
                    if (database != null) {
                        choice("附近解析", "首点全天盲解", blind) {
                            blind = it
                            settings.edit().putBoolean("blind", it).apply()
                        }
                    }
                }
                choice("自动转轴", "手动采点", manual) { manual = it }
                choice("赤经向东 +", "赤经向西 −", direction == SweepDirection.WEST) {
                    direction = if (it) SweepDirection.WEST else SweepDirection.EAST
                }
                if (manual) {
                    Text("请保持恒星跟踪并锁定赤纬。转轴后点确认。已连接时读取架台行程，未连接时用照片估算。" +
                        if (blindStart) "首点无需输入指向。" else "起点可留空或填近似值。",
                        color = c.textSecondary, fontSize = 12.sp)
                    if (!blindStart) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadInput("起点赤经（°）", hintRa, Modifier.weight(1f)) { hintRa = it }
                        KeypadInput("起点赤纬（°）", hintDec, Modifier.weight(1f)) { hintDec = it }
                    }
                    if (!isDemo) {
                        Text("站点坐标 · 已连接赤道仪时可留空自动读取", fontSize = 12.sp, color = c.textSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KeypadInput("纬度（北纬为正）", siteLat, Modifier.weight(1f)) { siteLat = it }
                            KeypadInput("经度（东经为正）", siteLon, Modifier.weight(1f)) { siteLon = it }
                        }
                    }
                } else {
                    choice("慢速 48×", "半速 ½ MAX", gear == 8) { gear = if (it) 8 else 7 }
                    if (gear == 7) Text("慢速会分段转轴，短暂停稳后继续，到达目标再拍照。", color = c.textSecondary, fontSize = 12.sp)
                    Text(
                        "起点坐标（可选）：赤道仪未校准或指向读数无效（如回报 +90°）时留空即可，" +
                            "首点自动全天盲解；也可填当前视场大致坐标加快解析。",
                        color = c.textSecondary, fontSize = 12.sp,
                    )
                    if (!blindStart) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadInput("近似赤经（°）", hintRa, Modifier.weight(1f)) { hintRa = it }
                        KeypadInput("近似赤纬（°）", hintDec, Modifier.weight(1f)) { hintDec = it }
                    }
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
                        if (uvcGuide) {
                            KeypadInput("采样间隔（秒）", uvcSeconds, Modifier.weight(1f), allowSign = false) { value ->
                                val ms = PolarExposure.parseMs(value)
                                if (ms == null) {
                                    warn("采样间隔应在 0.1–30 秒之间")
                                } else {
                                    uvcIntervalMs = ms
                                    // 三点测完也能给「刷新一次」和「连续微调」更改间隔。
                                    if (controller.uvcGuide) controller.exposureMs = ms
                                    settings.edit { putInt("uvc_interval_ms", ms) }
                                }
                            }
                        } else if (!liveView) {
                            KeypadInput("曝光（秒）", exposureText, Modifier.weight(1f)) { exposureText = it }
                        }
                        KeypadInput("容差（′）", toleranceText, Modifier.weight(1f)) { toleranceText = it }
                    }
                }

                // 「参数」折叠面板：光学 / 天极参考
                TextButton(onClick = { showParams = !showParams }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (mainCamera) "天极参考" else "参数（光学 / 天极参考）", modifier = Modifier.weight(1f), color = c.textPrimary)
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
                        if (!mainCamera) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                if (refractedPole) "含大气折射抬升，低高度更贴合实际指向" else "几何天极",
                                fontSize = 11.sp, color = c.textMuted, modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                choice("测完按需刷新", "测完连续微调", automaticRefresh) {
                    automaticRefresh = it
                    settings.edit().putBoolean(refreshKey, it).apply()
                }
                Text(if (automaticRefresh) "每次微调采样前等待停稳。连续两帧达标后停止，容差填 0 可持续刷新。"
                    else "完成三点后暂停拍摄。调好螺丝再点「刷新一次」，每次只拍一张。",
                    fontSize = 12.sp, color = c.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton(
                        text = "开始三点测量",
                        onClick = { showStartWarning = true },
                        icon = Icons.Rounded.Explore,
                        variant = BeichenButtonVariant.Primary,
                        modifier = Modifier.weight(1f),
                        enabled = !busy && solverReady && (!mainCamera || (dslr?.ready(liveView) == true &&
                            (!liveView || cameraFresh))),
                    )
                }
                Text("附近未匹配时优先用原图盲解。每点最多自动拍摄 3 次。",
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

    if (showJpegHelp && !directRaw) {
        AlertDialog(
            onDismissRequest = { showJpegHelp = false },
            containerColor = c.surface,
            title = { Text("JPEG 怎么设置？", color = c.textPrimary) },
            text = {
                val instructions = when {
                    dslr?.fuji == true -> "富士请选择 USB 联机拍摄 AUTO 或 FIXED，切到照片模式、M 档、单拍和手动对焦（MF）。使用全幅面 JPEG，单张需小于 32 MiB。测量仅读取本次回传的照片，机身可能不留副本。"
                    dslr?.canon == true -> "佳能 EOS 请插入可写存储卡，使用 M 档、单拍和手动对焦。画质选择 JPEG 大（L）或 RAW + JPEG 大（L）。手机会从卡中读取本次拍摄的 JPEG。"
                    dslr?.sony == true -> "在机身选择全尺寸 JPEG。将电脑遥控的保存目的地设为「电脑+拍摄装置」或「仅电脑」，确保传输格式包含 JPEG。"
                    dslr == null || dslr.model.contains("D5100", ignoreCase = true) ->
                        "尼康 D5100 · 普通 PTP\n按 MENU → 拍摄菜单（相机图标）\n① 图像品质 → JPEG 精细\n② 图像尺寸 → 大（L，4928 × 3264）" +
                            "\n\n也可在「主相机 → 设备」选择 FReLIT RAW14 并重连。直读模式无需设置 JPEG。" +
                            if (dslr == null) "\n\n其他机型请选择全尺寸 JPEG。索尼电脑遥控的保存目的地需包含电脑。" else ""
                    else -> "在机身拍摄菜单中选择「图像品质」或「画质」，选 JPEG 精细，图像尺寸选大（L）。"
                }
                Text(
                    "在相机机身上设置。三点极轴会自动通过 USB 读取新照片，无需在 App 内打开回传开关。\n\n" +
                        instructions + "\n\n建议先用单独的 JPEG 测试，避免只拍 RAW。拍摄失败时保持指向，按提示原位重拍。",
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    color = c.textPrimary, fontSize = 15.sp, lineHeight = 22.sp,
                )
            },
            confirmButton = { TextButton(onClick = { showJpegHelp = false }) { Text("知道了") } },
        )
    }

    if (showResumeWarning && state.resumePlan != null) {
        val plan = checkNotNull(state.resumePlan)
        AlertDialog(
            onDismissRequest = { showResumeWarning = false },
            containerColor = c.surface,
            title = { Text("继续第 ${plan.startIndex + 1} 点", color = c.textPrimary) },
            text = {
                val path = when {
                    isDemo -> "继续使用模拟星场。"
                    manual -> "确认没有改变暂停时的指向、站点和光路。请保持跟踪，按页面提示操作。"
                    else -> "将复核架台指向和跟踪。请确认后续路径避开翻转、限位和碰撞。"
                }
                val next = if (plan.moveFirst) "下一步沿赤经轴${direction.label}转 $spacingText°。"
                    else "下一步原位重拍，不重复转轴。"
                Text("$path\n\n$next", color = c.textPrimary)
            },
            confirmButton = { TextButton(onClick = {
                showResumeWarning = false
                if (equipmentFree()) controller.resumeMeasurement()
            }) { Text("确认继续") } },
            dismissButton = { TextButton(onClick = { showResumeWarning = false }) { Text("取消") } },
        )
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
                    else if (manual && Core.client.isReady()) "请保持恒星跟踪，锁定赤纬。第 1 点完成后，可按住本页方向键转赤经轴，松手停轴。请确认路径避开限位和碰撞。"
                    else if (manual) "请自行保持恒星跟踪。每次只转赤经轴，按提示确认停稳。"
                    else "将开启恒星跟踪，从当前视场拍第 1 点，再沿赤经轴${direction.label}移动两次，每次 ${spacingText}°。请确认全程避开中天翻转、限位和碰撞，随时准备在架台上停机。") +
                        (when {
                            directRaw -> "\n\n每次采样会触发 D5100 快门，直接读取 RAW14，不保存照片。" +
                                if (automaticRefresh) "调整时将连续拍摄，直到达标或手动停止。" else "三点测完后按需刷新。"
                            liveView -> "\n\n使用单反实时取景，曝光由机身控制，不触发拍照。"
                            mainCamera && automaticRefresh -> "\n\n请先在机身选择全尺寸 JPEG。单反会连续拍照，直到达标或手动停止。"
                            mainCamera -> "\n\n请先在机身选择全尺寸 JPEG。三点测完后暂停拍摄，按需刷新。"
                            else -> ""
                        }) +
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
                        "导星相机当前没有出帧。请在「导星」页打开相机，或将本页画面来源切换为「单反 / 微单」。",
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
                Text("自动转轴需要先连接赤道仪", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.danger)
            },
            text = {
                Text(
                    "「自动转轴」要由赤道仪驱动赤经轴转动，当前没有可用的赤道仪链路。\n\n" +
                        "请连接赤道仪后重试；或切换到「手动采点」：手动模式不需要赤道仪，只需相机出画面，" +
                        "首点可留空自动全天盲解，也可填写近似起点坐标。",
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
            mainCamera -> controller.previewFrame.takeIf { sameCamera }
            else -> FrameHub.latest
        }
        AstapLibraryDialog(root, available, database,
            if (liveView) previewBitmap?.let { ((liveWidth.toIntOrNull() ?: 0) * it.height.toDouble() / it.width).toInt() } ?: 0
            else frame?.let { (it.height * it.pixelScaleFactor).toInt() } ?: 0,
            focal.toDoubleOrNull() ?: 0.0, pixel.toDoubleOrNull() ?: 0.0, if (liveView || directRaw) 1 else binText.toIntOrNull() ?: 0,
            solverStatus = solverStatus, solverReady = solverReady, hasCustom = catalogState.installed,
            previous = savedDatabase,
            onInvalid = {
                libraryWarning = "$it 文件异常，请重新导入或下载"
                database = null
            },
            onUseCsv = { useBuiltin ->
                libraryWarning = null
                savedDatabase = null
                database = null
                builtinOnly = useBuiltin
                settings.edit().remove("database").putBoolean("builtin_only", useBuiltin).apply()
                showLibrary = false
            },
            onSelect = {
                libraryWarning = null
                savedDatabase = it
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
                        builtinOnly = false
                        settings.edit().putBoolean("builtin_only", false).apply()
                        catalogRevision++
                    }
                }
            },
            onDelete = {
                if (StarCatalogManager.delete(context)) {
                    catalogState = StarCatalogManager.state(context)
                    catalogRevision++
                    dlMessage = "已删除自定义 CSV 星表"
                } else dlMessage = "删除自定义 CSV 失败"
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
    liveView: Boolean,
    dslrConnected: Boolean,
    directRaw: Boolean,
    uvcIntervalSeconds: String?,
    onJpegHelp: () -> Unit,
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
                mainCamera && !dslrConnected -> c.warn to "单反未连接"
                liveView && bitmap == null -> c.accent to "等待取景画面"
                liveView -> c.ok to "单反取景"
                mainCamera && bitmap == null -> c.accent to "等待首次拍摄"
                !fresh || bitmap == null -> c.danger to "未检测到相机帧"
                uvcIntervalSeconds != null -> c.ok to "UVC · 间隔 $uvcIntervalSeconds 秒"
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
                    if (mainCamera && !liveView && !isDemo && !directRaw) {
                        TextButton(onClick = onJpegHelp) { Text("JPEG 怎么设置？", color = c.accent) }
                    }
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
            else if (directRaw) "每次采样从 D5100 内存直读 RAW14。使用主相机增益，按原始像元尺寸填写，缩放由应用处理。"
            else if (mainCamera && !dslrConnected) "用 USB 连接单反，在「相机」页连接后，从工具中心重新打开三点极轴。"
            else if (liveView) "使用机身实时取景，不触发快门。暗星不足时可切换到拍照回传。"
            else if (mainCamera) "在机身选择全尺寸 JPEG。测量时，应用会自动读取每次曝光的新照片。"
            else if (uvcIntervalSeconds != null) "按间隔取最新画面，UVC 快门不变。测量时显示实际解算帧。"
            else "测量时显示用于解析的导星画面。如无星点，请先在导星页检查相机和对焦。",
            fontSize = 11.sp, lineHeight = 16.sp, color = c.textMuted,
        )
        if (bitmap != null && seq > 0) {
            // 单反回传帧的 seq 沿用曝光开始时间（实时取景为请求时间）作为帧标识，
            // 与解算 state.frameSeq / 几何叠加对帧；显示成“帧序号”会露出一串毫秒时间戳。
            val caption = if (mainCamera) {
                val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                    .format(java.util.Date(seq))
                "取帧时间 $clock"
            } else {
                "帧序号 $seq"
            }
            Text(caption, fontSize = 10.sp, color = c.textMuted)
        }
    }
}

/**
 * IndigoObservatory校正几何叠加：⊕ 参考星、A 方位落点、◎ 目标位置、高度落点及虚线调整路径。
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
                if (failed.failedPhase == PolarSamplePhase.CAPTURING && !failed.failure.isNullOrBlank())
                    failed.failure else "诊断：${adviceText(adviceFor(details.reason))}$stars",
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
        PolarSamplePhase.REPOSITION -> "待核对位置" to c.warn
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
            when {
                phase == PolarAlignController.Phase.CORRECTING -> "实时误差"
                live != null -> "微调结果"
                else -> "测量结果"
            },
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
        // IndigoObservatory误差瞄准镜：1-2-5-10 阶梯刻度，把当前误差点画在「东/上」坐标里，移向圆心即校准
        if (reticle != null && !unstable && !nearEastWest) {
            Text("误差瞄准镜（把点移向圆心 · 正东向右/正上向上）", fontSize = 12.sp, color = c.textSecondary)
            Spacer(Modifier.height(6.dp))
            ReticleView(reticle, Modifier.fillMaxWidth().height(150.dp))
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            (if (shown.quality > 0.0) shown.solverLabel?.let { "$it · " }.orEmpty() +
                "最低匹配率 %.0f%%".format(shown.quality * 100) else shown.solverLabel.orEmpty()) +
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

private fun guideReady(uvc: Boolean): Boolean =
    FrameHub.isCameraFresh() && FrameHub.latest?.let { (it.uvcSamples > 0) == uvc } == true

/**
 * 非 UVC 导星相机沿用原曝光设置。UVC 的极轴间隔由本页单独管理。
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
