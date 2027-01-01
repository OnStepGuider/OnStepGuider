package com.beichen.guider.demo

import android.graphics.Bitmap
import com.beichen.guider.camera.FrameGate
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.focus.FocusReading
import com.beichen.guider.focus.FocusSubject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 演示模式：没有相机、没有赤道仪，也能把整套导星跑一遍。
 *
 * 两件事拼在一起：
 *  1. 造画面 —— 合成一张 640×480 的星场（Y 平面直接当灰度图），按 4fps 塞进 [FrameHub]，
 *     和 UVC 那条路走的是同一个入口，所以检星、星点图、散点图、误差曲线全部是真实代码在跑。
 *  2. 假赤道仪 —— 接 [handle] 的 :MG/:Q/:GX90 等命令，按「当前导星速率 × 脉冲毫秒」把星点整体挪开，
 *     和真机一样是「打脉冲 → 星点位移」。校准、导星、限长、算法全部照原样工作。
 *
 * 星点位置 = 基准位置 + 赤道仪指向误差 + 赤经漂移/周期误差 + 视宁度噪声，
 * 所以导星曲线不会是一条死线：不修就一直往上爬，修了就压回去。
 */
object DemoHarness {

    const val W = 640
    const val H = 480

    /** 背景与噪声（灰度），和真实相机的暗场量级接近 */
    private const val BG = 26.0
    private const val NOISE = 3.0

    /** 演示赤道仪的 GOTO 基准：100% 档时 5.6 °/s，对应步幅 893 us/step */
    private const val SIM_BASE_RATE_DEG_SEC = 5.6
    private const val SIM_BASE_US_PER_STEP = 893.0

    /**
     * 赤经跟踪残差（px/s）：**不导星时**星点会慢慢往西飘，导星把它压住。
     * 0.015px/s ≈ 0.058″/s ≈ 3.5″/min —— 一台没调好的赤道仪的真实量级。
     * （之前写的 0.12px/s = 27.8″/min，比手推赤道仪还离谱：演示里看着像「星点跟着赤道仪
     *   一起转着跑」，导星 RMS 也永远压在 2″ 下不来。）
     */
    private var driftX = 0.015

    /** 模拟蜗轮周期误差：振幅 px、周期秒（0.45px ≈ 1.7″ 峰值，60s 一个周期，接近普通蜗轮） */
    private var peAmp = 0.45
    private var pePeriodSec = 60.0

    private data class Src(val x: Double, val y: Double, val peak: Double, val sigma: Double)

    /** 基准星场（640×480，亮度是相对背景的峰值） */
    private val sources = arrayOf(
        Src(320.0, 240.0, 150.0, 2.2),
        Src(205.0, 150.0, 122.0, 2.0),
        Src(452.0, 186.0, 105.0, 2.3),
        Src(148.0, 330.0, 112.0, 1.9),
        Src(498.0, 352.0, 96.0, 2.4),
        Src(262.0, 402.0, 86.0, 2.1),
        Src(398.0, 78.0, 92.0, 2.2),
        Src(92.0, 246.0, 88.0, 2.0),
        Src(560.0, 242.0, 90.0, 2.5),
        Src(332.0, 118.0, 78.0, 2.0),
        Src(430.0, 306.0, 74.0, 2.3),
        Src(126.0, 84.0, 68.0, 2.1),
    )

    // ---------------------------------------------------------------- 假赤道仪

    /** 当前指向误差（px，图像坐标系：+x 东、+y 南） */
    @Volatile
    private var offX = 0.0
    @Volatile
    private var offY = 0.0

    /** 1 毫秒脉冲让星点走多少像素，由 MainActivity 按 prefs 算好塞进来 */
    @Volatile
    private var pxPerMs = 0.00097

    /** 导星速率（倍恒星时），:GX90 就回这个 */
    @Volatile
    private var rateX = 0.25

    /** 模拟赤道仪的跟踪开关与速率：:Td# 关、:Te# 开、:TQ/:TL/:TS/:TK 切速率，:GU# 里同步回报 */
    @Volatile
    private var simTracking = true

    @Volatile
    private var simRateChar = ""

    /** 演示里记住的中天自动翻转状态 */
    @Volatile
    private var simAutoFlip = true

    @Volatile internal var simFocus = 10_000
        private set

