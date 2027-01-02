package com.beichen.guider.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Environment
import java.io.File
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import com.beichen.guider.diagnostics.BugReportLog
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.camera.Camera2Preview
import com.beichen.guider.camera.CameraModes
import com.beichen.guider.camera.ExtCam
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UsbScan
import com.beichen.guider.camera.UsbPermissionTarget
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcFragment
import com.beichen.guider.camera.UvcMainSession
import android.hardware.usb.UsbDevice
import com.beichen.guider.camera.astro.ActiveCameraProfile
import com.beichen.guider.camera.astro.AstroCameraController
import com.beichen.guider.camera.astro.AstroDeviceCandidate
import com.beichen.guider.camera.astro.AstroVendorRegistry
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.camera.astro.AstroRole
import com.beichen.guider.camera.astro.DepthMode
import com.beichen.guider.camera.astro.captureMain
import com.beichen.guider.camera.astro.AstroRoles
import com.beichen.guider.camera.astro.Qhy5Protocol
import com.beichen.guider.camera.astro.loadQhyFirmware
import com.beichen.guider.camera.astro.CameraDriverType
import com.beichen.guider.camera.astro.CameraSourceMode
import com.beichen.guider.R
import com.beichen.guider.databinding.ActivityMainBinding
import com.beichen.guider.demo.DemoHarness
import com.beichen.guider.ui.components.BeichenLandscapeTabBar
import com.beichen.guider.ui.components.BeichenMainHost
import com.beichen.guider.ui.components.BeichenPortraitDock
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.ui.components.BeichenTabPage
import com.beichen.guider.ui.components.GuideMenuAction
import com.beichen.guider.ui.components.EXTRA_OPEN_TOOLS
import com.beichen.guider.ui.components.EXTRA_TARGET_TAB
import com.beichen.guider.ui.theme.BeichenColors
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.applyOrientationPreference
import com.beichen.guider.ui.theme.configureAstroWindow
import com.beichen.guider.ui.theme.toAndroidInt
import com.beichen.guider.guide.AlgoParam
import com.beichen.guider.guide.AlgoSpecs
import com.beichen.guider.guide.AssistantReport
import com.beichen.guider.guide.AssistantSetup
import com.beichen.guider.guide.CalibAlert
import com.beichen.guider.guide.DarkFrameManager
import com.beichen.guider.guide.DefectMapLibrary
import com.beichen.guider.guide.captureDarkBatch
import com.beichen.guider.guide.GuideDiagnostics
import com.beichen.guider.guide.GuideEngine
import com.beichen.guider.guide.GuideExposureCamera
import com.beichen.guider.guide.GuideExposureOptions
import com.beichen.guider.guide.GuideSample
import com.beichen.guider.guide.GuideServer
import com.beichen.guider.guide.GuideState
import com.beichen.guider.observing.CaptureRun
import com.beichen.guider.observing.GuideHistory
import com.beichen.guider.observing.ObservationReading
import com.beichen.guider.observing.PhoneThermals
import com.beichen.guider.observing.WorkspaceMode
import com.beichen.guider.observing.remainingLabel
import com.beichen.guider.observing.observing
import com.beichen.guider.guide.parseAssistantReport
import com.beichen.guider.guide.addAssistantReport
import com.beichen.guider.guide.assistantHistory
import com.beichen.guider.guide.encodeAssistantHistory
import com.beichen.guider.guide.Star
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.SiteTimeSync
import com.beichen.guider.util.DeviceProfile
import com.beichen.guider.util.DeviceStore
import com.beichen.guider.util.Prefs
import com.beichen.guider.util.ScreenInfo
import com.beichen.guider.util.moveGearLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

/**
 * v2.1 主界面：照着 PHD2 的排布来。
 *
 *   ┌ 标题 / 链路 / 参数 ┐
 *   ├ 工具栏（可隐藏）  ┤  连接 · 校准 · 导星 · 停止
 *   ├ 相机画面（最大）  ┤  带靶心线、星点圈、锁定圈
 *   ├ 星点图 + 散点图    ┤  100×100 放大窗 / 误差散点
 *   └ 图形（误差曲线）  ┘  RMS / RA / DEC
 *
 * 显示项对应 PHD2 菜单勾选：显示工具栏 / 显示图形 / 显示散点图 / 显示星点图 / 靶心线 / 启用服务器模式。
 */
