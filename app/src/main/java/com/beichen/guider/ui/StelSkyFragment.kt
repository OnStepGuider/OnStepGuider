package com.beichen.guider.ui

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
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
import java.io.ByteArrayInputStream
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

    // ---- 引擎状态 ----
    private var engineReady by mutableStateOf(false)
    private var engineMsg by mutableStateOf("正在加载星图引擎…")
    private var diagText by mutableStateOf("")
    private var centerRa by mutableStateOf(0.0)
    private var centerDec by mutableStateOf(0.0)
    private var fovDeg by mutableStateOf(45.0)

    // ---- 赤道仪 / 站点 ----
    private var connected by mutableStateOf(false)
    private var latDeg = 33.65
    private var lonDeg = -118.30 // OnStep :Gg 东经为负；这里存东经为正
    private var mountRa = Double.NaN
    private var mountDec = Double.NaN

    // ---- HUD 交互 ----
    private var followMount by mutableStateOf(false)
    private var nightVision by mutableStateOf(false)
    private var searchOpen by mutableStateOf(false)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<SkyHit>>(emptyList())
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
                delay(1200)
            }
        }
    }

    private fun reloadSiteFromPrefs() {
        val ctx = context ?: return
        val p = ctx.getSharedPreferences(PREFS, 0)
        latDeg = p.getFloat(KEY_LAT, 33.65f).toDouble()
        // 偏好里存东经为正；若只有旧值则用默认
        lonDeg = p.getFloat(KEY_LON, -118.30f).toDouble()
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
        webView?.evaluateJavascript(script, null)
    }

    private fun applySite() {
        val now = System.currentTimeMillis()
        evalSky("BeichenSky.setObserver($latDeg,$lonDeg,$now);")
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
                evalSky("BeichenSky.requestView();")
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
                else -> "application/octet-stream"
            }
            // 二进制资源不能带 charset，否则 WebAssembly.instantiateStreaming 可能拒绝
            // application/wasm; charset=utf-8 这类 Content-Type。
            val binary = mime == "application/wasm" || mime == "application/octet-stream" ||
                mime.startsWith("image/")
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
        if (!engineReady || query.isBlank()) {
            searchResults = emptyList()
            return
        }
        webView?.evaluateJavascript("BeichenSky.search(${jsQuote(query)});") { raw ->
            val list = parseSearchResult(raw)
            requireActivity().runOnUiThread { searchResults = list }
        }
    }

    private fun parseSearchResult(raw: String?): List<SkyHit> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        val s = raw.trim().trim('"')
        return try {
            val arr = JSONArray(s)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name", "")
                val ra = o.optDouble("raHours", Double.NaN)
                val dec = o.optDouble("decDegrees", Double.NaN)
                if (name.isBlank() || !ra.isFinite() || !dec.isFinite()) null
                else SkyHit(name, ra, dec)
            }
        } catch (e: Exception) { emptyList() }
    }

    private fun requestGoto(hit: SkyHit) {
        if (gotoBusy) { showToast("上一条 GOTO 仍在执行"); return }
        if (!Core.client.isReady()) { showToast("请先连接赤道仪"); return }
        selected = hit
        evalSky("BeichenSky.selectByName(${jsQuote(hit.name)},0.8);")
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

        fun newInstance(embedded: Boolean = true): StelSkyFragment = StelSkyFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
        }
    }
}
