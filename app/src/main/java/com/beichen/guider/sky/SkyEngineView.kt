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
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * 统一 OpenGL ES 2.0 星图渲染引擎（参考 Stellarium Web Engine 的三维相机基与合批渲染架构）。
 *
 * 关键特性：
 * 1. **全三维正交相机基 (uR, uU, uZ)**：同时支持手动地平模式与 AR 手机实景指向（含任意屏幕滚转与
 *    横竖屏 0°/90°/180°/270° 旋转），彻底消除天顶万向锁与切屏后上下左右反转。
 * 2. **单次合批标签渲染**：所有恒星名、行星名、深空天体名、星座名与方位字合批为 1 次 DrawCall，
 *    拖动、捏合缩放、惯性滑动与 AR 扫天全过程**永不隐藏星名与深空标记**。
 * 3. **横竖屏安全 EGL Surface 重建**：尺寸变化时在 GL 线程原地重建 EGLSurface（保留全部纹理与着色器），
 *    杜绝旋转后画面拉伸、黑边或坐标错位。
 * 4. **球面跟手拖动 + 60 FPS 惯性滑动**：按 cos(alt) 修正高仰角方位灵敏度，离手后丝滑惯性减速。
 */
class SkyEngineView(ctx: Context) : TextureView(ctx), TextureView.SurfaceTextureListener {

    // ---- 主线程写、渲染线程读的相机参数 ----
    @Volatile var centerAlt = 40.0
    @Volatile var centerAz = 180.0
    @Volatile var rollDeg = 0.0
    @Volatile var fovDeg = 90.0
    @Volatile var lstHours = 0.0
    @Volatile var latDeg = 33.65
    @Volatile var mountRa = Double.NaN
    @Volatile var mountDec = Double.NaN
    @Volatile var showMilkyWay = true
    /** DSS 细节层默认开：梅西耶局部影像靠它显示 */
    @Volatile var useDss = true
    @Volatile var showConstEdges = false
    /** 赤道坐标网格：默认关闭 */
    @Volatile var showGrid = false
    /** 手机指向的方位角/高度角（用于 HUD 与兼容读取） */
    @Volatile var phoneAz = Double.NaN
    @Volatile var phoneAlt = Double.NaN

    /** AR 实景跟随模式下的实时三维相机基；非 AR 模式下为 null（由 centerAlt/centerAz/rollDeg 构造） */
    @Volatile private var arBasis: SkyMath.CameraBasis? = null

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
    private var eglCfg: EGLConfig? = null
    private var ctxEgl: EGLContext? = null
    private var surfEgl: EGLSurface? = null
    @Volatile private var surfaceTextureRef: SurfaceTexture? = null
    @Volatile private var surfaceSizeDirty = false
    @Volatile private var vw = 1
    @Volatile private var vh = 1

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
    private var texVertColor = 0
    private var texRes = 0
    private var texSampler = 0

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

    /** 按星等从亮到暗排好序的恒星缓存，确保亮星在图集与标签避让中始终优先 */
    @Volatile private var sortedStars: List<SkyObj> = emptyList()

    /** 太阳系位置缓存（每 10 秒刷新一次，避免 60 FPS 重复做轨道力学计算） */
    private var cachedSolarMs = 0L
    private var cachedSolarBodies: List<SkyObj> = emptyList()

