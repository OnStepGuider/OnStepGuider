package com.beichen.guider.ui

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.sky.SkyCatalog
import com.beichen.guider.sky.SkyConstellation
import com.beichen.guider.sky.SkyDsoImages
import com.beichen.guider.sky.SkyEngineView
import com.beichen.guider.sky.SkyMath
import com.beichen.guider.sky.SkyObj
import com.beichen.guider.sky.SkyOrientation
import com.beichen.guider.sky.SkySearch
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenConfirmDialog
import com.beichen.guider.ui.components.BeichenLandscapeTabBar
import com.beichen.guider.ui.components.BeichenPortraitDock
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.ui.components.BeichenTabPage
import com.beichen.guider.ui.components.BeichenTextField
import com.beichen.guider.ui.components.IconChipButton
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.components.StatusPill
import com.beichen.guider.ui.components.isTwoPaneLayout
import com.beichen.guider.ui.components.switchBeichenTab
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/**
 * 沉浸式 OpenGL 星图 Fragment（嵌入 MainActivity 共享舞台，也兼容轻量 SkyChartActivity 外壳）。
 *
 * 严格执行可见性互斥：切走时立刻停止赤道仪坐标轮询与罗盘方向传感器，且不销毁 OpenGL TextureView。
 */
class SkyChartFragment : Fragment(), BeichenTabPage {

    private val embedded: Boolean
        get() = arguments?.getBoolean(ARG_EMBEDDED, true) ?: true

    private var skyView: SkyEngineView? = null
    private lateinit var orient: SkyOrientation

    // ---- 轮询与传感器可见性门控 ----
    private var tabVisible: Boolean = false
    private var hostStarted: Boolean = false
    private var hostResumed: Boolean = false
    private var lastPhoneHudMs: Long = 0L

    // ---- 天文状态 ----
    private var lstHours by mutableDoubleStateOf(0.0)
    private var latDeg = 33.65
    private var eastLonDeg = 118.30
    private var mountRa = Double.NaN
    private var mountDec = Double.NaN
    private var fovW = 1.4
    private var fovH = 0.8
    private var lastReadable = 0L

    @Volatile
    private var gotoBusy = false
    private var lastCmdError = ""

    // ---- Compose 可观察 HUD 状态 ----
    private var connected by mutableStateOf(false)
    private var follow by mutableStateOf(false)
    private var phoneDirText by mutableStateOf("")
    private var sensorLowAccuracy by mutableStateOf(false)
    private var selectedObj by mutableStateOf<SkyObj?>(null)
    private var lastMsg by mutableStateOf("")

    // 图层开关状态
    private var layerDss by mutableStateOf(true)
    private var layerMilkyWay by mutableStateOf(true)
    private var layerConstEdges by mutableStateOf(false)
    private var layerGrid by mutableStateOf(false)

    // 浮层开关
    private var searchOpen by mutableStateOf(false)
    private var searchQuery by mutableStateOf("")
    private var layersOpen by mutableStateOf(false)
    private var gotoConfirmObj by mutableStateOf<SkyObj?>(null)
    private var pollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ctx = requireContext()
        BeichenThemeState.init(ctx)
        if (!embedded) tabVisible = true

        SkyCatalog.load(ctx)
        SkyDsoImages.load(ctx)
        SkyConstellation.load(ctx)

        reloadSiteAndFov(ctx)

        orient = SkyOrientation(ctx) { pose -> onPhonePose(pose) }.apply {
            viewDisplayRotationProvider = { skyView?.display?.rotation }
        }
        orient.setSite(latDeg, eastLonDeg)

        arguments?.getString(ARG_SEARCH_QUERY)?.takeIf { it.isNotEmpty() }?.let {
            searchQuery = it
            searchOpen = true
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            BeichenTheme(immersive = true, manageWindow = !embedded) {
                SkyChartScreen()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hostStarted = true
        syncPolling()
    }

    override fun onResume() {
        super.onResume()
        hostResumed = true
        syncOrientationSensor()
    }

    override fun onPause() {
        hostResumed = false
        syncOrientationSensor()
        super.onPause()
    }

    override fun onStop() {
        hostStarted = false
        syncPolling()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::orient.isInitialized) orient.refreshDisplayRotation()
        skyView?.requestRender()
    }

