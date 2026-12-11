package com.beichen.guider.sky

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * 统一星图渲染引擎。
 *
 * 与旧的 SkyView(Canvas) + SkyGpuView(TextureView) 双绘制栈不同：
 * 背景、DSS 影像、网格、深空椭圆、星点、太阳系天体、标签、选中圈全部在同一个 EGL 上下文、
 * 同一个渲染线程里按固定顺序画完，主线程只负责把视角参数写进来。
 *
 * 对外保留旧 SkyView 的字段名（centerAlt/centerAz/fovDeg/useDss/...），SkyChartActivity 只需换类型。
 */
class SkyEngineView(ctx: Context) : TextureView(ctx), TextureView.SurfaceTextureListener {

    // ---- 主线程写、渲染线程读的相机参数 ----
    @Volatile var centerAlt = 40.0
    @Volatile var centerAz = 180.0
    @Volatile var fovDeg = 90.0
    @Volatile var lstHours = 0.0
    @Volatile var latDeg = 33.65
    @Volatile var showMilkyWay = true
    /** DSS 细节层默认开：梅西耶局部影像靠它显示 */
    @Volatile var useDss = true
    @Volatile var showConstEdges = false
    /** 赤道坐标网格：默认关闭，避免拖动时看到弧形线 */
    @Volatile var showGrid = false
    /** 手机指向的方位角/高度角（跟随模式下更新，用于画东南西北） */
    @Volatile var phoneAz = Double.NaN
    @Volatile var phoneAlt = Double.NaN
    /** 拖动/捏合中：跳过标签、边界、DSO 椭圆，保证跟手 */
    @Volatile var fastMode = false

    @Volatile private var ready = false
    @Volatile private var selected: SkyObj? = null
    @Volatile private var hits: Array<Hit> = emptyArray()