    /** 模拟相机从模拟电机的实际状态生成读数。即使调焦指令没有生效，也不会生成理想曲线。 */
    internal fun focusReading(subject: FocusSubject): FocusReading = when (subject) {
        FocusSubject.STARS -> FocusReading(kotlin.math.hypot(1.5, (simFocus - 10025) / 55.0), 18)
        FocusSubject.OBJECT -> FocusReading(60 / kotlin.math.hypot(1.0, (simFocus - 9980) / 80.0), 0, subject)
    }

    /** 只在当前演示会话内保存。中天东/西的协议单位为分钟。 */
    private data class Limits(val overhead: Int = 80, val horizon: Int = -20, val east: Int = 15, val west: Int = 15)
    @Volatile private var limits = Limits()

    /** 演示里的 GOTO 速度档（1 最快 … 5 最慢）与基准步幅，用来让 :GX92/:GX93/:GX97 自洽 */
    @Volatile
    private var simPreset = 3

    private fun simUsPerStepCurrent(): Double = SIM_BASE_US_PER_STEP * when (simPreset) {
        1 -> 0.5
        2 -> 1.0 / 1.5
        4 -> 1.5
        5 -> 2.0
        else -> 1.0
    }

    private fun simMaxRateDegSec(): Double = SIM_BASE_RATE_DEG_SEC * SIM_BASE_US_PER_STEP / simUsPerStepCurrent()

    @Volatile
    var running = false
        private set

    private var job: Job? = null

    fun setMotion(pxPerMillisecond: Double, rateTimesSidereal: Double) {
        if (pxPerMillisecond > 0) pxPerMs = pxPerMillisecond
        if (rateTimesSidereal > 0) rateX = rateTimesSidereal
    }

    fun reset() {
        offX = 0.0
        offY = 0.0
        limits = Limits()
        simFocus = 10_000
    }

