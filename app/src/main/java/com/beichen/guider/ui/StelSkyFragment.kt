package com.beichen.guider.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import android.util.Log
import java.util.concurrent.atomic.AtomicReference
import android.widget.FrameLayout
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CenterStage
import com.beichen.guider.observing.PhoneThermals
import com.beichen.guider.onstep.Epoch
import com.beichen.guider.onstep.GotoCenter
import com.beichen.guider.onstep.GotoMotion
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.polar.GotoFieldCheck
import com.beichen.guider.polar.GotoPlateSolver
import com.beichen.guider.polar.PolarCaptureFailure
import com.beichen.guider.sky.HipsTileCache
import com.beichen.guider.sky.SkyMath
import com.beichen.guider.sky.PhoneAttitudeSource
import com.beichen.guider.sky.currentSkySite
import com.beichen.guider.ui.components.BeichenTabPage
import com.beichen.guider.ui.components.BeichenTextField
import com.beichen.guider.ui.components.KeypadInput
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 星图页（Stellarium Web 引擎版）。
 *
 * 只用原版 Stellarium Web Engine（stellarium-web-engine.js/.wasm + skydata），
 * 通过自写的精简适配层 beichen-app.js 调用引擎公开 API，不引入IndigoObservatory MercStelMap 胶水。
 * WebView 通过拦截 https://beichen.sky/ 从 assets 提供全部资源，零额外依赖。
 *
 * 复用本项目的 Core.client（OnStep）与 SkyMath；保留被极轴依赖的 SkyMath 不删。
 */
class StelSkyFragment : Fragment(), BeichenTabPage {

    private val embedded: Boolean
        get() = arguments?.getBoolean(ARG_EMBEDDED, true) ?: true

    private var webView: WebView? = null
    /** DSS 深空影像瓦片缓存；只有用户打开影像开关时才会产生网络请求。 */
    private val hipsCache: HipsTileCache by lazy {
        val ctx = requireContext().applicationContext
        HipsTileCache.create(java.io.File(ctx.filesDir, HipsTileCache.CACHE_DIR_NAME))
    }
    /** 手机姿态跟随的旋转矢量传感器源。 */
    private val phoneAttitude: PhoneAttitudeSource by lazy {
        PhoneAttitudeSource(requireContext().applicationContext)
    }
    /** 传感器回调只写最新值；星图 JS 自己按帧来取，避免 20Hz 跨桥调用 WebView。 */
    private val latestPhoneAttitude = AtomicReference<Triple<Double, Double, Long>?>(null)
    private val phoneAttitudeCallback: (Double, Double, Long) -> Unit = { az, alt, utcMs ->
        latestPhoneAttitude.set(Triple(az, alt, utcMs))
    }

    // ---- 引擎状态 ----
    private var engineReady by mutableStateOf(false)
    private var engineMsg by mutableStateOf("正在加载星图引擎…")
    private var diagText by mutableStateOf("")
    private var centerRa by mutableStateOf(0.0)
    private var centerDec by mutableStateOf(0.0)
    private var fovDeg by mutableStateOf(45.0)

    // ---- 赤道仪 / 站点 ----
    private var connected by mutableStateOf(false)
    private var latDeg = 39.9042   // 默认北京；首次弹窗可一键同步或手动覆盖
    private var lonDeg = 116.4074  // 东经为正（OnStep :Gg 为西经正，下发时取负）
    private var mountRa = Double.NaN
    private var mountDec = Double.NaN

    // ---- 星图时间/位置同步 ----
    private var siteSetupOpen by mutableStateOf(false)
    private var siteLatText by mutableStateOf("")
    private var siteLonText by mutableStateOf("")
    private var siteDateText by mutableStateOf("")
    private var siteTimeText by mutableStateOf("")
    private var timeAuto by mutableStateOf(true)   // true=跟随设备当前时间；false=手动固定时刻
    private var timeMillis = System.currentTimeMillis()

