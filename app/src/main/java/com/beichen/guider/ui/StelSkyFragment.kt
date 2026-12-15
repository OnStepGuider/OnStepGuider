package com.beichen.guider.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import android.util.Log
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.sky.HipsTileCache
import com.beichen.guider.sky.SkyMath
import com.beichen.guider.ui.components.BeichenTabPage
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
 * 通过自写的精简适配层 beichen-app.js 调用引擎公开 API，不引入靛空台 MercStelMap 胶水。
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

    private val requestLocationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) syncSiteFromDevice()
        else {
            // 定位权限被拒也要把设备当前时间同步给星图，坐标留给用户手填。
            timeAuto = true
            timeMillis = System.currentTimeMillis()
            siteDateText = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMillis))
            siteTimeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMillis))
            applySite()
            showToast("未获得定位权限；时间已同步，请手动输入经纬度")
        }
    }

    // ---- HUD 交互 ----
    private var followMount by mutableStateOf(false)
    private var nightVision by mutableStateOf(false)
    private var settingsOpen by mutableStateOf(false)
    // 显示叠加层默认关闭；星座中文名标签默认开启（由引擎原生 WebGL 渲染）。
    private var showConstellationLines by mutableStateOf(false)
    private var showConstellationLabels by mutableStateOf(true)
    private var showAtmosphere by mutableStateOf(false)
    private var showEquatorialGrid by mutableStateOf(false)
    private var showHorizontalGrid by mutableStateOf(false)
    private var showMeridian by mutableStateOf(false)
    private var showLandscape by mutableStateOf(false)
    private var showDss by mutableStateOf(false)
    private var searchOpen by mutableStateOf(false)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<SkyHit>>(emptyList())
    // evaluateJavascript 回调可能晚于下一次输入；用序号丢弃过期结果，避免"木"的空结果覆盖"木星"。
    private var searchSeq = 0
    private var selected by mutableStateOf<SkyHit?>(null)
    private var gotoBusy = false
    private var toastText by mutableStateOf("")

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
    }

    override fun onStop() {
        hostStarted = false
        syncPolling()
        super.onStop()
    }

    override fun onTabVisibilityChanged(visible: Boolean) {
        if (tabVisible == visible) return
        tabVisible = visible
        if (visible) reloadSiteFromPrefs()
        syncPolling()
    }

    override fun handleBackPress(): Boolean {
        when {
            siteSetupOpen -> { siteSetupOpen = false; saveSitePrefs(); return true }
            searchOpen -> { searchOpen = false; return true }
            selected != null -> { selected = null; return true }
        }
        return false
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
            while (isActive) {
                if (!gotoBusy) refreshMount()
                // 自动模式下持续把设备当前时间推送给星图，保证星空随时间流动。
                if (timeAuto && engineReady) evalSky("BeichenSky.setTime(${System.currentTimeMillis()});")
                delay(1200)
            }
        }
    }

    private fun reloadSiteFromPrefs() {
        val ctx = context ?: return
        val p = ctx.getSharedPreferences(PREFS, 0)
        latDeg = p.getFloat(KEY_LAT, 39.9042f).toDouble()
        // 偏好里存东经为正；若只有旧值则用默认北京
        lonDeg = p.getFloat(KEY_LON, 116.4074f).toDouble()
        timeAuto = p.getBoolean(KEY_TIME_AUTO, true)
        timeMillis = p.getLong(KEY_TIME_MILLIS, 0L).takeIf { it > 0L } ?: System.currentTimeMillis()
        siteLatText = "%.5f".format(latDeg)
        siteLonText = "%.5f".format(lonDeg)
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
            .apply()
    }

    /** 一键同步：用设备最后已知定位 + 设备当前时间，并立即写入星图引擎。 */
    @SuppressLint("MissingPermission")
    private fun syncSiteFromDevice() {
        val ctx = context ?: return
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val loc = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        ).firstNotNullOfOrNull { provider ->
            runCatching { lm?.getLastKnownLocation(provider) }.getOrNull()
        }
        if (loc != null) {
            latDeg = loc.latitude
            lonDeg = loc.longitude
        }
        timeAuto = true
        timeMillis = System.currentTimeMillis()
        siteLatText = "%.5f".format(latDeg)
        siteLonText = "%.5f".format(lonDeg)
        siteDateText = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMillis))
        siteTimeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMillis))
        saveSitePrefs()
        applySite()
        siteSetupOpen = false
        showToast(if (loc != null) "已同步设备位置与当前时间" else "未取得定位，已同步当前时间；请手动填坐标")
    }

    /** 手动输入：纬度北纬为正、经度东经为正；日期时间为设备本地时区。 */
    private fun saveManualSite() {
        val lat = siteLatText.trim().toDoubleOrNull()
        val lon = siteLonText.trim().toDoubleOrNull()
        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            showToast("经纬度无效：纬度 -90~90，经度 -180~180（东经为正）")
            return
        }
        val date = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(siteDateText.trim()) }.getOrNull()
        val time = runCatching { SimpleDateFormat("HH:mm", Locale.US).parse(siteTimeText.trim()) }.getOrNull()
        if (date == null || time == null) {
            showToast("时间格式：日期 YYYY-MM-DD，时刻 HH:MM")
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
            Core.client.cmd(":GR", 900).trim().let { SkyMath.parseHms(it) }?.let { mountRa = it * 15.0 }
            Core.client.cmd(":GD", 900).trim().let { SkyMath.parseDms(it) }?.let { mountDec = it }
            if (followMount && mountRa.isFinite() && mountDec.isFinite()) {
                evalSky("BeichenSky.setMount($mountRa,$mountDec);")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 断链只保留上次读数，不崩
        }
    }

    private fun evalSky(script: String) {
        if (engineReady) webView?.evaluateJavascript(script, null)
    }

    private fun applySite() {
        val now = if (timeAuto) System.currentTimeMillis() else timeMillis
        evalSky("BeichenSky.setObserver($latDeg,$lonDeg,$now);")
    }

    /** 把 Compose 里的显示开关一次性同步给 JS/引擎。 */
    private fun applySkyAppearance() {
        evalSky("BeichenSky.setSkyAppearance($showEquatorialGrid,$showHorizontalGrid,$showMeridian,$showConstellationLines,$showConstellationLabels);")
        evalSky("BeichenSky.setAtmosphereVisible($showAtmosphere);")
        evalSky("BeichenSky.setLandscapeVisible($showLandscape);")
        evalSky("BeichenSky.setDssVisible($showDss);")
    }

    // ---- JS 桥：引擎 -> Kotlin ----
    private inner class AndroidSkyBridge {
        @JavascriptInterface
        fun onReady(ignored: String) {
            Log.i(TAG, "Stellarium engine onReady")
            requireActivity().runOnUiThread {
                engineReady = true
                engineMsg = ""
                // 页面在 WebView 首次布局前初始化时 canvas 可能还是 0×0，
                // ready 后强制补一次 resize，避免 WebGL viewport 为空导致黑屏。
                evalSky("window.dispatchEvent(new Event('resize'));")
                applySite()
                evalSky("BeichenSky.setFov($fovDeg);")
                evalSky("BeichenSky.setNightVision($nightVision);")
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
                    selected = SkyHit(name, ra, dec)
                }
            } catch (_: Exception) { }
        }

        @JavascriptInterface
        fun onSelectionCleared(ignored: String) {
            requireActivity().runOnUiThread { selected = null }
        }

        @JavascriptInterface
        fun onFollowMountChanged(value: String) {
            val on = value.equals("true", ignoreCase = true)
            requireActivity().runOnUiThread { followMount = on }
        }

        @JavascriptInterface
        fun onSkyClick(payload: String) {
            // 点击画布空白处由用户再次搜索，不主动改选中，避免误触
        }
    }

    /**
     * 靛空台同款渲染路径：WebView 直接显示引擎 WebGL 画面，不再用 ImageView 覆盖层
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
                path.endsWith(".ttf") -> "font/ttf"
                path.endsWith(".otf") -> "font/otf"
                path.endsWith(".dat") || path.endsWith(".txt") || path.endsWith(".eph") || path.endsWith(".utf8") -> "text/plain"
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
        webView?.let { wv ->
            wv.parent?.let { (it as? ViewGroup)?.removeView(wv) }
            wv.destroy()
        }
        webView = null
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

    private fun requestGoto(hit: SkyHit) {
        // 无论赤道仪是否连接，点搜索结果都先把目标放到屏幕中央。
        centerOnSky(hit)
        if (gotoBusy) { showToast("上一条 GOTO 仍在执行，星图已居中"); return }
        if (!Core.client.isReady()) {
            showToast("已居中 ${hit.name}；连接赤道仪后可 GOTO")
            return
        }
        lifecycleScope.launch {
            gotoBusy = true
            try {
                val raCmd = ":Sr" + SkyMath.raToHms(hit.ra)
                val decCmd = ":Sd" + SkyMath.decToDms(hit.dec)
                val r1 = safeCmd(raCmd)
                val r2 = safeCmd(decCmd)
                if (r1 == "0" || r2 == "0") {
                    showToast("固件拒绝坐标：RA=$r1 Dec=$r2")
                    return@launch
                }
                val r3 = safeCmd(":MS", 2000)
                showToast("GOTO ${hit.name}：$r3")
            } finally {
                gotoBusy = false
            }
        }
    }

    private suspend fun safeCmd(cmd: String, timeout: Long = 1500): String? = try {
        Core.client.cmd(cmd, timeout).trim().ifEmpty { null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { null }

    private fun showToast(msg: String) {
        toastText = msg
        lifecycleScope.launch {
            delay(2600)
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
    @Composable
    private fun StelSkyScreen() {
        val c = Beichen.colors
        Box(Modifier.fillMaxSize().background(Color(0xFF000000))) {
            AndroidView(
                factory = { buildSkyView() },
                update = { it.post { } },
                modifier = Modifier.fillMaxSize()
            )

            // 顶部状态条：未就绪时点按可重新加载；下方显示 JS 侧诊断（真机排查用）
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .fillMaxWidth(0.82f)
            ) {
                Row(
                    Modifier
                        .background(c.surfaceElevated.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .then(if (engineReady) Modifier else Modifier.clickable { webView?.reload() })
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (engineReady) "星图中心  ${SkyMath.raToHms(centerRa * 15.0)}  ${SkyMath.decPretty(centerDec)}  视场 ${"%.1f".format(fovDeg)}°"
                        else "$engineMsg（点按重试）",
                        color = if (engineReady) c.textPrimary else c.textSecondary,
                        fontSize = 12.sp
                    )
                }
                // 诊断文字默认不显示，避免干扰星图观感；仍持续写入 logcat 供排查。
                // 如需临时查看，可在 logcat 过滤 StelSky 标签的 diag 行。
            }

            // 右上工具列
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen) searchResults = emptyList()
                    },
                    modifier = Modifier.background(c.surfaceElevated, RoundedCornerShape(10.dp)).size(44.dp)
                ) { Icon(Icons.Rounded.Search, "搜索", tint = c.accent) }
                IconButton(
                    onClick = {
                        followMount = !followMount
                        evalSky("BeichenSky.setFollowMount($followMount);")
                    },
                    modifier = Modifier.background(
                        if (followMount) c.accentSoft else c.surfaceElevated,
                        RoundedCornerShape(10.dp)
                    ).size(44.dp)
                ) { Icon(Icons.Rounded.MyLocation, "跟随赤道仪", tint = if (followMount) c.accent else c.textSecondary) }
                IconButton(
                    onClick = { settingsOpen = !settingsOpen },
                    modifier = Modifier.background(c.surfaceElevated, RoundedCornerShape(10.dp)).size(44.dp)
                ) { Icon(Icons.Rounded.Settings, "显示设置", tint = if (settingsOpen) c.accent else c.textSecondary) }
            }

            // 夜视开关
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 64.dp, end = 12.dp)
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

            // 显示设置：靛空台同款网格/星座开关 + 跟随赤道仪
            if (settingsOpen) {
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 112.dp, end = 12.dp)
                        .width(210.dp)
                        .heightIn(max = 320.dp)
                        .background(c.surfaceElevated.copy(alpha = 0.96f), RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    ToggleRow("星座连线", showConstellationLines) {
                        showConstellationLines = it; applySkyAppearance()
                    }
                    ToggleRow("星座名称", showConstellationLabels) {
                        showConstellationLabels = it; applySkyAppearance()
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
                }
            }

            // 选中目标卡
            selected?.let { hit ->
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp)
                        .background(c.surfaceElevated.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(hit.name, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        IconButton(onClick = { selected = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, "关闭", tint = c.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Text("${SkyMath.raToHms(hit.ra * 15.0)}  ${SkyMath.decPretty(hit.dec)}",
                        color = c.textSecondary, fontSize = 12.sp)
                    val altAz = SkyMath.altAz(hit.ra, hit.dec,
                        SkyMath.localSiderealHours(System.currentTimeMillis(), lonDeg), latDeg)
                    Text("高度 ${"%.0f".format(altAz.first)}°  方位 ${"%.0f".format(altAz.second)}°",
                        color = c.textSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "GOTO 去这里",
                        color = if (Core.client.isReady()) c.accent else c.textMuted,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(c.accentSoft, RoundedCornerShape(8.dp))
                            .clickable { requestGoto(hit) }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }

            // 搜索面板
            if (searchOpen) {
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 112.dp, start = 12.dp, end = 12.dp)
                        .fillMaxWidth()
                        .background(c.surfaceElevated.copy(alpha = 0.96f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it; doSearch(it) },
                        label = { Text("搜索恒星 / 行星 / 深空天体", color = c.textSecondary) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(searchResults) { hit ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { doGotoFromSearch(hit) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(hit.name, color = c.textPrimary, fontSize = 13.sp,
                                    modifier = Modifier.weight(1f))
                                Text("GOTO", color = c.accent, fontSize = 11.sp)
                            }
                        }
                    }
                    if (engineReady && searchQuery.isNotBlank() && searchResults.isEmpty()) {
                        Text("未找到「$searchQuery」", color = c.textMuted, fontSize = 12.sp,
                            modifier = Modifier.padding(8.dp))
                    }
                }
            }

            if (toastText.isNotBlank()) {
                Text(
                    toastText,
                    color = c.textPrimary,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 24.dp)
                        .background(c.surfaceElevated.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }

            // 首次打开星图：位置 / 时间同步弹窗。
            if (siteSetupOpen) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xCC000000))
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
                            "星图需要观测地点与时刻才能正确显示星空。可一键同步设备定位与当前时间，也可手动输入（东经为正）。",
                            color = c.textSecondary, fontSize = 12.sp
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(
                                        requireContext(), Manifest.permission.ACCESS_FINE_LOCATION
                                    ) == PackageManager.PERMISSION_GRANTED
                                ) syncSiteFromDevice()
                                else requestLocationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("一键同步设备位置与时间") }
                        Spacer(Modifier.height(12.dp))
                        Text("或手动输入", color = c.textMuted, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = siteLatText, onValueChange = { siteLatText = it },
                            label = { Text("纬度，北纬为正") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = siteLonText, onValueChange = { siteLonText = it },
                            label = { Text("经度，东经为正") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = siteDateText, onValueChange = { siteDateText = it },
                                label = { Text("日期 YYYY-MM-DD") }, singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = siteTimeText, onValueChange = { siteTimeText = it },
                                label = { Text("时刻 HH:MM") }, singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        ToggleRow("时间跟随设备当前时刻", timeAuto) { timeAuto = it }
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { saveManualSite() }, modifier = Modifier.fillMaxWidth()) {
                            Text("保存并进入星图")
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "暂不设置，使用默认坐标",
                            color = c.textMuted, fontSize = 12.sp,
                            modifier = Modifier
                                .clickable { siteSetupOpen = false; saveSitePrefs() }
                                .padding(8.dp)
                        )
                    }
                }
            }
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
        private const val KEY_TIME_AUTO = "time_auto"
        private const val KEY_TIME_MILLIS = "time_millis"

        fun newInstance(embedded: Boolean = true): StelSkyFragment = StelSkyFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
        }
    }
}