    var onSelect: ((SkyObj?) -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    /** 跟随手机时禁用手动平移（缩放仍可用） */
    var isFollowMode: () -> Boolean = { false }

    data class Hit(val obj: SkyObj, val x: Float, val y: Float)

    private val density = resources.displayMetrics.density
    private val pending = AtomicBoolean(false)
    @Volatile private var rerender = false
    @Volatile private var lastSig = ""

    private val thread = HandlerThread("sky-engine").apply { start() }
    private val handler = Handler(thread.looper)

    private var dpy: EGLDisplay? = null
    private var ctxEgl: EGLContext? = null
    private var surfEgl: EGLSurface? = null
    private var vw = 1
    private var vh = 1

    // ---- GL 程序 ----
    private var progBg = 0
    private var progPoint = 0
    private var progTex = 0
    private var progLine = 0

    private val bgUni = HashMap<String, Int>()
    private var bgPos = 0
    private var bgQuad: FloatBuffer? = null
    private var bgVertexCount = 0

    private var pointPosSize = 0
    private var pointColor = 0
    private var pointRes = 0

    private var texPos = 0
    private var texUv = 0
    private var texRes = 0
    private var texSampler = 0
    private var texColor = 0

    private var linePos = 0
    private var lineRes = 0
    private var lineColor = 0

    // ---- 纹理 ----
    private var texMw = 0
    private var texNeb = 0
    private var texDss = 0
    private var texMwDss = 0
    private var texLabel = 0
    private val dsoTextures = ArrayList<Int>()

    /** text -> [u0, v0, u1, v1, widthPx, heightPx] */
    private val labelRects = HashMap<String, FloatArray>()
    private val atlasSize = 2048

    // ---- 每帧缓冲 ----
    private val pointData = FloatArray(12000 * 7)
    private var pointCount = 0
    private val pointBuf: FloatBuffer = ByteBuffer.allocateDirect(pointData.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val lineData = FloatArray(40000 * 2)
    private var lineCount = 0
    private val lineBuf: FloatBuffer = ByteBuffer.allocateDirect(lineData.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val quadData = FloatArray(4000 * 4)
    private var quadCount = 0
    private val quadBuf: FloatBuffer = ByteBuffer.allocateDirect(quadData.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    // ---- 深空天体的角径/方位角（Stellarium 式的椭圆范围） ----
    private val dsoSizeArcmin = HashMap<String, Double>()
    private val dsoAngleDeg = HashMap<String, Double>()

    // ---- 触控 ----
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastTapUp = 0L
    private var dragging = false
    private var touching = false
    private val scaleDet: ScaleGestureDetector

    init {
        surfaceTextureListener = this
        isOpaque = true
        scaleDet = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                dragging = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomAt(detector.focusX, detector.focusY, detector.scaleFactor)
                return true
            }
        })
        loadDsoExtras(ctx)
    }

    // ================================================================ 对外 API

    fun setFov(deg: Double) {
        val maxFov = SkyMath.maxFovDeg(width.coerceAtLeast(1), height.coerceAtLeast(1))
        fovDeg = deg.coerceIn(6.0, maxFov)
        requestRender()
    }

    fun setSelection(obj: SkyObj?) {
        selected = obj
        requestRender()
    }

    fun pick(x: Float, y: Float): SkyObj? {
        // 命中半径按屏幕密度缩放，小屏/高分屏都能点中；宁可略大也不要点不中。
        val r = dp(30).toFloat()
        val r2 = r * r
        var best: Hit? = null
        var bestD = r2
        for (h in hits) {
            val d = (h.x - x) * (h.x - x) + (h.y - y) * (h.y - y)
            if (d < bestD) {
                bestD = d
                best = h
            }
        }
        return best?.obj
    }

    /** 供旧代码里 skyView.invalidate() 平滑替换 */
    fun requestRender() {
        if (!ready) return
        val sig = listOf(
            vw, vh, (centerAlt * 100).toInt(), (centerAz * 100).toInt(),
            (fovDeg * 100).toInt(), (lstHours * 1000).toInt(), latDeg,
            showMilkyWay, useDss, showConstEdges, showGrid, fastMode, selected?.name
        ).joinToString("/")
        if (sig == lastSig && !rerender) return
        lastSig = sig
        rerender = true
        if (pending.compareAndSet(false, true)) {
            handler.post {
                rerender = false
                drawOnce()
                pending.set(false)
                if (rerender) requestRender()
            }
        }
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    // ================================================================ TextureView 生命周期

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        vw = width.coerceAtLeast(1)
        vh = height.coerceAtLeast(1)
        surface.setDefaultBufferSize(vw, vh)
        handler.post {
            try {
                initGl(surface)
                drawOnce()
                ready = true
            } catch (t: Throwable) {
                Log.w("SkyEngine", "GL 初始化失败: $t")
                releaseGl()
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val oldW = vw
        val oldH = vh
        vw = width.coerceAtLeast(1)
        vh = height.coerceAtLeast(1)
        // 横竖屏切换时保持等效角尺度不变，避免旋转瞬间星图突然放大或缩小
        if (oldW > 1 && oldH > 1 && (oldW > oldH) != (vw > vh)) {
            val tanQ = tan(Math.toRadians(fovDeg) / 4.0) * (vh.toDouble() / oldH.toDouble())
            val newFov = Math.toDegrees(4.0 * kotlin.math.atan(tanQ))
            val maxFov = SkyMath.maxFovDeg(vw, vh)
            fovDeg = newFov.coerceIn(6.0, maxFov)
        }
        surface.setDefaultBufferSize(vw, vh)
        lastSig = ""
        requestRender()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        ready = false
        handler.post { releaseGl() }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.post { thread.quitSafely() }
    }

    // ================================================================ GL 初始化

    private fun initGl(st: SurfaceTexture) {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(d != EGL14.EGL_NO_DISPLAY) { "no display" }
        val ver = IntArray(2)
        check(EGL14.eglInitialize(d, ver, 0, ver, 1)) { "eglInitialize" }
        val attr = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0, EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(d, attr, 0, cfgs, 0, 1, n, 0) && n[0] > 0) { "no config" }
        val cfg = cfgs[0]!!
        val c = EGL14.eglCreateContext(
            d, cfg, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(c != null && c != EGL14.EGL_NO_CONTEXT) { "no context" }
        val s = EGL14.eglCreateWindowSurface(d, cfg, st, intArrayOf(EGL14.EGL_NONE), 0)
        check(s != null && s != EGL14.EGL_NO_SURFACE) { "no surface" }
        check(EGL14.eglMakeCurrent(d, s, s, c)) { "makeCurrent" }
        dpy = d; ctxEgl = c; surfEgl = s

        progBg = buildProgram(BG_VERT, BG_FRAG)
        bgPos = GLES20.glGetAttribLocation(progBg, "aPos")
        for (name in arrayOf(
            "uRes", "uScale", "uZ", "uU", "uR", "uCL", "uSL", "uCT", "uST",
            "uGX", "uGY", "uGZ", "uRefL", "uMW", "uNeb", "uDSS", "uMWDSS",
            "uShow", "uUseDSS", "uFast"
        )) bgUni[name] = GLES20.glGetUniformLocation(progBg, name)

        progPoint = buildProgram(POINT_VERT, POINT_FRAG)
        pointPosSize = GLES20.glGetAttribLocation(progPoint, "aPosSize")
        pointColor = GLES20.glGetAttribLocation(progPoint, "aColor")
        pointRes = GLES20.glGetUniformLocation(progPoint, "uRes")

        progTex = buildProgram(TEX_VERT, TEX_FRAG)
        texPos = GLES20.glGetAttribLocation(progTex, "aPos")
        texUv = GLES20.glGetAttribLocation(progTex, "aUv")
        texRes = GLES20.glGetUniformLocation(progTex, "uRes")
        texSampler = GLES20.glGetUniformLocation(progTex, "uTex")
        texColor = GLES20.glGetUniformLocation(progTex, "uColor")

        progLine = buildProgram(LINE_VERT, LINE_FRAG)
        linePos = GLES20.glGetAttribLocation(progLine, "aPos")
        lineRes = GLES20.glGetUniformLocation(progLine, "uRes")
        lineColor = GLES20.glGetUniformLocation(progLine, "uColor")

        buildBackgroundMesh()
        texMw = loadAssetTex(context, "sky/milkyway.jpg")
        val nebPx = SkyNebula.pixels()
        texNeb = loadBitmapTex(Bitmap.createBitmap(nebPx, SkyNebula.W, SkyNebula.H, Bitmap.Config.ARGB_8888))
        texDss = loadAssetTex(context, "sky/dss_allsky.jpg")
        texMwDss = loadAssetTex(context, "sky/milkyway_dss.jpg")
        buildLabelAtlas(context)
        texLabel = loadBitmapTex(labelBitmap!!)

        SkyDsoImages.load(context)
        for (img in SkyDsoImages.all()) dsoTextures.add(loadBitmapTex(img.bitmap))

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private var labelBitmap: Bitmap? = null

    private fun buildBackgroundMesh() {
        val gx = 48
        val gy = 27
        bgVertexCount = gx * gy * 6
        val verts = FloatArray(bgVertexCount * 2)
        var k = 0
        for (j in 0 until gy) {
            val y0 = -1f + 2f * j / gy
            val y1 = -1f + 2f * (j + 1) / gy
            for (i in 0 until gx) {
                val x0 = -1f + 2f * i / gx
                val x1 = -1f + 2f * (i + 1) / gx
                verts[k++] = x0; verts[k++] = y0
                verts[k++] = x1; verts[k++] = y0
                verts[k++] = x0; verts[k++] = y1
                verts[k++] = x0; verts[k++] = y1
                verts[k++] = x1; verts[k++] = y0
                verts[k++] = x1; verts[k++] = y1
            }
        }
        val f = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        f.put(verts).position(0)
        bgQuad = f
    }

    private fun buildLabelAtlas(ctx: Context) {
        val texts = LinkedHashSet<String>()
        // 方位文字与太阳系文字必须排在最前：图集行数有限，排最后会被 atlas 高度截断而不显示
        listOf("北", "东", "南", "西", "N", "E", "S", "W").forEach { texts.add(it) }
        listOf("太阳", "月亮", "水星", "金星", "火星", "木星", "土星", "天王星", "海王星").forEach { texts.add(it) }
        SkyCatalog.stars.forEach { texts.add(it.name) }
        SkyCatalog.messier.forEach {
            texts.add(it.name)
            if (it.sub.isNotEmpty()) texts.add(it.sub)
        }
        SkyCatalog.ngc.asSequence().filter { it.mag <= 10.5 }.take(220).forEach { texts.add(it.name) }
        SkyConstellation.centers.forEach { texts.add(it.zh) }

        val bmp = Bitmap.createBitmap(atlasSize, atlasSize, Bitmap.Config.ARGB_8888)
        val c = AndroidCanvas(bmp)
        c.drawColor(Color.TRANSPARENT)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13.5f * density
            typeface = Typeface.DEFAULT
        }
        val padY = (4f * density).toInt().coerceAtLeast(6)
        val lineH = (p.fontSpacing + padY * 2).toInt().coerceAtLeast(28)
        val rowStride = lineH + padY
        var x = 8
        var y = lineH + padY
        for (t in texts) {
            if (t.isBlank()) continue
            val w = (p.measureText(t) + 16).toInt()
            if (x + w > atlasSize - 8) {
                x = 8
                y += rowStride
            }
            if (y + padY > atlasSize) break
            val baseline = (y - padY - p.descent()).toFloat()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.2f * density
            p.strokeJoin = Paint.Join.ROUND
            p.color = 0xCC000000.toInt()
            c.drawText(t, (x + 6).toFloat(), baseline, p)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            c.drawText(t, (x + 6).toFloat(), baseline, p)
            labelRects[t] = floatArrayOf(
                (x + 0.5f) / atlasSize, (y - lineH + 0.5f) / atlasSize,
                (x + w - 0.5f) / atlasSize, (y - 0.5f) / atlasSize,
                w.toFloat(), lineH.toFloat()
            )
            x += w + 10
        }
        labelBitmap = bmp
    }

    private fun loadDsoExtras(ctx: Context) {
        dsoAngleDeg["M31"] = 35.0
        dsoAngleDeg["M42"] = 0.0
        dsoAngleDeg["M45"] = 0.0
        dsoAngleDeg["M51"] = 15.0
        dsoAngleDeg["M81"] = 22.0
        dsoAngleDeg["M82"] = 80.0
        dsoAngleDeg["M104"] = 85.0
        try {
            ctx.assets.open("sky/messier.csv").bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val f = line.split(',')
                    if (f.size < 10) return@forEach
                    val m = f[0].toIntOrNull() ?: return@forEach
                    val size = f[9].trim().toDoubleOrNull() ?: return@forEach
                    dsoSizeArcmin["M$m"] = size
                }
            }
        } catch (t: Throwable) {
            Log.w("SkyEngine", "messier 角径读取失败: $t")
        }
        try {
            ctx.assets.open("sky/ngc.csv").bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val f = line.split(',')
                    if (f.size < 10) return@forEach
                    val n = f[1].toIntOrNull() ?: return@forEach
                    val size = Regex("[0-9.]+").find(f[9])?.value?.toDoubleOrNull() ?: return@forEach
                    dsoSizeArcmin["NGC$n"] = size
                }
            }
        } catch (t: Throwable) {
            Log.w("SkyEngine", "NGC 角径读取失败: $t")
        }
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException(GLES20.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException(GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun newTex(): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun loadAssetTex(ctx: Context, asset: String): Int {
        val bmp = BitmapFactory.decodeStream(ctx.assets.open(asset))
            ?: throw IllegalStateException("asset $asset 读不出来")
        return loadBitmapTex(bmp).also { bmp.recycle() }
    }

    private fun loadBitmapTex(bmp: Bitmap): Int {
        val t = newTex()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        return t
    }

    private fun releaseGl() {
        try {
            val all = intArrayOf(texMw, texNeb, texDss, texMwDss, texLabel) + dsoTextures.toIntArray()
            GLES20.glDeleteTextures(all.size, all, 0)
            GLES20.glDeleteProgram(progBg)
            GLES20.glDeleteProgram(progPoint)
            GLES20.glDeleteProgram(progTex)
            GLES20.glDeleteProgram(progLine)
        } catch (t: Throwable) {
        }
        val d = dpy; val s = surfEgl; val c = ctxEgl
        if (d != null) {
            try {
                EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (s != null) EGL14.eglDestroySurface(d, s)
                if (c != null) EGL14.eglDestroyContext(d, c)
                EGL14.eglTerminate(d)
            } catch (t: Throwable) {
            }
        }
        dpy = null; surfEgl = null; ctxEgl = null
    }

    // ================================================================ 每帧绘制

    private fun drawOnce() {
        val d = dpy ?: return
        val s = surfEgl ?: return
        if (!EGL14.eglMakeCurrent(d, s, s, ctxEgl)) {
            Log.w("SkyEngine", "eglMakeCurrent failed")
            return
        }
        GLES20.glViewport(0, 0, vw, vh)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0.016f, 0.027f, 0.047f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        drawBackground()

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val out = ArrayList<Hit>(512)
        try {
            if (!fastMode && useDss) drawDsoImages()
            if (!fastMode && showGrid) drawGrid()
            if (!fastMode && showConstEdges) drawConstellationBoundaries()
            if (!fastMode) drawDsoEllipses()
            drawStars(out)
            drawSolar(out)
            if (!fastMode) drawDeepSkyMarks(out)
            if (!fastMode) drawLabels()
            drawSelection()
            drawHorizon()
            drawCompass()
            drawCenterCross()
        } catch (t: Throwable) {
            Log.e("SkyEngine", "draw layer failed: ${t.javaClass.simpleName}: ${t.message}", t)
        }
        hits = out.toTypedArray()

        EGL14.eglSwapBuffers(d, s)
    }

    private fun drawBackground() {
        val scale = SkyMath.planeScale(vw, vh, fovDeg)
        val aRad = Math.toRadians(centerAlt)
        val zRad = Math.toRadians(centerAz)
        val zx = cos(aRad) * sin(zRad)
        val zy = cos(aRad) * cos(zRad)
        val zz = sin(aRad)
        val ux = -sin(aRad) * sin(zRad)
        val uy = -sin(aRad) * cos(zRad)
        val uz = cos(aRad)
        val rx = cos(zRad)
        val ry = -sin(zRad)
        val cL = cos(Math.toRadians(latDeg))
        val sL = sin(Math.toRadians(latDeg))
        val lstR = Math.toRadians(lstHours * 15.0)
        val cT = cos(lstR)
        val sT = sin(lstR)
        val gcx = cos(Math.toRadians(SkyMath.GAL_CENTER_DEC)) * cos(Math.toRadians(SkyMath.GAL_CENTER_RA))
        val gcy = cos(Math.toRadians(SkyMath.GAL_CENTER_DEC)) * sin(Math.toRadians(SkyMath.GAL_CENTER_RA))
        val gcz = sin(Math.toRadians(SkyMath.GAL_CENTER_DEC))
        val gpz0 = cos(Math.toRadians(SkyMath.GAL_POLE_DEC)) * cos(Math.toRadians(SkyMath.GAL_POLE_RA))
        val gpz1 = cos(Math.toRadians(SkyMath.GAL_POLE_DEC)) * sin(Math.toRadians(SkyMath.GAL_POLE_RA))
        val gpz2 = sin(Math.toRadians(SkyMath.GAL_POLE_DEC))
        val gy0 = gpz1 * gcz - gpz2 * gcy
        val gy1 = gpz2 * gcx - gpz0 * gcz
        val gy2 = gpz0 * gcy - gpz1 * gcx
        val caa = zz * cL - zy * sL
        val cex = caa * cT - zx * sT
        val cey = caa * sT + zx * cT
        val cez = zz * sL + zy * cL
        val refL = atan2(cex * gy0 + cey * gy1 + cez * gy2, cex * gcx + cey * gcy + cez * gcz)

        GLES20.glUseProgram(progBg)
        GLES20.glUniform2f(bgUni["uRes"]!!, vw.toFloat(), vh.toFloat())
        GLES20.glUniform1f(bgUni["uScale"]!!, scale.toFloat())
        GLES20.glUniform3f(bgUni["uZ"]!!, zx.toFloat(), zy.toFloat(), zz.toFloat())
        GLES20.glUniform3f(bgUni["uU"]!!, ux.toFloat(), uy.toFloat(), uz.toFloat())
        GLES20.glUniform3f(bgUni["uR"]!!, rx.toFloat(), ry.toFloat(), 0f)
        GLES20.glUniform1f(bgUni["uCL"]!!, cL.toFloat())
        GLES20.glUniform1f(bgUni["uSL"]!!, sL.toFloat())
        GLES20.glUniform1f(bgUni["uCT"]!!, cT.toFloat())
        GLES20.glUniform1f(bgUni["uST"]!!, sT.toFloat())
        GLES20.glUniform3f(bgUni["uGX"]!!, gcx.toFloat(), gcy.toFloat(), gcz.toFloat())
        GLES20.glUniform3f(bgUni["uGY"]!!, gy0.toFloat(), gy1.toFloat(), gy2.toFloat())
        GLES20.glUniform3f(bgUni["uGZ"]!!, gpz0.toFloat(), gpz1.toFloat(), gpz2.toFloat())
        GLES20.glUniform1f(bgUni["uRefL"]!!, refL.toFloat())
        GLES20.glUniform1f(bgUni["uShow"]!!, if (showMilkyWay) 1f else 0f)
        GLES20.glUniform1f(bgUni["uUseDSS"]!!, if (useDss && texDss != 0) 1f else 0f)
        GLES20.glUniform1f(bgUni["uFast"]!!, if (fastMode) 1f else 0f)

        bindTex(0, texMw, bgUni["uMW"]!!)
        bindTex(1, texNeb, bgUni["uNeb"]!!)
        bindTex(2, texDss, bgUni["uDSS"]!!)
        bindTex(3, texMwDss, bgUni["uMWDSS"]!!)

        val buf = bgQuad ?: return
        buf.position(0)
        GLES20.glEnableVertexAttribArray(bgPos)
        GLES20.glVertexAttribPointer(bgPos, 2, GLES20.GL_FLOAT, false, 0, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, bgVertexCount)
        GLES20.glDisableVertexAttribArray(bgPos)
    }

    private fun bindTex(unit: Int, tex: Int, loc: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(loc, unit)
    }

    // ---------------------------------------------------------------- 点精灵

    private fun addPoint(x: Float, y: Float, size: Float, color: Int) {
        if (pointCount + 2 > pointData.size / 7) return
        var i = pointCount * 7
        pointData[i++] = x; pointData[i++] = y; pointData[i++] = size
        pointData[i++] = Color.red(color) / 255f
        pointData[i++] = Color.green(color) / 255f
        pointData[i++] = Color.blue(color) / 255f
        pointData[i++] = Color.alpha(color) / 255f
        pointCount++
    }

    private fun flushPoints() {
        if (pointCount == 0) return
        GLES20.glUseProgram(progPoint)
        GLES20.glUniform2f(pointRes, vw.toFloat(), vh.toFloat())
        pointBuf.clear()
        pointBuf.put(pointData, 0, pointCount * 7)
        pointBuf.flip()
        GLES20.glEnableVertexAttribArray(pointPosSize)
        GLES20.glEnableVertexAttribArray(pointColor)
        // 客户端数组必须用 Buffer 重载；Int 偏移在无 VBO 时会被当成指针地址（模拟器上会 SIGSEGV）。
        pointBuf.position(0)
        GLES20.glVertexAttribPointer(pointPosSize, 3, GLES20.GL_FLOAT, false, 28, pointBuf)
        pointBuf.position(3)
        GLES20.glVertexAttribPointer(pointColor, 4, GLES20.GL_FLOAT, false, 28, pointBuf)
        pointBuf.position(0)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, pointCount)
        GLES20.glDisableVertexAttribArray(pointPosSize)
        GLES20.glDisableVertexAttribArray(pointColor)
        pointCount = 0
    }

    // ---------------------------------------------------------------- 线

    private fun addLine(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (lineCount + 2 > lineData.size / 2) return
        var i = lineCount * 2
        lineData[i++] = x1; lineData[i++] = y1
        lineData[i++] = x2; lineData[i++] = y2
        lineCount += 2
    }

    private fun flushLines(color: Int) {
        if (lineCount == 0) return
        GLES20.glUseProgram(progLine)
        GLES20.glUniform2f(lineRes, vw.toFloat(), vh.toFloat())
        GLES20.glUniform4f(
            lineColor,
            Color.red(color) / 255f, Color.green(color) / 255f,
            Color.blue(color) / 255f, Color.alpha(color) / 255f
        )
        lineBuf.clear()
        lineBuf.put(lineData, 0, lineCount * 2)
        lineBuf.flip()
        GLES20.glEnableVertexAttribArray(linePos)
        GLES20.glVertexAttribPointer(linePos, 2, GLES20.GL_FLOAT, false, 0, lineBuf)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, lineCount / 2)
        GLES20.glDisableVertexAttribArray(linePos)
        lineCount = 0
    }