    // ---- 每帧缓冲 ----
    private val pointData = FloatArray(14000 * 7)
    private var pointCount = 0
    private val pointBuf: FloatBuffer = ByteBuffer.allocateDirect(pointData.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val lineData = FloatArray(45000 * 2)
    private var lineCount = 0
    private val lineBuf: FloatBuffer = ByteBuffer.allocateDirect(lineData.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    // 每个顶点 8 float: (x, y, u, v, r, g, b, a)
    private val quadData = FloatArray(6000 * 8)
    private var quadCount = 0
    private val quadBuf: FloatBuffer = ByteBuffer.allocateDirect(quadData.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    // ---- 深空天体的角径/方位角（Stellarium 式的椭圆范围） ----
    private val dsoSizeArcmin = HashMap<String, Double>()
    private val dsoAngleDeg = HashMap<String, Double>()

    // ---- 触控、惯性滑动与退出 AR 回正动画 ----
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastMoveNs = 0L
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastTapUp = 0L
    private var dragging = false
    private var touching = false
    private val scaleDet: ScaleGestureDetector

    private var flingVelAz = 0.0   // deg/s
    private var flingVelAlt = 0.0  // deg/s
    private var flingActive = false
    private var flingLastNs = 0L

    private var rollLevelActive = false
    private var rollLevelStartNs = 0L
    private var rollLevelFromDeg = 0.0

    private val animTick = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            var keepGoing = false

            if (flingActive) {
                if (isFollowMode() || touching) {
                    flingActive = false
                } else {
                    val dt = ((now - flingLastNs) / 1_000_000_000.0).coerceIn(0.001, 0.05)
                    flingLastNs = now
                    val decay = exp(-dt * 5.2)
                    centerAz = SkyMath.norm360(centerAz + flingVelAz * dt)
                    centerAlt = (centerAlt + flingVelAlt * dt).coerceIn(-35.0, 89.5)
                    flingVelAz *= decay
                    flingVelAlt *= decay
                    if (hypot(flingVelAz, flingVelAlt) < 0.8) {
                        flingActive = false
                    } else {
                        keepGoing = true
                    }
                }
            }

            if (rollLevelActive) {
                if (isFollowMode()) {
                    rollLevelActive = false
                } else {
                    val t = ((now - rollLevelStartNs) / 280_000_000.0).coerceIn(0.0, 1.0)
                    // 三次缓出：平滑把残余滚转角回正到地平线水平
                    val ease = 1.0 - (1.0 - t) * (1.0 - t) * (1.0 - t)
                    rollDeg = rollLevelFromDeg * (1.0 - ease)
                    if (t >= 1.0) {
                        rollDeg = 0.0
                        rollLevelActive = false
                    } else {
                        keepGoing = true
                    }
                }
            }

            requestRender()
            if (keepGoing) postOnAnimation(this)
        }
    }

    init {
        surfaceTextureListener = this
        isOpaque = true
        scaleDet = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                dragging = true
                stopFling()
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

    /** 进入/更新 AR 实景跟随姿态（可从传感器线程直接调用，无主线程排队延迟） */
    fun setArPose(pose: SkyOrientation.SkyPose) {
        stopFling()
        rollLevelActive = false
        arBasis = pose.basis
        centerAlt = pose.altDeg
        centerAz = pose.azDeg
        rollDeg = pose.rollDeg
        phoneAlt = pose.altDeg
        phoneAz = pose.azDeg
        requestRender()
    }

    /** 退出 AR 实景跟随：平滑把屏幕滚转角回正至地平线水平，避免突兀跳变 */
    fun exitArSmoothly() {
        val current = arBasis
        arBasis = null
        if (current != null) {
            val (alt, az, roll) = current.toAltAzRoll()
            centerAlt = alt.coerceIn(-35.0, 89.5)
            centerAz = az
            if (abs(roll) > 0.5) {
                rollDeg = roll
                rollLevelFromDeg = roll
                rollLevelStartNs = System.nanoTime()
                rollLevelActive = true
                removeCallbacks(animTick)
                postOnAnimation(animTick)
            } else {
                rollDeg = 0.0
            }
        }
        requestRender()
    }

    /** 手动跳转到指定地平坐标（如搜索居中/赤道仪居中） */
    fun setManualCenter(altDeg: Double, azDeg: Double) {
        stopFling()
        rollLevelActive = false
        arBasis = null
        centerAlt = altDeg.coerceIn(-88.0, 89.5)
        centerAz = SkyMath.norm360(azDeg)
        rollDeg = 0.0
        requestRender()
    }

    fun setFov(deg: Double) {
        val maxFov = SkyMath.maxFovDeg(vw.coerceAtLeast(1), vh.coerceAtLeast(1))
        fovDeg = deg.coerceIn(4.0, maxFov)
        requestRender()
    }

    fun setSelection(obj: SkyObj?) {
        selected = obj
        requestRender()
    }

    fun pick(x: Float, y: Float): SkyObj? {
        // 望远镜指向准星（红色十字圆环）也可点选：命中时生成一个代表当前赤道仪指向的
        // 伪目标，复用现有目标信息卡显示 RA/Dec/Alt/Az。名称用图集里已有的「望远镜」
        // 以保证选中标签能正常绘制；星等在 ±30 之外让信息卡显示「—」而非错误星等。
        if (mountRa.isFinite() && mountDec.isFinite() && vw > 0 && vh > 0) {
            val scale = SkyMath.planeScale(vw, vh, fovDeg)
            val rp = screen(
                mountRa, mountDec, vw, vh, scale,
                activeCameraBasis(), lstHours, latDeg, allowBelow = true,
            )
            if (rp != null) {
                val rr = dp(22).toFloat()
                if ((rp.first - x) * (rp.first - x) + (rp.second - y) * (rp.second - y) <= rr * rr) {
                    return SkyObj(
                        name = "望远镜",
                        sub = "赤道仪当前指向",
                        ra = mountRa,
                        dec = mountDec,
                        mag = 99.0,
                        isStar = false,
                    )
                }
            }
        }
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

    private fun activeCameraBasis(): SkyMath.CameraBasis =
        arBasis ?: SkyMath.CameraBasis.fromAltAzRoll(centerAlt, centerAz, rollDeg)

    fun requestRender() {
        if (!ready) return
        val b = activeCameraBasis()
        val sig = buildString(112) {
            append(vw).append('/').append(vh).append('/')
            append((b.forward.x * 10000).toInt()).append('/')
            append((b.forward.y * 10000).toInt()).append('/')
            append((b.forward.z * 10000).toInt()).append('/')
            append((b.up.x * 10000).toInt()).append('/')
            append((b.up.y * 10000).toInt()).append('/')
            append((b.up.z * 10000).toInt()).append('/')
            append((fovDeg * 100).toInt()).append('/')
            append((lstHours * 1000).toInt()).append('/')
            append((latDeg * 100).toInt()).append('/')
            append(if (mountRa.isFinite()) (mountRa * 100).toInt() else -99999).append('/')
            append(if (mountDec.isFinite()) (mountDec * 100).toInt() else -99999).append('/')
            append(showMilkyWay).append('/').append(useDss).append('/')
            append(showConstEdges).append('/').append(showGrid).append('/')
            append(selected?.name ?: "")
        }
        if (sig == lastSig && !rerender && !surfaceSizeDirty) return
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

    private fun stopFling() {
        flingActive = false
        flingVelAz = 0.0
        flingVelAlt = 0.0
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    // ================================================================ TextureView 生命周期

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        surfaceTextureRef = surface
        vw = width.coerceAtLeast(1)
        vh = height.coerceAtLeast(1)
        surfaceSizeDirty = false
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
        surfaceTextureRef = surface
        val oldW = vw
        val oldH = vh
        val newW = width.coerceAtLeast(1)
        val newH = height.coerceAtLeast(1)
        vw = newW
        vh = newH
        // 横竖屏切换时保持等效角尺度不变，避免旋转瞬间星图突然放大或缩小
        if (oldW > 1 && oldH > 1 && (oldW > oldH) != (newW > newH)) {
            val tanQ = tan(Math.toRadians(fovDeg) / 4.0) * (newH.toDouble() / oldH.toDouble())
            val newFov = Math.toDegrees(4.0 * atan(tanQ))
            val maxFov = SkyMath.maxFovDeg(newW, newH)
            fovDeg = newFov.coerceIn(4.0, maxFov)
        } else {
            val maxFov = SkyMath.maxFovDeg(newW, newH)
            if (fovDeg > maxFov) fovDeg = maxFov
        }
        surface.setDefaultBufferSize(newW, newH)
        surfaceSizeDirty = true
        lastSig = ""
        requestRender()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        ready = false
        surfaceTextureRef = null
        removeCallbacks(animTick)
        handler.post { releaseGl() }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(animTick)
        handler.post { thread.quitSafely() }
    }

    // ================================================================ GL 初始化与 Surface 自适应重建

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
        dpy = d; eglCfg = cfg; ctxEgl = c; surfEgl = s

        progBg = buildProgram(BG_VERT, BG_FRAG)
        bgPos = GLES20.glGetAttribLocation(progBg, "aPos")
        for (name in arrayOf(
            "uRes", "uScale", "uZ", "uU", "uR", "uCL", "uSL", "uCT", "uST",
            "uGX", "uGY", "uGZ", "uMW", "uNeb", "uDSS", "uShow", "uUseDSS"
        )) bgUni[name] = GLES20.glGetUniformLocation(progBg, name)

        progPoint = buildProgram(POINT_VERT, POINT_FRAG)
        pointPosSize = GLES20.glGetAttribLocation(progPoint, "aPosSize")
        pointColor = GLES20.glGetAttribLocation(progPoint, "aColor")
        pointRes = GLES20.glGetUniformLocation(progPoint, "uRes")

        progTex = buildProgram(TEX_VERT, TEX_FRAG)
        texPos = GLES20.glGetAttribLocation(progTex, "aPos")
        texUv = GLES20.glGetAttribLocation(progTex, "aUv")
        texVertColor = GLES20.glGetAttribLocation(progTex, "aColor")
        texRes = GLES20.glGetUniformLocation(progTex, "uRes")
        texSampler = GLES20.glGetUniformLocation(progTex, "uTex")

        progLine = buildProgram(LINE_VERT, LINE_FRAG)
        linePos = GLES20.glGetAttribLocation(progLine, "aPos")
        lineRes = GLES20.glGetUniformLocation(progLine, "uRes")
        lineColor = GLES20.glGetUniformLocation(progLine, "uColor")

        buildBackgroundMesh()
        // 全天等距柱状贴图：S 方向使用 GL_REPEAT，消除银经 180° 接缝处的 mipmap 模糊条纹
        texMw = loadAssetTex(context, "sky/milkyway.jpg", repeatWrapS = true)
        val nebPx = SkyNebula.pixels()
        texNeb = loadBitmapTex(
            Bitmap.createBitmap(nebPx, SkyNebula.W, SkyNebula.H, Bitmap.Config.ARGB_8888),
            repeatWrapS = true,
        )
        texDss = loadAssetTex(context, "sky/dss_allsky.jpg", repeatWrapS = true)
        texMwDss = loadAssetTex(context, "sky/milkyway_dss.jpg", repeatWrapS = true)
        sortedStars = SkyCatalog.stars.sortedBy { it.mag }
        buildLabelAtlas()
        texLabel = loadBitmapTex(labelBitmap!!, repeatWrapS = false)

        SkyDsoImages.load(context)
        dsoTextures.clear()
        for (img in SkyDsoImages.all()) dsoTextures.add(loadBitmapTex(img.bitmap, repeatWrapS = false))

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    /** 横竖屏旋转导致 Surface 尺寸变更时，在 GL 线程原地重建 EGLSurface（保留全部已加载纹理） */
    private fun ensureSurfaceMatchesViewport(): Boolean {
        val d = dpy ?: return false
        val c = ctxEgl ?: return false
        val cfg = eglCfg ?: return false
        val st = surfaceTextureRef ?: return false
        val s = surfEgl ?: return false

        val sw = IntArray(1)
        val sh = IntArray(1)
        EGL14.eglQuerySurface(d, s, EGL14.EGL_WIDTH, sw, 0)
        EGL14.eglQuerySurface(d, s, EGL14.EGL_HEIGHT, sh, 0)
        if (!surfaceSizeDirty && sw[0] == vw && sh[0] == vh) return true

        surfaceSizeDirty = false
        if (sw[0] == vw && sh[0] == vh) return true

        return try {
            EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(d, s)
            st.setDefaultBufferSize(vw, vh)
            val ns = EGL14.eglCreateWindowSurface(d, cfg, st, intArrayOf(EGL14.EGL_NONE), 0)
            if (ns == null || ns == EGL14.EGL_NO_SURFACE) return false
            surfEgl = ns
            EGL14.eglMakeCurrent(d, ns, ns, c)
        } catch (t: Throwable) {
            Log.w("SkyEngine", "重建 EGLSurface 失败: $t")
            false
        }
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

    private fun buildLabelAtlas() {
        val texts = LinkedHashSet<String>()
        // 方位文字、太阳系、亮星（按星等排序）、星座、梅西耶、NGC 依优先级打包，确保核心标签永不被截断
        listOf("北", "东", "南", "西", "N", "E", "S", "W", "望远镜").forEach { texts.add(it) }
        listOf("太阳", "月亮", "水星", "金星", "火星", "木星", "土星", "天王星", "海王星").forEach { texts.add(it) }
        sortedStars.forEach { texts.add(it.name) }
        SkyConstellation.centers.forEach { texts.add(it.zh) }
        SkyCatalog.messier.forEach {
            texts.add(it.name)
            if (it.sub.isNotEmpty()) texts.add(it.sub)
        }
        SkyCatalog.ngc.asSequence().filter { it.mag <= 10.0 }.take(180).forEach { texts.add(it.name) }

        val bmp = Bitmap.createBitmap(atlasSize, atlasSize, Bitmap.Config.ARGB_8888)
        val c = AndroidCanvas(bmp)
        c.drawColor(Color.TRANSPARENT)
        val scaledDensity = density.coerceIn(1.5f, 3.0f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13.0f * scaledDensity
            typeface = Typeface.DEFAULT
        }
        val padY = (3f * scaledDensity).toInt().coerceAtLeast(5)
        val lineH = (p.fontSpacing + padY * 2).toInt().coerceAtLeast(24)
        val rowStride = lineH + padY
        var x = 6
        var y = lineH + padY
        labelRects.clear()
        for (t in texts) {
            if (t.isBlank()) continue
            val w = (p.measureText(t) + 14).toInt()
            if (x + w > atlasSize - 6) {
                x = 6
                y += rowStride
            }
            if (y + padY > atlasSize) break
            val baseline = (y - padY - p.descent()).toFloat()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.0f * scaledDensity
            p.strokeJoin = Paint.Join.ROUND
            p.color = 0xCC000000.toInt()
            c.drawText(t, (x + 5).toFloat(), baseline, p)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            c.drawText(t, (x + 5).toFloat(), baseline, p)
            val displayRatio = density / scaledDensity
            labelRects[t] = floatArrayOf(
                (x + 0.5f) / atlasSize, (y - lineH + 0.5f) / atlasSize,
                (x + w - 0.5f) / atlasSize, (y - 0.5f) / atlasSize,
                w.toFloat() * displayRatio, lineH.toFloat() * displayRatio
            )
            x += w + 8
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

    private fun newTex(repeatWrapS: Boolean): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(
            GLES20.GL_TEXTURE_2D,
            GLES20.GL_TEXTURE_MIN_FILTER,
            if (repeatWrapS) GLES20.GL_LINEAR else GLES20.GL_LINEAR_MIPMAP_LINEAR,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(
            GLES20.GL_TEXTURE_2D,
            GLES20.GL_TEXTURE_WRAP_S,
            if (repeatWrapS) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun loadAssetTex(ctx: Context, asset: String, repeatWrapS: Boolean): Int {
        val bmp = BitmapFactory.decodeStream(ctx.assets.open(asset))
            ?: throw IllegalStateException("asset $asset 读不出来")
        return loadBitmapTex(bmp, repeatWrapS).also { bmp.recycle() }
    }

    private fun loadBitmapTex(bmp: Bitmap, repeatWrapS: Boolean): Int {
        val t = newTex(repeatWrapS)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        if (!repeatWrapS) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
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
        } catch (_: Throwable) {
        }
        val d = dpy; val s = surfEgl; val c = ctxEgl
        if (d != null) {
            try {
                EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (s != null) EGL14.eglDestroySurface(d, s)
                if (c != null) EGL14.eglDestroyContext(d, c)
                EGL14.eglTerminate(d)
            } catch (_: Throwable) {
            }
        }
        dpy = null; eglCfg = null; surfEgl = null; ctxEgl = null
    }

    // ================================================================ 每帧绘制（单帧原子相机快照）

    private fun drawOnce() {
        val d = dpy ?: return
        if (!ensureSurfaceMatchesViewport()) return
        val s = surfEgl ?: return
        if (!EGL14.eglMakeCurrent(d, s, s, ctxEgl)) {
            Log.w("SkyEngine", "eglMakeCurrent failed")
            return
        }

        // 本帧内所有图层共享同一份原子快照，杜绝跨线程读到半新半旧视角导致撕裂
        val frameW = vw
        val frameH = vh
        val frameFov = fovDeg
        val frameScale = SkyMath.planeScale(frameW, frameH, frameFov)
        val frameBasis = activeCameraBasis()
        val frameLst = lstHours
        val frameLat = latDeg

        GLES20.glViewport(0, 0, frameW, frameH)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0.016f, 0.027f, 0.047f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        drawBackground(frameW, frameH, frameScale, frameBasis, frameLst, frameLat)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val out = ArrayList<Hit>(512)
        try {
            if (useDss) drawDsoImages(frameW, frameH, frameFov, frameScale, frameBasis, frameLst, frameLat)
            if (showGrid) drawGrid(frameW, frameH, frameFov, frameScale, frameBasis, frameLst, frameLat)
            if (showConstEdges) drawConstellationBoundaries(frameW, frameH, frameScale, frameBasis, frameLst, frameLat)
            drawDsoEllipses(frameW, frameH, frameScale, frameBasis, frameLst, frameLat)
            drawStars(frameW, frameH, frameFov, frameScale, frameBasis, frameLst, frameLat, out)
            val solarBodies = getSolarBodiesCached()
            drawSolarPoints(frameW, frameH, frameScale, frameBasis, frameLst, frameLat, solarBodies, out)
            drawDeepSkyMarks(frameW, frameH, frameFov, frameScale, frameBasis, frameLst, frameLat, out)
            // 所有文字标签（方位 + 行星 + 恒星 + 深空 + 星座 + 望远镜）一次合批绘制，移动时全程不断字！
            drawAllLabelsBatched(frameW, frameH, frameFov, frameScale, frameBasis, frameLst, frameLat, solarBodies)
            drawMountReticle(frameW, frameH, frameScale, frameBasis, frameLst, frameLat)
            drawSelection(frameW, frameH, frameScale, frameBasis, frameLst, frameLat)
            drawHorizon(frameW, frameH, frameScale, frameBasis)
            drawCenterCross(frameW, frameH)
        } catch (t: Throwable) {
            Log.e("SkyEngine", "draw layer failed: ${t.javaClass.simpleName}: ${t.message}", t)
        }
        hits = out.toTypedArray()

        EGL14.eglSwapBuffers(d, s)
    }

    private fun getSolarBodiesCached(): List<SkyObj> {
        val now = System.currentTimeMillis()
        if (cachedSolarBodies.isEmpty() || now - cachedSolarMs > 10_000L) {
            cachedSolarBodies = SkySolar.searchObjects(SkySolar.jdFromUnix(now))
            cachedSolarMs = now
        }
        return cachedSolarBodies
    }

    private fun drawBackground(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        val cL = cos(Math.toRadians(lat))
        val sL = sin(Math.toRadians(lat))
        val lstR = Math.toRadians(lst * 15.0)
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

        GLES20.glUseProgram(progBg)
        GLES20.glUniform2f(bgUni["uRes"]!!, frameW.toFloat(), frameH.toFloat())
        GLES20.glUniform1f(bgUni["uScale"]!!, scale.toFloat())
        // 完整三维正交基（包含 uR.z），让银河与 DSS 在任意滚转与横竖屏 AR 下完全随屏幕同步旋转
        GLES20.glUniform3f(bgUni["uZ"]!!, basis.forward.x.toFloat(), basis.forward.y.toFloat(), basis.forward.z.toFloat())
        GLES20.glUniform3f(bgUni["uU"]!!, basis.up.x.toFloat(), basis.up.y.toFloat(), basis.up.z.toFloat())
        GLES20.glUniform3f(bgUni["uR"]!!, basis.right.x.toFloat(), basis.right.y.toFloat(), basis.right.z.toFloat())
        GLES20.glUniform1f(bgUni["uCL"]!!, cL.toFloat())
        GLES20.glUniform1f(bgUni["uSL"]!!, sL.toFloat())
        GLES20.glUniform1f(bgUni["uCT"]!!, cT.toFloat())
        GLES20.glUniform1f(bgUni["uST"]!!, sT.toFloat())
        GLES20.glUniform3f(bgUni["uGX"]!!, gcx.toFloat(), gcy.toFloat(), gcz.toFloat())
        GLES20.glUniform3f(bgUni["uGY"]!!, gy0.toFloat(), gy1.toFloat(), gy2.toFloat())
        GLES20.glUniform3f(bgUni["uGZ"]!!, gpz0.toFloat(), gpz1.toFloat(), gpz2.toFloat())
        GLES20.glUniform1f(bgUni["uShow"]!!, if (showMilkyWay) 1f else 0f)
        GLES20.glUniform1f(bgUni["uUseDSS"]!!, if (useDss && texDss != 0) 1f else 0f)

        bindTex(0, texMw, bgUni["uMW"]!!)
        bindTex(1, texNeb, bgUni["uNeb"]!!)
        bindTex(2, texDss, bgUni["uDSS"]!!)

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

    private fun flushPoints(frameW: Int, frameH: Int) {
        if (pointCount == 0) return
        GLES20.glUseProgram(progPoint)
        GLES20.glUniform2f(pointRes, frameW.toFloat(), frameH.toFloat())
        pointBuf.clear()
        pointBuf.put(pointData, 0, pointCount * 7)
        pointBuf.flip()
        GLES20.glEnableVertexAttribArray(pointPosSize)
        GLES20.glEnableVertexAttribArray(pointColor)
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

    private fun flushLines(frameW: Int, frameH: Int, color: Int) {
        if (lineCount == 0) return
        GLES20.glUseProgram(progLine)
        GLES20.glUniform2f(lineRes, frameW.toFloat(), frameH.toFloat())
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

    private fun addPolyline(frameW: Int, frameH: Int, pts: List<Pair<Float, Float>>) {
        val maxJump = (max(frameW, frameH) * 0.22f).coerceAtLeast(dp(60).toFloat())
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

    private fun addEllipse(cx: Float, cy: Float, rx: Float, ry: Float, angleDeg: Double, steps: Int = 48) {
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

    // ---------------------------------------------------------------- 合批纹理四边形（带逐顶点颜色）

    private fun addColoredQuad(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        uv: FloatArray,
        color: Int = Color.WHITE,
        alpha: Float = 1f,
    ) {
        if (quadCount + 6 > quadData.size / 8) return
        val u0 = uv[0]; val v0 = uv[1]; val u1 = uv[2]; val v1 = uv[3]
        val cr = Color.red(color) / 255f
        val cg = Color.green(color) / 255f
        val cb = Color.blue(color) / 255f
        val ca = (Color.alpha(color) / 255f) * alpha
        var i = quadCount * 8
        fun putV(vx: Float, vy: Float, vu: Float, vv: Float) {
            quadData[i++] = vx; quadData[i++] = vy; quadData[i++] = vu; quadData[i++] = vv
            quadData[i++] = cr; quadData[i++] = cg; quadData[i++] = cb; quadData[i++] = ca
        }
        putV(x, y, u0, v0)
        putV(x + w, y, u1, v0)
        putV(x, y + h, u0, v1)
        putV(x, y + h, u0, v1)
        putV(x + w, y, u1, v0)
        putV(x + w, y + h, u1, v1)
        quadCount += 6
    }

    private fun flushQuads(frameW: Int, frameH: Int, tex: Int) {
        if (quadCount == 0) return
        GLES20.glUseProgram(progTex)
        GLES20.glUniform2f(texRes, frameW.toFloat(), frameH.toFloat())
        GLES20.glUniform1i(texSampler, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        quadBuf.clear()
        quadBuf.put(quadData, 0, quadCount * 8)
        quadBuf.flip()
        GLES20.glEnableVertexAttribArray(texPos)
        GLES20.glEnableVertexAttribArray(texUv)
        GLES20.glEnableVertexAttribArray(texVertColor)
        quadBuf.position(0)
        GLES20.glVertexAttribPointer(texPos, 2, GLES20.GL_FLOAT, false, 32, quadBuf)
        quadBuf.position(2)
        GLES20.glVertexAttribPointer(texUv, 2, GLES20.GL_FLOAT, false, 32, quadBuf)
        quadBuf.position(4)
        GLES20.glVertexAttribPointer(texVertColor, 4, GLES20.GL_FLOAT, false, 32, quadBuf)
        quadBuf.position(0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, quadCount)
        GLES20.glDisableVertexAttribArray(texPos)
        GLES20.glDisableVertexAttribArray(texUv)
        GLES20.glDisableVertexAttribArray(texVertColor)
        quadCount = 0
    }

    // ---------------------------------------------------------------- 三维球极投影

    private fun screen(
        ra: Double,
        dec: Double,
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
        allowBelow: Boolean = false,
    ): Pair<Float, Float>? {
        val (alt, az) = SkyMath.altAz(ra, dec, lst, lat)
        if (alt < -2.0 && !allowBelow) return null
        if (alt < -88.0) return null
        val p = SkyMath.project3D(alt, az, basis) ?: return null
        val x = frameW / 2.0 + p.first * scale
        val y = frameH / 2.0 - p.second * scale
        if (x < -240 || x > frameW + 240 || y < -240 || y > frameH + 240) return null
        return Pair(x.toFloat(), y.toFloat())
    }

    private fun screenAltAz(
        alt: Double,
        az: Double,
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
    ): Pair<Float, Float>? {
        val p = SkyMath.project3D(alt, az, basis) ?: return null
        return Pair((frameW / 2.0 + p.first * scale).toFloat(), (frameH / 2.0 - p.second * scale).toFloat())
    }

    // ---------------------------------------------------------------- 各图层

    private fun drawDsoImages(
        frameW: Int,
        frameH: Int,
        frameFov: Double,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        val imgs = SkyDsoImages.all()
        if (imgs.isEmpty() || frameFov > 42.0) return
        for (i in imgs.indices) {
            val img = imgs[i]
            val tex = dsoTextures.getOrNull(i) ?: continue
            val pos = screen(img.raDeg, img.decDeg, frameW, frameH, scale, basis, lst, lat) ?: continue
            val radiusPx = (scale * 2.0 * tan(Math.toRadians(img.spanDeg / 2.0) / 2.0)).toFloat()
            if (radiusPx < dp(8)) continue
            if (pos.first + radiusPx < 0 || pos.first - radiusPx > frameW ||
                pos.second + radiusPx < 0 || pos.second - radiusPx > frameH
            ) continue
            addColoredQuad(
                pos.first - radiusPx, pos.second - radiusPx,
                radiusPx * 2f, radiusPx * 2f,
                floatArrayOf(0f, 0f, 1f, 1f),
                color = Color.WHITE,
                alpha = 0.92f,
            )
            flushQuads(frameW, frameH, tex)
        }
    }

    private fun drawGrid(
        frameW: Int,
        frameH: Int,
        frameFov: Double,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        val stepH = if (frameFov > 100) 2.0 else if (frameFov > 45) 1.0 else 0.5
        val stepD = if (frameFov > 100) 30.0 else if (frameFov > 45) 15.0 else 10.0
        var h = 0.0
        while (h < 24.0) {
            val pts = ArrayList<Pair<Float, Float>>(96)
            var dec = -85.0
            while (dec <= 85.0) {
                val p = screen(h * 15.0, dec, frameW, frameH, scale, basis, lst, lat)
                if (p != null) pts.add(p)
                dec += 2.5
            }
            addPolyline(frameW, frameH, pts)
            h += stepH
        }
        var d = -80.0
        while (d <= 80.0) {
            val pts = ArrayList<Pair<Float, Float>>(200)
            var ra = 0.0
            while (ra <= 360.0) {
                val p = screen(ra, d, frameW, frameH, scale, basis, lst, lat)
                if (p != null) pts.add(p)
                ra += 2.0
            }
            addPolyline(frameW, frameH, pts)
            d += stepD
        }
        flushLines(frameW, frameH, 0x64A77848.toInt())
    }

    private fun drawConstellationBoundaries(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        for (e in SkyConstellation.edges) {
            val pts = ArrayList<Pair<Float, Float>>(12)
            // 最短赤经弧插值，修复跨越 RA=0°/360° 边界时拉出横穿全天长线的 bug
            val dRa = SkyMath.norm180(e.ra2 - e.ra1)
            for (i in 0..8) {
                val t = i / 8.0
                val ra = SkyMath.norm360(e.ra1 + dRa * t)
                val dec = e.dec1 + (e.dec2 - e.dec1) * t
                val p = screen(ra, dec, frameW, frameH, scale, basis, lst, lat) ?: continue
                pts.add(p)
            }
            addPolyline(frameW, frameH, pts)
        }
        flushLines(frameW, frameH, 0x3646A0B4.toInt())
    }

    private fun drawDsoEllipses(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        for (o in SkyCatalog.messier) {
            val size = dsoSizeArcmin[o.name] ?: continue
            if (size <= 0.0) continue
            val p = screen(o.ra, o.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
            val deg = min(size / 60.0, 12.0).toFloat()
            val rx = (scale * 2.0 * tan(Math.toRadians(deg / 2.0) / 2.0)).toFloat()
            if (rx < dp(4)) continue
            val ry = rx * 0.62f
            addEllipse(p.first, p.second, rx, ry, dsoAngleDeg[o.name] ?: 0.0)
        }
        flushLines(frameW, frameH, 0xAA69C7C6.toInt())
    }

    private fun drawStars(
        frameW: Int,
        frameH: Int,
        frameFov: Double,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
        out: ArrayList<Hit>,
    ) {
        val magLimit = when {
            frameFov > 100 -> 3.4
            frameFov > 60 -> 4.5
            frameFov > 30 -> 5.2
            else -> 6.2
        }
        val stars = if (sortedStars.isNotEmpty()) sortedStars else SkyCatalog.stars
        for (s in stars) {
            if (s.mag > magLimit) break
            val p = screen(s.ra, s.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
            val r = (2.4 - s.mag * 0.22).coerceIn(0.7, 2.6)
            val size = (r * density.toDouble() * 2.2).coerceAtLeast(2.6).toFloat()
            val warm = s.mag < 1.2
            val base = if (warm) 0xFFFFF8E8.toInt() else 0xFFD6E4F5.toInt()
            if (s.mag <= 1.6) {
                addPoint(p.first, p.second, size * 3.0f, withAlpha(base, 26))
                addPoint(p.first, p.second, size * 1.9f, withAlpha(base, 52))
            }
            addPoint(p.first, p.second, size, withAlpha(base, (255 * (0.95 - s.mag / 12.0)).coerceIn(90.0, 255.0).toInt()))
            if (s.mag <= 0.8) addPoint(p.first, p.second, size * 0.45f, 0xE8FFFFFF.toInt())
            if (p.first >= 0 && p.first <= frameW && p.second >= 0 && p.second <= frameH) {
                out.add(Hit(s, p.first, p.second))
            }
        }
        flushPoints(frameW, frameH)
    }

    private fun drawDeepSkyMarks(
        frameW: Int,
        frameH: Int,
        frameFov: Double,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
        out: ArrayList<Hit>,
    ) {
        val magLimit = if (frameFov <= 20) 12.0 else 10.0
        for (o in SkyCatalog.messier) {
            if (o.mag > magLimit) continue
            val p = screen(o.ra, o.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
            addPoint(p.first, p.second, dp(5).toFloat(), 0xFF7FD1C7.toInt())
            out.add(Hit(o, p.first, p.second))
        }
        if (frameFov <= 35) {
            for (o in SkyCatalog.ngc) {
                if (o.mag > 11.5) continue
                val p = screen(o.ra, o.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
                addPoint(p.first, p.second, dp(3).toFloat(), 0x99A6DCD4.toInt())
                out.add(Hit(o, p.first, p.second))
            }
        }
        flushPoints(frameW, frameH)
    }

    private fun solarRadiusPx(name: String): Float = when (name) {
        "太阳" -> dp(20).toFloat()
        "月亮" -> dp(17).toFloat()
        else -> dp(13).toFloat()
    }

    private fun drawSolarPoints(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
        bodies: List<SkyObj>,
        out: ArrayList<Hit>,
    ) {
        val colors = mapOf(
            "太阳" to 0xFFFFD35C.toInt(), "月亮" to 0xFFDDE6EF.toInt(),
            "水星" to 0xFFB8B0A4.toInt(), "金星" to 0xFFFFE7B0.toInt(),
            "火星" to 0xFFFF9A72.toInt(), "木星" to 0xFFFFD9A8.toInt(),
            "土星" to 0xFFE8D39A.toInt(), "天王星" to 0xFFBDE9EC.toInt(),
            "海王星" to 0xFF8FA8FF.toInt()
        )
        for (b in bodies) {
            val p = screen(b.ra, b.dec, frameW, frameH, scale, basis, lst, lat, allowBelow = true) ?: continue
            val size = solarRadiusPx(b.name)
            val c = colors[b.name] ?: 0xFFFFFFFF.toInt()
            addPoint(p.first, p.second, size * 2.4f, withAlpha(c, 30))
            addPoint(p.first, p.second, size * 1.35f, withAlpha(c, 96))
            addPoint(p.first, p.second, size, c)
            out.add(Hit(b, p.first, p.second))
        }
        flushPoints(frameW, frameH)
    }

    /**
     * 所有文字标签统一在单次 DrawCall 中合批完成（Stellarium 式优先级避让 + 平滑 FOV 淡入淡出）：
     * 1. 方位字（北/东/南/西）
     * 2. 太阳系天体（黄色常显）
     * 3. 亮星（按星等严格排序，避免移动时标签闪跳）
     * 4. 梅西耶深空（FOV 缩小时平滑淡入）
     * 5. 星座名（广角时淡显）
     */
    private fun drawAllLabelsBatched(
        frameW: Int,
        frameH: Int,
        frameFov: Double,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
        solarBodies: List<SkyObj>,
    ) {
        if (labelRects.isEmpty()) return
        val isLand = frameW > frameH
        val topSafe = if (isLand) dp(50).toFloat() else dp(64).toFloat()
        val botSafe = if (isLand) dp(36).toFloat() else dp(104).toFloat()
        val rightSafe = if (isLand) dp(78).toFloat() else dp(8).toFloat()
        val placed = ArrayList<FloatArray>(180)
        placed.add(floatArrayOf(0f, 0f, frameW.toFloat(), topSafe))
        placed.add(floatArrayOf(0f, frameH - botSafe, frameW.toFloat(), frameH.toFloat()))
        if (isLand) {
            placed.add(floatArrayOf(frameW - rightSafe, 0f, frameW.toFloat(), frameH.toFloat()))
        }

        // 1. 东南西北（锚定真实地平方位点）
        val dirs = arrayOf(
            Triple("北", 0.0, 0xFFFF8A7A.toInt()),
            Triple("东", 90.0, 0xFFFF8A7A.toInt()),
            Triple("南", 180.0, 0xFFFF8A7A.toInt()),
            Triple("西", 270.0, 0xFFFF8A7A.toInt())
        )
        for ((label, azDeg, color) in dirs) {
            val r = labelRects[label] ?: continue
            val p = screenAltAz(1.0, azDeg, frameW, frameH, scale, basis) ?: continue
            val x = p.first - r[4] / 2f
            val y = p.second - r[5] / 2f
            if (x + r[4] < -dp(12) || x > frameW + dp(12) || y + r[5] < dp(20) || y > frameH + dp(12)) continue
            addColoredQuad(x, y, r[4], r[5], r, color, 0.96f)
            placed.add(floatArrayOf(x - dp(4), y - dp(4), x + r[4] + dp(4), y + r[5] + dp(4)))
        }

        // 2. 太阳系天体常显
        val yellow = 0xFFFFD35C.toInt()
        for (b in solarBodies) {
            val r = labelRects[b.name] ?: continue
            val p = screen(b.ra, b.dec, frameW, frameH, scale, basis, lst, lat, allowBelow = true) ?: continue
            val off = solarRadiusPx(b.name) * 0.7f
            var x = p.first + off
            if (x + r[4] > frameW - rightSafe) x = p.first - off - r[4]
            val y = p.second - r[5] / 2f
            if (x < dp(4) || x + r[4] > frameW - dp(4) || y < topSafe || y + r[5] > frameH - botSafe) continue
            addColoredQuad(x, y, r[4], r[5], r, yellow, 0.98f)
            placed.add(floatArrayOf(x - dp(3), y - dp(2), x + r[4] + dp(3), y + r[5] + dp(2)))
        }

        fun tryLabel(
            text: String,
            x: Float,
            y: Float,
            color: Int,
            alpha: Float,
            scaleLbl: Float = 1f,
        ) {
            if (alpha <= 0.04f) return
            val r = labelRects[text] ?: return
            val w = r[4] * scaleLbl
            val h = r[5] * scaleLbl
            // 优先固定在右上方，只有碰撞时才顺次尝试其余象限，最大程度减少移动时抖动
            val offs = arrayOf(
                floatArrayOf(6f, -h * 0.55f),
                floatArrayOf(6f, 4f),
                floatArrayOf(-w - 6f, -h * 0.55f),
                floatArrayOf(-w - 6f, 4f),
            )
            for (o in offs) {
                val lx = x + o[0]
                val ly = y + o[1]
                if (lx < dp(6) || lx + w > frameW - rightSafe || ly < topSafe || ly + h > frameH - botSafe) continue
                val rect = floatArrayOf(lx - dp(3), ly - dp(2), lx + w + dp(3), ly + h + dp(2))
                if (placed.any { rect[0] < it[2] && rect[2] > it[0] && rect[1] < it[3] && rect[3] > it[1] }) continue
                placed.add(rect)
                addColoredQuad(lx, ly, w, h, r, color, alpha)
                return
            }
        }

        // 3. 恒星名称（连续随 FOV 淡入淡出）
        val lblLimit = when {
            frameFov > 95 -> 1.8
            frameFov > 55 -> 2.6
            frameFov > 32 -> 3.8
            else -> 5.2
        }
        val stars = if (sortedStars.isNotEmpty()) sortedStars else SkyCatalog.stars
        for (s in stars) {
            if (s.mag > lblLimit) break
            val p = screen(s.ra, s.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
            val isBright = s.mag <= 1.6
            val fade = ((lblLimit - s.mag) / 0.7).coerceIn(0.0, 1.0).toFloat()
            tryLabel(
                text = s.name,
                x = p.first,
                y = p.second,
                color = if (isBright) 0xFFE6EDF7.toInt() else 0xFF9AABC2.toInt(),
                alpha = (if (isBright) 0.96f else 0.80f) * fade,
                scaleLbl = if (isBright) 1.0f else 0.88f,
            )
        }

        // 4. 梅西耶深空（FOV 65°→45° 平滑淡入）
        if (frameFov < 65.0) {
            val dsoFade = ((65.0 - frameFov) / 18.0).coerceIn(0.0, 1.0).toFloat()
            for (o in SkyCatalog.messier) {
                val p = screen(o.ra, o.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
                tryLabel(o.name, p.first, p.second, 0xFF7AD6C8.toInt(), alpha = 0.88f * dsoFade, scaleLbl = 0.92f)
            }
        }

        // 5. 星座名（FOV 18°→32° 平滑淡入）
        if (frameFov > 18.0) {
            val constFade = ((frameFov - 18.0) / 14.0).coerceIn(0.0, 1.0).toFloat()
            for (c in SkyConstellation.centers) {
                val p = screen(c.ra, c.dec, frameW, frameH, scale, basis, lst, lat) ?: continue
                tryLabel(c.zh, p.first, p.second, 0xFF7F93AD.toInt(), alpha = 0.56f * constFade, scaleLbl = 0.86f)
            }
        }

        // 6. 已选目标强制确保有标签
        selected?.let { sel ->
            val p = screen(sel.ra, sel.dec, frameW, frameH, scale, basis, lst, lat, allowBelow = true)
            if (p != null) {
                tryLabel(sel.name, p.first, p.second, 0xFFFFD478.toInt(), alpha = 0.98f, scaleLbl = 1.0f)
            }
        }

        // 一次性提交整帧全部文字标签！
        flushQuads(frameW, frameH, texLabel)
    }

    /**
     * 赤道仪已连接时，在天球上绘制当前望远镜指向准星。
     *
     * 样式参考用户提供的准星图：
     *  - 红色：外圆 + 四向长十字臂 + 中心横向椭圆（机械/指向轮廓）
     *  - 蓝色：3×3 采样节点网格（外框 + 中线 + 8 个小圆点）
     * 分两批 flush，红色作为主体、蓝色节点覆盖其上。
     */
    private fun drawMountReticle(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        val mRa = mountRa
        val mDec = mountDec
        if (!mRa.isFinite() || !mDec.isFinite()) return
        val p = screen(mRa, mDec, frameW, frameH, scale, basis, lst, lat, allowBelow = true) ?: return
        val cx = p.first
        val cy = p.second
        val rOuter = dp(14).toFloat()
        val arm = dp(9).toFloat()

        // --- 红色主体：外圆、十字长臂、中心椭圆 ---
        addCircle(cx, cy, rOuter, steps = 48)
        addLine(cx - rOuter - arm, cy, cx + rOuter + arm, cy)
        addLine(cx, cy - rOuter - arm, cx, cy + rOuter + arm)
        addEllipse(cx, cy, rOuter * 0.52f, rOuter * 0.31f, angleDeg = 0.0, steps = 40)
        flushLines(frameW, frameH, 0xFFFF4136.toInt())

        // --- 蓝色采样网格：外框 + 中线 + 8 个节点圆点 ---
        val hx = rOuter * 0.46f
        val hy = rOuter * 0.34f
        addLine(cx - hx, cy - hy, cx + hx, cy - hy)
        addLine(cx + hx, cy - hy, cx + hx, cy + hy)
        addLine(cx + hx, cy + hy, cx - hx, cy + hy)
        addLine(cx - hx, cy + hy, cx - hx, cy - hy)
        addLine(cx - hx, cy, cx + hx, cy)
        addLine(cx, cy - hy, cx, cy + hy)
        val nodeR = (dp(2) * 0.85f)
        for (sx in -1..1) {
            for (sy in -1..1) {
                if (sx == 0 && sy == 0) continue
                addCircle(cx + sx * hx, cy + sy * hy, nodeR, steps = 10)
            }
        }
        flushLines(frameW, frameH, 0xFF64C8FA.toInt())
    }

    private fun drawSelection(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
        lst: Double,
        lat: Double,
    ) {
        val o = selected ?: return
        val p = screen(o.ra, o.dec, frameW, frameH, scale, basis, lst, lat, allowBelow = true) ?: return
        addCircle(p.first, p.second, dp(15).toFloat())
        addCircle(p.first, p.second, dp(10).toFloat())
        flushLines(frameW, frameH, 0xFFFFC45A.toInt())
    }

    private fun drawHorizon(
        frameW: Int,
        frameH: Int,
        scale: Double,
        basis: SkyMath.CameraBasis,
    ) {
        val pts = ArrayList<Pair<Float, Float>>(180)
        var az = 0.0
        while (az <= 360.0) {
            val p = screenAltAz(0.0, az, frameW, frameH, scale, basis)
            if (p != null) pts.add(p)
            az += 3.0
        }
        addPolyline(frameW, frameH, pts)
        flushLines(frameW, frameH, 0x885FA8C8.toInt())
    }

    private fun drawCenterCross(frameW: Int, frameH: Int) {
        val cx = frameW / 2f
        val cy = frameH / 2f
        val r = dp(8).toFloat()
        addLine(cx - r, cy, cx - dp(3), cy)
        addLine(cx + dp(3), cy, cx + r, cy)
        addLine(cx, cy - r, cx, cy - dp(3))
        addLine(cx, cy + dp(3), cx, cy + r)
        flushLines(frameW, frameH, 0xAAE8EDF3.toInt())
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    // ================================================================ 触控（球面跟手 + 惯性滑动）

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDet.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                downX = e.x; downY = e.y
                lastTouchX = e.x; lastTouchY = e.y
                lastMoveNs = System.nanoTime()
                downTime = System.currentTimeMillis()
                dragging = false
                touching = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                dragging = true
                stopFling()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val keep = if (e.actionIndex == 0) 1 else 0
                if (keep < e.pointerCount) {
                    lastTouchX = e.getX(keep)
                    lastTouchY = e.getY(keep)
                    lastMoveNs = System.nanoTime()
                }
                dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaleDet.isInProgress || e.pointerCount > 1) return true
                if (isFollowMode()) {
                    lastTouchX = e.x; lastTouchY = e.y
                    return true
                }
                val dx = e.x - lastTouchX
                val dy = e.y - lastTouchY
                if (abs(dx) > dp(2) || abs(dy) > dp(2)) dragging = true

                // 若刚刚退出 AR 仍在滚转回正中，先把屏幕手势增量旋回地平系，确保拖动方向 100% 符合画面视觉
                val rollR = Math.toRadians(rollDeg)
                val cr = cos(rollR)
                val sr = sin(rollR)
                val effDx = dx * cr - dy * sr
                val effDy = dx * sr + dy * cr

                val scale = SkyMath.planeScale(vw, vh, fovDeg)
                val dpp = 57.29577951308232 / scale
                // 按球面 cos(alt) 补偿方位角灵敏度，高仰角区域拖动同样精准跟手
                val cosAlt = cos(Math.toRadians(centerAlt)).coerceAtLeast(0.18)
                val dAz = -effDx * dpp / cosAlt
                val dAlt = effDy * dpp

                centerAz = SkyMath.norm360(centerAz + dAz)
                centerAlt = (centerAlt + dAlt).coerceIn(-35.0, 89.5)

                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastMoveNs) / 1_000_000_000.0).coerceIn(0.004, 0.1)
                val instVelAz = (dAz / dt).coerceIn(-320.0, 320.0)
                val instVelAlt = (dAlt / dt).coerceIn(-220.0, 220.0)
                flingVelAz = flingVelAz * 0.65 + instVelAz * 0.35
                flingVelAlt = flingVelAlt * 0.65 + instVelAlt * 0.35

                lastTouchX = e.x; lastTouchY = e.y
                lastMoveNs = nowNs
                requestRender()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDrag = dragging
                dragging = false
                touching = false
                if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                    stopFling()
                    requestRender()
                    return true
                }
                val now = System.currentTimeMillis()
                if (!wasDrag && now - downTime < 260 &&
                    hypot(e.x - downX, e.y - downY) < dp(10)
                ) {
                    stopFling()
                    if (now - lastTapUp < 320) {
                        onDoubleTap?.invoke()
                        lastTapUp = 0L
                    } else {
                        lastTapUp = now
                        onSelect?.invoke(pick(e.x, e.y))
                    }
                } else if (wasDrag && !isFollowMode() && !scaleDet.isInProgress) {
                    val sinceLastMoveMs = (System.nanoTime() - lastMoveNs) / 1_000_000L
                    if (sinceLastMoveMs < 90L && hypot(flingVelAz, flingVelAlt) > 10.0) {
                        flingActive = true
                        flingLastNs = System.nanoTime()
                        removeCallbacks(animTick)
                        postOnAnimation(animTick)
                    } else {
                        stopFling()
                    }
                }
                requestRender()
            }
        }
        return true
    }

    private fun zoomAt(fx: Float, fy: Float, factor: Float) {
        val oldFov = fovDeg
        val maxFov = SkyMath.maxFovDeg(vw, vh)
        val newFov = (oldFov / factor).coerceIn(4.0, maxFov)
        if (newFov == oldFov) return
        if (isFollowMode() || arBasis != null) {
            // AR 跟随模式下保持指向锚定屏幕中心，仅平滑缩放视场
            fovDeg = newFov
            requestRender()
            return
        }
        val px = fx - vw / 2.0
        val py = vh / 2.0 - fy
        val (a, z) = SkyMath.zoomCenterAnchor(px, py, vw, vh, oldFov, newFov, centerAlt, centerAz)
        fovDeg = newFov
        centerAlt = a.coerceIn(-35.0, 89.5)
        centerAz = z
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
varying vec3 vE;
varying vec3 vG;
varying float vAlt;
void main() {
    vec2 p = vec2(aPos.x * uRes.x * 0.5, aPos.y * uRes.y * 0.5) / uScale;
    float r2 = dot(p, p);
    float inv = 1.0 / (1.0 + r2 * 0.25);
    float cs = (1.0 - r2 * 0.25) * inv;
    vec3 q = cs * uZ + inv * (p.y * uU + p.x * uR);
    vAlt = q.z;
    float aa = q.z * uCL - q.y * uSL;
    vec3 e = normalize(vec3(aa * uCT - q.x * uST, aa * uST + q.x * uCT, q.z * uSL + q.y * uCL));
    vE = e;
    vG = vec3(dot(e, uGX), dot(e, uGY), dot(e, uGZ));
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        const val BG_FRAG = """
precision highp float;
uniform vec2 uRes;
uniform sampler2D uMW;
uniform sampler2D uNeb;
uniform sampler2D uDSS;
uniform float uShow;
uniform float uUseDSS;
varying vec3 vE;
varying vec3 vG;
varying float vAlt;
void main() {
    vec3 col = mix(vec3(0.047, 0.086, 0.129), vec3(0.014, 0.024, 0.044), clamp(vAlt * 1.4 + 0.15, 0.0, 1.0));
    if (uShow > 0.5) {
        vec3 g = normalize(vG);
        float l = atan(g.y, g.x);
        float b = asin(clamp(g.z, -1.0, 1.0));
        vec2 uv = vec2(fract((degrees(l) + 180.0) / 360.0), clamp((90.0 - degrees(b)) / 180.0, 0.001, 0.999));
        vec4 neb = texture2D(uNeb, uv);
        vec3 mw = texture2D(uMW, uv).rgb;
        float lum = (mw.r + mw.g + mw.b) / 3.0;
        float a = clamp((lum + neb.a) * 3.0, 0.0, 1.0);
        col = mix(col, mw + neb.rgb * neb.a, a);
    }
    if (uUseDSS > 0.5) {
        vec3 e = normalize(vE);
        float ra = degrees(atan(e.y, e.x));
        if (ra < 0.0) ra += 360.0;
        float dec = degrees(asin(clamp(e.z, -1.0, 1.0)));
        vec2 uvD = vec2(fract(ra / 360.0), clamp((90.0 - dec) / 180.0, 0.001, 0.999));
        vec3 dss = texture2D(uDSS, uvD).rgb;
        float hi = max(max(dss.r, dss.g), dss.b);
        float a = smoothstep(0.03, 0.24, hi);
        col = max(col, clamp(dss * 1.9, 0.0, 1.0) * a);
    }
    // 地平线以下做柔和的地面遮暗（类似 Stellarium 氛围），旋转或 AR 举机时地平朝向一目了然
    float below = smoothstep(0.008, -0.025, vAlt);
    vec3 ground = vec3(0.018, 0.028, 0.042);
    col = mix(col, mix(col * 0.28, ground, 0.72), below);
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
attribute vec4 aColor;
uniform vec2 uRes;
varying vec2 vUv;
varying vec4 vColor;
void main() {
    vec2 ndc = vec2(aPos.x / uRes.x * 2.0 - 1.0, 1.0 - aPos.y / uRes.y * 2.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
    vUv = aUv;
    vColor = aColor;
}
"""

        const val TEX_FRAG = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vUv;
varying vec4 vColor;
void main() {
    gl_FragColor = texture2D(uTex, vUv) * vColor;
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