    /** 处理一条 OnStep 命令；返回 null 表示不归我管（会落到真实链路上去） */
    fun handle(cmd: String): String? {
        val c = cmd.trim()
        if (c.startsWith(":MS")) return "0"
        if (c.startsWith(":MG") && c.length >= 4) {
            val dir = c[3].lowercaseChar()
            val ms = c.substring(4).toIntOrNull() ?: 0
            pulse(dir, ms)
            return "1"
        }
        if (c.startsWith(":M") && c.length == 3 && c[2] in "wensWENS") {
            // 连续移动：演示里当成 500ms 的脉冲，免得卡住
            pulse(c[2].lowercaseChar(), 500)
            return null
        }
        if (c.startsWith(":Q")) return "1"
        if (c == ":GX90") return rateX.toString()
        if (c.startsWith(":R") && c.length > 2 && c[2].isDigit()) return "1"
        if (c == ":Td") { simTracking = false; return "1" }
        if (c == ":Te") { simTracking = true; return "1" }
        if (c == ":TQ") { simRateChar = ""; return "1" }
        if (c == ":TL") { simRateChar = "("; return "1" }
        if (c == ":TS") { simRateChar = "O"; return "1" }
        if (c == ":TK") { simRateChar = "k"; return "1" }
        if (c.startsWith(":T")) { simTracking = true; return "1" }
        // OnStep 的 :GU# 里带 'N' 表示「没在回转」，缺了 'N' 就会被当成 slewing 而触发自动停导星
        // 'n' = 没在跟踪；'N' = 没在 GOTO；'('/'O'/'k' = 月球/太阳/King 速率
        if (c == ":GU") return (if (simTracking) "" else "n") + "N" + simRateChar + "EG0"
        // 赤道仪控制页要用到的读值/控制
        if (c == ":GA") return "+33*42"
        if (c == ":GZ") return "182*10"
        if (c == ":GL") return java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        if (c == ":GG") return "+08"
        if (c.startsWith(":h")) return "1"
        if (c.startsWith(":SL")) return "1"
        if (c == ":CM") return "1"
        if (c.startsWith(":MN")) return "0"
        // 手动坐标 GOTO（赤道仪控制页）：:Sr/:Sd 接受、:MS# 回 0 表示已开始
        if (c.startsWith(":Sr") || c.startsWith(":Sd")) return "1"
        if (c == ":GR") return "22:00:00"
        if (c == ":GD") return "-32*00:00"
        if (c == ":Gm") return "T"
        if (c == ":GVN") return "4.24s"
        // v5.6.4 赤道仪控制页新增项（指令语义同 OnStepX，数值随档位变化）
        if (c == ":GX93") return String.format(java.util.Locale.US, "%.3f", SIM_BASE_US_PER_STEP)
        if (c == ":GX92") return String.format(java.util.Locale.US, "%.3f", simUsPerStepCurrent())
        if (c == ":GX97") return String.format(java.util.Locale.US, "%.1f", simMaxRateDegSec())
        if (c == ":GX95") return if (simAutoFlip) "1" else "0"
        if (c.startsWith(":SX93,")) {
            simPreset = c.substringAfter(",").trim().toIntOrNull() ?: 3
            return "1"
        }
        if (c.startsWith(":SX95,") || c.startsWith(":SX98,")) {
            if (c.startsWith(":SX95,")) simAutoFlip = c.endsWith("1")
            return "1"
        }
        if (c == ":Go") return "${limits.overhead}*"
        if (c == ":Gh") return "%+03d*".format(java.util.Locale.US, limits.horizon)
        if (c == ":GXE9") return limits.east.toString()
        if (c == ":GXEA") return limits.west.toString()
        if (c.startsWith(":So") || c.startsWith(":Sh")) {
            val degrees = c.drop(3).toIntOrNull() ?: return "0"
            limits = when {
                c.startsWith(":So") && degrees in 60..90 -> limits.copy(overhead = degrees)
                c.startsWith(":Sh") && degrees in -30..30 -> limits.copy(horizon = degrees)
                else -> return "0"
            }
            return "1"
        }
        if (c.startsWith(":SXE9,") || c.startsWith(":SXEA,")) {
            val minutes = c.substringAfter(',').toIntOrNull()?.takeIf { it in -1440..1440 } ?: return "0"
            limits = if (c.startsWith(":SXE9,")) limits.copy(east = minutes) else limits.copy(west = minutes)
            return "1"
        }
        // 站点：读回固定值，写入一律成功
        // 星图要用的恒星时（真固件 :GS# 由 OnStepX 自己算，这里按手机时间 + 演示站点经度现算）
        if (c == ":GS" || c == ":GSH") {
            val h = com.beichen.guider.sky.SkyMath.localSiderealHours(
                System.currentTimeMillis(), 118.7
            )
            return com.beichen.guider.sky.SkyMath.formatHms(h)
        }
        if (c == ":Gt") return "+33*42"
        if (c == ":Gg") return "-118*16"
        if (c == ":GC") return "12/09/26"
        if (c.startsWith(":St") || c.startsWith(":Sg") || c.startsWith(":SG") || c.startsWith(":SC")) return "1"
        // 电调焦 / 电旋转
        if (c.startsWith(":Fr") || c.startsWith(":FR")) {
            val delta = c.drop(3).toIntOrNull() ?: return null
            // 演示电机用步计数，模拟每微米 2 步。真实设备的换算由固件负责。
            val steps = if (c.startsWith(":Fr")) delta else delta * 2
            simFocus = (simFocus + steps).coerceIn(0, 20_000)
            return null
        }
        if (c == ":F+") { simFocus = (simFocus + 50).coerceAtMost(20_000); return null }
        if (c == ":F-") { simFocus = (simFocus - 50).coerceAtLeast(0); return null }
        if (c == ":FQ") return null
        if (c == ":rG") return "+000*00"
        if (c.startsWith(":rr")) return null
        if (c == ":rQ" || c == ":rZ") return null
        return null
    }

    /** 打一个脉冲：星点整体挪 [pxPerMs × ms] 个像素（e/w 动 x，n/s 动 y） */
    fun pulse(dir: Char, ms: Int) {
        val d = pxPerMs * ms
        when (dir) {
            'w' -> offX += d
            'e' -> offX -= d
            'n' -> offY -= d
            's' -> offY += d
        }
        limit()
    }

    /** 星点不能飘出视场：超出 ±90px 就夹住（真实情况下这时候已经丢星了） */
    private fun limit() {
        if (abs(offX) > 90) offX = if (offX > 0) 90.0 else -90.0
        if (abs(offY) > 90) offY = if (offY > 0) 90.0 else -90.0
    }

    // ---------------------------------------------------------------- 造画面

    private val luma = ByteArray(W * H)
    private val pixels = IntArray(W * H)
    private var bitmap: Bitmap? = null
    private var startedAt = 0L