    /**
     * 折线：跨越投影背面/地平线时 [screen] 会返回 null，剩下的点被收进同一个列表。
     * 如果直接首尾相连，就会在画面上拉出一条并不存在的「大弧/长直线」——
     * 拖动时看到的放射状弧线就是这么来的。这里按屏幕距离断开，超过阈值就另起一段。
     */
    private fun addPolyline(pts: List<Pair<Float, Float>>) {
        val maxJump = (max(vw, vh) * 0.22f).coerceAtLeast(dp(60).toFloat())
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            if (hypot(b.first - a.first, b.second - a.second) > maxJump) continue
            addLine(a.first, a.second, b.first, b.second)
        }
    }

    private fun addCircle(cx: Float, cy: Float, r: Float, steps: Int = 48) {
        var px = cx + r
        var py = cy
        for (i in 1..steps) {
            val a = 2.0 * Math.PI * i / steps
            val x = cx + r * cos(a).toFloat()
            val y = cy + r * sin(a).toFloat()
            addLine(px, py, x, y)
            px = x; py = y
        }
    }

    private fun addEllipse(cx: Float, cy: Float, rx: Float, ry: Float, angleDeg: Double, steps: Int = 56) {
        val a0 = Math.toRadians(angleDeg)
        val ca = cos(a0)
        val sa = sin(a0)
        fun pt(t: Double): Pair<Float, Float> {
            val u = rx * cos(t)
            val v = ry * sin(t)
            return Pair(cx + (u * ca - v * sa).toFloat(), cy + (u * sa + v * ca).toFloat())
        }
        var prev = pt(0.0)
        for (i in 1..steps) {
            val p = pt(2.0 * Math.PI * i / steps)
            addLine(prev.first, prev.second, p.first, p.second)
            prev = p
        }
    }

    // ---------------------------------------------------------------- 纹理四边形

    private fun addQuad(x: Float, y: Float, w: Float, h: Float, uv: FloatArray, alpha: Float = 1f) {
        if (quadCount + 6 > quadData.size / 4) return
        val u0 = uv[0]; val v0 = uv[1]; val u1 = uv[2]; val v1 = uv[3]
        val verts = floatArrayOf(
            x, y, u0, v0,
            x + w, y, u1, v0,
            x, y + h, u0, v1,
            x, y + h, u0, v1,
            x + w, y, u1, v0,
            x + w, y + h, u1, v1
        )
        System.arraycopy(verts, 0, quadData, quadCount * 4, verts.size)
        quadCount += 6
    }

    private fun flushQuads(tex: Int, alpha: Float = 1f, tint: Int? = null) {
        if (quadCount == 0) return
        GLES20.glUseProgram(progTex)
        GLES20.glUniform2f(texRes, vw.toFloat(), vh.toFloat())
        GLES20.glUniform1i(texSampler, 0)
        if (tint == null) {
            GLES20.glUniform4f(texColor, 1f, 1f, 1f, alpha)
        } else {
            GLES20.glUniform4f(
                texColor,
                Color.red(tint) / 255f, Color.green(tint) / 255f,
                Color.blue(tint) / 255f, Color.alpha(tint) / 255f * alpha
            )
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        quadBuf.clear()
        quadBuf.put(quadData, 0, quadCount * 4)
        quadBuf.flip()
        GLES20.glEnableVertexAttribArray(texPos)
        GLES20.glEnableVertexAttribArray(texUv)
        quadBuf.position(0)
        GLES20.glVertexAttribPointer(texPos, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(2)
        GLES20.glVertexAttribPointer(texUv, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, quadCount)
        GLES20.glDisableVertexAttribArray(texPos)
        GLES20.glDisableVertexAttribArray(texUv)
        quadCount = 0
    }

    // ---------------------------------------------------------------- 投影

    private fun screen(ra: Double, dec: Double, allowBelow: Boolean = false): Pair<Float, Float>? {
        val (alt, az) = SkyMath.altAz(ra, dec, lstHours, latDeg)
        // 默认不画地平线下目标；太阳系天体/被选中目标允许显示，便于搜索定位到地平线下的木星
        if (alt < -2.0 && !allowBelow) return null
        if (alt < -88.0) return null
        val p = SkyMath.project(alt, az, centerAlt, centerAz) ?: return null
        val scale = SkyMath.planeScale(vw, vh, fovDeg)
        val x = vw / 2.0 + p.first * scale
        val y = vh / 2.0 - p.second * scale
        if (x < -240 || x > vw + 240 || y < -240 || y > vh + 240) return null
        return Pair(x.toFloat(), y.toFloat())
    }

    private fun screenAltAz(alt: Double, az: Double): Pair<Float, Float>? {
        val p = SkyMath.project(alt, az, centerAlt, centerAz) ?: return null
        val scale = SkyMath.planeScale(vw, vh, fovDeg)
        return Pair((vw / 2.0 + p.first * scale).toFloat(), (vh / 2.0 - p.second * scale).toFloat())
    }

    // ---------------------------------------------------------------- 各图层

    private fun drawDsoImages() {
        val imgs = SkyDsoImages.all()
        if (imgs.isEmpty() || fovDeg > 40.0) return
        val scale = SkyMath.planeScale(vw, vh, fovDeg)
        for (i in imgs.indices) {
            val img = imgs[i]
            val tex = dsoTextures.getOrNull(i) ?: continue
            val pos = screen(img.raDeg, img.decDeg) ?: continue
            val radiusPx = (scale * 2.0 * tan(Math.toRadians(img.spanDeg / 2.0) / 2.0)).toFloat()
            if (radiusPx < dp(8)) continue
            if (pos.first + radiusPx < 0 || pos.first - radiusPx > vw ||
                pos.second + radiusPx < 0 || pos.second - radiusPx > vh) continue
            addQuad(
                pos.first - radiusPx, pos.second - radiusPx,
                radiusPx * 2f, radiusPx * 2f,
                floatArrayOf(0f, 0f, 1f, 1f)
            )
            flushOneQuad(tex)
        }
    }

    /** addQuad 每次追加 6 个顶点，按序单张绘制 */
    private fun flushOneQuad(tex: Int) {
        if (quadCount < 6) return
        val start = quadCount - 6
        GLES20.glUseProgram(progTex)
        GLES20.glUniform2f(texRes, vw.toFloat(), vh.toFloat())
        GLES20.glUniform1i(texSampler, 0)
        GLES20.glUniform4f(texColor, 1f, 1f, 1f, 0.92f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        quadBuf.clear()
        quadBuf.put(quadData, start * 4, 24)
        quadBuf.flip()
        GLES20.glEnableVertexAttribArray(texPos)
        GLES20.glEnableVertexAttribArray(texUv)
        quadBuf.position(0)
        GLES20.glVertexAttribPointer(texPos, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(2)
        GLES20.glVertexAttribPointer(texUv, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
        GLES20.glDisableVertexAttribArray(texPos)
        GLES20.glDisableVertexAttribArray(texUv)
        quadCount = start
    }

    private fun drawGrid() {
        val stepH = if (fovDeg > 100) 2.0 else if (fovDeg > 45) 1.0 else 0.5
        val stepD = if (fovDeg > 100) 30.0 else if (fovDeg > 45) 15.0 else 10.0
        var h = 0.0
        while (h < 24.0) {
            val pts = ArrayList<Pair<Float, Float>>(96)
            var dec = -85.0
            while (dec <= 85.0) {
                val p = screen(h * 15.0, dec)
                if (p != null) pts.add(p)
                dec += 2.5
            }
            addPolyline(pts)
            h += stepH
        }
        var d = -80.0
        while (d <= 80.0) {
            val pts = ArrayList<Pair<Float, Float>>(200)
            var ra = 0.0
            while (ra <= 360.0) {
                val p = screen(ra, d)
                if (p != null) pts.add(p)
                ra += 2.0
            }
            addPolyline(pts)
            d += stepD
        }
        flushLines(0x64A77848.toInt())
    }

    private fun drawConstellationBoundaries() {
        for (e in SkyConstellation.edges) {
            val pts = ArrayList<Pair<Float, Float>>(12)
            for (i in 0..8) {
                val t = i / 8.0
                val ra = e.ra1 + (e.ra2 - e.ra1) * t
                val dec = e.dec1 + (e.dec2 - e.dec1) * t
                val p = screen(ra, dec) ?: continue
                pts.add(p)
            }
            addPolyline(pts)
        }
        flushLines(0x3646A0B4.toInt())
    }

    private fun drawDsoEllipses() {
        for (o in SkyCatalog.messier) {
            val size = dsoSizeArcmin[o.name] ?: continue
            if (size <= 0.0) continue
            val p = screen(o.ra, o.dec) ?: continue
            val deg = min(size / 60.0, 12.0).toFloat()
            val scale = SkyMath.planeScale(vw, vh, fovDeg)
            val rx = (scale * 2.0 * tan(Math.toRadians(deg / 2.0) / 2.0)).toFloat()
            if (rx < dp(4)) continue
            val ry = rx * 0.62f
            addEllipse(p.first, p.second, rx, ry, dsoAngleDeg[o.name] ?: 0.0)
        }
        flushLines(0xAA69C7C6.toInt())
    }

    private fun drawStars(out: ArrayList<Hit>) {
        val magLimit = when {
            fovDeg > 100 -> 3.0
            fovDeg > 60 -> 4.2
            fovDeg > 30 -> 5.0
            else -> 6.0
        } - if (fastMode) 1.2 else 0.0
        for (s in SkyCatalog.stars) {
            if (s.mag > magLimit) continue
            val p = screen(s.ra, s.dec) ?: continue
            val r = (2.4 - s.mag * 0.22).coerceIn(0.7, 2.6)
            val size = (r * density.toDouble() * 2.2).coerceAtLeast(2.6).toFloat()
            val warm = s.mag < 1.2
            val base = if (warm) 0xFFFFF8E8.toInt() else 0xFFD6E4F5.toInt()
            if (s.mag <= 1.6 && !fastMode) {
                addPoint(p.first, p.second, size * 3.0f, withAlpha(base, 26))
                addPoint(p.first, p.second, size * 1.9f, withAlpha(base, 52))
            }
            addPoint(p.first, p.second, size, withAlpha(base, (255 * (0.95 - s.mag / 12.0)).coerceIn(90.0, 255.0).toInt()))
            if (s.mag <= 0.8) addPoint(p.first, p.second, size * 0.45f, 0xE8FFFFFF.toInt())
            if (p.first >= 0 && p.first <= vw && p.second >= 0 && p.second <= vh) out.add(Hit(s, p.first, p.second))
        }
        flushPoints()
    }

    private fun drawDeepSkyMarks(out: ArrayList<Hit>) {
        val magLimit = if (fovDeg <= 20) 12.0 else 10.0
        for (o in SkyCatalog.messier) {
            if (o.mag > magLimit) continue
            val p = screen(o.ra, o.dec) ?: continue
            addPoint(p.first, p.second, dp(5).toFloat(), 0xFF7FD1C7.toInt())
            out.add(Hit(o, p.first, p.second))
        }
        if (fovDeg <= 35) {
            for (o in SkyCatalog.ngc) {
                if (o.mag > 11.5) continue
                val p = screen(o.ra, o.dec) ?: continue
                addPoint(p.first, p.second, dp(3).toFloat(), 0x99A6DCD4.toInt())
                out.add(Hit(o, p.first, p.second))
            }
        }
        flushPoints()
    }

    private fun drawSolar(out: ArrayList<Hit>) {
        val jd = SkySolar.jdFromUnix(System.currentTimeMillis())
        val bodies = SkySolar.searchObjects(jd)
        val colors = mapOf(
            "太阳" to 0xFFFFD35C.toInt(), "月亮" to 0xFFDDE6EF.toInt(),
            "水星" to 0xFFB8B0A4.toInt(), "金星" to 0xFFFFE7B0.toInt(),
            "火星" to 0xFFFF9A72.toInt(), "木星" to 0xFFFFD9A8.toInt(),
            "土星" to 0xFFE8D39A.toInt(), "天王星" to 0xFFBDE9EC.toInt(),
            "海王星" to 0xFF8FA8FF.toInt()
        )
        // 图标明显放大：太阳/月亮最大，行星次之，保证在星图里看得见
        val radiusOf: (String) -> Float = { name ->
            when (name) {
                "太阳" -> dp(20).toFloat()
                "月亮" -> dp(17).toFloat()
                else -> dp(13).toFloat()
            }
        }
        for (b in bodies) {
            val p = screen(b.ra, b.dec, allowBelow = true) ?: continue
            val size = radiusOf(b.name)
            val c = colors[b.name] ?: 0xFFFFFFFF.toInt()
            addPoint(p.first, p.second, size * 2.4f, withAlpha(c, 30))
            addPoint(p.first, p.second, size * 1.35f, withAlpha(c, 96))
            addPoint(p.first, p.second, size, c)
            out.add(Hit(b, p.first, p.second))
        }
        flushPoints()

        // 太阳系天体一律用黄色文字常显标注，靠近右侧浮动栏时自动翻到左侧，避免压住按钮
        val yellow = 0xFFFFD35C.toInt()
        val isLand = vw > vh
        val rightSafe = if (isLand) dp(88).toFloat() else dp(16).toFloat()
        val topSafe = if (isLand) dp(56).toFloat() else dp(92).toFloat()
        val botSafe = if (isLand) dp(40).toFloat() else dp(112).toFloat()
        for (b in bodies) {
            val r = labelRects[b.name] ?: continue
            val p = screen(b.ra, b.dec, allowBelow = true) ?: continue
            val off = radiusOf(b.name) * 0.7f
            var x = p.first + off
            if (x + r[4] > vw - rightSafe) {
                x = p.first - off - r[4]
            }
            val y = p.second - r[5] / 2f
            if (x < dp(4) || x + r[4] > vw - dp(4) || y < topSafe || y + r[5] > vh - botSafe) continue
            addQuad(x, y, r[4], r[5], r)
            flushQuads(texLabel, 0.98f, yellow)
        }
    }

    private fun drawLabels() {
        if (labelRects.isEmpty()) return
        val isLand = vw > vh
        val topSafe = if (isLand) dp(56).toFloat() else dp(92).toFloat()
        val botSafe = if (isLand) dp(40).toFloat() else dp(112).toFloat()
        val rightSafe = if (isLand) dp(88).toFloat() else dp(8).toFloat()
        val placed = ArrayList<FloatArray>(160)
        placed.add(floatArrayOf(0f, 0f, vw.toFloat(), topSafe))
        placed.add(floatArrayOf(0f, (vh - botSafe), vw.toFloat(), vh.toFloat()))
        if (isLand) {
            placed.add(floatArrayOf((vw - rightSafe), 0f, vw.toFloat(), vh.toFloat()))
        }
        // 方位字（北/东/南/西）是固定标注，避免恒星/星座名字压在上面
        for (c in compassSlots()) {
            placed.add(floatArrayOf(c.x - dp(4), c.y - dp(4), c.x + c.w + dp(4), c.y + c.h + dp(4)))
        }

        fun tryLabel(
            text: String,
            x: Float,
            y: Float,
            color: Int = 0xFFE6EDF7.toInt(),
            alpha: Float = 0.92f,
            scale: Float = 1f,
        ) {
            val r = labelRects[text] ?: return
            val w = r[4] * scale
            val h = r[5] * scale
            val offs = arrayOf(
                floatArrayOf(6f, -4f), floatArrayOf(6f, h - 2f),
                floatArrayOf(-w - 6f, -4f), floatArrayOf(-w - 6f, h - 2f)
            )
            for (o in offs) {
                val lx = x + o[0]
                val ly = y + o[1]
                if (lx < dp(6) || lx + w > vw - rightSafe || ly < topSafe || ly + h > vh - botSafe) continue
                val rect = floatArrayOf(lx - dp(3), ly - dp(2), lx + w + dp(3), ly + h + dp(2))
                if (placed.any { rect[0] < it[2] && rect[2] > it[0] && rect[1] < it[3] && rect[3] > it[1] }) continue
                placed.add(rect)
                addQuad(lx, ly, w, h, r)
                flushQuads(texLabel, alpha, color)
                return
            }
        }

        // 三级标签层次：一等亮星 > 深空梅西耶 > 暗星（放大才显）> 星座名（半透明淡蓝灰）
        val lblLimit = when {
            fovDeg > 95 -> 1.5
            fovDeg > 55 -> 2.3
            fovDeg > 32 -> 3.6
            else -> 5.2
        }
        for (s in SkyCatalog.stars) {
            if (s.mag > lblLimit) continue
            val p = screen(s.ra, s.dec) ?: continue
            val isBright = s.mag <= 1.6
            tryLabel(
                text = s.name,
                x = p.first,
                y = p.second,
                color = if (isBright) 0xFFE6EDF7.toInt() else 0xFF9AABC2.toInt(),
                alpha = if (isBright) 0.95f else 0.78f,
                scale = if (isBright) 1.0f else 0.88f,
            )
        }
        if (fovDeg < 55) {
            for (o in SkyCatalog.messier) {
                val p = screen(o.ra, o.dec) ?: continue
                tryLabel(o.name, p.first, p.second, 0xFF7AD6C8.toInt(), alpha = 0.86f, scale = 0.92f)
            }
        }
        // 太阳系天体由 drawSolar() 用黄色文字常显，这里不再重复添加
        if (fovDeg > 22) {
            for (c in SkyConstellation.centers) {
                val p = screen(c.ra, c.dec) ?: continue
                tryLabel(c.zh, p.first, p.second, 0xFF7F93AD.toInt(), alpha = 0.52f, scale = 0.86f)
            }
        }
    }

    private fun drawSelection() {
        val o = selected ?: return
        val p = screen(o.ra, o.dec, allowBelow = true) ?: return
        addCircle(p.first, p.second, dp(15).toFloat())
        addCircle(p.first, p.second, dp(10).toFloat())
        flushLines(0xFFFFC45A.toInt())
    }

    private fun drawHorizon() {
        val pts = ArrayList<Pair<Float, Float>>(180)
        var az = 0.0
        while (az <= 360.0) {
            val p = screenAltAz(0.0, az)
            if (p != null) pts.add(p)
            az += 3.0
        }
        addPolyline(pts)
        flushLines(0x885FA8C8.toInt())
    }

    /**
     * 东南西北：锚定在「地平线上真实的地理方位点」（alt=0, az=0/90/180/270），
     * 与 Stellarium 一致。拖动/转动星图时这些点随地平线一起移动，不再悬浮在屏幕四边。
     * 只有投影落在屏幕内（含少量余量）的方位才显示。
     */
    private data class CompassSlot(val x: Float, val y: Float, val w: Float, val h: Float, val uv: FloatArray, val color: Int)

    /** 计算四个方位标签的位置；drawLabels 也用它来预留避让区 */
    private fun compassSlots(): List<CompassSlot> {
        if (labelRects.isEmpty()) return emptyList()
        // 截图里北/东/南/西都是红色系标注
        val dirs = arrayOf(
            Triple("北", 0.0, 0xFFFF8A7A.toInt()),
            Triple("东", 90.0, 0xFFFF8A7A.toInt()),
            Triple("南", 180.0, 0xFFFF8A7A.toInt()),
            Triple("西", 270.0, 0xFFFF8A7A.toInt())
        )
        val out = ArrayList<CompassSlot>(4)
        for ((label, azDeg, color) in dirs) {
            val r = labelRects[label] ?: continue
            // 地平线上该方位的真实投影点；抬高 1° 避免字被地平线压住
            val p = screenAltAz(1.0, azDeg) ?: continue
            val x = p.first - r[4] / 2f
            val y = p.second - r[5] / 2f
            // 落在可视区域外（含少量余量）就不画
            if (x + r[4] < -dp(12) || x > vw + dp(12) ||
                y + r[5] < dp(24) || y > vh + dp(12)) continue
            out.add(CompassSlot(x, y, r[4], r[5], r, color))
        }
        return out
    }

    private fun drawCompass() {
        for (s in compassSlots()) {
            addQuad(s.x, s.y, s.w, s.h, s.uv)
            flushQuads(texLabel, 0.95f, s.color)
        }
    }

    private fun drawCenterCross() {
        val cx = vw / 2f
        val cy = vh / 2f
        val r = dp(8).toFloat()
        addLine(cx - r, cy, cx - dp(3), cy)
        addLine(cx + dp(3), cy, cx + r, cy)
        addLine(cx, cy - r, cx, cy - dp(3))
        addLine(cx, cy + dp(3), cx, cy + r)
        flushLines(0xAAE8EDF3.toInt())
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    // ================================================================ 触控

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDet.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                lastTouchX = e.x; lastTouchY = e.y
                downTime = System.currentTimeMillis()
                dragging = false
                touching = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> dragging = true
            MotionEvent.ACTION_POINTER_UP -> {
                val keep = if (e.actionIndex == 0) 1 else 0
                if (keep < e.pointerCount) {
                    lastTouchX = e.getX(keep)
                    lastTouchY = e.getY(keep)
                }
                dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaleDet.isInProgress || e.pointerCount > 1) return true
                if (isFollowMode()) { lastTouchX = e.x; lastTouchY = e.y; return true }
                val dx = e.x - lastTouchX
                val dy = e.y - lastTouchY
                if (abs(dx) > dp(2) || abs(dy) > dp(2)) dragging = true
                val dpp = 57.29577951308232 / SkyMath.planeScale(vw, vh, fovDeg)
                centerAz = SkyMath.norm360(centerAz - dx * dpp)
                centerAlt = (centerAlt + dy * dpp).coerceIn(-20.0, 89.5)
                lastTouchX = e.x; lastTouchY = e.y
                fastMode = true
                requestRender()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDrag = dragging
                dragging = false
                touching = false
                fastMode = false
                requestRender()
                if (e.actionMasked == MotionEvent.ACTION_CANCEL) return true
                val now = System.currentTimeMillis()
                if (!wasDrag && now - downTime < 260 &&
                    hypot(e.x - downX, e.y - downY) < dp(10)) {
                    if (now - lastTapUp < 320) {
                        onDoubleTap?.invoke()
                        lastTapUp = 0L
                    } else {
                        lastTapUp = now
                        onSelect?.invoke(pick(e.x, e.y))
                    }
                }
            }
        }
        return true
    }

    private fun zoomAt(fx: Float, fy: Float, factor: Float) {
        val oldFov = fovDeg
        val maxFov = SkyMath.maxFovDeg(vw, vh)
        val newFov = (oldFov / factor).coerceIn(6.0, maxFov)
        if (newFov == oldFov) return
        val px = fx - vw / 2.0
        val py = vh / 2.0 - fy
        val (a, z) = SkyMath.zoomCenterAnchor(px, py, vw, vh, oldFov, newFov, centerAlt, centerAz)
        fovDeg = newFov
        centerAlt = a.coerceIn(-20.0, 89.5)
        centerAz = z
        fastMode = true
        requestRender()
    }

    // ================================================================ Shader

    private companion object {
        const val BG_VERT = """
attribute vec2 aPos;
uniform vec2 uRes;
uniform float uScale;
uniform vec3 uZ;
uniform vec3 uU;
uniform vec3 uR;
uniform float uCL;
uniform float uSL;
uniform float uCT;
uniform float uST;
uniform vec3 uGX;
uniform vec3 uGY;
uniform vec3 uGZ;
uniform float uRefL;
varying vec3 vE;
varying vec3 vG;
varying vec2 vUvFast;
void main() {
    vec2 p = vec2(aPos.x * uRes.x * 0.5, aPos.y * uRes.y * 0.5) / uScale;
    float r2 = dot(p, p);
    float inv = 1.0 / (1.0 + r2 * 0.25);
    float cs = (1.0 - r2 * 0.25) * inv;
    vec3 q = cs * uZ + inv * (p.y * uU + p.x * uR);
    float aa = q.z * uCL - q.y * uSL;
    vec3 e = normalize(vec3(aa * uCT - q.x * uST, aa * uST + q.x * uCT, q.z * uSL + q.y * uCL));
    vE = e;
    vec3 g = vec3(dot(e, uGX), dot(e, uGY), dot(e, uGZ));
    vG = g;
    const float PI = 3.141592653589793;
    float l = atan(g.y, g.x);
    float d = l - uRefL;
    d = mod(d + PI, 2.0 * PI) - PI;
    float lw = uRefL + d;
    vUvFast = vec2((degrees(lw) + 180.0) / 360.0,
                   (90.0 - degrees(asin(clamp(g.z, -1.0, 1.0)))) / 180.0);
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        const val BG_FRAG = """
precision highp float;
uniform vec2 uRes;
uniform sampler2D uMW;
uniform sampler2D uNeb;
uniform sampler2D uDSS;
uniform sampler2D uMWDSS;
uniform float uShow;
uniform float uUseDSS;
uniform float uFast;
varying vec3 vE;
varying vec3 vG;
varying vec2 vUvFast;
void main() {
    vec3 col = mix(vec3(0.047, 0.086, 0.129), vec3(0.016, 0.027, 0.047), gl_FragCoord.y / uRes.y);
    float bias = uFast > 0.5 ? 1.0 : 0.0;
    if (uShow > 0.5) {
        vec2 uv;
        if (uFast > 0.5) {
            uv = vUvFast;
        } else {
            vec3 g = normalize(vG);
            float l = atan(g.y, g.x);
            float b = asin(clamp(g.z, -1.0, 1.0));
            uv = vec2((degrees(l) + 180.0) / 360.0, (90.0 - degrees(b)) / 180.0);
        }
        vec4 neb = uFast > 0.5 ? vec4(0.0) : texture2D(uNeb, uv);
        vec3 mw = (uFast > 0.5 && uUseDSS > 0.5)
                ? texture2D(uMWDSS, uv, 1.0).rgb
                : texture2D(uMW, uv, bias).rgb;
        float lum = (mw.r + mw.g + mw.b) / 3.0;
        float a = clamp((lum + neb.a) * 3.0, 0.0, 1.0);
        col = mix(col, mw + neb.rgb * neb.a, a);
    }
    if (uUseDSS > 0.5 && uFast < 0.5) {
        vec3 e = normalize(vE);
        float ra = degrees(atan(e.y, e.x));
        if (ra < 0.0) ra += 360.0;
        float dec = degrees(asin(clamp(e.z, -1.0, 1.0)));
        vec2 uvD = vec2(ra / 360.0, (90.0 - dec) / 180.0);
        vec3 dss = texture2D(uDSS, uvD).rgb;
        float hi = max(max(dss.r, dss.g), dss.b);
        float a = smoothstep(0.03, 0.24, hi);
        col = max(col, clamp(dss * 1.9, 0.0, 1.0) * a);
    }
    gl_FragColor = vec4(col, 1.0);
}
"""

        const val POINT_VERT = """
attribute vec3 aPosSize;
attribute vec4 aColor;
uniform vec2 uRes;
varying vec4 vColor;
void main() {
    vec2 ndc = vec2(aPosSize.x / uRes.x * 2.0 - 1.0, 1.0 - aPosSize.y / uRes.y * 2.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
    gl_PointSize = aPosSize.z;
    vColor = aColor;
}
"""

        const val POINT_FRAG = """
precision mediump float;
varying vec4 vColor;
void main() {
    vec2 d = gl_PointCoord - vec2(0.5);
    float r = length(d) * 2.0;
    float a = smoothstep(1.0, 0.15, r);
    gl_FragColor = vec4(vColor.rgb, vColor.a * a);
}
"""

        const val TEX_VERT = """
attribute vec2 aPos;
attribute vec2 aUv;
uniform vec2 uRes;
varying vec2 vUv;
void main() {
    vec2 ndc = vec2(aPos.x / uRes.x * 2.0 - 1.0, 1.0 - aPos.y / uRes.y * 2.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
    vUv = aUv;
}
"""

        const val TEX_FRAG = """
precision mediump float;
uniform sampler2D uTex;
uniform vec4 uColor;
varying vec2 vUv;
void main() {
    gl_FragColor = texture2D(uTex, vUv) * uColor;
}
"""

        const val LINE_VERT = """
attribute vec2 aPos;
uniform vec2 uRes;
void main() {
    vec2 ndc = vec2(aPos.x / uRes.x * 2.0 - 1.0, 1.0 - aPos.y / uRes.y * 2.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
}
"""

        const val LINE_FRAG = """
precision mediump float;
uniform vec4 uColor;
void main() { gl_FragColor = uColor; }
"""
    }
}