    override fun onTabVisibilityChanged(visible: Boolean) {
        if (tabVisible == visible) return
        tabVisible = visible
        if (visible) {
            context?.let { reloadSiteAndFov(it) }
            if (::orient.isInitialized) orient.setSite(latDeg, eastLonDeg)
            syncEngineCamera()
            skyView?.requestRender()
        }
        syncPolling()
        syncOrientationSensor()
    }

    override fun handleBackPress(): Boolean {
        if (gotoConfirmObj != null) {
            gotoConfirmObj = null
            return true
        }
        if (searchOpen || layersOpen) {
            searchOpen = false
            layersOpen = false
            return true
        }
        if (selectedObj != null) {
            select(null)
            return true
        }
        return false
    }

    fun openSearch(query: String) {
        searchQuery = query
        layersOpen = false
        searchOpen = true
    }

    private fun reloadSiteAndFov(ctx: Context) {
        val p = Prefs(ctx)
        val sp = ctx.getSharedPreferences("guider_prefs", Context.MODE_PRIVATE)
        latDeg = sp.getString("site_lat", "33.65")?.toDoubleOrNull() ?: 33.65
        eastLonDeg = (sp.getString("site_lon", "-118.30")?.toDoubleOrNull() ?: -118.30).let { -it }

        val wPx = if (p.camWidth > 0) p.camWidth else 640
        val hPx = if (p.camHeight > 0) p.camHeight else 480
        val f = SkyMath.fovFromScale(p.pixelScale, wPx, hPx)
        fovW = f.first
        fovH = f.second
    }

    private fun syncPolling() {
        if (hostStarted && tabVisible) {
            if (pollJob?.isActive == true) return
            pollJob = lifecycleScope.launch {
                refreshAll(true)
                pollLoop()
            }
        } else {
            pollJob?.cancel()
            pollJob = null
        }
    }

    private fun syncOrientationSensor() {
        if (!::orient.isInitialized) return
        if (hostResumed && tabVisible && orient.available) {
            orient.setSite(latDeg, eastLonDeg)
            orient.start()
        } else {
            orient.stop()
        }
    }

    // ------------------------------------------------------------------ Compose 全屏星图 + 悬浮 HUD