    private var siteSyncJob: Job? = null
    private var siteSyncing by mutableStateOf(false)
    private var siteMessage by mutableStateOf("")
    private val requestLocationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (siteSetupOpen && siteSyncing && view != null) {
            if (hasSitePermission()) locateSite()
            else siteSyncFailed("未获定位权限，请在系统设置中允许定位或手动填写坐标。")
        }
    }

    // ---- HUD 交互 ----
    private var followMount by mutableStateOf(false)
    private var followPhone by mutableStateOf(false)
    // 手机跟随刷新率固定为省电档（最流畅）——开关已按用户要求移除。
    private var phoneAttitudeAvailable by mutableStateOf(true)
    private val displayPrefs = SkyDisplayPreferences { requireContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private var nightVision by displayPrefs.nightVision
    private var settingsOpen by mutableStateOf(false)
    private var showConstellationLines by displayPrefs.constellationLines
    private var showAtmosphere by displayPrefs.atmosphere
    private var showEquatorialGrid by displayPrefs.equatorialGrid
    private var showHorizontalGrid by displayPrefs.horizontalGrid
    private var showMeridian by displayPrefs.meridian
    private var showLandscape by displayPrefs.landscape
    private var showDss by displayPrefs.dss
    private var searchOpen by mutableStateOf(false)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<SkyHit>>(emptyList())
    // evaluateJavascript 回调可能晚于下一次输入；用序号丢弃过期结果，避免"木"的空结果覆盖"木星"。
    private var searchSeq = 0
    private var selected by mutableStateOf<SkyHit?>(null)
    private var skyQuiet by mutableStateOf(false)
    private var gotoBusy = false
    // 单反主相机拍照解析闭环居中执行中（GOTO 到位后拍图→解析→修正，可能持续数秒）
    private var centering by mutableStateOf(false)
    private data class CenterCard(
        val target: SkyHit, val status: String, val detail: String,
        val thumbnail: android.graphics.Bitmap? = null, val warning: Boolean = false,
    )
    private var centerCard by mutableStateOf<CenterCard?>(null)
    // GOTO 后是否自动用单反主相机解析并修正居中（设置面板可关闭，默认开）
    private var gotoCenter by mutableStateOf(true)
    // 赤道仪物理转动中（:D 查询）。gotoBusy 只在发命令那一瞬为 true，
    // 真正的 GOTO  slew 会持续数秒；按钮"GOTO 中…"用这个状态驱动。
    private var slewing by mutableStateOf(false)
    private var gotoCmdAtMs = 0L   // 上次下发 GOTO 的时刻，供 demo 模式下 :D 不可用时兜底
    private var toastText by mutableStateOf("")
    // GOTO 太阳等危险目标：先弹二次确认，用户确认风险后才真正下发。
    private var pendingDangerousGoto by mutableStateOf<SkyHit?>(null)
    // 用户自定义的望远镜名称（显示在星图望远镜图标下方，与图标一体）。
    private var telescopeName by mutableStateOf("望远镜")

    private var tabVisible = false
    private var hostStarted = false
    private var pollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(requireContext())
        if (!embedded) tabVisible = true
        reloadSiteFromPrefs()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            BeichenTheme(immersive = true, manageWindow = !embedded) {
                StelSkyScreen()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hostStarted = true
        syncPolling()
        // 回到前台时若手机跟随仍处于开启状态，恢复传感器（onStop 时已注销）。
        if (followPhone && phoneAttitude.available) {
            latestPhoneAttitude.set(null)
            evalSky("BeichenSky.setPhoneFollow(true);")
            val ok = phoneAttitude.start(latDeg, lonDeg, phoneAttitudeCallback)
            Log.i(TAG, "onStart restore phone follow: $ok (${phoneAttitude.sensorLabel})")
        }
    }

    override fun onStop() {
        hostStarted = false
        // 退到后台时不再自动控制赤道仪：中止解析居中并停止仍在执行的 GOTO（普通单次 GOTO 不受影响）
        abortCenteringOnLeave("退到后台")
        if (siteSyncJob != null) cancelSiteSync()
        syncPolling()
        // 退到后台注销传感器省电；followPhone 状态保留，回前台自动恢复。
        phoneAttitude.stop()
        latestPhoneAttitude.set(null)
        super.onStop()
    }

    override fun onTabVisibilityChanged(visible: Boolean) {
        if (tabVisible == visible) return
        tabVisible = visible
        if (visible) reloadSiteFromPrefs()
        else {
            abortCenteringOnLeave("切换页面")
            cancelSiteSync()
        }
        syncPolling()
    }

    override fun handleBackPress(): Boolean {
        when {
            siteSetupOpen -> { dismissSiteSetup(); return true }
            searchOpen -> { searchOpen = false; return true }
            settingsOpen -> { settingsOpen = false; return true }
            selected != null -> { clearSkySelection(); return true }
            skyQuiet -> { skyQuiet = false; return true }
        }
        return false
    }

    /** 关闭星图界面：收起内部弹窗、停掉跟随与传感器，返回当前会话的起始页。 */
    private fun closeSkyChart() {
        abortCenteringOnLeave("关闭星图")
        cancelSiteSync()
        siteSetupOpen = false
        searchOpen = false
        settingsOpen = false
        selected = null
        pendingDangerousGoto = null
        if (followPhone) stopPhoneFollowInternal()
        if (followMount) {
            followMount = false
            evalSky("BeichenSky.setFollowMount(false);")
        }
        (activity as? MainActivity)?.returnToStart()
    }

    private fun effectiveVisible() = tabVisible || !embedded

    /** 仅可调试包打开 WebView 远程调试与详细日志，正式包保持安静。 */
    private fun isDebuggable(): Boolean {
        val flags = context?.applicationInfo?.flags ?: return false
        return flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }

    private fun syncPolling() {
        pollJob?.cancel()
        pollJob = null
        if (!hostStarted || !effectiveVisible()) return
        pollJob = lifecycleScope.launch {
            var loopCount = 0
            while (isActive) {
                // GOTO 发指令的瞬间跳过读位置，避免与 :Sr/:Sd/:MS 插队；其余时刻都要刷新，
                // 这样跟随赤道仪开启时，GOTO 转动过程中星图能实时跟着望远镜转。
                if (!gotoBusy) refreshMount()
                // 时间推送：setTime 会让引擎重算全部天体位置，是较重的操作。
                // 跟随赤道仪时轮询约 150ms 一轮，若每轮都推会明显拖慢渲染；
                // 星空在几秒内肉眼几乎无变化，跟随时降到约 2 秒一次即可，视觉零差异。
                val timeGapLoops = if (followMount) 13 else 1
                if (timeAuto && engineReady && loopCount % timeGapLoops == 0) {
                    evalSky("BeichenSky.setTime(${System.currentTimeMillis()});")
                }
                loopCount++
                // 【GOTO 跟随流畅度】跟随赤道仪时提高到约 150ms 一轮高频采样：
                // JS 侧 setMount 用 lookAt(v, 0.26s) 在采样间隔内做逐帧插值，
                // 把离散的位置跳变变成连续平滑运动，接近手滑动星图的流畅感。
                // 未跟随时低频省电，只更新望远镜位置标记。
                delay(if (followMount) 150L else 1200L)
            }
        }
    }

    private fun openSiteSetup() {
        settingsOpen = false
        reloadSiteFromPrefs()
        siteSetupOpen = true
    }

    private fun reloadSiteFromPrefs() {
        val ctx = context ?: return
        val p = ctx.getSharedPreferences(PREFS, 0)
        latDeg = p.getFloat(KEY_LAT, DEFAULT_LAT).toDouble()
        // 偏好里存东经为正；若只有旧值则用默认北京
        lonDeg = p.getFloat(KEY_LON, DEFAULT_LON).toDouble()
        timeAuto = p.getBoolean(KEY_TIME_AUTO, true)
        timeMillis = p.getLong(KEY_TIME_MILLIS, 0L).takeIf { !timeAuto && it > 0L } ?: System.currentTimeMillis()
        gotoCenter = p.getBoolean(KEY_GOTO_CENTER, true)
        telescopeName = p.getString(KEY_SCOPE_NAME, null)?.takeIf { it.isNotBlank() } ?: "望远镜"
        siteLatText = "%.5f".format(Locale.US, latDeg)
        siteLonText = "%.5f".format(Locale.US, lonDeg)
        siteDateText = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMillis))
        siteTimeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMillis))
        // 首次打开星图时引导用户填写/同步观测地点与时间。
        siteSetupOpen = !p.getBoolean(KEY_SETUP_DONE, false)
    }

    private fun saveSitePrefs() {
        val ctx = context ?: return
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putFloat(KEY_LAT, latDeg.toFloat())
            .putFloat(KEY_LON, lonDeg.toFloat())
            .putBoolean(KEY_SETUP_DONE, true)
            .putBoolean(KEY_TIME_AUTO, timeAuto)
            .putLong(KEY_TIME_MILLIS, timeMillis)
            .putString(KEY_SCOPE_NAME, telescopeName)
            .apply()
    }

    /** 用固定省电档配置下发给 JS 引擎（最流畅），引擎就绪时调用一次。 */
    private fun applyFollowRate() {
        // 引擎未就绪时 window.BeichenSky 尚未定义，直接调用会抛 ReferenceError；onReady 会补下发。
        if (!engineReady) return
        evalSky("BeichenSky.setPhoneFollowRate(${FOLLOW_RATE_MS[0]},${FOLLOW_RATE_DEG[0]});")
    }

    private fun hasSitePermission() = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
    ).any { ContextCompat.checkSelfPermission(requireContext(), it) == PackageManager.PERMISSION_GRANTED }

    private fun cancelSiteSync() {
        siteSyncJob?.cancel()
        siteSyncJob = null
        siteSyncing = false
        siteMessage = ""
    }

    private fun dismissSiteSetup() {
        cancelSiteSync()
        siteSetupOpen = false
        saveSitePrefs()
    }

    private fun syncSiteFromDevice() {
        if (siteSyncing) return
        siteSyncing = true
        siteMessage = ""
        if (hasSitePermission()) locateSite()
        else requestLocationPermission.launch(arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION
        ))
    }

    private fun syncDeviceTime() {
        timeAuto = true
        timeMillis = System.currentTimeMillis()
        siteDateText = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMillis))
        siteTimeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMillis))
    }

    private fun siteSyncFailed(reason: String) {
        siteSyncing = false
        // 只更新时间，不把旧坐标或北京默认值当作定位结果保存，也不覆盖用户正在输入的坐标。
        syncDeviceTime()
        applySite()
        siteMessage = "仅同步了设备时间。$reason"
    }

    private fun locateSite() {
        val manager = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (manager == null || !LocationManagerCompat.isLocationEnabled(manager)) {
            siteSyncFailed("系统定位已关闭，请开启后重试。")
            return
        }
        val job = viewLifecycleOwner.lifecycleScope.launch {
            val fix = try {
                manager.currentSkySite()
            } catch (e: SecurityException) {
                null
            }
            if (!isActive || !siteSetupOpen) return@launch
            siteSyncJob = null
            if (fix == null) {
                siteSyncFailed("未取得当前位置，请在开阔处重试或手动填写坐标。")
                return@launch
            }
            latDeg = fix.latitude
            lonDeg = fix.longitude
            siteLatText = "%.5f".format(Locale.US, latDeg)
            siteLonText = "%.5f".format(Locale.US, lonDeg)
            syncDeviceTime()
            applySite()
            dismissSiteSetup()
            val precise = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val kind = if (precise) "位置" else "大致位置"
            showToast("已同步$kind  $siteLatText°, $siteLonText°  ·  $siteTimeText")
        }
        // 缓存命中时协程会同步完成，无需保留已经结束的任务。
        siteSyncJob = job.takeIf { it.isActive }
    }

    /** 手动输入：纬度北纬为正、经度东经为正；日期时间为设备本地时区。 */
    private fun saveManualSite() {
        cancelSiteSync()
        val lat = siteLatText.trim().toDoubleOrNull()
        val lon = siteLonText.trim().toDoubleOrNull()
        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            siteMessage = "经纬度无效：纬度 -90~90，经度 -180~180（东经为正）"
            return
        }
        val date = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(siteDateText.trim()) }.getOrNull()
        val time = runCatching { SimpleDateFormat("HH:mm", Locale.US).parse(siteTimeText.trim()) }.getOrNull()
        if (date == null || time == null) {
            siteMessage = "时间格式：日期 YYYY-MM-DD，时刻 HH:MM"
            return
        }
        val cal = Calendar.getInstance().apply { this.time = date }
        val tcal = Calendar.getInstance().apply { this.time = time }
        cal.set(Calendar.HOUR_OF_DAY, tcal.get(Calendar.HOUR_OF_DAY))
        cal.set(Calendar.MINUTE, tcal.get(Calendar.MINUTE))
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        latDeg = lat
        lonDeg = lon
        timeMillis = cal.timeInMillis
        saveSitePrefs()
        applySite()
        siteSetupOpen = false
        showToast(if (timeAuto) "已保存位置；时间仍跟随设备" else "已保存位置与手动时间")
    }

    private suspend fun refreshMount() {
        connected = try { Core.client.isReady() } catch (e: Exception) { false }
        if (!connected) {
            mountRa = Double.NaN
            mountDec = Double.NaN
            evalSky("BeichenSky.setMount(NaN, NaN);")
            return
        }
        try {
            // 【单位修复】:GR 返回 HH:MM:SS（小时），parseHms 也返回小时；
            // JS 的 setMount(raHours, decDeg) 同样收小时。之前这里 ×15 变成度，
            // 传给 JS 后又被当小时解析，赤经放大 15 倍，望远镜标记被投影到视场背后而永远不显示。
            val raReply = Core.client.cmd(":GR", 900).trim().trimEnd('#')
            val decReply = Core.client.cmd(":GD", 900).trim().trimEnd('#')
            SkyMath.parseHms(raReply)?.let { mountRa = it }
            SkyMath.parseDms(decReply)?.let { mountDec = it }
            // 始终推送当前指向：JS 侧 setMount 会更新望远镜位置标记，
            // 且仅在 followMount 开启时才 lookAt 转动视角。这样不跟随时也能看到望远镜在哪。
            if (mountRa.isFinite() && mountDec.isFinite()) {
                evalSky("BeichenSky.setMount($mountRa,$mountDec);")
            }
            // 居中期间由闭环独占 :D，星图仍刷新指向。普通 GOTO 也不能把超时当成到位。
            if (centering || gotoBusy) return
            val moving = when {
                Core.client.demoMode -> false
                else -> MountCmd.parseGotoMoving(safeCmd(MountCmd.IS_MOVING, 500))
                    // 仅普通 GOTO 的按钮可用完整状态字回退，自动曝光必须完成全部复核。
                    ?: if (slewing && !centering) GotoMotion.parseStatus(safeCmd(OnStepCmd.STATUS))?.slewing else null
            } ?: return
            if (centering || gotoBusy) return
            if (moving) {
                if (!slewing) slewing = true
            } else if (slewing) {
                // 短暂的起转宽限期，防止刚发 :MS 就熄灭按钮。
                if (gotoCmdAtMs == 0L || System.currentTimeMillis() - gotoCmdAtMs > 2500L) {
                    slewing = false
                    gotoCmdAtMs = 0L
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 断链只保留上次读数，不崩
        }
    }

    private fun evalSky(script: String) {
        val wv = webView ?: return
        // 引擎可能正在 reload：Kotlin 的 engineReady 还是上次的值，但 JS 上下文已重建、
        // window.BeichenSky 尚未挂载。对 BeichenSky 调用统一加 typeof 守卫，避免 ReferenceError。
        val safe = if (script.startsWith("BeichenSky."))
            "if(typeof BeichenSky!=='undefined'){$script}" else script
        wv.evaluateJavascript(safe, null)
    }

    private fun applySite() {
        val now = if (timeAuto) System.currentTimeMillis() else timeMillis
        evalSky("BeichenSky.setObserver($latDeg,$lonDeg,$now);")
        if (engineReady) evalSky("BeichenSky.requestView();")
        if (followPhone && hostStarted) {
            phoneAttitude.stop()
            latestPhoneAttitude.set(null)
            phoneAttitude.start(latDeg, lonDeg, phoneAttitudeCallback)
        }
    }

    /** 把 Compose 里的显示开关一次性同步给 JS/引擎。 */
    private fun applySkyAppearance() {
        evalSky("BeichenSky.setSkyAppearance($showEquatorialGrid,$showHorizontalGrid,$showMeridian,$showConstellationLines);")
        evalSky("BeichenSky.setAtmosphereVisible($showAtmosphere);")
        evalSky("BeichenSky.setLandscapeVisible($showLandscape);")
        evalSky("BeichenSky.setDssVisible($showDss);")
    }

    /** 开启手机姿态跟随：注册传感器，持续把设备指向推给星图引擎。 */
    private fun startPhoneFollow() {
        if (!phoneAttitude.available) {
            phoneAttitudeAvailable = false
            showToast("此设备没有方向传感器，无法使用手机跟随")
            followPhone = false
            evalSky("BeichenSky.setPhoneFollow(false);")
            return
        }
        // 与赤道仪跟随互斥，避免两个视角源抢光轴。
        if (followMount) {
            followMount = false
            evalSky("BeichenSky.setFollowMount(false);")
        }
        latestPhoneAttitude.set(null)
        val started = phoneAttitude.start(latDeg, lonDeg, phoneAttitudeCallback)
        if (!started) {
            showToast("方向传感器启动失败")
            followPhone = false
            evalSky("BeichenSky.setPhoneFollow(false);")
            return
        }
        followPhone = true
        evalSky("BeichenSky.setPhoneFollow(true);")
        showToast("手机跟随已开：转动手机，星图实时跟随；手动拖动星图会自动退出")
    }

    /** 关闭手机姿态跟随并注销传感器。 */
    private fun stopPhoneFollowInternal() {
        phoneAttitude.stop()
        latestPhoneAttitude.set(null)
        followPhone = false
    }

    fun togglePhoneFollow() {
        if (followPhone) {
            stopPhoneFollowInternal()
            evalSky("BeichenSky.setPhoneFollow(false);")
        } else {
            startPhoneFollow()
        }
    }

    // ---- JS 桥：引擎 -> Kotlin ----
    private inner class AndroidSkyBridge {
        @JavascriptInterface
        fun onReady(ignored: String) {
            Log.i(TAG, "Stellarium engine onReady")
            requireActivity().runOnUiThread {
                engineReady = true
                skyBlockers.forEach { (slot, rect) ->
                    evalSky("BeichenSky.reserveLabelArea($slot,$rect);")
                }
                engineMsg = ""
                // 页面在 WebView 首次布局前初始化时 canvas 可能还是 0×0，
                // ready 后强制补一次 resize，避免 WebGL viewport 为空导致黑屏。
                evalSky("window.dispatchEvent(new Event('resize'));")
                applySite()
                evalSky("BeichenSky.setFov($fovDeg);")
                evalSky("BeichenSky.setNightVision($nightVision);")
                evalSky("BeichenSky.setScopeName(${jsQuote(telescopeName)});")
                applyFollowRate()
                // 梅西耶圈已按用户要求移除开关，JS 侧默认关闭，这里再显式确保一次。
                evalSky("BeichenSky.setMessierVisible(false);")
                applySkyAppearance()
                evalSky("BeichenSky.requestView();")
                // 引擎加载较慢时用户可能已经输入了搜索词；ready 后补搜一次，
                // 否则 doSearch 早退留下空结果，界面误报"未找到"。
                if (searchQuery.isNotBlank()) doSearch(searchQuery)
                // 调试包：ready 后抓一次 framebuffer 快照存盘，用于确定性验证引擎绘制内容。
                if (isDebuggable()) {
                    webView?.postDelayed({ evalSky("BeichenSky.snapshot(0.5);") }, 2500)
                }
            }
        }

        @JavascriptInterface
        fun onEngineError(message: String) {
            Log.e(TAG, "Stellarium engine error: $message")
            requireActivity().runOnUiThread {
                engineReady = false
                engineMsg = "星图引擎加载失败：$message"
            }
        }

        /** JS 侧上报的 WebGL / canvas / UA 诊断，真机黑屏时一眼定位。 */
        @JavascriptInterface
        fun onDiag(payload: String) {
            Log.d(TAG, "diag: $payload")
            requireActivity().runOnUiThread { diagText = payload }
        }

        /**
         * 接收 JS 从 WebGL framebuffer 读回编码的 PNG dataURL，保存到应用私有目录。
         * 用于绕过合成层截图黑的限制，确定性验证引擎真实绘制内容。仅调试包写文件。
         */
        @JavascriptInterface
        fun onSnapshot(dataUrl: String) {
            if (!isDebuggable()) return
            try {
                val b64 = dataUrl.substringAfter("base64,", "")
                if (b64.isEmpty()) { Log.w(TAG, "snapshot empty"); return }
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                val out = java.io.File(requireContext().filesDir, "sky_snapshot.png")
                out.writeBytes(bytes)
                Log.i(TAG, "snapshot saved: ${out.absolutePath} (${bytes.size} bytes)")
            } catch (e: Exception) {
                Log.e(TAG, "snapshot save failed: ${e.message}")
            }
        }

        @JavascriptInterface
        fun onViewChanged(payload: String) {
            try {
                val j = JSONObject(payload)
                val ra = j.optDouble("raHours", Double.NaN)
                val dec = j.optDouble("decDegrees", Double.NaN)
                val fov = j.optDouble("fovDegrees", Double.NaN)
                requireActivity().runOnUiThread {
                    if (ra.isFinite()) centerRa = ra
                    if (dec.isFinite()) centerDec = dec
                    if (fov.isFinite() && fov > 0) fovDeg = fov
                }
            } catch (_: Exception) { }
        }

        @JavascriptInterface
        fun onTargetSelected(payload: String) {
            try {
                val j = JSONObject(payload)
                val name = j.optString("name", "").ifBlank { "选中目标" }
                val ra = j.optDouble("raHours", Double.NaN)
                val dec = j.optDouble("decDegrees", Double.NaN)
                requireActivity().runOnUiThread {
                    if (!centering) centerCard = null
                    selected = SkyHit(name, ra, dec)
                }
            } catch (_: Exception) { }
        }

        @JavascriptInterface
        fun onSelectionCleared(source: String) {
            activity?.runOnUiThread {
                if (source == "tap" && !settingsOpen && !searchOpen && !siteSetupOpen && pendingDangerousGoto == null) {
                    skyQuiet = selected != null || !skyQuiet
                }
                if (!centering) centerCard = null
                selected = null
            }
        }

        @JavascriptInterface
        fun onFollowMountChanged(value: String) {
            val on = value.equals("true", ignoreCase = true)
            requireActivity().runOnUiThread { followMount = on }
        }

        /** JS 渲染循环主动拉取最新姿态：az,alt,utcMs；没有新数据时返回空串。 */
        @JavascriptInterface
        fun getPhoneAttitude(): String {
            val v = latestPhoneAttitude.get() ?: return ""
            return "${v.first},${v.second},${v.third}"
        }

        /** JS 侧因用户拖动/传感器超时而自动停止手机跟随时，同步状态并注销传感器。 */
        @JavascriptInterface
        fun onPhoneFollowChanged(value: String) {
            val on = value.equals("true", ignoreCase = true)
            requireActivity().runOnUiThread {
                if (followPhone && !on) stopPhoneFollowInternal()
                followPhone = on
            }
        }

    }

    /**
     * IndigoObservatory同款渲染路径：WebView 直接显示引擎 WebGL 画面，不再用 ImageView 覆盖层
     * 和 readPixels 帧推送（那是黑屏/卡顿的根源）。触摸与短按拾取全部交给引擎 +
     * JS sky-tap.js 处理，原生层不再拦截。
     */
    private fun buildSkyView(): FrameLayout {
        val wv = buildWebView()
        return FrameLayout(requireContext()).apply {
            addView(wv, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(): WebView = WebView(requireContext()).apply {
        setBackgroundColor(android.graphics.Color.BLACK)
        // 软件层会直接废掉 WebGL，必须保持硬件层。
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        if (isDebuggable()) WebView.setWebContentsDebuggingEnabled(true)
        addJavascriptInterface(AndroidSkyBridge(), "AndroidSky")

        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                val line = "JS ${message.messageLevel()} @${message.sourceId()}:${message.lineNumber()} ${message.message()}"
                when (message.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> Log.e(TAG, line)
                    ConsoleMessage.MessageLevel.WARNING -> Log.w(TAG, line)
                    else -> Log.d(TAG, line)
                }
                return true
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                return assetResponse(request.url.toString())
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                Log.e(TAG, "resource failed: ${request.url} code=${error.errorCode} ${error.description}")
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                Log.e(TAG, "HTTP ${errorResponse.statusCode}: ${request.url}")
            }
        }
        webView = this
        // 必须等 WebView 完成首次布局后再 loadUrl：引擎在 onReady 时按 canvas 真实尺寸
        // 初始化 WebGL viewport，过早加载会得到 0×0 viewport 导致黑屏。
        // 用 OnGlobalLayoutListener 而不是固定 post：Compose 里首次布局可能晚好几帧。
        viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (!isAttachedToWindow || width <= 0 || height <= 0) return
                viewTreeObserver.removeOnGlobalLayoutListener(this)
                loadUrl("https://beichen.sky/beichen-index.html")
            }
        })
    }

    /** 把 https://beichen.sky/<path> 映射到 assets/stellarium/<path>。 */
    private fun assetResponse(url: String): WebResourceResponse? {
        if (!url.startsWith(BASE_URL)) return null
        var path = url.removePrefix(BASE_URL).substringBefore('?')
        if (path.isEmpty()) path = "beichen-index.html"
        // 防目录穿越
        if (path.contains("..")) return null
        // DSS 深空影像瓦片：本地缓存优先，缺失时联网拉取 CDS DSSColor。
        // 任何异常都必须转成 404，否则会把异常抛到 Chromium UI 线程导致闪退。
        if (path.startsWith("hips/dss/")) {
            return try {
                val rel = HipsTileCache.parsePath(url) ?: return HipsTileCache.notFound()
                val file = hipsCache.getOrFetch(rel) ?: return HipsTileCache.notFound()
                HipsTileCache.response(file, rel)
            } catch (e: Exception) {
                Log.w(TAG, "DSS tile failed: $path (${e.message})")
                HipsTileCache.notFound()
            }
        }
        return try {
            val bytes = requireContext().assets.open("stellarium/$path").use { it.readBytes() }
            val mime = when {
                path.endsWith(".html") -> "text/html"
                path.endsWith(".js") -> "application/javascript"
                path.endsWith(".css") -> "text/css"
                path.endsWith(".wasm") -> "application/wasm"
                path.endsWith(".json") -> "application/json"
                path.endsWith(".png") -> "image/png"
                path.endsWith(".webp") -> "image/webp"
                path.endsWith(".jpg") -> "image/jpeg"
                path.endsWith(".dat") || path.endsWith(".txt") || path.endsWith(".eph") || path.endsWith(".utf8") -> "text/plain"
                path.endsWith(".ttf") -> "font/ttf"
                else -> "application/octet-stream"
            }
            // 二进制资源不能带 charset，否则 WebAssembly.instantiateStreaming 可能拒绝
            // application/wasm; charset=utf-8 这类 Content-Type。
            val binary = mime == "application/wasm" || mime == "application/octet-stream" ||
                mime.startsWith("image/") || mime.startsWith("font/")
            val encoding = if (binary) null else "utf-8"
            val headers = mapOf(
                "Content-Length" to bytes.size.toString(),
                "Access-Control-Allow-Origin" to "*",
                "Cache-Control" to "no-store"
            )
            WebResourceResponse(mime, encoding, 200, "OK", headers, ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            Log.w(TAG, "asset miss: $path (${e.javaClass.simpleName})")
            // 目录路径或不存在的文件：返回 404，让引擎按 HTTP 语义正确处理（避免把空串当有效数据）
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                emptyMap(), ByteArrayInputStream("".toByteArray()))
        }
    }

    override fun onDestroyView() {
        abortCenteringOnLeave("页面销毁")
        cancelSiteSync()
        phoneAttitude.stop()
        latestPhoneAttitude.set(null)
        followPhone = false
        webView?.let { wv ->
            wv.parent?.let { (it as? ViewGroup)?.removeView(wv) }
            wv.destroy()
        }
        webView = null
        engineReady = false
        skyBlockers.clear()
        super.onDestroyView()
    }

    // ---- 搜索 / GOTO ----
    private fun doSearch(query: String) {
        val seq = ++searchSeq
        if (!engineReady || query.isBlank()) {
            searchResults = emptyList()
            return
        }
        webView?.evaluateJavascript("BeichenSky.search(${jsQuote(query)});") { raw ->
            val exact = parseSearchResult(raw)
            requireActivity().runOnUiThread {
                // 只接受最新一次查询的结果，避免逐字输入时旧回调覆盖新结果。
                if (seq == searchSeq && query == searchQuery) searchResults = exact
            }
            // 精确匹配不到时给出联想候选：中文前缀（水 -> 水星/水委一）、编号前缀（m3 -> M31/M32）。
            if (exact.isEmpty()) {
                webView?.evaluateJavascript("BeichenSky.suggest(${jsQuote(query)});") { suggested ->
                    val list = parseSearchResult(suggested)
                    requireActivity().runOnUiThread {
                        if (seq == searchSeq && query == searchQuery) searchResults = list
                    }
                }
            }
        }
    }

    private fun parseSearchResult(raw: String?): List<SkyHit> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return try {
            // WebView.evaluateJavascript 把 JS 返回值编码为 JSON 值：
            // JS 返回 '[{"name":"木星"}]' 时，raw 实际是 '"[{\\"name\\":\\"木星\\"}]"'。
            // 早期只做 trim('"') 会留下反斜杠，导致 JSONArray 解析失败、永远显示"未找到"。
            val value = JSONTokener(raw).nextValue()
            val arr = when (value) {
                is JSONArray -> value
                is String -> JSONArray(value)
                else -> return emptyList()
            }
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name", "")
                val ra = o.optDouble("raHours", Double.NaN)
                val dec = o.optDouble("decDegrees", Double.NaN)
                if (name.isBlank() || !ra.isFinite() || !dec.isFinite()) null
                else SkyHit(name, ra, dec)
            }
        } catch (e: Exception) {
            Log.w(TAG, "parseSearchResult failed: ${e.message}")
            emptyList()
        }
    }

    private fun clearSkySelection() {
        if (!centering) centerCard = null
        selected = null
        evalSky("BeichenSky.clearSelection();")
    }

    /** 仅居中/选中星图目标，与赤道仪是否连接无关。 */
    private fun centerOnSky(hit: SkyHit) {
        selected = hit
        // 优先让引擎按名称选中并锁定；失败再用搜索结果里的精确坐标兜底居中。
        webView?.evaluateJavascript("BeichenSky.selectByName(${jsQuote(hit.name)},0.8);") { raw ->
            if (raw?.trim() != "true") {
                requireActivity().runOnUiThread {
                    evalSky("BeichenSky.centerOnRaDec(${hit.ra},${hit.dec},0.8);")
                }
            }
        }
    }

    /** 太阳是危险目标：必须二次确认，否则直视/成像会烧毁设备并永久失明。 */
    private fun isDangerousSun(name: String): Boolean {
        val n = name.trim().lowercase()
        return n == "太阳" || n == "sun" || n == "sol" || n == "the sun"
    }

    private fun requestGoto(hit: SkyHit) {
        // 无论赤道仪是否连接，点搜索结果都先把目标放到屏幕中央。
        centerOnSky(hit)
        // slewing 也算忙：普通 GOTO 转动期间再发 :Sr/:Sd/:MS 会被固件拒绝（正在移动/正在执行其它 GOTO）
        if (gotoBusy || centering || slewing) { showToast("上一条 GOTO 仍在执行，星图已居中"); return }
        if (!Core.client.isReady()) {
            showToast("已居中 ${hit.name}；连接赤道仪后可 GOTO")
            return
        }
        // 危险目标（太阳）先弹二次确认，用户点「我已经了解风险」后才真正下发 GOTO。
        if (isDangerousSun(hit.name)) {
            pendingDangerousGoto = hit
            return
        }
        executeGoto(hit)
    }

    private var gotoJob: Job? = null
    private var centerMount: OnStepClient.CommandSession? = null
    internal val observationActive get() = gotoBusy || centering || slewing || gotoJob?.isActive == true
    /** 目标居中容差（角秒）与最多 GOTO 次数（含首次） */
    private val centerToleranceArcsec = 40.0
    private val centerMaxIterations = 4

    /** 普通 GOTO（不解析居中）：:Sr/:Sd/:MS，并把 :MS 返回码翻译成中文提示；返回是否成功开始。 */
    private suspend fun executeGotoPlain(hit: SkyHit): Boolean {
        gotoBusy = true
        try {
            // 【单位修复】SkyHit.ra 来自星图搜索/选中，单位是「小时」；
            // SkyMath.raToHms() 的入参按 SkyMath 全局约定是「度」。之前直接传小时，
            // 函数内部又 /15，导致发给赤道仪的赤经只有真实值的 1/15，
            // 赤道仪因此把目标算到地平线下并返回 :MS=1。这里必须 ×15。
            val raCmd = ":Sr" + SkyMath.raToHms(hit.ra * 15.0)
            val decCmd = ":Sd" + SkyMath.decToDms(hit.dec)
            val r1 = safeCmd(raCmd)
            val r2 = safeCmd(decCmd)
            Log.d(TAG, "GOTO ${hit.name}: raHours=${hit.ra}, decDeg=${hit.dec}, $raCmd -> $r1, $decCmd -> $r2")
            if (r1 == "0" || r2 == "0") {
                showToast("GOTO ${hit.name}：失败，原因：固件拒绝坐标输入（$raCmd / $decCmd）")
                return false
            }
            val r3 = safeCmd(":MS", 2000)
            Log.d(TAG, "GOTO ${hit.name}: :MS -> $r3")
            // GOTO 真正启动后点亮"GOTO 中…"状态，由 refreshMount 的 :D 检测在到位后清除。
            if (MountCmd.gotoResult(r3 ?: "") == MountCmd.GotoResult.STARTED) {
                gotoCmdAtMs = System.currentTimeMillis()
                slewing = true
            }
            showToast(interpretGotoResult(hit, r3))
            return MountCmd.gotoResult(r3 ?: "") == MountCmd.GotoResult.STARTED
        } finally {
            gotoBusy = false
        }
    }

    /**
     * 真正下发 GOTO。
     * - 未勾选「GOTO 后解析居中」、或单反不可用时：保持原来的单次 GOTO；
     * - 勾选且单反已连接时：GOTO → 等 :D 停稳 → 单反拍照并用星表解析实际中心 →
     *   偏差超过容差就按球面旋转修正指令坐标，直到居中或达到次数上限。
     *   太阳等危险目标绝不自动居中（只走普通 GOTO）。
     */
    private fun executeGoto(hit: SkyHit) {
        if (gotoJob?.isActive == true) return
        gotoJob = lifecycleScope.launch {
            centerCard = null
            val camera = Core.polarDslr.value
            val skip = when {
                !gotoCenter -> CenterStage.DISABLED
                isDangerousSun(hit.name) -> CenterStage.SUN
                camera == null || !camera.connected -> CenterStage.NO_CAMERA
                camera.occupied -> CenterStage.BUSY
                else -> null
            }
            if (skip != null) {
                ConnectionDiagnostics.centerStage(0, skip)
                val ok = executeGotoPlain(hit)
                val skipReason = when (skip) {
                    CenterStage.NO_CAMERA -> "单反未连接"
                    CenterStage.BUSY -> "单反正忙"
                    else -> null
                }
                if (ok && skipReason != null) {
                    showToast("GOTO ${hit.name}：成功（$skipReason，未自动解析居中）", 3200)
                }
                return@launch
            }
            val ctx = context?.applicationContext
            if (ctx == null) { executeGotoPlain(hit); return@launch }
            val session = camera ?: return@launch
            val optics = GotoOptics.read(ctx, session.directRaw)
            if (optics == null) {
                ConnectionDiagnostics.centerStage(0, CenterStage.OPTICS_MISSING)
                settingsOpen = true
                showToast("未转动。请填写主镜焦距和原始像元，或关闭解析居中后再 GOTO", 4800)
                return@launch
            }
            centering = true
            centerCard = CenterCard(hit, "准备解析居中", "正在加载星库…")
            var attempt = 0
            try {
                val mount = Core.client.CommandSession()
                centerMount = mount
                ConnectionDiagnostics.centerSetup(optics.exposureMs, centerToleranceArcsec, optics.focalMm, optics.pixelUm)
                val solver = try {
                    GotoPlateSolver.prepare(ctx)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ConnectionDiagnostics.centerStage(0, CenterStage.CATALOG_FAILED)
                    centerCard = CenterCard(hit, "未发送 GOTO", "星库加载失败", warning = true)
                    showToast("星库加载失败，请在三点极轴中检查星库。未发送 GOTO", 4500)
                    return@launch
                }
                val engine = GotoCenter(
                    toleranceArcsec = centerToleranceArcsec,
                    maxIterations = centerMaxIterations,
                )
                val motion = GotoMotion { command -> safeCmd(command, 1000, mount) }
                // 星图搜索给的是 JNOW（当前历元）坐标，星表解析出的中心是 J2000：
                // 目标先岁差回 J2000 再比较；首次 GOTO 仍发星图原坐标（JNOW），与普通 GOTO 一致。
                val commandYear = Epoch.nowYear()
                val targetJ2000 = Epoch.precess(hit.ra, hit.dec, commandYear, Epoch.J2000)
                val result = engine.run(
                    targetRaDeg = targetJ2000.first * 15.0,
                    targetDecDeg = targetJ2000.second,
                    initialRaDeg = hit.ra * 15.0,
                    initialDecDeg = hit.dec,
                    goto = { ra, dec ->
                        attempt++
                        centerCard = if (attempt == 1) CenterCard(hit, "第 1 次 · GOTO", solver.label)
                            else centerCard?.copy(status = "第 ${attempt - 1} 帧 · 正在修正")
                        motion.reset()
                        sendGotoForCenter(hit, ra, dec, mount, session, attempt)
                    },
                    moving = {
                        if (!mount.ready()) null
                        else if (Core.client.demoMode) false
                        else motion.poll().also { motion.last?.let(ConnectionDiagnostics::gotoMotion) }
                    },
                    capture = { approxRa, approxDec ->
                        ConnectionDiagnostics.centerStage(attempt, CenterStage.SETTLED)
                        if (!mount.ready()) {
                            ConnectionDiagnostics.centerStage(attempt, CenterStage.MOUNT_CHANGED)
                            return@run GotoCenter.Solved.Fail("赤道仪连接已变更，已取消拍照")
                        }
                        gotoCmdAtMs = 0L
                        slewing = false
                        // 指令坐标是 JNOW，星表附近解析起点要 J2000
                        val approx = Epoch.precess(approxRa / 15.0, approxDec, commandYear, Epoch.J2000)
                        captureAndSolveForCenter(ctx, mount, motion, session, optics, solver, attempt,
                            approx.first * 15.0, approx.second)
                    },
                    toCommandEpoch = { ra, dec ->
                        val jnow = Epoch.precess(ra / 15.0, dec, Epoch.J2000, commandYear)
                        jnow.first * 15.0 to jnow.second
                    },
                    onMeasurement = { step, error, offset, rejected ->
                        ConnectionDiagnostics.centerMeasurement(step, error, offset, rejected)
                        centerCard = centerCard?.let {
                            it.copy(detail = if (rejected) "指向异常，停止修正"
                                else "${it.detail} · 偏差 %.1f″".format(error), warning = rejected)
                        }
                    },
                    onEvent = { msg -> Log.i(TAG, msg) },
                )
                ConnectionDiagnostics.centerFinish(result)
                val text = finishCenter(hit, result, mount, motion.last)
                val finalStatus = when (result) {
                    is GotoCenter.Result.Centered -> "已居中"
                    is GotoCenter.Result.OffTarget -> "未达标"
                    is GotoCenter.Result.GotoRejected -> "指令未执行"
                    is GotoCenter.Result.SlewTimeout -> "转动超时"
                    is GotoCenter.Result.StopUnconfirmed -> "停稳未确认"
                    is GotoCenter.Result.SolveFailed -> "未修正"
                }
                centerCard = centerCard?.copy(status = "$finalStatus · ${solver.label}",
                    warning = result !is GotoCenter.Result.Centered)
                Log.i(TAG, "解析居中结果：$text")
                showToast(text, 4500)
            } catch (e: CancellationException) {
                ConnectionDiagnostics.centerStage(attempt, CenterStage.CANCELLED)
                throw e
            } catch (e: Exception) {
                ConnectionDiagnostics.centerStage(attempt, CenterStage.EXCEPTION)
                centerCard = centerCard?.copy(status = "居中中断", detail = "请检查相机与星库", warning = true)
                Log.w(TAG, "解析居中异常：${e.message}", e)
                showToast("GOTO ${hit.name}：解析居中异常（${e.message ?: e.javaClass.simpleName}）", 4000)
            } finally {
                if (isActive) {
                    centering = false
                    centerMount = null
                }
            }
        }
    }

    /** 解析居中闭环里下发一次坐标 GOTO（:Sr / :Sd / :MS），失败原因已格式化为中文。 */
    private suspend fun sendGotoForCenter(
        hit: SkyHit, raDeg: Double, decDeg: Double, mount: OnStepClient.CommandSession,
        camera: PolarDslrSession, attempt: Int,
    ): GotoCenter.StartResult {
        // 星库校验和目标坐标写入都可能耗时。写坐标前和启动转动前各复查一次。
        fun cameraRejection(): GotoCenter.StartResult.Rejected? {
            if (Core.polarDslr.value !== camera || !camera.connected) {
                ConnectionDiagnostics.centerStage(attempt, CenterStage.CAMERA_CHANGED)
                return GotoCenter.StartResult.Rejected("主相机连接已变更，未发送 GOTO")
            }
            if (camera.occupied) {
                ConnectionDiagnostics.centerStage(attempt, CenterStage.BUSY)
                return GotoCenter.StartResult.Rejected("主相机正忙，未发送 GOTO")
            }
            return null
        }
        cameraRejection()?.let { return it }
        ConnectionDiagnostics.centerStage(attempt, CenterStage.GOTO)
        gotoBusy = true
        try {
            val raCmd = MountCmd.setTargetRa(GotoCenter.normRa(raDeg) / 15.0)
            val decCmd = MountCmd.setTargetDec(decDeg)
            if (safeCmd(raCmd, session = mount) != "1" || safeCmd(decCmd, session = mount) != "1") {
                return GotoCenter.StartResult.Rejected("GOTO ${hit.name}：赤道仪未确认目标坐标，未发送转动指令")
            }
            cameraRejection()?.let { return it }
            val r3 = safeCmd(MountCmd.GOTO, 2000, mount)
            Log.d(TAG, "居中 GOTO ${hit.name}: :MS -> $r3")
            if (r3 == null || r3.length != 1 || r3[0] !in '0'..'9') {
                // 写出 :MS 后失去应答或收到其它指令的迟到回包，不能确认转动是否已开始。
                return GotoCenter.StartResult.Rejected("GOTO ${hit.name}：启动应答缺失或异常，${requestCenterStop(mount)}")
            }
            return if (MountCmd.gotoResult(r3) == MountCmd.GotoResult.STARTED) {
                gotoCmdAtMs = System.currentTimeMillis()
                slewing = true
                GotoCenter.StartResult.Started
            } else {
                GotoCenter.StartResult.Rejected(interpretGotoResult(hit, r3))
            }
        } finally {
            gotoBusy = false
        }
    }

    /** 每轮只拍一张。附近匹配不足时，复用同一帧盲解，不接受未经复核的弱匹配。 */
    private suspend fun captureAndSolveForCenter(
        ctx: Context, mount: OnStepClient.CommandSession, motion: GotoMotion, session: PolarDslrSession,
        optics: GotoOptics, solver: GotoPlateSolver, attempt: Int, approxRaDeg: Double, approxDecDeg: Double,
    ): GotoCenter.Solved {
        fun fail(stage: CenterStage, message: String): GotoCenter.Solved.Fail {
            ConnectionDiagnostics.centerStage(attempt, stage)
            centerCard = centerCard?.copy(detail = message, warning = true)
            return GotoCenter.Solved.Fail(message)
        }
        fun cameraReady() = session === Core.polarDslr.value && session.connected
        if (!cameraReady()) return fail(CenterStage.CAMERA_CHANGED, "主相机连接已变更")
        if (!mount.ready()) return fail(CenterStage.MOUNT_CHANGED, "赤道仪连接已变更")
        centerCard = centerCard?.copy(status = "第 $attempt 次 · ${solver.label}",
            detail = "主相机曝光 ${optics.exposureMs / 1000.0} 秒…", thumbnail = null)
        ConnectionDiagnostics.centerStage(attempt, CenterStage.CAPTURE)
        val frame = try {
            withContext(Dispatchers.IO) {
                session.sample(ctx.contentResolver, optics.exposureMs, null) { msg -> Log.i(TAG, "居中拍照：$msg") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PolarCaptureFailure) {
            return fail(CenterStage.CAPTURE_FAILED, e.message ?: "拍摄失败")
        } catch (e: Exception) {
            return fail(CenterStage.CAPTURE_FAILED, "拍摄失败：${e.message ?: e.javaClass.simpleName}")
        }
        val preview = withContext(Dispatchers.Default) { gotoThumbnail(frame) }
        centerCard = centerCard?.copy(thumbnail = preview)
        val verdict = solver.solve(frame, session.directRaw, optics.focalMm, optics.pixelUm, optics.bin,
            approxRaDeg, approxDecDeg, attempt, centerToleranceArcsec) { progress ->
            centerCard = centerCard?.copy(detail = progress)
        }
        if (!mount.ready()) return fail(CenterStage.MOUNT_CHANGED, "赤道仪已变更，已丢弃解算结果")
        if (!cameraReady()) return fail(CenterStage.CAMERA_CHANGED, "主相机已变更，已丢弃解算结果")
        val solved = verdict.solution
        if (solved == null) {
            val reason = when (verdict.outcome) {
                GotoFieldCheck.Outcome.CONFLICT -> "附近解和盲解相差 %.1f′，已停止修正".format(
                    checkNotNull(verdict.differenceArcsec) / 60.0)
                GotoFieldCheck.Outcome.UNVERIFIED -> "附近匹配不足，盲解复核失败"
                GotoFieldCheck.Outcome.WEAK -> "盲解匹配不足，未采用该指向"
                else -> verdict.note.ifBlank { "未解出星场" }
            }
            centerCard = centerCard?.copy(detail = reason, warning = true)
            return GotoCenter.Solved.Fail("$reason。请核对主镜焦距、像元及曝光")
        }
        if (!Core.client.demoMode && !motion.stillAtCapturePosition()) {
            motion.last?.let(ConnectionDiagnostics::gotoMotion)
            return fail(CenterStage.POSITION_UNCONFIRMED, "无法确认架台仍在拍摄位置，未使用本帧修正")
        }
        if (!cameraReady()) return fail(CenterStage.CAMERA_CHANGED, "主相机已变更，已丢弃解算结果")
        val count = solved.matchedStars.size
        centerCard = centerCard?.copy(detail = if (solver.usesAstap) "参考 $count 星" else "匹配 $count 星")
        Log.i(TAG, "居中解析：实际中心 RA=%.4f° Dec=%.4f°；%s".format(
            solved.center.raDeg, solved.center.decDeg, solved.note))
        return GotoCenter.Solved.Ok(solved.center.raDeg, solved.center.decDeg)
    }

    private suspend fun requestCenterStop(mount: OnStepClient.CommandSession): String {
        val sent = mount.ready() && Core.client.fire(OnStepCmd.STOP_ALL)
        gotoCmdAtMs = 0L
        slewing = false
        return if (sent) "已请求停止，请检查架台" else "未能发送停止指令，请立即检查架台"
    }

    private suspend fun finishCenter(
        hit: SkyHit, r: GotoCenter.Result, mount: OnStepClient.CommandSession, last: GotoMotion.Sample?,
    ): String = when (r) {
        is GotoCenter.Result.Centered ->
            "已居中 ${hit.name}：偏差 %.1f″（第 %d 次解析）".format(r.errorArcsec, r.iterations)
        is GotoCenter.Result.OffTarget ->
            "GOTO ${hit.name}：已尝试 %d 次仍有 %.1f″ 偏差（容差 %.0f″）".format(
                r.iterations, r.errorArcsec, centerToleranceArcsec)
        is GotoCenter.Result.GotoRejected -> r.message
        is GotoCenter.Result.SlewTimeout, is GotoCenter.Result.StopUnconfirmed -> {
            val reason = when {
                !mount.ready() -> "赤道仪已断开或重新连接"
                r is GotoCenter.Result.SlewTimeout -> "等待停稳超时"
                else -> last?.detail ?: "停稳复查无有效应答"
            }
            "GOTO ${hit.name}：无法确认停稳（$reason），${requestCenterStop(mount)}"
        }
        is GotoCenter.Result.SolveFailed ->
            "GOTO ${hit.name}：第 %d 次解析居中失败：%s".format(r.iteration, r.reason)
    }

    /**
     * 把赤道仪 :MS 返回码翻译成用户能看懂的结果：
     * 成功 / 失败+原因（目标在地平线下 / 超出高度角限制 / 未知）。
     */
    private fun interpretGotoResult(hit: SkyHit, raw: String?): String {
        val name = hit.name
        if (raw == null) return "GOTO $name：失败，原因：未知（赤道仪无应答）"
        val result = MountCmd.gotoResult(raw)
        val code = raw.trim().trimEnd('#')
        return when (result) {
            MountCmd.GotoResult.STARTED -> "GOTO $name：成功"
            MountCmd.GotoResult.BELOW_HORIZON -> {
                // 【关键修正】错误码 1 只表示「赤道仪认为目标低于地平限位」，
                // 不能直接等同于「目标真的在地平线下」。先按星图站点/时间算一次实际高度：
                // 只有实际高度 < 0 才报「目标在地平线下」；否则说明是赤道仪侧
                // 时间/地点/限位设置不一致，给出可执行的排查提示。
                val now = if (timeAuto) System.currentTimeMillis() else timeMillis
                val alt = SkyMath.altAz(hit.ra * 15.0, hit.dec,
                    SkyMath.localSiderealHours(now, lonDeg), latDeg).first
                if (alt < 0.0) {
                    "GOTO $name：失败，原因：目标在地平线下（${"%.1f".format(alt)}°）"
                } else {
                    "GOTO $name：失败，赤道仪拒绝（代码 1）；星图计算高度 ${"%.1f".format(alt)}° 在地平线上，" +
                        "请检查赤道仪时间/地点与地平限位设置"
                }
            }
            MountCmd.GotoResult.OVERHEAD, MountCmd.GotoResult.LIMIT_ERROR ->
                "GOTO $name：失败，原因：目标超出高度角限制（代码 $code）"
            MountCmd.GotoResult.GOTO_IN_PROGRESS -> "GOTO $name：失败，原因：赤道仪正在执行其它 GOTO（代码 $code）"
            MountCmd.GotoResult.STANDBY -> "GOTO $name：失败，原因：赤道仪待机中（代码 $code）"
            MountCmd.GotoResult.PARKED -> "GOTO $name：失败，原因：赤道仪已停放（代码 $code）"
            MountCmd.GotoResult.HARDWARE_FAULT -> "GOTO $name：失败，原因：赤道仪硬件故障（代码 $code）"
            MountCmd.GotoResult.ALREADY_MOVING -> "GOTO $name：失败，原因：赤道仪正在移动（代码 $code）"
            else -> "GOTO $name：失败，原因：未知（返回码 $code）"
        }
    }

    private suspend fun safeCmd(
        cmd: String, timeout: Long = 1500, session: OnStepClient.CommandSession? = null,
    ): String? = try {
        val raw = session?.cmd(cmd, timeout) ?: Core.client.cmd(cmd, timeout)
        if (session != null && !session.ready()) null else raw.trim().ifEmpty { null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { null }

    internal fun cancelPendingGoto() {
        centerMount = null
        centerCard = null
        gotoJob?.cancel()
        gotoJob = null
        toastText = ""
        pendingDangerousGoto = null
        gotoCmdAtMs = 0L
        slewing = false
        gotoBusy = false
        centering = false
    }

    /**
     * 离开星图页 / 退到后台 / 页面销毁时中止「自动解析居中」：
     * 取消闭环协程、复位按钮状态，并主动发 :Q 停住可能仍在执行的 GOTO。
     * 该功能会在无人工确认的情况下连续发 1~4 次 GOTO，页面不在前台时不能让它继续驱动赤道仪。
     * 普通单次 GOTO（centering=false）不受影响，切页后仍可在赤道仪页查看/停止。
     */
    private fun abortCenteringOnLeave(reason: String) {
        centerCard = null
        if (!centering) return
        val mount = centerMount
        centerMount = null
        gotoJob?.cancel()
        gotoJob = null
        centering = false
        gotoCmdAtMs = 0L
        slewing = false
        Log.i(TAG, "离开星图（$reason）：中止自动解析居中并请求停止 GOTO")
        showToast("已离开星图：自动解析居中已中止，并已请求停止 GOTO", 4000)
        // 生命周期已进入 STOP/DESTROY 时 lifecycleScope 可能很快取消，用独立作用域把 :Q 发出去
        CoroutineScope(Dispatchers.IO).launch {
            if (mount?.ready() == true) runCatching { Core.client.fire(OnStepCmd.STOP_ALL) }
        }
    }

    private fun showToast(msg: String, durationMs: Long = 2600) {
        toastText = msg
        lifecycleScope.launch {
            delay(durationMs)
            if (toastText == msg) toastText = ""
        }
    }

    private fun jsQuote(v: String): String {
        val sb = StringBuilder(v.length + 2).append('"')
        v.forEach { ch ->
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003c")
                '>' -> sb.append("\\u003e")
                '&' -> sb.append("\\u0026")
                else -> if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    // ---- Compose UI ----
    // 只在控件实际移动或尺寸改变时同步，归一化后与 WebView 的 CSS 像素密度无关。
    private val skyBlockers = mutableMapOf<Int, String>()

    private fun updateSkyBlocker(slot: Int, rect: String?) {
        if (skyBlockers[slot] == rect) return
        if (rect == null) skyBlockers.remove(slot) else skyBlockers[slot] = rect
        if (engineReady) evalSky("BeichenSky.reserveLabelArea($slot,${rect ?: "0,0,0,0"});")
    }

    @Composable
    private fun Modifier.reserveSkyArea(slot: Int): Modifier {
        DisposableEffect(slot) {
            onDispose { updateSkyBlocker(slot, null) }
        }
        return onGloballyPositioned { coords ->
            val bounds = coords.boundsInRoot()
            val (w, h) = coords.findRootCoordinates().size
            if (w > 0 && h > 0) {
                updateSkyBlocker(slot, "${bounds.left / w},${bounds.top / h},${bounds.right / w},${bounds.bottom / h}")
            }
        }
    }

    @Composable
    private fun StelSkyScreen() {
        val c = Beichen.colors
        val thermal by PhoneThermals.changes.collectAsState()
        LaunchedEffect(engineReady, thermal.skyFps) {
            if (engineReady) evalSky("if(window.beichenSkyFps) window.beichenSkyFps(${thermal.skyFps});")
        }
        // 导览只暂时收起面板，保留首次进入星图时的位置设置与用户已有的搜索内容。
        val touring = (activity as? MainActivity)?.tourActive == true
        val showSearch = searchOpen && !touring
        val showSettings = settingsOpen && !touring
        // GOTO 太阳危险确认窗为全局锁定：返回键不可取消，只能点「取消 / 我已知晓，风险自负」
        BackHandler(enabled = pendingDangerousGoto != null) { /* 吞掉返回键 */ }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF000000))) {
            val scale = LocalDensity.current.fontScale
            val toolbarWidth = 5 * 48 + 4 * 8
            val stacked = maxWidth < (toolbarWidth + 60 + 248 * scale).dp
            val compact = maxWidth < (100 + 240 * scale).dp
            val panelTop = if (stacked && compact) (88 + 34 * scale).dp else (92 + 17 * scale).dp
            val tightCard = maxHeight - (if (stacked) panelTop else 68.dp) < (76 + 110 * scale).dp
            val stopping = slewing || gotoBusy || centering
            val quiet = skyQuiet && engineReady && !stopping && !settingsOpen && selected == null && !touring
            val imeHeight = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
            val imeVisible = imeHeight > 0.dp
            val showToolbar = !showSearch && !(showSettings && imeVisible)
            val cardWidth = if (maxWidth < maxHeight) maxWidth - 24.dp else
                (maxWidth / 2 - 78.dp).coerceIn(148.dp, 320.dp)
            val status = if (!engineReady) "$engineMsg（点按重试）" else {
                val coords = "${SkyMath.raToHms(centerRa * 15.0)}  ${SkyMath.decPretty(centerDec)}"
                val fov = "视场 ${"%.1f".format(fovDeg)}°"
                when {
                    compact -> "$coords\n$fov"
                    stacked -> "$coords  $fov"
                    else -> "星图中心  $coords  $fov"
                }
            }
            AndroidView(
                factory = { buildSkyView() },
                update = { it.post { } },
                modifier = Modifier.fillMaxSize()
            )

            // 顶部状态条：未就绪时点按可重新加载；下方显示 JS 侧诊断（真机排查用）
            if (showToolbar && !quiet) Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 12.dp, top = if (stacked) 64.dp else 12.dp,
                        end = if (stacked) (48 + 64 * scale).dp else (toolbarWidth + 20).dp)
                    .reserveSkyArea(0)
            ) {
                Row(
                    Modifier
                        .tourTarget("sky.coordinates")
                        .background(c.surfaceElevated.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .then(if (engineReady) Modifier else Modifier.clickable { webView?.reload() })
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        status, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (engineReady) c.textPrimary else c.textSecondary,
                        fontSize = 12.sp, lineHeight = 16.sp
                    )
                }
                // 诊断文字默认不显示，避免干扰星图观感；仍持续写入 logcat 供排查。
                // 如需临时查看，可在 logcat 过滤 StelSky 标签的 diag 行。
            }

            // 右上工具列
            if (showToolbar) Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .tourTarget("sky.toolbar")
                    .reserveSkyArea(1),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = {
                        settingsOpen = false
                        searchOpen = true
                        doSearch(searchQuery)
                    },
                    modifier = Modifier.tourTarget("sky.search").background(c.surfaceElevated, RoundedCornerShape(10.dp)).size(44.dp)
                ) { Icon(Icons.Rounded.Search, "搜索", tint = c.accent) }
                if (!quiet || followMount) IconButton(
                    onClick = {
                        followMount = !followMount
                        if (followMount && followPhone) {
                            stopPhoneFollowInternal()
                            evalSky("BeichenSky.setPhoneFollow(false);")
                        }
                        evalSky("BeichenSky.setFollowMount($followMount);")
                        if (followMount && !connected) showToast("跟随赤道仪需先连接赤道仪；未连接时星图不会移动")
                    },
                    modifier = Modifier.tourTarget("sky.mount").background(
                        if (followMount) c.accentSoft else c.surfaceElevated,
                        RoundedCornerShape(10.dp)
                    ).size(44.dp)
                ) { Icon(Icons.Rounded.MyLocation, "跟随赤道仪", tint = if (followMount) c.accent else c.textSecondary) }
                if (!quiet || followPhone) IconButton(
                    onClick = { togglePhoneFollow() },
                    modifier = Modifier.tourTarget("sky.phone").background(
                        if (followPhone) c.accentSoft else c.surfaceElevated,
                        RoundedCornerShape(10.dp)
                    ).size(44.dp)
                ) { Icon(Icons.Rounded.Explore, "手机跟随（转手机星图跟着转）", tint = if (followPhone) c.accent else c.textSecondary) }
                IconButton(
                    onClick = { searchOpen = false; settingsOpen = !settingsOpen },
                    modifier = Modifier.tourTarget("sky.settings").background(c.surfaceElevated, RoundedCornerShape(10.dp)).size(44.dp)
                ) { Icon(Icons.Rounded.Settings, "显示设置", tint = if (settingsOpen) c.accent else c.textSecondary) }
                // 关闭星图：直接退出本界面，切回导星主页。
                IconButton(
                    onClick = { closeSkyChart() },
                    modifier = Modifier.tourTarget("sky.close").background(c.surfaceElevated, RoundedCornerShape(10.dp)).size(44.dp)
                ) { Icon(Icons.Rounded.Close, "关闭星图", tint = c.danger) }
            }

            // 夜视开关
            if (showToolbar && !quiet) Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 64.dp, end = 12.dp)
                    .tourTarget("sky.night")
                    .reserveSkyArea(2)
                    .background(c.surfaceElevated.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                    .clickable {
                        nightVision = !nightVision
                        evalSky("BeichenSky.setNightVision($nightVision);")
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("夜视红屏", color = c.textSecondary, fontSize = 11.sp)
                Spacer(Modifier.width(6.dp))
                Text(if (nightVision) "开" else "关", color = if (nightVision) c.accent else c.textMuted,
                    fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            @Composable
            fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 0.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        label,
                        color = c.textPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f).clickable { onChange(!checked) }
                    )
                    Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.height(30.dp))
                }
            }

            // 显示设置：IndigoObservatory同款网格/星座开关 + 跟随赤道仪
            if (showSettings) {
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .imePadding()
                        .padding(top = if (imeVisible) 4.dp else panelTop, end = 12.dp,
                            bottom = 64.dp)
                        .reserveSkyArea(3)
                        .width(210.dp)
                        .heightIn(max = 320.dp)
                        .background(c.surfaceElevated.copy(alpha = 0.96f), RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text("时间与位置同步  ›", color = c.accent, fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = ::openSiteSetup).padding(vertical = 8.dp))
                    ToggleRow("GOTO 后解析居中", gotoCenter) {
                        gotoCenter = it
                        context?.getSharedPreferences(PREFS, 0)?.edit()
                            ?.putBoolean(KEY_GOTO_CENTER, it)?.apply()
                        showToast(if (centering) "设置将在下次 GOTO 生效"
                            else if (it) "GOTO 后会用单反主相机拍照解析并修正居中" else "已关闭自动解析居中（仅普通 GOTO）")
                    }
                    if (gotoCenter) {
                        GotoOptics.Fields()
                        Spacer(Modifier.height(8.dp))
                    }
                    ToggleRow("星座连线", showConstellationLines) {
                        showConstellationLines = it; applySkyAppearance()
                    }
                    ToggleRow("大气层", showAtmosphere) {
                        showAtmosphere = it; applySkyAppearance()
                    }
                    ToggleRow("赤道坐标系", showEquatorialGrid) {
                        showEquatorialGrid = it; applySkyAppearance()
                    }
                    ToggleRow("地平坐标系", showHorizontalGrid) {
                        showHorizontalGrid = it; applySkyAppearance()
                    }
                    ToggleRow("子午圈", showMeridian) {
                        showMeridian = it; applySkyAppearance()
                    }
                    ToggleRow("地景", showLandscape) {
                        showLandscape = it; applySkyAppearance()
                    }
                    ToggleRow("深空影像 DSS", showDss) {
                        showDss = it
                        evalSky("BeichenSky.setDssVisible($showDss);")
                        if (showDss) showToast("深空影像已开启；放大到小视场（约 10° 以内）可见")
                    }
                    ToggleRow("跟随赤道仪", followMount) {
                        followMount = it
                        evalSky("BeichenSky.setFollowMount($followMount);")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("望远镜名称（显示在图标下方）", color = c.textSecondary, fontSize = 11.sp)
                    OutlinedTextField(
                        value = telescopeName,
                        onValueChange = {
                            telescopeName = it.take(24)
                            evalSky("BeichenSky.setScopeName(${jsQuote(telescopeName)});")
                            saveSitePrefs()
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = c.textPrimary)
                    )
                }
            }

            // 选中目标卡
            val card = centerCard?.takeIf { centering || it.target == selected }
            if (!touring && !searchOpen && !settingsOpen && !siteSetupOpen) (card?.target ?: selected)?.let { hit ->
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 12.dp, bottom = if (maxWidth < maxHeight) 64.dp else 12.dp,
                            top = if (stacked) panelTop else 68.dp)
                        .widthIn(max = cardWidth)
                        .reserveSkyArea(4)
                        .background(c.surfaceElevated.copy(alpha = 0.96f), RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(if (tightCard) 8.dp else 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(hit.name, color = c.textPrimary, fontSize = if (tightCard) 13.sp else 15.sp,
                            lineHeight = if (tightCard) 16.sp else 19.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        if (!centering) IconButton(onClick = { clearSkySelection() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, "关闭", tint = c.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    if (card != null) {
                        GotoCenterPreview(card.thumbnail, card.status, card.detail, card.warning, tightCard)
                    } else {
                        Text("${SkyMath.raToHms(hit.ra * 15.0)}  ${SkyMath.decPretty(hit.dec)}",
                            color = c.textSecondary, fontSize = if (tightCard) 11.sp else 12.sp, lineHeight = 15.sp)
                        // hit.ra 是小时，SkyMath.altAz() 接收度。
                        val altAz = SkyMath.altAz(hit.ra * 15.0, hit.dec,
                            SkyMath.localSiderealHours(
                                if (timeAuto) System.currentTimeMillis() else timeMillis, lonDeg), latDeg)
                        Text("高度 ${"%.0f".format(altAz.first)}°  方位 ${"%.0f".format(altAz.second)}°",
                            color = c.textSecondary, fontSize = if (tightCard) 11.sp else 12.sp, lineHeight = 15.sp)
                    }
                    Spacer(Modifier.height(if (tightCard) 4.dp else 8.dp))
                    // GOTO 进行中（:D 检测到赤道仪物理转动）：显示"GOTO 中…"并闪烁，禁止重复下发。
                    val gotoRunning = gotoBusy || slewing || centering
                    val gotoLabel = when {
                        !gotoRunning -> "GOTO 去这里"
                        centering && !slewing && !gotoBusy -> "正在居中…"
                        else -> "GOTO 中…"
                    }
                    val blink = rememberInfiniteTransition(label = "gotoBlink").animateFloat(
                        initialValue = 1f, targetValue = 0.35f,
                        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
                        label = "gotoAlpha"
                    )
                    Text(
                        gotoLabel,
                        color = if (gotoRunning) c.danger else if (Core.client.isReady()) c.accent else c.textMuted,
                        fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(c.accentSoft, RoundedCornerShape(8.dp))
                            .alpha(if (gotoRunning) blink.value else 1f)
                            .clickable(enabled = !gotoRunning) { requestGoto(hit) }
                            .padding(horizontal = 10.dp, vertical = if (tightCard) 6.dp else 8.dp)
                    )
                }
            }

            // 保持星图画布尺寸不变，让搜索栏和结果列表共用键盘以上的区域。
            if (showSearch) {
                val focusManager = LocalFocusManager.current
                val short = imeVisible && maxHeight - imeHeight < 114.dp
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.displayCutout)
                        .imePadding()
                        .padding(horizontal = 8.dp, vertical = if (short) 0.dp else 4.dp)
                        .padding(end = if (maxWidth >= 440.dp || short) (28 + 56 * scale).dp else 0.dp,
                            bottom = if (maxWidth < 440.dp && !short) 60.dp else 0.dp)
                        .reserveSkyArea(5)
                        .fillMaxWidth()
                        .background(c.surfaceElevated, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Row(
                        modifier = if (short) Modifier.height(38.dp) else Modifier,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BeichenTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it; doSearch(it) },
                            placeholder = if (compact) "搜索天体或编号" else "搜索天体中文名、英文名或星表编号",
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            modifier = Modifier.weight(1f)
                        )
                        if (imeVisible) {
                            Text(if (compact || stopping) "收起" else "收起键盘",
                                color = c.accent, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1,
                                modifier = Modifier.clickable { focusManager.clearFocus() }
                                    .padding(horizontal = 8.dp, vertical = if (short) 2.dp else 8.dp))
                        }
                        IconButton(onClick = {
                            focusManager.clearFocus()
                            searchOpen = false
                        }) { Icon(Icons.Rounded.Close, "关闭搜索", tint = c.textSecondary) }
                    }
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(searchResults) { hit ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        focusManager.clearFocus()
                                        doGotoFromSearch(hit)
                                    }
                                    .padding(vertical = if (short) 2.dp else if (imeVisible) 6.dp else 10.dp,
                                        horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(hit.name, color = c.textPrimary, fontSize = 13.sp, lineHeight = 17.sp,
                                    maxLines = if (imeVisible) 1 else 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f))
                                Text("GOTO", color = c.accent, fontSize = 11.sp, lineHeight = 15.sp)
                            }
                        }
                    }
                    if (engineReady && searchQuery.isNotBlank() && searchResults.isEmpty()) {
                        Text("未找到「$searchQuery」", color = c.textMuted, fontSize = 12.sp,
                            maxLines = 1, lineHeight = 16.sp, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(if (short) 2.dp else 8.dp))
                    }
                }
            }

            if (toastText.isNotBlank()) {
                Text(
                    toastText,
                    color = c.textPrimary,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(start = if (selected != null) cardWidth + 24.dp else 12.dp,
                            end = 12.dp, bottom = 64.dp)
                        .reserveSkyArea(7)
                        .background(c.surfaceElevated.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }

            // GOTO 太阳等危险目标二次确认：明确告知会烧毁设备 & 永久失明，风险自负。
            // 横屏屏幕高度很小，用 BoxWithConstraints 把弹窗高度限制在屏幕内，
            // 文案区可滚动，确保底部两个按钮永远可见、不会被裁切。
            pendingDangerousGoto?.let { target ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xDD000000))
                        .padding(bottom = 56.dp)
                        .clickable { },
                    contentAlignment = Alignment.Center
                ) {
                    BoxWithConstraints {
                        val maxDialogH = maxHeight * 0.9f
                        Column(
                            Modifier
                                .padding(16.dp)
                                .widthIn(max = 460.dp)
                                .fillMaxWidth()
                                .heightIn(max = maxDialogH)
                                .background(c.surfaceElevated, RoundedCornerShape(16.dp))
                        ) {
                            // 文案区：占满剩余空间并可滚动，按钮固定在底部不被裁。
                            Column(
                                Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 18.dp, vertical = 16.dp)
                            ) {
                                Text("⚠ 危险操作：GOTO 太阳", color = Color(0xFFFF8A80),
                                    fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(10.dp))
                                // 危险词加粗红色强调，其余保持正文色；已删去"唯一"二字。
                                val dangerHi = Color(0xFFFF5252)
                                Text(
                                    buildAnnotatedString {
                                        append("太阳是会直接伤害设备与视力的天体。让望远镜对准太阳，会在瞬间")
                                        withStyle(SpanStyle(color = dangerHi, fontWeight = FontWeight.Bold)) {
                                            append("烧毁")
                                        }
                                        append("相机传感器、目镜及光学器件；若通过目镜或取景器直视，将造成永久")
                                        withStyle(SpanStyle(color = dangerHi, fontWeight = FontWeight.Bold)) {
                                            append("失明")
                                        }
                                        append("。\n\n只有安装合格的巴德膜/专用减光镜，并确认设备与人员都受到保护时，" +
                                            "才可继续。请自行承担全部风险。")
                                    },
                                    color = c.textPrimary, fontSize = 12.sp, lineHeight = 17.sp
                                )
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // 已删除「取消」按钮：全局锁定窗只能点「我已知晓，风险自负」
                                Button(
                                    onClick = {
                                        val t = target
                                        pendingDangerousGoto = null
                                        executeGoto(t)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("我已知晓，风险自负", fontSize = 12.sp, maxLines = 2) }
                            }
                        }
                    }
                }
            }

            // 首次打开星图：位置 / 时间同步弹窗。
            if (siteSetupOpen && !touring) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xCC000000))
                        .padding(bottom = 56.dp)
                        .clickable { },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        Modifier
                            .padding(16.dp)
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                            .fillMaxHeight(0.94f)
                            .background(c.surfaceElevated, RoundedCornerShape(16.dp))
                            .padding(18.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text("星图时间 / 位置同步", color = c.textPrimary,
                            fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "使用设备定位和当前时间设置星图，也可手动输入观测地点与时刻。",
                            color = c.textSecondary, fontSize = 12.sp, lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { syncSiteFromDevice() },
                            enabled = !siteSyncing,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (siteSyncing) "正在定位，最多等待 15 秒…" else "一键同步设备位置与时间") }
                        if (siteMessage.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(siteMessage, color = c.warn, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("或手动输入", color = c.textMuted, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        KeypadInput("纬度，北纬为正", siteLatText, onOpen = ::cancelSiteSync) {
                            siteLatText = it
                        }
                        Spacer(Modifier.height(6.dp))
                        KeypadInput("经度，东经为正", siteLonText, onOpen = ::cancelSiteSync) {
                            siteLonText = it
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KeypadInput("日期 YYYY-MM-DD", siteDateText, Modifier.weight(1f),
                                allowSign = false, allowDecimal = false, extraSymbol = "-", onOpen = ::cancelSiteSync
                            ) { siteDateText = it }
                            KeypadInput("时刻 HH:MM", siteTimeText, Modifier.weight(1f),
                                allowSign = false, allowDecimal = false, extraSymbol = ":", onOpen = ::cancelSiteSync
                            ) { siteTimeText = it }
                        }
                        Spacer(Modifier.height(4.dp))
                        ToggleRow("时间跟随设备当前时刻", timeAuto) { cancelSiteSync(); timeAuto = it }
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { saveManualSite() }, modifier = Modifier.fillMaxWidth()) {
                            Text("保存并进入星图")
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "暂不设置，保留现有坐标",
                            color = c.textMuted, fontSize = 12.sp,
                            modifier = Modifier
                                .clickable { dismissSiteSetup() }
                                .padding(8.dp)
                        )
                    }
                }
            }
            // 位于星图所有面板上层，键盘弹出时仍可直接触及。
            com.beichen.guider.ui.components.MountStop(
                Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.displayCutout)
                    .imePadding().padding(end = 10.dp, bottom = if (imeVisible) 4.dp else 10.dp)
                    .tourStopAnchor(sky = true).tourTarget("sky.stop")
                    .reserveSkyArea(6),
                moving = stopping,
            )
        }
    }

    private fun doGotoFromSearch(hit: SkyHit) {
        searchOpen = false
        searchQuery = ""
        searchResults = emptyList()
        requestGoto(hit)
    }

    data class SkyHit(val name: String, val ra: Double, val dec: Double)

    companion object {
        private const val TAG = "StelSky"
        private const val ARG_EMBEDDED = "embedded"
        private const val BASE_URL = "https://beichen.sky/"
        private const val PREFS = "sky_site"
        private const val KEY_LAT = "lat"
        private const val KEY_LON = "lon"
        private const val KEY_SETUP_DONE = "setup_done"
        private const val DEFAULT_LAT = 39.9042f
        private const val DEFAULT_LON = 116.4074f

        private const val KEY_TIME_AUTO = "time_auto"
        private const val KEY_TIME_MILLIS = "time_millis"
        private const val KEY_SCOPE_NAME = "scope_name"
        private const val KEY_GOTO_CENTER = "goto_center"

        // 手机跟随固定跟手档：lookAt 最小间隔 16ms（每帧最多一次）、静止死区 0.05°。
        // dpr=1 已根治渲染开销，不再靠牺牲频率换流畅，延迟压到最低。
        val FOLLOW_RATE_MS = intArrayOf(16, 66, 34)
        val FOLLOW_RATE_DEG = doubleArrayOf(0.05, 0.25, 0.10)

        fun newInstance(embedded: Boolean = true): StelSkyFragment = StelSkyFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
        }
    }
}
