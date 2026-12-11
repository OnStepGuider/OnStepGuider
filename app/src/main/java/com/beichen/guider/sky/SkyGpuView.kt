package com.beichen.guider.sky

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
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
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * GPU 星图背景层（仿虚拟天文馆的做法）：整片天的「银河 + 星云」不再是 CPU 逐像素反投影出来的低分辨率位图，
 * 而是一个全屏四边形 + 片元着色器里做球极投影反算、按银道坐标采样两张全天纹理。
 *
 * 结果：拖动/缩放只改几个 uniform，贴图是全屏分辨率的、跟手指零延迟，也不再需要粗缓冲/平移补偿那套补丁。
 *
 * 放在 SkyView 下面（同一 FrameLayout 的第一个子 View），SkyView 保持透明只画星点/网格/地平线/标签。
 */
class SkyGpuView(ctx: Context, private val mwAsset: String = "sky/milkyway.jpg") :
    TextureView(ctx), TextureView.SurfaceTextureListener {

    // ---- 场景参数：主线程写、渲染线程读 ----
    @Volatile var alt = 0.0
    @Volatile var az = 0.0
    @Volatile var fov = 90.0
    @Volatile var lstHours = 0.0
    @Volatile var latDeg = 0.0
    @Volatile var showMilkyWay = true
    /** DSS 真实深空底图（赤道坐标）：作为细节层叠加在银河之上，不再互斥 */
    @Volatile var useDss = true
    /** 手指拖动中：着色器跳过高成本的星云层，DSS 走低 mip，先保证跟手 */
    @Volatile var fastMode = false

    /** 第一帧真的画上去了 —— 主线程据此关掉 CPU 那条老路 */
    @Volatile var ready = false
        private set
    var onReady: (() -> Unit)? = null
    /** 掉线（surface 被销毁 / 初始化失败）→ 主线程把 GPU 关掉，让 Canvas 那条兜底路接手 */
    var onLost: (() -> Unit)? = null

    private val pending = AtomicBoolean(false)
    /** 渲染期间又来了新请求 → 只再排一帧用最新参数，不排队旧帧 */
    @Volatile private var rerender = false
    /** 参数没变就不重画，避免 Canvas 里 unrelated 的 invalidate 白白让 GPU 跑满屏 */
    @Volatile private var lastSig = ""
    private val thread = HandlerThread("sky-gpu").apply { start() }
    private val handler = Handler(thread.looper)

    private var dpy: EGLDisplay? = null
    private var ctxEgl: EGLContext? = null
    private var surfEgl: EGLSurface? = null

    private var prog = 0
    private var aPos = 0
    private val uni = HashMap<String, Int>()
    private var texMw = 0
    private var texNeb = 0
    private var texDss = 0
    /** 银河 + DSS 细节预合成图（同为银道坐标），拖动时用一张图代替两套投影 */
    private var texMwDss = 0
    private var quad: FloatBuffer? = null
    /** 细分四边形：顶点里算反投影，片元里只做纹理采样，省掉每像素的矩阵/三角反算 */
    private var vertexCount = 6
    private var vw = 1
    private var vh = 1

    init {
        surfaceTextureListener = this
        isOpaque = true
    }

    /** 主线程每帧调一次；参数没变直接返回，变了也只排一帧最新的 */
    fun requestRender() {
        if (!ready) return
        val sig = "$vw/$vh/${(alt * 100).toInt()}/${(az * 100).toInt()}/$fov/${(lstHours * 1000).toInt()}/$latDeg/$showMilkyWay/$useDss/$fastMode"
        if (sig == lastSig && !rerender) return
        lastSig = sig
        rerender = true
        if (pending.compareAndSet(false, true)) {
            handler.post {
                rerender = false
                drawOnce()
                pending.set(false)
                // 渲染期间参数又变了：只补一帧最新的，不把旧参数堆进队列
                if (rerender) requestRender()
            }
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        vw = width
        vh = height
        surface.setDefaultBufferSize(width, height)
        handler.post {
            try {
                initGl(surface)
                drawOnce()
            } catch (t: Throwable) {
                Log.w("SkyGpu", "GPU 初始化失败，回退到 CPU 贴图: $t")
                release()
                post { onLost?.invoke() }
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        vw = width
        vh = height
        surface.setDefaultBufferSize(width, height)
        lastSig = ""
        if (ready) requestRender()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        handler.post { release() }
        ready = false
        lastSig = ""
        post { onLost?.invoke() }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    // ---------------- EGL ----------------

    private fun initGl(st: SurfaceTexture) {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(d != EGL14.EGL_NO_DISPLAY) { "no display" }
        val ver = IntArray(2)
        check(EGL14.eglInitialize(d, ver, 0, ver, 1)) { "eglInitialize" }
        val cfgAttr = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(d, cfgAttr, 0, cfgs, 0, 1, n, 0) && n[0] > 0) { "no config" }
        val cfg = cfgs[0]!!
        val c = EGL14.eglCreateContext(
            d, cfg, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(c != null && c != EGL14.EGL_NO_CONTEXT) { "no context" }
        val s = EGL14.eglCreateWindowSurface(d, cfg, st, intArrayOf(EGL14.EGL_NONE), 0)
        check(s != null && s != EGL14.EGL_NO_SURFACE) { "no window surface" }
        check(EGL14.eglMakeCurrent(d, s, s, c)) { "makeCurrent" }
        dpy = d; ctxEgl = c; surfEgl = s

        prog = buildProgram(VERT, FRAG)
        aPos = GLES20.glGetAttribLocation(prog, "aPos")
        for (name in arrayOf(
            "uRes", "uScale", "uZ", "uU", "uR", "uCL", "uSL", "uCT", "uST",
            "uGX", "uGY", "uGZ", "uRefL", "uMW", "uNeb", "uDSS", "uMWDSS", "uShow", "uUseDSS", "uFast"
        )) uni[name] = GLES20.glGetUniformLocation(prog, name)

        // 48×27 个格子：顶点着色器算球极反算，片元里只插值 + 采样。
        // 格子够密，宽视场下插值误差也看不出来；拖动时每帧少算几百万次三角函数。
        val gx = 48
        val gy = 27
        vertexCount = gx * gy * 6
        val verts = FloatArray(vertexCount * 2)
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
        quad = f

        texMw = loadAssetTex(mwAsset)
        texNeb = loadNebTexture()
        try { texDss = loadAssetTex("sky/dss_allsky.jpg") } catch (t: Throwable) { texDss = 0 }
        try { texMwDss = loadAssetTex("sky/milkyway_dss.jpg") } catch (t: Throwable) { texMwDss = 0 }
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(s)
                GLES20.glDeleteShader(s)
                throw IllegalStateException("shader: $log")
            }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("link: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun newTex(): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        // 各向异性过滤：球极投影边缘横向拉伸很厉害，没有它边缘会糊成一坨（有扩展就开，开到 8x）
        try {
            val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: ""
            if (ext.contains("GL_EXT_texture_filter_anisotropic")) {
                val max = FloatArray(1)
                GLES20.glGetFloatv(0x84FF, max, 0)
                GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, 0x84FE, kotlin.math.min(8f, max[0]))
            }
        } catch (e: Throwable) {
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        // 银经方向首尾相接，横向 REPEAT；纵向到极点就停
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun loadAssetTex(asset: String): Int {
        val bmp = context.assets.open(asset).use { BitmapFactory.decodeStream(it) }
            ?: throw IllegalStateException("asset $asset 读不出来")
        val t = newTex()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bmp.recycle()
        return t
    }

    private fun loadNebTexture(): Int {
        val px = SkyNebula.pixels()
        val bmp = Bitmap.createBitmap(px, SkyNebula.W, SkyNebula.H, Bitmap.Config.ARGB_8888)
        val t = newTex()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bmp.recycle()
        return t
    }

    // ---------------- 每帧 ----------------

    private fun drawOnce() {
        val d = dpy ?: return
        val s = surfEgl ?: return
        if (!EGL14.eglMakeCurrent(d, s, s, ctxEgl)) return

        GLES20.glViewport(0, 0, vw, vh)
        GLES20.glClearColor(0.016f, 0.027f, 0.047f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val scale = SkyMath.planeScale(vw, vh, fov)
        val aRad = Math.toRadians(alt)
        val zRad = Math.toRadians(az)
        val zx = cos(aRad) * sin(zRad); val zy = cos(aRad) * cos(zRad); val zz = sin(aRad)
        val ux = -sin(aRad) * sin(zRad); val uy = -sin(aRad) * cos(zRad); val uz = cos(aRad)
        val rx = cos(zRad); val ry = -sin(zRad)
        val cL = cos(Math.toRadians(latDeg)); val sL = sin(Math.toRadians(latDeg))
        val lstR = Math.toRadians(lstHours * 15.0)
        val cT = cos(lstR); val sT = sin(lstR)
        val gcx = cos(Math.toRadians(SkyMath.GAL_CENTER_DEC)) * cos(Math.toRadians(SkyMath.GAL_CENTER_RA))
        val gcy = cos(Math.toRadians(SkyMath.GAL_CENTER_DEC)) * sin(Math.toRadians(SkyMath.GAL_CENTER_RA))
        val gcz = sin(Math.toRadians(SkyMath.GAL_CENTER_DEC))
        val gpz0 = cos(Math.toRadians(SkyMath.GAL_POLE_DEC)) * cos(Math.toRadians(SkyMath.GAL_POLE_RA))
        val gpz1 = cos(Math.toRadians(SkyMath.GAL_POLE_DEC)) * sin(Math.toRadians(SkyMath.GAL_POLE_RA))
        val gpz2 = sin(Math.toRadians(SkyMath.GAL_POLE_DEC))
        val gy0 = gpz1 * gcz - gpz2 * gcy
        val gy1 = gpz2 * gcx - gpz0 * gcz
        val gy2 = gpz0 * gcy - gpz1 * gcx

        // 视场中心的银经：顶点着色器用它把 UV 展开到 ±180° 接缝之外，
        // 这样插值不会跨接缝跳回 0，拖动路径就能完全不靠逐像素 atan/asin。
        val caa = zz * cL - zy * sL
        val cex = caa * cT - zx * sT
        val cey = caa * sT + zx * cT
        val cez = zz * sL + zy * cL
        val refL = atan2(
            cex * gy0 + cey * gy1 + cez * gy2,
            cex * gcx + cey * gcy + cez * gcz
        )

        GLES20.glUseProgram(prog)
        GLES20.glUniform2f(uni["uRes"]!!, vw.toFloat(), vh.toFloat())
        GLES20.glUniform1f(uni["uScale"]!!, scale.toFloat())
        GLES20.glUniform3f(uni["uZ"]!!, zx.toFloat(), zy.toFloat(), zz.toFloat())
        GLES20.glUniform3f(uni["uU"]!!, ux.toFloat(), uy.toFloat(), uz.toFloat())
        GLES20.glUniform3f(uni["uR"]!!, rx.toFloat(), ry.toFloat(), 0f)
        GLES20.glUniform1f(uni["uCL"]!!, cL.toFloat())
        GLES20.glUniform1f(uni["uSL"]!!, sL.toFloat())
        GLES20.glUniform1f(uni["uCT"]!!, cT.toFloat())
        GLES20.glUniform1f(uni["uST"]!!, sT.toFloat())
        GLES20.glUniform3f(uni["uGX"]!!, gcx.toFloat(), gcy.toFloat(), gcz.toFloat())
        GLES20.glUniform3f(uni["uGY"]!!, gy0.toFloat(), gy1.toFloat(), gy2.toFloat())
        GLES20.glUniform3f(uni["uGZ"]!!, gpz0.toFloat(), gpz1.toFloat(), gpz2.toFloat())
        GLES20.glUniform1f(uni["uRefL"]!!, refL.toFloat())
        GLES20.glUniform1f(uni["uShow"]!!, if (showMilkyWay) 1f else 0f)
        val dssOn = useDss && texDss != 0
        GLES20.glUniform1f(uni["uUseDSS"]!!, if (dssOn) 1f else 0f)
        GLES20.glUniform1f(uni["uFast"]!!, if (fastMode) 1f else 0f)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texMw)
        GLES20.glUniform1i(uni["uMW"]!!, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texNeb)
        GLES20.glUniform1i(uni["uNeb"]!!, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texDss)
        GLES20.glUniform1i(uni["uDSS"]!!, 2)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texMwDss)
        GLES20.glUniform1i(uni["uMWDSS"]!!, 3)

        val buf = quad!!
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)
        GLES20.glDisableVertexAttribArray(aPos)

        EGL14.eglSwapBuffers(d, s)
        if (!ready) {
            ready = true
            handler.post { onReady?.invoke() }
        }
    }

    private fun release() {
        try {
            GLES20.glDeleteProgram(prog)
            val t = intArrayOf(texMw, texNeb, texDss, texMwDss)
            GLES20.glDeleteTextures(4, t, 0)
        } catch (t: Throwable) {
            // 忽略：context 可能已经没了
        }
        prog = 0; texMw = 0; texNeb = 0; texDss = 0; texMwDss = 0
        val d = dpy
        val s = surfEgl
        val c = ctxEgl
        if (d != null) {
            EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (s != null) EGL14.eglDestroySurface(d, s)
            if (c != null) EGL14.eglDestroyContext(d, c)
            EGL14.eglTerminate(d)
        }
        dpy = null; surfEgl = null; ctxEgl = null
        ready = false
    }

    companion object {
        /**
         * 反投影放到顶点着色器：48×27 个格子插值出来的方向，在窄视场下误差远小于一个像素，
         * 宽视场下也看不出折线；换来的是每像素少掉 stereographic 反算和 6 次矩阵乘。
         */
        private const val VERT = """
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
    // 拖动快路径：在顶点里就把银道 UV 算好，并按中心银经展开，避开 ±180° 接缝。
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

        /**
         * 银河和 DSS 是两张独立图层：银河提供平滑大尺度底光，DSS 只贡献星点/星云高频细节。
         * 两者叠加显示，打开 DSS 不会再把银河关掉。
         */
        private const val FRAG = """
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
        // 拖动时 DSS 细节已经预合成到银道图里，只采样一张纹理；
        // 停手后再走下面的双图层路径，保证 DSS/银河可以独立开关。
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
        // dss_allsky.jpg 是 Stellarium DSS 巡天的真实影像（含 M31/M42 等完整星系/星云形态）。
        // 不再做 +0.5 的 LOD bias（那会让影像发虚）；低阈值让暗的星系盘面也能显示。
        vec3 dss = texture2D(uDSS, uvD).rgb;
        float hi = max(max(dss.r, dss.g), dss.b);
        float a = smoothstep(0.03, 0.24, hi);
        col = max(col, clamp(dss * 1.9, 0.0, 1.0) * a);
    }

    gl_FragColor = vec4(col, 1.0);
}
"""
    }
}