class MainActivity : AppCompatActivity(), BeichenMainHost {
    private val diagnosticsFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        overlayState.developer?.save(it)
    }

    private val polarAlignment = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == PolarAlignActivity.OPEN_DSLR) selectTab(BeichenTab.DSLR, animate = false)
    }

    // 首页只计算当地黑夜时段。和会向赤道仪写入时间、地点的同步授权分开处理。
    private var homeLocationAllowed by mutableStateOf(false)
    private var homeLocationPending = false
    private var usagePromptOrigin by mutableStateOf<String?>(null)
    private val homePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        homeLocationPending = false
        homeLocationAllowed = hasSiteLocationPermission()
        if (!designPreview) lifecycleScope.launch {
            lifecycle.withResumed { if (homeVisible) offerUsageThenTour() }
        }
    }
    private val designPreview get() = packageName == com.beichen.guider.update.APP_ID + ".preview"

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var engine: GuideEngine
    private val guideHistory = GuideHistory()
    private val observationFeed = ObservationFeed(::observationReading, ::currentRun)

    private fun currentRun(): CaptureRun? =
        mainAstro?.captureRun ?: (tabFragment(BeichenTab.DSLR) as? DslrControlFragment)?.captureRun

    private fun observationReading(): ObservationReading {
        val now = android.os.SystemClock.elapsedRealtime()
        guideHistory.transition(engine.state, now)
        val reading = guideHistory.read(
            now, prefs.exposureMs, prefs.demoMode || FrameHub.isStreamFresh(),
            engine.consecutiveLostFrames, engine.calibStatus, !prefs.guideOutput,
        )
        return ObservationReading(reading, currentRun()?.current, PhoneThermals.current, useAstroCam,
            mainUvc?.state?.value?.activityLabel)
    }

    private fun watchThermalStatus() {
        lifecycleScope.launch {
            var previous: Int? = null
            var limited = false
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                PhoneThermals.changes.collect { budget ->
                    if (previous != budget.status || limited != budget.limitEffects) {
                        previous = budget.status
                        limited = budget.limitEffects
                        setGotoBlink(Core.client.isReady() && mountGoto)
                        refreshTrackingDotBlink(mountTracking, Core.client.isReady() && lastStatus != null)
                        if (budget.severe) {
                            appendLog("手机${budget.label} · ${budget.advice}")
                            android.widget.Toast.makeText(this@MainActivity, budget.advice,
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }
    private lateinit var server: GuideServer

    private var lastStatus: OnStepCmd.Status? = null
    private var lastErr: DoubleArray? = null
    private val logLines = ArrayDeque<String>()

    /** 「工具 → 指令监视」的原始收发记录，只留最近 300 行 */
    private val ioLines = ArrayDeque<String>()
    private var cmdDialog: AlertDialog? = null
    private var cmdIoText: TextView? = null
    private var cmdStatText: TextView? = null

    /** 星点图 / 散点图点击放大的大窗口（同一 View 实例提升，关闭后归位，数据实时同步） */
    private var panelZoomDialog: android.app.Dialog? = null

    /** 参数页「导星速率」那一行的重绘回调（读回新值后立刻刷新徽标） */
    private var onRateUpdated: (() -> Unit)? = null

    /** 主控台 Compose 侧滑抽屉/弹窗状态 */
    private val overlayState = MainOverlayState()

    /** 当前可见工作区页（单窗口四页横向切换：0 导星 / 1 赤道仪 / 2 单反 / 3 星图） */
    private var activeTab by mutableStateOf(BeichenTab.GUIDER)
    // 空闲时主页下方停放导星页。观测中主动返回则保留原工作区和相机会话。
    private var homeModule by mutableStateOf(BeichenTab.GUIDER)
    private val navigationTab get() = if (homeVisible) homeModule else activeTab
    private var fromLauncher = false
    private var homeVisible by mutableStateOf(false)
    private var keepWorkspaceOnHome = false
    // 仅普通冷启动等待主页渐入。相机初始化和 USB 交接不等动画。
    private var afterHomeReveal by mutableStateOf<(() -> Unit)?>(null)
    private val launchLogo = LaunchLogo()
    private var homeSliding by mutableStateOf(false)
    private var homeSlideByGesture by mutableStateOf(false)
    private val homeSwipe by lazy {
        HomeSwipe(
            workspace = b.root,
            atHome = { homeVisible },
            canStart = ::canStartHomeSwipe,
            eligible = ::canNavigateBySwipe,
            start = {
                if (homeVisible) showWorkspace(homeModule, animate = false)
                else keepWorkspaceOnHome = !workspaceIdle()
                homeSlideByGesture = true
                homeSliding = true
            },
            switchModule = { dx, velocity ->
                val rtl = b.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val next = HomeSwipePolicy.neighbor(homeModule, dx, velocity, rtl)
                if (canShowWorkspace(next)) homeModule = next
            },
            release = { toHome -> homeVisible = toHome },
        )
    }
    internal var tourSession by mutableStateOf<TourSession?>(null)
        private set
    internal val tourActive get() = tourSession != null

    /** 宿主处于 onStart..onStop 之间时为 true，配合 activeTab 控制 :GU# 轮询互斥 */
    @Volatile private var activityStarted = false

    /** 画面来源：系统相机通道（外部相机 / 手机相机） */
    private var cam: Camera2Preview? = null

    /** 天文导星相机控制器（原厂 SDK 及 QHY USB 直连） */
    private var astroCam: AstroCameraController? = null
    @Volatile private var applyingGuideSettings = false

    /** true = 当前画面由天文导星相机驱动提供 */
    private var useAstroCam = false

    /** true = 用 UVC（AUSBC）那一路出画面，false = 用系统相机通道 */
    private var guideUvcId: Int? = null
    @Volatile private var useUvc = false
        set(value) {
            val leaving = field && !value
            field = value
            if (leaving) {
                uvcStream = null
                uvcResWindowPrompted = false
                stopAndClearGuide()
                engine.detachUvc()
                syncGuideBackground()
            }
            if (!value) guideUvcId = null
            uvcFragment()?.setCameraEnabled(value, guideUvcId)
        }

    private data class UvcStreamId(val deviceKey: String, val width: Int, val height: Int)
    @Volatile private var uvcStream: UvcStreamId? = null
    private val guideSession = UsbGuideSession()
    private val backgroundGuiding get() = guideSession.current?.source == UsbGuideSession.Source.UVC
    private val guideNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) appendLog("未允许导星通知，仍可导星，状态请在应用内查看")
    }

    /** 一键连接导星相机：正在等待授权+等待真实出帧的协程（避免与后台兜底重试打架） */
    private var oneTapWatchJob: kotlinx.coroutines.Job? = null

    /** 申请了 CAMERA 权限后要立刻打开系统外部相机（OTG UVC）——走 Camera2 通道，免 USB 授权框 */
    private var pendingExternalCamOpen = false

    /** 丢星提示音（PHD2 的 Beep for lost star） */
    private var tone: android.media.ToneGenerator? = null
    private var lastLostFlag = false

    /** 开源致谢彩蛋 */
    private var tributeSplashDialog: TributeSplashDialog? = null

    private companion object {
        val tributeTrigger = TributeTrigger()
        const val REQ_CAMERA = 71
        const val REQ_SITE_LOCATION = 72
        const val STATE_ACTIVE_TAB = "beichen_active_tab"
        const val TAG_MOUNT = "tab_mount"
        const val TAG_DSLR = "tab_dslr"
        const val TAG_SKY = "tab_sky"
    }

    private var dpadPortraitOpen = false
    private var compactPadUntil = 0
    private val dpadAutoHideRunnable = Runnable {
        if (isPortraitMode()) {
            dpadPortraitOpen = false
            syncDpadVisibility()
        }
    }

    private fun isPortraitMode(): Boolean {
        val dm = resources.displayMetrics
        return dm.heightPixels >= dm.widthPixels
    }

    private fun syncDpadVisibility() {
        val portrait = isPortraitMode()
        if (!portrait) {
            val compact = b.rightCol.translationX < compactPadUntil
            b.padBox.visibility = if (compact) View.GONE else View.VISIBLE
            b.btnDpadToggle.visibility = if (compact) View.VISIBLE else View.GONE
            b.padBox.removeCallbacks(dpadAutoHideRunnable)
        } else {
            b.padBox.visibility = if (dpadPortraitOpen) View.VISIBLE else View.GONE
            b.btnDpadToggle.visibility = if (dpadPortraitOpen) View.GONE else View.VISIBLE
            b.btnDpadToggle.text = "✥ ${prefs.moveGearText()}"
            b.padBox.removeCallbacks(dpadAutoHideRunnable)
            if (dpadPortraitOpen) {
                b.padBox.postDelayed(dpadAutoHideRunnable, 6000L)
            }
        }
    }

    private var safeInsetTop = 0
    private var safeInsetBottom = 0
    private var safeInsetLeft = 0
    private var safeInsetRight = 0
    private var backGestureRight = 0
    private var guiderHudLevel: GuiderHudLevel = GuiderHudLevel.FULL

    private val hudGesture by lazy {
        GuiderHudGesture(b, onOffset = ::slideGuiderHud) { level ->
            guiderHudLevel = level
            if (isPortraitMode()) applyOrientationLayout() else refreshHudHandleText()
        }
    }

    private fun slideGuiderHud(x: Float) {
        b.rightCol.translationX = x
        b.hudContent.slideTo(x)
        b.padBox.translationX = x
        b.btnDpadToggle.translationX = x
        if (compactPadUntil > 0 && (x < compactPadUntil) != (b.btnDpadToggle.visibility == View.VISIBLE)) {
            syncDpadVisibility()
        }
        chipResetView?.translationX = x
        b.tvCameraHint.translationX = x * 0.5f
    }

    private fun refreshHudHandleText() {
        val rmsShort = b.tvRms.text?.toString()?.ifBlank { "RMS —" } ?: "RMS —"
        b.tvHudHintP.text = when (guiderHudLevel) {
            GuiderHudLevel.COLLAPSED -> "▴ $rmsShort"
            GuiderHudLevel.HALF -> "仅 RMS · ⇅"
            GuiderHudLevel.FULL -> "▾ 收起"
        }
        val arrow = when (guiderHudLevel) {
            GuiderHudLevel.COLLAPSED -> "‹"
            GuiderHudLevel.HALF -> "↔"
            GuiderHudLevel.FULL -> "›"
        }
        if (b.tvHudHintL.text == arrow && b.hudHandleLand.contentDescription != null) return
        b.tvHudHintL.text = arrow
        b.hudHandleLand.contentDescription = when (guiderHudLevel) {
            GuiderHudLevel.COLLAPSED -> "展开导星曲线"
            GuiderHudLevel.HALF -> "展开完整导星面板"
            GuiderHudLevel.FULL -> "收起导星面板"
        }
    }

    /**
     * 横竖屏自适应窗口与安全边距（兼容小屏 16:9、主流 20:9/21:9、三键导航栏、挖孔屏及平板）。
     * 根容器保持 0 padding，保证导星相机画面与星图真正铺满屏幕四周；顶栏、底栏与赤道仪/单反页按真实安全区排布。
     */
    private fun applyLandscapeFullscreen() {
        configureAstroWindow(
            keepScreenOn = true,
            nightRed = com.beichen.guider.ui.theme.BeichenThemeState.nightRed,
        )
        applyOrientationPreference(prefs.orientationMode, forceLock = false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val cut = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val sys = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, 0, 0, 0)
            safeInsetTop = maxOf(sys.top, cut.top)
            safeInsetBottom = maxOf(sys.bottom, cut.bottom)
            safeInsetLeft = maxOf(sys.left, cut.left)
            safeInsetRight = maxOf(sys.right, cut.right)
            backGestureRight = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemGestures()).right
            b.pageStage.post { applyOrientationLayout() }
            insets
        }
    }

    /**
     * 原地横竖屏 + 多分辨率响应式重排（绝不移除或重挂 previewBox / UvcFragment，保证导星与相机零中断）。
     * 导星页相机画面铺满屏幕四周，遥测曲线与控制区以半透明曜石浮层贴边悬浮。
     */
    private fun applyOrientationLayout() {
        val dm = resources.displayMetrics
        val portrait = isPortraitMode()
        val dpW = dm.widthPixels / dm.density
        val dpH = dm.heightPixels / dm.density

        val skyFull = activeTab == BeichenTab.SKYCHART
        b.topBar.visibility = if (skyFull) View.GONE else View.VISIBLE
        // 横屏不足时先让出版本和品牌位置，保留连接、追踪、四个标签和 STOP。
        val fontScale = resources.configuration.fontScale
        b.navGroupLand.visibility = if (portrait) View.GONE else View.VISIBLE
        b.portraitDock.visibility = if (!skyFull && portrait) View.VISIBLE else View.GONE

        val minH = when {
            !portrait && dpW < 560f -> dp(8)
            dpW < 350f -> dp(12)
            else -> dp(16)
        }
        // 左右安全边距必须各取各的值：挖孔/系统栏常常只在一侧，旧代码用
        // maxOf(左,右) 再把同一个值对称套到两侧，挖孔侧留白的同时另一侧被同等挤占，
        // 这正是「左侧空一块 + 右侧 STOP/HUD 被裁掉」的根因。
        val safeL = if (portrait) minH else maxOf(safeInsetLeft, minH)
        val safeR = if (portrait) minH else maxOf(safeInsetRight, minH, backGestureRight + dp(6))
        val topSafe = if (portrait) safeInsetTop + dp(6) else maxOf(dp(8), safeInsetTop)
        val botSafe = if (portrait) safeInsetBottom + dp(10) else maxOf(dp(10), safeInsetBottom)

        val isShortPortrait = portrait && dpH < 700f
        val isCompactLand = !portrait && (dpW < 680f || dpH < 340f)
        val topBarH = dp(38)
        val dockH = if (isShortPortrait) dp(52) else dp(56)

        // 悬浮顶栏安全边距：顶栏在屏幕顶部，挖孔位于横屏左右侧边，二者不重叠。
        // 若按左右挖孔 inset 让顶栏整体内缩，左侧会空一大截、右侧 STOP 被挤出屏幕，
        // 所以顶栏左右一律用固定边距，只避让顶部安全区。
        (b.topBar.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
            topMargin = topSafe
            leftMargin = minH
            rightMargin = minH
            height = topBarH
            b.topBar.layoutParams = this
        }

        // 悬浮竖屏底栏安全边距（左右各自避让）
        (b.portraitDock.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
            height = dockH
            leftMargin = safeL
            rightMargin = safeR
            bottomMargin = botSafe
            b.portraitDock.layoutParams = this
        }

        // 赤道仪页内容只避让悬浮顶栏与底栏（上下），左右用固定边距：
        // 挖孔在横屏左右侧边，若用 safeL/safeR 会让整块内容右移、左侧空一大截。
        val contentTopPad = topSafe + topBarH + dp(8)
        val contentBotPad = if (portrait) botSafe + dockH + dp(8) else botSafe
        b.pageMountHost.setPadding(minH, contentTopPad, minH, contentBotPad)
        b.observationBoard.setPadding(safeL, contentTopPad, safeR, contentBotPad + dp(6))
        b.pageDslrHost.setPadding(0, 0, 0, 0)
        b.pageSkyHost.setPadding(0, 0, 0, 0)
        b.mainBody.setPadding(0, 0, 0, 0)

        val barWidth = (dm.widthPixels - 2 * minH) / dm.density
        val bar = consoleBarLayout(barWidth.toInt(), fontScale)
        val tightBar = !portrait && bar.compact
        b.tvBrandName.visibility = if (tightBar) View.GONE else View.VISIBLE
        b.ivBrandIcon.visibility = b.tvBrandName.visibility
        b.tvLinkStatus.maxWidth = when {
            portrait && dpW < 345f -> dp(82)
            portrait -> dp(104)
            else -> dp(bar.linkWidth)
        }
        val pillPad = dp(if (tightBar) 4 else 9)
        b.tvLinkStatus.setPaddingRelative(pillPad, 0, pillPad, 0)
        b.btnTrackHold.setPaddingRelative(pillPad, 0, if (tightBar) pillPad else dp(7), 0)
        b.btnTrackHold.maxWidth = dp(if (tightBar) bar.trackWidth else 112)
        val stopPad = dp(if (portrait) 12 else 6)
        b.btnPadStop.text = if (tightBar) "STOP" else "■ STOP"
        b.btnPadStop.setPaddingRelative(stopPad, 0, stopPad, 0)
        b.btnPadStop.layoutParams = b.btnPadStop.layoutParams.apply {
            width = if (tightBar) dp(62) else 2 * stopPad + dp((9 + 35 * fontScale).toInt())
        }

        // 导星相机视窗：恒定铺满整个屏幕四周（绝不留边距）
        (b.previewBox.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
            width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            setMargins(0, 0, 0, 0)
            b.previewBox.layoutParams = this
        }

        // 导星悬浮遥测 HUD 尺寸计算
        val sq = when {
            isShortPortrait -> dp(62)
            portrait && dpH >= 840f -> dp(78)
            portrait -> dp(70)
            isCompactLand -> dp(60)
            !portrait && dpH >= 500f -> dp(80)
            else -> dp(68)
        }
        val guideBtnH = if (isShortPortrait || isCompactLand) dp(42) else dp(48)
        val graphHPortrait = when {
            isShortPortrait -> dp(96)
            dpH >= 840f -> dp(126)
            else -> dp(112)
        }
        val landHudFullW = (dm.widthPixels * 0.37f).toInt().coerceIn(dp(268), dp(356))
            .coerceAtMost((dm.widthPixels - safeL - safeR - dp(258)).coerceAtLeast(dp(222)))
        val landHudHalfW = (dm.widthPixels * 0.27f).toInt().coerceIn(dp(210), dp(260))
            .coerceAtMost(landHudFullW - dp(40))
        val stops = if (portrait) null else HudStops(landHudFullW, landHudHalfW)

        // 三态二级收放可见性（全收起 / 半展仅 RMS / 全展）
        // 横屏保留全展尺寸，移动时不触发整页重排。竖屏按实际可见内容计算高度。
        val showContent = !portrait || guiderHudLevel != GuiderHudLevel.COLLAPSED
        val showOnlyRms = portrait && guiderHudLevel == GuiderHudLevel.HALF
        b.hudContent.configure(stops, prefs.showGraph)
        b.hudHandlePortrait.visibility = if (portrait) View.VISIBLE else View.GONE
        b.hudHandleLand.visibility = if (!portrait) View.VISIBLE else View.GONE
        if (portrait) {
            b.hudContent.visibility = if (showContent) View.VISIBLE else View.GONE
            b.graphPanel.visibility = if (showOnlyRms || prefs.showGraph) View.VISIBLE else View.GONE
            b.algoStrip.visibility = if (showOnlyRms) View.GONE else View.VISIBLE
            b.bottomSection.visibility = if (showOnlyRms) View.GONE else View.VISIBLE
        }
        refreshHudHandleText()

        // 悬浮遥测控制区（竖屏浮于底部 Dock 上方；横屏浮于右侧）
        b.rightCol.orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        b.rightCol.gravity = if (portrait) android.view.Gravity.CENTER_HORIZONTAL else android.view.Gravity.CENTER_VERTICAL
        val rightLp = b.rightCol.layoutParams as android.widget.FrameLayout.LayoutParams
        val hudSideH = if (portrait) dp(12) else safeR
        val portraitHudBottom = botSafe + dockH + dp(8)
        // 把手向内扩展，保留最外侧的系统返回区。只放大触摸区域，胶囊仍保持细窄。
        val handleWidth = if (dpW < 600f) 56 else 76
        b.hudHandleLand.layoutParams = b.hudHandleLand.layoutParams.apply {
            width = dp(handleWidth)
            height = dp(156)
        }
        val activeLandTotalW = dp(handleWidth) + landHudFullW

        if (portrait) {
            rightLp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
            rightLp.width = if (showContent) android.view.ViewGroup.LayoutParams.MATCH_PARENT else android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            rightLp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            rightLp.setMargins(hudSideH, 0, hudSideH, portraitHudBottom)
        } else {
            rightLp.gravity = android.view.Gravity.END or android.view.Gravity.TOP
            rightLp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            rightLp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            rightLp.setMargins(0, contentTopPad, safeR, botSafe)
        }
        rightLp.marginEnd = hudSideH
        b.rightCol.layoutParams = rightLp

        (b.hudContent.layoutParams as LinearLayout.LayoutParams).apply {
            if (portrait) {
                width = LinearLayout.LayoutParams.MATCH_PARENT
                height = LinearLayout.LayoutParams.WRAP_CONTENT
            } else {
                width = landHudFullW
                height = LinearLayout.LayoutParams.MATCH_PARENT
            }
            b.hudContent.layoutParams = this
        }

        // 误差曲线面板高度（竖屏固定精简高度让上方夜空通透；横屏自适应占满余高）
        (b.graphPanel.layoutParams as LinearLayout.LayoutParams).apply {
            if (portrait) {
                height = graphHPortrait
                weight = 0f
            } else {
                height = 0
                weight = 1f
            }
            b.graphPanel.layoutParams = this
        }

        rmsBaseSize = when {
            isShortPortrait -> 17f
            portrait -> 20f
            fontScale >= 1.3f -> 14f
            isCompactLand -> 17f
            else -> 19f
        }
        // 校准进度那行文字很长（「西校准：第 1 步，施加 750ms 脉冲，等待星点移动」），用小字避免省略号
        applyRmsSize(lastGuideState == GuideState.CALIBRATING)
        val graphPad = dp(if (!portrait && dpH < 300) 3 else 8)
        b.graphPanel.setPaddingRelative(b.graphPanel.paddingStart, graphPad, b.graphPanel.paddingEnd, graphPad)

        b.bottomSection.orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val botLp = b.bottomSection.layoutParams as LinearLayout.LayoutParams
        botLp.height = if (portrait) LinearLayout.LayoutParams.WRAP_CONTENT else sq
        botLp.topMargin = dp(6)
        b.bottomSection.layoutParams = botLp

        val miniLp = b.telemetryMiniRow.layoutParams as LinearLayout.LayoutParams
        miniLp.width = if (portrait) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT
        miniLp.height = if (portrait) sq else LinearLayout.LayoutParams.MATCH_PARENT
        b.telemetryMiniRow.layoutParams = miniLp

        (b.starPanel.layoutParams as LinearLayout.LayoutParams).apply {
            width = sq; height = sq
            b.starPanel.layoutParams = this
        }
        (b.scatterPanel.layoutParams as LinearLayout.LayoutParams).apply {
            width = sq; height = sq
            b.scatterPanel.layoutParams = this
        }

        b.tvLogPortrait.visibility = if (portrait) View.VISIBLE else View.GONE
        b.tvLogPortrait.maxLines = if (isShortPortrait) 3 else 4
        b.tvLog.visibility = if (portrait) View.GONE else View.VISIBLE

        val thumbLp = b.thumbZone.layoutParams as LinearLayout.LayoutParams
        if (portrait) {
            thumbLp.width = LinearLayout.LayoutParams.MATCH_PARENT
            thumbLp.height = LinearLayout.LayoutParams.WRAP_CONTENT
            thumbLp.weight = 0f
            thumbLp.marginStart = 0
            thumbLp.topMargin = dp(6)
        } else {
            thumbLp.width = 0
            thumbLp.height = LinearLayout.LayoutParams.MATCH_PARENT
            thumbLp.weight = 1f
            thumbLp.marginStart = dp(8)
            thumbLp.topMargin = 0
        }
        b.thumbZone.layoutParams = thumbLp

        val barLp = b.toolbarRow.layoutParams as LinearLayout.LayoutParams
        barLp.height = if (portrait) guideBtnH else sq - dp(22)
        barLp.topMargin = if (portrait) 0 else dp(4)
        b.toolbarRow.layoutParams = barLp

        // 精确定位相机画面上的悬浮芯片（随二级收放高度/宽度实时跟手贴合，绝不留空档或重叠）
        val estPortraitHudH = when (guiderHudLevel) {
            GuiderHudLevel.COLLAPSED -> dp(32)
            GuiderHudLevel.HALF -> dp(32) + graphHPortrait
            GuiderHudLevel.FULL -> dp(32) +
                (if (b.graphPanel.visibility == View.VISIBLE) graphHPortrait else 0) +
                dp(38) + sq + guideBtnH + dp(24)
        }
        val portraitChipsBottom = portraitHudBottom + estPortraitHudH + dp(8)
        val chipSide = if (portrait) dp(12) else safeL
        val chipTop = contentTopPad
        val previewWidth = dm.widthPixels - chipSide -
            if (portrait) chipSide else activeLandTotalW + safeR + dp(10)
        // 方向键占用 110dp。窄屏把相机控制竖排，避免第三个按钮压到南向键。
        val sideControls = !portrait && previewWidth / dm.density < 350 + 115 * fontScale
        // 空间不够时先收为方向键入口，点击后让出曲线区，不让西向键盖住选星。
        compactPadUntil = if (portrait) 0 else (dp(194) - previewWidth).coerceAtLeast(0)
        val chipHeight = dp((16 + 14 * fontScale).toInt().coerceIn(30, 38))
        val resetWidth = dp(if (sideControls) 89 else 115)
        val resetVisible = chipResetView?.visibility == View.VISIBLE
        val badgeWidth = if (resetVisible) previewWidth - resetWidth - dp(4) else previewWidth
        b.tvStarLine.maxWidth = previewWidth.coerceAtMost(dp(300))
        b.overlay.setReadoutArea(chipSide, chipTop + chipHeight + dp(32), previewWidth)

        chipCamBadge?.let { v ->
            v.maxWidth = badgeWidth.coerceAtLeast(dp(60))
            (v.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = chipTop
                lp.height = chipHeight
                lp.leftMargin = chipSide
                v.layoutParams = lp
            }
        }
        (b.tvStarLine.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            lp.topMargin = chipTop + chipHeight + dp(4)
            lp.marginStart = chipSide
            b.tvStarLine.layoutParams = lp
        }
        chipResetView?.let { v ->
            (v.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = chipTop
                lp.width = resetWidth
                lp.height = chipHeight
                lp.rightMargin = if (portrait) chipSide else activeLandTotalW + safeR + dp(10)
                v.layoutParams = lp
            }
        }
        var cameraControlsHeight = 0
        chipBar?.let { v ->
            v.orientation = if (sideControls) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i) as TextView
                val p = child.layoutParams as LinearLayout.LayoutParams
                p.height = chipHeight
                p.topMargin = if (sideControls && i > 0) dp(3) else 0
                if (sideControls && child.visibility != View.GONE) cameraControlsHeight += p.height + p.topMargin
                val room = previewWidth - if (compactPadUntil > 0) dp(84) else dp(110 + 14)
                p.width = if (sideControls) room.coerceIn(dp(64), dp(116))
                    else LinearLayout.LayoutParams.WRAP_CONTENT
                child.layoutParams = p
            }
            (v.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
                lp.leftMargin = chipSide
                lp.bottomMargin = if (portrait) portraitChipsBottom else botSafe + dp(4)
                v.layoutParams = lp
            }
        }
        val dpadRight = if (portrait) chipSide else activeLandTotalW + safeR + dp(10)
        val dpadBottom = if (portrait) portraitChipsBottom else botSafe + dp(4)
        (b.btnDpadToggle.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            lp.marginEnd = dpadRight
            lp.bottomMargin = dpadBottom
            b.btnDpadToggle.layoutParams = lp
        }
        (b.padBox.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            lp.marginEnd = dpadRight
            lp.bottomMargin = dpadBottom
            b.padBox.layoutParams = lp
        }
        (b.tvCameraHint.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            if (portrait) {
                lp.gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                lp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                lp.height = dp(34)
                lp.leftMargin = 0
                val openSkyH = (dm.heightPixels - chipTop - portraitChipsBottom).coerceAtLeast(dp(120))
                lp.topMargin = chipTop + openSkyH / 2 - dp(17)
                lp.rightMargin = 0
                b.tvCameraHint.translationX = 0f
            } else {
                lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
                val hintW = minOf(previewWidth, dp((36 + 72 * fontScale).toInt()))
                lp.width = hintW
                lp.leftMargin = chipSide + (previewWidth - hintW) / 2
                val top = chipTop + chipHeight + dp(32)
                // 大字号时左侧纵排按钮可能比方向键高，提示应让出两边的操作区。
                val bottom = dm.heightPixels - dpadBottom - maxOf(dp(110), cameraControlsHeight) - dp(4)
                lp.height = dp(cameraHintHeight(((bottom - top) / dm.density).toInt()))
                lp.topMargin = ((dm.heightPixels - lp.height) / 2)
                    .coerceAtMost(bottom - lp.height).coerceAtLeast(top)
                b.tvCameraHint.translationX = 0f
            }
            b.tvCameraHint.layoutParams = lp
        }

        hudGesture.configure(stops)
        syncDpadVisibility()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        finishHomeSlide()
        configureAstroWindow(
            keepScreenOn = true,
            nightRed = com.beichen.guider.ui.theme.BeichenThemeState.nightRed,
            forceImmersive = launchLogo.immersive || activeTab == BeichenTab.SKYCHART,
        )
        applyOrientationLayout()
        syncBoard()
        b.root.requestApplyInsets()
    }

    private val themeListener: (BeichenColors) -> Unit = { palette ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed && ::b.isInitialized) {
                applyNativeTheme(palette)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 系统已接管启动窗口，工作区恢复常规主题，避免透出开屏图案。
        setTheme(R.style.Theme_OnStepGuider)
        super.onCreate(savedInstanceState)
        EquipmentUsage.init(this)
        BeichenThemeState.init(this)
        BeichenThemeState.addListener(themeListener)
        b = ActivityMainBinding.inflate(layoutInflater)
        b.btnGuide.setPaddingRelative(dp(4), 0, dp(4), 0)
        b.btnGuide.fitSingleLine(14)
        b.btnPadStop.fitSingleLine(11)
        b.btnTrackHold.setSingleLine(false)
        b.btnTrackHold.fitSingleLine(11)
        b.tvLinkStatus.setSingleLine(false)
        b.tvLinkStatus.fitSingleLine(11)
        b.tvLog.fitSingleLine(10)
        b.tvCameraHint.fitSingleLine(12)
        setContentView(b.root)
        b.previewBox.clipToOutline = true
        prefs = Prefs(this)
        overlayState.observing = prefs.observing
        // V1.5.15：UVC 默认分辨率 1920×1080（老版本存的「自动 0×0」一次性迁移过来）
        prefs.ensureUvcDefault1080()
        // 限位全局告警：初始化并启动后台 :GU 轮询（限位错误码 1/2/6 会拉起全屏锁定页）
        com.beichen.guider.ui.LimitAlarm.init(this)
        com.beichen.guider.ui.LimitAlarm.startPolling(Core.client, lifecycleScope)
        astroCam = AstroCameraController(applicationContext).apply {
            Core.astroCam = this
            onCaptureNotice = { msg ->
                runOnUiThread {
                    appendLog("天文相机：$msg")
                    updateCameraHint()
                }
            }
            onStateChanged = { opened, caps, msg ->
                runOnUiThread {
                    if (opened && caps?.vendor == AstroVendor.TOUPTEK && currentCaps !== caps) return@runOnUiThread
                    if (msg != null) appendLog("天文相机：$msg")
                    if (!opened && caps?.vendor == AstroVendor.TOUPTEK && msg != null) {
                        oneTapWatchJob?.cancel()
                        if (engine.state != GuideState.IDLE) engine.stop()
                        engine.clearStars()
                        b.overlay.clearLock()
                        b.starImage.update(null, null)
                        clearLivePreview()
                        toast(msg)
                    }
                    if (!opened && caps?.vendor == AstroVendor.QHY && msg != null) {
                        oneTapWatchJob?.cancel()
                        toast(msg)
                    }
                    if (opened && caps != null) {
                        useAstroCam = true
                        useUvc = false
                        cam?.closeSession()
                        b.cameraHost.visibility = View.GONE
                        b.uvcHost.visibility = View.GONE
                        b.tvCameraHint.visibility = View.GONE
                        // 若尚未手工保存过设备档案，自动采纳原厂 SDK 读取到的真实像元尺寸
                        if (caps.pixelSizeUm > 0.1 && DeviceStore.all(this@MainActivity).isEmpty()) {
                            prefs.pixelUm = caps.pixelSizeUm
                            updateGuideInfo()
                        } else if (abs(prefs.pixelUm - caps.pixelSizeUm) > 0.25) {
                            appendLog(
                                "提示：${caps.modelName} 像元为 %.2fµm（当前设置 %.2fµm），可在导星 → 导星设置 → 光学一键同步"
                                    .format(caps.pixelSizeUm, prefs.pixelUm)
                            )
                        }
                        installLivePreview()
                        syncActiveCameraProfile()
                    } else if (!opened && useAstroCam) {
                        useAstroCam = false
                        stopAndClearGuide()
                        syncActiveCameraProfile()
                    }
                    if (::engine.isInitialized) syncGuideBackground()
                    updateCameraHint()
                    updateButtons()
                }
            }
            onFrameSizeChanged = { w, h ->
                runOnUiThread {
                    lastActualW = w
                    lastActualH = h
                    overlayState.camActualSize = w to h
                    camResBtn?.text = camResBtnText()
                    syncActiveCameraProfile()
                }
            }
        }
        installComposeConsoleOverlays()
        // 导星时人根本不在手机边，屏幕自动熄了就等于断线看不到状态：直接钉住常亮
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyLandscapeFullscreen()
        applyOrientationLayout()
        // 出帧限频按上次设的「间隔」来：0.1–0.2s 时允许 5–10fps，别被固定 4fps 卡住
        FrameHub.configureGap(prefs.exposureMs)
        FrameHub.configureUvc(prefs.uvcDenoise)
        FrameHub.expectedFrameGapMs = prefs.exposureMs
        applyPressHighlight()
        setupAlgoStrip()

        engine = GuideEngine(
            client = Core.client,
            scope = lifecycleScope,
            prefs = prefs,
            onSample = { s -> runOnUiThread { showSample(s) } },
            onStars = { stars, target -> runOnUiThread { updateStars(stars, target) } },
            onMessage = { msg ->
                runOnUiThread {
                    appendLog(msg)
                    if (msg.startsWith("星场间距") && engine.state == GuideState.IDLE) updateGuideInfo()
                    // 点星/自动选星这类「一次性操作」的结果也弹个 toast，免得被日志刷过去看不见
                    if (msg.startsWith("已选中星点") || msg.startsWith("没点中星点") ||
                        msg.startsWith("还没检出星点") || msg.startsWith("自动选星")
                    ) {
                        toast(msg.substringBefore("（"))
                    }
                    // 校准中把 PHD2 那行状态直接顶到误差栏上（「西校准 第 6 步 · 15.1/25px」）
                    if (engine.state == GuideState.CALIBRATING) {
                        applyRmsSize(true)
                        b.tvRms.text = engine.calibStatus.ifEmpty { msg }
                        refreshHudHandleText()
                    }
                }
            },
            onState = { st -> runOnUiThread { updateGuideState(st) } },
            // 校准存盘后回写「当前设备」：设备表里那一份才不会跟运行状态脱节
            onCalibrationSaved = { DeviceStore.syncCurrent(this, prefs) },
            // 校准失败 / advisory / SanityCheck 提醒：照 PHD2 弹 AlertDialog
            onCalibrationAlert = { alert -> runOnUiThread { showCalibAlert(alert) } },
        )
        Core.engine = engine
        observationFeed.attach()
        watchThermalStatus()

        // 开机把上次存盘的校准读回来（PHD2 的「自动使用上一次校准数据」）；设备变过就自动作废
        if (engine.restoreCalibration()) {
            lifecycleScope.launch { appendLog("已载入上次的校准数据，设备/速率没变可直接导星") }
            refreshPadUi()
        }

        server = GuideServer(lifecycleScope, engine, object : GuideServer.Hooks {
            override fun isConnected(): Boolean = Core.client.isReady()
            override fun hasCamera(): Boolean = when {
                prefs.demoMode -> DemoHarness.running
                useAstroCam -> astroCam?.isRunning == true
                useUvc -> uvcFragment()?.opened() == true
                else -> cam?.isRunning == true
            }
            override fun darkCapturing(): Boolean = this@MainActivity.darkCapturing
            override fun pixelScale(): Double = engine.arcsecPerPixel()
            override fun lastErrors(): DoubleArray? = lastErr
            override fun exposureMs(): Int = prefs.exposureMs
            override fun profileName() = DeviceStore.currentName(this@MainActivity)
            override suspend fun setExposureMs(ms: Int): Boolean {
                if (useAstroCam) {
                    val camera = astroCam ?: return false
                    val caps = camera.currentCaps ?: return false
                    if (caps.clampExposureUs(ms * 1000L) != ms * 1000L) return false
                    val device = camera.currentDevice ?: return false
                    val applied = withContext(Dispatchers.IO) {
                        synchronized(camera) {
                            if (darkCapturing || applyingGuideSettings || device !== camera.currentDevice || caps !== camera.currentCaps ||
                                !camera.updateExposureMs(ms)) return@synchronized false
                            FrameHub.exposureChanged(camera, ms, prefs.exposureMs)
                            prefs.exposureMs = ms
                            prefs.guideAutoExposure = false
                            true
                        }
                    }
                    if (!applied || device !== camera.currentDevice || caps !== camera.currentCaps) return false
                    overlayState.autoExposure = false
                } else {
                    if (darkCapturing || ms !in 100..30_000) return false
                    prefs.exposureMs = ms
                    FrameHub.configureGap(ms)
                    FrameHub.expectedFrameGapMs = 0
                }
                overlayState.exposureSec = (ms / 1000.0).toString()
                refreshExpoChip()
                return true
            }

            override fun guideOutput() = prefs.guideOutput
            override fun setGuideOutput(enabled: Boolean) {
                prefs.guideOutput = enabled
                overlayState.guideOutput = enabled
                refreshExpoChip()
                if (overlayState.assistantOpen) refreshAssistant()
                appendLog(if (enabled) "远程已启用导星输出" else "远程已关闭导星输出，仅监测")
            }

            override fun captureChanged() = updateCameraHint()

            override val versionName: String
                get() = "地平线上 " + (packageManager.getPackageInfo(packageName, 0).versionName ?: "")
        })

        Core.client.onLog = { msg -> runOnUiThread { appendLog(msg) } }
        // 原始收发通道：每条命令的「发出去的原文 / 收到的回包 / 往返毫秒」都记下来，
        // 供「工具 → 指令监视」逐条核对（这是判断指令是否真被赤道仪接到的凭据）。
        Core.client.onIo = { line -> runOnUiThread { appendIo(line) } }
        Core.client.onConnectionChanged = { ok, msg ->
            runOnUiThread {
                if (ok) {
                    b.tvLinkStatus.text = Core.activeLinkName.ifEmpty { "已连接" }
                    b.tvLinkStatus.setTextColor(BeichenThemeState.currentPalette().accent.toAndroidInt())
                    appendLog("链路就绪：${Core.activeLinkName}")
                    lifecycleScope.launch {
                        readGuideRate()
                        // 只读状态、不做任何动作：连上之后赤道仪该不该转，由用户按「追踪」键决定
                        reportTracking()
                    }
                    // 最高优先级：一连上赤道仪就弹「太阳观测安全声明」（锁定窗，只能点两个按钮），
                    // 用户点「我已知晓，将严格遵守」关闭后，才进入时间坐标核对；每次连接只弹一次。
                    // 注意：连接就绪回调可能重复触发，警告窗还在显示时绝不能提前弹核对窗。
                    if (!solarWarnShownForConnection && !prefs.demoMode && !Core.client.demoMode) {
                        solarWarnShownForConnection = true
                        showSolarSafetyWarning { onMountConnectedSiteCheck() }
                    } else if (!solarWarningDialogShowing && !siteCheckDialogShowing) {
                        onMountConnectedSiteCheck()
                    }
                } else {
                    siteCheckShownForConnection = false
                    solarWarnShownForConnection = false
                    b.tvLinkStatus.text = "未连接"
                    b.tvLinkStatus.setTextColor(BeichenThemeState.currentPalette().textSecondary.toAndroidInt())
                    if (msg != null) appendLog("断开：$msg")
                }
                updateButtons()
            }
        }

        UvcFragment.onBeforeModeChange = { frame, attachment ->
            if (useUvc) engine.uvcSampling.beforeChange(frame, attachment)
        }
        UvcFragment.onSamplingModeReady = { attachment, source, w, h ->
            if (useUvc) {
                val old = engine.uvcSampling.current
                if (old != null && (old.source != source || old.width != w || old.height != h)) {
                    stopAndClearGuide()
                }
                engine.onUvcModeReady(attachment, source, w, h)
            }
        }
        // 仅真实停流才冻结控制。授权、探测和状态文案均不代表相机被拔出。
        UvcFragment.onStreamInterrupted = {
            if (useUvc) {
                GuideDiagnostics.emit("uvc_session") { "event=interrupted\tvisible=$activityStarted\tguide=${engine.state}" }
                when (engine.state) {
                    GuideState.GUIDING, GuideState.STAR_LOST -> engine.onUvcStreamInterrupted()
                    else -> stopAndClearGuide()
                }
            }
        }
        UvcFragment.onStreamReady = { key, w, h ->
            if (useUvc) {
                // 在第一张新帧发布前核对，不能把上一台相机的锁星坐标用于新星场。
                val next = UvcStreamId(key, w, h)
                val previous = uvcStream
                uvcStream = next
                if (previous != null && previous.deviceKey != next.deviceKey) stopAndClearGuide()
                GuideDiagnostics.emit("uvc_session") {
                    "event=ready\tsame=${previous == next}\twidth=$w\theight=$h\tvisible=$activityStarted"
                }
                runOnUiThread { syncGuideBackground() }
            }
        }
        UvcFragment.onCameraStateChanged = { opened, msg ->
            runOnUiThread {
                if (!useUvc || isDestroyed || isFinishing) return@runOnUiThread
                if (!opened) {
                    b.tvCameraHint.visibility = View.VISIBLE
                }
                if (msg != null) appendLog("相机：$msg")
                // UVC 真正出首帧（已连接并开始传输）后，主动弹一次「设置分辨率」窗口；
                // 只有接入 UVC 相机才走这里，系统相机/天文 SDK/演示模式都不会出现该窗口。
                if (opened && msg?.startsWith("UVC 首帧") == true && useUvc && !uvcResWindowPrompted) {
                    uvcResWindowPrompted = true
                    b.root.postDelayed({
                        if (activityStarted && activeTab == BeichenTab.GUIDER && engine.state == GuideState.IDLE &&
                            !isFinishing && !isDestroyed && useUvc && !prefs.demoMode &&
                            FrameHub.isCameraFresh() && uvcFragment() != null
                        ) {
                            showUvcResolutionWindow(auto = true)
                        }
                    }, 500L)
                }
                updateButtons()
            }
        }

        UvcFragment.onFrameSizeChanged = { w, h ->
            runOnUiThread { onActualFrameSize(w, h) }
        }

        bindButtons()
        applyDisplayPrefs()
        fitLayout()
        updateButtons()
        updateGuideInfo()

        // 恢复或读取目标工作区页，并安装单窗口分层返回键逻辑
        val initialTabIdx = savedInstanceState?.getInt(STATE_ACTIVE_TAB, -1)
            ?.takeIf { it >= 0 }
            ?: intent.getIntExtra(EXTRA_TARGET_TAB, -1)
        val initialTab = BeichenTab.byIndex(initialTabIdx) ?: BeichenTab.GUIDER
        homeModule = BeichenTab.byIndex(savedInstanceState?.getInt("home.module", initialTab.index) ?: initialTab.index)
            ?.takeUnless { it == BeichenTab.SKYCHART } ?: BeichenTab.GUIDER
        homeLocationPending = savedInstanceState?.getBoolean("home.locationPending") == true
        val offerTour = !designPreview && !intent.getBooleanExtra(EXTRA_OPEN_TOOLS, false) &&
            !intent.hasExtra(EXTRA_TARGET_TAB) && initialTab == BeichenTab.GUIDER &&
            (intent.action == null || intent.action == Intent.ACTION_MAIN)
        installBackNavigation()
        installBoard(savedInstanceState)
        initPageStage(initialTab)
        // 只接管从桌面正常进入、尚未接入设备的会话。USB 交接和指定工作区优先。
        fromLauncher = savedInstanceState?.getBoolean("home.launcher")
            ?: (intent.action == Intent.ACTION_MAIN && !intent.hasExtra(EXTRA_TARGET_TAB) &&
                !intent.hasExtra(EXTRA_OPEN_TOOLS))
        keepWorkspaceOnHome = savedInstanceState?.getBoolean("home.keepWorkspace") == true
        homeVisible = keepWorkspaceOnHome || (fromLauncher && initialTab == BeichenTab.GUIDER &&
            savedInstanceState?.getBoolean("home.visible") != false && workspaceIdle())
        if (intent.getBooleanExtra(EXTRA_OPEN_TOOLS, false)) {
            intent.removeExtra(EXTRA_OPEN_TOOLS)
            b.root.post { showTools() }
        }

        // OTG 授权结果
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                usbPermReceiver,
                android.content.IntentFilter(UsbScan.ACTION_USB_PERMISSION),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        b.tvCameraHint.setOnClickListener { showUsbScan() }
        b.overlay.onStarTap = { x, y -> engine.selectStarAt(x, y) }
        b.overlay.onTransformChanged = { applyViewTransform() }
        b.tvStarLine.setOnClickListener { showStarMonitor() }
        hudGesture.bind()
        applyNativeTheme(BeichenThemeState.currentPalette())
        fun offerStartupPrompts() {
            b.root.post {
                lifecycleScope.launch {
                    lifecycle.withResumed {
                        if (!requestFirstHomeLocation() && offerTour) offerUsageThenTour()
                    }
                }
            }
        }
        fun startWorkspace(revealHome: Boolean = false) {
            if (isFinishing || isDestroyed || isChangingConfigurations) return
            setupCamera()
            if (savedInstanceState?.containsKey("tour.directory") == true) {
                b.root.post { beginTour(savedInstanceState.getBoolean("tour.directory")) }
            } else if (revealHome && homeVisible) afterHomeReveal = ::offerStartupPrompts
            else if (homeVisible || offerTour) offerStartupPrompts()
        }
        val misses = tributeTrigger.nextMissCount(
            eligible = savedInstanceState == null && homeVisible && !roles.busy && !hasUsbDevices(),
            misses = prefs.tributeMisses,
        )
        if (misses == 0) {
            tributeSplashDialog = TributeSplashDialog.show(this) {
                tributeSplashDialog = null
                startWorkspace()
            }
            // 真正展示后才清零。窗口创建失败时保留保底，用户主动跳过也算看过。
            if (tributeSplashDialog != null) prefs.tributeMisses = 0
        } else {
            if (misses != null) prefs.tributeMisses = misses
            // null 是恢复现场或设备直达，0 是致谢彩蛋。两者都不叠加普通开屏。
            startWorkspace(revealHome = misses != null)
        }
        if (afterHomeReveal != null) {
            launchLogo.install(this) {
                if (!isFinishing && !isDestroyed) configureAstroWindow(forceImmersive = activeTab == BeichenTab.SKYCHART)
            }
            configureAstroWindow(forceImmersive = true)
        }
        appendLog("等待连接赤道仪")

        // 插上尼康等 PTP 单反时，系统选择「地平线上」后直接进单反控制页
        handlePtpAttached(intent)

        // 统一监听 USB 插拔。先由用户分配用途，授权后再让对应的 worker 打开设备。
        runCatching {
            val filter = android.content.IntentFilter().apply {
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                usbPlugReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        lifecycleScope.launch {
            var tick = 0
            while (isActive) {
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    if (activeTab == BeichenTab.GUIDER && !prefs.demoMode && Core.client.isReady()) refreshStatus()
                    updateCameraHint()
                    // 丢星提示音（只在「刚丢」那一下响一次，不刷屏）
                    if (engine.starLost != lastLostFlag) {
                        lastLostFlag = engine.starLost
                        if (engine.starLost && prefs.beepLostStar) beepLost()
                    }
                    // 没在导星时也照 PHD2 的习惯一直检星：星点表、HFD 曲线随时可看
                    if ((engine.state == GuideState.IDLE || engine.state == GuideState.ERROR) &&
                        FrameHub.isCameraFresh()
                    ) {
                        engine.detectOnce()
                    }
                    // UVC 兜底重试：只看「有没有真的出帧」，不看 AUSBC 那个会撒谎的 isCameraOpened()。
                    // 一键连接的 Watch 协程正在接管时跳过，避免两路同时 rebuild 打架。
                    tick++
                    if (tick % 2 == 0 && !prefs.demoMode && !workspaceIdle()) {
                        overlayState.developer?.sampleForReport()
                    }
                    if (tick % 10 == 0 && EquipmentUsage.status.value.enabled) {
                        EquipmentUsage.foreground()
                        if (EquipmentUsage.status.value.pending > 0 && !observationBusy()) EquipmentUsage.flushIfIdle()
                    }
                    if (tick % 5 == 0) discoverUsbCameras()
                    if (!prefs.demoMode && useUvc && !FrameHub.isCameraFresh() && tick % 5 == 0 &&
                        oneTapWatchJob?.isActive != true
                    ) {
                        val f = uvcFragment()
                        if (f != null && !f.opened()) f.retryPreview()
                    }
                }
                delay(2000)
            }
        }
    }

    private var usbPermissionJob: kotlinx.coroutines.Job? = null

    private fun requestUsbPermission(dev: android.hardware.usb.UsbDevice) {
        usbPermissionJob?.cancel()
        deniedDevice = null
        overlayState.developer?.usb("request", dev)
        if (UsbScan.hasPermission(this, dev)) {
            afterUsbGranted()
            return
        }
        val sent = UsbScan.requestPermission(this, dev)
        appendLog(if (sent) "已发出 USB 授权请求，等系统弹窗" else "授权请求发不出去（设备可能已拔出）")
        if (!sent) {
            showUsbPermissionHint()
            return
        }
        usbPermissionJob = lifecycleScope.launch {
            if (waitGranted(dev, 16)) return@launch
            if (!activityStarted || deniedDevice == dev.deviceId) return@launch
            // 第二招：Activity 式 PendingIntent，少数 ROM 只认这一种
            val sent2 = UsbScan.requestPermissionViaActivity(this@MainActivity, dev, MainActivity::class.java)
            appendLog(if (sent2) "换一种方式再请求一次授权" else "备用授权方式也发不出去")
            if (sent2 && waitGranted(dev, 20)) return@launch
            appendLog("两种方式都拿不到授权：系统把 USB 授权框拦掉了")
            showUsbPermissionHint()
        }
    }

    /** 等系统授权，最长 [tries] × 500ms；拿到就重开界面 */
    private suspend fun waitGranted(dev: android.hardware.usb.UsbDevice, tries: Int): Boolean {
        val expected = UsbPermissionTarget(dev)
        var waited = 0
        while (waited < tries) {
            if (deniedDevice == dev.deviceId) return true
            val current = UsbScan.currentDevice(this, expected) ?: return true
            if (UsbScan.hasPermission(this, current)) {
                afterUsbGranted()
                return true
            }
            delay(500)
            waited++
        }
        return false
    }

    private fun afterUsbGranted() {
        if (overlayState.cameraSourceOpen) refreshCameraScan()
    }

    // ------------------------------------------------------------------ 一键连接导星相机

    /**
     * 优先走「系统 Camera2 外部相机」通道打开 OTG / UVC 相机。
     *
     * 决定性依据：能直接出画面的第三方 OTG 相机 App 走的就是这条路
     * （CameraCharacteristics.LENS_FACING == EXTERNAL），只要一次 CAMERA 运行时权限，
     * 不需要 UsbManager 那个总被 ROM 拦掉的 USB 授权框。地平线上此前死磕
     * 「USB 授权 → AUSBC」一条路，授权拿不到就卡在「未授权」，于是出现
     * 「别的 App 有画面、地平线上没有」——这是选错通道，不是 ROM 拦授权。
     *
     * @return true 表示已接管（外部相机已开，或已发起 CAMERA 权限申请等回调）；
     *         false 表示系统没把相机注册为外部相机，调用方应降级到 USB 授权 + AUSBC。
     */
    private fun openExternalCameraIfAvailable(): Boolean {
        val externals = ExtCam.external(this)
        if (externals.isEmpty()) {
            appendLog("系统未把相机注册为外部相机（Camera2 无 EXTERNAL 设备），退回 USB 通道")
            return false
        }
        val ext = externals.first()
        if (hasCameraPermission()) {
            appendLog("系统已把 OTG 相机注册为外部相机（${ext.id} ${ext.maxText}），走 Camera2 通道，免 USB 授权")
            overlayState.cameraConnectProgress = "正在打开系统相机…"
            openCam(ext.id)
            watchCameraUntilFrame("外部相机")
        } else {
            appendLog("发现外部相机，申请 CAMERA 权限（这条路不需要 USB 授权框）")
            pendingExternalCamOpen = true
            overlayState.cameraConnectProgress = "正在申请相机权限…"
            requestCameraPermission()
        }
        return true
    }

    /**
     * 一键连接：扫描 → 选设备 → 申请权限 → 打开 → 死盯真实出帧，直到出画面或超时。
     *
     * 普通用户只需点这一个按钮，不再需要在「识别策略 / 授权 / UVC打开 / 手动识别」之间来回试。
     * 优先级：已插着的天文 SDK 相机 → UVC 免驱相机 → 系统外部相机。
     */
    private fun oneTapConnectCamera() {
        if (prefs.demoMode) {
            prefs.demoMode = false
            applyDemoMode(autoOpen = false)
            appendLog("一键连接：演示模式已自动关闭")
        }
        overlayState.cameraConnectProgress = "正在扫描 USB 相机…"
        appendLog("一键连接导星相机：开始扫描")
        toast("正在扫描相机，请稍候…")

        val devices = UsbScan.scan(this)
        // 1) 天文 SDK 相机（ZWO / 玩家一号 / 图谱）——按原厂 SDK 走，能力最强
        val astro = devices.firstOrNull { it.astroVendor != null && it.device.deviceId != mainAstro?.target?.device?.deviceId }
        if (astro != null) {
            val vendor = checkNotNull(astro.astroVendor)
            chooseAstro(AstroDeviceCandidate(astro.device, vendor, astro.vid, astro.pid, astro.product ?: vendor.displayName))
            return
        }

        // 2) 以 USB 地址选择用途，不能直接抢占已分配给主相机的相机。
        val uvc = devices.firstOrNull { it.uvcCamera && it.device.deviceId != mainUvc?.deviceId }
        if (uvc != null) {
            if (prefs.cameraSourceMode == CameraSourceMode.CAMERA2.id && openExternalCameraIfAvailable()) return
            chooseUvc(uvc.device)
            return
        }
        if (mainUvc != null) {
            overlayState.cameraConnectProgress = ""
            toast("当前 UVC 设备已用于拍摄，可在主相机页切换用途")
            return
        }

        // 只接了单反或微单时不要悄悄打开手机摄像头，也不要把它作为导星相机。
        if (devices.any { it.ptpName != null } && !overlayState.externalCamAvailable) {
            overlayState.cameraConnectProgress = ""
            showUsbScan()
            toast("已识别单反或微单，请点「连接主相机」")
            return
        }
        // 3) 没有 USB 相机：退回系统相机通道（外部 Camera2 / 手机摄像头）
        if (hasCameraPermission()) {
            val ext = ExtCam.list(this).firstOrNull { it.external }
                ?: ExtCam.list(this).firstOrNull()
            if (ext != null) {
                overlayState.cameraConnectProgress = "正在打开系统相机…"
                openCam(ext.id)
                watchCameraUntilFrame("系统相机")
                return
            }
        }
        overlayState.cameraConnectProgress = ""
        appendLog("一键连接：未发现任何可用相机")
        toast("未发现相机：请插上 UVC 导星相机后再点一次，或到「高级」里手动识别")
    }

    /** 授权未完成时只重新枚举，切换与超时恢复都由 UVC 引擎管理。 */
    private fun startUvcWaitForFrame() {
        uvcFragment()?.retryPreview(userInitiated = true)
        watchCameraUntilFrame("UVC 相机", uvc = true)
    }

    private fun watchCameraUntilFrame(label: String, uvc: Boolean = false) {
        oneTapWatchJob?.cancel()
        overlayState.cameraConnectProgress = "正在等待 $label 出画面…"
        syncActiveCameraProfile()
        oneTapWatchJob = lifecycleScope.launch {
            val waitMs = maxOf(25_000L, prefs.exposureMs + 10_000L)
            val deadline = System.currentTimeMillis() + waitMs
            var attempt = 0
            try {
                while (isActive && !FrameHub.isCameraFresh()) {
                    if (System.currentTimeMillis() >= deadline) break
                    // UVC 连接检查：天文 SDK / Camera2 有自己的重试
                    if (uvc && attempt > 0 && attempt % 4 == 0) {
                        appendLog("一键连接：等待出帧中，第 ${attempt / 4} 次检查 UVC 连接")
                        withContext(Dispatchers.Main) {
                            val f = uvcFragment()
                            if (f != null) {
                                // 只在相机还没开起来时温和地重新枚举/请求授权；已经开着的相机绝不强制关掉重开，
                                // 否则等首帧期间每 4 秒 close/open 一次会把正常启动的相机也折腾崩。
                                if (!f.opened()) f.retryPreview()
                            } else {
                                rebuildUvcFragment()
                            }
                        }
                    }
                    attempt++
                    delay(1000)
                }
                val ok = FrameHub.isCameraFresh()
                withContext(Dispatchers.Main) {
                    overlayState.cameraConnectProgress = ""
                    if (ok) {
                        appendLog("一键连接成功：$label 已出画面")
                        toast("$label 已就绪，可以开始导星")
                        syncActiveCameraProfile()
                    } else {
                        appendLog("一键连接超时：$label 已授权但 ${waitMs / 1000} 秒没出画面")
                        toast("$label 没出画面：请到「高级 → 复制诊断」看日志，或换一根 OTG 线 / 带供电 HUB")
                    }
                }
            } finally {
                overlayState.cameraConnectProgress = ""
            }
        }
    }

    // ------------------------------------------------------------------ 单窗口四页横向舞台

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 重建时先恢复用户原来的页面，导览画面由进度重新打开。
        val restoreHome = tourSession?.returnHome ?: homeVisible
        outState.putInt(STATE_ACTIVE_TAB, if (restoreHome && !keepWorkspaceOnHome) BeichenTab.GUIDER.index else tourSession?.returnTab ?: activeTab.index)
        outState.putBoolean("home.keepWorkspace", restoreHome && keepWorkspaceOnHome)
        outState.putBoolean("home.launcher", fromLauncher)
        outState.putBoolean("home.visible", restoreHome)
        outState.putInt("home.module", homeModule.index)
        outState.putString("observation.mode", workspaceMode.name)
        outState.putBoolean("home.locationPending", homeLocationPending)
        tourSession?.let { outState.putBoolean("tour.directory", it.directory) }
    }

    private fun pageView(tab: BeichenTab): View = when (tab) {
        BeichenTab.GUIDER -> b.mainBody
        BeichenTab.MOUNT -> b.pageMountHost
        BeichenTab.DSLR -> b.pageDslrHost
        BeichenTab.SKYCHART -> b.pageSkyHost
    }

    private fun tabFragmentTag(tab: BeichenTab): String? = when (tab) {
        BeichenTab.GUIDER -> null
        BeichenTab.MOUNT -> TAG_MOUNT
        BeichenTab.DSLR -> TAG_DSLR
        BeichenTab.SKYCHART -> TAG_SKY
    }

    private fun tabFragment(tab: BeichenTab): BeichenTabPage? {
        val tag = tabFragmentTag(tab) ?: return null
        return supportFragmentManager.findFragmentByTag(tag) as? BeichenTabPage
    }

    private fun ensureTabFragment(tab: BeichenTab) {
        val tag = tabFragmentTag(tab) ?: return
        if (supportFragmentManager.findFragmentByTag(tag) != null) return
        val (containerId, frag) = when (tab) {
            BeichenTab.MOUNT -> R.id.pageMountHost to MountControlFragment.newInstance(embedded = true)
            BeichenTab.DSLR -> R.id.pageDslrHost to DslrControlFragment.newInstance(embedded = true)
            BeichenTab.SKYCHART -> R.id.pageSkyHost to StelSkyFragment.newInstance(embedded = true)
            BeichenTab.GUIDER -> return
        }
        supportFragmentManager.beginTransaction()
            .replace(containerId, frag, tag)
            .commitNowAllowingStateLoss()
    }

    private var workspaceMode = WorkspaceMode.AUTO
    private var renderBoard by mutableStateOf(false)
    private val boardShown get() = activeTab == BeichenTab.GUIDER && b.observationBoard.isVisible

    private fun installBoard(saved: Bundle?) {
        workspaceMode = WorkspaceMode.entries.firstOrNull { it.name == saved?.getString("observation.mode") }
            ?: overlayState.observing.workspace
        val actions = BoardActions(
            fullGuide = ::fullGuide,
            mainCamera = { selectTab(BeichenTab.DSLR) },
            mount = { selectTab(BeichenTab.MOUNT) },
            guideCamera = { if (currentIntro().camera || prefs.demoMode) fullGuide() else showUsbScan() },
            pip = if (canShowGuidePip()) ::openGuidePip else null,
            toggle = observationFeed::toggle,
        )
        b.observationBoard.setContent {
            if (renderBoard && (!homeVisible || homeSliding)) {
                com.beichen.guider.ui.theme.BeichenTheme(manageWindow = false) {
                    ObservationBoard(::boardReading, actions)
                }
            }
        }
    }

    private fun showsBoard(tab: BeichenTab): Boolean {
        if (tab != BeichenTab.GUIDER) return false
        val config = resources.configuration
        return workspaceMode.showBoard(config.screenWidthDp, config.screenHeightDp, tourActive) ||
            (boardShown && mainUvc?.state?.value?.busy == true)
    }

    private fun syncBoard() {
        val show = showsBoard(activeTab)
        if (b.observationBoard.isVisible != show) {
            b.observationBoard.isVisible = show
            // 原 HUD 保持挂载，但无障碍焦点不能穿透到下面的控制按钮。
            for (index in 0 until b.mainBody.childCount) {
                val child = b.mainBody.getChildAt(index)
                if (child !== b.observationBoard) child.importantForAccessibility =
                    if (show) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        }
        renderBoard = show && activityStarted
        if (activityStarted) mainUvc?.setVisible(show || activeTab == BeichenTab.DSLR)
    }

    private fun openObservationBoard() {
        if (tourActive || siteCheckDialogShowing || solarWarningDialogShowing) return
        workspaceMode = WorkspaceMode.OVERVIEW
        selectTab(BeichenTab.GUIDER, animate = false)
    }

    private fun fullGuide() {
        if (mainUvc?.state?.value?.busy == true) {
            toast("请先在主相机页完成拍摄")
            return
        }
        workspaceMode = WorkspaceMode.GUIDE
        selectTab(BeichenTab.GUIDER, animate = false)
    }

    private fun saveObserving() {
        val previous = prefs.observing
        val next = overlayState.observing
        prefs.observing = next
        PhoneThermals.setMode(next.thermal)
        if (previous.workspace != next.workspace) {
            workspaceMode = next.workspace
            syncBoard()
        }
        if (!previous.liveUpdates && next.liveUpdates && guideSession.current != null) {
            offerGuideNotification()
        }
    }

    private fun openGuidePip() = launchGuidePip(automatic = false)

    private fun launchGuidePip(automatic: Boolean) {
        val blocked = when {
            !canShowGuidePip() -> "此设备不支持系统画中画"
            !engine.state.observing -> "启动导星或校准后再打开小窗"
            !prefs.demoMode && guideSession.current == null -> "当前相机没有后台导星保护，请留在前台"
            mainUvc?.state?.value?.busy == true -> "请先完成 UVC 主相机拍摄"
            motorFocus.busy -> "请先完成电动调焦"
            else -> null
        }
        if (blocked != null) {
            if (!automatic) toast(blocked)
            return
        }
        runCatching { GuidePipActivity.launch(this, automatic) }
            .onFailure { if (!automatic) toast("未能开启导星小窗，请检查系统画中画权限") }
    }

    // 本应用主动打开的子页面、权限与文件选择器不算用户切到桌面。
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (overlayState.observing.autoPip) intent.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (overlayState.observing.autoPip && activityStarted && !tourActive &&
            !isFinishing && !isChangingConfigurations && guideSession.current != null) {
            launchGuidePip(automatic = true)
        }
    }

    private fun boardReading(): BoardReading {
        val reading = observationReading()
        val dslr = tabFragment(BeichenTab.DSLR) as? DslrControlFragment
        val astro = mainAstro
        val uvc = mainUvc
        val main = when {
            astro != null -> BoardCamera(astro.preview, astro.name,
                if (astro.preview == null) astro.status else "最近一帧", astro.busy && astro.preview != null && astro.captureRun == null)
            uvc != null -> BoardCamera(uvc.preview.value, uvc.name, uvc.state.value.status,
                uvc.state.value.stream != null && uvc.preview.value != null)
            dslr?.monitorCamera != null -> BoardCamera(dslr.monitorPreview, dslr.monitorCamera,
                if (dslr.monitorPreview == null) "开启取景或拍摄" else "最近一张", dslr.monitorLive)
            else -> BoardCamera(null, null, "连接主相机", false)
        }
        val fresh = prefs.demoMode || FrameHub.isStreamFresh()
        val image = if (prefs.demoMode) demoImage else b.liveFrame
        val guideBitmap = (image?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.takeIf { fresh }
        val profile = overlayState.activeCameraProfile
        val connected = prefs.demoMode || useAstroCam || useUvc || cam?.isRunning == true
        val guider = BoardCamera(guideBitmap, if (connected) profile.viewfinderBadgeText(lastActualW, lastActualH) else null,
            if (connected) "等待相机画面" else "连接导星相机", guideBitmap != null)
        val status = lastStatus?.takeIf { Core.client.isReady() }
        val mount = BoardMount(when {
            !Core.client.isReady() -> "未连接"
            status == null -> "读取中"
            status.slewing -> "转动中"
            status.parked -> "已停泊"
            status.tracking -> "跟踪中"
            else -> "未跟踪"
        }, status?.tracking == true, Core.client.lastPointing())
        val remaining = reading.capture?.remainingMs(System.nanoTime() / 1_000_000L)?.let(::remainingLabel)
        return BoardReading(reading, main, guider, mount, remaining, prefs.demoMode)
    }

    private fun initPageStage(initial: BeichenTab) {
        activeTab = initial
        ensureTabFragment(initial)
        BeichenTab.entries.forEach { tab ->
            val v = pageView(tab)
            v.animate().cancel()
            v.translationX = 0f
            v.visibility = if (tab == initial) View.VISIBLE else View.INVISIBLE
            tabFragment(tab)?.onTabVisibilityChanged(tab == initial)
        }
        syncBoard()
        syncMainStatusPoll()
        syncFullscreenForActiveTab()
    }

    /** 星图页自动进入无边沉浸全屏，切回导星/赤道仪/单反时立刻恢复常驻外壳与安全区 */
    private fun syncFullscreenForActiveTab() {
        val skyFull = activeTab == BeichenTab.SKYCHART
        configureAstroWindow(
            keepScreenOn = true,
            nightRed = com.beichen.guider.ui.theme.BeichenThemeState.nightRed,
            forceImmersive = launchLogo.immersive || skyFull,
        )
        applyOrientationLayout()
        b.root.requestApplyInsets()
    }

    /** 从准备页直接在下方排好目标工作区，不叠加工作区之间的横移动画。 */
    private fun openHomeTab(target: BeichenTab) {
        if (!homeVisible || homeSliding) return
        if (target == BeichenTab.SKYCHART) return selectTab(target)
        selectTab(target, animate = false)
        homeSliding = !homeVisible
    }

    private fun finishHomeSlide() {
        homeSwipe.reset()
        if (!homeSliding) return
        homeSliding = false
        homeSlideByGesture = false
        b.root.translationY = 0f
        // 切换工作区会影响轮询和 UVC 录像。仅在空闲首页复位底层页面。
        if (homeVisible && !keepWorkspaceOnHome) showWorkspace(BeichenTab.GUIDER, animate = false)
    }

    // 录像时仅允许进入仍会显示 UVC 主画面的工作区，主页预选也须遵守此限制。
    private fun canShowWorkspace(target: BeichenTab) =
        mainUvc?.state?.value?.busy != true || target == BeichenTab.DSLR || showsBoard(target)

    fun selectTab(target: BeichenTab, animate: Boolean = true) {
        if (!canShowWorkspace(target)) {
            toast("请先在主相机页完成拍摄")
            return
        }
        // 主动跳转工作区（如三点极轴的「前往主相机」）才退出工具中心。
        overlayState.toolsOpen = false
        if (!tourActive && target != BeichenTab.SKYCHART) homeModule = target
        homeVisible = false
        finishHomeSlide()
        showWorkspace(target, animate)
    }

    /**
     * 在单窗口 MainActivity 内按页序左右横向平移切换四平级工作区。
     * - 隐藏页保持 View.INVISIBLE（绝不移除/重挂 previewBox / UvcFragment / SkyEngineView）；
     * - 立即通知新旧页面可见性变化，确保赤道仪轮询与罗盘传感器严格互斥。
     */
    private fun showWorkspace(target: BeichenTab, animate: Boolean) {
        if (target == activeTab) {
            syncBoard()
            return
        }
        val prev = activeTab
        ensureTabFragment(target)
        activeTab = target
        syncBoard()

        tabFragment(prev)?.onTabVisibilityChanged(false)
        tabFragment(target)?.onTabVisibilityChanged(true)
        syncMainStatusPoll()
        syncFullscreenForActiveTab()

        val outView = pageView(prev)
        val inView = pageView(target)

        BeichenTab.entries.forEach { tab ->
            val v = pageView(tab)
            v.animate().cancel()
            if (tab != prev && tab != target) {
                v.visibility = View.INVISIBLE
                v.translationX = 0f
            }
        }

        val stageW = b.pageStage.width.toFloat()
        if (!animate || stageW <= 1f) {
            outView.visibility = View.INVISIBLE
            outView.translationX = 0f
            inView.visibility = View.VISIBLE
            inView.translationX = 0f
            return
        }

        val dir = if (target.index > prev.index) 1f else -1f
        val interp = FastOutSlowInInterpolator()
        val durationMs = 240L

        inView.visibility = View.VISIBLE
        inView.translationX = dir * stageW

        outView.animate()
            .translationX(-dir * stageW)
            .setDuration(durationMs)
            .setInterpolator(interp)
            .withEndAction {
                if (activeTab != prev) {
                    outView.visibility = View.INVISIBLE
                    outView.translationX = 0f
                }
            }
            .start()

        inView.animate()
            .translationX(0f)
            .setDuration(durationMs)
            .setInterpolator(interp)
            .withEndAction {
                if (activeTab == target) {
                    inView.translationX = 0f
                }
            }
            .start()
    }

    fun openToolsSheet() = showTools()

    override fun onMountStatusObserved(status: OnStepCmd.Status) {
        runOnUiThread {
            if (::engine.isInitialized) engine.observeMountStatus(status)
            val changed = status.tracking != mountTracking ||
                status.trackingRate != mountTrackingRate ||
                status.slewing != mountGoto
            mountTracking = status.tracking
            mountTrackingRate = status.trackingRate
            mountGoto = status.slewing
            if (changed || b.btnPadStop.alpha < 1f) {
                refreshPadUi()
                refreshTrackHoldUi()
            }
        }
    }

    private fun canNavigateBySwipe(): Boolean = activeTab != BeichenTab.SKYCHART &&
        activityStarted && !supportFragmentManager.isStateSaved && !tourActive && !roles.busy &&
        !homeLocationPending && usagePromptOrigin == null && afterHomeReveal == null &&
        roleDialog == null && !showUvcNoise && consoleNumber == null && !solarWarningDialogShowing &&
        !siteCheckDialogShowing && !overlayState.blocksHomeGesture &&
        !motorFocus.busy && tabFragment(activeTab)?.blocksHomeGesture != true &&
        (homeVisible || fromLauncher || !workspaceIdle()) &&
        // 空闲时起手，松手前才接入设备，仍应让设备接管当前页面。
        (!homeSliding || keepWorkspaceOnHome || workspaceIdle())

    private fun canStartHomeSwipe(event: MotionEvent): Boolean {
        if (homeSliding || activeTab == BeichenTab.SKYCHART || b.root.height <= 0) return false
        if (homeVisible) return canShowWorkspace(homeModule)
        if (pageView(activeTab).translationX != 0f) return false
        val bounds = android.graphics.Rect()
        fun hit(view: View) = view.isShown && view.getGlobalVisibleRect(bounds) &&
            bounds.contains(event.rawX.toInt(), event.rawY.toInt())
        if (hit(b.btnPadStop)) return false
        if (activeTab == BeichenTab.GUIDER && !boardShown) {
            if (hit(b.padBox)) return false
            if (isPortraitMode() && (hit(b.hudHandlePortrait) || hit(b.graphPanel))) return false
        }
        return true
    }

    internal fun reserveWorkspaceDrag(verticalOnly: Boolean = false) = homeSwipe.reserve(verticalOnly)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (::b.isInitialized && homeSwipe.intercept(event) { super.dispatchTouchEvent(it) }) return true
        return super.dispatchTouchEvent(event)
    }

    /** 主动返回只显示首页，不切换观测中的底层工作区。星图保留原有关闭逻辑。 */
    internal fun returnToStart(): Boolean {
        if (homeSliding && homeSlideByGesture) return true
        if (homeVisible) {
            if (homeSliding) return true
            if (!observationBusy()) return false
            openHomeTab(activeTab)
            return true
        }
        val idle = workspaceIdle()
        if (!tourActive && (fromLauncher || !idle) && activeTab != BeichenTab.SKYCHART) {
            keepWorkspaceOnHome = !idle
            homeVisible = true
            homeSliding = true
            return true
        }
        if (boardShown) {
            fullGuide()
            return true
        }
        if (activeTab == BeichenTab.GUIDER) return false
        if (fromLauncher && !tourActive && idle) {
            // 关闭全屏星图时复位底层页面，保留进星图前的主页选择。
            keepWorkspaceOnHome = false
            homeVisible = true
            showWorkspace(BeichenTab.GUIDER, animate = false)
        } else selectTab(BeichenTab.GUIDER)
        return true
    }

    private fun installBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 0) 太阳观测安全声明为全局锁定窗：只能点「取消/我已知晓」，返回键一律吞掉
                if (solarWarningDialogShowing || siteCheckDialogShowing) return
                // 1) 优先关闭主控台抽屉/弹窗
                if (overlayState.dismissTopOverlay()) return
                // 2) 其次关闭当前嵌入页内部浮层（指令日志抽屉 / 星图搜索与图层抽屉 / 选中目标卡）
                if (!homeVisible && tabFragment(activeTab)?.handleBackPress() == true) return
                if (returnToStart()) return
                // 已在起始页且无浮层，交给系统退出。
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
    }

    /**
     * 判断是否为静态图像 / PTP 单反设备（兼容尼康 VID 0x04B0，并排除 USB 串口与 UVC 摄像头）。
     */
    private fun isPtpCameraDevice(dev: android.hardware.usb.UsbDevice): Boolean =
        !AstroVendorRegistry.isSupportedAstroCamera(dev) && com.beichen.guider.link.PtpCameraLink.isLikelyPtpDevice(dev)

    private fun homeCameras() = UsbScan.scan(this).filter {
        it.astroVendor != null || it.uvcCamera || isPtpCameraDevice(it.device)
    }

    /** 从首页挑选设备也要走原有的角色确认和 USB 授权，不抢占已分配的设备。 */
    private fun pickHomeCamera(selected: UsbScan.DevInfo) {
        if (!homeVisible || roles.busy) return
        if (mainCameraInUse()) {
            openHomeTab(BeichenTab.DSLR)
            return
        }
        val info = homeCameras().firstOrNull {
            it.device == selected.device && it.vid == selected.vid && it.pid == selected.pid
        } ?: return toast("相机已拔出，请重新选择")
        val vendor = info.astroVendor
        when {
            vendor != null -> chooseAstro(AstroDeviceCandidate(info.device, vendor, info.vid, info.pid,
                info.product ?: vendor.displayName))
            isPtpCameraDevice(info.device) -> routePtpDeviceToDslrTab(info.device)
            else -> chooseUvc(info.device)
        }
    }

    private fun routePtpDeviceToDslrTab(dev: android.hardware.usb.UsbDevice) {
        if (mainAstro != null || mainUvc != null) {
            toast("请先断开当前主相机再连接单反")
            return
        }
        overlayState.cameraSourceOpen = false
        appendLog("检测到 PTP 主相机（VID 0x%04X / PID 0x%04X），切换至主相机".format(dev.vendorId, dev.productId))
        selectTab(BeichenTab.DSLR, animate = true)
        ensureTabFragment(BeichenTab.DSLR)
        (supportFragmentManager.findFragmentByTag(TAG_DSLR) as? DslrControlFragment)
            ?.onUsbDeviceAttached(dev)
    }

    /**
     * PTP 单反和 UVC 摄像头共用同一个 USB_DEVICE_ATTACHED 过滤器。
     * 这里先识别「静态图像/PTP」类设备，识别到就直接切到单反页并转交设备（不再弹窗/开新 Activity）。
     */
    @Suppress("DEPRECATION")
    private fun handlePtpAttached(incoming: Intent): Boolean {
        if (incoming.action != android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) return false
        val dev = incoming.getParcelableExtra<android.hardware.usb.UsbDevice>(
            android.hardware.usb.UsbManager.EXTRA_DEVICE
        ) ?: return false
        if (!isPtpCameraDevice(dev)) return false
        routePtpDeviceToDslrTab(dev)
        return true
    }

    /** 系统把 USB 设备交给本应用（插上相机后在「用哪个应用打开」里选了本应用） */
    @Suppress("DEPRECATION")
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED ||
            intent.hasExtra(EXTRA_TARGET_TAB) || intent.hasExtra(EXTRA_OPEN_TOOLS)) {
            launchLogo.dismiss()
            afterHomeReveal = null
            tributeSplashDialog?.dismissImmediately()
            endTour()
        }
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OBSERVATION, false)) {
            intent.removeExtra(EXTRA_OBSERVATION)
            // 从后台点通知时 onNewIntent 可能早于 onResume，等待原任务恢复后再切换面板。
            lifecycleScope.launch {
                lifecycle.withResumed { if (engine.state.observing) openObservationBoard() }
            }
        }
        val targetIdx = intent.getIntExtra(EXTRA_TARGET_TAB, -1)
        if (targetIdx >= 0) {
            intent.removeExtra(EXTRA_TARGET_TAB)
            BeichenTab.byIndex(targetIdx)?.let { selectTab(it, animate = true) }
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_TOOLS, false)) {
            intent.removeExtra(EXTRA_OPEN_TOOLS)
            showTools()
            return
        }
        if (handlePtpAttached(intent)) return
        when (intent.action) {
            android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                setIntent(intent)
                val dev = intent.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE)
                    as? android.hardware.usb.UsbDevice
                overlayState.developer?.usb("handoff", dev)
                val name = dev?.let {
                    "${it.productName ?: "USB 设备"}（VID 0x%04X / PID 0x%04X）".format(it.vendorId, it.productId)
                } ?: "USB 设备"
                appendLog("系统把 $name 交给本机")
                if (overlayState.cameraSourceOpen) refreshCameraScan()
                if (dev != null && AstroVendorRegistry.isSupportedAstroCamera(dev)) {
                    onCameraPluggedIn()
                } else {
                    // 系统把 UVC 相机注册成「外部相机」要一两秒，等一下就自动开
                    b.cameraHost.postDelayed({ autoOpenCamera() }, 2000)
                }
            }
            UsbScan.ACTION_USB_PERMISSION -> handleCameraPermission(intent)
        }
    }

    /** USB 插拔监听：插上相机就重建 UVC 并出画面，拔掉就清干净 */
    private val usbPlugReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: android.content.Context?, intent: android.content.Intent?) {
            val action = intent?.action ?: return
            @Suppress("DEPRECATION")
            val dev = intent.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE)
                as? android.hardware.usb.UsbDevice
            val name = dev?.let { d ->
                "%s（VID 0x%04X / PID 0x%04X）".format(
                    d.productName ?: "USB 设备", d.vendorId, d.productId
                )
            } ?: "USB 设备"
            when (action) {
                android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    launchLogo.dismiss()
                    afterHomeReveal = null
                    tributeSplashDialog?.dismissImmediately()
                    endTour()
                    overlayState.developer?.usb("attached", dev)
                    if (overlayState.cameraSourceOpen) refreshCameraScan()
                    if (dev != null && isPtpCameraDevice(dev)) {
                        routePtpDeviceToDslrTab(dev)
                    } else if (dev != null && AstroVendorRegistry.isSupportedAstroCamera(dev)) {
                        val vendor = AstroVendorRegistry.classifyDevice(dev)
                        appendLog("插入天文相机：${vendor?.displayName ?: "Astro"} $name")
                        onCameraPluggedIn()
                    } else {
                        onCameraPluggedIn()
                    }
                }
                android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    overlayState.developer?.usb("detached", dev)
                    if (overlayState.cameraSourceOpen) refreshCameraScan()
                    if (dev != null) {
                        val id = dev.deviceId
                        val known = roles.detach(id)
                        roleDialog = roles.next
                        if (roles.active?.device?.deviceId == id && !bootingQhy) roleJob?.cancel()
                        if (mainUvc?.deviceId == id) {
                            mainUvcFragment()?.deviceDetached(id)
                            releaseMainUvc()
                            appendLog("UVC 主相机已拔出：$name")
                            toast("UVC 主相机已断开")
                            return
                        }
                        if (mainAstro?.target?.device?.deviceId == id) {
                            releaseMainAstro()
                            appendLog("主相机已拔出：$name")
                            toast("天文主相机已断开")
                            return
                        }
                        // Never reset an unrelated guide stream, including when the FX2 changes USB address.
                        if ((known || AstroVendorRegistry.isSupportedAstroCamera(dev)) &&
                            astroCam?.currentDevice?.deviceId != id && guideUvcId != id) return
                    }
                    if (dev != null && isPtpCameraDevice(dev)) {
                        appendLog("$name（单反）已拔出")
                        (supportFragmentManager.findFragmentByTag(TAG_DSLR) as? DslrControlFragment)
                            ?.onUsbDeviceDetached(dev)
                    } else {
                        val wasAstro = dev != null && astroCam?.onUsbDetached(dev) == true
                        // 只处理当前导星相机，不能因为同一 HUB 上的其他设备拔出而丢星。
                        if (!wasAstro && (!useUvc || dev == null || uvcFragment()?.ownsDevice(dev.deviceId) != true)) {
                            appendLog("$name 已拔出")
                            return
                        }
                        if (wasAstro) {
                            useAstroCam = false
                            stopAndClearGuide()
                            refreshExpoChip()
                        } else {
                            dev?.let { uvcFragment()?.deviceDetached(it.deviceId) }
                            useUvc = false
                            appendLog("$name 已拔出")
                        }
                        runCatching { FrameHub.reset() }
                        syncActiveCameraProfile()
                        updateCameraHint()
                    }
                }
            }
        }
    }

    /** 仅在相机页面缺失时重建，USB 插拔由主界面独立接收。 */
    private fun rebuildUvcFragment() {
        runCatching {
            val old = uvcFragment() ?: return@runCatching
            supportFragmentManager.beginTransaction()
                .remove(old)
                .commitNowAllowingStateLoss()
        }
        runCatching {
            supportFragmentManager.beginTransaction()
                .replace(com.beichen.guider.R.id.uvcHost, UvcFragment())
                .commitNowAllowingStateLoss()
            uvcFragment()?.setCameraEnabled(useUvc, guideUvcId)
            uvcFragment()?.setBackgroundGuiding(backgroundGuiding)
            appendLog("UVC 已重建，重新扫描 USB 设备")
        }.onFailure { appendLog("UVC 重建失败：${it.message}") }
    }

    private fun toupStreamActive() = astroCam?.currentCaps?.vendor == AstroVendor.TOUPTEK &&
        astroCam?.isRunning == true

    private fun updateCameraHint() {
        val hint = when {
            FrameHub.remoteStopped -> "远程已停止采集，点「恢复采集」重新出图"
            toupStreamActive() -> toupCameraHint(FrameHub.isStreamFresh(), astroCam?.recovering == true)
            FrameHub.isCameraFresh() || cam?.isRunning == true -> null
            else -> "选择相机来源"
        }
        if (hint != null && b.tvCameraHint.text != hint) b.tvCameraHint.text = hint
        b.tvCameraHint.visibility = if (hint == null) View.GONE else View.VISIBLE
        refreshGuideIntro()
    }

    private fun currentIntro(): GuideIntro {
        val camera = if (toupStreamActive()) FrameHub.isStreamFresh() else FrameHub.isCameraFresh()
        return GuideIntro(
            camera, Core.client.isReady(), if (camera) engine.monitor?.detected ?: 0 else 0,
            camera && engine.lockPosition() != null && !engine.starLost,
            engine.calibrated, prefs.demoMode, engine.state,
        )
    }

    private var renderedEntry: GuideEntry? = null

    // 主相机即使没有拍摄也占用设备。
    private fun mainCameraInUse() = mainAstro != null || mainUvc != null ||
        (tabFragment(BeichenTab.DSLR) as? DslrControlFragment)?.mainCameraInUse == true

    // USB 用途对话框本身不算连接，取消后应留在原页。
    private fun workspaceIdle(status: GuideIntro = currentIntro()) =
        !status.camera && !status.mount && !status.demo && status.state == GuideState.IDLE && !FrameHub.remoteStopped &&
            !useAstroCam && !useUvc && cam?.isRunning != true && astroCam?.isRunning != true &&
            !mainCameraInUse() && !observationBusy(includeRoleSelection = false)

    private fun refreshGuideIntro() {
        if (!::engine.isInitialized) return
        val status = currentIntro()
        // 仅自动显示的空闲首页随接入收起。用户主动回到首页时，状态刷新不能打断反馈。
        // ConnectActivity 连接时本页通常已保存状态，回到前台的 updateButtons 再切换工作区。
        if ((homeVisible || homeSliding) && !keepWorkspaceOnHome &&
            !supportFragmentManager.isStateSaved && !workspaceIdle(status)) {
            if (!homeSlideByGesture && status.mount && !status.demo && !status.camera && !observationBusy() && !FrameHub.remoteStopped) {
                selectTab(BeichenTab.MOUNT, animate = false)
            } else {
                // 设备接入可直接揭开下层工作区，覆盖此前仅在首页预选的模块。
                if (activeTab != BeichenTab.SKYCHART) homeModule = activeTab
                homeVisible = false
                finishHomeSlide()
            }
        }
        if (FrameHub.remoteStopped) {
            renderedEntry = null
            b.btnGuide.text = "恢复采集"
            return
        }
        if (tourActive || overlayState.assistantOpen) overlayState.intro = status
        if (tourActive && observationBusy()) endTour()
        if (overlayState.assistantOpen) refreshAssistant()
        renderedEntry = status.entry
        renderedEntry?.let { if (b.btnGuide.text != it.label) b.btnGuide.text = it.label }
    }

    private fun openGuideIntro() = beginTour(directory = true)

    internal val motorFocus by lazy { MotorFocusController(this) }

    internal fun focusConflict(manual: Boolean, probe: Boolean): String? = when {
        !probe && !Core.client.isReady() -> "请先连接 OnStep 赤道仪"
        mountGoto || (tabFragment(BeichenTab.SKYCHART) as? StelSkyFragment)?.observationActive == true ->
            "请等待 GOTO 或居中结束"
        darkCapturing || server.remoteCaptureActive || roles.busy -> "请等待当前设备任务结束"
        mainAstro?.busy == true && !(manual && mainAstro?.previewing == true) -> "请先停止主相机预览或拍摄"
        mainUvc?.state?.value?.busy == true ||
            (tabFragment(BeichenTab.DSLR) as? DslrControlFragment)?.blocksMotorFocus == true ->
            "请先停止拍摄、定时任务或手动调焦"
        else -> null
    }

    private fun observationBusy(includeRoleSelection: Boolean = true): Boolean =
        !::engine.isInitialized || !::server.isInitialized || motorFocus.busy ||
            engine.state !in setOf(GuideState.IDLE, GuideState.ERROR) || darkCapturing ||
            server.remoteCaptureActive || (Core.client.isReady() && mountGoto) ||
            (includeRoleSelection && roles.busy) || mainAstro?.busy == true || mainUvc?.state?.value?.busy == true ||
            (tabFragment(BeichenTab.DSLR) as? DslrControlFragment)?.observationActive == true ||
            (tabFragment(BeichenTab.SKYCHART) as? StelSkyFragment)?.observationActive == true

    private fun hasUsbDevices() = runCatching {
        (getSystemService(USB_SERVICE) as android.hardware.usb.UsbManager).deviceList.isNotEmpty()
    }.getOrDefault(true)

    private fun requestFirstHomeLocation(): Boolean {
        if (homeLocationPending) return true
        if (!homeVisible || prefs.homeLocationAsked || observationBusy() || hasUsbDevices()) return false
        prefs.homeLocationAsked = true
        if (hasSiteLocationPermission()) return false
        homeLocationPending = true
        homePermission.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        return true
    }

    /** 定位请求结束后再询问统计。首次引导等待用户完成选择，USB 直达和观测任务优先。 */
    private fun offerUsageThenTour() {
        val origin = EquipmentUsage.origin
        if (!homeVisible || origin == null) return offerFirstTour()
        lifecycleScope.launch {
            EquipmentUsage.status.first { it.ready }
            lifecycle.withResumed {
                if (!homeVisible || homeSliding || homeLocationPending || tourActive ||
                    overlayState.blocksHomeGesture || roleDialog != null || !workspaceIdle() ||
                    roles.busy || hasUsbDevices()) return@withResumed
                if (EquipmentUsage.status.value.needsPrompt(origin, prefs.usagePromptAnswered)) {
                    usagePromptOrigin = origin
                } else offerFirstTour()
            }
        }
    }

    private fun answerUsagePrompt(enabled: Boolean) {
        if (usagePromptOrigin == null) return
        usagePromptOrigin = null
        EquipmentUsage.enable(enabled)
        offerFirstTour()
    }

    private fun offerFirstTour() {
        if (prefs.tourProgress.isNotEmpty() || tourActive || activeTab != BeichenTab.GUIDER ||
            overlayState.toolsOpen || overlayState.settingsOpen || roleDialog != null ||
            overlayState.cameraSourceOpen || observationBusy() || Core.client.isReady() || hasUsbDevices()) return
        beginTour(directory = false)
    }

    private fun beginTour(directory: Boolean) {
        if (tourActive || isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return
        if (observationBusy() || solarWarningDialogShowing || siteCheckDialogShowing || roleDialog != null) {
            toast("请在观测任务或设备连接结束后再打开导览")
            return
        }
        val returnHome = homeVisible
        val returnTools = overlayState.toolsOpen
        homeVisible = false
        overlayState.toolsOpen = false
        overlayState.intro = currentIntro()
        val plan = TourPlan(mainAstro != null, mainUvc != null)
        val session = TourSession(plan, activeTab.index, guiderHudLevel, plan.resume(prefs.tourProgress),
            directory, returnHome, returnTools)
        tourSession = session
        syncBoard()
        if (!directory) visitTourStep(session.index)
    }

    private fun visitTourStep(index: Int) {
        val tour = tourSession ?: return
        if (supportFragmentManager.isStateSaved) return
        if (observationBusy()) return endTour()
        if (index !in tour.plan.stops.indices) {
            if (index == tour.plan.stops.size) prefs.tourProgress = "done"
            return endTour(restoreTools = true)
        }
        tour.index = index
        tour.directory = false
        val step = tour.step
        prefs.tourProgress = step.target
        val tab = when (tour.plan.chapterOf(step).page) {
            TourPage.GUIDE -> BeichenTab.GUIDER
            TourPage.MOUNT -> BeichenTab.MOUNT
            TourPage.SKY -> BeichenTab.SKYCHART
            TourPage.CAMERA -> BeichenTab.DSLR
        }
        selectTab(tab, animate = false)
        if (tab == BeichenTab.GUIDER) hudGesture.expand()
        // 仅展示原页面和抽屉。导览从不转发点击或提交表单。
        if (step.target.startsWith("tool.")) overlayState.openTools() else overlayState.toolsOpen = false
        overlayState.assistantOpen = step.assistantTab != null
        if (step.assistantTab != null) {
            refreshAssistant(reload = true)
            overlayState.assistant.tab = step.assistantTab
        }
        if (step.settingsTab != null) showSettings(step.settingsTab)
        else overlayState.settingsOpen = false
    }

    private fun endTour(restoreTools: Boolean = false) {
        val tour = tourSession ?: return
        overlayState.assistantOpen = false
        overlayState.toolsOpen = false
        overlayState.settingsOpen = false
        if (!isDestroyed && !isFinishing && !supportFragmentManager.isStateSaved) {
            selectTab(BeichenTab.byIndex(tour.returnTab) ?: BeichenTab.GUIDER, animate = false)
            hudGesture.restore(tour.returnHud)
        }
        tourSession = null
        syncBoard()
        if (tour.returnHome && (keepWorkspaceOnHome || workspaceIdle())) homeVisible = true
        if (restoreTools && tour.returnTools) showTools()
    }

    private fun tourView(target: String): View? = when (target) {
        "navigation" -> b.topBar
        "tabs" -> b.portraitDock.takeIf { isPortraitMode() }
        "tools" -> b.btnTools.takeUnless { isPortraitMode() }
        "stop" -> b.btnPadStop
        "night" -> b.btnNightCompose
        "link" -> b.tvLinkStatus
        "tracking" -> b.trackPillGroup
        "pad" -> b.btnDpadToggle.takeIf { it.isShown } ?: b.padBox
        "source" -> chipCamBadge
        "preview" -> b.tvCameraHint.takeIf { it.isShown } ?: b.tvStarLine
        "exposure" -> chipExpo
        "noise" -> chipNoise?.takeIf { it.isShown } ?: chipBar
        "dark" -> chipDark
        "pick" -> chipAutoStar
        "start" -> b.btnGuide
        "graph" -> b.graphPanel.takeIf { it.isShown } ?: b.rightCol
        "panels" -> b.panelsRow.takeIf { it.isShown } ?: b.rightCol
        "handle" -> if (isPortraitMode()) b.hudHandlePortrait else b.hudHandleLand
        else -> null
    }

    private fun followGuideIntro(demo: Boolean) {
        if (!tourActive && !overlayState.assistantOpen) return
        val status = currentIntro()
        if (status.step != overlayState.intro.step || (demo && !status.canTryDemo)) {
            overlayState.intro = status
            return
        }
        endTour()
        overlayState.assistantOpen = false
        selectTab(BeichenTab.GUIDER)
        hudGesture.expand()
        if (demo) {
            prefs.demoMode = true
            overlayState.demoMode = true
            applyDemoMode()
            toast("已进入演示模式，使用模拟星空和赤道仪")
            return
        }
        when (status.step) {
            GuideStep.CAMERA -> showUsbScan()
            GuideStep.MOUNT -> startActivity(Intent(this, ConnectActivity::class.java))
            GuideStep.STAR -> if (status.stars > 0) engine.autoSelectStar()
            GuideStep.START, GuideStep.ACTIVE -> Unit
        }
    }

    // ------------------------------------------------------------------ 画面来源（系统相机通道）

    private fun hasCameraPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestCameraPermission() {
        androidx.core.app.ActivityCompat.requestPermissions(
            this, arrayOf(android.Manifest.permission.CAMERA), REQ_CAMERA
        )
    }

    private fun setupCamera() {
        setupCameraChips()
        cam?.release()
        val c = Camera2Preview(this, b.cameraHost)
        cam = c
        c.onState = { ok, msg ->
            runOnUiThread {
                if (cam !== c || useUvc || useAstroCam || prefs.demoMode) return@runOnUiThread
                overlayState.developer?.camera2(ok)
                if (msg != null) appendLog("相机：$msg")
                if (ok) {
                    // 系统相机通道出图了，把 UVC 那层挪开
                    useUvc = false
                    b.uvcHost.visibility = View.GONE
                    b.cameraHost.visibility = View.VISIBLE
                    // 外接 Camera2 自动重连可能直接走 cam.open，恢复手动断开时移除的回调。
                    if (!prefs.demoMode && FrameHub.onNewFrame == null) installLivePreview()
                }
                syncActiveCameraProfile()
                updateCameraHint()
                updateButtons()
            }
        }
        b.cameraHost.post {
            if (prefs.demoMode) {
                applyDemoMode()
                discoverUsbCameras()
            } else {
                // 不在首次启动时强弹系统相机权限或设备向导，静默按识别策略探测已接入的相机
                autoOpenCamera()
            }
            installLivePreview()
            syncActiveCameraProfile()
        }
    }

    // ------------------------------------------------------------------ 画面上的按钮（相机画像徽章 / 自动选星 / 曝光 / 增益 / 分辨率）

    private var chipCamBadge: TextView? = null
    private var chipAutoStar: TextView? = null
    private var chipExpo: TextView? = null
    private var chipGain: TextView? = null
    private var chipUvcRes: TextView? = null
    private var chipDark: TextView? = null
    private var chipNoise: TextView? = null
    private var showUvcNoise by mutableStateOf(false)
    private var chipBar: LinearLayout? = null

    /** 暗场采集中：临时屏蔽暗场减法，避免把待合成的原始帧减掉 */
    @Volatile
    private var darkCapturing = false
    private val darkDir by lazy { File(getExternalFilesDir(Environment.DIRECTORY_DCIM), "dark_library") }
    private val darkLibrary by lazy { DarkFrameManager.Library(darkDir, cacheDir) }
    private val defectMaps by lazy { DefectMapLibrary(filesDir, cacheDir) }
    private fun darkKey(frame: FrameHub.Frame) =
        DarkFrameManager.key(frame, prefs.exposureMs, prefs.astroGain, prefs.binning, DeviceStore.currentName(this))
    /** 暗场采集进行中的协程 */
    private var darkCaptureJob: kotlinx.coroutines.Job? = null

    /** 「⤢ 原始画面」按钮：只在画面被缩放/拖动过之后出现 */
    private var chipResetView: TextView? = null

    /** 在相机画面左上角放「相机画像/切换」徽章，左下角放自适应参数胶囊（不吃布局高度，竖屏横屏都不挤） */
    private fun setupCameraChips() {
        if (chipBar != null) return
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), 0, dp(4), dp(2))
        }
        val dark = chip("暗场") { showDarkFrameDialog() }
        val noise = chip("降噪") { showUvcNoise = true }
        val auto = chip("自动选星") { engine.autoSelectStar() }
        val expo = chip(formatExpo()) { showExposureDialog() }
        val gain = chip("增益 ${prefs.astroGain}") { showExposureDialog() }.apply {
            visibility = if (useAstroCam) View.VISIBLE else View.GONE
        }
        val uvcRes = chip("分辨率") { showResolutionQuickPicker() }.apply {
            visibility = if (useUvc) View.VISIBLE else View.GONE
        }
        bar.addView(dark)
        bar.addView(noise)
        bar.addView(auto)
        bar.addView(expo)
        bar.addView(gain)
        bar.addView(uvcRes)
        val lp = android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.BOTTOM or android.view.Gravity.START
        )
        b.previewBox.addView(bar, lp)
        chipBar = bar
        chipDark = dark
        chipNoise = noise
        chipAutoStar = auto
        chipExpo = expo
        chipGain = gain
        chipUvcRes = uvcRes

        // 左上角「当前相机画像 / 一键识别切换」徽章
        val camBadge = chip("选择 / 识别相机 ▾") { showUsbScan() }.apply {
            alpha = 0.94f
        }
        val lpBadge = android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.START
        )
        lpBadge.topMargin = dp(8)
        lpBadge.leftMargin = dp(8)
        b.previewBox.addView(camBadge, lpBadge)
        chipCamBadge = camBadge

        // 「原始画面」按钮：只在用户缩放/拖动过画面之后才出现（恢复时自己再藏起来）
        val reset = chip("⤢ 原始画面") { resetViewTransform() }.apply {
            visibility = View.GONE
            alpha = 0.95f
        }
        val lpReset = android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.END
        )
        lpReset.topMargin = dp(8)
        lpReset.rightMargin = dp(8)
        b.previewBox.addView(reset, lpReset)
        chipResetView = reset
        applyOrientationLayout()
        applyNativeTheme(BeichenThemeState.currentPalette())
    }

    private fun TextView.fitSingleLine(maxSp: Int) {
        maxLines = 1
        includeFontPadding = false
        ellipsize = android.text.TextUtils.TruncateAt.END
        // 上限按系统字号换算，下限按实际空间收缩，避免 200% 下最小字号仍大于按钮。
        val px = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, maxSp.toFloat(), resources.displayMetrics
        ).toInt()
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            this, minOf(dp(10), px - 1), px, 1, android.util.TypedValue.COMPLEX_UNIT_PX
        )
    }

    private fun chip(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(getColor(com.beichen.guider.R.color.text_primary))
        setPadding(dp(6), 0, dp(6), 0)
        gravity = android.view.Gravity.CENTER
        fitSingleLine(12)
        background = getDrawable(com.beichen.guider.R.drawable.bg_chip)
        alpha = 0.92f
        setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.rightMargin = dp(6)
        layoutParams = lp
    }

    /**
     * 暗场设置对话框（PHD2 Dark Library 逻辑）：
     * - 显示当前 master dark 状态与参数匹配情况；
     * - 开关暗场减法；
     * - 盖住镜头后拍 N 帧，中值合成 master dark 并保存；
     * - 清除已有暗场。
     */
    private fun showDarkFrameDialog() {
        if (darkCapturing) {
            val current = darkCaptureJob
            AlertDialog.Builder(this)
                .setTitle("停止暗场采集？")
                .setMessage("保留已完成的暗场，放弃当前未完成档并恢复原曝光。")
                .setPositiveButton("停止采集") { _, _ -> current?.cancel() }
                .setNegativeButton("继续采集", null)
                .showWithMountStop()
            return
        }
        val dm = DarkFrameManager
        val key = FrameHub.latest?.let(::darkKey)
        var master = dm.current()?.takeIf { key != null && it.key.matches(key) }
        val picker = if (useAstroCam && key != null) engine.exposureCamera?.limits?.let {
            DarkExposurePicker(this, key.exposureMs, it)
        } else null
        val slots = TextView(this).apply {
            textSize = 12f
            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
            visibility = View.GONE
        }

        val countInput = EditText(this).apply {
            setText("20")
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            // 点击由应用内数字键盘接管（见 showWithMountStop），不让系统软键盘弹出占满横屏
            isFocusable = false
            isFocusableInTouchMode = false
            isCursorVisible = false
            showSoftInputOnFocus = false
        }
        val status = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
            text = buildDarkStatusText(master, key)
        }
        val defects = TextView(this).apply {
            setText(if (prefs.defectMapEnabled) R.string.defect_menu_enabled else R.string.defect_menu)
            textSize = 14f
            setTextColor(getColor(R.color.accent))
            minimumHeight = dp(44)
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val enableBox = CheckBox(this).apply {
            isChecked = prefs.darkEnabled
            setText(if (prefs.defectMapEnabled) R.string.dark_enable_exclusive else R.string.dark_enable)
            textSize = 13f
            setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            setOnCheckedChangeListener { _, checked ->
                prefs.darkEnabled = checked
                dm.enabled = checked && dm.current() != null
                if (checked) {
                    defects.setText(R.string.defect_menu)
                    setText(R.string.dark_enable)
                }
                refreshExpoChip()
            }
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(status)
            addView(slots)
            addView(defects)
            addView(enableBox)
            if (picker != null) addView(picker.view)
            addView(TextView(this@MainActivity).apply {
                setText(R.string.dark_count)
                textSize = 12f
                setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                setPadding(0, dp(12), 0, 0)
            })
            addView(countInput)
            addView(TextView(this@MainActivity).apply {
                setText(R.string.dark_instructions)
                textSize = 11.5f
                setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                setPadding(0, dp(10), 0, 0)
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("暗场设置（PHD2 Dark Library）")
            .setView(ScrollView(this).apply { addView(container) })
            .setPositiveButton("开始拍摄", null)
            .setNeutralButton("清除暗场", { _, _ ->
                val target = master
                if (target == null || dm.current() !== target) {
                    toast("没有匹配当前设置的暗场")
                    return@setNeutralButton
                }
                if (!darkLibrary.remove(target)) {
                    toast("暗场文件删除失败")
                    return@setNeutralButton
                }
                updateDarkChip()
                toast("已清除当前暗场")
            })
            .setNegativeButton("取消", null)
            .showWithMountStop()
        // 缺陷图模式下，导星线程不会加载主暗场。打开设置时按需查一次，避免重启后误报缺档。
        if (key != null && master == null && prefs.defectMapEnabled) lifecycleScope.launch {
            val clear = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            clear.isEnabled = false
            val found = withContext(Dispatchers.IO) {
                darkLibrary.select(key, prefs.darkEnabled)
                dm.current()?.takeIf { it.key.matches(key) }
            }
            if (dialog.isShowing) {
                master = found
                status.text = buildDarkStatusText(found, key)
                clear.isEnabled = found != null
            }
        }
        defects.setOnClickListener {
            dialog.dismiss()
            DefectMapDialog(this, prefs, darkLibrary, defectMaps,
                current = { FrameHub.latest?.takeIf { FrameHub.isCameraFresh() && !FrameHub.remoteStopped }?.let(::darkKey) },
                idle = { !darkCapturing && !applyingGuideSettings && !server.remoteCaptureActive &&
                    (engine.state == GuideState.IDLE || engine.state == GuideState.ERROR) },
                refresh = { refreshExpoChip() }
            ).show()
        }
        if (picker != null && key != null) lifecycleScope.launch {
            val available = withContext(Dispatchers.IO) { darkLibrary.exposures(key, refresh = true) }
            if (dialog.isShowing && available.isNotEmpty()) {
                slots.text = getString(R.string.dark_slots, available.joinToString(" / ") { GuideExposureOptions.secondsText(it) })
                slots.visibility = View.VISIBLE
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = countInput.text.toString().trim().toIntOrNull()
            if (n == null || n !in 3..60) {
                toast("每档请输入 3–60 张")
                return@setOnClickListener
            }
            val levels = try {
                picker?.plan() ?: listOfNotNull(key?.exposureMs)
            } catch (e: IllegalArgumentException) {
                toast(e.message ?: "曝光档无效")
                return@setOnClickListener
            }
            dialog.dismiss()
            startDarkCapture(n, key, levels)
        }
    }

    private fun buildDarkStatusText(dark: DarkFrameManager.MasterDark?, key: DarkFrameManager.Key?): String {
        if (key == null) return "等待导星相机出图后确认暗场尺寸和位深"
        val bits = if (useAstroCam) astroCam?.format?.description ?: "待确认" else "8 位"
        val scope = if (com.beichen.guider.camera.DarkSource.temporary(key.darkSource))
            "相机无可用序列号，本次连接内有效，重连需重拍" else "档案 · ${key.profile.ifBlank { "默认" }}"
        val setup = "${key.width}×${key.height} · $bits · ${key.exposureMs}ms · 增益 ${key.gain} · bin${key.bin}\n$scope"
        if (dark != null) return "当前暗场匹配（${dark.frameCount} 帧合成）\n$setup"
        val hint = "\n请按当前相机、档案和位深拍摄。旧版未标记来源的暗场不会自动套用。"
        return "当前暗场：无\n$setup$hint"
    }

    private fun startDarkCapture(count: Int, key: DarkFrameManager.Key?, levels: List<Int>) {
        val first = FrameHub.latest
        if (first == null || !FrameHub.isCameraFresh() || FrameHub.remoteStopped) {
            toast("请先连接导星相机，等待新画面")
            return
        }
        if (key == null || key != darkKey(first)) {
            toast("相机参数已变化，请重新打开暗场设置")
            return
        }
        if (darkCapturing || applyingGuideSettings || server.remoteCaptureActive ||
            engine.state != GuideState.IDLE && engine.state != GuideState.ERROR) {
            toast("请先停止导星、校准或远程采集，等待相机空闲")
            return
        }
        val sdk = if (useAstroCam) astroCam else null
        val device = sdk?.currentDevice
        val caps = sdk?.currentCaps
        val gate = FrameHub.frameGate
        if (caps != null && (caps.clampExposureUs(key.exposureMs * 1000L) != key.exposureMs * 1000L ||
                caps.clampGain(key.gain) != key.gain)) {
            toast("当前曝光或增益超出相机范围，请先在相机参数中应用有效值")
            return
        }
        fun sameSession() = sdk == null || sdk.currentDevice === device && sdk.currentCaps === caps &&
            sdk.isRunning && !sdk.recovering && FrameHub.frameGate === sdk
        if (!sameSession() || (levels.any { it != key.exposureMs } && (device == null || caps == null))) {
            toast("相机尚未就绪，请重新打开暗场设置")
            return
        }
        darkCapturing = true
        FrameHub.configureUvc(prefs.uvcDenoise, rawDark = true)
        updateDarkChip()
        val intro = "开始采集 ${levels.size} 档暗场，每档 $count 张。请完全遮光，点进度可停止"
        toast(intro)
        appendLog(intro)
        darkCaptureJob = lifecycleScope.launch {
            var completed = 0
            var restoreFailed = false
            var outcome = "已停止暗场采集"
            try {
                withContext(Dispatchers.IO) {
                    fun active() = sameSession() && FrameHub.frameGate === gate && !FrameHub.remoteStopped &&
                        (engine.state == GuideState.IDLE || engine.state == GuideState.ERROR) &&
                        prefs.exposureMs == key.exposureMs && prefs.astroGain == key.gain &&
                        prefs.binning == key.bin && DeviceStore.currentName(this@MainActivity) == key.profile
                    fun change(ms: Int): Boolean {
                        if (sdk == null || caps == null || device == null) return false
                        return synchronized(sdk) {
                            if (!sameSession() || caps.clampExposureUs(ms * 1000L) != ms * 1000L ||
                                !sdk.updateExposureMs(ms)) return@synchronized false
                            FrameHub.exposureChanged(sdk, ms, FrameHub.expectedFrameGapMs)
                            true
                        }
                    }
                    suspend fun next(after: Long, ms: Int, timeout: Long): FrameHub.Frame {
                        val deadline = android.os.SystemClock.elapsedRealtime() + FrameHub.frameWaitMs(timeout)
                        while (true) {
                            delay(80)
                            check(active()) { "相机已断开或参数改变" }
                            val frame = FrameHub.latest
                            if (frame != null && frame.seq > after) return frame
                            check(android.os.SystemClock.elapsedRealtime() < deadline) { "等待 ${ms} ms 暗场帧超时" }
                        }
                    }
                    captureDarkBatch(cacheDir, key, levels, count, ::active, ::change,
                        latestSeq = { FrameHub.latest?.seq ?: 0L }, nextFrame = ::next,
                        store = { dark ->
                            darkLibrary.store(dark).also { if (it) completed++ }
                        }, restoreFailed = { restoreFailed = true }
                    ) { index, sample ->
                        withContext(Dispatchers.Main) {
                            val label = if (sample == count) "合成中" else "$sample/$count"
                            chipDark?.text = getString(R.string.dark_progress, index + 1, levels.size, label)
                            if (sample == 0) appendLog("暗场第 ${index + 1} 档 · ${levels[index]} ms · $count 张")
                        }
                    }
                    if (!restoreFailed && active()) darkLibrary.select(key, prefs.darkEnabled)
                }
                outcome = "暗场采集完成"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                outcome = "暗场采集失败 · ${e.message}"
            } finally {
                darkCapturing = false
                darkCaptureJob = null
                FrameHub.configureUvc(prefs.uvcDenoise)
                if (restoreFailed) {
                    outcome = "未能确认恢复原曝光，请重新连接相机"
                    if (sdk != null && sdk.currentDevice === device && sdk.currentCaps === caps) {
                        disconnectGuideCamera()
                    }
                }
                if (!isDestroyed) {
                    val message = "$outcome · 已保存 $completed/${levels.size} 档"
                    toast(message)
                    appendLog(message)
                    refreshExpoChip()
                }
            }
        }
    }

    private fun defectStatus(key: DarkFrameManager.Key?): String {
        val map = key?.let(defectMaps::selected) ?: return "缺陷图未匹配"
        return "缺陷图 · 热 ${map.hot.size} · 冷 ${map.cold.size}"
    }

    private fun updateDarkChip() {
        val dm = DarkFrameManager
        val key = FrameHub.latest?.let(::darkKey)
        val matched = key != null && dm.current()?.key?.matches(key) == true
        val label = when {
            darkCapturing -> "暗场…"
            prefs.defectMapEnabled -> if (key != null && defectMaps.selected(key) != null) "缺陷图✓" else "缺陷图不符"
            dm.enabled && matched -> "暗场✓"
            prefs.darkEnabled && key != null -> "暗场不符"
            else -> "暗场"
        }
        if (chipDark?.text != label) chipDark?.text = label
    }

    /**
     * 天文导星相机（ZWO / Player One / ToupTek）走原厂 SDK 真实硬件曝光；
     * UVC 相机（AUSBC 3.2.3）没有曝光接口，仅控制取帧间隔，故文案明确区分「曝光」与「间隔」。
     */
    private fun formatExpo(): String {
        val s = prefs.exposureMs / 1000.0
        val txt = if (s < 0.1) "%.2fs".format(s) else if (s == s.toInt().toDouble()) "%.0fs".format(s) else "%.1fs".format(s)
        return when {
            !useAstroCam -> "间隔 $txt"
            prefs.guideAutoExposure && prefs.guideOutput && prefs.darkEnabled -> "暗场选档 $txt"
            prefs.guideAutoExposure && prefs.guideOutput -> "自动 $txt"
            else -> "曝光 $txt"
        }
    }

    private fun refreshExpoChip() {
        val profile = overlayState.activeCameraProfile
        chipExpo?.text = formatExpo()
        val external = (FrameHub.latest?.uvcSamples ?: 0) > 0
        chipNoise?.visibility = if (!prefs.demoMode && !useAstroCam &&
            (useUvc || external || cam?.isRunning != true)) View.VISIBLE else View.GONE
        if (!darkCapturing) updateDarkChip()
        chipGain?.apply {
            visibility = if (profile.supportsHardwareGain) View.VISIBLE else View.GONE
            text = "增益 ${prefs.astroGain}"
        }
        chipUvcRes?.apply {
            visibility = if (profile.supportsUvcResolution) View.VISIBLE else View.GONE
            text = if (lastActualW > 0 && lastActualH > 0) "${lastActualW}×${lastActualH}" else "分辨率"
        }
    }

    /**
     * 按当前实际生效的导星相机通道计算 UI 画像，并同步驱动：
     * 1) 取景框左上角相机徽章 + 左下角自适应参数胶囊（天文 SDK 显曝光+增益，UVC 显间隔+分辨率）
     * 2) Compose 侧边抽屉与「设置 → 光学」页的动态卡片布局
     */
    private fun syncActiveCameraProfile() {
        val profile = when {
            prefs.demoMode -> ActiveCameraProfile.demo()
            useAstroCam && astroCam?.currentCaps != null -> ActiveCameraProfile.fromAstro(astroCam!!.currentCaps!!)
            // UVC 只有真的出帧才算「已连接」，否则显示「连接中」，杜绝假连接
            useUvc && FrameHub.isCameraFresh() -> ActiveCameraProfile.fromUvc(lastActualW, lastActualH)
            useUvc -> ActiveCameraProfile.uvcConnecting()
            cam?.isRunning == true -> ActiveCameraProfile.fromCamera2(cam?.currentCameraId ?: "0")
            else -> ActiveCameraProfile.none()
        }
        overlayState.activeCameraProfile = profile
        if (::engine.isInitialized) {
            engine.exposureCamera = if (profile.supportsRealExposure) guideExposureCamera() else null
        }
        overlayState.cameraSourceMode = prefs.cameraSourceMode
        chipCamBadge?.text = if (overlayState.cameraConnectProgress.isNotEmpty())
            overlayState.cameraConnectProgress
        else
            profile.viewfinderBadgeText(lastActualW, lastActualH)
        refreshExpoChip()
    }

    /** 绑定当前 SDK 会话。USB 重连、主相机和 UVC 均不能收到上一台设备的调节请求。 */
    private fun guideExposureCamera(): GuideExposureCamera? {
        val camera = astroCam ?: return null
        val caps = camera.currentCaps ?: return null
        val device = camera.currentDevice ?: return null
        val low = ((caps.minExposureUs.coerceIn(1, 30_000_001) + 999) / 1000).toInt().coerceAtLeast(10)
        val high = (caps.maxExposureUs.coerceIn(0, 30_000_000) / 1000).toInt()
        if (low > high) return null
        fun ready() = camera.currentDevice === device && camera.currentCaps === caps &&
            FrameHub.frameGate === camera && camera.isRunning && !camera.recovering &&
            !applyingGuideSettings && !darkCapturing && !overlayState.settingsOpen && !FrameHub.remoteStopped && !prefs.demoMode
        return GuideExposureCamera(low..high, ::ready,
            darkLevels = { frame -> darkLibrary.exposures(darkKey(frame)) },
            filtersTransition = true,
        ) { old, next ->
            val applied = withContext(Dispatchers.IO) {
                val useDark = prefs.darkEnabled
                val key = FrameHub.latest?.let(::darkKey) ?: return@withContext null
                val dark = if (useDark) darkLibrary.prepare(key.copy(exposureMs = next))
                    ?: return@withContext null else null
                synchronized(camera) {
                    if (!ready() || engine.state != GuideState.GUIDING || !prefs.guideAutoExposure ||
                        engine.settling.active || !prefs.guideOutput || prefs.darkEnabled != useDark ||
                        prefs.exposureMs != old || FrameHub.latest?.let(::darkKey) != key ||
                        next !in low..high) return@synchronized null
                    if (!runCatching { camera.updateExposureMs(next) }.getOrDefault(false)) return@synchronized false
                    // 手动修改优先。手动请求会在同一相机锁释放后下发。
                    if (prefs.exposureMs != old) return@synchronized null
                    FrameHub.exposureChanged(camera, next, old)
                    prefs.exposureMs = next
                    if (dark != null) darkLibrary.install(dark, prefs.darkEnabled)
                    true
                }
            }
            if (applied != null) withContext(Dispatchers.Main.immediate) {
                if (camera.currentDevice === device && camera.currentCaps === caps) {
                    if (!applied && prefs.exposureMs == old) prefs.guideAutoExposure = false
                    if (!overlayState.settingsOpen) overlayState.exposureSec = (prefs.exposureMs / 1000.0).toString()
                    refreshExpoChip()
                }
            }
            applied
        }
    }

    /** 重新扫描 USB 设备与系统 Camera2 通道，刷新「相机来源」Compose 面板 */
    private fun refreshCameraScan() {
        overlayState.scannedUsbDevices = UsbScan.scan(this)
        val hasPerm = hasCameraPermission()
        overlayState.hasCameraPerm = hasPerm
        // 外部相机是否可用与相机权限无关：权限没给也能枚举到，只是打开时才需要授权。
        // 这样 UVC 卡片能提示「走系统相机通道免 USB 授权」，而不是误导用户去点注定失败的授权。
        overlayState.externalCamAvailable = ExtCam.external(this).isNotEmpty()
        overlayState.scannedSystemCams = if (hasPerm) ExtCam.list(this) else emptyList()
        overlayState.cameraSourceMode = prefs.cameraSourceMode
        overlayState.cameraScanRevision++
        syncActiveCameraProfile()
    }

    /** 断开当前导星相机（不退出演示模式以外的其他模块，保持赤道仪与单反连接） */
    private fun disconnectGuideCamera() {
        darkCaptureJob?.cancel()
        if (!useUvc) stopAndClearGuide()
        cancelGuideConnection()
        oneTapWatchJob?.cancel()
        overlayState.cameraConnectProgress = ""
        astroCam?.close()
        useAstroCam = false
        useUvc = false
        cam?.closeSession()
        if (prefs.demoMode) {
            prefs.demoMode = false
            applyDemoMode(autoOpen = false)
        }
        runCatching { FrameHub.reset() }
        clearLivePreview()
        b.uvcHost.visibility = View.GONE
        b.cameraHost.visibility = View.GONE
        syncActiveCameraProfile()
        updateCameraHint()
        appendLog("已断开当前导星相机")
    }

    // ------------------------------------------------------------------ 画面缩放/拖动

    /**
     * 把叠加层的缩放/平移同步到画面视图上。
     *
     * pivot 固定为 (0,0)、先缩放再平移，跟 [com.beichen.guider.guide.ViewTransform] 的公式
     * 「(fit.left + fx*sx) * scale + tx」完全一致 —— 所以星点圈和画面永远对得上。
     */
    private fun applyViewTransform() {
        val t = b.overlay.transform
        val views = listOfNotNull<View>(b.liveFrame, demoImage, b.uvcHost)
        for (v in views) {
            v.pivotX = 0f
            v.pivotY = 0f
            v.scaleX = t.scale
            v.scaleY = t.scale
            v.translationX = t.tx
            v.translationY = t.ty
        }
        chipResetView?.let { reset ->
            val mode = if (t.isIdentity) View.GONE else View.VISIBLE
            if (reset.visibility != mode) {
                reset.visibility = mode
                applyOrientationLayout()
            }
        }
    }

    private fun resetViewTransform() {
        b.overlay.resetView()
        applyViewTransform()
        appendLog("画面已恢复原始比例（1:1 居中）")
    }

    /** 按 SDK 分项确认，失败时保留上一次的曝光、帧间隔及暗场匹配条件。 */
    private fun applyGuideSettings(ms: Int?, gain: Int?, bin: Int? = null, manual: Boolean = false) {
        val camera = astroCam ?: return
        val device = camera.currentDevice ?: return
        val caps = camera.currentCaps ?: return
        if (applyingGuideSettings || darkCapturing) {
            toast("相机忙，请稍后再设置曝光和增益")
            return
        }
        applyingGuideSettings = true
        lifecycleScope.launch {
            try {
                val failed = withContext(Dispatchers.IO) {
                    synchronized(camera) {
                        if (camera.currentDevice !== device || camera.currentCaps !== caps || darkCapturing)
                            return@synchronized listOf("相机状态已变化")
                        val rejected = mutableListOf<String>()
                        val previousMs = prefs.exposureMs
                        val previousGain = prefs.astroGain
                        val previousBin = prefs.binning
                        if (ms != null) {
                            if (caps.clampExposureUs(ms * 1000L) == ms * 1000L &&
                                runCatching { camera.updateExposureMs(ms) }.getOrDefault(false)) {
                                if (manual) prefs.guideAutoExposure = false
                                prefs.exposureMs = ms
                            } else rejected.add("曝光")
                        }
                        if (gain != null) {
                            if (runCatching { camera.updateGain(gain) }.getOrDefault(false)) prefs.astroGain = gain
                            else rejected.add("增益")
                        }
                        if (bin != null) {
                            if (runCatching { camera.updateBin(bin) }.getOrDefault(false)) prefs.binning = bin
                            else rejected.add("Bin")
                        }
                        if (previousMs != prefs.exposureMs || previousGain != prefs.astroGain || previousBin != prefs.binning) {
                            FrameHub.exposureChanged(camera, prefs.exposureMs, previousMs)
                        }
                        rejected
                    }
                }
                if (camera.currentDevice !== device || camera.currentCaps !== caps) return@launch
                if (bin != null) DeviceStore.syncCurrent(this@MainActivity, prefs)
                refreshExpoChip()
                updateGuideInfo()
                if (failed.isEmpty()) {
                    appendLog("天文相机参数更新：曝光 ${prefs.exposureMs} ms，增益 ${prefs.astroGain}")
                } else {
                    val msg = "相机未确认${failed.joinToString("、")}，对应参数保留原值"
                    appendLog(msg)
                    toast(msg)
                }
            } finally {
                applyingGuideSettings = false
            }
        }
    }

    private fun showExposureDialog() {
        val curSec = prefs.exposureMs / 1000.0
        val astroCaps = if (useAstroCam) astroCam?.currentCaps else null
        if (astroCaps != null) {
            val expInput = EditText(this).apply {
                setText(GuideExposureOptions.secondsText(prefs.exposureMs))
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            }
            val curGain = astroCaps.clampGain(prefs.astroGain)
            val gainInput = EditText(this).apply {
                setText(curGain.toString())
                inputType = InputType.TYPE_CLASS_NUMBER
                setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            }
            val minExpSec = (astroCaps.minExposureUs / 1_000_000.0).coerceAtLeast(0.01)
            val maxExpSec = (astroCaps.maxExposureUs / 1_000_000.0).coerceAtMost(30.0)
            val format = astroCam?.format
            val targetDevice = astroCam?.currentDevice
            val key = FrameHub.latest?.let(::darkKey)
            val darkMatched = key != null && DarkFrameManager.current()?.key?.matches(key) == true
            val oldMode = prefs.guideDepthMode
            val bitGroup = if (astroCaps.supportsWide) android.widget.RadioGroup(this).apply {
                orientation = LinearLayout.HORIZONTAL
                DepthMode.entries.forEach { mode ->
                    val button = android.widget.RadioButton(this@MainActivity).apply {
                        id = View.generateViewId()
                        tag = mode
                        text = mode.label
                        textSize = 12f
                        setTextColor(getColor(com.beichen.guider.R.color.text_primary))
                    }
                    addView(button)
                    if (mode == oldMode) check(button.id)
                }
            } else null
            AlertDialog.Builder(this)
                .setTitle("天文相机参数（${astroCaps.vendor.shortTag} ${astroCaps.modelName}）")
                .setView(ScrollView(this).apply {
                    addView(android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(20), dp(10), dp(20), 0)
                        addView(TextView(this@MainActivity).apply {
                            val note = if (prefs.guideAutoExposure) " · 应用后切换为手动" else ""
                            text = "真实硬件曝光（秒，%.2f–%.1f）%s".format(minExpSec, maxExpSec, note)
                            textSize = 12f
                            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                        })
                        addView(expInput)
                        addView(TextView(this@MainActivity).apply {
                            text = "硬件增益 Gain（${astroCaps.minGain}–${astroCaps.maxGain}）"
                            textSize = 12f
                            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                            setPadding(0, dp(10), 0, 0)
                        })
                        addView(gainInput)
                        addView(TextView(this@MainActivity).apply {
                            val maximum = astroCaps.sensorBitDepth.takeIf { it > 0 }?.let { "$it 位" } ?: "未知"
                            text = buildString {
                                append("${astroCaps.sensorWidth}×${astroCaps.sensorHeight} · %.2f µm · ".format(astroCaps.pixelSizeUm))
                                append(if (astroCaps.isColor) "彩色" else "单色")
                                appendLine(" · 标称位深 $maximum")
                                appendLine("当前输出  ${format?.description ?: "待确认"}")
                                append("导星计算  16 位 · 预览 8 位 · ")
                                if (prefs.defectMapEnabled) append(defectStatus(key))
                                else append("暗场${if (darkMatched) "匹配" else "未匹配"}")
                            }
                            textSize = 10.5f
                            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                            setPadding(0, dp(8), 0, 0)
                        })
                        if (bitGroup != null) {
                            addView(TextView(this@MainActivity).apply {
                                text = "采集位深（切换会自动重连相机）"
                                textSize = 11f
                                setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                                setPadding(0, dp(10), 0, 0)
                            })
                            addView(bitGroup)
                            addView(TextView(this@MainActivity).apply {
                                text = "自动根据画幅和曝光估算传输量。高位深优先保留暗星细节。切换后请检查暗场匹配。"
                                textSize = 10f
                                setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
                                setPadding(0, dp(2), 0, 0)
                            })
                        }
                    })
                })
                .setPositiveButton("立即生效") { _, _ ->
                    val sec = (expInput.text.toString().toDoubleOrNull()?.takeIf { it.isFinite() } ?: curSec)
                        .coerceIn(minExpSec, maxExpSec)
                    val ms = GuideExposureOptions.milliseconds(sec)
                    val g = astroCaps.clampGain(gainInput.text.toString().toIntOrNull() ?: curGain)
                    val selected = bitGroup?.findViewById<View>(bitGroup.checkedRadioButtonId)?.tag as? DepthMode ?: oldMode
                    if (targetDevice == null || astroCam?.currentDevice !== targetDevice || astroCam?.currentCaps !== astroCaps) {
                        toast("相机已变化，请重新打开参数")
                        return@setPositiveButton
                    }
                    if (selected != oldMode && (darkCapturing || roles.busy ||
                        (engine.state != GuideState.IDLE && engine.state != GuideState.ERROR))) {
                        toast("请先停止导星、校准或暗场采集，再切换位深")
                        return@setPositiveButton
                    }
                    if (selected != oldMode) {
                        // 切换位深会重开设备，下面是新会话的启动参数。
                        prefs.guideAutoExposure = false
                        prefs.exposureMs = ms
                        prefs.astroGain = g
                        FrameHub.configureGap(ms)
                        FrameHub.expectedFrameGapMs = ms
                        prefs.guideDepthMode = selected
                        val cand = AstroDeviceCandidate(targetDevice, astroCaps.vendor, targetDevice.vendorId,
                            targetDevice.productId, astroCaps.modelName)
                        appendLog("采集位深改为${selected.label}，正在重连相机…")
                        toast("正在应用${selected.label}模式，请检查暗场匹配")
                        disconnectGuideCamera()
                        lifecycleScope.launch { openAstroGuide(cand) }
                        return@setPositiveButton
                    }
                    applyGuideSettings(ms, g, manual = true)
                }
                .setNegativeButton("取消", null)
                .showWithMountStop()
            return
        }
        showNumberPad(ConsoleNumber(
            "取帧间隔（0.1–30 秒）", curSec.toString().removeSuffix(".0"), signed = false, decimal = true,
        ) { value ->
            val sec = value.toDoubleOrNull()?.takeIf { it in 0.1..30.0 }
            if (sec == null) {
                toast("间隔应为 0.1–30 秒，已保留原设置")
            } else {
                val ms = (sec * 1000).toInt()
                prefs.exposureMs = ms
                FrameHub.configureGap(ms)
                refreshExpoChip()
                updateGuideInfo()
                appendLog("取帧间隔改为 %.1f 秒".format(sec))
            }
        })
    }

    // ------------------------------------------------------------------ 演示模式
    /** 演示用的预览图（合成星场），叠在 previewBox 最下层，靶心/星点仍由 OverlayView 画 */
    private var demoImage: android.widget.ImageView? = null

    // ------------------------------------------------------------------ 我们的相机画面（跟着曝光换图）

    /** 画帧的线程：1920×1080 一帧转灰度要几十毫秒，不能塞在相机回调线程里 */
    private val frameRenderExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var livePreviewGeneration = 0L

    private fun clearLivePreview() {
        livePreviewGeneration++
        FrameHub.onNewFrame = null
        FrameHub.onPreviewOnly = null
        b.liveFrameLayer.visibility = View.GONE
        b.liveFrame.setImageDrawable(null)
    }

    /**
     * 把 AUSBC 的实时预览盖掉，改画 FrameHub 真正交出去的那一帧。
     *
     * 之前的问题：UVC 预览是相机直出流，30fps 一直滚，曝光设 5 秒它照样滚 ——
     * 用户看到的是「设置没生效」。现在画面跟导星用的帧同一个节奏：
     * FrameHub 每 100–250ms 出一帧，显示层再按 exposureMs 节流一次。
     */
    private fun installLivePreview() {
        clearLivePreview()
        if (prefs.demoMode) return
        val generation = livePreviewGeneration
        var lastMs = 0L
        FrameHub.onNewFrame = preview@{ f ->
            if (!activityStarted) return@preview
            // 原厂相机已经按硬件曝光出帧；其余相机按设置的间隔更新显示。
            val gap = if (useAstroCam) 50L else prefs.exposureMs.toLong()
            val now = android.os.SystemClock.elapsedRealtime()
            if (PhoneThermals.current.allowPreview(lastMs, now, gap)) {
                lastMs = now
                renderLiveFrame(f, generation)
            }
        }
        FrameHub.onPreviewOnly = FrameHub.onNewFrame
    }

    private fun renderLiveFrame(f: FrameHub.Frame, generation: Long) {
        frameRenderExec.execute {
            val bmp = try {
                com.beichen.guider.camera.FrameRender.toBitmap(f, if (f.uvcSamples > 0) prefs.uvcWhitePoint else 0)
            } catch (_: Throwable) {
                return@execute
            }
            runOnUiThread {
                // 切换来源或断开后，上一轮异步转换的图像不可重新盖到新画面上。
                if (generation != livePreviewGeneration || isDestroyed) return@runOnUiThread
                b.liveFrame.setImageBitmap(bmp)
                if (!darkCapturing) updateDarkChip()
                if (f.uvcSamples > 0 && (!overlayState.activeCameraProfile.isConnected || chipNoise?.visibility != View.VISIBLE)) {
                    syncActiveCameraProfile()
                }
                if (b.liveFrameLayer.visibility != View.VISIBLE) {
                    b.liveFrameLayer.visibility = View.VISIBLE
                    b.tvCameraHint.visibility = View.GONE
                }
            }
        }
    }

    /**
     * 演示模式：不接相机、不接赤道仪，用合成的星场 + 模拟赤道仪把整套流程跑起来。
     * 画面走的是和 UVC 完全相同的入口（FrameHub），所以检星、星点图、散点图、曲线都是真代码在算。
     */
    private fun applyDemoMode(autoOpen: Boolean = true) {
        val on = prefs.demoMode
        // 先结束模拟任务和出帧，避免引导把残留的星场当作已连接的导星相机。
        if (!on && DemoHarness.running) {
            if (engine.state != GuideState.IDLE) engine.stop()
            DemoHarness.stop()
            FrameHub.reset()
            engine.clearStars()
            updateStars(emptyList(), null)
        }
        Core.client.demoMode = on
        if (on) {
            useUvc = false
            cancelGuideConnection()
            astroCam?.close()
            useAstroCam = false
            refreshExpoChip()
            cam?.closeSession()
            b.cameraHost.visibility = View.GONE
            b.uvcHost.visibility = View.GONE
            b.tvCameraHint.visibility = View.GONE
            // 演示模式用 DemoHarness 自己画的位图，不接管 FrameHub 的帧回调
            clearLivePreview()

            val iv = demoImage ?: android.widget.ImageView(this).apply {
                // FIT_CENTER：完整显示画面、绝不裁切星点；四周可能留黑边属正常。
                // 与 ViewTransform.fit() 的 FIT_CENTER 映射一致，准星圈不错位。
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(android.graphics.Color.BLACK)
            }.also {
                b.previewBox.addView(it, 0, android.view.ViewGroup.LayoutParams(-1, -1))
                demoImage = it
            }
            iv.visibility = View.VISIBLE

            // 速率换算成「1ms 脉冲走多少像素」，模拟赤道仪按这个挪星点
            val pxPerMs = prefs.guideArcsecPerMs / max(0.1, prefs.pixelScale)
            DemoHarness.setMotion(pxPerMs, prefs.pulseRateX)
            DemoHarness.reset()
            DemoHarness.start(lifecycleScope) { bmp ->
                demoImage?.setImageBitmap(bmp)
                if (!darkCapturing) updateDarkChip()
                b.tvCameraHint.visibility = View.GONE
            }

            b.tvLinkStatus.text = "演示模式"
            b.tvLinkStatus.setTextColor(BeichenThemeState.currentPalette().accent.toAndroidInt())
            appendLog("演示模式：合成星场（640×480）+ 模拟赤道仪，校准和导星都能直接点")
            appendLog("这是假星星、假赤道仪：用来熟悉流程和看曲线，别拿它当精度依据")
        } else {
            DemoHarness.reset()
            demoImage?.visibility = View.GONE
            b.tvLinkStatus.text = if (Core.client.connected) Core.activeLinkName else "未连接"
            b.tvLinkStatus.setTextColor(
                if (Core.client.connected) BeichenThemeState.currentPalette().accent.toAndroidInt()
                else BeichenThemeState.currentPalette().textSecondary.toAndroidInt()
            )
            appendLog("演示模式已关")
            b.cameraHost.post { if (autoOpen) autoOpenCamera() }
            installLivePreview()
        }
        syncActiveCameraProfile()
        updateCameraHint()
        updateButtons()
    }

    // One decision per physical attachment, shared by scans, intents and USB permission callbacks.
    private data class UsbCamera(
        val device: UsbDevice, val productName: String, val astro: AstroDeviceCandidate? = null,
    ) {
        constructor(candidate: AstroDeviceCandidate) : this(candidate.device, candidate.productName, candidate)
    }

    private val roles = AstroRoles<UsbCamera> { it.device.deviceId }
    private var roleDialog by mutableStateOf<UsbCamera?>(null)
    internal var mainUvc by mutableStateOf<UvcMainSession?>(null)
        private set
    internal var mainAstro by mutableStateOf<MainAstroSession<AstroDeviceCandidate>?>(null)
        private set
    private var roleJob: kotlinx.coroutines.Job? = null
    private var requestedRole: AstroRole? = null
    private var deniedDevice: Int? = null
    private var bootingQhy = false

    private fun discoverUsbCameras() {
        if (tributeSplashDialog != null || isFinishing || isDestroyed) return
        val cameras = astroCam?.scanCandidates().orEmpty()
        for (camera in cameras) {
            if (bootingQhy && camera.vendor == AstroVendor.QHY && camera.pid == Qhy5Protocol.READY) continue
            roles.offer(UsbCamera(camera))
        }
        for (info in UsbScan.scan(this)) {
            if (info.uvcCamera && !isPtpCameraDevice(info.device)) {
                roles.offer(UsbCamera(info.device, info.product ?: "UVC 相机"))
            }
        }
        if (roles.next != null) endTour()
        roleDialog = roles.next
    }

    private fun onCameraPluggedIn() {
        // Give UsbManager time to publish the device, including cold-start attach intents.
        b.cameraHost.postDelayed({ discoverUsbCameras() }, 500)
    }

    internal fun chooseAstro(candidate: AstroDeviceCandidate) = chooseCamera(UsbCamera(candidate))

    private fun chooseUvc(device: UsbDevice) {
        val info = UsbScan.scan(this).firstOrNull { it.device.deviceId == device.deviceId }
        if (info == null || !info.uvcCamera || isPtpCameraDevice(device)) {
            toast("未找到该设备的 UVC 视频接口")
            return
        }
        chooseCamera(UsbCamera(device, info.product ?: "UVC 相机"))
    }

    internal fun selectUvcDevice(id: Int? = null) {
        val devices = UsbScan.scan(this).filter { it.uvcCamera && (id == null || it.device.deviceId == id) }
        when (devices.size) {
            0 -> toast("未检测到 UVC 相机，请检查 OTG 和供电")
            1 -> chooseUvc(devices.single().device)
            else -> showUsbScan()
        }
    }

    private fun chooseCamera(candidate: UsbCamera) {
        overlayState.cameraSourceOpen = false
        overlayState.cameraConnectProgress = ""
        roles.offer(candidate, manual = true)
        roleDialog = roles.next
    }

    internal fun releaseMainAstro() {
        mainAstro?.stop()
        mainAstro = null
    }

    private fun mainUvcFragment() =
        supportFragmentManager.findFragmentByTag(UvcFragment.MAIN_TAG) as? UvcFragment

    internal fun releaseMainUvc() {
        val session = mainUvc ?: return
        mainUvcFragment()?.bindMain(null)
        mainUvc = null
        session.close()
    }

    internal fun openMainUvc(deviceId: Int, name: String) {
        if (mainUvc?.deviceId == deviceId) {
            retryMainUvc()
            return
        }
        val fragment = mainUvcFragment() ?: UvcFragment().also {
            supportFragmentManager.beginTransaction().add(it, UvcFragment.MAIN_TAG).commitNow()
        }
        val session = UvcMainSession(applicationContext, deviceId, name) { message ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    appendLog(message)
                    if (mainUvc?.deviceId != deviceId || activeTab != BeichenTab.DSLR) toast(message)
                }
            }
        }
        mainUvc = session
        fragment.bindMain(session)
    }

    internal fun retryMainUvc() {
        mainUvcFragment()?.retryPreview(userInitiated = true)
    }

    internal fun setMainUvcSize(width: Int, height: Int) {
        if (mainUvc?.state?.value?.busy == false) mainUvcFragment()?.applyConfig(width, height, UvcFormats.AUTO)
    }

    private fun externalCameraInUse() = cam?.currentCameraId?.let { id ->
        ExtCam.external(this).any { it.id == id }
    } == true

    private fun roleConflict(target: UsbCamera, role: AstroRole): String? {
        if (motorFocus.busy) return "请先停止电动调焦"
        val main = mainAstro
        val guide = astroCam?.currentDevice
        val id = target.device.deviceId
        val dslr = tabFragment(BeichenTab.DSLR) as? DslrControlFragment
        if (role == AstroRole.MAIN && (dslr?.mainCameraInUse == true)) {
            return "请先停止拍摄并断开当前单反"
        }
        if (main?.busy == true && (role == AstroRole.MAIN || main.target.device.deviceId == id)) {
            return "请先停止主相机预览或拍摄"
        }
        val uvc = mainUvc
        if (uvc != null && role == AstroRole.MAIN && (uvc.deviceId != id || target.astro != null)) {
            return "请先断开当前 UVC 主相机"
        }
        if (uvc?.deviceId == id && uvc.state.value.busy) return "请先结束当前拍摄"
        if (target.astro == null && role == AstroRole.MAIN && externalCameraInUse()) {
            return "请先断开 Camera2 外部相机"
        }
        if ((role == AstroRole.GUIDE || guide?.deviceId == id || guideUvcId == id) &&
            (engine.state != GuideState.IDLE && engine.state != GuideState.ERROR || darkCapturing)) return "请先停止导星、校准或暗场采集"
        if (role == AstroRole.MAIN && main != null && (main.target.device.deviceId != id || target.astro == null)) {
            return "请先在主相机页断开当前天文相机"
        }
        if (role == AstroRole.GUIDE && ((guide != null && guide.deviceId != id) || (guideUvcId != null && guideUvcId != id))) {
            return "请先断开当前导星相机"
        }
        return null
    }

    private fun decideCamera(target: UsbCamera, role: AstroRole?) {
        if (!roles.begin(target)) return
        overlayState.developer?.usb(when (role) {
            AstroRole.GUIDE -> "guide"
            AstroRole.MAIN -> "main"
            null -> "cancel"
        }, target.device)
        roleDialog = null
        if (role == null) {
            roles.finish()
            roleDialog = roles.next
            return
        }
        requestedRole = role
        roleJob = lifecycleScope.launch {
            try {
                roleConflict(target, role)?.let { error(it) }
                awaitCameraPermission(target)
                val candidate = target.astro
                val approved = if (candidate?.vendor == AstroVendor.QHY && candidate.pid == Qhy5Protocol.BOOT) {
                    UsbCamera(bootQhyCamera(candidate)).also {
                        roles.reenumerated(it)
                        awaitCameraPermission(it)
                    }
                } else target
                roleConflict(approved, role)?.let { error(it) }
                val id = approved.device.deviceId
                val astro = approved.astro
                if (role == AstroRole.MAIN) {
                    if (astroCam?.currentDevice?.deviceId == id || guideUvcId == id) {
                        disconnectGuideCamera()
                        uvcFragment()?.awaitRelease()
                    }
                    if (astro == null) openMainUvc(id, approved.productName)
                    else if (mainAstro?.target?.device?.deviceId != id) {
                        mainAstro = MainAstroSession(astro, approved.productName, ::captureMain)
                    }
                    appendLog("主相机 · ${approved.productName}（USB #$id）")
                    selectTab(BeichenTab.DSLR)
                } else {
                    if (mainAstro?.target?.device?.deviceId == id) releaseMainAstro()
                    if (mainUvc?.deviceId == id) {
                        releaseMainUvc()
                        mainUvcFragment()?.awaitRelease()
                    }
                    selectTab(BeichenTab.GUIDER)
                    if (astro == null) {
                        useUvcPreview(id)
                        startUvcWaitForFrame()
                    } else if (astroCam?.currentDevice?.deviceId != id || astroCam?.isRunning != true) {
                        openAstroGuide(astro)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "连接相机失败"
                appendLog(message)
                toast(message)
            } finally {
                requestedRole = null
                roles.finish()
                roleDialog = roles.next
                if (!isDestroyed && !isFinishing && !roles.busy && role == AstroRole.MAIN &&
                    !prefs.demoMode && !useUvc && !useAstroCam && cam?.isRunning != true) autoOpenCamera()
            }
        }
    }

    private var uvcPermission: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    /** 只等待所选设备授权，不能拿集线器上的其他已授权相机代替。 */
    private suspend fun awaitCameraPermission(target: UsbCamera) {
        usbPermissionJob?.cancel()
        val dev = target.device
        val expected = UsbPermissionTarget(dev)
        check(UsbScan.currentDevice(this, expected) != null) { "相机已拔出" }
        if (target.astro == null && android.os.Build.VERSION.SDK_INT >= 28 && !hasCameraPermission()) {
            val permission = kotlinx.coroutines.CompletableDeferred<Boolean>()
            uvcPermission = permission
            try {
                requestCameraPermission()
                check(permission.await()) { "连接 UVC 需要允许相机权限，请在相机来源重试" }
            } finally {
                uvcPermission = null
            }
        }
        if (UsbScan.hasPermission(this, dev)) return
        deniedDevice = null
        overlayState.developer?.usb("request", dev)
        appendLog("请允许 ${target.productName} 的 USB 授权")
        repeat(2) { attempt ->
            lifecycle.withResumed { check(UsbScan.currentDevice(this, expected) != null) { "相机已拔出" } }
            check(deniedDevice != dev.deviceId) { "相机 USB 授权被拒绝，可从相机来源重试" }
            if (UsbScan.hasPermission(this, dev)) return
            val sent = if (attempt == 0) UsbScan.requestPermission(this, dev) else
                UsbScan.requestPermissionViaActivity(this, dev, MainActivity::class.java)
            if (sent) repeat(40) {
                check(deniedDevice != dev.deviceId) { "相机 USB 授权被拒绝，可从相机来源重试" }
                val current = checkNotNull(UsbScan.currentDevice(this, expected)) { "相机已拔出" }
                if (UsbScan.hasPermission(this, current)) return
                delay(250)
            }
        }
        error("未获得相机 USB 授权，请从相机来源重试")
    }

    private fun handleCameraPermission(intent: Intent) {
        val dev = UsbScan.permissionDevice(this, intent) ?: return
        val granted = UsbScan.hasPermission(this, dev)
        appendLog(if (granted) "USB 授权已允许" else "USB 授权被拒绝")
        if (overlayState.cameraSourceOpen) refreshCameraScan()
        overlayState.developer?.usb("permission", dev, granted)
        if (!granted && (roles.active?.device?.deviceId == dev.deviceId || usbPermissionJob?.isActive == true)) {
            deniedDevice = dev.deviceId
        }
        if (roles.known(dev.deviceId) || AstroVendorRegistry.isSupportedAstroCamera(dev)) {
            return
        }
        if (granted) afterUsbGranted() else showUsbPermissionHint()
    }

    private fun cancelGuideConnection() {
        if (requestedRole == AstroRole.GUIDE) roleJob?.cancel()
    }

    private suspend fun bootQhyCamera(candidate: AstroDeviceCandidate): AstroDeviceCandidate {
        bootingQhy = true
        val existing = astroCam?.scanCandidates().orEmpty().map { it.device.deviceId }.toSet()
        appendLog("QHY 加载临时固件，若弹出第二次授权请允许")
        return try {
            withContext(Dispatchers.IO) {
                loadQhyFirmware(applicationContext, candidate.device)
                repeat(40) {
                    delay(250)
                    astroCam?.scanCandidates()?.firstOrNull {
                        it.vendor == AstroVendor.QHY && it.pid == Qhy5Protocol.READY && it.device.deviceId !in existing
                    }?.let { return@withContext it }
                }
                error("QHY 加载固件后未重新连接，请检查供电并重新插拔")
            }
        } finally { bootingQhy = false }
    }

    private suspend fun openAstroGuide(candidate: AstroDeviceCandidate) {
        if (prefs.demoMode) {
            prefs.demoMode = false
            applyDemoMode(autoOpen = false)
        }
        val qhy = candidate.vendor == AstroVendor.QHY
        if (!useUvc) stopAndClearGuide()
        useUvc = false
        cam?.closeSession()
        b.cameraHost.visibility = View.GONE
        b.uvcHost.visibility = View.GONE
        installLivePreview()
        FrameHub.resetStats()
        FrameHub.configureGap(prefs.exposureMs)
        FrameHub.expectedFrameGapMs = prefs.exposureMs
        if (qhy || candidate.vendor == AstroVendor.TOUPTEK) {
            useAstroCam = false
            FrameHub.reset()
            FrameHub.lastError = null
        }
        appendLog("正在连接 ${candidate.vendor.displayName}（${candidate.productName}）…")
        toast("正在连接 ${candidate.vendor.shortTag} 相机…")
        val ok = withContext(Dispatchers.IO) {
            astroCam?.openAndStart(candidate, prefs.exposureMs, prefs.astroGain, prefs.binning) == true
        }
        if (ok) watchCameraUntilFrame("${candidate.vendor.shortTag} 相机")
        else toast(if (qhy) FrameHub.lastError ?: "QHY 连接失败，详见日志"
            else "连接 ${candidate.vendor.shortTag} 相机失败，详见日志")
    }

    private fun autoOpenCamera() {
        discoverUsbCameras()
        if (useUvc || useAstroCam || roles.busy || astroCam?.isRunning == true) return
        val mode = CameraSourceMode.fromId(prefs.cameraSourceMode)
        // USB 相机必须先选择用途。取消、选择主相机后，不能再从 Camera2 自动打开同一设备。
        if (mainUvc == null && UsbScan.scan(this).none { it.uvcCamera } &&
            mode in listOf(CameraSourceMode.AUTO, CameraSourceMode.CAMERA2) && hasCameraPermission()
        ) {
            ExtCam.external(this).firstOrNull()?.let { cam?.open(it.id) }
        }
        syncActiveCameraProfile()
    }

    private fun openCam(id: String) {
        if (mainUvc != null && ExtCam.external(this).any { it.id == id }) {
            toast("请先断开 UVC 主相机，再使用 Camera2 外部相机")
            overlayState.cameraConnectProgress = ""
            return
        }
        // 演示模式会往 FrameHub 塞合成帧：真相机一开，画面上是真星场，SNR/星点却还是假数据。
        // 所以开真相机必须先把演示模式关掉（不然用户会以为"真机也能测出 12 颗星"）。
        if (prefs.demoMode) {
            prefs.demoMode = false
            applyDemoMode(autoOpen = false)
            appendLog("打开真相机，演示模式已自动关闭")
        }
        // 换相机源时旧星点/SNR 是上一路画面的，不清掉会显示「星点 9/9、检出 0 颗」这种自相矛盾的状态
        cancelGuideConnection()
        if (!useUvc) stopAndClearGuide()
        astroCam?.close()
        useAstroCam = false
        appendLog("打开相机 $id")
        useUvc = false
        b.uvcHost.visibility = View.GONE
        b.cameraHost.visibility = View.VISIBLE
        cam?.open(id)
        installLivePreview()
        syncActiveCameraProfile()
    }

    /** 角色选择和权限核验完成后，只打开用户选中的设备。 */
    internal fun useUvcPreview(deviceId: Int? = null) {
        if (useUvc && !prefs.demoMode && engine.state != GuideState.IDLE && engine.state != GuideState.ERROR) {
            uvcFragment()?.retryPreview()
            return
        }
        if (prefs.demoMode) {
            prefs.demoMode = false
            applyDemoMode(autoOpen = false)
            appendLog("切换到 UVC 相机，演示模式已自动关闭")
        }
        stopAndClearGuide()
        astroCam?.close()
        useAstroCam = false
        cam?.closeSession()
        guideUvcId = deviceId
        useUvc = true
        b.cameraHost.visibility = View.GONE
        b.uvcHost.visibility = View.VISIBLE
        installLivePreview()
        syncActiveCameraProfile()
        appendLog("改用 USB 相机（UVC）出画面，等一两秒")
        toast("等一两秒，UVC 画面就出来")
        // 仅当用户真正使用 UVC 相机且尚未配置过设备档案时，才温和提示配置导星镜焦距与像元
        if (ActiveCameraProfile.shouldPromptUvcDeviceWizard(
                driverType = CameraDriverType.UVC,
                wizardDone = DeviceStore.wizardDone(this),
                hasSavedProfiles = DeviceStore.all(this).isNotEmpty(),
            )
        ) {
            maybeShowDeviceWizard()
        }
        // 选中 UVC 后由现有 Fragment 打开已授权的设备，只有页面丢失时才需要重建。
        // 旧逻辑「没出帧就重建」会在授权弹窗还没点确定时把旧 Fragment/旧 Monitor 销毁重建，
        // 授权广播和重开交错，是连接瞬间闪退的来源之一。
        if (uvcFragment() == null) rebuildUvcFragment()
        if (uvcFragment() == null) {
            // 重建把页面弄丢了（极少数 ROM 上 replace 容器会失败）→ 退回系统相机通道，别把画面彻底搞没
            appendLog("UVC 页面没挂上，先退回系统相机通道")
            useUvc = false
            b.uvcHost.visibility = View.GONE
            b.cameraHost.visibility = View.VISIBLE
            autoOpenCamera()
            syncActiveCameraProfile()
            updateCameraHint()
            return
        }
        uvcFragment()?.retryPreview()
        updateCameraHint()
    }

    /** 仅在本次 UVC 流连续出帧、偏好已确认后同步设备档案，不再延时回写旧尺寸。 */
    private fun onActualFrameSize(w: Int, h: Int) {
        if (!useUvc || prefs.demoMode || isDestroyed) return
        if (prefs.calibrationRecord.isNotEmpty() &&
            prefs.calibrationRecord.substringBefore(',') != prefs.calibrationFingerprint()
        ) {
            engine.clearCalibration()
            appendLog("分辨率已改变，下次导星需要重新校准")
        }
        lastActualW = w
        lastActualH = h
        overlayState.camActualSize = w to h
        overlayState.camSelW = prefs.camWidth
        overlayState.camSelH = prefs.camHeight
        overlayState.camFormat = prefs.uvcFormat
        overlayState.camSupportedSizes = uvcFragment()?.supportedSizes().orEmpty()
        camResBtn?.text = camResBtnText()
        if (engine.state == GuideState.IDLE) updateGuideInfo()
        syncActiveCameraProfile()
        DeviceStore.syncCurrent(this, prefs)
    }

    /** 参数页「相机分辨率」按钮上那行字：设置值 + 实际出帧值 */
    private fun camResBtnText(): String {
        val actual = lastActualW to lastActualH
        val actualTag = if (actual.first > 0 && actual != (prefs.camWidth to prefs.camHeight))
            "　实际 ${actual.first}×${actual.second}" else ""
        return if (prefs.camWidth <= 0 || prefs.camHeight <= 0)
            "自动（≤640×480）$actualTag" else "${prefs.camWidth}×${prefs.camHeight}$actualTag"
    }

    /** 实际出帧尺寸（由 UvcFragment 的帧尺寸回调刷新） */
    private var lastActualW = 0
    private var lastActualH = 0

    /**
     * 界面自适应缩放：1.0 是设计尺寸。屏幕可用 dp 比设计小时整体缩一点
     * （字号、格高、曲线高一起缩），保证右栏最下面那行不会被顶出屏幕。
     */
    private var uiScale = 1.0f
    private var traceBaseH = 0

    /** 参数页里那个「相机分辨率」按钮，实际尺寸变了要就地刷新它的字 */
    private var camResBtn: android.widget.TextView? = null

    /** 本次 UVC 连接是否已自动弹过分辨率窗口（断开/切换相机时复位） */
    private var uvcResWindowPrompted = false
    /** 相机描述符没报出尺寸列表时，分辨率窗口里给的常用档位兜底 */
    private val fallbackUvcSizes = listOf(
        1920 to 1080, 1280 to 720, 1024 to 768, 640 to 480, 320 to 240,
    )

    private fun applyCamSize(
        w: Int = prefs.camWidth, h: Int = prefs.camHeight, mode: Int = prefs.uvcFormat,
    ) {
        if (!useUvc || prefs.demoMode) return
        if (engine.state != GuideState.IDLE && engine.state != GuideState.ERROR) {
            toast("请先停止导星或校准，再切换相机画面")
            return
        }
        val f = uvcFragment()
        if (f == null || !f.applyConfig(w, h, mode)) {
            appendLog("UVC 相机未就绪，保留原设置")
            return
        }
        val size = if (w == 0) "自动" else "${w}×${h}"
        appendLog("请求 UVC 画面 $size · ${UvcFormats.modeShort(mode)}，出帧后保存")
    }

    /**
     * 设置页里切换 UVC 传输格式时（尚未保存）立刻刷新可选分辨率列表；
     * 原分辨率在新格式下不支持就回到「自动」，避免保存后下发一个不存在的组合。
     */
    private fun onUvcFormatDraftChanged(mode: Int) {
        val m = mode.coerceIn(UvcFormats.AUTO, UvcFormats.YUYV)
        overlayState.camFormat = m
        val sizes = runCatching { uvcFragment()?.supportedSizes(m) ?: emptyList() }.getOrDefault(emptyList())
        overlayState.camSupportedSizes = sizes
        val sel = overlayState.camSelW to overlayState.camSelH
        if (sel.first > 0 && sel.second > 0 && sizes.isNotEmpty() && !sizes.contains(sel)) {
            overlayState.camSelW = 0
            overlayState.camSelH = 0
        }
    }

    /**
     * 画面左下角「分辨率」胶囊入口（仅 UVC 相机连接时可见）→ 打开统一的 UVC 分辨率窗口。
     */
    private fun showResolutionQuickPicker() = showUvcResolutionWindow(auto = false)

    /**
     * 「UVC 相机分辨率」窗口：直接点选分辨率，选中立即生效（不用进设置页）。
     *
     * 使用条件：只有接入 UVC 相机（useUvc 且 UVC 页面存在）时才能打开/自动弹出；
     * 系统相机、天文 SDK、演示模式都不会出现。窗口列出当前传输格式下相机报告的分辨率
     * （从高到低，1920×1080 默认在最上面），并带「传输格式」按钮切 MJPEG / YUYV / 自动。
     *
     * @param auto=true 为 UVC 首次出帧后自动弹出（每次连接弹一次）。
     */
    private fun showUvcResolutionWindow(auto: Boolean = false) {
        if (!useUvc || prefs.demoMode) {
            if (!auto) toast("分辨率窗口仅支持 UVC 相机，请先接入 UVC 相机")
            return
        }
        val f = uvcFragment()
        if (f == null) {
            if (!auto) toast("UVC 相机还没连接，先接上 UVC 相机")
            return
        }
        val supported = runCatching { f.supportedSizes(prefs.uvcFormat) }.getOrDefault(emptyList())
        val sizes = supported
            .distinct()
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.first.toLong() * it.second })
            .ifEmpty { fallbackUvcSizes }
        val curSize = prefs.camWidth to prefs.camHeight
        val actual = lastActualW to lastActualH
        // 选项：相机支持的各档（高→低）+ 末尾「自动」（0×0）
        val options: List<Pair<Int, Int>> = sizes + (0 to 0)
        val labels = options.map { sz ->
            if (sz.first <= 0 || sz.second <= 0) {
                "自动（≤640×480 挑最大档）"
            } else {
                val tag = when {
                    actual.first > 0 && actual == sz -> "　✓ 当前画面"
                    curSize == sz -> "　✓ 已选"
                    else -> ""
                }
                CameraModes.label(sz) + tag
            }
        }.toTypedArray()
        val checked = options.indexOf(curSize).let { if (it >= 0) it else 0 }
        val actualText = if (actual.first > 0) "${actual.first}×${actual.second}" else "未出帧"
        val fmtText = UvcFormats.formatLabel(f.currentFormat())
        AlertDialog.Builder(this)
            .setTitle("UVC 相机分辨率 · ${UvcFormats.modeShort(prefs.uvcFormat)}\n当前 $actualText · $fmtText")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                val sz = options.getOrNull(which) ?: (0 to 0)
                applyCamSize(sz.first, sz.second)
            }
            .setNeutralButton("传输格式") { _, _ -> showUvcFormatQuickPicker() }
            .setPositiveButton("采样比例") { _, _ -> showUvcSampling() }
            .setNegativeButton("关闭", null)
            .showWithMountStop()
    }

    private fun showUvcSampling() {
        val mode = engine.uvcSampling.current ?: return toast("请等待 UVC 相机出帧")
        val scale = engine.uvcSampling.scale()
        val limit = engine.verifiedSearchLimit()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), 0)
        }
        val input = addNumber(body, "本档实测角秒/像素（可选）", "").apply {
            hint = "填入星图解算得到的数值"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        fun applyScale(value: Double?) {
            if (engine.state != GuideState.IDLE && engine.state != GuideState.ERROR)
                return toast("请先停止导星或校准")
            if (!useUvc || !engine.uvcSampling.setAnchor(mode, value))
                return toast("正在比对星场或画幅已变，请稍后重新打开")
            updateGuideInfo()
            appendLog("当前采样比例 %.3f″/px".format(engine.arcsecPerPixel()))
        }
        AlertDialog.Builder(this)
            .setTitle("采样比例 · ${mode.width}×${mode.height}")
            .setMessage(buildString {
                append(if (scale?.anchored == true) "已校正 " else "估算 ")
                append("%.3f″/px".format(engine.arcsecPerPixel()))
                if (scale?.matched == true) append("  ·  相对最低采样 %.2f 倍".format(scale.density))
                append("\n搜索 ±${prefs.searchRegionPx} px")
                if (limit > prefs.searchRegionPx) append("  ·  多星验证可至 ±$limit px")
                append("\n\n在同一片星空切换分辨率，自动比较星间距。未校正时，按已比对档中采样最密的一档估算。实测值仅用于本次连接的角度换算。")
            })
            .setView(body)
            .setPositiveButton("应用") { _, _ ->
                val value = input.text.toString().trim().replace(',', '.').toDoubleOrNull()
                if (value == null || value !in 0.01..600.0) toast("请输入 0.01 到 600 之间的数值")
                else applyScale(value)
            }
            .setNeutralButton("恢复估算") { _, _ -> applyScale(null) }
            .setNegativeButton("关闭", null)
            .showWithMountStop()
    }

    /** 画面胶囊 → 传输格式：MJPEG（省带宽）/ YUYV（未压缩，星点质心更稳）/ 自动 */
    private fun showUvcFormatQuickPicker() {
        val modes = intArrayOf(UvcFormats.AUTO, UvcFormats.MJPEG, UvcFormats.YUYV)
        val labels = modes.map { UvcFormats.modeLabel(it) }.toTypedArray()
        val checked = modes.indexOf(prefs.uvcFormat).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("UVC 传输格式")
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                val mode = modes[which]
                if (mode == prefs.uvcFormat) return@setSingleChoiceItems
                val sizes = uvcFragment()?.supportedSizes(mode).orEmpty()
                val auto = sizes.isNotEmpty() && (prefs.camWidth to prefs.camHeight) !in sizes
                if (auto) applyCamSize(0, 0, mode) else applyCamSize(mode = mode)
            }
            .setNegativeButton("取消", null)
            .showWithMountStop()
    }

    private fun showCameraDiag() {
        syncActiveCameraProfile()
        val profile = overlayState.activeCameraProfile
        val stats = FrameHub.stats()
        val toup = toupStreamActive()
        val fresh = if (toup) FrameHub.isStreamFresh() else FrameHub.isCameraFresh()
        val uvc = if (profile.supportsUvcResolution) uvcFragment() else null
        val msg = buildString {
            val hint = if (toup) toupCameraHint(fresh, astroCam?.recovering == true) else null
            append(hint ?: cameraDiagnosis(profile, stats, fresh, prefs.exposureMs))
            if (toup && fresh && FrameHub.publishPaused) append(" 修正期间继续预览，暂不测量星点。")
            if (profile.supportsUvcResolution) {
                val cur = uvc?.currentSize()
                append("\n\nUVC 通道 · ")
                if (cur != null) {
                    append("${cur.first}×${cur.second} · ${UvcFormats.formatLabel(uvc.currentFormat())}")
                } else {
                    append("等待画面")
                }
                append("\n设置：${prefs.camModeText()} · ${UvcFormats.modeShort(prefs.uvcFormat)}")
                append("\n曝光由相机自动控制，导星间隔只决定取帧节奏。")
            } else if (profile.isConnected) {
                append("\n\n${profile.viewfinderBadgeText()}\n${profile.sensorSummary}")
                if (profile.supportsRealExposure) {
                    append("\n硬件曝光 ${prefs.exposureMs} ms · 增益 ${prefs.astroGain}（${profile.minGain}–${profile.maxGain}）")
                }
                if (toup) {
                    astroCam?.format?.let { append("\n采集格式 ${it.description}") }
                    if (fresh && FrameHub.isCameraFresh()) {
                        FrameHub.latest?.wide?.let { append(toupGuideLevels(it)) }
                    }
                }
            }
            if (fresh && profile.isConnected && stats.frames > 0) {
                append("\n\n${if (prefs.demoMode) "模拟画面" else "接收画面"} · ${stats.width}×${stats.height} · ${stats.frames} 帧")
                if (stats.fps > 0) {
                    append("\n平均 %.2f fps · 平均间隔 %.0f ms · 最长 %d ms".format(stats.fps, stats.avgMs, stats.maxMs))
                }
                if (!profile.supportsRealExposure) append("\n导星间隔 ${prefs.exposureMs} ms")
            }
            if (uvc != null) {
                val sizes = runCatching { uvc.supportedSizes() }.getOrDefault(emptyList())
                if (sizes.isNotEmpty()) append("\n\n支持的分辨率\n" + sizes.joinToString("、") { "${it.first}×${it.second}" })
            }
        }
        AlertDialog.Builder(this)
            .setTitle("相机诊断")
            .setMessage(msg)
            .setPositiveButton("关闭", null)
            .apply {
                when {
                    uvc != null && prefs.camWidth > 0 ->
                        setNeutralButton("改成自动分辨率") { _, _ -> applyCamSize(0, 0) }
                    !prefs.demoMode && (!profile.isConnected || !fresh) ->
                        setNeutralButton("相机来源") { _, _ -> showUsbScan() }
                }
            }
            .showWithMountStop()
    }

    // ------------------------------------------------------------------ 连接后：时间/坐标一致性检查与一键定位同步
    /** 本次连接是否已经弹过站点检查窗（避免重连反复打断用户） */
    private var siteCheckShownForConnection = false
    /** 本次连接是否已经弹过太阳观测安全声明（最高优先级，一连赤道仪就弹） */
    private var solarWarnShownForConnection = false
    /** 太阳观测声明弹窗是否正在显示（全局锁定：返回键不可关闭） */
    private var solarWarningDialogShowing = false
    /** 时间/坐标核对弹窗是否正在显示（全局锁定：返回键不可关闭，只能点底部两个按钮） */
    private var siteCheckDialogShowing = false
    /** 定位权限申请下来后是否要继续做一键同步 */
    private var siteSyncAfterPermission = false

    private fun hasSiteLocationPermission(): Boolean {
        val fine = android.content.pm.PackageManager.PERMISSION_GRANTED ==
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.ACCESS_FINE_LOCATION
            )
        val coarse = android.content.pm.PackageManager.PERMISSION_GRANTED ==
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.ACCESS_COARSE_LOCATION
            )
        return fine || coarse
    }

    /** 赤道仪连接成功时调用：读取内部时间/坐标，与手机对比并按项告警 */
    private fun onMountConnectedSiteCheck() {
        if (prefs.demoMode || Core.client.demoMode) return
        // 顺序约束：太阳警告窗未确认关闭前不弹核对窗，只由它的关闭回调触发
        if (solarWarningDialogShowing) return
        if (siteCheckShownForConnection || siteCheckDialogShowing) return
        siteCheckShownForConnection = true
        lifecycleScope.launch {
            val mount = readMountSiteSnapshot()
            val phone = SiteTimeSync.phoneNow()
            val coord = if (hasSiteLocationPermission()) readPhoneLocation() else null
            val result = SiteTimeSync.compare(mount, phone, coord)
            appendLog("站点核对：赤道仪 ${result.timeNote}；${result.coordNote}")
            showSiteCheckDialog(mount, phone, result, coord)
        }
    }

    private suspend fun readMountSiteSnapshot(): SiteTimeSync.MountSnapshot {
        suspend fun get(cmd: String): String? = runCatching {
            Core.client.safeCmd(cmd, 1500)?.trim()?.takeIf { it.isNotEmpty() && it != "0" }
        }.getOrNull()
        return SiteTimeSync.MountSnapshot(
            timeRaw = get(MountCmd.GET_LOCAL_TIME),
            dateRaw = get(MountCmd.GET_DATE),
            utcOffsetRaw = get(MountCmd.GET_UTC_OFFSET),
            latRaw = get(MountCmd.GET_LAT),
            lonRaw = get(MountCmd.GET_LON),
        )
    }

    @Suppress("MissingPermission")
    private suspend fun readPhoneLocation(): Pair<Double, Double>? {
        val lm = getSystemService(android.content.Context.LOCATION_SERVICE) as? android.location.LocationManager
            ?: return null
        val providers = listOf(
            android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.NETWORK_PROVIDER,
        )
        // 先取缓存定位，最快
        for (p in providers) {
            if (lm.isProviderEnabled(p)) {
                val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull()
                if (loc != null) return loc.latitude to loc.longitude
            }
        }
        // 缓存没有就等一次实时定位（最多 6 秒）
        return kotlinx.coroutines.withTimeoutOrNull(6000) {
            kotlinx.coroutines.suspendCancellableCoroutine<Pair<Double, Double>?> { cont ->
                val listener = object : android.location.LocationListener {
                    override fun onLocationChanged(l: android.location.Location) {
                        if (cont.isActive) cont.resumeWith(Result.success(l.latitude to l.longitude))
                    }
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                    @Deprecated("API<30")
                    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                }
                var asked = false
                for (p in providers) {
                    if (lm.isProviderEnabled(p)) {
                        runCatching {
                            lm.requestLocationUpdates(p, 0L, 0f, listener, android.os.Looper.getMainLooper())
                        }
                        asked = true
                    }
                }
                cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                if (!asked && cont.isActive) cont.resumeWith(Result.success(null))
            }
        }
    }

    private fun siteWarningText(r: SiteTimeSync.CompareResult): String = when {
        r.timeMismatch && r.coordMismatch ->
            "警告：赤道仪内部时间与地理坐标均与您手机不同，继续 GOTO 会发生打腿危险。"
        r.timeMismatch ->
            "警告：赤道仪内部时间与您手机时间不同，继续 GOTO 会发生打腿危险。"
        r.coordMismatch ->
            "警告：赤道仪地理坐标与您手机地理坐标不同，继续 GOTO 会发生打腿危险。"
        else -> "赤道仪内部时间与地理坐标均与手机一致，无需校准。"
    }

    private fun showSiteCheckDialog(
        mount: SiteTimeSync.MountSnapshot,
        phone: SiteTimeSync.PhoneSnapshot,
        result: SiteTimeSync.CompareResult,
        coord: Pair<Double, Double>?,
    ) {
        // 防重/顺序兜底：警告窗还在显示或核对窗已打开时，不叠加弹窗
        if (solarWarningDialogShowing) {
            siteCheckShownForConnection = false
            return
        }
        if (siteCheckDialogShowing) return
        val msg = buildString {
            append(siteWarningText(result)).append("\n\n")
            append("【时间】").append(result.timeNote).append("\n")
            append("【坐标】").append(result.coordNote).append("\n")
            if (!result.hasPhoneCoord) append("（未授权手机定位，无法对比坐标；点「一键定位同步」可先授权）")
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("赤道仪 / 手机 时间与坐标核对")
            .setMessage(msg)
            .setNeutralButton("不校准，我已知", null)
            .setPositiveButton("一键定位同步", null)
            // 全局锁定：点外部、按返回键都不能取消，只能点底部两个按钮
            .setCancelable(false)
            .create()
        siteCheckDialogShowing = true
        dlg.setOnDismissListener { siteCheckDialogShowing = false }
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                dlg.dismiss()
                startSiteSync()
            }
        }
        dlg.showWithMountStop()
    }

    /** 一键定位同步入口：先确保定位权限，再下发手机时间/坐标/UTC 偏移 */
    private fun startSiteSync() {
        if (!hasSiteLocationPermission()) {
            siteSyncAfterPermission = true
            androidx.core.app.ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
                REQ_SITE_LOCATION,
            )
            toast("请先允许手机定位权限，用于读取当前坐标")
            return
        }
        lifecycleScope.launch { performSiteSync() }
    }

    private suspend fun performSiteSync() {
        val coord = readPhoneLocation()
        if (coord == null) {
            toast("未能获取手机定位，请在室外或打开定位后重试")
            return
        }
        val located = SiteTimeSync.LocatedPhone(SiteTimeSync.phoneNow(), coord.first, coord.second)
        val cmds = SiteTimeSync.syncCommands(located)
        cmds.forEach { runCatching { Core.client.fire(it) } }
        appendLog("一键定位同步：已下发 ${cmds.size} 条（纬度/经度/UTC偏移/日期/时间）")
        kotlinx.coroutines.delay(500)
        // 回读并与手机重新对比
        val mount = readMountSiteSnapshot()
        val phone = SiteTimeSync.phoneNow()
        val result = SiteTimeSync.compare(mount, phone, coord)
        val msg = buildString {
            append("已向赤道仪同步手机当前时间、坐标与 UTC 偏移。\n\n")
            append("【赤道仪内部时间】").append(mount.timeRaw ?: "—")
                .append("  ").append(mount.dateRaw ?: "—").append("\n")
            append("【赤道仪地理坐标】纬度 ").append(mount.latRaw ?: "—")
                .append("  经度 ").append(mount.lonRaw ?: "—").append("\n")
            append("【赤道仪 UTC 偏移】").append(mount.utcOffsetRaw ?: "—")
                .append("（手机 ").append(SiteTimeSync.formatUtcOffset(phone.utcOffsetHours)).append("）\n\n")
            append("再次对比：").append(if (result.anyMismatch) "仍有差异 → " else "已一致 → ")
                .append(siteWarningText(result)).append("\n")
            append("【时间】").append(result.timeNote).append("\n")
            append("【坐标】").append(result.coordNote)
        }
        AlertDialog.Builder(this)
            .setTitle(if (result.anyMismatch) "同步完成（存在差异）" else "同步完成（一致）")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .showWithMountStop()
    }

    /**
     * 太阳观测安全声明（最高优先级：一连上赤道仪就弹）：
     * 标题「警告」二字黄色；正文「永久失明」「不可逆损毁」红色加粗；
     * 底部仅保留「我已知晓，将严格遵守」一个按钮（已删除「取消」）。
     * 全局锁定：不可点外部/按返回键取消，只能点该确认按钮；关闭后执行 [onClosed]。
     */
    private fun showSolarSafetyWarning(onClosed: () -> Unit = {}) {
        // 已有警告窗在显示时不叠弹第二个；后续流程由已显示窗口的关闭回调统一触发
        if (solarWarningDialogShowing) return
        val p = BeichenThemeState.currentPalette()
        val yellow = getColor(com.beichen.guider.R.color.warn)
        val red = p.danger.toAndroidInt()

        // 标题：⚠️本应用对用户的警告⚠️（仅「警告」二字黄色）
        val title = SpannableStringBuilder("⚠️本应用对用户的")
        val warnStart = title.length
        title.append("警告")
        title.setSpan(
            ForegroundColorSpan(yellow), warnStart, title.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        title.append("⚠️")

        // 正文：按用户要求对关键词做颜色/加粗/倾斜标注
        val body = SpannableStringBuilder()
        fun styled(text: String, color: Int? = null, style: Int? = null) {
            val s = body.length
            body.append(text)
            if (color != null) {
                body.setSpan(ForegroundColorSpan(color), s, body.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (style != null) {
                body.setSpan(
                    android.text.style.StyleSpan(style),
                    s, body.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        body.append("本应用不会替用户判断望远镜是否指向、扫掠太阳。所以，用户")
        styled("必须", color = yellow)
        body.append("知晓")
        styled("风险", color = red, style = android.graphics.Typeface.BOLD)
        body.append("：望远镜一旦指向、扫掠太阳，就会使得用户")
        styled(
            "眼睛瞬间永久失明",
            color = red,
            style = android.graphics.Typeface.BOLD_ITALIC,
        )
        body.append("。相机、目镜等器材也会")
        styled("瞬间烧毁", color = yellow)
        body.append("！请务必正确使用合规的专业太阳滤镜。\n\n")
        body.append("本应用需要用户自行提前判断子午线翻转（过中天翻转）、GOTO、追踪等操作，是否会发生碾压人员、器材等行为，请用户熟知赤道仪或经纬仪等设备安全操作守则。")

        // 正文较长，用 ScrollView 包裹，横竖屏都可滚动，不会遮挡按钮
        val tv = TextView(this).apply {
            text = body
            setTextColor(p.textPrimary.toAndroidInt())
            textSize = 14f
            setLineSpacing(0f, 1.2f)
            setPadding(0, 6, 0, 0)
        }
        val box = ScrollView(this).apply { addView(tv) }

        val dlg = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            // 全局锁定：点外部、按返回键都不能取消，只能点「我已知晓」确认
            .setCancelable(false)
            .setPositiveButton("我已知晓，将严格遵守", null)
            .create()
        solarWarningDialogShowing = true
        var closed = false
        dlg.setOnDismissListener {
            if (closed) return@setOnDismissListener
            closed = true
            solarWarningDialogShowing = false
            // 关闭/确认后才继续后续流程（时间坐标核对），保证弹窗严格先后出现
            onClosed()
        }
        dlg.showWithMountStop()
    }

    private fun uvcFragment(): UvcFragment? =
        runCatching {
            supportFragmentManager.findFragmentById(com.beichen.guider.R.id.uvcHost) as? UvcFragment
        }.getOrNull()

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SITE_LOCATION) {
            // 不再只信 grantResults[0]：Android 12+ 同时申请 FINE+COARSE、国产 ROM、
            // 「仅本次允许」等场景下回调数组可能不准，直接用 checkSelfPermission 重查真实状态。
            val granted = hasSiteLocationPermission()
            if (granted) {
                appendLog("定位权限已授予（实际校验），继续一键定位同步")
                if (siteSyncAfterPermission) {
                    siteSyncAfterPermission = false
                    lifecycleScope.launch { performSiteSync() }
                }
            } else {
                siteSyncAfterPermission = false
                toast("未授权定位，无法读取手机坐标")
            }
            return
        }
        if (requestCode != REQ_CAMERA) return
        uvcPermission?.let {
            it.complete(hasCameraPermission())
            return
        }
        if (grantResults.isNotEmpty() &&
            grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            appendLog("系统相机权限已允许")
            refreshCameraScan()
            // OTG 相机：刚申请 CAMERA 权限就是为了走外部相机通道，拿到后立即打开并跟帧
            if (pendingExternalCamOpen) {
                pendingExternalCamOpen = false
                val ext = ExtCam.external(this).firstOrNull()
                if (ext != null) {
                    appendLog("相机权限就绪，打开外部相机 ${ext.id}（${ext.maxText}）")
                    overlayState.cameraConnectProgress = "正在打开系统相机…"
                    openCam(ext.id)
                    watchCameraUntilFrame("外部相机")
                    return
                }
                // 权限给了但系统没列出外部相机：退回 USB 通道
                appendLog("相机权限已给，但系统没有外部相机，退回 USB 通道")
                selectUvcDevice()
                return
            }
            if (!prefs.demoMode && !useAstroCam && !useUvc) autoOpenCamera()
        } else {
            appendLog("系统相机权限被拒绝（天文 SDK / UVC 导星相机不受影响）")
            pendingExternalCamOpen = false
            toast("已拒绝系统相机权限，可到「相机来源 → 高级」走 USB 通道")
            refreshCameraScan()
        }
    }

    override fun onResume() {
        super.onResume()
        EquipmentUsage.foreground()
        homeLocationAllowed = hasSiteLocationPermission()
        syncMainStatusPoll()
        BeichenThemeState.refreshClock()
        applyNativeTheme(BeichenThemeState.currentPalette())
        Core.client.onLog = { msg -> runOnUiThread { appendLog(msg) } }
        Core.client.onIo = { line -> runOnUiThread { appendIo(line) } }
        applyDisplayPrefs()
        syncServer()
        syncActiveCameraProfile()
        // 首帧到达才知道驱动实际采用的位深、画幅和相机。按该帧选择暗场库。
        FrameHub.framePreprocess = { frame ->
            val key = darkKey(frame)
            if (prefs.defectMapEnabled) {
                // PHD2 GuideCamera::SubtractDark：缺陷图替代暗场减法。缺档不借用另一台相机的图。
                defectMaps.select(key)?.correct(frame, key) ?: frame
            } else {
                darkLibrary.select(key, prefs.darkEnabled)
                DarkFrameManager.apply(frame, key)
            }
        }
        FrameHub.configureUvc(prefs.uvcDenoise, rawDark = darkCapturing)
        discoverUsbCameras()
        // 从连接赤道仪页切换了演示模式开关：重新应用（应用星场/模拟赤道仪的启停）
        if (ConnectActivity.demoModeChanged) {
            ConnectActivity.demoModeChanged = false
            overlayState.demoMode = prefs.demoMode
            applyDemoMode()
        }
        updateButtons()
        // 从连接页/参数页回来，仅在未连接任何相机且非演示模式时静默探测一次（不弹权限）
        if (!prefs.demoMode && !useAstroCam && !useUvc && cam?.isRunning != true) autoOpenCamera()
    }

    override fun onDestroy() {
        observationFeed.detach()
        UvcFragment.onBeforeModeChange = null
        UvcFragment.onSamplingModeReady = null
        if (::engine.isInitialized) engine.uvcSampling.clear()
        UvcFragment.onStreamInterrupted = null
        UvcFragment.onStreamReady = null
        UvcFragment.onCameraStateChanged = null
        UvcFragment.onFrameSizeChanged = null
        syncGuideBackground(shutdown = true)
        overlayState.developer?.dispose()
        roleJob?.cancel()
        releaseMainAstro()
        releaseMainUvc()
        BeichenThemeState.removeListener(themeListener)
        trackDotBlinkJob?.cancel()
        trackDotBlinkJob = null
        oneTapWatchJob?.cancel()
        oneTapWatchJob = null
        tributeSplashDialog?.dismissImmediately()
        tributeSplashDialog = null
        launchLogo.dismiss()
        super.onDestroy()
        runCatching { unregisterReceiver(usbPermReceiver) }
        runCatching { unregisterReceiver(usbPlugReceiver) }
        cam?.release()
        cam = null
        astroCam?.close()
        astroCam = null
        Core.astroCam = null
        engine.stop()
        server.stop()
        Core.client.onLog = null
        Core.client.onIo = null
        Core.client.onConnectionChanged = null
        FrameHub.consumerActive = false
        FrameHub.onNewFrame = null
        FrameHub.onPreviewOnly = null
        FrameHub.framePreprocess = null
        darkCaptureJob?.cancel()
        runCatching { frameRenderExec.shutdownNow() }
        runCatching { tone?.release() }
        tone = null
    }

    // ------------------------------------------------------------------ 显示开关

    // ------------------------------------------------------------------ 布局自适应
    //
    // 问题现场（真机横屏截图）：右侧竖栏固定 400dp 宽 + 一堆固定高度行，在屏幕高度的 dp 值偏小的手机上
    // 固定行加起来已经超过竖栏高度，`panelsRow`（星点图/散点图，layout_weight=1）就被算成 0 高，整行消失，
    // 同时最下面的日志行被挤出屏幕。这里在布局完成后实测一次，按需把右栏收窄、把可压缩的行压紧，
    // 直到星点图那一行至少拿到 56dp。

    private fun fitLayout() {
        // 新版 Hero 双栏布局已针对 360dp 横屏原生留足呼吸空间，无需强制压缩组件高度
    }

    private fun applyUiScale(k: Float) {
        uiScale = k
        rebuildAlgoStrip()
    }

    private fun applyDisplayPrefs() {
        b.starPanel.visibility = if (prefs.showStarImage) View.VISIBLE else View.GONE
        b.scatterPanel.visibility = if (prefs.showScatter) View.VISIBLE else View.GONE
        b.panelsRow.visibility =
            if (prefs.showStarImage || prefs.showScatter) View.VISIBLE else View.GONE
        b.overlay.showBullseye = prefs.showBullseye
        applyOrientationLayout()
    }

    private fun syncServer() {
        if (prefs.serverMode) {
            if (!server.running) {
                server.start()
                appendLog("服务器模式：0.0.0.0:${GuideServer.PORT}（PHD2 兼容 JSON-RPC）")
            }
        } else if (server.running) {
            server.stop()
            appendLog("服务器模式已关闭")
        }
    }

    // ------------------------------------------------------------------ 按钮

    private fun bindButtons() {
        b.btnConnect.setOnClickListener {
            if (prefs.demoMode) {
                overlayState.demoInfoDialog = true
                return@setOnClickListener
            }
            if (Core.client.isReady()) {
                overlayState.disconnectDialog = true
            } else {
                startActivity(Intent(this, ConnectActivity::class.java))
            }
        }

        b.btnGuide.setOnClickListener {
            if (darkCapturing) {
                toast("请先停止暗场采集")
                return@setOnClickListener
            }
            if (FrameHub.remoteStopped) {
                lifecycleScope.launch {
                    if (!withContext(Dispatchers.IO) { FrameHub.resumeRemoteCapture() }) {
                        toast("相机恢复采集失败，请重新连接")
                    }
                    updateCameraHint()
                }
                return@setOnClickListener
            }
            when (engine.state) {
                GuideState.GUIDING, GuideState.ACQUIRING, GuideState.CALIBRATING,
                GuideState.STAR_LOST, GuideState.ASSISTANT -> {
                    engine.stop()
                    lifecycleScope.launch { Core.client.fire(OnStepCmd.STOP_ALL) }
                    // OnStep 的 :Q# 只是「停 GOTO / 停导星脉冲」（Guide.command.cpp:87-93 调 stop()），
                    // 恒星时跟踪是另外一回事，不会跟着停。想真停转得发 :Td#
                    appendLog("已停止导星，赤道仪仍在跟踪。要停转，请点顶栏追踪菜单 → 停止追踪")
                }
                else -> {
                    val status = currentIntro()
                    // 状态刚切换时不把对旧按钮的点击解释成启动导星。
                    if (renderedEntry != status.entry) {
                        refreshGuideIntro()
                        return@setOnClickListener
                    }
                    when (status.entry) {
                        GuideEntry.INTRO -> return@setOnClickListener openGuideIntro()
                        GuideEntry.CAMERA -> return@setOnClickListener showUsbScan()
                        GuideEntry.MOUNT -> return@setOnClickListener startActivity(Intent(this, ConnectActivity::class.java))
                        GuideEntry.START -> Unit
                        null -> return@setOnClickListener
                    }
                    b.traceView.clear()
                    b.scatterView.clear()
                    // 只有真要开始导星时，才在背后确认跟踪是开的（连上后不动赤道仪）
                    lifecycleScope.launch { ensureTrackingForGuide() }
                    // 同一个按钮兼「开始/停止」，和 PHD2 一样：没校准就先自动校准再导星
                    confirmRateThen("导星") { engine.startGuiding() }
                }
            }
        }

        b.btnTools.setOnClickListener { showTools() }
        // 四页横向切换条已在 setupModernOverlays 中统一绑定（横屏顶栏 + 竖屏底部常驻 Dock）
        bindMovePad()

        b.tvLinkStatus.setOnClickListener {
            if (prefs.demoMode) {
                overlayState.demoInfoDialog = true
                return@setOnClickListener
            }
            if (Core.client.isReady()) {
                overlayState.disconnectDialog = true
            } else {
                startActivity(Intent(this, ConnectActivity::class.java))
            }
        }

        b.tvLog.setOnClickListener { showLinkSummary() }
        b.tvLogPortrait.setOnClickListener { showLinkSummary() }
        b.btnDpadToggle.setOnClickListener {
            if (isPortraitMode()) {
                dpadPortraitOpen = true
                syncDpadVisibility()
            } else hudGesture.collapse()
        }

        // 星点图 / 散点图小卡片：点击弹出大窗口放大（同一 View 实例提升，实时同步）
        b.starPanel.setOnClickListener { openPanelZoom(b.starImage, b.starPanel, "星点放大图") }
        b.scatterPanel.setOnClickListener { openPanelZoom(b.scatterView, b.scatterPanel, "误差散点图") }
    }

    /**
     * 把 HUD 里的小图卡提升到一个居中大窗口放大显示。
     * 直接移动同一个 View 实例（而非复制），因此 engine 每帧对 update()/addPoint() 的调用
     * 会继续作用到它，放大图天然实时同步；关闭时把 View 放回原容器原位置即可。
     */
    private fun openPanelZoom(view: android.view.View, panel: android.view.ViewGroup, title: String) {
        if (panelZoomDialog?.isShowing == true) return
        val ctx = this
        val parent = view.parent as? android.view.ViewGroup ?: return
        val index = parent.indexOfChild(view)
        val oldParams = view.layoutParams
        // 关键：必须先从原容器摘下，否则 addView 到弹窗会抛
        // "The specified child already has a parent"（闪退根因）
        parent.removeView(view)

        val d = resources.displayMetrics.density
        val size = (minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 0.78f).toInt()
        val content = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.ColorDrawable(0xFF0B0E14.toInt())
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
            addView(android.widget.TextView(ctx).apply {
                text = title
                textSize = 14f
                setTextColor(0xFFE6EDF3.toInt())
                gravity = android.view.Gravity.CENTER
                setPadding(0, 0, 0, (8 * d).toInt())
            }, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(view, android.widget.LinearLayout.LayoutParams(size, size).apply {
                gravity = android.view.Gravity.CENTER
            })
        }

        val dialog = android.app.Dialog(ctx, android.R.style.Theme_Translucent_NoTitleBar).apply {
            setContentView(content)
            window?.setLayout(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setOnDismissListener {
                // View 归位：先从小窗口移除，插回原容器的原位置与原布局参数
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                parent.addView(view, index, oldParams)
                panelZoomDialog = null
            }
            // 点窗口外空白关闭
            content.setOnClickListener { dismiss() }
        }
        panelZoomDialog = dialog
        dialog.show()
    }

    // ------------------------------------------------------------------ 算法条（主界面直接改算法/参数）

    // 和 PHD2 的算法列表一一对应（src/mount.cpp:163-204），两轴同一套
    private val algoNames = arrayOf("不修正", "滞后", "低通", "低通2", "抵抗切换", "预测PEC", "ZFilter")

    private val algoStripRevision = androidx.compose.runtime.mutableIntStateOf(0)

    /**
     * 主界面右侧规范化双轴算法控台（Jetpack Compose 2 列严格对齐卡片）。
     */
    private fun buildAlgoCallbacks(): AlgoStripCallbacks = AlgoStripCallbacks(
        onChooseAlgo = { forRa -> chooseAlgo(forRa) },
        onBumpParam = { axis, algo, idx, spec, dir ->
            val cur = AlgoSpecs.read(prefs, axis, algo, idx)
            val nv = (cur + dir * spec.step).coerceIn(spec.min, spec.max)
            AlgoSpecs.write(prefs, axis, algo, idx, nv)
            algoStripRevision.intValue++
            overlayState.algoRevision++
            appendLog("$axis ${algoNames[algo]} ${spec.label} = ${spec.format(nv)}")
        },
        onParamHelp = { axis, algo, idx, spec -> showParamHelp(axis, algo, idx, spec) },
        onBumpLimit = { axis, dir ->
            val cur = if (axis == "RA") prefs.maxRaPulseMs else prefs.maxDecPulseMs
            val nv = (cur + dir * 100).coerceIn(50, 8000)
            if (axis == "RA") prefs.maxRaPulseMs = nv else prefs.maxDecPulseMs = nv
            algoStripRevision.intValue++
            overlayState.algoRevision++
            appendLog("$axis 限长 = ${nv}ms")
        },
        onLimitHelp = { axis -> showLimitHelp(axis) },
        onChooseDecMode = {
            overlayState.decModePickerOpen = true
        },
    )

    private fun setupAlgoStrip() {
        val box = b.algoStrip
        box.removeAllViews()
        val cv = androidx.compose.ui.platform.ComposeView(this).apply {
            setContent {
                MainAlgoSummaryChip(
                    prefs = prefs,
                    revision = algoStripRevision.intValue,
                    onOpenAlgo = { showSettings(initialTab = 1) },
                )
            }
        }
        box.addView(
            cv,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private fun rebuildAlgoStrip() {
        algoStripRevision.intValue++
        overlayState.algoRevision++
    }

    /** 限长说明 + 恢复默认（PHD2 的 Max RA / Max Dec duration） */
    private fun showLimitHelp(axis: String) {
        val cur = if (axis == "RA") prefs.maxRaPulseMs else prefs.maxDecPulseMs
        AlertDialog.Builder(this)
            .setTitle("$axis 限长（单次脉冲上限）")
            .setMessage(
                "PHD2 底部条上的「${if (axis == "RA") "赤经" else "赤纬"}限长」：算法算出来的这一次修正，最多只走这么多毫秒，" +
                    "防止一个异常大脉冲把星点甩出画面（源码 scope.cpp:748-796，只在算法输出的导星脉冲上生效）。\n\n" +
                    "当前 $cur ms，范围 50–8000，每次 ±100ms。PHD2 默认 2500。"
            )
            .setPositiveButton("好", null)
            .setNeutralButton("恢复默认 2500") { _, _ ->
                if (axis == "RA") prefs.maxRaPulseMs = 2500 else prefs.maxDecPulseMs = 2500
                rebuildAlgoStrip()
                appendLog("$axis 限长恢复默认 2500ms")
            }
            .showWithMountStop()
    }

    private fun showParamHelp(axis: String, algo: Int, idx: Int, spec: AlgoParam) {
        val cur = AlgoSpecs.read(prefs, axis, algo, idx)
        AlertDialog.Builder(this)
            .setTitle("$axis ${algoNames[algo]} · ${spec.label}")
            .setMessage(
                spec.help + "\n\n当前 %.${maxOf(spec.decimals, 0)}f".format(cur) +
                    "\n范围 ${spec.format(spec.min)}–${spec.format(spec.max)}，每次 ${spec.format(spec.step)}\n\n" +
                    "这个算法 PHD2 的默认：${spec.format(spec.default)}"
            )
            .setPositiveButton("好", null)
            .setNeutralButton("恢复默认") { _, _ ->
                AlgoSpecs.write(prefs, axis, algo, idx, spec.default)
                rebuildAlgoStrip()
                appendLog("$axis ${algoNames[algo]} ${spec.label} 恢复默认 ${spec.format(spec.default)}")
            }
            .showWithMountStop()
    }

    private fun renderAggr(v: TextView, get: () -> Double) {
        v.text = "%d%%".format(Math.round(get() * 100.0))
    }

    private fun refreshAlgoStrip() {
        rebuildAlgoStrip()
    }

    /** 算法选择：交由 Compose 弹窗渲染（兼容横竖屏并实时同步设置页状态） */
    private fun chooseAlgo(forRa: Boolean) {
        overlayState.algoPickerForRa = forRa
    }

    private fun showAggrHelp(axis: String) {
        val txt = if (axis == "RA")
            "RA 修正强度就是 PHD2 的 Aggressiveness：每帧误差里有多大比例被执行成脉冲。1.0 = 全修正，0.7 = 只修正 70%（滞后 默认 0.7）。"
        else
            "DEC 修正强度同样对应 PHD2 的 Aggressiveness，抵抗切换 默认 1.0。DEC 有回差，强度过低会一直单侧漂，过高容易被回差带出震荡。"
        AlertDialog.Builder(this)
            .setTitle("$axis 修正强度")
            .setMessage(txt + "\n\n每次点 − / + 改变 5%。")
            .setPositiveButton("好", null)
            .showWithMountStop()
    }

    // ------------------------------------------------------------------ 方向键 / 移动档位

    /**
     * 按下高亮：MaterialButton 的底色和文字都走「按下 / 松开」两张状态表，
     * 按下时整块跳到主题青色、文字转深色，松手立刻还原。
     */
    /**
     * 动态同步原生 XML 控件与自定义 Canvas 视图到当前活动主题（随时间自适应 / 自定义主题色 / 夜间红光），
     * 保证主控台（导星页）与所有 Compose 页面在外观风格、色调与对比度上 100% 统一。
     */
    private fun applyNativeTheme(p: BeichenColors) {
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt().coerceAtLeast(1)
        fun roundedBox(fill: Int, stroke: Int, radiusDp: Float, strokeDp: Float = 0.8f): GradientDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusDp * d
                setColor(fill)
                setStroke(dp(strokeDp), stroke)
            }

        val bgCanvas = p.bgCanvas.toAndroidInt()
        val surface = p.surface.toAndroidInt()
        val surfaceElev = p.surfaceElevated.toAndroidInt()
        val surfaceHigh = p.surfaceHighest.toAndroidInt()
        val surfaceInput = p.surfaceInput.toAndroidInt()
        val borderSubtle = p.borderSubtle.toAndroidInt()
        val textPri = p.textPrimary.toAndroidInt()
        val textSec = p.textSecondary.toAndroidInt()
        val textMuted = p.textMuted.toAndroidInt()
        val accent = p.accent.toAndroidInt()
        val danger = p.danger.toAndroidInt()
        val dangerSoft = p.dangerSoft.toAndroidInt()
        val dangerBorder = p.dangerBorder.toAndroidInt()

        b.root.setBackgroundColor(bgCanvas)
        b.observationBoard.setBackgroundColor(p.bgDeep.toAndroidInt())
        b.ivBrandIcon.imageTintList = ColorStateList.valueOf(accent)
        b.tvBrandName.setTextColor(textPri)
        b.tvRms.setTextColor(textPri)
        b.tvErr.setTextColor(textSec)
        b.tvLog.setTextColor(textMuted)
        b.tvLogPortrait.setTextColor(textSec)
        b.tvCameraHint.setTextColor(textSec)
        b.btnDpadToggle.setTextColor(accent)

        b.previewBox.setBackgroundColor(0xFF050608.toInt())

        // 悬浮于全屏导星画面之上的半透明曜石遥测面板（~50% 通透质感）
        val hudGlass = p.surface.copy(alpha = 0.50f).toAndroidInt()
        val hudBorder = p.border.toAndroidInt()
        b.graphPanel.background = roundedBox(hudGlass, hudBorder, 16f)
        b.starPanel.background = roundedBox(hudGlass, hudBorder, 14f)
        b.scatterPanel.background = roundedBox(hudGlass, hudBorder, 14f)
        b.tvLogPortrait.background = roundedBox(hudGlass, hudBorder, 14f)

        val pillGlass = p.surface.copy(alpha = 0.56f).toAndroidInt()
        b.tvLinkStatus.background = roundedBox(pillGlass, hudBorder, 999f)
        b.tvStarLine.background = roundedBox(pillGlass, hudBorder, 999f)
        b.btnDpadToggle.background = roundedBox(pillGlass, hudBorder, 999f)
        b.hudHandlePortrait.background = roundedBox(pillGlass, hudBorder, 999f)
        // 40dp 的可拖区域，视觉宽度保持 24dp。
        val inset = dp(if (resources.configuration.screenWidthDp < 600) 15 else 25)
        b.hudHandleLand.background = android.graphics.drawable.InsetDrawable(
            roundedBox(pillGlass, hudBorder, 999f), inset, dp(26), inset, dp(26),
        )
        b.hudHandlePillP.background = roundedBox(p.textSecondary.copy(alpha = 0.7f).toAndroidInt(), 0, 999f, 0f)
        b.hudHandlePillL.background = roundedBox(p.textSecondary.copy(alpha = 0.7f).toAndroidInt(), 0, 999f, 0f)
        b.tvHudHintP.setTextColor(textSec)
        b.tvHudHintL.setTextColor(p.accent.toAndroidInt())
        b.tvCameraHint.background = roundedBox(hudGlass, hudBorder, 12f)
        b.tvState.background = roundedBox(p.surfaceElevated.copy(alpha = 0.65f).toAndroidInt(), borderSubtle, 10f)
        listOfNotNull(chipCamBadge, chipDark, chipNoise, chipAutoStar, chipExpo, chipGain, chipUvcRes, chipResetView).forEach { chipView ->
            chipView.background = roundedBox(pillGlass, hudBorder, 10f)
            chipView.setTextColor(textPri)
        }

        // 顶栏急停键：与参考设计图一致的暗红描边胶囊风格
        val stopBg = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                roundedBox(p.danger.copy(alpha = 0.28f).toAndroidInt(), danger, 10f, 1f),
            )
            addState(
                intArrayOf(),
                roundedBox(dangerSoft, dangerBorder, 10f, 1f),
            )
        }
        b.btnPadStop.background = stopBg

        // 悬浮方向键圆钮背景（与半透明导星 HUD 一致的通透质感）
        fun makeDpadBg(): StateListDrawable = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor((surfaceHigh and 0x00FFFFFF) or 0xCC000000.toInt())
                    setStroke(dp(0.8f), hudBorder)
                },
            )
            addState(
                intArrayOf(),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor((surface and 0x00FFFFFF) or 0x8F000000.toInt())
                    setStroke(dp(0.8f), hudBorder)
                },
            )
        }
        listOf(b.btnPadN, b.btnPadS, b.btnPadE, b.btnPadW, b.btnPadGear).forEach {
            it.background = makeDpadBg()
        }

        // 刷新链接文字颜色与自定义 Canvas 视图主题
        val linkActive = prefs.demoMode || Core.client.isReady()
        b.tvLinkStatus.setTextColor(if (linkActive) accent else textSec)
        b.traceView.applyTheme(p)
        b.scatterView.applyTheme(p)
        b.overlay.applyTheme(p)
        b.starImage.applyTheme(p)

        applyPressHighlight(p)
        refreshTrackHoldUi()
        if (::engine.isInitialized) {
            b.tvState.setTextColor(
                when (engine.state) {
                    GuideState.IDLE -> textSec
                    GuideState.STAR_LOST, GuideState.ERROR -> danger
                    else -> accent
                }
            )
            b.tvStarLine.setTextColor(if (engine.starLost) danger else textSec)
        }
    }

    private fun applyPressHighlight(p: BeichenColors = BeichenThemeState.currentPalette()) {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_pressed),
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(),
        )
        fun dim(c: Int) = (c and 0x00FFFFFF) or 0x59000000
        fun tint(
            v: com.google.android.material.button.MaterialButton,
            normalBg: Int,
            pressedBg: Int,
            normalText: Int,
            pressedText: Int,
        ) {
            v.backgroundTintList = ColorStateList(
                states, intArrayOf(pressedBg, dim(normalBg), normalBg)
            )
            v.setTextColor(
                ColorStateList(states, intArrayOf(pressedText, dim(normalText), normalText))
            )
            v.iconTint = ColorStateList(states, intArrayOf(pressedText, dim(normalText), normalText))
        }
        val surface2 = p.surfaceElevated.copy(alpha = 0.62f).toAndroidInt()
        val surface3 = p.surfaceHighest.copy(alpha = 0.78f).toAndroidInt()
        val accent = p.accent.toAndroidInt()
        val accentFill = p.accentFill.copy(alpha = 0.88f).toAndroidInt()
        val accentPressed = p.accentFill.copy(alpha = 0.72f).toAndroidInt()
        val onAccent = p.onAccent.toAndroidInt()
        val textPri = p.textPrimary.toAndroidInt()
        val textSec = p.textSecondary.toAndroidInt()
        val danger = p.danger.toAndroidInt()

        tint(b.btnConnect, surface2, surface3, textPri, accent)
        tint(b.btnGuide, accentFill, accentPressed, onAccent, onAccent)
        tint(b.btnTools, surface2, surface3, textSec, accent)

        // 悬浮十字方向键：按下时文字/符号点亮为 accent；右上 STOP 键保持暗红描边语义色
        val padStates = arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf())
        fun padText(v: TextView, normal: Int, pressed: Int = accent) {
            v.setTextColor(ColorStateList(padStates, intArrayOf(pressed, normal)))
        }
        padText(b.btnPadN, textPri)
        padText(b.btnPadS, textPri)
        padText(b.btnPadE, textPri)
        padText(b.btnPadW, textPri)
        padText(b.btnPadStop, danger, textPri)
        padText(b.btnPadGear, accent, textPri)
    }

    /**
     * 每 1.5s 问一次 :GU#，把「在不在 GOTO / 在不在跟踪」读回来。
     * OnStepX 的返回串（Status.command.cpp 的 :GU#）：
     *   没有 'N'  = goTo.state != GS_NONE，正在 GOTO
     *   没有 'n'  = mount.isTracking()，跟踪是开的
     */
    private var mountTracking = true
    private var mountTrackingRate: OnStepCmd.TrackingRate = OnStepCmd.TrackingRate.SIDEREAL
    private var mountGoto = false
    private var gotoBlink: android.animation.ValueAnimator? = null
    /** 追踪状态圆点闪烁协程：追踪时绿灯闪烁，不追踪时常亮红灯 */
    private var trackDotBlinkJob: kotlinx.coroutines.Job? = null
    private var trackDotAlpha = 1.0f

    private var statusPollJob: kotlinx.coroutines.Job? = null

    private fun startStatusPoll() {
        if (statusPollJob?.isActive == true) return
        statusPollJob = lifecycleScope.launch {
            var nextPointingAt = 0L
            while (true) {
                // 长按粗调时给松手停机让出串口，独立的限位监测仍然运行。
                if (Core.client.isReady() && motorFocus.holding == null) {
                    val r = runCatching { Core.client.quietCmd(OnStepCmd.STATUS) }.getOrNull()
                    if (!r.isNullOrBlank()) applyMountStatus(r)
                    // 工作台仅在空闲时补读指向。导星、校准、转轴或温度过高时只复用已有应答。
                    fun canRead() = isActive && boardShown && !homeVisible && !mountGoto &&
                        !engine.state.observing && !PhoneThermals.current.severe && !tourActive
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (!r.isNullOrBlank() && canRead() && now >= nextPointingAt) {
                        nextPointingAt = now + 6_000
                        val session = Core.client.CommandSession()
                        runCatching {
                            session.quietCmd(OnStepCmd.RA, 800)
                            if (canRead() && session.ready()) session.quietCmd(OnStepCmd.DEC, 800)
                        }
                    }
                }
                kotlinx.coroutines.delay(1500)
            }
        }
    }

    /** 仅导星页可见时轮询状态，其余页面与锁屏期间避免争用指令通道。 */
    private fun syncMainStatusPoll() {
        if (activityStarted && activeTab == BeichenTab.GUIDER) {
            startStatusPoll()
        } else {
            statusPollJob?.cancel()
            statusPollJob = null
        }
    }

    private fun stopAndClearGuide() {
        if (engine.state != GuideState.IDLE && engine.state != GuideState.ERROR) engine.stop()
        engine.clearStars()
        runOnUiThread {
            if (isDestroyed || isFinishing) return@runOnUiThread
            b.overlay.clearLock()
            b.starImage.update(null, null)
            b.starImage.updateInfo("", false)
        }
    }

    private fun usbGuideSource(): UsbGuideSession.Source? = when {
        prefs.demoMode -> null
        useUvc && uvcStream != null -> UsbGuideSession.Source.UVC
        useAstroCam && astroCam?.isRunning == true -> UsbGuideSession.Source.ASTRO
        else -> null
    }

    /** 仅保持用户在前台发起的 USB 导星。退到后台后既不申请权限也不重新开设备。 */
    private fun syncGuideBackground(shutdown: Boolean = false) {
        val source = if (shutdown || isDestroyed || isFinishing) null else usbGuideSource()
        guideSession.sync(source, engine.state, activityStarted,
            start = { GuideKeepAliveService.start(this, it) },
            stop = { GuideKeepAliveService.stop(this) },
            unavailable = {
                uvcFragment()?.setBackgroundGuiding(false)
                if (!isDestroyed && !isFinishing && engine.state != GuideState.IDLE && engine.state != GuideState.ERROR) {
                    appendLog("系统未能保持后台导星，请留在前台并保持亮屏")
                    if (activityStarted) toast("无法保持后台导星，请留在前台并保持亮屏")
                    else stopUnprotectedGuide()
                }
            },
        )
        uvcFragment()?.setBackgroundGuiding(backgroundGuiding)
        if (guideSession.current != null && activityStarted) offerGuideNotification()
    }

    private fun stopUnprotectedGuide() {
        if (usbGuideSource() == null || guideSession.current != null ||
            engine.state == GuideState.IDLE || engine.state == GuideState.ERROR) return
        stopAndClearGuide()
        appendLog("后台保护不可用，已停止导星，请返回前台重新开始")
    }

    private fun offerGuideNotification() {
        if (!prefs.guideLiveUpdates || android.os.Build.VERSION.SDK_INT < 33 || prefs.guideNotificationAsked ||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) return
        // 只询问一次，拒绝或系统关闭通知都不影响导星和唤醒锁。
        prefs.guideNotificationAsked = true
        guideNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStart() {
        super.onStart()
        GuidePipActivity.dismissAutomatic()
        BugReportLog.current?.record("activity", "visible=true")
        activityStarted = true
        syncBoard()
        guideSession.foreground()
        syncGuideBackground()
        if (backgroundGuiding) GuideDiagnostics.emit("uvc_session") { "event=foreground\tguide=${engine.state}" }
        syncMainStatusPoll()
        syncFullscreenForActiveTab()
    }

    override fun onPause() {
        motorFocus.cancel()
        finishHomeSlide()
        overlayState.developer?.cancelTaps()
        // 三点极轴以半透明页盖在本页上时只会走 onPause（不 onStop，UVC 相机保持打开），
        // 这里停掉 :GU# 状态轮询，避免和极轴页自己的赤道仪读数指令抢同一条串口。
        statusPollJob?.cancel()
        statusPollJob = null
        super.onPause()
    }

    override fun onStop() {
        hudGesture.reset()
        BugReportLog.current?.record("activity", "visible=false")
        activityStarted = false
        renderBoard = false
        stopUnprotectedGuide()
        mainUvc?.setVisible(false)
        if (backgroundGuiding) GuideDiagnostics.emit("uvc_session") { "event=background\tguide=${engine.state}" }
        syncMainStatusPoll()
        super.onStop()
    }

    /** 待机状态胶囊：无错误显示「无错误」，赤道仪回报错误码时替换为对应原因。 */
    private fun updateMountErrorChip(errorCode: Int?) {
        val p = BeichenThemeState.currentPalette()
        val label = LimitAlarm.statusLabel(errorCode)
        when (engine.state) {
            GuideState.IDLE -> {
                b.tvState.text = label
                val hasErr = (errorCode ?: 0) != 0
                b.tvState.setTextColor((if (hasErr) p.danger else p.textSecondary).toAndroidInt())
            }
            GuideState.ERROR -> if (label != "无错误") {
                b.tvState.text = label
                b.tvState.setTextColor(p.danger.toAndroidInt())
            }
            else -> Unit
        }
    }

    private fun applyMountStatus(s: String) {
        val st = OnStepCmd.parseStatus(s)
        if (::engine.isInitialized) engine.observeMountStatus(st)
        lastStatus = st
        updateMountErrorChip(st.errorCode)
        val tracking = st.tracking
        val rate = st.trackingRate
        val goto = st.slewing
        val changed = tracking != mountTracking || rate != mountTrackingRate || goto != mountGoto
        mountTracking = tracking
        mountTrackingRate = rate
        mountGoto = goto
        if (changed || b.btnPadStop.alpha < 1f) {
            refreshPadUi()
            refreshTrackHoldUi()
            if (changed) appendLog("赤道仪状态：${if (tracking) "跟踪中" else "跟踪已停"}　${if (goto) "GOTO 中" else "GOTO 空闲"}")
        }
    }

    /** GOTO 进行中让「停GOTO」闪起来：不闪的话真机上根本注意不到还能停 */
    private fun setGotoBlink(on: Boolean) {
        if (on && !PhoneThermals.current.limitEffects) {
            if (gotoBlink?.isRunning == true) return
            gotoBlink = android.animation.ValueAnimator.ofFloat(1f, 0.25f).apply {
                duration = 620
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                addUpdateListener { b.btnPadStop.alpha = it.animatedValue as Float }
                start()
            }
        } else {
            gotoBlink?.cancel()
            gotoBlink = null
            b.btnPadStop.alpha = 1f
        }
    }

    /**
     * 一体式「追踪 + 防误触锁」胶囊：
     * - 锁图标嵌在追踪胶囊内部右侧；
     * - 锁定后整颗胶囊亮起琥珀色保护边框，收起下拉箭头，禁止打开追踪菜单并同步锁定方向键。
     */
    private fun refreshTrackHoldUi() {
        // 追踪状态属于赤道仪实时读数：只有连上并从 :GU# 读到状态后才显示开/关。
        // 未连接时显示中性的「未连接」，绝不亮绿点冒充"正在追踪"。
        val connected = Core.client.isReady()
        val on = connected && mountTracking
        val locked = prefs.padLocked
        val rate = mountTrackingRate
        val p = BeichenThemeState.currentPalette()
        val d = resources.displayMetrics.density

        overlayState.trackingOn = on
        overlayState.trackingRate = rate
        overlayState.mountConnected = connected

        val pillFill = when {
            !connected -> p.surface.toAndroidInt()
            on -> p.accentSoft.toAndroidInt()
            else -> p.surface.toAndroidInt()
        }
        val pillStroke = when {
            locked -> p.warn.toAndroidInt()
            connected && on -> p.borderAccent.copy(alpha = 0.45f).toAndroidInt()
            else -> p.borderSubtle.toAndroidInt()
        }
        b.trackPillGroup.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * d
            setColor(pillFill)
            setStroke((if (locked) 1.4f * d else 0.9f * d).toInt().coerceAtLeast(1), pillStroke)
        }

        val chevron = if (locked) "" else " ▾"
        updateTrackingDotUi(on, rate.shortLabel, chevron, locked, connected)
        refreshTrackingDotBlink(on, connected)

        b.trackPillDivider.setBackgroundColor(
            if (locked) p.warn.copy(alpha = 0.45f).toAndroidInt() else p.border.toAndroidInt()
        )

        b.btnPadLock.setImageResource(
            if (locked) com.beichen.guider.R.drawable.ic_lock_closed
            else com.beichen.guider.R.drawable.ic_lock_open
        )
        b.btnPadLock.imageTintList = android.content.res.ColorStateList.valueOf(
            if (locked) p.warn.toAndroidInt() else p.textSecondary.toAndroidInt()
        )
        b.btnPadLock.contentDescription = if (locked) "已锁定追踪与方向键，点击解锁" else "锁定追踪与方向键"
    }

    /**
     * 只更新「追踪」胶囊里的状态圆点。
     * 未连接赤道仪：中性空心圆 + 「未连接」，灰色常亮（不显示任何追踪状态）。
     * 已连接：追踪=绿色闪烁，不追踪=红色常亮。
     * 用 SpannableString 只给圆点上色，后面的速率/「追踪」文字保持主文字色。
     */
    private fun updateTrackingDotUi(
        on: Boolean,
        shortLabel: String,
        chevron: String,
        locked: Boolean,
        connected: Boolean = Core.client.isReady(),
    ) {
        val p = BeichenThemeState.currentPalette()
        val dot = if (connected) "●" else "○"
        val label = when {
            !connected -> " 未连接$chevron"
            on -> " ${shortLabel}$chevron"
            else -> " 追踪$chevron"
        }
        val baseColor = when {
            !connected -> p.textMuted
            on -> p.ok
            else -> p.danger
        }
        val alpha = if (connected && on) trackDotAlpha else 1.0f
        val dotColor = baseColor.copy(alpha = alpha).toAndroidInt()
        val sp = android.text.SpannableString(dot + label)
        sp.setSpan(android.text.style.ForegroundColorSpan(dotColor), 0, dot.length,
            android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.btnTrackHold.text = sp
        b.btnTrackHold.setTextColor(p.textPrimary.toAndroidInt())
        b.btnTrackHold.alpha = if (locked) 0.82f else 1.0f
    }

    /**
     * 启动/停止追踪圆点闪烁：仅连接且追踪中时绿点在 1.0/0.25 间慢闪（周期≈1.2s）。
     * 未连接或追踪停止时停闪烁，常亮（未连接灰、停止红）。
     */
    private fun refreshTrackingDotBlink(on: Boolean, connected: Boolean = Core.client.isReady()) {
        if (!connected || !on || PhoneThermals.current.limitEffects) {
            trackDotBlinkJob?.cancel()
            trackDotBlinkJob = null
            trackDotAlpha = 1.0f
            updateTrackingDotUi(on, mountTrackingRate.shortLabel,
                if (prefs.padLocked) "" else " ▾", prefs.padLocked, connected)
            return
        }
        if (trackDotBlinkJob?.isActive == true) return
        trackDotBlinkJob = lifecycleScope.launch {
            var bright = true
            while (isActive && mountTracking && Core.client.isReady()) {
                trackDotAlpha = if (bright) 1.0f else 0.25f
                bright = !bright
                updateTrackingDotUi(true, mountTrackingRate.shortLabel,
                    if (prefs.padLocked) "" else " ▾", prefs.padLocked, connected = true)
                kotlinx.coroutines.delay(600)
            }
        }
    }

    /** 开启或关闭赤道仪跟踪（带完整断链/拒单兜底） */
    private fun applyTrackingToggle(enable: Boolean) {
        if (!Core.client.isReady()) {
            toast("先连接赤道仪")
            return
        }
        lifecycleScope.launch {
            try {
                if (!enable) {
                    Core.client.fire(OnStepCmd.TRACK_OFF)
                    mountTracking = false
                    refreshTrackHoldUi()
                    appendLog("追踪：已发 :Td#，关闭跟踪")
                    toast("已停止追踪：赤道仪电机跟踪已关闭 (:Td#)")
                } else {
                    val rate = mountTrackingRate
                    Core.client.fire(rate.cmd)
                    val r = Core.client.safeCmd(OnStepCmd.TRACK_ON, 4000)?.trim()
                    delay(500)
                    val st = Core.client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
                    mountTracking = st?.tracking ?: (r != "0")
                    if (st != null) mountTrackingRate = st.trackingRate
                    refreshTrackHoldUi()
                    refreshPadUi()
                    appendLog(
                        when {
                            r == null -> "追踪：:Te# 没有回包（链路可能断了），按钮状态按 :GU# 回报显示"
                            r == "0" -> "追踪：赤道仪拒绝打开跟踪（:Te# 应答 0，检查限位/是否已停放）"
                            else -> "追踪：已发 ${rate.cmd}#（${rate.label}）+ :Te#（开跟踪），应答 $r"
                        }
                    )
                    toast(
                        when {
                            r == "0" -> "启动追踪失败：赤道仪拒绝（检查限位/是否已停放）"
                            r == null && mountTracking -> "已启动追踪（${rate.label}），未收到回包但状态显示跟踪中"
                            r == null -> "启动追踪指令已发出，未收到回包，请检查赤道仪"
                            else -> "已启动追踪：${rate.label} 跟踪运行中 (:Te#)"
                        }
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("追踪切换出错（已拦下，不会闪退）：${e.message}")
                toast("追踪指令出错：${e.message}")
            }
        }
    }

    /** 切换 OnStep 跟踪速率（恒星/月球/太阳/King） */
    private fun applyTrackingRate(rate: OnStepCmd.TrackingRate) {
        if (!Core.client.isReady()) {
            toast("先连接赤道仪")
            return
        }
        lifecycleScope.launch {
            try {
                Core.client.fire(rate.cmd)
                mountTrackingRate = rate
                refreshTrackHoldUi()
                delay(300)
                val st = Core.client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
                if (st != null) {
                    mountTracking = st.tracking
                    mountTrackingRate = st.trackingRate
                    refreshTrackHoldUi()
                }
                appendLog("跟踪速率：已切换为 ${rate.label}（${rate.cmd}#）")
                toast("已切换为${rate.label}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("速率切换出错：${e.message}")
                toast("速率切换出错：${e.message}")
            }
        }
    }

    /** 按住走、松手停：Down 发 :M<dir>#，Up/Cancel 发 :Q<dir>#（Guide.command.cpp:52-106） */
    private fun bindMovePad() {
        bindPadButton(b.btnPadN, 'n')
        bindPadButton(b.btnPadS, 's')
        bindPadButton(b.btnPadW, 'w')
        bindPadButton(b.btnPadE, 'e')
        b.btnPadStop.setOnClickListener { stopMount() }
        b.btnTrackHold.setOnClickListener {
            if (prefs.padLocked) {
                // 锁定态严禁打开追踪菜单，防误触把追踪关掉或切错速率
                toast("追踪与方向键已锁定，点右侧锁图标解锁")
                return@setOnClickListener
            }
            overlayState.trackingOn = mountTracking
            overlayState.trackingRate = mountTrackingRate
            overlayState.mountConnected = Core.client.isReady()
            overlayState.toolsOpen = false
            overlayState.settingsOpen = false
            overlayState.trackMenuOpen = true
        }
        b.btnPadGear.setOnClickListener { showGearChooser() }
        // 追踪 + 方向键一体防误触锁：锁住后禁止打开追踪菜单，同时禁用北/南/东/西方向键（只留 STOP 随时可用）
        b.btnPadLock.setOnClickListener {
            prefs.padLocked = !prefs.padLocked
            if (prefs.padLocked) {
                overlayState.trackMenuOpen = false
            }
            appendLog(
                if (prefs.padLocked) "已锁定追踪与方向键：禁止打开追踪菜单及方向键脉冲"
                else "已解锁追踪与方向键"
            )
            refreshPadUi()
        }
        refreshPadUi()
    }

    private fun bindPadButton(v: TextView, dir: Char) {
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (prefs.padLocked) {
                        // 锁住时按下就吃掉，绝不下发 :M<dir>#
                        toast("追踪与方向键已锁定，点顶栏锁图标解锁")
                        return@setOnTouchListener true
                    }
                    view.isPressed = true
                    startMove(dir)
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    stopMove(dir)
                    true
                }
                else -> false
            }
        }
    }

    private fun startMove(dir: Char) {
        if (!Core.client.isReady()) {
            toast("先连接赤道仪")
            return
        }
        val name = when (dir) {
            'n' -> "北"; 's' -> "南"; 'w' -> "西"; else -> "东"
        }
        appendLog("按住 $name ${prefs.moveGearText()}")
        lifecycleScope.launch { Core.client.fire(OnStepCmd.moveGuide(dir)) }
    }

    private fun stopMove(dir: Char) {
        if (!Core.client.isReady()) return
        lifecycleScope.launch { Core.client.fire(OnStepCmd.stopAxis(dir)) }
    }

    private fun showGearChooser() {
        val items = (0..9).map { idx ->
            val base = moveGearLabel(idx)
            if (idx <= 2) "$base（同时改脉冲导星速率）" else base
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("移动档位（按倍数选）")
            .setSingleChoiceItems(items, prefs.moveGearSelect) { d, which ->
                d.dismiss()
                prefs.moveGearSelect = which
                refreshPadUi()
                sendGear(which)
            }
            .setNegativeButton("取消", null)
            .showWithMountStop()
    }

    private fun sendGear(select: Int) {
        if (!Core.client.isReady()) {
            appendLog("档位 ${moveGearLabel(select)} 已记住，连上赤道仪后按下方向键即生效")
            return
        }
        lifecycleScope.launch {
            Core.client.fire(OnStepCmd.rateSelect(select))
            appendLog("移动档位 ${moveGearLabel(select)}")
            if (select <= 2) {
                // :R 在 1× 及以下会顺带改写 pulseRateSelect（Guide.command.cpp:183-186），读回来更正显示
                readGuideRate()
            }
        }
    }

    private fun refreshPadUi() {
        b.btnPadGear.text = prefs.moveGearText()
        b.btnDpadToggle.text = "✥ ${prefs.moveGearText()}"
        b.padBox.alpha = if (Core.client.isReady()) 1.0f else 0.55f

        val locked = prefs.padLocked
        val dimAlpha = if (locked) 0.35f else 1.0f
        b.btnPadN.alpha = dimAlpha
        b.btnPadS.alpha = dimAlpha
        b.btnPadE.alpha = dimAlpha
        b.btnPadW.alpha = dimAlpha

        setGotoBlink(Core.client.isReady() && mountGoto)
        refreshTrackHoldUi()
    }

    // ------------------------------------------------------------------ 状态

    private fun showSample(s: GuideSample) {
        b.traceView.addSample(s.plotRa, s.plotDec, angular = s.uvc)
        b.scatterView.addPoint(s.plotRa, s.plotDec, angular = s.uvc)
        lastErr = doubleArrayOf(s.raErrorPx, s.decErrorPx)

        val scale = s.arcsecPerPixel.takeIf { it > 0 } ?: engine.arcsecPerPixel()
        guideHistory.add(s, scale)
        val raArc = s.raErrorPx * scale
        val decArc = s.decErrorPx * scale
        applyRmsSize(false)
        b.tvRms.text = "RMS %s%.2f″".format(if (s.estimatedScale) "≈" else "", s.rmsArcsec)
        refreshHudHandleText()
        b.tvErr.text = "RA %+.2f″  DEC %+.2f″".format(raArc, decArc)
        server.notifyGuideStep(s)
    }

    private suspend fun refreshStatus() {
        val raw = Core.client.safeCmd(OnStepCmd.STATUS) ?: return
        lastStatus = OnStepCmd.parseStatus(raw)
    }

    /** 读赤道仪的脉冲导星速率（:GX90#），只读，不下发 */
    private suspend fun readGuideRate() {
        val x = Core.client.queryPulseRateX()
        if (x == null) {
            appendLog("导星速率未读到，沿用上次 %.2f×".format(prefs.pulseRateX))
            return
        }
        prefs.pulseRateX = x
        appendLog(
            "导星速率（读自赤道仪）：${prefs.pulseRateText()}" +
                if (prefs.pulseRateInRange) "" else "，${prefs.pulseRateVerdict()}（脉冲导星常规 0.25×–1.00×）"
        )
        updateGuideInfo()
        onRateUpdated?.invoke()
    }

    /** 速率判定色：正常绿、偏慢黄、超范围红 */
    private fun rateColorRes(): Int = when {
        prefs.pulseRateX > 1.001 || prefs.pulseRateX < 0.249 -> com.beichen.guider.R.color.danger
        prefs.pulseRateX < 0.499 -> com.beichen.guider.R.color.warn
        else -> com.beichen.guider.R.color.ok
    }

    /** 点判定词弹出的说明：讲清 1X 为什么是上限、PHD2 的合法区间 */
    private fun showRateHelp() {
        AlertDialog.Builder(this)
            .setTitle("导星速率 ${prefs.pulseRateText()}　${prefs.pulseRateVerdict()}")
            .setMessage(
                "1.00× 是脉冲导星的上限。赤道仪固件只在这一档及以下（0.25× / 0.50× / 1.00×）才会把该速率用于毫秒脉冲；" +
                    "更快的档位是给持续移动（找星、对焦、居中）用的，不是导星脉冲。\n\n" +
                    "PHD2 认的合法区间是 0.10×–1.20×，超出会被判为无效速率，并提示重新校准。\n\n" +
                    "常用值是 0.50×：校准步长适中、脉冲长度合适。0.25× 偏慢，低于 0.50× 时 PHD2 也会给出提醒。\n\n" +
                    "这个读数只读不写，来自赤道仪自身的脉冲导星设置。若显示超出 1.00×，说明赤道仪端该项不是标准脉冲速率；" +
                    "本机会照读数换算脉冲毫秒，同样的星点偏差只需要 1.00× 时 %.0f%% 的脉冲时长，走过的位移却是它的 %.0f%%。" +
                    "建议在赤道仪端恢复为 0.50× 或 1.00×。"
                    .format(
                        100.0 / prefs.pulseRateX.coerceAtLeast(0.001),
                        prefs.pulseRateX.coerceAtLeast(0.001) * 100.0
                    )
            )
            .setPositiveButton("好", null)
            .showWithMountStop()
    }

    /**
     * 校准 / 导星前的速率前置检查：超出 0.25×–1.00× 就弹一次确认，
     * 说明换算会差多少倍，用户点「继续」才执行。
     */
    private fun confirmRateThen(what: String, action: () -> Unit) {
        fun start() {
            if (darkCapturing) toast("请先停止暗场采集") else action()
        }
        if (prefs.pulseRateInRange) {
            start()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("导星速率超出范围")
            .setMessage(
                "当前读到的导星速率是 ${prefs.pulseRateText()}，不在脉冲导星常规范围 0.25×–1.00×。\n\n" +
                    "本次${what}会按这个读数换算脉冲毫秒：同样的星点偏差只需要 1.00× 时 %.0f%% 的脉冲时长，" +
                    "但每一毫秒走过的位移是 1.00× 的 %.0f%%。\n\n" +
                    "建议先在赤道仪端把脉冲导星速率恢复为 0.50× 或 1.00×，再重新校准。仍要继续吗？"
                    .format(
                        100.0 / prefs.pulseRateX.coerceAtLeast(0.001),
                        prefs.pulseRateX.coerceAtLeast(0.001) * 100.0
                    )
            )
            .setPositiveButton("继续") { _, _ -> start() }
            .setNegativeButton("取消", null)
            .showWithMountStop()
    }

    /**
     * 只「读」不「写」：连上赤道仪之后绝不能自己开跟踪。
     * 之前的 ensureTracking() 会在连上时发现没在跟踪就补发 :TQ# + :Te#，
     * 结果用户什么都没按，赤道仪就自己转起来了——这版改成纯读状态并记日志。
     */
    private suspend fun reportTracking() {
        val raw = Core.client.safeCmd(OnStepCmd.STATUS)
        val st = raw?.let { OnStepCmd.parseStatus(it) }
        lastStatus = st
        if (st != null) {
            mountTracking = st.tracking
            mountTrackingRate = st.trackingRate
            refreshTrackHoldUi()
            refreshPadUi()
            appendLog("赤道仪当前跟踪状态：${if (st.tracking) "开 · ${st.trackingRate.label}（固件自己开着的，不按按钮不会改）" else "关"}　GOTO：${if (st.slewing) "是" else "否"}")
        } else {
            appendLog("赤道仪状态未读到（:GU# 没有回包），追踪按钮先按上次读到的值显示")
        }
        delay(200)
        refreshStatus()
    }

    /**
     * 导星的先决条件：真的没在跟踪才补开（只在用户按「开始导星」时调用）。
     * 全部走 safeCmd / fire，任何异常都不往外抛。
     */
    private suspend fun ensureTrackingForGuide() {
        val raw = Core.client.safeCmd(OnStepCmd.STATUS)
        val st = raw?.let { OnStepCmd.parseStatus(it) }
        lastStatus = st
        if (st != null && !st.tracking) {
            Core.client.fire(OnStepCmd.TRACK_SIDEREAL)
            Core.client.safeCmd(OnStepCmd.TRACK_ON, 4000)
            delay(400)
            val again = Core.client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
            mountTracking = again?.tracking ?: true
            refreshTrackHoldUi()
            refreshPadUi()
            appendLog("开始导星前：赤道仪原先没在跟踪，已补发 :TQ# + :Te#")
        }
    }

    private fun updateStars(stars: List<Star>, target: Star?) {
        // 相机没在出帧（拔掉 / 卡死 / 刚启动）时，上一轮的星点和锁定点全是过期数据，
        // 留着会把靶心画到画面外 —— 直接清空，靶心回画面正中（PHD2 没锁定时也是画在中心）
        if (!FrameHub.isCameraFresh()) {
            b.overlay.clearLock()
            overlayState.starPeak = null
            b.starImage.update(null, null)
            b.starImage.updateInfo("", false)
            b.tvStarLine.text = "没有相机画面"
            b.tvStarLine.setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
            return
        }
        val f = FrameHub.latest
        b.overlay.updateStars(stars, target, f?.width ?: 0, f?.height ?: 0, engine.lockIsManual)
        b.overlay.lost = engine.starLost
        val lock = target ?: engine.lockPosition()?.let { Star(it[0], it[1], 0.0, 0) }
        b.starImage.update(lock, f)

        // 取本次实际匹配的星点。点选和校准时尚未登记到跟踪器，不能沿用旧主星读数。
        val m = engine.monitor
        val peak = target?.sourcePeak
        overlayState.starPeak = peak
        b.starImage.updateInfo(m?.brief() ?: "", engine.starLost)
        val line = SpannableStringBuilder()
        when {
            engine.starLost -> line.append("正在找回主星　检出 ${m?.detected ?: 0} 颗，可点星或自动选星")
            peak == null -> line.append("主星峰值 —　检出 ${stars.size} 颗")
            else -> {
                // PHD2：饱和时在 SNR 左边用红字标出来（手册 p6）
                if (target.saturated) {
                    line.append("饱和")
                    line.setSpan(
                        ForegroundColorSpan(getColor(com.beichen.guider.R.color.danger)),
                        0, 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    line.append("　")
                }
                line.append(peak.label)
                line.append("   SNR ")
                val s0 = line.length
                line.append("%.1f".format(target.snr))
                // PHD2：SNR 低于 10 变黄预警（手册 p6）；低于 AutoFind 门槛 6 直接红
                val snrColor = when {
                    target.snr < 6.0 -> getColor(com.beichen.guider.R.color.danger)
                    target.snr < 10.0 -> getColor(com.beichen.guider.R.color.warn)
                    else -> null
                }
                if (snrColor != null) {
                    line.setSpan(ForegroundColorSpan(snrColor), s0, line.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.append("   HFD %.1f".format(target.hfd))
                if (m != null && m.starsTotal > 0) line.append("   用星 ${m.countText}")
            }
        }
        b.tvStarLine.text = line
        val pStar = BeichenThemeState.currentPalette()
        b.tvStarLine.setTextColor(
            if (engine.starLost) pStar.danger.toAndroidInt() else pStar.textSecondary.toAndroidInt()
        )
    }

    private fun updateGuideState(st: GuideState) {
        if (isDestroyed) return
        guideHistory.transition(st, android.os.SystemClock.elapsedRealtime())
        syncGuideBackground()
        val p = BeichenThemeState.currentPalette()
        if (st != GuideState.ASSISTANT) {
            assistantTickerJob?.cancel()
            assistantTickerJob = null
        }
        when (st) {
            GuideState.IDLE -> {
                b.btnGuide.text = "开始导星"
                val errCode = lastStatus?.errorCode
                val hasErr = (errCode ?: 0) != 0
                b.tvState.text = LimitAlarm.statusLabel(errCode)
                b.tvState.setTextColor((if (hasErr) p.danger else p.textSecondary).toAndroidInt())
            }
            GuideState.ACQUIRING -> {
                b.btnGuide.text = "停止锁定"
                b.tvState.text = "锁定星点…"
                b.tvState.setTextColor(p.accent.toAndroidInt())
            }
            GuideState.CALIBRATING -> {
                b.btnGuide.text = "停止校准"
                b.tvState.text = "校准中"
                b.tvState.setTextColor(p.accent.toAndroidInt())
                applyRmsSize(true)
                b.tvRms.text = engine.calibStatus.ifEmpty { "校准：准备…" }
                refreshHudHandleText()
            }
            GuideState.GUIDING -> {
                b.btnGuide.text = "停止导星"
                b.tvState.text = "导星中"
                b.tvState.setTextColor(p.accent.toAndroidInt())
            }
            GuideState.ASSISTANT -> {
                b.btnGuide.text = "停止测量"
                b.tvState.text = assistantStateText()
                b.tvState.setTextColor(p.accent.toAndroidInt())
                if (assistantTickerJob?.isActive != true) {
                    assistantTickerJob = lifecycleScope.launch {
                        while (isActive && engine.state == GuideState.ASSISTANT) {
                            b.tvState.text = assistantStateText()
                            delay(200)
                        }
                    }
                }
            }
            GuideState.STAR_LOST -> {
                b.btnGuide.text = "停止导星"
                b.tvState.text = "被导星丢失"
                b.tvState.setTextColor(p.danger.toAndroidInt())
            }
            GuideState.ERROR -> {
                b.btnGuide.text = "开始导星"
                b.tvState.text = "出错"
                b.tvState.setTextColor(p.danger.toAndroidInt())
            }
        }
        // 导星/校准期间按偏好锁定方向，防止手机平放托盘时误翻转
        val guidingActive = st == GuideState.GUIDING || st == GuideState.STAR_LOST || st == GuideState.CALIBRATING ||
            st == GuideState.ACQUIRING || st == GuideState.ASSISTANT
        applyOrientationPreference(
            mode = prefs.orientationMode,
            forceLock = prefs.lockOrientationWhileGuiding && guidingActive,
        )
        server.notifyAppState(st)
        updateButtons()
        // 本机和远程启动都从新会话开始。丢星回捕、重复请求稳定时保留本次曲线。
        if (st != lastGuideState && (st == GuideState.ACQUIRING || st == GuideState.CALIBRATING)) {
            b.traceView.clear()
            b.scatterView.clear()
            lastErr = null
        }
        lastGuideState = st
        // 校准结束/中断后把「校准进度」那行还原成常规的 RMS/比例行
        if (st != GuideState.CALIBRATING) updateGuideInfo()
    }

    private var lastGuideState: GuideState = GuideState.IDLE
    private var assistantTickerJob: Job? = null

    private fun assistantStateText(): String {
        val remain = engine.assistantRemainingSec.coerceAtLeast(0)
        return if (remain > 0) "漂移采样 剩余 ${remain}s" else engine.assistantStage
    }

    /** 误差栏基准字号（横竖屏/字体缩放各不同）；校准进度那行改用小字避免省略号 */
    private var rmsBaseSize = 19f

    private fun applyRmsSize(calibrating: Boolean) {
        b.tvRms.textSize = if (calibrating) (rmsBaseSize * 0.68f).coerceAtLeast(12f) else rmsBaseSize
    }


    private fun updateButtons() {
        refreshGuideIntro()
        b.btnGuide.isEnabled = true
        // 连上之后「连接」按钮整块变绿，不用再眯着眼去看右上角那个小标签
        val ready = Core.client.isReady()
        val okBg = getColor(com.beichen.guider.R.color.ok)
        val panel2 = getColor(com.beichen.guider.R.color.bg_panel_2)
        val states = arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf())
        if (ready) {
            b.btnConnect.text = "已连接"
            b.btnConnect.backgroundTintList =
                android.content.res.ColorStateList(states, intArrayOf(dimColor(okBg), okBg))
            b.btnConnect.setTextColor(
                android.content.res.ColorStateList(states, intArrayOf(0xFF06281A.toInt(), 0xFF06281A.toInt()))
            )
        } else {
            b.btnConnect.text = "连接"
            b.btnConnect.backgroundTintList =
                android.content.res.ColorStateList(states, intArrayOf(dimColor(panel2), panel2))
            b.btnConnect.setTextColor(
                android.content.res.ColorStateList(
                    states,
                    intArrayOf(
                        0xFF04231F.toInt(),
                        getColor(com.beichen.guider.R.color.text_primary)
                    )
                )
            )
        }
        refreshPadUi()
    }

    private fun updateGuideInfo() {
        applyRmsSize(false)
        b.tvRms.text = "RMS —"
        refreshHudHandleText()
        val estimated = useUvc && engine.uvcSampling.scale()?.anchored != true
        b.tvErr.text = "%s%.2f″/px · %s".format(
            if (estimated) "≈" else "", engine.arcsecPerPixel(),
            prefs.pulseRateText().substringBefore("（"),
        )
    }

    private fun appendLog(line: String) {
        if (line.isEmpty()) return
        if (logLines.size >= 8) logLines.removeFirst()
        logLines.addLast(line)
        b.tvLog.text = line
        b.tvLogPortrait.text = logLines.takeLast(3).reversed().joinToString("\n")
    }

    private fun dimColor(c: Int) = (c and 0x00FFFFFF) or 0x59000000

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ────────── 指令监视（原始收发通道） ──────────

    /** 收一条原始通道记录：冒头写到「指令监视」那个窗口里，同时刷新统计行 */
    private fun appendIo(line: String) {
        if (line.isEmpty()) return
        if (ioLines.size >= 300) ioLines.removeFirst()
        ioLines.addLast(line)
        cmdIoText?.let { t ->
            t.text = ioLines.joinToString("\n")
            (t.parent as? ScrollView)?.post { (t.parent as? ScrollView)?.fullScroll(View.FOCUS_DOWN) }
        }
        cmdStatText?.text = ioStatText()
    }

    private fun ioStatText(): String {
        val c = Core.client
        val rtt = if (c.lastRttMs < 0) "—" else "${c.lastRttMs}ms"
        val mode = if (c.demoMode) "演示模式（模拟赤道仪，不接真机）" else c.linkName
        return "链路：$mode\n已发 ${c.txCount} 条 · 收到应答 ${c.rxCount} 条 · 超时 ${c.timeoutCount} 条 · 最近往返 $rtt"
    }

    /**
     * 指令监视：把每条命令的原文、回包、往返耗时逐条列出来。
     * 真机上「有没有送到赤道仪」就看这一屏：
     *  - 有 → 行 + 紧跟 ← 行（带往返毫秒）= 发出去了，赤道仪也答了；
     *  - 只有 → 行、没有 ← 行、还带 ✖ = 写出去了但对端没应答（线/波特率/端口/固件问题）。
     */
    private fun showCmdMonitor() {
        cmdDialog?.dismiss()
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (4 * dp).toInt())
        }
        val stat = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
            text = ioStatText()
        }
        val io = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            text = if (ioLines.isEmpty()) "还没有收发记录。点「链路自检」发几条查询试试。" else ioLines.joinToString("\n")
        }
        val sv = ScrollView(this).apply {
            addView(io)
            isFillViewport = true
        }
        root.addView(stat, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 自检/清空做成窗口里的小按钮（放在上面，避免被列表挤到屏幕外）：点完窗口不关，结果就在下面这块里看
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCheck = android.widget.Button(this).apply {
            text = "链路自检"
            textSize = 13f
            setOnClickListener { runLinkSelfCheck() }
        }
        val btnClear = android.widget.Button(this).apply {
            text = "清空"
            textSize = 13f
            setOnClickListener {
                ioLines.clear()
                cmdIoText?.text = "已清空"
                cmdStatText?.text = ioStatText()
            }
        }
        btnRow.addView(btnCheck, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(btnClear, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (4 * dp).toInt() })

        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (dp * 240).toInt()).apply { topMargin = (6 * dp).toInt() })

        cmdStatText = stat
        cmdIoText = io
        cmdDialog = AlertDialog.Builder(this)
            .setTitle("指令监视（原始收发）")
            .setView(root)
            .setNegativeButton("关闭", null)
            .create()
        cmdDialog?.showWithMountStop()
    }

    /**
     * 链路自检：连着发 5 条「一定要有回包」的查询。
     *  - :GVN# 固件版本 —— 对端答得上来，才说明这条线上挂的确实是 OnStep 固件；
     *  - :GU#  状态字 —— 回包里能读到跟踪/转动/停靠，是「赤道仪真的在执行」的直接证据；
     *  - :GX90# 脉冲导星速率、:GR#/:GD# 赤经赤纬 —— 数据合理说明固件在正常跑。
     */
    private fun runLinkSelfCheck() {
        if (!Core.client.isReady()) { toast("先连接赤道仪"); return }
        lifecycleScope.launch {
            appendIo("── 链路自检开始 ──")
            val v = Core.client.safeCmd(OnStepCmd.VERSION, 3000)
            appendIo(if (v.isNullOrBlank()) "  ✖ 固件版本无应答：这条线可能没接到 OnStep（查波特率/端口/线序）"
            else "  ✔ 固件版本 $v —— 对端确认是 OnStep 固件")
            val st = Core.client.safeCmd(OnStepCmd.STATUS, 3000)
            if (st.isNullOrBlank()) {
                appendIo("  ✖ :GU 状态无应答")
            } else {
                val s = OnStepCmd.parseStatus(st)
                appendIo("  ✔ 状态 ${s.describe().replace("\n", " / ")}")
            }
            val rate = Core.client.safeCmd(OnStepCmd.PULSE_RATE, 3000)
            appendIo(if (rate.isNullOrBlank()) "  ✖ 脉冲速率无应答" else "  ✔ 脉冲导星速率 ${rate.trim()}×（恒星级）")
            val ra = Core.client.safeCmd(OnStepCmd.RA, 3000)
            val dec = Core.client.safeCmd(OnStepCmd.DEC, 3000)
            appendIo(if (ra.isNullOrBlank() && dec.isNullOrBlank()) "  ✖ 赤经赤纬无应答" else "  ✔ 赤经 ${ra ?: "—"}  赤纬 ${dec ?: "—"}")
            appendIo("── 自检结束：上面每条 ✔ 都代表一次完整往返（发出 + 赤道仪应答）──")
        }
    }

    /** 丢星提示音：PHD2 在导星中丢星会响一声（guider.cpp:1354-1355 wxBell） */
    private fun beepLost() {
        runCatching {
            val t = tone ?: android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80).also { tone = it }
            t.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 400)
        }
    }

    // ------------------------------------------------------------------ 工具：校准数据 / 导星助手 / OTG 扫描

    internal fun stopMount() {
        motorFocus.cancel()
        (tabFragment(BeichenTab.SKYCHART) as? StelSkyFragment)?.cancelPendingGoto()
        (tabFragment(BeichenTab.MOUNT) as? MountControlFragment)?.cancelPendingGoto()
        if (!Core.client.isReady()) {
            toast("赤道仪未连接，未发送 STOP")
            return
        }
        toast("已请求停止 GOTO 和导星脉冲，跟踪保持不变")
        lifecycleScope.launch {
            Core.client.fire(OnStepCmd.STOP_ALL)
            appendLog("请求停 GOTO（:Q#：停 GOTO/导星脉冲；跟踪继续，要停转按「停止追踪」）")
            mountGoto = false
            setGotoBlink(false)
        }
    }

    private var consoleNumber by mutableStateOf<ConsoleNumber?>(null)
    internal fun showNumberPad(number: ConsoleNumber) { consoleNumber = number }

    private fun diagnosticsSnapshot(sampler: DeveloperSampler): DeveloperSnapshot {
        val frame = FrameHub.latest
        val source = when {
            prefs.demoMode -> "Demo"
            useAstroCam -> astroCam?.currentCaps?.vendor?.name ?: "Astro"
            useUvc -> "UVC"
            cam?.isRunning == true -> "Camera2"
            else -> "未连接"
        }
        val main = mainAstro?.target?.vendor?.name ?: when {
            mainUvc != null -> "UVC"
            Core.frelitActive -> "FReLIT"
            Core.polarDslr.value != null -> "PTP"
            else -> "未连接"
        }
        val dark = when {
            darkCapturing -> "采集中"
            prefs.defectMapEnabled -> defectStatus(frame?.let(::darkKey))
            !prefs.darkEnabled -> "关闭"
            frame != null && DarkFrameManager.current()?.key?.matches(darkKey(frame)) == true -> "匹配"
            else -> "未匹配"
        }
        val uvc = if (useUvc) UvcFormats.formatLabel(uvcFragment()?.currentFormat() ?: UvcFormats.FRAME_UNKNOWN) else null
        return sampler.read(prefs, engine, source, astroCam.takeIf { useAstroCam }, main, dark, frame, uvc)
    }

    private fun installComposeConsoleOverlays() {
        val updates = com.beichen.guider.update.AppUpdates(this) {
            tourActive || observationBusy() || engine.state != GuideState.IDLE
        }
        overlayState.updates = updates
        val sampler = DeveloperSampler()
        val developer = DeveloperTools(this, prefs, "${updates.local.name} (${updates.local.code})",
            { diagnosticsSnapshot(sampler) }, { diagnosticsFile.launch(it) })
        overlayState.developer = developer
        b.tvBrandName.setOnClickListener { developer.tapVersion { updates.open() } }
        b.ivBrandIcon.setOnClickListener { updates.open() }
        b.btnNightCompose.setContent { MainNightModeChip() }
        b.landTabBar.setContent {
            // 只使用左右固定控件测量后真正剩下的宽度，连接名或字号改变也能重排。
            androidx.compose.foundation.layout.BoxWithConstraints(
                contentAlignment = androidx.compose.ui.Alignment.CenterEnd,
            ) {
                val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                // 预留导星菜单指示的位置，避免切页时整个导航栏改变宽度。
                val width = maxWidth.value
                BeichenLandscapeTabBar(
                    active = navigationTab,
                    glass = activeTab == BeichenTab.GUIDER || activeTab == BeichenTab.DSLR,
                    compact = width < 144 + 132 * scale,
                    iconsOnly = width < 108 + 84 * scale,
                    onGuideAction = ::openGuideAction,
                    onSelect = { tab -> selectTab(tab) },
                )
            }
        }
        b.portraitDock.setContent {
            BeichenPortraitDock(
                active = navigationTab,
                glass = activeTab == BeichenTab.GUIDER || activeTab == BeichenTab.DSLR,
                onSelect = { tab -> selectTab(tab) },
                onGuideAction = ::openGuideAction,
                onMore = { showTools() },
            )
        }

        val callbacks = MainOverlayCallbacks(
            onCameraSource = { showUsbScan() },
            onObservationBoard = ::openObservationBoard,
            onSaveObserving = ::saveObserving,
            onStarMonitor = { showStarMonitor() },
            onCalibData = { showCalibrationData() },
            onLinkSummary = ::showLinkSummary,
            onAssistant = { openGuideAction(GuideMenuAction.ASSISTANT) },
            onMeasure = ::runAssistant,
            onFinishSampling = { engine.finishAssistantSampling() },
            onAbortAssistant = {
                if (engine.state == GuideState.ASSISTANT) {
                    val moving = engine.assistantRemainingSec == 0
                    engine.stop()
                    if (moving) lifecycleScope.launch { Core.client.fire(OnStepCmd.STOP_ALL) }
                    refreshGuideIntro()
                }
            },
            onMonitorEnabled = { prefs.polarMonitorEnabled = it; refreshAssistant() },
            onAssistantEncoders = { enabled ->
                if (engine.state != GuideState.ASSISTANT && overlayState.assistant.profile == assistantProfile()) {
                    prefs.setAssistantEncoders(assistantProfile(), enabled)
                    refreshAssistant()
                }
            },
            onApplyAssistant = ::applyAssistant,
            onPolarAlign = { polarAlignment.launch(Intent(this@MainActivity, PolarAlignActivity::class.java)) },
            onDeviceProfiles = { showDeviceProfiles() },
            onRecalibrate = {
                if (!Core.client.isReady()) {
                    toast("先连接赤道仪")
                } else if (!FrameHub.isCameraFresh()) {
                    toast("没有相机画面")
                } else {
                    confirmRateThen("校准") { engine.startCalibration() }
                }
            },
            onClearCalibration = {
                if (currentIntro().step == GuideStep.ACTIVE) {
                    toast("请先停止当前导星任务，再清除校准数据")
                } else {
                    engine.clearCalibration()
                    appendLog("校准数据已清除，下次开始导星会自动重新校准")
                }
            },
            onClearStars = ::requestNewGuideStar,
            onCmdMonitor = { showCmdMonitor() },
            onCameraDiag = { showCameraDiag() },
            onStopTrackingConfirmed = {
                if (!Core.client.isReady()) {
                    toast("先连接赤道仪")
                } else {
                    lifecycleScope.launch {
                        Core.client.fire(OnStepCmd.TRACK_OFF)
                        appendLog("已请求停止跟踪。要恢复，请点顶栏追踪菜单 → 启动追踪")
                    }
                }
            },
            onResumeSidereal = {
                if (!Core.client.isReady()) {
                    toast("先连接赤道仪")
                } else {
                    lifecycleScope.launch {
                        Core.client.fire(OnStepCmd.TRACK_SIDEREAL)
                        appendLog("已发 :TQ#：恢复恒星时跟踪")
                    }
                }
            },
            onSwitchConnect = { startActivity(Intent(this, ConnectActivity::class.java)) },
            onDisconnectMount = {
                Core.disconnect()
                appendLog("已断开")
                updateButtons()
            },
            onRefreshGuideRate = {
                if (!Core.client.isReady()) {
                    toast("先连接赤道仪")
                } else {
                    lifecycleScope.launch {
                        readGuideRate()
                        syncOverlayRate()
                    }
                }
            },
            onShowRateHelp = { showRateHelp() },
            onSaveSettings = { s -> saveSettingsFromOverlay(s) },
            onUvcFormatChanged = { mode -> onUvcFormatDraftChanged(mode) },
            onToggleDemoQuick = { enabled ->
                if (prefs.demoMode != enabled) {
                    prefs.demoMode = enabled
                    overlayState.demoMode = enabled
                    applyDemoMode()
                }
            },
            onGuideIntro = ::openGuideIntro,
            onIntroAction = ::followGuideIntro,
            onChangeOrientationQuick = { mode ->
                prefs.orientationMode = mode
                applyOrientationPreference(mode, forceLock = false)
            },
            onToggleTrackingFromMenu = { enable -> applyTrackingToggle(enable) },
            onSelectTrackingRate = { rate -> applyTrackingRate(rate) },
            onLockFromTrackMenu = {
                prefs.padLocked = true
                appendLog("已锁定追踪与方向键：禁止打开追踪菜单及方向键脉冲")
                refreshPadUi()
            },
            onChangeCameraSourceMode = { mode ->
                prefs.cameraSourceMode = mode
                overlayState.cameraSourceMode = mode
                val m = CameraSourceMode.fromId(mode)
                appendLog("导星相机识别策略切换为：${m.shortLabel}")
                when (m) {
                    CameraSourceMode.AUTO -> {
                        if (!prefs.demoMode && !useAstroCam && !useUvc && cam?.isRunning != true) autoOpenCamera()
                    }
                    CameraSourceMode.ASTRO_SDK -> {
                        val cand = astroCam?.findFirstCandidate()
                        if (cand != null) {
                            chooseAstro(cand)
                        } else {
                            toast("当前未自动识别到支持的天文相机，可在下方 USB 列表手动指定驱动")
                        }
                    }
                    CameraSourceMode.UVC -> selectUvcDevice()
                    CameraSourceMode.CAMERA2 -> {
                        if (!hasCameraPermission()) {
                            requestCameraPermission()
                        } else {
                            val ext = ExtCam.list(this).firstOrNull { it.external }
                            if (ext != null) openCam(ext.id)
                            else toast("系统未报告外部 Camera2 设备，可在下方选择内置摄像头")
                        }
                    }
                }
                refreshCameraScan()
            },
            onRefreshCameraScan = { refreshCameraScan() },
            onConnectAstroDevice = { dev, vendor ->
                val prod = runCatching { dev.productName }.getOrNull().takeUnless { it.isNullOrBlank() }
                    ?: vendor.displayName
                chooseAstro(AstroDeviceCandidate(dev, vendor, dev.vendorId, dev.productId, prod))
            },
            onRequestUsbPermission = { dev ->
                overlayState.cameraSourceOpen = false
                val info = UsbScan.scan(this).firstOrNull { it.device.deviceId == dev.deviceId }
                val vendor = info?.astroVendor
                if (vendor != null) {
                    chooseAstro(AstroDeviceCandidate(dev, vendor, dev.vendorId, dev.productId, info.product ?: vendor.displayName))
                } else {
                    requestUsbPermission(dev)
                }
            },
            onConnectUvcCamera = ::chooseUvc,
            onConnectPtpCamera = { dev ->
                val current = UsbScan.scan(this).firstOrNull {
                    it.device == dev && it.vid == dev.vendorId && it.pid == dev.productId && it.ptpName != null
                }
                if (current != null) routePtpDeviceToDslrTab(current.device) else {
                    refreshCameraScan()
                    toast("主相机已拔出，请重新选择")
                }
            },
            onOneTapConnectCamera = {
                overlayState.cameraSourceOpen = false
                oneTapConnectCamera()
            },
            onConnectSystemCamera = { id ->
                overlayState.cameraSourceOpen = false
                openCam(id)
            },
            onRequestSystemCameraPermission = { requestCameraPermission() },
            onCopyUsbDiagnostics = {
                copyToClipboard(UsbScan.diagnosticText(this))
                toast("诊断信息已复制到剪贴板")
            },
            onDisconnectGuideCamera = {
                disconnectGuideCamera()
                refreshCameraScan()
            },
            onSelectAlgo = { forRa, idx ->
                val clamped = idx.coerceIn(0, algoNames.lastIndex)
                // PHD2 / 靛空台：预测 PEC 只用于 RA；DEC 不提供，选到也回退抵抗切换
                val decPecRejected = !forRa && clamped == 5
                val target = if (decPecRejected) 4 else clamped
                if (forRa) {
                    prefs.raAlgo = target
                    overlayState.raAlgo = target
                } else {
                    prefs.decAlgo = target
                    overlayState.decAlgo = target
                }
                refreshAlgoStrip()
                if (decPecRejected) {
                    appendLog("DEC 不支持预测 PEC（PHD2 的 PPEC 仅用于 RA），已改为 抵抗切换")
                } else {
                    appendLog("${if (forRa) "RA" else "DEC"} 算法改为 ${algoNames[target]}")
                }
            },
            onSelectDecMode = { idx ->
                val labels = arrayOf("自动（双向修正）", "仅北", "仅南", "关闭")
                val clamped = idx.coerceIn(0, labels.lastIndex)
                prefs.decGuideMode = clamped
                overlayState.decGuideMode = clamped
                refreshAlgoStrip()
                appendLog("DEC 导星方向 = ${labels[clamped]}")
            },
        )

        onRateUpdated = { syncOverlayRate() }

        val algoCallbacks = buildAlgoCallbacks()
        val overlayView = androidx.compose.ui.platform.ComposeView(this).apply {
            setContent {
                // 不重挂相机预览。全屏页面打开时，键盘和读屏也不能激活下方的方向键。
                val drawHome = homeVisible || homeSliding
                val homeCovered = overlayState.toolsOpen || roleDialog != null
                val homeSite = rememberHomeSite(visible = homeVisible && !homeCovered, allowed = homeLocationAllowed)
                WallpaperLifecycle(overlayState, visible = drawHome || overlayState.toolsOpen)
                val reveal = afterHomeReveal?.let { prompts ->
                    rememberHomeReveal(
                        logo = launchLogo,
                        visible = homeVisible && !homeSliding && !homeCovered && !overlayState.blocksHomeGesture,
                        wallpaperReady = overlayState.wallpaper != null,
                    ) { completed ->
                        afterHomeReveal = null
                        if (completed) prompts()
                    }
                }
                if (drawHome || overlayState.toolsOpen) {
                    androidx.compose.runtime.DisposableEffect(b.root) {
                        val root = b.root
                        val accessibility = root.importantForAccessibility
                        val focusability = root.descendantFocusability
                        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        root.findFocus()?.clearFocus()
                        onDispose {
                            root.importantForAccessibility = accessibility
                            root.descendantFocusability = focusability
                        }
                    }
                }
                MainConsoleOverlayHost(overlayState, callbacks, prefs = prefs, algoCb = algoCallbacks) {
                    if (drawHome) HomeSlide(b.root, homeVisible, homeSliding, homeSlideByGesture, homeSwipe, ::finishHomeSlide) {
                        ObservationHome(
                            // 询问期间保留壁纸，急停和可访问控件由前景对话框提供。
                            covered = homeCovered || usagePromptOrigin != null,
                            wallpaper = overlayState.wallpaper,
                            reveal = reveal,
                            version = updates.local.name,
                            onVersion = { b.tvBrandName.performClick() },
                            onTools = { showTools() },
                            onFeedback = { showTools(ToolsPage.FEEDBACK) },
                            selectedTab = navigationTab,
                            onTab = ::openHomeTab,
                            site = homeSite,
                            scanCameras = ::homeCameras,
                            pickCamera = ::pickHomeCamera,
                            callbacks = callbacks,
                        )
                    }
                    if (homeVisible && !homeCovered) usagePromptOrigin?.let { origin ->
                        UsageConsentDialog(origin, ::answerUsagePrompt)
                    }
                }
                tourSession?.let { tour ->
                    AppTour(tour, overlayState.intro, b.root, ::tourView, ::visitTourStep,
                        { endTour(restoreTools = true) }, ::followGuideIntro)
                }
                androidx.compose.runtime.LaunchedEffect(updates.notice, developer.recording) {
                    b.tvBrandName.text = "V" + updates.local.name +
                        (if (updates.notice) " •" else "") + (if (developer.recording) " ●" else "")
                }
                roleDialog?.let { target ->
                    com.beichen.guider.ui.theme.BeichenTheme {
                        AstroRoleDialog(target.productName, target.device.deviceId,
                            roleConflict(target, AstroRole.GUIDE), roleConflict(target, AstroRole.MAIN), uvc = target.astro == null) {
                            decideCamera(target, it)
                        }
                    }
                }
                if (showUvcNoise) com.beichen.guider.ui.theme.BeichenTheme {
                    UvcNoiseDialog(prefs, onDismiss = { showUvcNoise = false }) { options, whitePoint ->
                        val changed = options != prefs.uvcDenoise
                        if (changed && (darkCapturing || engine.state != GuideState.IDLE && engine.state != GuideState.ERROR)) {
                            toast("请先停止导星、校准或暗场采集，再修改降噪。预览亮度可单独调整。")
                        } else {
                            if (changed) {
                                prefs.uvcDenoise = options
                                FrameHub.configureUvc(options)
                                appendLog("UVC 降噪已更新 · 最多 ${options.frames} 帧 · 热像素${if (options.hotPixels) "开" else "关"} · 中值${if (options.median) "开" else "关"}")
                            }
                            prefs.uvcWhitePoint = whitePoint
                            FrameHub.latest?.takeIf { it.uvcSamples > 0 && FrameHub.isCameraFresh() }?.let {
                                renderLiveFrame(it, livePreviewGeneration)
                            }
                            showUvcNoise = false
                        }
                    }
                }
                consoleNumber?.let { request ->
                    com.beichen.guider.ui.theme.BeichenTheme {
                        com.beichen.guider.ui.components.BeichenKeypadDialog(
                            title = request.title, initialValue = request.initial,
                            allowSign = request.signed, allowDecimal = request.decimal,
                            onConfirm = { consoleNumber = null; request.save(it) },
                            onDismiss = { consoleNumber = null },
                        )
                    }
                }
            }
        }
        addContentView(
            overlayView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    private fun syncOverlayRate() {
        overlayState.rateText = prefs.pulseRateText()
        overlayState.rateVerdict = prefs.pulseRateVerdict()
        overlayState.rateInRange = prefs.pulseRateInRange
    }

    private fun showTools(page: ToolsPage = ToolsPage.TOOLS) {
        overlayState.intro = currentIntro()
        overlayState.settingsOpen = false
        overlayState.openTools(page)
    }

    private fun showLinkSummary() {
        val link = if (Core.client.isReady()) b.tvLinkStatus.text else "未连接"
        val camera = if (toupStreamActive()) {
            toupCameraHint(FrameHub.isStreamFresh(), astroCam?.recovering == true)
                ?: overlayState.activeCameraProfile.viewfinderBadgeText(lastActualW, lastActualH)
        } else if (FrameHub.isCameraFresh()) {
            overlayState.activeCameraProfile.viewfinderBadgeText(lastActualW, lastActualH)
        } else "暂无画面"
        overlayState.linkInfoText =
            "赤道仪：$link\n导星相机：$camera\n\n" +
                "比例：%.2f″/px（%.0fmm / %.2fµm / bin%d）\n".format(
                    engine.arcsecPerPixel(), prefs.focalMm, prefs.pixelUm, prefs.binning
                ) +
                "导星速率：${prefs.pulseRateText()}  ${prefs.pulseRateVerdict()}\n" +
                "算法：${engine.algorithmText()}\n" +
                "校准：${engine.calibrationText}\n" +
                "服务器：${if (server.running) "已开启（端口 ${GuideServer.PORT}）" else "未开启"}"
    }

    // ------------------------------------------------------------------ 设备配置

    /**
     * 首启向导：一台设备都没存过，就先带用户把「焦距 + 像元」存成一套。
     * 之后换镜子/换相机只要切设备，不用再手抄参数、也不用去猜上次校准时用的是什么光学。
     */
    private fun maybeShowDeviceWizard() {
        if (DeviceStore.wizardDone(this)) return
        if (DeviceStore.all(this).isNotEmpty()) return
        b.root.post { showDeviceWizard(null) }
    }

    /** 当前相机分辨率：优先问 UVC 实时值，问不到就退回参数里存的 */
    private fun camSizeNow(): Pair<Int, Int> {
        val sz = runCatching { uvcFragment()?.currentSize() }.getOrNull()
        if (sz != null && sz.first > 0) return sz
        return prefs.camWidth to prefs.camHeight
    }

    /** 设备参数写回 Prefs 之后，界面该跟着变的都在这儿刷一遍 */
    private fun afterDeviceApplied() {
        applyCamSize()
        refreshExpoChip()
        refreshAlgoStrip()
        updateGuideInfo()
    }

    /** 新建 / 编辑设备：名字 + 焦距 + 像元 + binning，像元比例实时算给用户看 */
    private fun showDeviceWizard(prefill: DeviceProfile?) {
        val cam = camSizeNow()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(2), dp(18), dp(8))
        }

        fun label(t: String) {
            root.addView(TextView(this).apply {
                text = t
                textSize = 11f
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, dp(7), 0, dp(1))
            })
        }

        label("设备名字（换设备时靠它认）")
        val etName = EditText(this).apply {
            setText(prefill?.name ?: "我的导星设备")
            textSize = 14f
            setTextColor(getColor(R.color.text_primary))
        }
        root.addView(etName)

        label("导星镜焦距（mm）")
        val etFocal = EditText(this).apply {
            setText("%.1f".format(prefill?.focalMm ?: prefs.focalMm))
            textSize = 14f
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(getColor(R.color.text_primary))
        }
        root.addView(etFocal)

        label("相机像元尺寸（µm，单像元，不是 binning 后的等效值）")
        val etPixel = EditText(this).apply {
            setText("%.2f".format(prefill?.pixelUm ?: prefs.pixelUm))
            textSize = 14f
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(getColor(R.color.text_primary))
        }
        root.addView(etPixel)

        label("Binning（1 = 不合并；2 = 2×2 合并，等效像元翻倍）")
        val etBin = EditText(this).apply {
            setText("%d".format(prefill?.binning ?: prefs.binning))
            textSize = 14f
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(getColor(R.color.text_primary))
        }
        root.addView(etBin)

        val tvScale = TextView(this).apply {
            textSize = 12f
            setTextColor(getColor(R.color.accent))
            setPadding(0, dp(10), 0, 0)
        }
        root.addView(tvScale)

        fun refreshScale() {
            val f = etFocal.text.toString().toDoubleOrNull()
            val px = etPixel.text.toString().toDoubleOrNull()
            val bn = etBin.text.toString().toIntOrNull()?.coerceIn(1, 4) ?: 1
            tvScale.text = if (f != null && f > 1.0 && px != null && px > 0.0)
                "像元比例 %.2f″/px　（206.265 × %.2f µm × %d ÷ %.0f mm）"
                    .format(206.2648 * px * bn / f, px, bn, f)
            else "焦距要大于 1 mm、像元要大于 0，才能算像元比例"
        }

        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = refreshScale()
            override fun afterTextChanged(s: android.text.Editable?) {}
        }
        etFocal.addTextChangedListener(watcher)
        etPixel.addTextChangedListener(watcher)
        etBin.addTextChangedListener(watcher)
        refreshScale()

        root.addView(TextView(this).apply {
            text = "相机：%d×%d（按当前 UVC 实测值记，换分辨率后指纹会变，旧校准自然作废）"
                .format(cam.first, cam.second)
            textSize = 10.5f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(10), 0, dp(2))
        })

        val dlg = AlertDialog.Builder(this)
            .setTitle(if (prefill == null) "新建设备" else "编辑设备「${prefill.name}」")
            .setView(ScrollView(this).apply { addView(root) })
            .setPositiveButton("保存", null)
            .setNegativeButton(if (prefill == null) "稍后" else "取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val focal = etFocal.text.toString().toDoubleOrNull()
                val pixel = etPixel.text.toString().toDoubleOrNull()
                val bin = (etBin.text.toString().toIntOrNull() ?: 1).coerceIn(1, 4)
                if (focal == null || focal <= 1.0) {
                    toast("焦距要大于 1 mm"); return@setOnClickListener
                }
                if (pixel == null || pixel <= 0.0) {
                    toast("像元尺寸要大于 0 µm"); return@setOnClickListener
                }
                var name = etName.text.toString().trim()
                if (name.isEmpty()) name = "%.0fmm-%.2fµm".format(focal, pixel)
                if (prefill == null) {
                    // 重名不悄悄覆盖：自动加序号
                    var n = 2
                    val base = name
                    while (DeviceStore.find(this, name) != null) {
                        name = "$base ($n)"
                        n++
                    }
                }
                // 只有「焦距/像元/binning/导星速率/分辨率」全对得上时，当前这份校准才算这台的
                val fp = prefs.calibrationFingerprint(focal, pixel, bin, cam.first, cam.second)
                val keepCalib = prefs.calibrationRecord.isNotEmpty() &&
                    prefs.calibrationRecord.substringBefore(',') == fp
                val prof = DeviceProfile(
                    name = name,
                    focalMm = focal,
                    pixelUm = pixel,
                    binning = bin,
                    camWidth = cam.first,
                    camHeight = cam.second,
                    calibRecord = if (keepCalib) prefs.calibrationRecord else "",
                    updatedAt = System.currentTimeMillis(),
                )
                DeviceStore.upsert(this, prof)
                DeviceStore.setCurrent(this, name)
                DeviceStore.setWizardDone(this, true)
                DeviceStore.applyToPrefs(prof, prefs)
                afterDeviceApplied()
                if (keepCalib) {
                    engine.restoreCalibration()
                    appendLog("已保存设备「$name」：${prof.opticsText()}，校准数据一并保存")
                } else {
                    engine.clearCalibration()
                    appendLog("已保存设备「$name」：${prof.opticsText()}，这台还没可用校准，下次导星会重新校准")
                }
                dlg.dismiss()
            }
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                DeviceStore.setWizardDone(this, true)
                appendLog("之后可以在「工具中心 → 设备档案」里新建设备")
                dlg.dismiss()
            }
        }
        dlg.showWithMountStop()
    }

    /** 切到另一套设备：光学参数 + 该设备的校准一起换过来 */
    private fun switchToDevice(p: DeviceProfile) {
        if (engine.state != GuideState.IDLE) {
            toast("先停止导星/校准，再换设备")
            return
        }
        DeviceStore.applyToPrefs(p, prefs)
        DeviceStore.setCurrent(this, p.name)
        afterDeviceApplied()
        if (p.hasCalib && engine.restoreCalibration()) {
            appendLog("已切到设备「${p.name}」：${p.opticsText()}，并载入它自己的校准数据")
        } else {
            engine.clearCalibration()
            appendLog(
                "已切到设备「${p.name}」：${p.opticsText()}，" +
                    "这台还没有可用校准（或「自动加载校准」被关掉了），下次导星会重新校准"
            )
        }
        toast("已切到「${p.name}」")
    }

    /** 设备清单：切换 / 改参数 / 删除 */
    private fun showDeviceProfiles() {
        val list = DeviceStore.all(this)
        val cur = DeviceStore.currentName(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(2))
        }

        fun reload(d: AlertDialog) {
            d.dismiss()
            showDeviceProfiles()
        }

        if (list.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "还没有设备档案。点「新建设备」保存导星镜焦距和相机像元，换设备时可直接切换。"
                textSize = 12f
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, dp(10), 0, dp(10))
            })
        }

        val dlg = AlertDialog.Builder(this)
            .setTitle("设备档案")
            .setView(ScrollView(this).apply { addView(root) })
            .setPositiveButton("新建设备") { _, _ -> showDeviceWizard(null) }
            .setNegativeButton("关闭", null)
            .create()

        for (p in list) {
            val isCur = p.name == cur
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(6))
                setBackgroundColor(getColor(if (isCur) R.color.bg_panel_2 else R.color.bg_panel))
            }
            box.addView(TextView(this).apply {
                text = (if (isCur) "● " else "○ ") + p.name
                textSize = 15f
                setTextColor(getColor(if (isCur) R.color.accent else R.color.text_primary))
            })
            box.addView(TextView(this).apply {
                text = "${p.opticsText()}\n${p.camText()}　${p.calibText()}"
                textSize = 10.5f
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, dp(2), 0, dp(4))
            })
            val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (isCur) {
                bar.addView(TextView(this).apply {
                    text = "当前使用中"
                    textSize = 12f
                    setTextColor(getColor(R.color.ok))
                    setPadding(0, dp(4), dp(22), dp(4))
                })
            } else {
                bar.addView(TextView(this).apply {
                    text = "切换到此设备"
                    textSize = 12f
                    setTextColor(getColor(R.color.accent))
                    setPadding(0, dp(4), dp(22), dp(4))
                    setOnClickListener {
                        if (engine.state != GuideState.IDLE) {
                            toast("先停止导星/校准，再换设备")
                        } else {
                            switchToDevice(p)
                            reload(dlg)
                        }
                    }
                })
            }
            bar.addView(TextView(this).apply {
                text = "改参数"
                textSize = 12f
                setTextColor(getColor(R.color.text_primary))
                setPadding(0, dp(4), dp(22), dp(4))
                setOnClickListener {
                    dlg.dismiss()
                    showDeviceWizard(p)
                }
            })
            bar.addView(TextView(this).apply {
                text = "删除"
                textSize = 12f
                setTextColor(getColor(R.color.danger))
                setPadding(0, dp(4), 0, dp(4))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("删除设备「${p.name}」？")
                        .setMessage("只删这条设备配置，不会动当前正在用的参数。")
                        .setPositiveButton("删除") { _, _ ->
                            DeviceStore.remove(this@MainActivity, p.name)
                            if (p.name == cur) appendLog("当前设备配置已删除，光学参数仍按现在的值继续用")
                            reload(dlg)
                        }
                        .setNegativeButton("取消", null)
                        .showWithMountStop()
                }
            })
            box.addView(bar)
            root.addView(
                box,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            )
        }
        dlg.showWithMountStop()
    }

    /** 星点侦测面板：主星读数 + SNR/HFD 曲线 + 星点表 + 检测参数 */
    private fun openGuideAction(action: GuideMenuAction) {
        when (action) {
            GuideMenuAction.WORKSPACE -> openObservationBoard()
            GuideMenuAction.PIP -> openGuidePip()
            GuideMenuAction.SETTINGS -> showSettings()
            GuideMenuAction.STARS -> showStarMonitor()
            GuideMenuAction.CALIBRATION -> showCalibrationData()
            GuideMenuAction.ASSISTANT -> {
                overlayState.intro = currentIntro()
                refreshAssistant(reload = true)
                overlayState.assistant.tab = if (engine.state in listOf(GuideState.GUIDING, GuideState.STAR_LOST)) 0 else 1
                overlayState.assistantOpen = true
            }
        }
    }

    private fun showStarMonitor() {
        StarMonitorPanel(
            this, prefs, engine,
            onParamsChanged = { appendLog("星点侦测参数已更新，下次导星生效") },
            onClearStars = ::requestNewGuideStar,
        ).show()
    }

    private fun requestNewGuideStar() {
        when (engine.state) {
            GuideState.IDLE, GuideState.ERROR -> {
                engine.clearStars()
                appendLog("星点记录已清除，重新检星")
            }
            GuideState.STAR_LOST -> engine.autoSelectStar()
            else -> toast("请先停止当前任务，再重新选星")
        }
    }

    // ------------------------------------------------------------------ OTG 相机扫描

    /** USB 授权结果广播：授权后重扫一遍，并把结果写进日志 */
    private val usbPermReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (intent.action == UsbScan.ACTION_USB_PERMISSION) handleCameraPermission(intent)
        }
    }

    private fun showUsbScan() {
        refreshCameraScan()
        overlayState.settingsOpen = false
        overlayState.cameraSourceOpen = true
    }

    private fun showUsbPermissionHint() {
        val hasExt = ExtCam.external(this).isNotEmpty()
        val msg = if (hasExt) {
            "系统其实已经把这台 OTG 相机识别成「外部相机」了——这正是那些能直接出画面的 OTG 相机 App 用的方式：" +
                "只要一次「相机」权限，不需要 USB 授权框。\n\n" +
                "点下面的「用相机权限打开」，地平线上会走同样的通道，一般即可出画面。"
        } else {
            "USB 授权框没有弹出来，系统也还没把这台相机注册成外部相机。可以按顺序试：\n\n" +
                "① 点下面的「用相机权限打开」——只要相机权限，绕开 USB 授权框。\n\n" +
                "② 拔下相机重新插入。系统会问「用哪个应用打开此 USB 设备？」，选「地平线上」并允许；" +
                "若直接跳去别的相机 App，去 设置 → 应用 → 那个相机 App → 清除默认打开，再插一次。\n\n" +
                "③ 换一根支持数据传输的 OTG 线，或给相机用带供电的 HUB（供电不足也会导致枚举异常）。"
        }
        AlertDialog.Builder(this)
            .setTitle("换个通道打开相机")
            .setMessage(msg)
            .setPositiveButton("用相机权限打开") { _, _ ->
                if (!openExternalCameraIfAvailable() && !hasCameraPermission()) requestCameraPermission()
            }
            .setNegativeButton("知道了", null)
            .showWithMountStop()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("地平线上 USB 诊断", text))
    }

    // ---------------------------------------------------------------- 校准弹窗（PHD2 Alert 复刻）

    private val calibAlertQueue = java.util.ArrayDeque<CalibAlert>()
    private var calibAlertDialog: AlertDialog? = null

    /**
     * 校准失败 / advisory / SanityCheck 提醒：按 PHD2 的 pFrame->Alert() 用模态弹窗如实告知；
     * 一次校准可能先后弹多条（如南回位 advisory + SanityCheck），排队逐条显示，关掉一条再出下一条。
     */
    private fun showCalibAlert(alert: CalibAlert) {
        if (isFinishing || isDestroyed) return
        calibAlertQueue.addLast(alert)
        drainCalibAlerts()
    }

    private fun drainCalibAlerts() {
        if (calibAlertDialog?.isShowing == true) return
        val alert = calibAlertQueue.pollFirst() ?: return
        val full = if (alert.detail.isBlank()) alert.message else alert.message + "\n\n" + alert.detail
        val builder = AlertDialog.Builder(this)
            .setTitle(alert.title)
            .setMessage(full)
            .setPositiveButton("关闭", null)
        if (alert.showCalibDetailsButton) {
            builder.setNeutralButton("校准详情…") { _, _ -> showCalibrationData() }
        }
        val dlg = builder.create()
        calibAlertDialog = dlg
        dlg.setOnDismissListener {
            calibAlertDialog = null
            drainCalibAlerts()
        }
        dlg.show()
    }

    private fun showCalibrationData() {
        val info = engine.calibInfo
        val status = currentIntro()
        if (info == null) {
            val guidance = when {
                status.state == GuideState.CALIBRATING -> "正在校准，请保持设备稳定。校准完成后重新打开这里，可查看两轴位移和夹角。"
                status.step == GuideStep.ACTIVE -> "当前任务尚无可用的校准数据，请先查看导星状态。"
                else -> "还没有校准数据。\n\n连接导星相机和赤道仪，在导星页选星后点「开始导星」。系统会先自动校准，再开始导星。"
            }
            AlertDialog.Builder(this)
                .setTitle("校准数据")
                .setMessage("$guidance\n\n当前换算：${engine.msPerPxText()}")
                .setPositiveButton("知道了", null)
                .setNeutralButton("使用引导") { _, _ -> openGuideIntro() }
                .showWithMountStop()
            return
        }

        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date(info.atMs))
        val rateW = info.lenWpx / max(1, info.wTotalMs)
        val rateN = info.lenNpx / max(1, info.nTotalMs)
        val hasDec = info.decPxPerMs > 0.0
        val theoryMs = if (hasDec) (info.wTotalMs + info.nTotalMs) / 2 else info.wTotalMs
        val theoreticalRate = info.theoryPx / max(1, theoryMs)
        val active = status.step == GuideStep.ACTIVE
        val msg = buildString {
            if (active) append("当前任务正在运行，停止后才可清除校准数据。\n\n")
            append("校准时间：$time\n\n")
            append("脉冲：单步 ${info.pulseMs} ms，西向 ${info.wSteps} 步（共 ${info.wTotalMs} ms）、北向 ${info.nSteps} 步（共 ${info.nTotalMs} ms）\n\n")
            append("—— 实测向量 ——\n")
            append("· 西向   dx %+.3f  dy %+.3f  px/ms\n".format(info.wDx, info.wDy))
            append("         合计 %.3f px/ms（%.3f″/ms）\n".format(rateW, rateW * engine.arcsecPerPixel()))
            if (hasDec) {
                append("· 北向   dx %+.3f  dy %+.3f  px/ms\n".format(info.nDx, info.nDy))
                append("         合计 %.3f px/ms（%.3f″/ms）\n\n".format(rateN, rateN * engine.arcsecPerPixel()))
            } else append("· 赤纬轴未校准，仅支持赤经导星。\n\n")
            append("—— 角度 ——\n")
            append("· RA 轴相对相机 X 轴 %+.1f°\n".format(info.raAngleDeg))
            if (hasDec) {
                append("· DEC 轴相对相机 X 轴 %+.1f°\n".format(info.decAngleDeg))
                append("· 两轴夹角 %.1f°（越接近 90° 越正常）\n\n".format(info.axisAngleDeg))
            }
            append("—— 与理论对比 ——\n")
            if (info.calDecKnown) append("· 校准时赤纬 %.1f°\n".format(info.calDecDeg))
            else append("· 校准时赤纬未知，跳过赤纬补偿。\n")
            append("· 实测位移 西 %.2f px".format(info.lenWpx))
            if (hasDec) append(" / 北 %.2f px".format(info.lenNpx))
            append("\n")
            append("· 理论位移 %.2f px（导星速率 %s，%.2f″/px）\n"
                .format(info.theoryPx, prefs.pulseRateText(), prefs.pixelScale))
            append("· 实测/理论 西 %.2f".format(info.lenWpx / info.theoryPx.coerceAtLeast(0.01)))
            if (hasDec) append(" / 北 %.2f".format(info.lenNpx / info.theoryPx.coerceAtLeast(0.01)))
            append("\n")
            append("· 理论速度 %.3f px/ms\n\n".format(theoreticalRate))
            append("—— 当前换算 ——\n")
            append(engine.msPerPxText())
        }

        val graphView = android.view.LayoutInflater.from(this)
            .inflate(com.beichen.guider.R.layout.dialog_calib, null)
        graphView.findViewById<com.beichen.guider.guide.CalibGraphView>(
            com.beichen.guider.R.id.calibGraph
        ).setData(info)
        graphView.findViewById<TextView>(com.beichen.guider.R.id.tvCalibText).text = msg

        AlertDialog.Builder(this)
            .setTitle("校准数据")
            .setView(graphView)
            .setPositiveButton("关闭", null)
            .apply {
                if (!active) setNeutralButton("清除校准") { _, _ -> overlayState.clearCalibConfirm = true }
            }
            .showWithMountStop()
    }

    private fun assistantProfile() = (if (prefs.demoMode) "demo_" else "real_") +
        DeviceStore.currentName(this)

    private fun assistantSetup(): AssistantSetup {
        val camera = overlayState.activeCameraProfile
        val bins = if (camera.driverType == CameraDriverType.ASTRO_SDK)
            astroCam?.currentCaps?.supportedBins.orEmpty().filter { it in 1..4 }.distinct().sorted()
        else emptyList()
        return AssistantSetup(
            encoders = prefs.assistantEncodersFor(assistantProfile()), multiStar = prefs.useMultiStar,
            decAlgo = prefs.decAlgo, decMode = prefs.decGuideMode, bin = prefs.binning, detectBin = prefs.detectBin,
            camera = "${camera.driverType}|${camera.vendorTag}|${camera.modelName}",
            hardwareExposure = camera.supportsRealExposure, supportedBins = bins,
            minSeconds = camera.minExpSec, maxSeconds = camera.maxExpSec,
        )
    }

    private fun loadAssistantHistory(profile: String): List<AssistantReport> {
        val raw = prefs.assistantHistoryFor(profile)
        if (raw.isNotEmpty()) return assistantHistory(raw)
        // Old reports don't identify a device. Keep them read-only, in the default profile only.
        if (DeviceStore.currentName(this).isNotBlank()) return emptyList()
        return listOfNotNull(parseAssistantReport(
            if (prefs.demoMode) prefs.lastDemoAssistantReport else prefs.lastAssistantReport
        ))
    }

    private fun refreshAssistant(reload: Boolean = false) {
        val ui = overlayState.assistant
        val profile = assistantProfile()
        if (reload || profile != ui.profile) {
            ui.profile = profile
            ui.history = loadAssistantHistory(profile)
        }
        ui.fingerprint = prefs.calibrationFingerprint()
        ui.setup = assistantSetup()
        ui.backlashPending = engine.assistantBacklashPending
        ui.monitorEnabled = prefs.polarMonitorEnabled
        ui.polar = engine.polarEstimate
        ui.remaining = engine.assistantRemainingSec
        ui.stage = engine.assistantStage
        ui.live = engine.assistantLive
        ui.output = prefs.guideOutput
        ui.hasDecCalibration = engine.hasDecCalibration
        ui.raMin = AlgoSpecs.minMoveIndex(prefs.raAlgo)?.let { AlgoSpecs.minMove(prefs, "RA", prefs.raAlgo) }
        ui.decMin = AlgoSpecs.minMoveIndex(prefs.decAlgo)?.let { AlgoSpecs.minMove(prefs, "DEC", prefs.decAlgo) }
        ui.backlash = prefs.decBacklashMs
    }

    private fun runAssistant(seconds: Int, backlash: Boolean) {
        val status = currentIntro()
        val profile = assistantProfile()
        val setup = assistantSetup()
        val guiding = status.state == GuideState.GUIDING
        fun begin() {
            val now = currentIntro()
            if (darkCapturing || !overlayState.assistantOpen || profile != assistantProfile() || now.state != status.state ||
                setup != assistantSetup() ||
                !(now.canMeasure || (guiding && now.camera && now.mount)) ||
                (backlash && (!now.calibrated || !engine.hasDecCalibration || !prefs.guideOutput || seconds < 120))) {
                refreshGuideIntro()
                toast("设备或任务状态已变化，请重新确认")
                return
            }
            appendLog("导星助手开始，${seconds}s")
            engine.startAssistant(seconds, backlash, setup) { report ->
                runOnUiThread {
                    if (report == null) {
                        toast("助手没有测到有效数据，请查看导星日志")
                    } else {
                        val history = addAssistantReport(loadAssistantHistory(profile), report)
                        prefs.saveAssistantHistory(profile, encodeAssistantHistory(history))
                        if (profile == assistantProfile()) {
                            refreshAssistant(reload = true)
                            overlayState.assistant.tab = 2
                        }
                        if (!overlayState.assistantOpen) toast("测量已完成，可在导星助手查看报告")
                    }
                    refreshGuideIntro()
                }
            }
            refreshGuideIntro()
        }
        if (guiding || backlash) {
            AlertDialog.Builder(this)
                .setTitle(if (guiding) "暂停导星修正并开始测量？" else "开始赤纬空程测试？")
                .setMessage(buildString {
                    append("请先暂停主镜拍摄。采样期间不做导星修正。")
                    if (backlash) append("\n采样后会向北、向南移动赤纬轴。请关闭赤道仪端的空程补偿，选靠近中心的星。")
                    if (guiding) append("\n正常完成后会尝试在原星的当前位置恢复导星。中止或失星时需要手动恢复。")
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("开始测量") { _, _ -> begin() }
                .showWithMountStop()
        } else begin()
    }

    private fun applyAssistant(r: AssistantReport, axis: String) {
        val ui = overlayState.assistant
        if (prefs.demoMode || !r.usable || !engine.calibrated || !engine.hasDecCalibration || ui.profile != assistantProfile() ||
            r !in ui.history || r.fingerprint != prefs.calibrationFingerprint() || !r.matches(assistantSetup()) ||
            engine.state !in listOf(GuideState.GUIDING, GuideState.IDLE, GuideState.ERROR)) {
            toast("设备或任务状态已变化，请重新测量")
            return
        }
        val message = when (axis) {
            "RA", "DEC" -> {
                val algo = if (axis == "RA") prefs.raAlgo else prefs.decAlgo
                val index = AlgoSpecs.minMoveIndex(algo) ?: return toast("当前算法不支持最小移动量")
                val value = if (axis == "RA") r.raMinMove else r.decMinMove
                AlgoSpecs.write(prefs, axis, algo, index, value)
                "$axis 最小移动量已设为 %.2f px".format(AlgoSpecs.minMove(prefs, axis, algo))
            }
            "backlash" -> {
                if (!r.canApplyBacklash || prefs.decAlgo == 0) return
                prefs.decBacklashMs = r.compensationMs
                overlayState.decBacklashMs = prefs.decBacklashMs.toString()
                "赤纬空程补偿已设为 ${prefs.decBacklashMs} ms"
            }
            "lowpass2" -> {
                if (!AlgoSpecs.applyAssistantLowpass2(prefs, r)) return toast("当前赤纬设置已变更，请重新确认")
                overlayState.decAlgo = prefs.decAlgo
                "赤纬已切换到低通2，强度 80%%，最小移动量 %.2f px".format(r.decMinMove)
            }
            else -> return
        }
        refreshAlgoStrip()
        refreshAssistant()
        appendLog(message)
        toast(message)
    }

    // ------------------------------------------------------------------ 参数

    private class IntChoice(var value: Int)
    private class BoolChoice(var value: Boolean)

    private fun showSettings(initialTab: Int = 0) {
        val s = overlayState
        s.initialSettingsTab = initialTab
        s.demoMode = prefs.demoMode
        s.showToolbar = prefs.showToolbar
        s.showGraph = prefs.showGraph
        s.showScatter = prefs.showScatter
        s.showStarImage = prefs.showStarImage
        s.showBullseye = prefs.showBullseye
        s.serverMode = prefs.serverMode
        s.orientationMode = prefs.orientationMode
        s.lockOrientWhileGuiding = prefs.lockOrientationWhileGuiding

        s.focalMm = fmtValue(prefs.focalMm)
        s.pixelUm = fmtValue(prefs.pixelUm)
        s.binning = prefs.binning
        s.exposureSec = (prefs.exposureMs / 1000.0).toString()
        s.autoExposure = prefs.guideAutoExposure
        s.exposureDarkEnabled = prefs.darkEnabled
        prefs.guideExposureOptions.let {
            s.autoMinSec = GuideExposureOptions.secondsText(it.minMs)
            s.autoMaxSec = GuideExposureOptions.secondsText(it.maxMs)
            s.autoTargetSnr = it.target.toString()
        }
        s.astroGain = prefs.astroGain.toString()
        s.cameraSourceMode = prefs.cameraSourceMode
        s.settleMs = prefs.settleMs.toString()

        s.lostWaitForever = prefs.lostStopFrames == 0
        s.lostStopFrames = prefs.lostStopFrames.coerceIn(3, 60).toString()
        s.autoLoadCalib = prefs.autoLoadCalibration
        s.calDurationMs = prefs.calDurationMs.toString()
        s.decComp = prefs.decCompensation
        s.massDetect = prefs.massChangeDetect
        s.massPct = fmtValue(prefs.massChangePct)
        s.loadSaturation(prefs.starSaturation)
        if (!FrameHub.isCameraFresh()) s.starPeak = null
        s.guideOutput = prefs.guideOutput
        s.stopOnGoto = prefs.stopOnGoto
        s.reverseDecAfterFlip = prefs.reverseDecAfterFlip
        s.decBacklashMs = prefs.decBacklashMs.toString()

        s.raAlgo = prefs.raAlgo
        s.decAlgo = prefs.decAlgo
        s.decGuideMode = prefs.decGuideMode
        s.decFastSwitch = prefs.decFastSwitch
        s.pecPeriodSec = fmtValue(prefs.pecPeriodSec)

        s.camSelW = prefs.camWidth
        s.camSelH = prefs.camHeight
        s.camFormat = prefs.uvcFormat
        s.camSupportedSizes = runCatching { uvcFragment()?.supportedSizes(prefs.uvcFormat) ?: emptyList() }.getOrDefault(emptyList())
        s.camActualSize = lastActualW to lastActualH
        syncActiveCameraProfile()
        syncOverlayRate()

        s.settingsRevision++
        s.toolsOpen = false
        s.cameraSourceOpen = false
        s.settingsOpen = true
    }

    private fun saveSettingsFromOverlay(s: MainOverlayState) {
        if (darkCapturing) {
            toast("请先停止暗场采集再修改导星参数")
            return
        }
        val saturation = s.starSaturation ?: return
        if (s.invalidExposure) return
        if (s.activeCameraProfile.supportsRealExposure) {
            s.exposureOptions?.let { prefs.guideExposureOptions = it }
            prefs.guideAutoExposure = s.autoExposure
        }
        prefs.starSaturation = saturation
        // 演示模式开关已迁到「连接赤道仪」页顶栏，设置页不再改写此值，避免误覆盖
        prefs.showToolbar = s.showToolbar
        prefs.showGraph = s.showGraph
        prefs.showScatter = s.showScatter
        prefs.showStarImage = s.showStarImage
        prefs.showBullseye = s.showBullseye
        prefs.serverMode = s.serverMode
        prefs.orientationMode = s.orientationMode
        prefs.lockOrientationWhileGuiding = s.lockOrientWhileGuiding
        applyOrientationPreference(prefs.orientationMode, forceLock = false)

        prefs.focalMm = (s.focalMm.toDoubleOrNull() ?: prefs.focalMm).coerceIn(20.0, 5000.0)
        prefs.pixelUm = (s.pixelUm.toDoubleOrNull() ?: prefs.pixelUm).coerceIn(0.5, 30.0)
        val targetBin = s.binning.coerceIn(1, 4)
        val targetExp = s.exposureSec.toDoubleOrNull()?.takeIf { it.isFinite() }
            ?.let { GuideExposureOptions.milliseconds(it) } ?: prefs.exposureMs
        val astroCaps = if (useAstroCam) astroCam?.currentCaps else null
        val parsedGain = s.astroGain.toIntOrNull() ?: prefs.astroGain
        if (astroCaps?.vendor != AstroVendor.QHY) prefs.binning = targetBin
        if (astroCaps != null) {
            val ms = targetExp.takeIf { it != prefs.exposureMs }
            val gain = astroCaps.clampGain(parsedGain).takeIf { it != prefs.astroGain }
            val bin = targetBin.takeIf { it != prefs.binning }
            if (ms != null || gain != null || bin != null) applyGuideSettings(ms, gain, bin)
        } else {
            prefs.astroGain = parsedGain.coerceIn(0, 1000)
            if (targetExp != prefs.exposureMs) {
                prefs.exposureMs = targetExp
                FrameHub.configureGap(targetExp)
                FrameHub.expectedFrameGapMs = targetExp
            }
        }
        prefs.settleMs = (s.settleMs.toIntOrNull() ?: prefs.settleMs).coerceIn(100, 5000)
        prefs.lostStopFrames = if (s.lostWaitForever) 0 else (s.lostStopFrames.toIntOrNull() ?: 12).coerceIn(3, 60)
        prefs.decBacklashMs = (s.decBacklashMs.toIntOrNull() ?: prefs.decBacklashMs).coerceIn(0, 2000)

        prefs.autoLoadCalibration = s.autoLoadCalib
        prefs.calDurationMs = (s.calDurationMs.toIntOrNull() ?: prefs.calDurationMs)
            .let { if (it == 0) 0 else it.coerceIn(100, 4000) }
        prefs.decCompensation = s.decComp
        prefs.massChangeDetect = s.massDetect
        prefs.massChangePct = (s.massPct.toDoubleOrNull() ?: prefs.massChangePct).coerceIn(5.0, 200.0)
        prefs.guideOutput = s.guideOutput
        prefs.stopOnGoto = s.stopOnGoto
        prefs.reverseDecAfterFlip = s.reverseDecAfterFlip

        if (prefs.calibrationRecord.isNotEmpty() &&
            prefs.calibrationRecord.substringBefore(',') != prefs.calibrationFingerprint()
        ) {
            prefs.calibrationRecord = ""
            engine.clearCalibration()
            appendLog("光学/相机参数改过，上次的校准已作废，下次导星会重新校准")
        }

        val newFmt = s.camFormat.coerceIn(UvcFormats.AUTO, UvcFormats.YUYV)
        if (s.camSelW != prefs.camWidth || s.camSelH != prefs.camHeight || newFmt != prefs.uvcFormat) {
            applyCamSize(s.camSelW, s.camSelH, newFmt)
        }

        prefs.raAlgo = s.raAlgo
        prefs.decAlgo = s.decAlgo
        prefs.decGuideMode = s.decGuideMode
        prefs.decFastSwitch = s.decFastSwitch
        prefs.pecPeriodSec = (s.pecPeriodSec.toDoubleOrNull() ?: prefs.pecPeriodSec).coerceIn(10.0, 2000.0)

        applyDisplayPrefs()
        syncServer()
        updateGuideInfo()
        refreshAlgoStrip()
        syncActiveCameraProfile()
        DeviceStore.syncCurrent(this, prefs)
        if (Core.client.isReady()) lifecycleScope.launch { readGuideRate() }
        appendLog(
            "参数已保存：%.2f″/px，导星速率 %s，%s".format(
                engine.arcsecPerPixel(), prefs.pulseRateText(), engine.algorithmText()
            )
        )
    }

    private fun section(title: String): TextView = TextView(this).apply {
        text = title
        setTextColor(getColor(com.beichen.guider.R.color.accent))
        textSize = 13f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(10), 0, dp(2))
    }

    private fun addNumber(parent: LinearLayout, label: String, value: Any): EditText {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
            textSize = 11f
            setPadding(0, dp(6), 0, dp(1))
        })
        val et = EditText(this).apply {
            setText(fmtValue(value))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            textSize = 13f
        }
        parent.addView(et)
        return et
    }

    private fun addChoice(parent: LinearLayout, label: String, options: Array<String>, holder: IntChoice) {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(getColor(com.beichen.guider.R.color.text_secondary))
            textSize = 11f
            setPadding(0, dp(6), 0, dp(1))
        })
        val btn = TextView(this).apply {
            text = options.getOrElse(holder.value) { options[0] }
            setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            textSize = 13f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = getDrawable(com.beichen.guider.R.drawable.bg_chip)
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setItems(options) { _, which ->
                        holder.value = which
                        text = options[which]
                    }
                    .showWithMountStop()
            }
        }
        parent.addView(btn)
    }

    private fun addToggle(parent: LinearLayout, label: String, holder: BoolChoice) {
        val tv = TextView(this).apply {
            text = "$label：${if (holder.value) "开" else "关"}"
            setTextColor(getColor(com.beichen.guider.R.color.text_primary))
            textSize = 13f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = getDrawable(com.beichen.guider.R.drawable.bg_chip)
            setOnClickListener {
                holder.value = !holder.value
                text = "$label：${if (holder.value) "开" else "关"}"
            }
        }
        parent.addView(tv)
    }

    private fun fmtValue(v: Any): String = when (v) {
        is Double -> trimNum(v)
        is Float -> trimNum(v.toDouble())
        is Int -> v.toString()
        else -> v.toString()
    }

    private fun trimNum(d: Double): String {
        val s = "%.4f".format(d)
        return s.trimEnd('0').trimEnd('.')
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
