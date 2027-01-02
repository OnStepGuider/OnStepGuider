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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.ui.components.ConsoleDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import com.beichen.guider.dslr.DslrBurst
import com.beichen.guider.dslr.DslrShot
import com.beichen.guider.dslr.FrelitD5100Camera
import com.beichen.guider.dslr.FrelitRaw
import com.beichen.guider.dslr.FujiLiveResume
import com.beichen.guider.guide.CaptureDither
import com.beichen.guider.observing.CapturePause
import com.beichen.guider.observing.CaptureRun
import com.beichen.guider.observing.PhoneThermals
import com.beichen.guider.link.PtpCameraLink
import com.beichen.guider.link.NikonZ30
import com.beichen.guider.link.PtpPhotoFiles
import com.beichen.guider.storage.PhonePhoto
import com.beichen.guider.storage.PhotoFolder
import com.beichen.guider.storage.PhotoFolders
import com.beichen.guider.storage.canPreviewPhoto
import com.beichen.guider.link.PhotoDestination
import com.beichen.guider.link.PhotoStorage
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
import com.beichen.guider.ui.components.CameraDialOption
import com.beichen.guider.ui.components.HorizontalCameraRuler
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.components.StatusPill
import com.beichen.guider.ui.components.VerticalCameraRuler
import com.beichen.guider.ui.components.findNearestDialIndex
import com.beichen.guider.ui.components.isTwoPaneLayout
import com.beichen.guider.ui.components.switchBeichenTab
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** 机身只会报告 BULB，不会告诉手机应该曝光多久。B 门秒数必须由本次会话明确设置。 */
internal data class TetherExposureUi(
    val timedShutters: List<Double>,
    val maxTimed: Double,
    val supportsBulb: Boolean,
    val inBulb: Boolean,
    val bodySeconds: Double?,
    val bulbSeconds: Double?,
    val allowUnknownShutter: Boolean,
) {
    val seconds = if (inBulb) bulbSeconds?.takeIf {
        supportsBulb && PtpCameraLink.needsBulbMode(it, maxTimed) && it <= PtpCameraLink.MAX_BULB_EXPOSURE_SEC
    } else bodySeconds

    // EOS 可以沿用机身 M 档。富士驱动会在拍摄前写入快门，不能用占位时长代替未知读数。
    fun ready(input: String): Boolean = when {
        seconds != null -> input.toDoubleOrNull() == seconds
        else -> allowUnknownShutter && !inBulb && input.isBlank()
    }

    fun dialSeconds(): List<Double> {
        val timed = timedShutters.ifEmpty { listOfNotNull(bodySeconds) }
        if (!supportsBulb) return timed
        val long = listOf(60.0, 120.0, 180.0, 300.0, 600.0).filter { PtpCameraLink.needsBulbMode(it, maxTimed) }
        return (timed + long + listOfNotNull(seconds)).distinct().sorted()
    }
}


/**
 * 单反 / 微单相机控制工作台（USB OTG + PTP，包括尼康、佳能 EOS、富士与索尼 PC Remote）。
 *
 * 嵌入 MainActivity 共享舞台后，切页时 PtpCameraLink 连接、定时/连拍任务和 USB 授权广播全程保活不断开。
 */
class DslrControlFragment : Fragment(), BeichenTabPage {