    /**
     * 生成一帧（纯计算，不碰 Android），[tMs] 是演示开始后经过的毫秒。
     * 单测直接调这个，不需要设备。
     */
    fun renderFrame(tMs: Long, rnd: Random = Random(0)): ByteArray {
        for (i in luma.indices) luma[i] = BG.toInt().toByte()

        // 赤道仪指向误差 + 赤经漂移 + 周期误差
        val t = tMs / 1000.0
        val dx = offX + driftX * t + peAmp * sin(2 * Math.PI * t / pePeriodSec)
        val dy = offY

        for (s in sources) {
            val nx = rnd.nextDouble(-0.18, 0.18)   // 视宁度：每帧质心抖一点
            val ny = rnd.nextDouble(-0.18, 0.18)
            val cx = s.x + dx + nx
            val cy = s.y + dy + ny
            val rad = 4
            val x0 = Math.floor(cx).toInt() - rad
            val x1 = Math.floor(cx).toInt() + rad
            val y0 = Math.floor(cy).toInt() - rad
            val y1 = Math.floor(cy).toInt() + rad
            for (y in y0..y1) {
                if (y < 0 || y >= H) continue
                for (x in x0..x1) {
                    if (x < 0 || x >= W) continue
                    val ddx = x - cx
                    val ddy = y - cy
                    val g = exp(-(ddx * ddx + ddy * ddy) / (2.0 * s.sigma * s.sigma))
                    val v = BG + s.peak * g
                    val idx = y * W + x
                    if (v > (luma[idx].toInt() and 0xFF)) luma[idx] = v.coerceAtMost(255.0).toInt().toByte()
                }
            }
        }

        // 底噪
        for (i in luma.indices) {
            val v = (luma[i].toInt() and 0xFF) + rnd.nextInt(-NOISE.toInt(), NOISE.toInt() + 1)
            luma[i] = v.coerceIn(0, 255).toByte()
        }
        return luma
    }

    private fun toBitmap(frame: ByteArray): Bitmap {
        for (i in pixels.indices) {
            val v = frame[i].toInt() and 0xFF
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bmp = bitmap ?: Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { bitmap = it }
        bmp.setPixels(pixels, 0, W, 0, 0, W, H)
        return bmp
    }

    /** 演示相机的硬停采闸门：脉冲期间合成循环真的停采（不造帧/不推送/不刷新预览），重启后下一帧才是脉冲后新帧 */
    @Volatile
    private var capturePaused = false

    private val demoGate = object : FrameGate {
        override val label: String = "演示相机"
        override fun stopCapture(): Boolean {
            capturePaused = true
            return true
        }
        override fun startCapture(): Boolean {
            capturePaused = false
            return true
        }
    }

    /**
     * 启动演示：每 250ms 造一帧塞进 FrameHub（和 UVC 走同一个入口），并把图像回调出去做预览。
     * 帧率定成 4fps 是故意的：导星本身就是 2 秒一帧，画得太快只会白烧 CPU。
     */
    fun start(scope: CoroutineScope, onFrame: (Bitmap) -> Unit) {
        // 旋转屏幕会重建 Activity，旧的 lifecycleScope 已被取消、job 死了，
        // 但 running 还留着 true —— 这时必须重新起一条协程，否则画面就空白一片
        if (running && job?.isActive == true) return
        running = true
        capturePaused = false
        FrameHub.setFrameGate(demoGate)
        startedAt = System.currentTimeMillis()
        job = scope.launch(Dispatchers.Default) {
            val rnd = Random(2026)
            while (isActive) {
                if (!capturePaused) {
                    val t = System.currentTimeMillis() - startedAt
                    val frame = renderFrame(t, rnd)
                    // 渲染期间可能已经退出演示，不能把最后一帧送进刚重置的实机通道。
                    synchronized(this@DemoHarness) {
                        if (!isActive) return@launch
                        FrameHub.push(frame, W, H, darkSource = "demo")
                    }
                    val bmp = toBitmap(frame)
                    withContext(Dispatchers.Main) { onFrame(bmp) }
                }
                delay(250)
            }
        }
    }

    @Synchronized
    fun stop() {
        running = false
        capturePaused = false
        FrameHub.clearFrameGate(demoGate)
        job?.cancel()
        job = null
    }
}