    @Composable
    private fun SkyChartScreen() {
        val c = Beichen.colors
        val ctx = LocalContext.current

        if (!embedded) {
            BackHandler(enabled = searchOpen || layersOpen || selectedObj != null) {
                when {
                    searchOpen || layersOpen -> {
                        searchOpen = false
                        layersOpen = false
                    }
                    selectedObj != null -> select(null)
                }
            }
            BackHandler(enabled = !searchOpen && !layersOpen && selectedObj == null && gotoConfirmObj == null) {
                activity?.switchBeichenTab(BeichenTab.SKYCHART, BeichenTab.GUIDER)
            }
        }

        // 无论嵌入态还是独立壳，星图均铺满 100% 全屏边缘（无圆角裁剪、无外层顶/底栏遮挡）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            // 1. 底层 OpenGL ES 2.0 统一渲染引擎（TextureView 原地保活）
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    SkyEngineView(context).apply {
                        isFollowMode = { follow }
                        onSelect = { obj -> post { select(obj) } }
                        onDoubleTap = { post { recenter() } }
                        useDss = layerDss
                        showMilkyWay = layerMilkyWay
                        showConstEdges = layerConstEdges
                        showGrid = layerGrid
                        this.lstHours = this@SkyChartFragment.lstHours
                        this.latDeg = this@SkyChartFragment.latDeg
                        skyView = this
                    }
                },
            )

            // 1.5 屏幕中央轻量化望远镜视场准星（纯视觉锚点，不拦截触摸）
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val reticleColor = c.accent.copy(alpha = 0.35f)
                val sw = 1.dp.toPx()
                val boxW = 54.dp.toPx()
                val boxH = 38.dp.toPx()
                drawRect(
                    color = reticleColor,
                    topLeft = Offset(cx - boxW / 2f, cy - boxH / 2f),
                    size = Size(boxW, boxH),
                    style = Stroke(width = sw),
                )
                val gap = 6.dp.toPx()
                val tick = 10.dp.toPx()
                drawLine(reticleColor, Offset(cx - gap - tick, cy), Offset(cx - gap, cy), sw)
                drawLine(reticleColor, Offset(cx + gap, cy), Offset(cx + gap + tick, cy), sw)
                drawLine(reticleColor, Offset(cx, cy - gap - tick), Offset(cx, cy - gap), sw)
                drawLine(reticleColor, Offset(cx, cy + gap), Offset(cx, cy + gap + tick), sw)
            }

            // 顶部渐隐遮罩，确保顶栏读数清晰不与星图文字打架
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(if (embedded) 52.dp else 64.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(c.bgCanvas.copy(alpha = 0.78f), Color.Transparent)
                        )
                    )
            )

            // 2. 上层半透明悬浮 HUD（嵌入模式不再叠加重复的系统栏安全区 padding）
            val ld = LocalLayoutDirection.current
            val cutout = WindowInsets.displayCutout.asPaddingValues()
            val statusPad = WindowInsets.statusBars.asPaddingValues()
            val navPad = WindowInsets.navigationBars.asPaddingValues()

            var showGestureHint by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                delay(3500)
                showGestureHint = false
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val availableWidth = maxWidth
                val isPortrait = !isTwoPaneLayout(maxWidth, maxHeight)
                // 全屏沉浸星图：仅对悬浮按钮避让挖孔/手势边缘，星空画布 100% 铺满整个屏幕
                val symH = if (isPortrait) {
                    maxOf(cutout.calculateStartPadding(ld), cutout.calculateEndPadding(ld)).coerceAtLeast(14.dp)
                } else {
                    maxOf(cutout.calculateStartPadding(ld), cutout.calculateEndPadding(ld)).coerceAtLeast(16.dp)
                }
                val topSafe = if (isPortrait) {
                    maxOf(cutout.calculateTopPadding(), statusPad.calculateTopPadding()).coerceAtLeast(12.dp) + 4.dp
                } else {
                    maxOf(cutout.calculateTopPadding(), 10.dp)
                }
                val botSafe = if (isPortrait) {
                    maxOf(navPad.calculateBottomPadding(), cutout.calculateBottomPadding()).coerceAtLeast(10.dp) + 6.dp
                } else {
                    maxOf(cutout.calculateBottomPadding(), 10.dp)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = symH, end = symH, top = topSafe, bottom = botSafe)
                ) {
                    // 顶部悬浮无框胶囊栏：左侧返回主控台 + 状态/AR方位，右侧夜间红光
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconChipButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "退出全屏星图",
                            active = false,
                            size = 36.dp,
                            onClick = {
                                val main = activity as? MainActivity
                                if (embedded && main != null) {
                                    main.selectTab(BeichenTab.GUIDER, animate = true)
                                } else {
                                    activity?.switchBeichenTab(BeichenTab.SKYCHART, BeichenTab.GUIDER)
                                }
                            },
                        )

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = c.surfaceGlass,
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "星图",
                                    color = c.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                StatusPill(
                                    text = when {
                                        follow && sensorLowAccuracy -> "AR 需校准罗盘"
                                        follow -> "AR 实景指向"
                                        connected -> "赤道仪已连"
                                        else -> "离线预览"
                                    },
                                    dotColor = when {
                                        follow && sensorLowAccuracy -> c.warn
                                        follow -> c.accent
                                        connected -> c.ok
                                        else -> c.textMuted
                                    },
                                    pulsing = follow || connected,
                                )
                                if (!isPortrait && availableWidth >= 560.dp && phoneDirText.isNotEmpty()) {
                                    Text(
                                        text = phoneDirText,
                                        color = c.textSecondary,
                                        style = TextStyle(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        modifier = Modifier.padding(start = 2.dp),
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        if (!embedded && !isPortrait) {
                            BeichenLandscapeTabBar(
                                active = BeichenTab.SKYCHART,
                                glass = true,
                                compact = availableWidth < 740.dp,
                                onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.SKYCHART, tab) },
                            )
                        }

                        IconChipButton(
                            icon = if (BeichenThemeState.nightRed) Icons.Rounded.WbTwilight else Icons.Rounded.NightlightRound,
                            contentDescription = "夜间红光",
                            active = BeichenThemeState.nightRed,
                            size = 36.dp,
                            onClick = { BeichenThemeState.toggle(ctx) },
                        )
                    }

                    if (!isPortrait) {
                        // 横屏：右侧单一垂直浮动圆形纯图标栏
                        Surface(
                            modifier = Modifier.align(Alignment.CenterEnd),
                            shape = RoundedCornerShape(999.dp),
                            color = c.surfaceGlass,
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 6.dp, horizontal = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                FloatingSkyToolButton(Icons.Rounded.Search, "搜索", searchOpen) { layersOpen = false; searchOpen = !searchOpen }
                                FloatingSkyToolButton(Icons.Rounded.Explore, "跟随", follow) { toggleFollow() }
                                FloatingSkyToolButton(Icons.Rounded.MyLocation, "居中", false) { recenter() }
                                FloatingSkyToolButton(Icons.Rounded.Layers, "图层", layersOpen) { searchOpen = false; layersOpen = !layersOpen }
                                FloatingSkyToolButton(Icons.Rounded.Refresh, "刷新指向", false) { lifecycleScope.launch { refreshAll(true) } }
                            }
                        }

                        // 横屏左下角视场胶囊
                        AnimatedVisibility(
                            visible = selectedObj == null,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.align(Alignment.BottomStart),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = c.surfaceGlass,
                            ) {
                                Text(
                                    text = if (showGestureHint) {
                                        "FOV ${"%.2f".format(fovW)}°×${"%.2f".format(fovH)}°  ·  拖动平移 · 双指缩放 · 点选目标"
                                    } else {
                                        "FOV ${"%.2f".format(fovW)}° × ${"%.2f".format(fovH)}°"
                                    },
                                    color = c.textSecondary,
                                    style = TextStyle(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                    } else {
                        // 竖屏：底部居中信息行 + 星图工具浮囊（独立外壳才显示内置 Dock；嵌入态由 MainActivity 常驻底栏承接）
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AnimatedVisibility(
                                visible = selectedObj == null,
                                enter = fadeIn(),
                                exit = fadeOut(),
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = c.surfaceGlass,
                                    ) {
                                        val infoLine = buildString {
                                            append("FOV ${"%.2f".format(fovW)}°×${"%.2f".format(fovH)}°")
                                            if (phoneDirText.isNotEmpty()) append("  ·  $phoneDirText")
                                            else if (showGestureHint) append("  ·  拖动 · 缩放 · 点选")
                                        }
                                        Text(
                                            text = infoLine,
                                            color = c.textSecondary,
                                            style = TextStyle(fontSize = 10.5.sp, fontFeatureSettings = "tnum"),
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = c.surfaceGlass,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            FloatingSkyToolButton(Icons.Rounded.Search, "搜索", searchOpen) { layersOpen = false; searchOpen = !searchOpen }
                                            FloatingSkyToolButton(Icons.Rounded.Explore, "跟随", follow) { toggleFollow() }
                                            FloatingSkyToolButton(Icons.Rounded.MyLocation, "居中", false) { recenter() }
                                            FloatingSkyToolButton(Icons.Rounded.Layers, "图层", layersOpen) { searchOpen = false; layersOpen = !layersOpen }
                                            FloatingSkyToolButton(Icons.Rounded.Refresh, "刷新指向", false) { lifecycleScope.launch { refreshAll(true) } }
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = selectedObj != null,
                                enter = slideInVertically { it / 2 } + fadeIn(),
                                exit = slideOutVertically { it / 2 } + fadeOut(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                selectedObj?.let { o -> TargetHudCard(o) }
                            }

                            if (!embedded) {
                                BeichenPortraitDock(
                                    active = BeichenTab.SKYCHART,
                                    glass = true,
                                    onSelect = { tab -> activity?.switchBeichenTab(BeichenTab.SKYCHART, tab) },
                                    onMore = { activity?.switchBeichenTab(BeichenTab.SKYCHART, BeichenTab.GUIDER, openTools = true) },
                                )
                            }
                        }
                    }

                    // 横屏底部悬浮目标详情与 GOTO 卡片
                    if (!isPortrait) {
                        AnimatedVisibility(
                            visible = selectedObj != null,
                            enter = slideInVertically { it / 2 } + fadeIn(),
                            exit = slideOutVertically { it / 2 } + fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(0.86f),
                        ) {
                            selectedObj?.let { o -> TargetHudCard(o) }
                        }
                    }
                }
            }

            // 3. 搜索侧滑面板
            BeichenSideSheet(
                visible = searchOpen,
                title = "搜索天体",
                width = 390.dp,
                onDismiss = { searchOpen = false },
            ) {
                SearchSheetContent()
            }

            // 4. 图层控制侧滑面板
            BeichenSideSheet(
                visible = layersOpen,
                title = "星图图层显示",
                width = 330.dp,
                onDismiss = { layersOpen = false },
            ) {
                LayerSheetContent()
            }
        }

        // GOTO 确认弹窗（太阳使用危险强确认）
        gotoConfirmObj?.let { o ->
            val (alt, az) = SkyMath.altAz(o.ra, o.dec, lstHours, latDeg)
            if (o.dangerous) {
                BeichenConfirmDialog(
                    title = "⚠ 危险：GOTO 指向太阳",
                    message = "直接观测太阳会瞬间烧毁相机传感器并灼伤眼睛！\n除非已安装专业巴德膜/减光滤镜，否则切勿指向太阳。\n\n当前高度 ${"%.0f".format(alt)}°，方位 ${"%.0f".format(az)}°。",
                    confirmText = "已装滤光镜，继续",
                    danger = true,
                    onConfirm = { sendGoto(o) },
                    onDismiss = { gotoConfirmObj = null },
                )
            } else {
                BeichenConfirmDialog(
                    title = "GOTO ${o.name}",
                    message = "${o.sub}  ${SkyMath.raToHms(o.ra)} / ${SkyMath.decPretty(o.dec)}\n当前高度 ${"%.0f".format(alt)}°，方位 ${"%.0f".format(az)}°\n\n镜筒将转到该目标，请注意线缆与配重安全。",
                    confirmText = "执行 GOTO",
                    onConfirm = { sendGoto(o) },
                    onDismiss = { gotoConfirmObj = null },
                )
            }
        }
    }

    @Composable
    private fun FloatingSkyToolButton(
        icon: ImageVector,
        label: String,
        active: Boolean,
        onClick: () -> Unit,
    ) {
        val c = Beichen.colors
        val bg by animateColorAsState(if (active) c.surfaceHighest else Color.Transparent, label = "fabBg")
        val fg by animateColorAsState(if (active) c.accent else c.textSecondary, label = "fabFg")

        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(bg)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = fg, modifier = Modifier.size(19.dp))
        }
    }

    @Composable
    private fun TargetHudCard(o: SkyObj) {
        val c = Beichen.colors
        val (alt, az) = SkyMath.altAz(o.ra, o.dec, lstHours, latDeg)
        val below = alt < 0.5
        val magTxt = if (o.mag in -30.0..30.0) String.format(Locale.US, "%.1f 等", o.mag) else "—"

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = c.surfaceGlass,
            border = if (o.dangerous) BorderStroke(1.dp, c.danger) else null,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (o.dangerous) {
                            Icon(Icons.Rounded.Warning, null, tint = c.danger, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = o.name,
                            color = c.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (o.sub.isNotEmpty()) {
                            Text(
                                text = o.sub,
                                color = c.accent,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = c.surfaceElevated,
                        ) {
                            Text(
                                text = magTxt,
                                color = c.textSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }

                    Text(
                        text = String.format(
                            Locale.US,
                            "RA %s  DEC %s  ·  高 %.0f°  方 %.0f°%s%s",
                            SkyMath.raToHms(o.ra),
                            SkyMath.decPretty(o.dec),
                            alt,
                            az,
                            if (below) "（地平以下）" else "",
                            if (lastMsg.isNotEmpty()) "  ·  $lastMsg" else "",
                        ),
                        color = if (below || o.dangerous) c.danger else c.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconChipButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "取消选择",
                    onClick = { select(null) },
                )

                BeichenButton(
                    text = if (below) "地平以下" else "GOTO 去这里",
                    icon = Icons.Rounded.Navigation,
                    variant = if (o.dangerous) BeichenButtonVariant.Danger else BeichenButtonVariant.Primary,
                    enabled = !below,
                    height = 38.dp,
                    onClick = { requestGoto(o) },
                )
            }
        }
    }

    @Composable
    private fun SearchSheetContent() {
        val c = Beichen.colors
        val hotTargets = listOf("木星", "土星", "月亮", "M31", "M42", "M45", "M13", "织女一")

        BeichenTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "输入中文星名 / M31 / NGC224 / Vega…",
        )
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            hotTargets.forEach { tag ->
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { searchQuery = tag },
                    shape = RoundedCornerShape(999.dp),
                    color = if (searchQuery == tag) c.accentSoft else c.surfaceElevated,
                    border = BorderStroke(1.dp, if (searchQuery == tag) c.borderAccent else c.borderSubtle),
                ) {
                    Text(
                        text = tag,
                        color = if (searchQuery == tag) c.accent else c.textSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        val results = remember(searchQuery, lstHours) {
            if (searchQuery.isBlank()) emptyList()
            else SkySearch.search(searchQuery, 18, System.currentTimeMillis())
        }

        if (searchQuery.isBlank()) {
            Text(
                text = "支持搜索：太阳系行星、227 颗亮星、110 个梅西耶天体、2921 个 NGC/IC 深空天体（中英文均可）。",
                color = c.textMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
        } else if (results.isEmpty()) {
            Text("未找到「$searchQuery」", color = c.textMuted, fontSize = 12.sp)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(results) { o ->
                    val (alt, _) = SkyMath.altAz(o.ra, o.dec, lstHours, latDeg)
                    val below = alt < 0.0
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                select(o)
                                focusDeepSky(o)
                                searchOpen = false
                                toast("已转到 ${o.name}")
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceInput,
                        border = BorderStroke(1.dp, c.borderSubtle),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (o.sub.isEmpty()) o.name else "${o.name}  ${o.sub}",
                                    color = c.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = if (o.mag in -30.0..30.0) String.format(Locale.US, "%.1f等", o.mag) else "—",
                                    color = c.accent,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            Text(
                                text = "${SkyMath.raToHms(o.ra)} / ${SkyMath.decPretty(o.dec)}  ·  高度 ${"%.0f".format(alt)}°${if (below) "（地平以下）" else ""}",
                                color = if (below) c.textMuted else c.textSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun LayerSheetContent() {
        val c = Beichen.colors
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(title = "底图与参考线", subtitle = "可自由组合叠加")
            BeichenSwitchRow(
                title = "真实深空底图（DSS 细节层）",
                subtitle = "叠加梅西耶局部影像与巡天细节",
                checked = layerDss,
                onCheckedChange = {
                    layerDss = it
                    skyView?.useDss = it
                    skyView?.requestRender()
                },
            )
            BeichenSwitchRow(
                title = "银河与星云底图",
                subtitle = "Solar System Scope 全天银河投影",
                checked = layerMilkyWay,
                onCheckedChange = {
                    layerMilkyWay = it
                    skyView?.showMilkyWay = it
                    skyView?.requestRender()
                },
            )
            BeichenSwitchRow(
                title = "IAU 星座边界线",
                subtitle = "绘制 88 星座官方赤道分界线",
                checked = layerConstEdges,
                onCheckedChange = {
                    layerConstEdges = it
                    skyView?.showConstEdges = it
                    skyView?.requestRender()
                },
            )
            BeichenSwitchRow(
                title = "赤道坐标网格",
                subtitle = "显示赤经 / 赤纬球面参考线",
                checked = layerGrid,
                onCheckedChange = {
                    layerGrid = it
                    skyView?.showGrid = it
                    skyView?.requestRender()
                },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "银河底图 © Solar System Scope (CC BY 4.0) · 相机取景视场 ${"%.2f".format(fovW)}°×${"%.2f".format(fovH)}°",
                color = c.textMuted,
                fontSize = 10.sp,
                lineHeight = 15.sp,
            )
        }
    }

    // ------------------------------------------------------------------ 协议与视角逻辑（100% 保留）

    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            if (!gotoBusy) refreshAll(false)
            delay(1300)
        }
    }

    private suspend fun refreshAll(full: Boolean) {
        if (gotoBusy) return
        connected = Core.client.isReady()

        if (!connected) {
            lstHours = SkyMath.localSiderealHours(System.currentTimeMillis(), eastLonDeg)
            // 未连接时也要刷新基准时间，避免之后连上赤道仪时用旧时间戳算出一个巨大的 dt
            lastReadable = System.currentTimeMillis()
            mountRa = Double.NaN
            mountDec = Double.NaN
            syncEngineCamera()
            skyView?.requestRender()
            return
        }

        cmdOrNull(":GR", 900)?.let { SkyMath.parseHms(it)?.let { h -> mountRa = h * 15.0 } }
        cmdOrNull(":GD", 900)?.let { SkyMath.parseDms(it)?.let { d -> mountDec = d } }
        // 时间断层过大（休眠/切后台/系统时间被改）时强制重新对表，而不是靠 dt 累加
        if (full || lstHours <= 0.0 || System.currentTimeMillis() - lastReadable > SkyMath.MAX_LST_STEP_MS) {
            val gs = cmdOrNull(":GS", 900)
            lstHours = SkyMath.parseHms(gs ?: "") ?: SkyMath.localSiderealHours(System.currentTimeMillis(), eastLonDeg)
            cmdOrNull(":Gt", 900)?.let { SkyMath.parseDms(it)?.let { d -> latDeg = d } }
            if (follow) orient.setSite(latDeg, eastLonDeg)
            lastReadable = System.currentTimeMillis()
        } else {
            val nowMs = System.currentTimeMillis()
            val elapsed = nowMs - lastReadable
            // 恒星时相对太阳时为 1.00273790935 h/h；旧代码误用「度/天」常数当「度/小时」，
            // 导致星图时间以约 24 倍速流逝，现统一走 SkyMath.advanceLstHours()。
            if (elapsed > 0) lstHours = SkyMath.advanceLstHours(lstHours, elapsed)
            lastReadable = nowMs
        }
        syncEngineCamera()
        skyView?.requestRender()
    }

    private fun syncEngineCamera() {
        skyView?.lstHours = lstHours
        skyView?.latDeg = latDeg
        skyView?.mountRa = mountRa
        skyView?.mountDec = mountDec
    }

    private suspend fun cmdOrNull(cmd: String, timeoutMs: Long): String? = try {
        lastCmdError = ""
        Core.client.cmd(cmd, timeoutMs).trim().ifEmpty { null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        lastCmdError = e.message ?: e.javaClass.simpleName
        null
    }

    private fun select(o: SkyObj?) {
        selectedObj = o
        if (o == null) lastMsg = ""
        skyView?.setSelection(o)
        skyView?.requestRender()
    }

    private fun requestGoto(o: SkyObj) {
        val (alt, _) = SkyMath.altAz(o.ra, o.dec, lstHours, latDeg)
        if (alt < 0.5) {
            toast("目标在地平以下，固件将拒绝 GOTO")
            return
        }
        if (!Core.client.isReady()) {
            toast("请先连接赤道仪")
            return
        }
        gotoConfirmObj = o
    }

    private fun sendGoto(o: SkyObj) {
        if (gotoBusy) {
            toast("上一条 GOTO 仍在下发")
            return
        }
        lastMsg = "正在下发 ${o.name}…"
        lifecycleScope.launch {
            gotoBusy = true
            try {
                val raCmd = ":Sr" + SkyMath.raToHms(o.ra)
                val decCmd = ":Sd" + SkyMath.decToDms(o.dec)
                var r1 = cmdOrNull(raCmd, 1500)
                var r2 = cmdOrNull(decCmd, 1500)
                if (r1 == null) r1 = cmdOrNull(raCmd, 1800)
                if (r2 == null) r2 = cmdOrNull(decCmd, 1800)

                if (r1 == "0" || r2 == "0") {
                    lastMsg = "固件拒绝坐标（:Sr→${r1 ?: "无"} :Sd→${r2 ?: "无"}）"
                    toast(lastMsg)
                    return@launch
                }
                if (r1 != "1" || r2 != "1") {
                    if (!verifyTarget(o)) {
                        val why = lastCmdError.ifEmpty { "回读目标坐标不一致" }
                        lastMsg = "目标未写入（:Sr→${r1 ?: "无"} :Sd→${r2 ?: "无"}；$why）"
                        toast(lastMsg)
                        return@launch
                    }
                    toast("固件未回执，但目标坐标回读一致，继续 GOTO")
                }

                val r3 = cmdOrNull(":MS", 2000)
                val code = r3?.trim()?.takeIf { it.isNotEmpty() }?.first()?.digitToIntOrNull()
                val msg = MS_RESULT[code]
                    ?: if (r3 == null) "指令已下发，固件未回应答" else "未知应答 $r3"
                lastMsg = "GOTO ${o.name}：$msg"
                toast(lastMsg)
            } finally {
                gotoBusy = false
            }
        }
    }

    private suspend fun verifyTarget(o: SkyObj): Boolean {
        val raHours = cmdOrNull(":Gr", 1200)?.let { SkyMath.parseHms(it) } ?: return false
        val decDeg = cmdOrNull(":Gd", 1200)?.let { SkyMath.parseDms(it) } ?: return false
        var dRa = abs(raHours * 15.0 - o.ra)
        if (dRa > 180.0) dRa = 360.0 - dRa
        return dRa < 0.05 && abs(decDeg - o.dec) < 0.05
    }

    private fun onPhonePose(pose: SkyOrientation.SkyPose) {
        val sv = skyView ?: return
        if (follow) {
            // 直接把 60Hz 三维相机基交给渲染引擎（全线程安全，无主线程排队抖动）
            sv.setArPose(pose)
        } else {
            sv.phoneAlt = pose.altDeg
            sv.phoneAz = pose.azDeg
        }
        // HUD 文本读数按 ~5Hz 节流更新，避免 60Hz 触发 Compose 高频重组
        val now = System.currentTimeMillis()
        if (now - lastPhoneHudMs >= 200L) {
            lastPhoneHudMs = now
            val alt = pose.altDeg
            val az = pose.azDeg
            val dirName = when {
                az < 22.5 || az >= 337.5 -> "N"
                az < 67.5 -> "NE"
                az < 112.5 -> "E"
                az < 157.5 -> "SE"
                az < 202.5 -> "S"
                az < 247.5 -> "SW"
                az < 292.5 -> "W"
                else -> "NW"
            }
            val rotTag = when (pose.displayRotation) {
                android.view.Surface.ROTATION_90 -> "R90°"
                android.view.Surface.ROTATION_180 -> "R180°"
                android.view.Surface.ROTATION_270 -> "R270°"
                else -> "R0°"
            }
            val txt = if (follow) {
                "Alt ${"%.0f".format(alt)}°  Az ${"%.0f".format(az)}° $dirName · $rotTag"
            } else {
                "Alt ${"%.0f".format(alt)}°  Az ${"%.0f".format(az)}° $dirName"
            }
            val lowAcc = pose.lowAccuracy
            sv.post {
                phoneDirText = txt
                sensorLowAccuracy = lowAcc
            }
        }
    }

    private fun toggleFollow() {
        if (!orient.available) {
            toast("此设备缺少方向传感器，无法跟随")
            return
        }
        if (follow) {
            follow = false
            skyView?.exitArSmoothly()
        } else {
            follow = true
            orient.refreshDisplayRotation()
            orient.setSite(latDeg, eastLonDeg)
            toast(
                if (orient.fallback) "无陀螺仪，已退化为加速度+磁力计模式"
                else "举起手机对准夜空，星图将实时跟随指向（支持横竖屏）"
            )
        }
    }

    private fun centerOn(o: SkyObj) {
        follow = false
        val (alt, az) = SkyMath.altAz(o.ra, o.dec, lstHours, latDeg)
        skyView?.setManualCenter(alt.coerceIn(-88.0, 89.5), az)
    }

    private fun focusDeepSky(o: SkyObj) {
        centerOn(o)
        if (!o.isStar && !o.sub.contains("太阳系")) {
            val targetFov = when {
                o.name == "M31" || o.name == "NGC224" -> 8.0
                o.name == "M42" || o.name == "NGC1976" -> 6.0
                o.name == "M45" -> 10.0
                else -> 12.0
            }
            skyView?.setFov(targetFov)
        }
    }

    private fun recenter() {
        follow = false
        if (mountRa.isFinite()) {
            val (alt, az) = SkyMath.altAz(mountRa, mountDec, lstHours, latDeg)
            skyView?.setManualCenter(alt.coerceIn(-10.0, 89.0), az)
        } else {
            skyView?.setManualCenter(40.0, 180.0)
        }
    }

    private fun toast(s: String) {
        context?.let { Toast.makeText(it, s, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val ARG_EMBEDDED = "embedded"
        private const val ARG_SEARCH_QUERY = "search_query"

        fun newInstance(embedded: Boolean = true, searchQuery: String? = null): SkyChartFragment =
            SkyChartFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_EMBEDDED, embedded)
                    if (!searchQuery.isNullOrEmpty()) putString(ARG_SEARCH_QUERY, searchQuery)
                }
            }

        private val MS_RESULT = mapOf(
            0 to "开始转动",
            1 to "低于地平限位",
            2 to "超过天顶限位",
            3 to "控制器待机",
            4 to "已停放",
            5 to "正在 GOTO",
            6 to "超出限位",
            7 to "硬件故障",
            8 to "已在运动",
            9 to "未知错误",
        )
    }
}