    companion object {
        private const val ARG_EMBEDDED = "embedded"
        private const val MIN_BURST_GAP_SEC = 2
        private const val PREFS_NAME = "beichen_dslr_prefs"
        private const val KEY_SHUTTER = "shutter_input"
        private const val KEY_ISO = "iso_input"
        private const val KEY_SAVE_PHONE = "save_to_phone"
        private const val KEY_BURST_GAP = "burst_gap"
        private const val KEY_BURST_TARGET = "burst_target"
        private const val KEY_D5100_FRELIT = "d5100_frelit"
        private const val KEY_FRELIT_GAIN = "frelit_gain"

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
    private var polarSession: PolarDslrSession? = null

    // USB 异常时驱动可能已清空设备。每次连接只保留型号标识和驱动，不持有 UsbDevice。
    private class CameraUsage(dev: UsbDevice, private val frelit: Boolean) {
        private val vid = dev.vendorId
        private val pid = dev.productId

        fun record(stage: Stage) {
            runCatching { EquipmentUsage.dslr(vid, pid, frelit, stage) }
        }

        fun shot(success: Boolean) = record(if (success) Stage.CAPTURED else Stage.CAPTURE_FAILED)
        fun liveResume(restored: Boolean) = EquipmentUsage.fujiLiveResume(vid, pid, restored)
    }

    private var activeUsage: CameraUsage? = null

    // ---- FReLIT 1.3.0 原生 RAW14 驱动（仅 Nikon D5100 04B0:0429 / v1.01b）----
    private var frelit: FrelitD5100Camera? = null
    private var frelitDeviceId: Int = -1
    @Volatile private var frelitPreviewCancel: AtomicBoolean? = null
    @Volatile private var frelitShotCancel: AtomicBoolean? = null
    @Volatile private var frelitLiveToken: Any? = null
    private val linkAlive get() = ptp.isConnected || frelit != null
    /** 固件匹配的 D5100 默认使用 RAW14，普通 PTP 仅在用户显式选择时开启。 */
    private var d5100Frelit by mutableStateOf(true)

    /** 异步释放 FReLIT 会话：先置取消标志让在途曝光/预览退出，再交给后台线程等原生清理完成。 */
    private fun releaseFrelit() {
        val cam = frelit
        frelit = null
        frelitDeviceId = -1
        frelitPreviewCancel?.set(true)
        frelitPreviewCancel = null
        frelitShotCancel?.set(true)
        frelitShotCancel = null
        frelitLiveToken = null
        liveRunning = false
        if (cam != null) {
            cam.onLinkLost = null
            Thread({ runCatching { cam.close() } }, "FReLIT-Close").start()
        }
    }

    private fun refreshFrelitReadouts() {
        val sec = shutterInput.trim().toDoubleOrNull() ?: 1.0
        val gain = (isoInput.trim().toIntOrNull() ?: FrelitD5100Camera.DEFAULT_GAIN)
            .coerceIn(FrelitD5100Camera.MIN_GAIN, FrelitD5100Camera.MAX_GAIN)
        shutterReadout = fmtSec(sec)
        isoReadout = "增益 $gain"
        batteryReadout = "—"
        shutterMinSec = FrelitD5100Camera.MIN_EXPOSURE_SEC
        shutterMaxSec = FrelitD5100Camera.MAX_EXPOSURE_SEC
        shutterCapSource = "FReLIT RAW14"
        shutterCapText = "FReLIT 原生快门 232µs~3600s（直接设定数值，无需 B 门二次触发）"
        isoSupported = emptyList()
    }

    private fun releasePolarSession() {
        val session = polarSession ?: return
        Core.polarDslr.compareAndSet(session, null)
        session.release()
        polarSession = null
        // 拔线时打开的输入框、写入确认和照片都属于旧机身。
        keypadReq = null
        shutterWarnSec = null
        isoWarnVal = null
        photoDialogOpen = false
        photoDialogBitmap = null
        photoStorage = PhotoStorage.offline
        storageOpen = false
        tetherSettingsBusy = false
        beforeTether?.let { (previousShutter, previousIso) ->
            shutterInput = previousShutter
            ptpIso = previousIso
            beforeTether = null
            tetherExposure = null
            tetherBulbSeconds = null
        }
    }
    private var pendingDevice: UsbDevice? = null
    private var awaitingPermission = false
    private var pendingAttachedBeforeCreate: UsbDevice? = null

    // ---- 协程句柄（切页保活，仅 onDestroy 或断联时清理） ----
    private var liveJob: Job? = null
    private var timerJob: Job? = null
    private var burstJob: Job? = null
    internal var captureRun by mutableStateOf<CaptureRun?>(null)
        private set
    internal val monitorPreview get() = previewBitmap.takeIf { connected }
    internal val monitorCamera get() = when {
        !connected -> null
        frelit != null -> "D5100 · RAW14"
        sonyConnected -> "索尼"
        tetherConnected -> ptp.tetherBrand
        else -> "单反 / 微单"
    }
    internal val monitorLive get() = connected && liveRunning
    private fun plannedExposureMs(): Long? =
        shutterInput.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * 1000).toLong().coerceAtLeast(1L) }
    private var singleCaptureJob: Job? = null
    private var keepAliveJob: Job? = null
    private var previewLoadJob: Job? = null
    @Volatile
    private var captureInFlight: Boolean = false
    @Volatile
    private var captureCancelRequested: Boolean = false
    private var lastPhotoBytes: ByteArray? = null
    private var pendingPhoneJpeg: ByteArray? = null
    private var lastPhonePhoto: PhonePhoto? = null
    private var lastFits: PhonePhoto? = null

    private enum class ExposureParam { SHUTTER, ISO }
    private enum class LandPanelMode { SHUTTER, ISO, SCHEDULE, DEVICE, NONE }

    // ---- Compose 可观察 UI 状态 ----
    private var connected by mutableStateOf(false)
    private var connecting by mutableStateOf(false)
    private var statusText by mutableStateOf("未连接")
    private var deviceInfoText by mutableStateOf("尚未读取设备信息")
    private var rightTabIdx by mutableIntStateOf(0)
    private var activeExposureParam by mutableStateOf(ExposureParam.SHUTTER)
    private var landPanelMode by mutableStateOf(LandPanelMode.SHUTTER)

    private var shutterReadout by mutableStateOf("—")
    private var isoReadout by mutableStateOf("—")
    private var batteryReadout by mutableStateOf("—")

    private var shutterMinSec by mutableStateOf(1.0 / 8000.0)
    private var shutterMaxSec by mutableStateOf(30.0)
    private var shutterCapSource by mutableStateOf("默认值")
    private var shutterCapText by mutableStateOf("最小快门：连接后读取")
    private var isoSupported by mutableStateOf<List<Int>>(emptyList())

    private var shutterInput by mutableStateOf("1")
    private var ptpIso by mutableStateOf("800")
    private var frelitGain by mutableStateOf(FrelitD5100Camera.DEFAULT_GAIN.toString())
    private var isoInput: String
        get() = if (frelit != null) frelitGain else ptpIso
        set(value) {
            if (frelit != null) frelitGain = value else ptpIso = value
        }
    private var photoStorage by mutableStateOf(PhotoStorage.offline)
    private var storageOpen by mutableStateOf(false)
    private val sonyConnected get() = connected && frelit == null && ptp.isSonyCamera
    private val tetherConnected get() = connected && frelit == null && ptp.isTetherCamera
    private val fujiConnected get() = tetherConnected && ptp.isFujiCamera
    // 联机机身读数与 B 门时长只属于本次连接，不能覆盖其他相机的曝光偏好。
    private var beforeTether: Pair<String, String>? = null
    @Volatile private var tetherSettingsBusy = false
    private var tetherExposure by mutableStateOf<TetherExposureUi?>(null)
    private var tetherBulbSeconds: Double? = null
    private val canPreview get() = !tetherConnected || liveRunning || ptp.tetherLiveViewSupported
    private val isoLabel get() = if (tetherConnected && isoInput.isBlank()) {
        if (isoReadout == "自动") "自动" else "机身"
    } else isoInput
    private val d5100Ptp get() = frelit == null && ptp.connectedDevice?.let { FrelitD5100Camera.matches(it) } == true
    private val phoneTarget get() = photoStorage.phone
    private fun storageLabel(short: Boolean) = photoStorage.label(short)
    private val previewIcon get() = when {
        waitingFujiView -> Icons.Rounded.Stop
        canPreview -> Icons.Rounded.PlayArrow
        else -> Icons.Rounded.VideocamOff
    }
    private val previewAction get() = when {
        waitingFujiView -> "停止预览"
        canPreview -> "开启相机预览"
        else -> null
    }
    private val previewPrompt get() = when {
        connecting -> "正在连接相机…"
        frelit != null && connected -> "D5100 · RAW14 直读\n开启相机预览"
        connected && d5100Ptp -> "D5100 · 普通 PTP\n开启相机预览"
        connected && ptp.connectedDevice?.let { NikonZ30.matches(it.vendorId, it.productId) } == true ->
            "尼康 Z30 · 开启取景\n照片 M 档 · 手动对焦 · JPEG"
        tetherConnected && tetherExposure?.inBulb == true && tetherExposure?.supportsBulb != true -> "${ptp.tetherBrand} · USB B 门不可用\n请切换至 M 档后刷新"
        tetherConnected && tetherExposure?.inBulb == true && tetherExposure?.seconds == null -> "${ptp.tetherBrand} · B 门\n请先指定曝光时长"
        sonyConnected -> "${ptp.info?.model ?: "索尼"} · 开启取景"
        tetherConnected && !canPreview -> "${ptp.tetherBrand} · 无 USB 取景\n请在机身取景或试拍"
        waitingFujiView -> "富士 · 正在等待取景画面…\n点按停止"
        fujiConnected -> "富士 · 开启取景\n照片 M 档 · 单拍 · MF · JPEG"
        tetherConnected -> "佳能 EOS · 开启取景\n插卡 · 照片模式 · 手动对焦"
        connected -> "开启相机预览"
        else -> if (previewHint == "未开启预览") "尼康 Z30 选「MTP/PTP」 · 佳能 EOS 选照片模式\n富士选「USB 联机拍摄」\n索尼选「电脑遥控」或「遥控拍摄」" else previewHint
    }
    private var delayClockInput by mutableStateOf("")
    private var burstEnabled by mutableStateOf(false)
    private var burstGapInput by mutableStateOf("2")
    /** 连拍目标张数输入（0 或空 = 不限张数，一直拍到手动停止）。 */
    private var burstTargetInput by mutableStateOf("0")

    private var liveRunning by mutableStateOf(false)
    private var awaitingFujiFrame by mutableStateOf(false)
    private val waitingFujiView get() = awaitingFujiFrame && liveRunning && fujiConnected
    private var timerRunning by mutableStateOf(false)
    private var timerButtonLabel by mutableStateOf("开始定时")
    private var timerHintText by mutableStateOf("输入 24 小时制时刻（如 22:30），到点自动触发拍摄；已过则顺延到明天。")
    private var burstRunning by mutableStateOf(false)
    private var bulbExposing by mutableStateOf(false)
    private var bulbProgressText by mutableStateOf("")
    private var bulbProgressFraction by mutableFloatStateOf(0f)
    private var singleCapturing by mutableStateOf(false)

    private var previewBitmap by mutableStateOf<Bitmap?>(null)
    private var focusOpen by mutableStateOf(false)
    private var focusZoom by mutableIntStateOf(1)
    private val shooting get() = captureInFlight || singleCapturing || burstRunning || bulbExposing
    private val focusBusy get() = shooting || polarSession?.reading == true
    private val storageBusy get() = focusBusy || connecting || timerRunning || tetherSettingsBusy ||
        (::ptp.isInitialized && ptp.isCaptureActive)
    internal val blocksMotorFocus get() = storageBusy
    internal val observationActive get() = focusBusy || liveRunning || timerRunning || connecting ||
        (::ptp.isInitialized && ptp.isCaptureActive)
    private var panel by mutableStateOf(PreviewPanel.FULL)
    private var previewFault by mutableStateOf<String?>(null)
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
    private var folderDialogOpen by mutableStateOf(false)
    private var folderDialogPath by mutableStateOf("")
    private var folderFiles by mutableStateOf<List<PhonePhoto>>(emptyList())
    private var folderViewFile by mutableStateOf<PhonePhoto?>(null)
    private var folderError by mutableStateOf<String?>(null)
    private var folderViewBitmap by mutableStateOf<Bitmap?>(null)
    private var folderLoading by mutableStateOf(false)
    private var diagDialogText by mutableStateOf<String?>(null)

    private val permAction = "com.beichen.guider.PTP_USB_PERMISSION"
    private var receiverRegistered = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            when (action) {
                permAction -> {
                    val expected = pendingDevice ?: return
                    if (!awaitingPermission || (dev != null && (dev != expected ||
                            dev.vendorId != expected.vendorId || dev.productId != expected.productId))) return
                    checkUsbGrant(expected, finalResult = true)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (dev != null) onUsbDeviceDetached(dev)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appCtx = requireContext().applicationContext
        BeichenThemeState.init(appCtx)
        loadSavedPrefs()

        ptp = PtpCameraLink(appCtx).apply {
            onConnectionLost = { reason ->
                lifecycleScope.launch(Dispatchers.Main) {
                    handleLinkLostUi(reason)
                }
            }
        }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(permAction)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(
                appCtx,
                usbReceiver,
                filter,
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

    internal val mainCameraInUse get() = connecting || isPtpConnected() || observationActive

    /** 当前是否保持着已连接的单反 PTP 会话（供 MainActivity 判断，避免 UVC 授权时 recreate() 误断单反） */
    fun isPtpConnected(): Boolean = ::ptp.isInitialized && (ptp.isConnected || frelit != null)

    /** 收到系统 USB_DEVICE_ATTACHED 或兼容 Intent 传入的 PTP 单反设备 */
    fun onUsbDeviceAttached(dev: UsbDevice) {
        if (!::ptp.isInitialized) {
            pendingAttachedBeforeCreate = dev
            return
        }
        if (connecting) return
        if (awaitingPermission && pendingDevice == dev) {
            checkUsbGrant(dev, finalResult = false)
            return
        }
        if (frelit != null && frelitDeviceId == dev.deviceId) {
            log("D5100 已在线（FReLIT RAW14），保持现有会话")
            return
        }
        if (ptp.isConnected && ptp.connectedDevice?.deviceId == dev.deviceId) {
            log("相机已在线（VID %04X PID %04X），保持现有会话".format(dev.vendorId, dev.productId))
            return
        }
        log("系统已将 USB 设备交给地平线上：VID %04X PID %04X".format(dev.vendorId, dev.productId))
        requestOrConnect(dev)
    }

    /** 收到系统 USB_DEVICE_DETACHED：立刻释放本地句柄并同步 UI，不再显示假在线 */
    fun onUsbDeviceDetached(dev: UsbDevice) {
        if (pendingAttachedBeforeCreate == dev) pendingAttachedBeforeCreate = null
        if (pendingDevice == dev) {
            pendingDevice = null
            awaitingPermission = false
        }
        if (!::ptp.isInitialized) return
        if (frelit != null && frelitDeviceId == dev.deviceId) {
            handleLinkLostUi("USB 相机已拔出（VID %04X PID %04X）".format(dev.vendorId, dev.productId))
            return
        }
        val cur = ptp.connectedDevice
        if (cur != null && cur.deviceId == dev.deviceId) {
            ptp.forceCloseLocal()
            handleLinkLostUi("USB 相机已拔出（VID %04X PID %04X）".format(dev.vendorId, dev.productId))
        }
    }

    private fun handleLinkLostUi(reason: String) {
        activeUsage?.record(Stage.LOST)
        activeUsage = null
        val checkShutter = beforeTether != null && (shooting || polarSession?.reading == true)
        closeFocus()
        panel = PreviewPanel.FULL
        previewFault = "相机已断开，请重新连接"
        previewBitmap = null
        timerJob?.cancel()
        timerJob = null
        timerRunning = false
        timerButtonLabel = "开始定时"
        keepAliveJob?.cancel(); keepAliveJob = null
        liveJob?.cancel(); liveJob = null
        burstJob?.cancel(); burstJob = null
        captureRun = null
        singleCaptureJob?.cancel(); singleCaptureJob = null
        previewLoadJob?.cancel(); previewLoadJob = null
        captureInFlight = false
        singleCapturing = false
        bulbExposing = false
        bulbProgressText = ""
        bulbProgressFraction = 0f
        val wasConnected = connected
        connected = false
        releasePolarSession()
        releaseFrelit()
        connecting = false
        liveRunning = false
        burstRunning = false
        statusText = "已断开"
        previewHint = "连接已断开，请重新连接相机"
        log("单反断联：$reason")
        if (wasConnected) {
            toast(if (checkShutter) "相机已断开，请立即检查机身快门和照片保存情况" else "单反已断联：$reason")
        }
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        if (frelit != null) {
            // FReLIT 会话由 FrelitD5100Camera 内部每 4 秒在 USB 工作线程心跳，无需 PTP 保活。
            keepAliveJob = null
            return
        }
        keepAliveJob = lifecycleScope.launch {
            while (isActive && connected) {
                delay(2000)
                if (!connected || !ptp.isConnected) break
                // 总线空闲时由对应驱动清理事件队列并保活会话。
                if (liveRunning || captureInFlight || ptp.isCaptureActive || connecting) continue
                if (tetherSettingsBusy || polarSession?.reading == true) continue
                val alive = withContext(Dispatchers.IO) {
                    runCatching { ptp.keepAliveTick() }.getOrDefault(false)
                }
                if (!alive && connected) {
                    handleLinkLostUi(ptp.lastError().ifBlank { "心跳无响应" })
                    break
                }
            }
        }
    }

    override fun onTabVisibilityChanged(visible: Boolean) {
        if (!visible) closeFocus()
        // 单反走独立 USB PTP 链路，不轮询 OnStep；切页时保持 PtpCameraLink、保活心跳、定时与连拍不断开。
    }

    override val blocksHomeGesture get() = connecting || awaitingPermission || storageOpen || focusOpen || keypadReq != null ||
        deviceChooser != null || shutterWarnSec != null || isoWarnVal != null || photoDialogOpen ||
        folderDialogOpen || diagDialogText != null || panel != PreviewPanel.FULL

    override fun handleBackPress(): Boolean {
        when {
            focusOpen -> { closeFocus(); return true }
            keypadReq != null -> { keypadReq = null; return true }
            deviceChooser != null -> { deviceChooser = null; return true }
            shutterWarnSec != null -> { shutterWarnSec = null; return true }
            isoWarnVal != null -> { isoWarnVal = null; return true }
            photoDialogOpen -> { photoDialogOpen = false; return true }
            folderDialogOpen -> {
                if (folderViewFile != null) closeFolderPhoto() else folderDialogOpen = false
                return true
            }
            diagDialogText != null -> { diagDialogText = null; return true }
            panel != PreviewPanel.FULL -> { panel = PreviewPanel.FULL; return true }
        }
        return false
    }

    override fun onPause() {
        closeFocus()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // 部分系统授权后只恢复窗口，未把广播送回。只允许接续用户刚选择的那台相机。
        if (awaitingPermission) pendingDevice?.let { checkUsbGrant(it, finalResult = false) }
    }

    override fun onDestroy() {
        activeUsage = null
        releasePolarSession()
        keepAliveJob?.cancel()
        timerJob?.cancel()
        burstJob?.cancel()
        singleCaptureJob?.cancel()
        liveJob?.cancel()
        previewLoadJob?.cancel()
        if (receiverRegistered && ::appCtx.isInitialized) {
            runCatching { appCtx.unregisterReceiver(usbReceiver) }
            receiverRegistered = false
        }
        releaseFrelit()
        if (::ptp.isInitialized) {
            ptp.onConnectionLost = null
            Thread {
                if (liveRunning) runCatching { ptp.endLiveView() }
                runCatching { ptp.disconnect(graceful = true) }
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
                if (!handleBackPress()) activity?.switchBeichenTab(BeichenTab.DSLR, BeichenTab.GUIDER)
            }
        }

        val cfg = LocalConfiguration.current
        val ld = LocalLayoutDirection.current
        val isPortraitScreen = cfg.screenHeightDp >= cfg.screenWidthDp
        val cut = WindowInsets.displayCutout.asPaddingValues()
        val status = WindowInsets.statusBars.asPaddingValues()
        val nav = WindowInsets.navigationBars.asPaddingValues()
        val symH = maxOf(cut.calculateStartPadding(ld), cut.calculateEndPadding(ld))
        val hPad = if (isPortraitScreen) {
            if (cfg.screenWidthDp < 350) 12.dp else 14.dp
        } else {
            maxOf(symH, 14.dp)
        }
        val topPad = if (embedded) {
            val baseTop = if (isPortraitScreen) maxOf(status.calculateTopPadding(), cut.calculateTopPadding()) + 6.dp
            else maxOf(cut.calculateTopPadding(), 8.dp)
            baseTop + 44.dp // 避让 MainActivity 悬浮常驻顶栏
        } else {
            if (isPortraitScreen) maxOf(status.calculateTopPadding(), cut.calculateTopPadding()) + 6.dp
            else maxOf(cut.calculateTopPadding(), 8.dp)
        }
        val botPad = if (embedded) {
            if (isPortraitScreen) nav.calculateBottomPadding() + 74.dp // 避让 MainActivity 悬浮底部 Dock
            else maxOf(cut.calculateBottomPadding(), 10.dp)
        } else {
            if (isPortraitScreen) nav.calculateBottomPadding() + 10.dp
            else maxOf(cut.calculateBottomPadding(), 10.dp)
        }

        val host = activity as? MainActivity
        val uvc = host?.mainUvc
        if (embedded && host != null && uvc != null) {
            UvcMainPanel(uvc,
                Modifier.fillMaxSize().background(c.bgCanvas).padding(hPad, topPad, hPad, botPad),
                changeSize = host::setMainUvcSize, retry = host::retryMainUvc,
                reassign = { host.selectUvcDevice(uvc.deviceId) }, disconnect = host::releaseMainUvc)
            return
        }
        val mainCamera = host?.mainAstro
        if (embedded && host != null && mainCamera != null) {
            AstroMainPanel(mainCamera,
                Modifier.fillMaxSize().background(c.bgCanvas).padding(hPad, topPad, hPad, botPad),
                start = { preview -> mainCamera.start(appCtx, host.lifecycleScope, preview) },
                reassign = { host.chooseAstro(mainCamera.target) },
                disconnect = host::releaseMainAstro)
            return
        }

        // 根层：单反取景画面真正铺满屏幕四周（ContentScale.Fit 完整展示不裁边），半透明专业控件悬浮其上
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF040507)),
        ) {
            DslrFullBleedBackground(
                modifier = Modifier.fillMaxSize(),
                isLandscape = !isPortraitScreen,
                topInset = topPad,
                bottomInset = botPad,
                horizontalInset = hPad,
            )

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = hPad, end = hPad, top = topPad, bottom = botPad),
            ) {
                // 主界面横屏已为顶栏留白，不能再用竖屏的 336dp 高底部面板覆盖取景区。
                val twoPane = (embedded && !isPortraitScreen) || isTwoPaneLayout(maxWidth, maxHeight)
                val compactTab = maxWidth < 760.dp
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!embedded) {
                        val isNarrow = cfg.screenWidthDp < 600
                        BeichenTopBar(
                            title = "主相机",
                            statusText = statusText,
                            statusColor = when {
                                connected -> c.ok
                                connecting -> c.warn
                                else -> c.textMuted
                            },
                            statusPulsing = liveRunning || burstRunning || bulbExposing || connecting,
                            tabBar = {
                                BeichenLandscapeTabBar(
                                    active = BeichenTab.DSLR,
                                    glass = true,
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
                        val height = maxHeight
                        if (focusOpen) FocusPanel(
                            zoom = focusZoom,
                            canAf = connected && frelit == null && !tetherConnected && (ptp.isNikonCamera || sonyConnected) && !focusBusy,
                            canMove = !focusBusy, live = liveRunning, connected = connected, hasFrame = previewBitmap != null,
                            canPreview = canPreview,
                            onZoom = { focusZoom = it }, onClose = ::closeFocus,
                            onLive = { guard { toggleLive() } },
                            onAf = { guard { runOp("镜头自动对焦", "已发送镜头对焦请求") { ptp.autoFocus() } } },
                        ) else AnimatedContent(
                            // 回看引导时临时展示全套控件，保留用户选择的净屏/快捷模式。
                            targetState = if (host?.tourActive == true) PreviewPanel.FULL else panel,
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(90)) },
                            label = "取景控件",
                        ) { level ->
                            when {
                                level != PreviewPanel.FULL -> CompactPreviewControls(level)
                                !twoPane -> DslrPortraitBody(availHeight = height)
                                else -> DslrLandscapeBody()
                            }
                        }
                    }

                    if (!embedded && !twoPane) {
                        BeichenPortraitDock(
                            active = BeichenTab.DSLR,
                            glass = true,
                            onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.DSLR, tab) },
                            onMore = { activity?.switchBeichenTab(BeichenTab.DSLR, BeichenTab.GUIDER, openTools = true) },
                        )
                    }
                }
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
                title = "选择 USB 相机",
                items = devs.mapIndexed { i, d ->
                    val brand = if (NikonZ30.matches(d.vendorId, d.productId)) "尼康 Z30 " else when (d.vendorId) {
                        PtpCameraLink.VID_SONY -> "索尼 "
                        PtpCameraLink.VID_CANON -> "佳能 "
                        PtpCameraLink.VID_FUJI -> "富士 "
                        PtpCameraLink.VID_NIKON -> "尼康 "
                        else -> ""
                    }
                    "${i + 1}. ${brand}VID %04X · PID %04X".format(d.vendorId, d.productId)
                },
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

        if (storageOpen) {
            PhotoStorageDialog(photoStorage, ::chooseStorage, canChangeFolder = !storageBusy) { storageOpen = false }
        }
        if (photoDialogOpen) {
            PhotoViewerDialog()
        }

        if (folderDialogOpen) {
            PhoneFolderDialog()
        }

        diagDialogText?.let { txt ->
            DiagnosticDialog(txt) { diagDialogText = null }
        }
    }

    private fun shutterDialOptions(): List<CameraDialOption> = if (tetherConnected) {
        tetherExposure?.dialSeconds().orEmpty().map { sec ->
            val (value, unit) = tetherShutterParts(sec)
            CameraDialOption(sec.toString(), value, value, unit)
        }
    } else listOf(
        CameraDialOption("0.004", "1/250", "1/250", ""),
        CameraDialOption("0.0167", "1/60", "1/60", ""),
        CameraDialOption("0.0667", "1/15", "1/15", ""),
        CameraDialOption("0.25", "1/4", "1/4", ""),
        CameraDialOption("1", "1", "1", "s"),
        CameraDialOption("5", "5", "5", "s"),
        CameraDialOption("15", "15", "15", "s"),
        CameraDialOption("30", "30", "30", "s"),
        CameraDialOption("60", "60", "60", "s"),
        CameraDialOption("120", "120", "120", "s"),
        CameraDialOption("180", "180", "180", "s"),
        CameraDialOption("300", "300", "300", "s"),
        CameraDialOption("600", "600", "600", "s"),
    )

    private fun isoDialOptions(): List<CameraDialOption> {
        val values = if (frelit != null) {
            (FrelitD5100Camera.MIN_GAIN..FrelitD5100Camera.MAX_GAIN step 10).toList()
        } else if (isoSupported.isNotEmpty()) {
            isoSupported
        } else if (tetherConnected) {
            listOfNotNull(isoReadout.toIntOrNull()?.takeIf { it > 0 })
        } else {
            listOf(100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 6400, 12800)
        }
        return values.map { v -> CameraDialOption(v.toString(), v.toString(), v.toString(), "") }
    }

    private fun tetherShutterParts(sec: Double): Pair<String, String> {
        // 佳能有 0.6、0.8 秒等档位，不能四舍五入成 1/2、1/1 秒。
        return if (sec < 0.3) "1/${kotlin.math.round(1.0 / sec).toInt()}" to ""
        else sec.toString().removeSuffix(".0") to "s"
    }

    private fun formatShutterMainParts(): Pair<String, String> {
        if (tetherConnected) {
            shutterInput.toDoubleOrNull()?.takeIf { it > 0 }?.let { return tetherShutterParts(it) }
            return (if (tetherExposure?.inBulb == true) "待设 B 门" else "机身") to ""
        }
        val sec = shutterInput.trim().toDoubleOrNull()
            ?: return shutterInput.trim().ifEmpty { "—" } to ""
        return when {
            sec >= 1.0 -> {
                val main = if (kotlin.math.abs(sec - sec.toInt()) < 1e-3) {
                    sec.toInt().toString()
                } else {
                    "%.1f".format(sec)
                }
                main to "s"
            }
            sec > 0.0 -> "1/${kotlin.math.round(1.0 / sec).toInt().coerceAtLeast(1)}" to ""
            else -> "—" to ""
        }
    }

    private fun openShutterKeypad() {
        val title = when {
            frelit != null -> "快门时间（FReLIT：0.000232–3600 秒）"
            fujiConnected && tetherExposure?.supportsBulb != true -> "富士定时快门（秒，B 门需切到 B 档后重连）"
            tetherConnected && tetherExposure?.supportsBulb != true -> "${ptp.tetherBrand}快门（秒，B 门需切换机身模式后刷新）"
            tetherConnected -> "${ptp.tetherBrand}快门（秒，>${fmtSec(shutterMaxSec)} 使用 B 门）"
            else -> "快门时间（秒，>30s 自动 B 门）"
        }
        val initial = if (tetherConnected) shutterInput.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString().orEmpty()
            else shutterInput
        keypadReq = KeypadReq(title, initial) { v ->
            shutterInput = v
            savePrefs()
            if (connected) applyShutter() else {
                val sec = v.trim().toDoubleOrNull()
                if (sec != null && PtpCameraLink.needsBulbMode(sec, shutterMaxSec)) {
                    toast("已保存 ${fmtSec(sec)}（拍摄时自动使用 B 门）")
                }
            }
        }
    }

    private fun openIsoKeypad() {
        val title = if (frelit != null) "FReLIT 增益（0–300）" else "ISO 感光度"
        keypadReq = KeypadReq(title, isoInput, allowDecimal = false) { v ->
            if (frelit != null && v.toIntOrNull() !in FrelitD5100Camera.MIN_GAIN..FrelitD5100Camera.MAX_GAIN) {
                toast("请输入 0–300 的增益")
                return@KeypadReq
            }
            isoInput = v
            savePrefs()
            if (connected) applyIso()
        }
    }

    /**
     * 全屏铺满的单反取景画布（ContentScale.Fit 完整展示绝不裁边）：
     * - 位于整页最底层，延伸至屏幕四周边缘；
     * - 绘制专业摄影四角取景框线与中心主题色对焦角标，无预览时展示居中的半透明播放引导。
     */
    @Composable
    private fun CompactPreviewControls(level: PreviewPanel) {
        val c = Beichen.colors
        val busy = singleCapturing || bulbExposing || burstRunning
        val glass = c.surface.copy(alpha = 0.80f)
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.align(Alignment.BottomEnd).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (level == PreviewPanel.QUICK && !busy && !timerRunning) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val shutter = if (tetherConnected) formatShutterMainParts().let { it.first + it.second } else "${shutterInput}s"
                            Text("快门 $shutter", color = c.accent, fontSize = 12.sp,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(glass)
                                    .clickable { openShutterKeypad() }.padding(10.dp))
                            Text(if (frelit != null) "增益 $isoInput" else "ISO $isoLabel", color = c.accent, fontSize = 12.sp,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(glass)
                                    .clickable { openIsoKeypad() }.padding(10.dp))
                        }
                    }
                    val message = when {
                        busy -> bulbProgressText.ifBlank { statusText }
                        previewFault != null -> previewFault
                        !connected -> if (connecting) "正在连接…" else "相机未连接"
                        burstEnabled -> "连拍 · 间隔 ${burstGapInput}s"
                        else -> null
                    }
                    if (message != null) Text(message, color = if (previewFault != null && !busy) c.warn else c.textPrimary,
                        fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.background(glass, RoundedCornerShape(10.dp)).padding(8.dp))
                    if (timerRunning) Text(timerButtonLabel, color = c.accent, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(glass)
                            .clickable { toggleTimer() }.padding(10.dp))
                }
                if (connected) ProShutterButton(60.dp)
                else LandRailIconBtn(Icons.Rounded.Link, "连接相机", onClick = ::onConnectClick)
            }
            Row(
                Modifier.align(Alignment.TopEnd).padding(end = 24.dp)
                    .clip(RoundedCornerShape(14.dp)).background(glass)
                    .clickable { panel = PreviewPanel.FULL }.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Rounded.Tune, null, tint = c.accent, modifier = Modifier.size(18.dp))
                Text("参数", color = c.textPrimary, fontSize = 12.sp)
            }
        }
    }

    @Composable
    private fun DslrFullBleedBackground(
        modifier: Modifier,
        isLandscape: Boolean,
        topInset: androidx.compose.ui.unit.Dp,
        bottomInset: androidx.compose.ui.unit.Dp,
        horizontalInset: androidx.compose.ui.unit.Dp,
    ) {
        val c = Beichen.colors
        val bmp = previewBitmap
        val edge = WindowInsets.systemGestures.asPaddingValues().calculateEndPadding(LocalLayoutDirection.current)

        Box(
            modifier = if (focusOpen) modifier else modifier.previewGesture(panel, edge.value) { panel = it },
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "单反全屏取景画面",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = focusZoom.toFloat()
                        scaleY = focusZoom.toFloat()
                    },
                )
            } else if (!isLandscape && panel == PreviewPanel.FULL) {
                // 横屏提示由实际取景区域居中，避免压住右侧参数面板。
                Column(
                    modifier = Modifier.padding(bottom = 210.dp)
                        .clickable(enabled = canPreview) { if (connected) toggleLive() else onConnectClick() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier.size(52.dp),
                        shape = CircleShape,
                        color = c.surface.copy(alpha = 0.56f),
                        border = BorderStroke(0.8.dp, c.border),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = previewIcon,
                                contentDescription = previewAction,
                                tint = c.textPrimary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    Text(
                        text = previewPrompt,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // 专业取景四角框线 + 中心对焦角标（对齐参考图四角白线）
            if (!focusOpen && panel == PreviewPanel.FULL) Canvas(modifier = Modifier.fillMaxSize()) {
                val strokePx = 1.3.dp.toPx()
                val leftX = horizontalInset.toPx() + if (isLandscape) 54.dp.toPx() else 2.dp.toPx()
                val rightX = size.width - horizontalInset.toPx() - if (isLandscape) 86.dp.toPx() else 2.dp.toPx()
                val topY = topInset.toPx() + if (isLandscape) 4.dp.toPx() else 46.dp.toPx()
                val botY = size.height - bottomInset.toPx() - if (isLandscape) 4.dp.toPx() else 6.dp.toPx()
                if (rightX - leftX > 80.dp.toPx() && botY - topY > 80.dp.toPx()) {
                    val len = 18.dp.toPx()
                    val col = c.textPrimary.copy(alpha = 0.24f)
                    drawLine(col, Offset(leftX, topY), Offset(leftX + len, topY), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(leftX, topY), Offset(leftX, topY + len), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(rightX, topY), Offset(rightX - len, topY), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(rightX, topY), Offset(rightX, topY + len), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(leftX, botY), Offset(leftX + len, botY), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(leftX, botY), Offset(leftX, botY - len), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(rightX, botY), Offset(rightX - len, botY), strokePx, StrokeCap.Round)
                    drawLine(col, Offset(rightX, botY), Offset(rightX, botY - len), strokePx, StrokeCap.Round)
                }
                if (bmp != null) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val half = 26.dp.toPx()
                    val arm = 9.dp.toPx()
                    val ac = c.accent.copy(alpha = 0.85f)
                    drawLine(ac, Offset(cx - half, cy - half), Offset(cx - half + arm, cy - half), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx - half, cy - half), Offset(cx - half, cy - half + arm), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx + half, cy - half), Offset(cx + half - arm, cy - half), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx + half, cy - half), Offset(cx + half, cy - half + arm), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx - half, cy + half), Offset(cx - half + arm, cy + half), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx - half, cy + half), Offset(cx - half, cy + half - arm), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx + half, cy + half), Offset(cx + half - arm, cy + half), strokePx, StrokeCap.Round)
                    drawLine(ac, Offset(cx + half, cy + half), Offset(cx + half, cy + half - arm), strokePx, StrokeCap.Round)
                }
            }

            // 顶部极淡暗角，确保悬浮顶栏与文字在亮星场下依然清晰
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(100.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0x66000000), Color.Transparent)
                        )
                    )
            )
        }
    }

    /**
     * 横屏专业相机半透明浮层（直接对齐示意图）：
     * - 底层为铺满四周不裁边的全屏取景画布；
     * - 最左半透明快捷图标条 + 中央全透明通透画面 + 右侧半透明纵向刻度尺 + 无框悬浮类别列 + 最右快门与成片缩略图。
     */
    @Composable
    private fun DslrLandscapeBody() {
        val c = Beichen.colors
        val shutterOpts = shutterDialOptions()
        val isoOpts = isoDialOptions()
        val (shutterNum, shutterUnit) = formatShutterMainParts()
        val shutterShort = "$shutterNum$shutterUnit"
        val parsedSec = shutterInput.trim().toDoubleOrNull()
        val willUseBulb = parsedSec != null && PtpCameraLink.needsBulbMode(parsedSec, shutterMaxSec)
        val glassBg = c.surface.copy(alpha = 0.50f)

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 1. 最左半透明竖排快捷图标条（对齐示意图左侧半透明胶囊）
            Column(
                modifier = Modifier
                    .width(44.dp)
                    .fillMaxHeight()
                    .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = CircleShape,
                    color = glassBg,
                    border = BorderStroke(0.8.dp, if (connected) c.borderAccent.copy(alpha = 0.6f) else c.border),
                    modifier = Modifier
                        .size(38.dp)
                        .tourTarget("camera.connect")
                        .clip(CircleShape)
                        .clickable { onConnectClick() },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (connected) Icons.Rounded.Link else Icons.Rounded.LinkOff,
                            contentDescription = if (connected) "断开相机" else "连接相机",
                            tint = if (connected) c.ok else if (connecting) c.warn else c.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = glassBg,
                    border = BorderStroke(0.8.dp, c.border),
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LandRailIconBtn(
                            icon = if (liveRunning) Icons.Rounded.VideocamOff else Icons.Rounded.Videocam,
                            desc = if (!canPreview) "机身未提供取景" else if (liveRunning) "停止预览" else "开启预览",
                            enabled = canPreview,
                            active = liveRunning,
                            modifier = Modifier.tourTarget("camera.preview"),
                            onClick = { guard { toggleLive() } },
                        )
                        LandRailIconBtn(
                            icon = Icons.Rounded.CenterFocusWeak,
                            desc = "镜头或望远镜对焦",
                            modifier = Modifier.tourTarget("camera.focus"),
                            onClick = ::openFocus,
                        )
                        LandRailIconBtn(
                            icon = Icons.Rounded.Refresh,
                            desc = "刷新",
                            onClick = { guard { refreshAll(recheckStorage = true) } },
                        )
                        LandRailIconBtn(
                            icon = Icons.Rounded.BugReport,
                            desc = "诊断",
                            onClick = { showDiag() },
                        )
                    }
                }
            }

            // 2. 中央全透明通透取景视区（仅在顶部/底部放极简角标与 B 门进度条）
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                val narrow = maxWidth < 196.dp
                if (previewBitmap == null && maxWidth >= 104.dp && !bulbExposing) {
                    Column(Modifier.align(Alignment.Center).clickable(enabled = canPreview) { if (connected) toggleLive() else onConnectClick() },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(previewIcon, previewAction, tint = c.textSecondary,
                            modifier = Modifier.size(36.dp))
                        Text(if (narrow && !connected && !connecting) "连接相机" else previewPrompt, color = c.textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                            .clickable { panel = PreviewPanel.CLEAN }.padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (liveRunning && !waitingFujiView) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(c.danger)
                            )
                        }
                        Text(
                            text = when {
                                waitingFujiView -> "等待取景"
                                narrow -> "净屏"
                                liveRunning -> "实时取景 · 净屏"
                                previewBitmap != null -> "照片 · 净屏"
                                else -> "净屏取景"
                            },
                            color = if (liveRunning) c.textPrimary else c.textMuted,
                            style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp),
                        )
                    }
                    if (!narrow) Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BatteryFull,
                            contentDescription = null,
                            tint = c.textSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = batteryReadout,
                            color = c.textSecondary,
                            style = TextStyle(fontSize = 10.5.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                        )
                    }
                }

                if (!bulbExposing && (previewFault != null || singleCapturing || burstRunning || timerRunning)) {
                    val timed = timerRunning && !singleCapturing && !burstRunning
                    val paused = captureRun?.state?.collectAsState()?.value?.takeIf { it.pause != CapturePause.RUNNING }
                    Text(if (timed) timerButtonLabel else previewFault ?: paused?.stageLabel ?: statusText,
                        fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (previewFault != null) c.warn else c.textPrimary,
                        modifier = Modifier.align(Alignment.BottomCenter)
                            .clip(RoundedCornerShape(10.dp)).background(glassBg)
                            .clickable(enabled = timed) { toggleTimer() }.padding(8.dp))
                }
                captureRun?.let { run ->
                    SequencePauseButton(run, Modifier.align(Alignment.TopCenter).padding(top = 6.dp))
                }
                if (bulbExposing) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp, start = 16.dp, end = 16.dp)
                            .fillMaxWidth(0.76f),
                        shape = RoundedCornerShape(10.dp),
                        color = glassBg,
                        border = BorderStroke(0.8.dp, c.border),
                    ) {
                        ExposureProgressBar(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            // 3. 右侧半透明纵向滑动刻度尺 / 定时与设备浮层
            when (landPanelMode) {
                LandPanelMode.SHUTTER -> {
                    Column(
                        modifier = Modifier
                            .width(76.dp)
                            .fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VerticalCameraRuler(
                            options = shutterOpts,
                            selectedIndex = findNearestDialIndex(shutterOpts, shutterInput),
                            onPreviewIndex = { idx -> shutterInput = shutterOpts[idx].value },
                            onCommitIndex = { idx ->
                                shutterInput = shutterOpts[idx].value
                                savePrefs()
                                if (connected) applyShutter()
                            },
                            translucent = true,
                            modifier = Modifier
                                .reserveWorkspaceDrag()
                                .fillMaxWidth()
                                .weight(1f),
                        )
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .clickable { openShutterKeypad() },
                            shape = RoundedCornerShape(9.dp),
                            color = glassBg,
                            border = BorderStroke(0.8.dp, c.border),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (willUseBulb) "自定·B" else "自定义",
                                    color = c.accent,
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
                LandPanelMode.ISO -> {
                    Column(
                        modifier = Modifier
                            .width(76.dp)
                            .fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VerticalCameraRuler(
                            options = isoOpts,
                            selectedIndex = findNearestDialIndex(isoOpts, isoInput),
                            onPreviewIndex = { idx -> isoInput = isoOpts[idx].value },
                            onCommitIndex = { idx ->
                                isoInput = isoOpts[idx].value
                                savePrefs()
                                if (connected) applyIso()
                            },
                            translucent = true,
                            modifier = Modifier
                                .reserveWorkspaceDrag()
                                .fillMaxWidth()
                                .weight(1f),
                        )
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .clickable { openIsoKeypad() },
                            shape = RoundedCornerShape(9.dp),
                            color = glassBg,
                            border = BorderStroke(0.8.dp, c.border),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "自定义",
                                    color = c.accent,
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
                LandPanelMode.SCHEDULE, LandPanelMode.DEVICE -> {
                    Surface(
                        modifier = Modifier
                            .width(228.dp)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(16.dp),
                        color = c.surface.copy(alpha = 0.62f),
                        border = BorderStroke(0.8.dp, c.border),
                    ) {
                        Box(modifier = Modifier.padding(10.dp)) {
                            if (landPanelMode == LandPanelMode.SCHEDULE) {
                                ScheduleTab()
                            } else {
                                InfoAndLogTab()
                            }
                        }
                    }
                }
                LandPanelMode.NONE -> Unit
            }

            // 4. 横屏参数栏
            Column(
                modifier = Modifier
                    .width((48 + 24 * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp)
                    .fillMaxHeight()
                    .workspaceVerticalScroll()
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LandCategoryCell(
                    label = if (willUseBulb) "S·B门" else "S 快门",
                    modifier = Modifier.tourTarget("camera.exposure"),
                    value = shutterShort,
                    active = landPanelMode == LandPanelMode.SHUTTER,
                    onClick = {
                        landPanelMode = if (landPanelMode == LandPanelMode.SHUTTER) LandPanelMode.NONE else LandPanelMode.SHUTTER
                    },
                )
                LandCategoryCell(
                    label = if (frelit != null) "增益" else "ISO",
                    value = isoLabel,
                    active = landPanelMode == LandPanelMode.ISO,
                    onClick = {
                        landPanelMode = if (landPanelMode == LandPanelMode.ISO) LandPanelMode.NONE else LandPanelMode.ISO
                    },
                )
                LandCategoryCell(
                    label = "存储",
                    modifier = Modifier.tourTarget("camera.format"),
                    value = storageLabel(short = true),
                    active = phoneTarget,
                    onClick = ::toggleStorage,
                )
                LandCategoryCell(
                    label = "定时",
                    modifier = Modifier.tourTarget("camera.sequence"),
                    value = if (timerRunning) "运行" else if (burstEnabled) "连拍" else "关闭",
                    active = landPanelMode == LandPanelMode.SCHEDULE || timerRunning,
                    onClick = {
                        landPanelMode = if (landPanelMode == LandPanelMode.SCHEDULE) LandPanelMode.NONE else LandPanelMode.SCHEDULE
                    },
                )
                LandCategoryCell(
                    label = "设备",
                    modifier = Modifier.tourTarget("camera.device"),
                    value = when {
                        connected && frelit != null -> "RAW14"
                        connected && d5100Ptp -> "PTP"
                        fujiConnected -> "FUJI"
                        tetherConnected -> "EOS"
                        connected -> "在线"
                        else -> "日志"
                    },
                    active = landPanelMode == LandPanelMode.DEVICE,
                    onClick = {
                        landPanelMode = if (landPanelMode == LandPanelMode.DEVICE) LandPanelMode.NONE else LandPanelMode.DEVICE
                    },
                )
            }

            // 5. 最右侧半透明模式胶囊 + 经典圆形快门 + 最新成片缩略图
            Column(
                modifier = Modifier
                    .width(72.dp)
                    .fillMaxHeight()
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    modifier = Modifier
                        .tourTarget("camera.mode")
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            burstEnabled = !burstEnabled
                            toast(if (burstEnabled) "已切换为连续间隔拍摄" else "已切换为单张拍摄")
                        },
                    shape = RoundedCornerShape(999.dp),
                    color = if (burstEnabled) c.accentSoft.copy(alpha = 0.72f) else glassBg,
                    border = BorderStroke(0.8.dp, if (burstEnabled) c.borderAccent else c.border),
                ) {
                    Text(
                        text = if (burstEnabled) "连拍" else "单张",
                        color = if (burstEnabled) c.accent else c.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }

                ProShutterButton(size = 62.dp)

                if (phoneTarget) {
                    Surface(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { openPhoneFolder() },
                        shape = RoundedCornerShape(10.dp),
                        color = c.accentSoft.copy(alpha = 0.72f),
                        border = BorderStroke(0.8.dp, c.borderAccent),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = "打开手机照片文件夹",
                                tint = c.accent,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                }

                Surface(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { guard { showLastPhoto() } },
                    shape = RoundedCornerShape(10.dp),
                    color = glassBg,
                    border = BorderStroke(0.8.dp, c.border),
                ) {
                    val bmp = previewBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "最新照片",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = "查看最新照片",
                                tint = c.textSecondary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun LandRailIconBtn(
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        desc: String,
        active: Boolean = false,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        Box(
            modifier = modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (active) c.accentSoft else Color.Transparent)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = desc,
                tint = if (!enabled) c.textMuted else if (active) c.accent else c.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }

    @Composable
    private fun LandCategoryCell(
        label: String,
        value: String,
        active: Boolean,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (active) c.accentSoft.copy(alpha = 0.65f) else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (active) c.accent else Color.Transparent)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = label,
                    color = if (active) c.accent else c.textMuted,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    text = value,
                    color = if (active) c.accent else c.textPrimary,
                    style = TextStyle(
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    /**
     * 竖屏专业相机半透明浮层（底层全屏取景画布不裁边，底部浮出半透明磨砂控制面板）：
     * - 顶部：极简半透明状态胶囊（连接状态 / LIVE VIEW / 电量 / 查看大图）
     * - 中部：完全通透的全屏取景画面
     * - 底部：半透明磨砂控制面板（5 图标工具条 + 下划线标签 + 点击类别 + 横向滑动刻度尺 + 圆形快门）
     */
    @Composable
    private fun DslrPortraitBody(availHeight: androidx.compose.ui.unit.Dp = 700.dp) {
        val c = Beichen.colors
        val compactH = availHeight < 610.dp
        val controlH = (availHeight * if (compactH) 0.56f else 0.50f).coerceIn(336.dp, 408.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 顶部极简半透明连接与实时状态条
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = c.surface.copy(alpha = 0.46f),
                border = BorderStroke(0.8.dp, c.border),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .tourTarget("camera.connect")
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onConnectClick() }
                            .padding(horizontal = 2.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        connected -> c.ok
                                        connecting -> c.warn
                                        else -> c.textMuted
                                    }
                                )
                        )
                        Text(
                            text = when {
                                connected -> "主相机已连接"
                                connecting -> "连接中…"
                                else -> "连接主相机"
                            },
                            color = if (connected) c.textPrimary else c.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = c.textMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    if (liveRunning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(c.danger))
                            Text("LIVE", color = c.danger, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BatteryFull,
                            contentDescription = null,
                            tint = c.textSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = batteryReadout,
                            color = c.textSecondary,
                            style = TextStyle(fontSize = 10.5.sp, fontFeatureSettings = "tnum"),
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Fullscreen,
                        contentDescription = "查看最新成片",
                        tint = c.textSecondary,
                        modifier = Modifier
                            .size(17.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { guard { showLastPhoto() } },
                    )
                }
            }

            // 中部通透视区（点击透传至底部全屏画布，不阻挡任何画面）
            Spacer(modifier = Modifier.weight(1f))

            // 底部半透明曜石控制浮板（无需收放，通透展示底层全屏取景画面）
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(controlH),
                shape = RoundedCornerShape(18.dp),
                color = c.surface.copy(alpha = 0.50f),
                border = BorderStroke(0.8.dp, c.border),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = if (compactH) 6.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compactH) 6.dp else 8.dp),
                ) {
                    DslrToolsRow(compact = compactH)

                    DslrControlTabsSection(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )

                    DslrShutterDock(shutterSize = if (compactH) 52.dp else 58.dp)
                }
            }
        }
    }

    /** 竖屏极简无框 5 图标工具栏（参考图 1：预览 | 照片 | 对焦 | 刷新 | 诊断） */
    @Composable
    private fun DslrToolsRow(compact: Boolean) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = if (compact) 0.dp else 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DslrToolBtn(
                label = if (liveRunning) "停预览" else "预览",
                icon = if (liveRunning) Icons.Rounded.VideocamOff else Icons.Rounded.Videocam,
                active = liveRunning,
                enabled = canPreview,
                modifier = Modifier.weight(1f).tourTarget("camera.preview"),
                onClick = { guard { toggleLive() } },
            )
            DslrToolBtn("照片", Icons.Rounded.PhotoLibrary, Modifier.weight(1f)) { guard { showLastPhoto() } }
            DslrToolBtn("对焦", Icons.Rounded.CenterFocusWeak, Modifier.weight(1f).tourTarget("camera.focus")) {
                openFocus()
            }
            DslrToolBtn("刷新", Icons.Rounded.Refresh, Modifier.weight(1f)) { guard { refreshAll(recheckStorage = true) } }
            DslrToolBtn("诊断", Icons.Rounded.BugReport, Modifier.weight(1f)) { showDiag() }
        }
    }

    @Composable
    private fun DslrToolBtn(
        label: String,
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        modifier: Modifier = Modifier,
        active: Boolean = false,
        enabled: Boolean = true,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (!enabled) c.textMuted else if (active) c.accent else c.textSecondary,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = label,
                color = if (active) c.accent else c.textMuted,
                fontSize = 10.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }

    /** 竖屏下划线标签区（左侧「曝光 | 定时 | 设备」+ 右侧「自动 B 门」状态） */
    @Composable
    private fun DslrControlTabsSection(modifier: Modifier) {
        val c = Beichen.colors
        val parsedSec = shutterInput.trim().toDoubleOrNull()
        val willUseBulb = parsedSec != null && PtpCameraLink.needsBulbMode(parsedSec, shutterMaxSec)
        val tabs = listOf("曝光" to "camera.exposure", "定时" to "camera.sequence", "设备" to "camera.device")
        val visibleTab = if ((activity as? MainActivity)?.tourActive == true) 0 else rightTabIdx

        Column(modifier = modifier) {
            // 图 1 同款左对齐下划线标签 + 右侧模式徽标
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { idx, (label, target) ->
                        val selected = idx == visibleTab
                        Column(
                            modifier = Modifier
                                .tourTarget(target)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { rightTabIdx = idx }
                                .padding(top = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) c.textPrimary else c.textMuted,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .width(26.dp)
                                    .height(2.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) c.accent else Color.Transparent)
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = when {
                        frelit != null -> "RAW14 直读"
                        tetherConnected && tetherExposure?.inBulb == true -> "${ptp.tetherBrand} B 门"
                        tetherConnected && tetherExposure?.supportsBulb != true -> "${ptp.tetherBrand} · 机身快门"
                        willUseBulb -> "自动 B 门"
                        else -> "M 档快门"
                    },
                    color = if (willUseBulb) c.accent.copy(alpha = 0.9f) else c.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.8.dp)
                    .background(c.borderSubtle)
            )
            Spacer(Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                AnimatedContent(
                    targetState = visibleTab,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
                    label = "dslrTab",
                ) { idx ->
                    when (idx) {
                        0 -> ExposureTab()
                        1 -> ScheduleTab()
                        else -> InfoAndLogTab()
                    }
                }
            }
        }
    }

    /** 曝光页：点击选择类别（快门 / ISO）+ 横向滑动精密刻度尺 + 存储/进度条 */
    @Composable
    private fun ExposureTab() {
        val c = Beichen.colors
        val shutterOpts = shutterDialOptions()
        val isoOpts = isoDialOptions()
        val (shutterNum, shutterUnit) = formatShutterMainParts()
        val parsedShutter = shutterInput.trim().toDoubleOrNull()
        val isBulbTarget = parsedShutter != null && PtpCameraLink.needsBulbMode(parsedShutter, shutterMaxSec)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .workspaceVerticalScroll(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 快门与 ISO 平分曝光参数栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExposureCategoryColumn(
                    label = "快门",
                    valueMain = shutterNum,
                    valueUnit = shutterUnit,
                    selected = activeExposureParam == ExposureParam.SHUTTER,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (activeExposureParam == ExposureParam.SHUTTER) {
                            openShutterKeypad()
                        } else {
                            activeExposureParam = ExposureParam.SHUTTER
                        }
                    },
                )
                Box(
                    modifier = Modifier
                        .width(0.8.dp)
                        .height(38.dp)
                        .background(c.borderSubtle)
                )
                ExposureCategoryColumn(
                    label = if (frelit != null) "增益" else "ISO",
                    valueMain = isoLabel,
                    valueUnit = "",
                    selected = activeExposureParam == ExposureParam.ISO,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                    onClick = {
                        if (activeExposureParam == ExposureParam.ISO) {
                            openIsoKeypad()
                        } else {
                            activeExposureParam = ExposureParam.ISO
                        }
                    },
                )
            }

            // 2. 横向滑动精密刻度尺（按当前选中类别在快门 / ISO 间无缝切换）
            AnimatedContent(
                targetState = activeExposureParam,
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                label = "exposureDial",
            ) { param ->
                when (param) {
                    ExposureParam.SHUTTER -> {
                        HorizontalCameraRuler(
                            modifier = Modifier.reserveWorkspaceDrag(),
                            options = shutterOpts,
                            selectedIndex = findNearestDialIndex(shutterOpts, shutterInput),
                            onPreviewIndex = { idx ->
                                shutterInput = shutterOpts[idx].value
                            },
                            onCommitIndex = { idx ->
                                shutterInput = shutterOpts[idx].value
                                savePrefs()
                                if (connected) applyShutter()
                            },
                            translucent = true,
                        )
                    }
                    ExposureParam.ISO -> {
                        HorizontalCameraRuler(
                            modifier = Modifier.reserveWorkspaceDrag(),
                            options = isoOpts,
                            selectedIndex = findNearestDialIndex(isoOpts, isoInput),
                            onPreviewIndex = { idx ->
                                isoInput = isoOpts[idx].value
                            },
                            onCommitIndex = { idx ->
                                isoInput = isoOpts[idx].value
                                savePrefs()
                                if (connected) applyIso()
                            },
                            translucent = true,
                        )
                    }
                }
            }

            // 3. B 门实时曝光进度条 或 极简存储/提示行（对齐图 1 面板 01 与 03）
            if (bulbExposing) {
                ExposureProgressBar(modifier = Modifier.fillMaxWidth())
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .tourTarget("camera.format")
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = ::toggleStorage)
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (phoneTarget) Icons.Rounded.Smartphone else Icons.Rounded.SdStorage,
                            contentDescription = null,
                            tint = c.textSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = storageLabel(short = false),
                            color = c.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = c.textMuted,
                            modifier = Modifier.size(15.dp),
                        )
                    }

                    Text(
                        text = when {
                            tetherConnected && isBulbTarget -> "有 B 档时请选 B 档"
                            fujiConnected && phoneTarget -> "JPEG 需小于 32 MiB"
                            tetherConnected && phoneTarget -> "机身选大尺寸 JPEG"
                            isBulbTarget -> "机身需设为 M 档"
                            else -> "再点选中数字可自定义"
                        },
                        color = c.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    @Composable
    private fun ExposureCategoryColumn(
        label: String,
        valueMain: String,
        valueUnit: String,
        selected: Boolean,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        val valueColor = if (selected) c.accent else c.textPrimary
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                color = if (selected) c.textSecondary else c.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = valueMain,
                    color = valueColor,
                    style = TextStyle(
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (valueUnit.isNotEmpty()) {
                    Text(
                        text = valueUnit,
                        color = valueColor.copy(alpha = 0.85f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "编辑",
                    tint = if (selected) c.accent.copy(alpha = 0.85f) else c.textMuted,
                    modifier = Modifier
                        .padding(bottom = 4.dp)
                        .size(16.dp),
                )
            }
        }
    }

    @Composable
    private fun ExposureProgressBar(modifier: Modifier = Modifier) {
        val c = Beichen.colors
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "正在曝光",
                    color = c.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = bulbProgressText.ifBlank { "B 门计时中…" },
                    color = c.textSecondary,
                    style = TextStyle(fontSize = 11.5.sp, fontFeatureSettings = "tnum"),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(c.surfaceHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(bulbProgressFraction.coerceIn(0.04f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.accent),
                )
            }
        }
    }

    /** 竖屏底部极简快门坞（对齐图 1 底部：细分割线 + 单张/连拍切换 + 经典圆形快门） */
    @Composable
    private fun DslrShutterDock(shutterSize: androidx.compose.ui.unit.Dp) {
        val c = Beichen.colors
        val parsedSec = shutterInput.trim().toDoubleOrNull()
        val willUseBulb = parsedSec != null && PtpCameraLink.needsBulbMode(parsedSec, shutterMaxSec)
        val canStop = burstRunning || bulbExposing || singleCapturing
        val (sNum, sUnit) = formatShutterMainParts()

        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.8.dp)
                    .background(c.borderSubtle)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .tourTarget("camera.mode")
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !canStop) {
                            burstEnabled = !burstEnabled
                            toast(if (burstEnabled) "已切换为连续间隔拍摄" else "已切换为单张拍摄")
                        }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Layers,
                        contentDescription = null,
                        tint = if (canStop) c.accent else c.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = when {
                                    burstRunning && burstTargetInput.trim().toIntOrNull().let { it != null && it > 0 } ->
                                        statusText // 例如「剩 35 张 · 间隔 2s…」
                                    burstRunning && bulbExposing -> "连拍 · 曝光中"
                                    burstRunning -> "连拍运行中"
                                    bulbExposing -> "曝光中"
                                    singleCapturing -> if (phoneTarget) "回传中" else "写卡中"
                                    burstEnabled -> "连续拍摄"
                                    else -> "单张拍摄"
                                },
                                color = if (canStop) c.accent else c.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (!canStop) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = c.textMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = if (bulbExposing && bulbProgressText.isNotBlank()) {
                                bulbProgressText
                            } else {
                                val sLabel = if (sUnit.isNotEmpty()) "$sNum $sUnit" else sNum
                                val bTag = if (willUseBulb) " · B门" else ""
                                "$sLabel / ISO $isoLabel$bTag"
                            },
                            color = c.textMuted,
                            style = TextStyle(fontSize = 11.5.sp, fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                ProShutterButton(size = shutterSize)
            }
        }
    }

    /** 专业圆形快门键（横竖屏共用：细外环 + 主题色实心圆；曝光/连拍中显示暗底主题色停止方块） */
    @Composable
    private fun ProShutterButton(size: androidx.compose.ui.unit.Dp) {
        val c = Beichen.colors
        val canStop = burstRunning || bulbExposing || singleCapturing
        Surface(
            modifier = Modifier
                .size(size)
                .tourTarget("camera.capture")
                .clip(CircleShape)
                .clickable { guard { onCaptureClick() } },
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(
                1.8.dp,
                if (canStop) c.accent else c.accent.copy(alpha = 0.85f),
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(5.dp)
                    .clip(CircleShape)
                    .background(if (canStop) c.surfaceInput else c.accentFill),
                contentAlignment = Alignment.Center,
            ) {
                if (canStop) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(c.accent)
                    )
                }
            }
        }
    }

    @Composable
    private fun ScheduleTab() {
        val c = Beichen.colors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .workspaceVerticalScroll(),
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
                        keypadReq = KeypadReq("定时时刻 (HH:mm)", delayClockInput, allowDecimal = false, extraSymbol = ":") { raw ->
                            if (parseClock(raw) == null) {
                                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                                    .setTitle("定时时刻")
                                    .setMessage("你也认为时间管理局的人都退休了?")
                                    .setPositiveButton("知道了", null)
                                    .showWithMountStop()
                            } else {
                                delayClockInput = raw
                            }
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

            KeypadValueField(
                label = "连拍间隔（秒，≥ 2）",
                value = burstGapInput,
                unit = "s",
                onClick = {
                    keypadReq = KeypadReq("连拍间隔（秒）", burstGapInput) { raw ->
                        val v = raw.trim().toDoubleOrNull()
                        if (v == null || v < MIN_BURST_GAP_SEC) {
                            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                                .setTitle("连拍间隔")
                                .setMessage("真的不可以啊，缓存压力山大")
                                .setPositiveButton("知道了", null)
                                .showWithMountStop()
                        } else {
                            burstGapInput = raw
                            savePrefs()
                        }
                    }
                },
            )
            KeypadValueField(
                label = "拍照张数（0 = 不限，拍满自动停止）",
                value = if (burstTargetInput == "0") "不限" else burstTargetInput,
                unit = "张",
                onClick = {
                    keypadReq = KeypadReq("拍照张数（0 = 不限）", burstTargetInput) { raw ->
                        val count = raw.trim().toIntOrNull()
                        if (count == null || count < 0) {
                            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                                .setTitle("拍照张数")
                                .setMessage("给你拍半张照片，你要不要吧？")
                                .setPositiveButton("知道了", null)
                                .showWithMountStop()
                        } else {
                            burstTargetInput = count.toString()
                            savePrefs()
                        }
                    }
                },
            )
            CaptureDitherControl(enabled = !focusBusy && !timerRunning, modifier = Modifier.fillMaxWidth())
        }
    }

    @Composable
    private fun InfoAndLogTab() {
        val c = Beichen.colors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .workspaceVerticalScroll(),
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

            if (tetherConnected) {
                SectionHeader(title = "${ptp.tetherBrand} · USB 遥控", subtitle = shutterCapText)
                val instructions = if (fujiConnected) {
                    "机身选择 USB 联机拍摄 AUTO 或 FIXED，照片模式、M 档、单拍、手动对焦（MF），单张 JPEG 小于 32 MiB。\n" +
                        "在「存储」中选择保存位置，双存时请试拍确认卡内有照片。长曝光需在机身切到 B 档并重连。"
                } else {
                    "插好存储卡，选择静态照片、M 档和手动对焦。回传手机或解算时，请用大尺寸 JPEG 或 RAW+JPEG。\n" +
                        "长曝光如需独立 B 档，请先拨到 B 档，刷新后再选时长。改回 M 档也要刷新。"
                }
                Text(
                    "机身读数　快门 $shutterReadout · ISO $isoReadout\n$instructions",
                    color = c.textSecondary, fontSize = 11.sp, lineHeight = 16.sp,
                )
            } else {
                SectionHeader(title = "尼康 D5100 连接方式", subtitle = "VID 04B0 / PID 0429 · 切换后需断开重连")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickChip("FReLIT RAW14", selected = d5100Frelit) {
                        if (d5100Frelit) return@QuickChip
                        d5100Frelit = true
                        savePrefs()
                        toast("D5100 将从机身内存直读 RAW14，断开并重连后生效")
                    }
                    QuickChip("普通 PTP", selected = !d5100Frelit) {
                        if (!d5100Frelit) return@QuickChip
                        d5100Frelit = false
                        savePrefs()
                        toast("D5100 将使用普通 PTP（支持三点极轴拍照回传）；断开并重连后生效")
                    }
                }
                Text(
                    "FReLIT 从机身内存直读 RAW14，需 M 档、v1.01b 固件和高速 USB。主相机保存 JPEG + FITS，三点极轴和星图居中直接使用新帧，无需设置 JPEG 回传。",
                    color = c.textMuted, fontSize = 11.sp, lineHeight = 16.sp,
                )
            }

            SectionHeader(title = "相机操作日志", subtitle = "最近 ${logs.size} 条记录")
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
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(10.dp),
            color = if (selected) c.accentSoft else c.surfaceElevated,
            border = BorderStroke(
                width = if (selected) 1.dp else 0.8.dp,
                color = if (selected) c.borderAccent.copy(alpha = 0.65f) else c.borderSubtle,
            ),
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

    /** 未选择自定义槽位时的原保存目录。 */
    private fun phonePhotoFolder(): File =
        if (sonyConnected && Build.VERSION.SDK_INT >= 29) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "OnStepGuider")
        } else {
            File(appCtx.getExternalFilesDir(Environment.DIRECTORY_DCIM), "单反照片")
        }

    private fun selectedFolder() = runCatching { PhotoFolders.current(appCtx) }.onFailure {
        val message = "保存目录已失效，请在「存储 → 保存目录」中重新选择"
        log(message)
        toast(message)
    }

    private fun openPhoneFolder() {
        val slot = selectedFolder().getOrElse { return }
        val dir = phonePhotoFolder()
        folderDialogPath = slot?.label ?: dir.absolutePath
        folderError = null
        folderViewFile = null
        folderViewBitmap = null
        folderLoading = true
        folderFiles = emptyList()
        folderDialogOpen = true
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching {
                    slot?.images() ?: dir.listFiles().orEmpty()
                        .filter { it.isFile && canPreviewPhoto(it.name) }
                        .sortedByDescending { it.lastModified() }.map(PhonePhoto::local)
                }
            }
            if (!folderDialogOpen || folderViewFile != null) return@launch
            folderFiles = list.getOrElse {
                folderError = "无法读取目录，请在「存储 → 保存目录」重新选择或接回存储设备"
                emptyList()
            }
            folderLoading = false
        }
    }

    private fun copyFolderPath() {
        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("照片文件夹", folderDialogPath))
        toast("已复制文件夹路径")
    }

    private fun decodePhoto(file: PhonePhoto, sample: Int): Bitmap? =
        file.open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }

    private fun decodeSampled(file: PhonePhoto, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return decodePhoto(file, sample)
    }

    private fun openFolderPhoto(file: PhonePhoto) {
        folderViewFile = file
        folderViewBitmap = null
        folderLoading = true
        lifecycleScope.launch {
            val b = withContext(Dispatchers.IO) { runCatching { decodeSampled(file, 1800) }.getOrNull() }
            if (folderViewFile == file) {
                folderViewBitmap = b
                folderLoading = false
            }
        }
    }

    private fun closeFolderPhoto() {
        folderViewFile = null
        folderViewBitmap = null
        folderLoading = false
    }

    @Composable
    private fun FolderPhotoCell(file: PhonePhoto, modifier: Modifier = Modifier, onClick: () -> Unit) {
        val c = Beichen.colors
        val thumb by produceState<Bitmap?>(initialValue = null, file) {
            value = withContext(Dispatchers.IO) { runCatching { decodeSampled(file, 240) }.getOrNull() }
        }
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onClick() },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                val b = thumb
                if (b != null) {
                    Image(
                        bitmap = b.asImageBitmap(),
                        contentDescription = file.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = c.textMuted,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Text(
                text = file.name,
                color = c.textSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp),
            )
        }
    }

    @Composable
    private fun PhoneFolderDialog() {
        val c = Beichen.colors
        val viewing = folderViewFile
        Dialog(
            onDismissRequest = {
                if (viewing != null) closeFolderPhoto() else folderDialogOpen = false
            },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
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
                            Text(
                                text = viewing?.name ?: "手机照片文件夹",
                                color = c.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (viewing != null) "共 ${folderFiles.size} 张照片" else folderDialogPath,
                                color = c.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (viewing == null) {
                            BeichenButton(
                                text = "复制路径",
                                icon = Icons.Rounded.ContentCopy,
                                variant = BeichenButtonVariant.Tonal,
                                height = 32.dp,
                                onClick = { copyFolderPath() },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        BeichenButton(
                            text = if (viewing != null) "返回文件夹" else "关闭",
                            variant = BeichenButtonVariant.Primary,
                            height = 32.dp,
                            onClick = {
                                if (viewing != null) closeFolderPhoto() else folderDialogOpen = false
                            },
                        )
                    }
                    if (viewing != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black),
                            contentAlignment = Alignment.Center,
                        ) {
                            val b = folderViewBitmap
                            if (b != null) {
                                Image(
                                    bitmap = b.asImageBitmap(),
                                    contentDescription = viewing.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    text = if (folderLoading) "加载中…" else "无法预览这张图片",
                                    color = c.textMuted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    } else if (folderLoading) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text("正在读取文件夹…", color = c.textMuted, fontSize = 12.sp)
                        }
                    } else if (folderFiles.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text(
                                folderError ?: "没有可预览的图片。RAW 和 FITS 请用文件管理器查看。\n$folderDialogPath",
                                color = c.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items((folderFiles.size + 2) / 3) { row ->
                                val rowFiles = folderFiles.subList(row * 3, minOf(row * 3 + 3, folderFiles.size))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    rowFiles.forEach { f ->
                                        FolderPhotoCell(f, Modifier.weight(1f)) { openFolderPhoto(f) }
                                    }
                                    repeat(3 - rowFiles.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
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
                        if (!sonyConnected && frelit == null) BeichenButton(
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
                            "主相机诊断报告",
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
                                cm.setPrimaryClip(ClipData.newPlainText("地平线上单反诊断报告", text))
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

    // ------------------------------------------------------------------ 相机控制

    private fun loadSavedPrefs() {
        runCatching {
            val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            sp.getString(KEY_SHUTTER, null)?.takeIf { it.isNotBlank() }?.let { shutterInput = it }
            sp.getString(KEY_ISO, null)?.takeIf { it.isNotBlank() }?.let { ptpIso = it }
            frelitGain = FrelitD5100Camera.clampGain(sp.getInt(KEY_FRELIT_GAIN, FrelitD5100Camera.DEFAULT_GAIN)).toString()
            d5100Frelit = sp.getBoolean(KEY_D5100_FRELIT, true)
            sp.getString(KEY_BURST_GAP, null)?.takeIf { it.isNotBlank() }?.let { burstGapInput = it }
            sp.getString(KEY_BURST_TARGET, null)?.takeIf { it.isNotBlank() }?.let { burstTargetInput = it }
        }
    }

    private fun savePrefs() {
        if (!::appCtx.isInitialized) return
        runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_SHUTTER, beforeTether?.first ?: shutterInput)
                .putString(KEY_ISO, beforeTether?.second ?: ptpIso)
                .putInt(KEY_FRELIT_GAIN, frelitGain.toIntOrNull() ?: FrelitD5100Camera.DEFAULT_GAIN)
                .putBoolean(KEY_D5100_FRELIT, d5100Frelit)
                .putString(KEY_BURST_GAP, burstGapInput)
                .putString(KEY_BURST_TARGET, burstTargetInput)
                .apply()
        }
    }

    private fun log(msg: String) {
        logs.add("› $msg")
        while (logs.size > 100) logs.removeAt(0)
    }

    private fun storageKey(dev: UsbDevice) = "photo_destination_${dev.vendorId}_${dev.productId}"

    // 在 IO 线程读取，避免和 USB 通信争锁。富士、索尼始终以机身读回为准。
    private fun readStorage(): PhotoStorage {
        val device = ptp.connectedDevice ?: return PhotoStorage.offline
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ptp.photoStorage(prefs.getString(storageKey(device), null), prefs.getBoolean(KEY_SAVE_PHONE, false))
    }

    private fun toggleStorage() {
        if (storageBusy) {
            toast("请等待相机空闲并停止定时任务后再切换存储位置")
            return
        }
        storageOpen = true
    }

    private fun chooseStorage(mode: PhotoDestination) {
        storageOpen = false
        val session = polarSession ?: return
        val device = ptp.connectedDevice ?: return
        val previous = photoStorage
        if (storageBusy || !session.connected || mode !in previous.writable) {
            toast("相机状态已变化，请等待空闲后重新选择")
            return
        }
        if (!previous.bodySetting) {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(storageKey(device), mode.name).apply()
            photoStorage = previous.copy(current = mode)
            log("保存 · ${storageLabel(false)} · ${photoStorage.hint(mode)}")
            return
        }
        tetherSettingsBusy = true
        val resume = liveRunning && liveJob?.isActive == true
        lifecycleScope.launch {
            try {
                if (liveRunning || liveJob != null) stopLiveViewInternal()
                if (session !== polarSession || !session.connected) return@launch
                val (failure, actual) = withContext(Dispatchers.IO) {
                    ptp.setBodyStorage(device, mode) to readStorage()
                }
                if (session !== polarSession || !session.connected) return@launch
                photoStorage = actual
                val message = failure ?: if (actual.current == mode) "保存 · ${actual.label(false)} · ${actual.hint(mode)}"
                    else "未确认保存位置，请刷新机身参数"
                log(message)
                toast(message)
            } finally {
                if (session === polarSession) {
                    tetherSettingsBusy = false
                    if (resume && session.connected && !session.occupied && !liveRunning && liveJob == null &&
                        session.supportsLive && !ptp.fujiFramePending) startPtpLive()
                }
            }
        }
    }

    private fun guard(block: () -> Unit) {
        if (!linkAlive) {
            toast("请先连接相机"); return
        }
        block()
    }

    private fun toast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun onConnectClick() {
        if (connecting) {
            toast("正在连接中，请稍候…")
            return
        }
        if (connected || ptp.isConnected || frelit != null) {
            // 主动断开时，后续关闭会话产生的 USB 错误不计为掉线。
            activeUsage = null
            if (tetherConnected && (captureInFlight || ptp.isCaptureActive || polarSession?.reading == true)) {
                toast("正在断开${ptp.tetherBrand}连接，请确认机身快门和照片保存情况")
            }
            keepAliveJob?.cancel(); timerJob?.cancel(); burstJob?.cancel(); singleCaptureJob?.cancel(); previewLoadJob?.cancel()
            keepAliveJob = null; timerJob = null; burstJob = null; singleCaptureJob = null; previewLoadJob = null
            captureRun = null
            timerRunning = false; burstRunning = false; captureInFlight = false; singleCapturing = false; bulbExposing = false
            bulbProgressText = ""
            timerButtonLabel = "开始定时"
            previewHint = "未开启预览"
            panel = PreviewPanel.FULL
            previewFault = null
            previewBitmap = null
            lifecycleScope.launch {
                val wasFrelit = frelit != null
                frelitShotCancel?.set(true)
                stopLiveViewInternal()
                releasePolarSession()
                if (wasFrelit) {
                    // 等原生层跑完 CMD_CLEANUP 并恢复机身设置（最多 ~10 秒），再允许重新连接。
                    withContext(Dispatchers.IO) { releaseFrelitBlocking() }
                } else {
                    withContext(Dispatchers.IO) {
                        ptp.disconnect(graceful = true)
                    }
                }
                connected = false
                statusText = "已断开"
                log(if (wasFrelit) "已断开 FReLIT 会话，机身设置已恢复" else "已断开相机连接")
            }
            return
        }
        lifecycleScope.launch {
            val devices = withContext(Dispatchers.IO) { ptp.scan() }
            if (devices.isEmpty()) {
                toast("未找到 USB 相机，请检查 OTG 数据线和机身 USB 模式")
                deviceInfoText = "未找到 USB 拍摄设备。尼康 Z30 ${NikonZ30.USB_HINT}。富士选 USB 联机拍摄，佳能 EOS 选照片导入或遥控，索尼选电脑遥控。"
                log(deviceInfoText)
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
        if ((activity as? MainActivity)?.mainUvc != null) return
        if (connecting) return
        pendingDevice = dev
        awaitingPermission = false
        if (NikonZ30.matches(dev.vendorId, dev.productId)) {
            deviceInfoText = "已识别尼康 Z30 · USB PTP（04B0:0452）"
            log(deviceInfoText)
        }
        if (ptp.hasPermission(dev)) {
            doConnect(dev); return
        }
        if (!receiverRegistered) return permissionFailed("USB 授权监听未就绪，请重新打开应用")
        val mgr = appCtx.getSystemService(Context.USB_SERVICE) as UsbManager
        val flags = if (Build.VERSION.SDK_INT >= 31) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        awaitingPermission = true
        runCatching {
            val pi = PendingIntent.getBroadcast(appCtx, dev.deviceId, Intent(permAction).setPackage(appCtx.packageName), flags)
            mgr.requestPermission(dev, pi)
        }.onSuccess { log("已发起系统 USB 授权请求…") }
            .onFailure { permissionFailed("USB 授权请求失败（${it.javaClass.simpleName}），请重新插拔相机") }
    }

    private fun checkUsbGrant(expected: UsbDevice, finalResult: Boolean) {
        val current = ptp.scan().firstOrNull { it == expected && it.vendorId == expected.vendorId &&
            it.productId == expected.productId }
        when {
            current == null -> permissionFailed("USB 相机已拔出，请重新连接")
            ptp.hasPermission(current) -> {
                awaitingPermission = false
                log("USB 授权成功，正在连接…")
                doConnect(current)
            }
            finalResult -> permissionFailed("未获得 USB 授权，请点连接后允许访问")
        }
    }

    private fun permissionFailed(reason: String) {
        awaitingPermission = false
        statusText = reason
        log(reason)
        toast(reason)
    }

    /** 在 IO 线程同步关闭当前 FReLIT 会话。 */
    private fun releaseFrelitBlocking() {
        val cam = frelit
        frelit = null
        frelitDeviceId = -1
        frelitPreviewCancel?.set(true)
        frelitPreviewCancel = null
        frelitShotCancel?.set(true)
        frelitShotCancel = null
        if (cam != null) {
            cam.onLinkLost = null
            runCatching { cam.close() }
        }
    }

    /** 只连接用户选择的驱动，避免把普通 PTP 的快门响应误认为 RAW14 已可读。 */
    private fun doConnectFrelit(dev: UsbDevice, usage: CameraUsage) {
        connecting = true
        previewFault = null
        previewBitmap = null
        statusText = "连接中（FReLIT RAW14）…"
        log("检测到尼康 D5100（VID 04B0 PID 0429），尝试 FReLIT 1.3.0 原生 14 位驱动…")
        lifecycleScope.launch {
            var opening: FrelitD5100Camera? = null
            val opened = try {
                withContext(Dispatchers.IO) {
                    runCatching { FrelitD5100Camera.open(appCtx, dev).also { opening = it } }
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { opening?.close() }
                throw e
            }
            val cam = opened.getOrNull()
            if (cam == null) {
                usage.record(Stage.FAILED)
                connecting = false
                val err = opened.exceptionOrNull()?.message ?: "未知错误"
                statusText = "D5100 直读失败"
                previewFault = "$statusText · $err"
                deviceInfoText = "$err\n请确认机身为 M 档。若需使用普通 PTP，请在下方切换后重连。"
                log("FReLIT 未连接：$deviceInfoText")
                toast("$statusText · $err")
                return@launch
            }
            frelit = cam
            frelitDeviceId = dev.deviceId
            connecting = false
            connected = true
            activeUsage = usage
            usage.record(Stage.CONNECTED)
            previewBitmap = null
            previewFault = null
            previewHint = "未开启预览"
            lastPhonePhoto = null
            lastFits = null
            lastPhotoBytes = null
            pendingPhoneJpeg = null
            releasePolarSession()
            photoStorage = PhotoStorage.frelit
            cam.onLinkLost = { reason ->
                lifecycleScope.launch(Dispatchers.Main) {
                    if (frelit === cam) {
                        val was = connected
                        handleLinkLostUi("FReLIT USB 异常：$reason")
                        if (was) toast("D5100 连接中断：$reason")
                    }
                }
            }
            // FReLIT 模式下快门 = 原生 232µs–3600s；ISO 输入框复用为增益 0–300（默认 100）。
            val sec = shutterInput.trim().toDoubleOrNull()
                ?.coerceIn(FrelitD5100Camera.MIN_EXPOSURE_SEC, FrelitD5100Camera.MAX_EXPOSURE_SEC) ?: 1.0
            shutterInput = if (sec >= 1.0 && kotlin.math.abs(sec - sec.toLong()) < 1e-9) sec.toLong().toString()
            else "%.6f".format(Locale.US, sec).trimEnd('0').trimEnd('.')
            polarSession = FrelitPolarSession(
                cam,
                busy = { frelit !== cam || !connected || connecting || shooting || timerRunning },
                viewing = { liveRunning },
                prepareGain = {
                    previewLoadJob?.cancel()
                    if (liveRunning || liveJob != null) {
                        stopLiveViewInternal()
                        previewHint = "取图已暂停实时预览"
                    }
                    isoInput.toIntOrNull() ?: FrelitD5100Camera.DEFAULT_GAIN
                },
            )
            Core.polarDslr.value = polarSession
            refreshFrelitReadouts()
            deviceInfoText = buildString {
                appendLine("Nikon D5100 · FReLIT 1.3.0 RAW14")
                appendLine("4928×3264 RGGB14（原生 14 位，16 位容器） · 固件 v1.01b")
                appendLine("VID 04B0 PID 0429 · 每帧 32 MB · 出片 JPEG + FITS")
                append("驱动临时在机身 RAM 运行，断开时自动恢复 Live View/快门/存储设置")
            }
            statusText = "已连接"
            log("FReLIT 已连接：Nikon D5100 RAW14（4928×3264，14 位 RGGB，增益 ${isoInput}）")
            log("快门 ${shutterInput}s；支持 232µs–3600s 原生定时，无需 B 门二次触发")
            log("拍摄后保存到手机所选目录：JPEG 全幅 + 16 位 FITS（BAYERPAT=RGGB）")
            log("三点极轴和星图居中将直接使用 D5100 内存中的 RAW14 帧")
            refreshAll()
        }
    }

    private fun doConnect(dev: UsbDevice) {
        val host = activity as? MainActivity
        if (host?.mainAstro != null || host?.mainUvc != null) {
            connecting = false
            return
        }
        if (connecting) return
        if (linkAlive) {
            toast("请先断开当前单反再连接")
            return
        }
        val useFrelit = d5100Frelit && FrelitD5100Camera.matches(dev)
        val usage = CameraUsage(dev, useFrelit)
        usage.record(Stage.OPEN)
        if (useFrelit) {
            doConnectFrelit(dev, usage)
            return
        }
        connecting = true
        statusText = "连接中（等待就绪）…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { ptp.connect(dev) }
            connecting = false
            if (result.startsWith("OK:") && ptp.isConnected) {
                previewBitmap = null
                previewFault = null
                lastPhonePhoto = null
                lastFits = null
                lastPhotoBytes = null
                pendingPhoneJpeg = null
                connected = true
                activeUsage = usage
                usage.record(Stage.CONNECTED)
                tetherExposure = null
                tetherBulbSeconds = null
                if (tetherConnected) {
                    // 不继承上台相机的定时曝光，也不把上台设备的 ISO 当作新机身读数。
                    beforeTether = shutterInput to ptpIso
                    shutterInput = ""
                    isoInput = ""
                    shutterReadout = "—"
                    isoReadout = "—"
                    isoSupported = emptyList()
                    shutterCapText = "正在读取快门档位…"
                    log(if (fujiConnected) "富士 USB 联机试用 · 单拍、手动对焦。回传需 JPEG，存卡请先试拍确认"
                        else "佳能 EOS 实验性支持 · 机身存卡，回传手机和解算需 JPEG")
                }
                polarSession = PtpPolarSession(
                    ptp,
                    // 会话自行锁定解算采样。这里仅检查来自主相机页的任务，避免把自身判为忙。
                    busy = { !connected || connecting || shooting || timerRunning || tetherSettingsBusy },
                    viewing = { liveRunning },
                    toggleView = ::toggleLive,
                    onFocusShutter = { seconds ->
                        // 测焦已切回定时快门，不能继续显示之前的长曝或 B 门。
                        shutterInput = seconds.toString()
                        shutterReadout = fmtSec(seconds)
                        if (tetherConnected) {
                            tetherBulbSeconds = null
                            tetherExposure = tetherExposure?.copy(inBulb = false, bodySeconds = seconds, bulbSeconds = null)
                        }
                    },
                    beforeShot = {
                        previewLoadJob?.cancel()
                        if (liveRunning || liveJob != null) {
                            stopLiveViewInternal()
                            previewHint = "取图已暂停实时取景"
                            delay(300)
                        }
                    },
                )
                Core.polarDslr.value = polarSession
                statusText = "已连接"
                log(result.removePrefix("OK:"))
                val info = ptp.info
                deviceInfoText = if (info != null) {
                    buildString {
                        appendLine("${info.manufacturer} ${info.model}".trim())
                        appendLine("固件 ${info.deviceVersion}  序列号 ${info.serialNumber}")
                        append("VendorExt ${info.vendorExtensionId} · ${ptp.tetherDescription ?: ptp.sonyDescription ?: if (info.isNikon) "尼康" else "其他厂商"}")
                    }
                } else {
                    buildString {
                        appendLine("设备信息未返回，但 PTP 会话已建立")
                        ptp.connectedDevice?.let { appendLine("VID %04X PID %04X".format(it.vendorId, it.productId)) }
                        append(if (ptp.isNikonCamera) "尼康设备 · 已尝试进入电脑控制模式" else "非尼康设备")
                    }
                }
                storageOpen = false
                photoStorage = PhotoStorage.offline
                refreshAll()
                startKeepAlive()
            } else {
                connected = false
                usage.record(Stage.FAILED)
                statusText = "连接失败"
                val reason = if (result.startsWith("OK:")) "连接期间相机已断开" else result
                deviceInfoText = if (NikonZ30.matches(dev.vendorId, dev.productId)) "尼康 Z30 · USB 04B0:0452\n$reason" else reason
                log("连接失败：$reason")
                toast(reason)
            }
        }
    }

    private fun refreshAll(recheckStorage: Boolean = false) {
        if (storageBusy) {
            toast("请等待相机空闲后再刷新")
            return
        }
        lifecycleScope.launch {
            if (frelit != null && connected) {
                refreshFrelitReadouts()
                statusText = "已连接 · RAW14"
                return@launch
            }
            if (!connected || !ptp.isConnected) return@launch
            statusText = "读取参数…"
            val owner = polarSession
            tetherSettingsBusy = true
            val (snap, storage) = try {
                withContext(Dispatchers.IO) {
                    if (recheckStorage) ptp.refreshStorage()
                    ptp.snapshot() to readStorage()
                }
            } finally {
                if (owner === polarSession) tetherSettingsBusy = false
            }
            if (!connected || !ptp.isConnected || owner !== polarSession) return@launch
            photoStorage = storage
            statusText = "已连接"
            val s = snap.status
            if (sonyConnected) {
                log(s.message)
                log("保存 · ${storageLabel(false)} · ${ptp.sonyDestination.hint}")
                // 机身也可以通过拨轮修改参数。B 门的计时秒数仍由用户指定。
                ptp.sonyShutterSeconds?.let { shutterInput = it.toString() }
                if (s.iso.toIntOrNull() != null) isoInput = s.iso
            }
            shutterReadout = s.shutter
            isoReadout = s.iso
            batteryReadout = if (s.battery > 0) "${s.battery}%" else "—"

            val range = snap.shutterRange
            shutterMinSec = range.minSec ?: (1.0 / 8000.0)
            shutterMaxSec = range.maxSec ?: PtpCameraLink.DEFAULT_MAX_TIMED_SHUTTER_SEC
            shutterCapSource = range.source
            isoSupported = snap.isoValues
            shutterCapText = "常规快门 ${fmtSec(shutterMinSec)}~${fmtSec(shutterMaxSec)} · >${fmtSec(shutterMaxSec)} 自动 B 门"
            if (sonyConnected && !range.supportsBulb) shutterCapText = "索尼 · B 门未声明，请检查机身 M 档"
            if (tetherConnected) {
                val inBulb = ptp.tetherInBulb
                if (!inBulb || !range.supportsBulb) tetherBulbSeconds = null
                val exposure = TetherExposureUi(
                    ptp.tetherTimedShutters, shutterMaxSec, range.supportsBulb,
                    inBulb, ptp.tetherShutterSeconds, tetherBulbSeconds,
                    allowUnknownShutter = !fujiConnected,
                )
                tetherExposure = exposure
                shutterInput = exposure.seconds?.toString().orEmpty()
                isoInput = s.iso.takeIf { (it.toIntOrNull() ?: 0) > 0 }.orEmpty()
                shutterCapText = when {
                    inBulb && !range.supportsBulb -> "USB B 门不可用，请切回 M 档后刷新"
                    inBulb && exposure.seconds == null -> "B 档，请指定超过 ${fmtSec(shutterMaxSec)} 的时长"
                    inBulb -> "B 门计时 ${fmtSec(requireNotNull(exposure.seconds))}"
                    exposure.seconds == null && fujiConnected -> "快门未知，请切到 M/T 档后刷新"
                    exposure.seconds == null -> "使用机身快门，调节后点刷新"
                    fujiConnected && !range.supportsBulb -> "机身定时曝光，使用 B 门请切到 B 档后重连"
                    !range.supportsBulb -> "未检测到 B 门，请检查机身模式"
                    else -> "超过 ${fmtSec(shutterMaxSec)} 使用 B 门"
                }
                log("${ptp.tetherBrand} · $shutterCapText · ${storageLabel(false)}")
            }
            log("参数：快门 ${s.shutter} / ISO ${s.iso} / 电量 ${s.battery}%")
            log("能力：常规快门 ${fmtSec(shutterMinSec)}~${fmtSec(shutterMaxSec)}（$shutterCapSource），B门=${if (range.supportsBulb) "支持" else "未声明"}，ISO ${isoSupported.size} 档")
        }
    }

    private fun fmtSec(sec: Double): String = when {
        sec <= 0 -> "—"
        sec < 1.0 -> "1/${kotlin.math.round(1.0 / sec).toLong().coerceAtLeast(1)}s"
        kotlin.math.abs(sec - kotlin.math.round(sec)) < 0.01 -> "${kotlin.math.round(sec).toLong()}s"
        else -> "%.1fs".format(java.util.Locale.US, sec)
    }

    private fun applyShutter() {
        val sec = shutterInput.trim().toDoubleOrNull()
        if (sec == null || !sec.isFinite() || sec <= 0) {
            toast("请输入大于 0 的快门秒数"); return
        }
        if (sec > PtpCameraLink.MAX_BULB_EXPOSURE_SEC) {
            toast("单张最长支持 ${PtpCameraLink.MAX_BULB_EXPOSURE_SEC.toInt()} 秒（1 小时）")
            return
        }
        savePrefs()
        if (sec < shutterMinSec && !tetherConnected) {
            shutterWarnSec = sec
        } else {
            writeShutter(sec)
        }
    }

    private fun writeShutter(sec: Double) {
        if (tetherSettingsBusy) { toast("请等待相机设置完成"); return }
        val camF = frelit
        if (camF != null) {
            val effUs = FrelitD5100Camera.clampExposureUs(sec)
            savePrefs()
            refreshFrelitReadouts()
            lifecycleScope.launch {
                val eff = withContext(Dispatchers.IO) { camF.effectiveUs(effUs) }
                if (frelit === camF) {
                    val effMs = eff / 1000.0
                    log("FReLIT 曝光已设定 ${fmtSec(sec)}（请求 ${effUs}µs，量化后约 ${"%.3f".format(Locale.US, effMs)} ms）")
                    toast("已设定 ${fmtSec(sec)}（FReLIT 量化 ${"%.3f".format(Locale.US, effMs)} ms）")
                    refreshAll()
                }
            }
            return
        }
        val useBulb = PtpCameraLink.needsBulbMode(sec, shutterMaxSec)
        val owner = polarSession
        val tethered = tetherConnected
        if (tethered) {
            if (focusBusy || timerRunning || tetherSettingsBusy || tetherExposure == null) {
                shutterInput = tetherExposure?.seconds?.toString().orEmpty()
                toast("请等待相机空闲后再设置快门")
                return
            }
            if (fujiConnected && useBulb && tetherExposure?.supportsBulb != true) {
                shutterInput = tetherExposure?.seconds?.toString().orEmpty()
                toast("机身未提供该档位，请在 M/T 档调整后刷新，或切到 B 档后重连")
                return
            }
            // 新设置经机身确认前，不能沿用上次 B 门计时拍摄。
            tetherBulbSeconds = null
            tetherSettingsBusy = true
        }
        lifecycleScope.launch {
            statusText = if (useBulb) "切换 B 门…" else "写入快门…"
            val ok = withContext(Dispatchers.IO) {
                if (useBulb) ptp.setBulbShutter() else ptp.setShutterSeconds(sec)
            }
            if (owner !== polarSession || !connected) return@launch
            statusText = "已连接"
            if (tethered) {
                tetherSettingsBusy = false
                if (ok && useBulb) tetherBulbSeconds = sec
                val message = when {
                    !ok -> ptp.lastError().ifBlank {
                        if (useBulb) "请切到机身 B 档后刷新，再指定时长"
                        else "请在机身 M 档调整快门后刷新"
                    }
                    useBulb -> "${ptp.tetherBrand} B 门计时 ${fmtSec(sec)}"
                    else -> "已请求调整快门，以机身读数为准"
                }
                log(message)
                toast(message)
                refreshAll()
                return@launch
            }
            if (useBulb) {
                if (ok) {
                    log("快门已保存 ${fmtSec(sec)}（>${fmtSec(shutterMaxSec)} 自动 B 门），相机已切至 Bulb")
                    toast("已保存 ${fmtSec(sec)}（自动 B 门）")
                    refreshAll()
                } else {
                    val detail = ptp.lastWriteInfo()
                    log("已保存 ${fmtSec(sec)}，但自动切至 B 门失败（${detail.ifBlank { "请将相机物理转盘旋至 M 档" }}）")
                    toast("已保存 ${fmtSec(sec)}，切 B 门失败：请将相机转盘旋至 M 档")
                }
            } else {
                if (ok) {
                    log("快门已写入 ${fmtSec(sec)}（$sec 秒）")
                    toast("快门已写入 ${fmtSec(sec)}")
                    refreshAll()
                } else {
                    log("快门写入失败（请确认相机转盘处于 M/S 档，可点诊断查看详情）")
                    toast(if (sonyConnected) "请在机身调节快门并刷新，或检查 M/S 档" else "快门写入失败，请检查相机是否为 M/S 档")
                }
            }
        }
    }

    private fun applyIso() {
        val iso = isoInput.trim().toIntOrNull()
        if (iso == null || iso < 0 || (iso == 0 && frelit == null)) {
            toast("请输入有效的 ISO 数值"); return
        }
        val camF = frelit
        if (camF != null) {
            if (iso !in FrelitD5100Camera.MIN_GAIN..FrelitD5100Camera.MAX_GAIN) {
                toast("FReLIT 增益范围 0–300（复用 ISO 输入框），当前保持 ${isoInput}")
                return
            }
            isoInput = iso.toString()
            savePrefs()
            refreshFrelitReadouts()
            log("FReLIT 增益已设为 $iso（APGC ${iso * 120 / 300}，0–300）")
            toast("FReLIT 增益已设为 $iso")
            refreshAll()
            return
        }
        if (tetherConnected && (focusBusy || timerRunning || tetherSettingsBusy || tetherExposure == null || iso !in isoSupported)) {
            isoInput = isoReadout.takeIf { (it.toIntOrNull() ?: 0) > 0 }.orEmpty()
            toast(if (iso !in isoSupported) "机身未报告此 ISO 档位，请在机身调整后刷新" else "请等待相机空闲后再设置 ISO")
        } else if (isoSupported.isNotEmpty() && iso !in isoSupported) {
            isoWarnVal = iso
        } else {
            writeIso(iso)
        }
    }

    private fun writeIso(iso: Int) {
        if (tetherSettingsBusy) { toast("请等待相机设置完成"); return }
        val owner = polarSession
        val tethered = tetherConnected
        if (tethered) tetherSettingsBusy = true
        lifecycleScope.launch {
            statusText = "写入 ISO…"
            val ok = withContext(Dispatchers.IO) { ptp.setIso(iso) }
            if (owner !== polarSession || !connected) return@launch
            statusText = "已连接"
            if (tethered) {
                tetherSettingsBusy = false
                val message = if (ok) "已请求 ISO $iso，以机身读数为准"
                    else ptp.lastError().ifBlank { "请在机身调整 ISO 后刷新" }
                log(message)
                toast(message)
                refreshAll()
            } else if (ok) {
                log("ISO 已写入 $iso")
                toast("ISO 已写入 $iso")
                refreshAll()
            } else {
                log("ISO 写入失败（请关闭机身自动 ISO，可点诊断查看详情）")
                toast(if (sonyConnected) "请在机身调节 ISO 并刷新" else "ISO 写入失败，请检查机身自动 ISO 是否关闭")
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
        if (polarSession?.reading == true) {
            toast("相机正在为解算拍摄，请等待完成")
            return
        }
        if (!checkTetherExposure()) return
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
            if (focusBusy || !connected || !linkAlive) {
                timerHintText = "$hhmm 未触发，相机正忙或已断开"
                log(timerHintText)
                return@launch
            }
            timerHintText = "$hhmm 已触发拍摄"
            log("到达设定时刻 $hhmm，触发拍摄")
            if (burstEnabled) startBurst() else captureOnce()
        }
    }

    private suspend fun stopLiveViewInternal() {
        frelitPreviewCancel?.set(true)
        val job = liveJob
        if (job != null) {
            job.cancel()
            job.join()
        }
        if (liveJob === job) {
            liveJob = null
            liveRunning = false
        }
    }

    private fun rememberFujiLive() = FujiLiveResume(polarSession?.takeIf {
        fujiConnected && liveRunning && liveJob?.isActive == true
    })

    private fun resumeFujiLive(resume: FujiLiveResume<PolarDslrSession>) {
        if (!fujiConnected || liveRunning || liveJob != null) return
        val owner = resume.take(polarSession, ptp.fujiFramePending) ?: return
        if (!owner.connected || owner.occupied || !owner.supportsLive) return
        log("富士拍摄结束，正在恢复实时取景")
        startPtpLive(resumingFuji = true)
    }

    private fun toggleLive() {
        if (tetherSettingsBusy) { toast("请等待相机设置完成"); return }
        if (frelit != null) {
            toggleFrelitLive()
            return
        }
        if (liveJob != null || liveRunning) {
            lifecycleScope.launch {
                stopLiveViewInternal()
                previewHint = "实时预览已停止"
                log("实时预览已关闭")
            }
            return
        }
        startPtpLive()
    }

    private fun startPtpLive(resumingFuji: Boolean = false) {
        if (!canPreview) {
            toast("机身未报告 USB 实时取景支持，请在机身取景或试拍")
            return
        }
        if (captureInFlight || (tetherConnected && (focusBusy || ptp.isCaptureActive))) {
            toast("拍摄尚未完成，请稍候再开预览")
            return
        }
        previewLoadJob?.cancel()
        previewLoadJob = null
        liveRunning = true
        awaitingFujiFrame = fujiConnected
        previewHint = "正在开启实时取景…"
        previewFault = null
        val owner = polarSession
        val resumeUsage = activeUsage.takeIf { resumingFuji }
        liveJob = lifecycleScope.launch {
            var opened = false
            var receivedFirstFrame = false
            try {
                // 切换画面来源可能发生在 USB 启动命令尚未返回时，取消也要关闭已开启的取景。
                val started = withContext(Dispatchers.IO) {
                    runCatching { ptp.startLiveView { isActive && owner?.connected == true } }
                        .getOrNull().also { opened = it?.ok == true }
                }
                if (polarSession !== owner) return@launch
                if (!opened) {
                    previewHint = if (tetherConnected) ptp.lastError().ifBlank { "未能开启取景，请检查机身照片模式" }
                        else "开启失败：机身可能不支持实时取景（0x%04X）".format(started?.code ?: 0)
                    previewFault = previewHint
                    if (resumingFuji) log("富士恢复取景失败 · $previewHint")
                    else if (fujiConnected) log(previewHint)
                    toast(if (tetherConnected) previewHint else "实时预览开启失败")
                    return@launch
                }
                var frames = 0
                var missingFrames = 0
                var lastPreview = 0L
                var consecutiveTransportErr = 0
                var lastEventDrainMs = System.currentTimeMillis()
                while (isActive && ptp.isConnected && polarSession === owner) {
                    // 取景期间每秒由相机对应驱动处理事件和保活。
                    val now = System.currentTimeMillis()
                    if (now - lastEventDrainMs >= 1000L) {
                        lastEventDrainMs = now
                        val alive = withContext(Dispatchers.IO) { runCatching { ptp.keepAliveTick() }.getOrDefault(false) }
                        if (!alive || !ptp.isConnected) break
                    }
                    val requestedAt = System.currentTimeMillis()
                    val frameRes = withContext(Dispatchers.IO) { ptp.getLiveViewFrameResult() }
                    if ((sonyConnected || tetherConnected) && !frameRes.isTransportError) missingFrames++
                    if (missingFrames > 25) {
                        val message = if (tetherConnected) ptp.lastError().ifBlank { "未返回取景画面，请检查机身照片模式或改用试拍" }
                            else "索尼未返回 JPEG 取景画面，请检查机身模式和实时取景设置"
                        previewFault = message
                        log(message)
                        toast(message)
                        break
                    }
                    when {
                        frameRes.ok -> {
                            consecutiveTransportErr = 0
                            // 始终读取 PTP 数据并保活。解算、调焦使用的帧不受预览节流影响。
                            val presentedAt = android.os.SystemClock.elapsedRealtime()
                            if (!focusBusy && owner?.reading != true &&
                                !PhoneThermals.current.allowPreview(lastPreview, presentedAt)) {
                                missingFrames = 0
                                delay(100)
                                continue
                            }
                            val decoded = withContext(Dispatchers.IO) {
                                val jpg = ptp.extractJpeg(frameRes.data)
                                if (jpg == null) null else {
                                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                                    val b = BitmapFactory.decodeByteArray(jpg, 0, jpg.size, opts)
                                    if (b == null) null else Pair(b, jpg)
                                }
                            }
                            if (decoded != null) {
                                val (bmp, jpg) = decoded
                                if (polarSession !== owner) break
                                owner?.live?.value = PolarLiveImage(jpg, bmp, requestedAt)
                                lastPreview = presentedAt
                                previewBitmap = bmp
                                previewFault = null
                                missingFrames = 0
                                if (frames == 0) {
                                    awaitingFujiFrame = false
                                    receivedFirstFrame = true
                                    resumeUsage?.liveResume(true)
                                    if (resumingFuji) log("富士实时取景已恢复，收到新画面")
                                }
                                frames++
                                previewHint = "实时预览 · 第 $frames 帧 · ${jpg.size / 1024} KB"
                            } else {
                                previewHint = "等待取景帧…"
                            }
                            delay(100)
                        }
                        frameRes.isBusyOrNotReady -> {
                            // 尼康刚启动或测光调整期返回 DeviceBusy/NotReady 属正常现象，放慢节奏等待即可
                            previewHint = "相机准备取景帧…"
                            delay(250)
                        }
                        frameRes.isTransportError -> {
                            consecutiveTransportErr++
                            previewHint = "取景通信异常（第 $consecutiveTransportErr 次）…"
                            previewFault = previewHint
                            if (!ptp.isConnected || consecutiveTransportErr >= 3) {
                                break
                            }
                            delay(300)
                        }
                        else -> {
                            previewHint = "取景返回 0x%04X".format(frameRes.code and 0xFFFF)
                            previewFault = previewHint
                            delay(250)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                previewHint = "实时预览中断：${t.message ?: "USB 可能已断开"}"
                previewFault = previewHint
            } finally {
                // 只统计拍后自动恢复。用户取消、切换机身、连接丢失不算取景失败。
                if (resumeUsage != null && !receivedFirstFrame && isActive &&
                    activeUsage === resumeUsage && polarSession === owner && ptp.isConnected) {
                    resumeUsage.liveResume(false)
                }
                // 机身对应驱动负责退出取景，避免重复关闭。
                owner?.live?.value = null
                if (opened && polarSession === owner) withContext(NonCancellable + Dispatchers.IO) {
                    if (ptp.isConnected && Core.polarDslr.value === owner) runCatching { ptp.endLiveView() }
                }
                if (polarSession === owner) {
                    awaitingFujiFrame = false
                    liveJob = null
                    liveRunning = false
                }
            }
        }
    }

    /** FReLIT 实时预览：连续 0.1s 全幅曝光 + 降采样，帧率受 USB2 传输限制（约 1 帧/1–2 秒）。 */
    private fun toggleFrelitLive() {
        if (polarSession?.reading == true) {
            toast("D5100 正在为解算读取 RAW14")
            return
        }
        if (liveJob != null || liveRunning) {
            frelitPreviewCancel?.set(true)
            lifecycleScope.launch {
                stopLiveViewInternal()
                previewHint = "实时预览已停止"
                log("FReLIT 实时预览已关闭")
            }
            return
        }
        if (captureInFlight) {
            toast("正在曝光/保存中，请稍候再开预览")
            return
        }
        val cam = frelit ?: return
        previewLoadJob?.cancel()
        previewLoadJob = null
        val token = Any()
        frelitLiveToken = token
        liveRunning = true
        previewHint = "FReLIT 实时预览启动中…"
        previewFault = null
        val gain = (isoInput.trim().toIntOrNull() ?: FrelitD5100Camera.DEFAULT_GAIN)
            .coerceIn(FrelitD5100Camera.MIN_GAIN, FrelitD5100Camera.MAX_GAIN)
        liveJob = lifecycleScope.launch {
            var frames = 0
            var lastPreview = 0L
            try {
                while (isActive && frelit === cam && connected) {
                    val cancel = AtomicBoolean(false)
                    frelitPreviewCancel = cancel
                    val t0 = System.currentTimeMillis()
                    val result = withContext(Dispatchers.IO) {
                        runCatching { cam.previewFrame(100_000L, gain, cancel, 1280) }
                    }
                    if (!isActive || frelit !== cam) break
                    if (result.isFailure) {
                        val msg = result.exceptionOrNull()?.message ?: "USB 通信失败"
                        previewHint = "FReLIT 预览中断：$msg"
                        previewFault = previewHint
                        break
                    }
                    val bmp = result.getOrNull()
                    if (bmp != null) {
                        val presentedAt = android.os.SystemClock.elapsedRealtime()
                        if (!focusBusy && !PhoneThermals.current.allowPreview(lastPreview, presentedAt)) continue
                        lastPreview = presentedAt
                        previewBitmap = bmp
                        previewFault = null
                        frames++
                        previewHint = "FReLIT 实时预览 · 第 $frames 帧 · ${System.currentTimeMillis() - t0} ms/帧（0.1s 取景曝光）"
                    } else if (cancel.get()) {
                        break
                    } else {
                        previewHint = "FReLIT 预览未返回帧，重试中…"
                        delay(500)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                previewHint = "FReLIT 预览中断：${t.message ?: "USB 异常"}"
                previewFault = previewHint
            } finally {
                if (frelitLiveToken === token) {
                    frelitPreviewCancel = null
                    liveJob = null
                    liveRunning = false
                }
            }
        }
    }

    private fun showLastPhoto() {
        if (tetherSettingsBusy) { toast("请等待相机设置完成"); return }
        if (focusBusy) {
            toast("请等待相机空闲后再读取照片")
            return
        }
        if (frelit != null) {
            photoDialogOpen = true
            val local = lastPhonePhoto
            if (local == null) {
                photoDialogBitmap = previewBitmap
                photoDialogState = "尚未拍摄 FReLIT 照片"
                toast("还没有拍摄 FReLIT 照片")
                return
            }
            photoDialogBitmap = previewBitmap
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        decodePhoto(local, 2)
                    }.getOrNull()
                }
                if (photoDialogOpen && lastPhonePhoto === local) {
                    if (bmp != null) photoDialogBitmap = bmp
                    val fits = lastFits
                    photoDialogState = buildString {
                        append("FReLIT 14bit RAW · ${local.name} · JPEG ${local.size / 1024} KB")
                        if (fits != null) append(" · FITS ${fits.size / 1024 / 1024} MB")
                    }
                }
            }
            return
        }
        if (fujiConnected && !phoneTarget) {
            toast("请在富士机身存储卡查看照片")
            return
        }
        if (sonyConnected) {
            val file = ptp.sonyLastPhoto
            if (file == null) {
                toast(if (photoStorage.current == PhotoDestination.CARD) "请在机身存储卡查看" else "本次连接尚未接收到照片")
                return
            }
            if (!file.jpeg) {
                toast("原片已保存至 ${file.path}")
                return
            }
            photoDialogState = file.path
            photoDialogBitmap = null
            photoDialogOpen = true
            lifecycleScope.launch {
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching {
                        appCtx.contentResolver.openInputStream(android.net.Uri.parse(file.uri))?.use {
                            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
                        }
                    }.getOrNull()
                }
                if (photoDialogOpen && ptp.sonyLastPhoto == file) {
                    photoDialogBitmap = bitmap
                    if (bitmap == null) photoDialogState = "无法预览 · ${file.path}"
                }
            }
            return
        }
        photoDialogOpen = true
        photoDialogBitmap = previewBitmap
        val tethered = tetherConnected
        val owner = polarSession
        // 写入时存储设备可能已被拔掉。保留本次回传，允许换目录后手动重试，不重新触发快门。
        val pending = pendingPhoneJpeg
        if (pending != null) {
            lastPhotoBytes = pending
            photoDialogState = "本次 JPEG 尚未保存，请确认目录后点「保存到手机」"
            lifecycleScope.launch {
                val image = withContext(Dispatchers.IO) {
                    BitmapFactory.decodeByteArray(pending, 0, pending.size, BitmapFactory.Options().apply { inSampleSize = 4 })
                }
                if (photoDialogOpen && pendingPhoneJpeg === pending) photoDialogBitmap = image
            }
            return
        }
        photoDialogState = if (tethered) "正在读取本次连接拍摄的照片…" else "正在读取相机最新照片…"
        lifecycleScope.launch {
            val local = lastPhonePhoto
            if (local != null) {
                val pair = withContext(Dispatchers.IO) {
                    runCatching {
                        val b = decodeSampled(local, 2400)
                        if (b == null || local.size !in 1..(64L * 1024 * 1024)) null
                        else Pair(b, local.open().use { stream ->
                            val bytes = ByteArray(local.size.toInt())
                            java.io.DataInputStream(stream).readFully(bytes)
                            check(stream.read() == -1)
                            bytes
                        })
                    }.getOrNull()
                }
                if (owner !== polarSession || !photoDialogOpen) return@launch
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
            if (owner !== polarSession || !photoDialogOpen) return@launch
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
            if (owner !== polarSession || !photoDialogOpen) return@launch
            if (pair != null) {
                val (big, full) = pair
                lastPhotoBytes = full
                photoDialogBitmap = big
                if (!liveRunning) {
                    previewBitmap = big
                    previewHint = "最新照片 · ${full.size / 1024} KB"
                }
                photoDialogState = "相机最新照片 · ${full.size / 1024} KB"
            } else {
                photoDialogState = if (small != null) "仅取到缩略图（机身拒绝全图下载）" else "未取到照片"
                if (small == null) {
                    if (tethered) photoDialogState = "未收到本次连接拍摄的照片，请启用 JPEG 后试拍"
                    toast(if (tethered) photoDialogState else "未取到照片，相机可能不支持对象下载")
                }
            }
        }
    }

    private fun saveLastPhotoBytes() {
        val bytes = lastPhotoBytes
        if (bytes == null) {
            toast("照片尚未读取完成"); return
        }
        val destination = selectedFolder().getOrElse { return }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { savePhoneJpeg(destination, bytes) } }
            result.onSuccess { file ->
                if (pendingPhoneJpeg === bytes) {
                    pendingPhoneJpeg = null
                    lastPhonePhoto = file
                    photoDialogState = "已保存 · ${file.name}"
                    previewFault = null
                }
                toast("已保存：${file.path}")
            }.onFailure { toast("保存失败，请检查目录授权和剩余空间") }
        }
    }

    private fun savePhoneJpeg(folder: PhotoFolder?, bytes: ByteArray): PhonePhoto {
        if (folder != null) return folder.save("DSC_${System.currentTimeMillis()}.jpg", "image/jpeg") { it.write(bytes) }
        val dir = phonePhotoFolder()
        check(dir.isDirectory || dir.mkdirs())
        return PhonePhoto.local(PtpPhotoFiles.save(dir, bytes))
    }

    private fun loadLatestPreview() {
        previewLoadJob?.cancel()
        if (frelit != null) {
            previewLoadJob = lifecycleScope.launch {
                delay(300)
                if (frelit == null || liveRunning || captureInFlight) return@launch
                val local = lastPhonePhoto
                val b = if (local == null) null else withContext(Dispatchers.IO) {
                    runCatching {
                        decodePhoto(local, 2)
                    }.getOrNull()
                }
                if (b != null) {
                    previewBitmap = b
                    previewFault = null
                    previewHint = "FReLIT 刚拍摄 · ${local!!.name}（点击缩略图查看）"
                } else {
                    previewHint = "拍摄完成，点「照片」读取"
                }
            }
            return
        }
        previewLoadJob = lifecycleScope.launch {
            delay(400)
            if (!connected || !ptp.isConnected || liveRunning || captureInFlight) return@launch
            val local = lastPhonePhoto
            if (local != null) {
                val sample = if (tetherConnected) 4 else 1
                val b = withContext(Dispatchers.IO) {
                    runCatching { decodePhoto(local, sample) }.getOrNull()
                }
                if (b != null) {
                    previewBitmap = b
                    previewHint = "刚拍摄 · ${local.name}（点击缩略图查看）"
                    return@launch
                }
            }
            val b = withContext(Dispatchers.IO) {
                val t = runCatching { ptp.latestThumbBytes() }.getOrNull()
                t?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            if (b != null) {
                previewBitmap = b
                previewHint = "刚拍摄（点击缩略图查看大图）"
            } else {
                previewHint = "拍摄完成，点「照片」读取"
            }
        }
    }

    private fun onCaptureClick() {
        if (polarSession?.reading == true || (tetherConnected && !shooting && ptp.isCaptureActive)) {
            toast(if (frelit != null) "D5100 正在为解算读取 RAW14" else "相机正在为解算拍摄，请等待完成")
            return
        }
        if (burstRunning) {
            captureCancelRequested = true
            frelitShotCancel?.set(true)
            burstJob?.cancel()
            log("已请求停止连拍")
            if (tetherConnected && captureInFlight) toast("已请求停止，请检查机身快门和照片保存情况")
            return
        }
        if (singleCaptureJob?.isActive == true) {
            captureCancelRequested = true
            frelitShotCancel?.set(true)
            if (frelit != null) {
                log("正在取消 FReLIT 曝光（机身约 0.5–0.8 秒内回到空闲并丢弃该帧）…")
                statusText = "正在取消 FReLIT 曝光…"
            } else if (tetherConnected) {
                log("已请求停止拍摄，请确认机身快门和照片保存情况")
                statusText = "正在停止${ptp.tetherBrand}拍摄…"
            } else {
                log("正在手动提前结束曝光，发送关快门指令…")
                statusText = "正在关闭快门…"
            }
            return
        }
        if (burstEnabled) {
            startBurst()
        } else {
            captureOnce()
        }
    }

    private fun startBurst() {
        if (focusBusy || burstJob != null || ptp.isCaptureActive) {
            toast("相机正忙，请等待当前拍摄完成")
            return
        }
        val raw = burstGapInput.trim().toDoubleOrNull() ?: 2.0
        val gap = maxOf(MIN_BURST_GAP_SEC.toDouble(), raw)
        burstGapInput = gap.toString()
        // 目标张数：0/空/非法 = 不限张数
        val target = burstTargetInput.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        savePrefs()
        burstRunning = true
        log(
            if (target > 0) "连拍开始：共 $target 张，间隔 $gap 秒（拍满自动停止；也可点下方按钮提前停止）"
            else "连拍开始：不限张数，间隔 $gap 秒拍下一张（再点下方按钮停止）"
        )
        // 首张前若导星未就绪可能同步返回，先登记任务再启动，避免残留已结束的 Job。
        burstJob = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val burst = DslrBurst(target)
            val run = CaptureRun(target, plannedExposureMs(), (gap * 1000).toLong())
            captureRun = run
            // 首张前可能等待导星，此间用户仍可主动关闭取景。实际开始拍摄时才记录状态。
            val resume by lazy(LazyThreadSafetyMode.NONE) { rememberFujiLive() }
            var failure: String? = null
            try {
                val dither = captureDither(appCtx, target) { statusText = it }
                val result = burst.run(
                    connected = { connected && linkAlive },
                    beforeNext = { completed ->
                        run.awaitReady()
                        dither.beforeNext(completed)
                        run.beginFrame(plannedExposureMs())
                        dither.checkReady()
                    },
                    shoot = { n ->
                        statusText = if (target > 0) "连拍第 $n/$target 张 · 剩 ${target - n + 1} 张" else "连拍第 $n 张…"
                        resume.shot {
                            doCapture(loadPreview = false, dither = dither, confirmClosed = dither.due(n))
                        }.also { if (it == DslrShot.SUCCESS) run.saved(n) }
                    },
                    interval = { completed ->
                        log(if (sonyConnected) "第 $completed 张快门已释放" else "连拍第 $completed 张成功")
                        statusText = if (target > 0) "剩 ${target - completed} 张 · 间隔 ${gap}s…" else "连拍间隔 ${gap}s…"
                        run.waitInterval()
                    },
                )
                when (result) {
                    DslrShot.SUCCESS -> {
                        log("已完成全部 $target 张，连拍自动停止")
                        toast("连拍完成：共 $target 张")
                    }
                    DslrShot.PHONE_UNCONFIRMED -> failure = "未能确认本张已保存到手机"
                    DslrShot.SHUTTER_UNCONFIRMED -> failure = "无法确认机身已完成曝光，未抖动。请改用手机回传或关闭抖动"
                    DslrShot.FAILED -> failure = "第 ${burst.taken + 1} 张拍摄失败"
                    null -> failure = if (isActive) "相机已断开" else null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
            } finally {
                if (burstJob === coroutineContext[Job]) {
                    captureRun = null
                    burstJob = null
                    burstRunning = false
                    bulbExposing = false
                    bulbProgressText = ""
                    val message = failure?.let { "连拍停止，已成功 ${burst.taken} 张。$it" }
                    if (message != null) {
                        log(message)
                        toast(message)
                    }
                    if (connected) statusText = message ?: "已连接"
                    resumeFujiLive(resume)
                }
            }
        }
        burstJob?.start()
    }

    private fun captureOnce() {
        if (captureInFlight || singleCaptureJob?.isActive == true) {
            toast("上一张尚未完成拍摄…")
            return
        }
        singleCapturing = true
        singleCaptureJob = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val resume = rememberFujiLive()
            try {
                captureRun = CaptureRun(1, plannedExposureMs()).also { it.beginFrame() }
                val shot = resume.shot { doCapture(loadPreview = resume.showPhoto) }
                if (shot == DslrShot.SUCCESS && !sonyConnected) log("拍摄完成")
            } finally {
                if (singleCaptureJob === coroutineContext[Job]) {
                    captureRun = null
                    singleCaptureJob = null
                    singleCapturing = false
                    resumeFujiLive(resume)
                }
            }
        }
        singleCaptureJob?.start()
    }

    /** FReLIT D5100 拍摄：全幅 14 位 RAW14 曝光 → 取消支持 → 保存 JPEG + FITS。 */
    private suspend fun doFrelitCapture(dither: CaptureDither?): Boolean {
        closeFocus()
        val cam = frelit ?: return false
        captureCancelRequested = false
        previewLoadJob?.cancel()
        previewLoadJob = null
        if (liveRunning || liveJob != null) {
            log("FReLIT 拍摄前停止实时预览")
            stopLiveViewInternal()
            delay(150)
            if (captureCancelRequested) return false
        }
        val expSec = (shutterInput.trim().toDoubleOrNull() ?: 1.0)
            .coerceIn(FrelitD5100Camera.MIN_EXPOSURE_SEC, FrelitD5100Camera.MAX_EXPOSURE_SEC)
        val gain = (isoInput.trim().toIntOrNull() ?: FrelitD5100Camera.DEFAULT_GAIN)
            .coerceIn(FrelitD5100Camera.MIN_GAIN, FrelitD5100Camera.MAX_GAIN)
        val reqUs = FrelitD5100Camera.clampExposureUs(expSec)
        val outDir = File(appCtx.getExternalFilesDir(Environment.DIRECTORY_DCIM), "单反照片")
        val folder = selectedFolder().getOrElse { return false }
        currentCoroutineContext().ensureActive()
        if (!connected || frelit !== cam) return false
        dither?.checkReady()
        val cancel = AtomicBoolean(false)
        frelitShotCancel = cancel
        captureInFlight = true
        previewFault = null
        previewBitmap = null
        previewHint = "等待本次 RAW14 回传"
        val startMs = System.currentTimeMillis()
        val longShot = reqUs >= 2_000_000L
        log("FReLIT 开始曝光：${fmtSec(expSec)}（${"%.3f".format(Locale.US, reqUs / 1000.0)} ms）· 增益 $gain")
        val countdown = lifecycleScope.launch {
            while (isActive && captureInFlight) {
                val elapsed = System.currentTimeMillis() - startMs
                val left = (reqUs / 1000.0 - elapsed).coerceAtLeast(0.0)
                if (longShot) {
                    bulbExposing = left > 0.0
                    bulbProgressFraction = ((elapsed / (reqUs / 1000.0)).coerceIn(0.0, 1.0)).toFloat()
                    bulbProgressText = "FReLIT 已曝光 ${fmtSec(elapsed / 1000.0)} / ${fmtSec(reqUs / 1e6)}"
                    statusText = if (left > 0.0) {
                        "FReLIT 曝光中 · 剩 ${kotlin.math.ceil(left / 1000.0).toInt()}s"
                    } else {
                        "FReLIT 曝光完成，读取 14 位 RAW…"
                    }
                } else {
                    statusText = "FReLIT 曝光中…"
                }
                if (left <= 0.0) break
                delay(250)
            }
        }
        val scope = lifecycleScope
        return try {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    cam.capturePhoto(reqUs, gain, outDir, cancel, folder = folder) { bitmap ->
                        scope.launch(Dispatchers.Main) {
                            if (frelit !== cam || frelitShotCancel !== cancel || cancel.get()) return@launch
                            countdown.cancel()
                            bulbExposing = false
                            bulbProgressText = ""
                            statusText = "已收到 RAW14，正在保存…"
                            previewBitmap = bitmap
                            previewHint = statusText
                            log("D5100 内存回传完成 · ${FrelitD5100Camera.RAW_BYTES} 字节")
                        }
                    }
                }
            }
            if (frelit !== cam || frelitShotCancel !== cancel) return false
            val photo = result.getOrNull()
            if (!cancel.get() && !captureCancelRequested && currentCoroutineContext().isActive) {
                activeUsage?.shot(photo?.fitsFile != null)
            }
            if (photo == null) {
                val err = result.exceptionOrNull()
                if (err != null) {
                    val msg = err.message ?: err.javaClass.simpleName
                    previewFault = msg
                    log("FReLIT 拍摄异常：$msg")
                    toast("FReLIT 拍摄失败：$msg")
                } else if (cancel.get() || captureCancelRequested) {
                    previewHint = "本次曝光已取消"
                    log("FReLIT 曝光已提前取消（该帧丢弃，机身已回到空闲）")
                    toast("已取消 FReLIT 曝光")
                } else {
                    previewFault = "未收到本次 RAW14，请检查 USB 连接"
                    log("FReLIT 拍摄未取到有效帧")
                    toast("FReLIT 拍摄失败，请查看日志")
                }
                false
            } else {
                lastPhonePhoto = photo.jpegFile
                lastFits = photo.fitsFile
                val jpegKb = photo.jpegFile.size / 1024
                previewFault = null
                previewHint = "FReLIT 刚拍摄 · ${photo.jpegFile.name} · $jpegKb KB"
                if (previewBitmap == null) loadLatestPreview()
                statusText = "已保存：${photo.jpegFile.name}"
                val effMs = photo.effectiveUs / 1000.0
                log("FReLIT 成片：${photo.width}×${photo.height} RGGB14 · 曝光 ${"%.3f".format(Locale.US, effMs)} ms（量化后）· 增益 $gain · 曝光+传输 ${photo.captureMs} ms")
                log("已保存到手机：${photo.jpegFile.path}（$jpegKb KB）")
                val fits = photo.fitsFile
                if (fits != null) {
                    log("RAW14 FITS：${fits.path}（${fits.size / 1024 / 1024} MB）")
                } else {
                    previewFault = "JPEG 已保存，FITS 写入失败，请检查存储空间"
                    toast("FITS 写入失败，仅保存了 JPEG")
                    log("FITS 写入失败：${photo.fitsError ?: "未知原因"}")
                }
                fits != null
            }
        } catch (e: CancellationException) {
            cancel.set(true)
            throw e
        } finally {
            countdown.cancel()
            if (frelitShotCancel === cancel) frelitShotCancel = null
            captureInFlight = false
            captureCancelRequested = false
            bulbExposing = false
            bulbProgressText = ""
            bulbProgressFraction = 0f
            if (connected && !burstRunning && frelit === cam) statusText = "已连接 · RAW14"
        }
    }

    private fun checkTetherExposure(): Boolean {
        if (tetherSettingsBusy || (connected && photoStorage.current == null && !photoStorage.bodySetting)) {
            toast(if (tetherSettingsBusy) "请等待相机设置完成" else "机身未声明可用的拍摄存储方式，请刷新参数")
            return false
        }
        if (!tetherConnected) return true
        val exposure = tetherExposure
        if (!tetherSettingsBusy && exposure != null && exposure.inBulb == ptp.tetherInBulb && exposure.ready(shutterInput)) return true
        val message = when {
            exposure?.inBulb == true && !exposure.supportsBulb -> "未确认${ptp.tetherBrand} USB B 门支持，请切换至 M 档后刷新"
            exposure?.inBulb == true && exposure.seconds == null && exposure.supportsBulb ->
                "请先设置超过 ${fmtSec(shutterMaxSec)} 的 B 门曝光时间"
            fujiConnected && exposure?.inBulb == false && exposure.seconds == null ->
                "未读取到富士快门，请在机身切到 M/T 档后刷新"
            else -> "请先刷新并确认机身模式和快门设置"
        }
        log(message)
        toast(message)
        return false
    }

    private suspend fun doCapture(
        loadPreview: Boolean, dither: CaptureDither? = null, confirmClosed: Boolean = false,
    ): DslrShot {
        if (frelit != null) return DslrShot.from(doFrelitCapture(dither))
        if (!checkTetherExposure()) return DslrShot.FAILED
        closeFocus()
        val sonyShot = sonyConnected
        val storage = photoStorage
        val tetherShot = tetherConnected
        val fujiShot = fujiConnected
        val owner = polarSession
        val tetherSec = tetherExposure?.seconds
        captureCancelRequested = false
        previewLoadJob?.cancel()
        previewLoadJob = null
        if (liveRunning || liveJob != null) {
            log("拍摄前暂停实时预览，避免机身忙")
            stopLiveViewInternal()
            delay(300)
            // 用户可能在取景切换到拍摄的准备期点了停止。
            if (captureCancelRequested) return DslrShot.FAILED
        }
        val phone = storage.phone
        // 切换存储位置后不应把上次保存在手机上的照片当成本次机身照片。
        previewBitmap = null
        previewFault = null
        lastPhonePhoto = null
        lastFits = null
        lastPhotoBytes = null
        pendingPhoneJpeg = null
        val target = storage.target
        // 仅 EOS 允许未知快门，使用机身 M 档，1 秒是等待提示的占位值。
        val expSec = if (tetherShot) tetherSec ?: 1.0
            else shutterInput.trim().toDoubleOrNull()?.coerceIn(0.0, PtpCameraLink.MAX_BULB_EXPOSURE_SEC) ?: 1.0
        val willUseBulb = PtpCameraLink.needsBulbMode(expSec, shutterMaxSec)
        // 拿不到本次照片的基线就不触发，尤其不能从卡上找一张旧照片当作双存成功。
        val folder = if (phone && !sonyShot) selectedFolder().getOrElse { return DslrShot.FAILED } else null
        val baseline = if (phone && !sonyShot) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (folder != null) folder.checkWritable()
                    else check(PtpPhotoFiles.ready(phonePhotoFolder())) { "手机照片目录不可写或剩余空间不足 32 MiB，未触发快门" }
                    ptp.captureBaseline(target)
                }
            }
            result.getOrElse {
                val message = it.message ?: ptp.lastError().ifBlank { "未能建立照片回传基线，本次未触发快门" }
                log(message)
                toast(message)
                return DslrShot.FAILED
            }
        } else null
        // 联机驱动已核对本次新照片，索尼按机身读回的快门时间等待并确认释放。普通 PTP 存卡只有触发应答，
        // 仅在即将抖动时读取对象基线，避免给不抖动的连拍增加遍历整卡的开销。
        val verifyCard = confirmClosed && !phone && !sonyShot && !tetherShot
        val previousHandles = if (verifyCard && !ptp.isNikonCamera) {
            withContext(Dispatchers.IO) { ptp.captureHandles()?.toHashSet() }
                ?: return DslrShot.SHUTTER_UNCONFIRMED
        } else null
        currentCoroutineContext().ensureActive()
        if (captureCancelRequested || !connected || !ptp.isConnected || polarSession !== owner) return DslrShot.FAILED
        dither?.checkReady()
        var shotStarted = System.currentTimeMillis()
        captureInFlight = true
        val curJob = kotlin.coroutines.coroutineContext[Job]
        val cancelledRef = { captureCancelRequested || curJob?.isActive != true }
        var usage = activeUsage
        var countdown: Job? = null
        val r = try {
            if (willUseBulb) {
                bulbExposing = true
                val totalClock = PtpCameraLink.formatDurationClock(expSec)
                bulbProgressText = "00:00 / $totalClock · 准备 B 门…"
                statusText = "B门启动（目标 ${fmtSec(expSec)}）…"
                log("准备 B 门曝光，目标 ${fmtSec(expSec)}（再点红色按钮可随时提前结束）")
            } else {
                statusText = "拍摄中…"
                if (expSec >= 2.0 && expSec.isFinite()) {
                    // 普通快门没有曝光进度回调，按设置值估计并在写入阶段停止计时。
                    countdown = lifecycleScope.launch {
                        val start = android.os.SystemClock.elapsedRealtime()
                        while (isActive && !cancelledRef()) {
                            val left = expSec - (android.os.SystemClock.elapsedRealtime() - start) / 1000.0
                            if (left <= 0.0) {
                                statusText = "等待相机完成拍摄…"
                                break
                            }
                            statusText = "曝光剩余约 ${kotlin.math.ceil(left).toInt()} 秒"
                            delay(500)
                        }
                    }
                }
            }
            shotStarted = System.currentTimeMillis()
            withContext(NonCancellable + Dispatchers.IO) {
                // NonCancellable 仅用于已触发快门的收尾，不能让排队期间取消的连拍重新开门。
                curJob?.ensureActive()
                var firstBulbProgress = true
                ptp.captureTo(
                    target = target,
                    exposureSec = expSec,
                    onBulbProgress = { elapsed, total ->
                        val started = firstBulbProgress
                        firstBulbProgress = false
                        val elStr = PtpCameraLink.formatDurationClock(elapsed)
                        val totStr = PtpCameraLink.formatDurationClock(total)
                        lifecycleScope.launch(Dispatchers.Main) {
                            if (captureInFlight) {
                                if (started) log("开始 B 门计时，目标 ${fmtSec(total)}")
                                bulbExposing = true
                                bulbProgressFraction = if (total > 0.0) (elapsed / total).toFloat().coerceIn(0f, 1f) else 0f
                                bulbProgressText = "已用 $elStr / $totStr"
                                statusText = "B门 $elStr / $totStr"
                            }
                        }
                    },
                    onBulbClosing = {
                        lifecycleScope.launch(Dispatchers.Main) {
                            if (captureInFlight) {
                                bulbProgressText = if (phone) "正在关闭快门并回传…" else "正在关闭快门并写卡…"
                                statusText = if (phone) "B 门收尾/回传…" else "B 门收尾/写卡…"
                            }
                        }
                    },
                    isCancelled = cancelledRef,
                )
            }
        } finally {
            countdown?.cancel()
            captureInFlight = false
            if (captureCancelRequested) usage = null
            captureCancelRequested = false
            bulbExposing = false
            bulbProgressText = ""
            bulbProgressFraction = 0f
            if (connected && !burstRunning) statusText = "已连接"
        }
        if (!connected || owner !== polarSession) return DslrShot.FAILED
        // 按本张最终结果计数，手机回传必须已落盘。取消及旧会话的迟到结果均忽略。
        fun finish(shot: DslrShot): DslrShot {
            if (usage === activeUsage && !cancelledRef() && r.code != PtpCameraLink.RC_TRANSACTION_CANCELLED) {
                when (shot) {
                    DslrShot.SUCCESS -> usage?.shot(true)
                    DslrShot.FAILED -> usage?.shot(false)
                    DslrShot.SHUTTER_UNCONFIRMED, DslrShot.PHONE_UNCONFIRMED -> Unit
                }
            }
            return shot
        }
        if (sonyShot) {
            val updated = withContext(Dispatchers.IO) { readStorage() }
            if (owner !== polarSession || !connected) return DslrShot.FAILED
            photoStorage = updated
            val message = ptp.sonyTransferMessage ?: when (r.code) {
                PtpCameraLink.RC_OK -> "索尼快门指令已完成，请在机身确认存卡"
                PtpCameraLink.RC_TRANSACTION_CANCELLED -> "已停止索尼拍摄任务"
                PtpCameraLink.RC_ACCESS_DENIED -> "相机拒绝操作，请检查照片 M 档、手动对焦与快门设置"
                PtpCameraLink.RC_INVALID_PARAMETER -> "快门设置与机身不一致，请刷新或重新设置后拍摄"
                PtpCameraLink.RC_DEVICE_PROP_NOT_SUPPORTED -> "未读到索尼拍摄参数，请稍后刷新并检查机身模式"
                else -> "索尼快门操作未确认（0x%04X），请检查机身状态".format(r.code)
            }
            log(message)
            if (!r.ok || (phoneTarget && !burstRunning)) toast(message)
            return finish(DslrShot.from(r.ok))
        }
        if (tetherShot && !r.ok) {
            val message = ptp.lastError().ifBlank {
                if (r.code == PtpCameraLink.RC_TRANSACTION_CANCELLED) "已请求停止，请确认机身快门和照片保存情况"
                else if (fujiShot) "富士拍摄未确认，请检查 USB 联机拍摄、单拍、手动对焦和 JPEG 画质"
                else "佳能拍摄未确认，请检查存储卡、手动对焦和机身 M/B 档"
            }
            log("拍摄返回 0x%04X · ".format(r.code) + message)
            previewFault = message
            toast(message)
            return finish(DslrShot.FAILED)
        }
        if (r.ok) {
            if (verifyCard && !confirmCardExposure(previousHandles)) return finish(DslrShot.SHUTTER_UNCONFIRMED)
            log(when {
                fujiShot && !phone -> "富士已确认存储卡新增照片"
                fujiShot && storage.current == PhotoDestination.BOTH -> "富士已请求机身存卡，正在保存手机 JPEG，请核对卡内照片"
                fujiShot -> "富士已回传本次 JPEG，正在保存到手机"
                tetherShot -> "佳能 EOS 已确认机身存卡新照片"
                else -> "快门完成 · ${storage.label(false)}"
            })
            val shot = if (phone) downloadToPhone(baseline, shotStarted, expSec, storage, folder) else DslrShot.SUCCESS
            if (loadPreview && shot == DslrShot.SUCCESS && !(fujiShot && !phone)) loadLatestPreview()
            return finish(shot)
        } else if (r.code == PtpCameraLink.RC_TRANSACTION_CANCELLED) {
            log("已提前关闭 B 门，请核对照片保存情况")
            toast("已提前结束曝光，快门已关闭")
            val received = !phone || downloadToPhone(baseline, shotStarted, expSec, storage, folder) == DslrShot.SUCCESS
            if (loadPreview && received) loadLatestPreview()
            return DslrShot.FAILED
        } else {
            when (r.code) {
                PtpCameraLink.RC_ACCESS_DENIED -> toast("相机拒绝操作，请检查机身 M 档与存储位置")
                PtpCameraLink.RC_NIKON_SHUTTER_SPEED_BULB -> toast("相机快门处于 B 门状态冲突，请确认机身在 M 档后重试")
                PtpCameraLink.RC_OPERATION_NOT_SUPPORTED -> toast(
                    if (willUseBulb) "当前存储方式或机身不支持 USB B 门，请更换存储位置或使用常规快门"
                    else "机身不支持当前拍摄和存储组合，请更换存储位置"
                )
                PtpCameraLink.RC_GENERAL_ERROR -> toast("相机拒绝指令，请确认 PTP 模式并有存储卡")
                PtpCameraLink.RC_DEVICE_BUSY -> toast("相机正忙（对焦/写卡中），请稍后再试")
                PtpCameraLink.RC_LOCAL_IO -> toast("USB 通信异常，请检查 OTG 线缆连接")
                else -> toast("拍照失败 0x%04X".format(r.code))
            }
            log("拍照返回 0x%04X${if (ptp.lastError().isNotBlank()) "（${ptp.lastError()}）" else ""}".format(r.code))
            return finish(DslrShot.FAILED)
        }
    }

    /** 抖动会移动星场。未确认机身就绪或本次拍摄产生图像时，宁可停止也不移动。 */
    private suspend fun confirmCardExposure(before: Set<Int>?): Boolean {
        statusText = "抖动前确认机身拍摄完成…"
        return withContext(Dispatchers.IO) {
            if (before == null) return@withContext ptp.isNikonCamera && ptp.getDeviceReady().ok
            val deadline = System.nanoTime() + 10_000_000_000L
            while (ptp.isConnected && System.nanoTime() < deadline) {
                currentCoroutineContext().ensureActive()
                val found = DslrBurst.hasNewImage(before, ptp.captureHandles()) { handle ->
                    coroutineContext.ensureActive()
                    ptp.transaction(PtpCameraLink.OC_GET_OBJECT_INFO, intArrayOf(handle),
                        expectDataIn = true, timeoutMs = 1500).takeIf { it.ok }?.data
                }
                if (found) return@withContext true
                delay(400)
            }
            false
        }
    }

    private suspend fun downloadToPhone(
        baseline: PtpCameraLink.CaptureBaseline?,
        startedAt: Long,
        exposureSec: Double,
        storage: PhotoStorage,
        folder: PhotoFolder?,
    ): DslrShot {
        val jpeg = if (baseline != null) {
            val expMs = (exposureSec * 1000.0).toLong()
            val remaining = (startedAt + expMs - System.currentTimeMillis()).coerceIn(0L, expMs)
            withContext(Dispatchers.IO) {
                ptp.capturedJpegAfter(baseline, remaining + 10000) { ptp.isConnected }
            }
        } else null
        if (jpeg == null || baseline == null) {
            val message = when (storage.driver) {
                PhotoStorage.Driver.FUJI -> ptp.lastError().ifBlank { "富士未回传本次 JPEG，请检查 USB 联机模式和 JPEG 画质" }
                PhotoStorage.Driver.CANON -> ptp.lastError().ifBlank { "佳能已存卡，未收到本次 JPEG，请开启大尺寸 JPEG" }
                else -> if (d5100Ptp) "PTP 未收到新照片。可在「设备」选择 FReLIT RAW14 后重连"
                    else "未取回本次 JPEG，请核对相机画质和存储位置"
            }
            previewFault = message
            log(message)
            toast(message)
            ptp.lastTransferSummary().takeIf { it.isNotBlank() }?.let { log("取图诊断：$it") }
            return DslrShot.phone(currentFrame = false, saved = false)
        }
        // 已接收的这张可能是唯一副本。落盘完成前不要释放相机内存，也不自动删除卡上文件。
        val file = withContext(NonCancellable + Dispatchers.IO) {
            val saved = runCatching { savePhoneJpeg(folder, jpeg) }.getOrNull() ?: return@withContext null
            // 拔线或清理内存失败不应把已写入的文件报告为写入失败。
            runCatching {
                when (storage.driver) {
                    PhotoStorage.Driver.FUJI -> ptp.confirmFujiSaved(baseline, jpeg, saved)
                    PhotoStorage.Driver.NIKON -> if (storage.current == PhotoDestination.PHONE)
                        ptp.confirmNikonSaved(baseline, jpeg, saved)
                    else -> Unit
                }
                Unit
            }
            saved
        }
        if (file == null) {
            pendingPhoneJpeg = jpeg
            val message = "JPEG 保存失败。请先更换目录，在「照片」中重新保存，再拍下一张或断开相机"
            previewFault = message
            log(message)
            toast(message)
        } else {
            lastPhonePhoto = file
            log("已保存到手机：${file.path}")
        }
        return DslrShot.phone(currentFrame = true, saved = file != null)
    }

    private fun openFocus() {
        // FReLIT 没有镜头 AF，但仍能调节 OnStep 主镜调焦器和测量 RAW14。
        if (focusBusy) { toast("拍摄期间请勿调焦"); return }
        focusOpen = true
    }

    private fun closeFocus() {
        if (!focusOpen) return
        focusOpen = false
        focusZoom = 1
        (activity as? MainActivity)?.motorFocus?.cancel()
    }

    private fun runOp(name: String, successMsg: String, op: () -> PtpCameraLink.Response) {
        lifecycleScope.launch {
            if (!connected || !ptp.isConnected) return@launch
            statusText = "$name…"
            val r = withContext(Dispatchers.IO) { op() }
            if (connected && ptp.isConnected) statusText = "已连接"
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
        if (frelit != null || (!connected && d5100Frelit && pendingDevice?.let { FrelitD5100Camera.matches(it) } == true)) {
            diagDialogText = buildString {
                appendLine(deviceInfoText)
                appendLine(statusText)
                if (frelit != null) appendLine("曝光 ${shutterInput}s · 增益 $isoInput")
                logs.takeLast(20).forEach { appendLine(it) }
            }
            return
        }
        toast("正在探测相机协议…")
        lifecycleScope.launch {
            diagDialogText = withContext(Dispatchers.IO) { ptp.diagnosticText() }
        }
    }
}
