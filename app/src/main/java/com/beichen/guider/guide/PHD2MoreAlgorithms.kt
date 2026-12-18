package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.PI

/**
 * PHD2 剩下的三款算法，跟 PHD2Algorithms.kt 里的 Identity/Hysteresis/ResistSwitch/Lowpass2
 * 合成完整的一套（PHD2 一共 6 款，见 src/mount.cpp:163-204）：
 *
 *   - 低通      GuideAlgorithmLowpass        src/guide_algorithm_lowpass.cpp:77-103
 *   - ZFilter   GuideAlgorithmZFilter        src/guide_algorithm_zfilter.cpp:62-114
 *                                           系数生成 src/zfilterfactory.cpp（mkfilter / A.J. Fisher）
 *   - 预测PEC   GuideAlgorithmGaussianProcess src/guide_algorithm_gaussian_process.cpp:956-974
 *               + contributions/MPI_IS_gaussian_process 里的 GP / 协方差核
 */
class LowpassAlgorithm(
    var minMove: Double = 0.2,
    var slopeWeight: Double = 5.0,
) : GuideAlgorithm() {

    companion object {
        private const val HISTORY_SIZE = 10
    }

    private val tl = DoubleArray(HISTORY_SIZE + 1)
    private val yl = DoubleArray(HISTORY_SIZE + 1)
    private var count = 0
    private var timeBase = 0

    override val name = "低通"

    override fun reset() {
        count = 0
        timeBase = 0
        // 源码 reset(): 先塞满 10 个 0，别让开头几帧被空窗拉偏
        while (count < HISTORY_SIZE) {
            tl[count] = timeBase.toDouble()
            yl[count] = 0.0
            count++
            timeBase++
        }
    }

    init {
        reset()
    }

    override fun result(input: Double): Double {
        // 加一帧，然后算中位数（此时窗口是 11 条）
        tl[count] = timeBase.toDouble()
        yl[count] = input
        count++
        timeBase++

        val median = medianYn()
        // 手动裁掉最旧的一条（源码是 backward-compat 的手动窗口，不用自动窗口）
        for (i in 0 until count - 1) {
            tl[i] = tl[i + 1]
            yl[i] = yl[i + 1]
        }
        count--

        val slope = linearSlope(count)
        var dReturn = median + slopeWeight * slope

        if (abs(dReturn) > abs(input)) dReturn = input      // 修正不能大于本次偏差
        if (abs(input) < minMove) dReturn = 0.0
        return dReturn
    }

    private fun medianYn(): Double {
        val vals = DoubleArray(count) { yl[it] }
        java.util.Arrays.sort(vals)
        val ctr = count / 2
        return if (count % 2 == 1) vals[ctr] else (vals[ctr] + vals[ctr - 1]) / 2.0
    }

    private fun linearSlope(n: Int): Double {
        if (n <= 1) return 0.0
        var sx = 0.0
        var sy = 0.0
        var sxy = 0.0
        var sxx = 0.0
        for (i in 0 until n) {
            sx += tl[i]
            sy += yl[i]
            sxy += tl[i] * yl[i]
            sxx += tl[i] * tl[i]
        }
        val den = n * sxx - sx * sx
        if (abs(den) < 1e-9) return 0.0
        return (n * sxy - sx * sy) / den
    }

    override fun summary(): String =
        "低通 斜率权重%.1f 最小移动%.2fpx".format(slopeWeight, minMove)
}

/**
 * ZFilter：把导星误差喂进一个 4 阶零相位（Bessel / Butterworth）IIR 滤波器，
 * 只把滤波后波形和原始波形之差打出去 —— 相当于把「周期性齿轮误差」滤掉。
 * 源码 guide_algorithm_zfilter.cpp:71-114；系数由 zfilterfactory 现场设计。
 */
class ZFilterAlgorithm(
    var minMove: Double = 0.1,
    var expFactor: Double = 2.0,
) : GuideAlgorithm() {

    override val name = "ZFilter"

    private var xc = DoubleArray(0)
    private var yc = DoubleArray(0)
    private var gain = 1.0
    private var xv = DoubleArray(0)
    private var yv = DoubleArray(0)
    private var sumCorr = 0.0
    private var designName = "Bessel"

    init {
        buildFilter()
    }

    /** 源码 BuildFilter(): corner = expFactor*4；corner<6 退化成 Butterworth，否则用设定（默认 Bessel 4 阶） */
    fun buildFilter() {
        val corner = expFactor * 4.0
        val butterfly = corner < 6.0
        designName = if (butterfly) "Butterworth" else "Bessel"
        val f = ZFilterDesign(
            if (butterfly) ZFilterDesign.Type.BUTTERWORTH else ZFilterDesign.Type.BESSEL,
            4,
            corner,
        )
        xc = f.xcoeffs
        yc = f.ycoeffs
        gain = f.gain
        reset()
    }

    /**
     * 等效曝光倍数变了就重建滤波器系数并复位状态（PHD2 BuildFilter 随 exposureFactor 变化重算）。
     * 保持一致时什么都不做（不重置内部历史）。返回 true 表示确实重建了。
     */
    fun updateExpFactor(v: Double): Boolean {
        if (abs(v - expFactor) < 1e-9) return false
        expFactor = v
        buildFilter()
        return true
    }

    override fun reset() {
        xv = DoubleArray(xc.size)
        yv = DoubleArray(yc.size)
        sumCorr = 0.0
    }

    override fun result(input: Double): Double {
        if (xc.isEmpty()) return input
        // 把上次的修正量加回测量值，得到「未被修正的波形」（源码 :79-83）
        for (i in xv.size - 1 downTo 1) xv[i] = xv[i - 1]
        xv[0] = (input + sumCorr) / gain
        for (i in yv.size - 1 downTo 1) yv[i] = yv[i - 1]
        yv[0] = 0.0

        var y0 = 0.0
        for (i in xc.indices) y0 += xv[i] * xc[i]
        for (i in 1 until yc.size) y0 += yv[i] * yc[i]
        yv[0] = y0

        var dReturn = y0 - sumCorr
        if (abs(dReturn) < minMove) dReturn = 0.0
        sumCorr += dReturn
        return dReturn
    }

    /** 自测/调试用：当前滤波器阶数（Bessel/Butterworth 4 阶 → 5 个系数） */
    internal fun coefficientCount(): Int = xc.size

    override fun summary(): String =
        "ZFilter %s-4 阶 等效曝光%.1f× 最小移动%.2fpx".format(designName, expFactor, minMove)
}

/** 复平面小工具，只服务 ZFilter 的滤波器设计 */
private data class Cx(val re: Double, val im: Double) {
    operator fun plus(o: Cx) = Cx(re + o.re, im + o.im)
    operator fun minus(o: Cx) = Cx(re - o.re, im - o.im)
    operator fun times(o: Cx) = Cx(re * o.re - im * o.im, re * o.im + im * o.re)
    operator fun div(o: Cx): Cx {
        val d = o.re * o.re + o.im * o.im
        return Cx((re * o.re + im * o.im) / d, (im * o.re - re * o.im) / d)
    }
    operator fun times(s: Double) = Cx(re * s, im * s)
    fun abs2() = re * re + im * im
    companion object {
        val ONE = Cx(1.0, 0.0)
        val MINUS_ONE = Cx(-1.0, 0.0)
        fun polar(r: Double, theta: Double) = Cx(r * cos(theta), r * sin(theta))
    }
}

/**
 * mkfilter（A.J. Fisher）的 Kotlin 移植，只保留 PHD2 ZFilter 用得到的路径：
 * Bessel / Butterworth 原型 → 双线性变换 → 数字滤波器系数。
 * 对照 src/zfilterfactory.cpp:107-260。
 */
private class ZFilterDesign(type: Type, order: Int, corner: Double) {

    enum class Type { BESSEL, BUTTERWORTH }

    val xcoeffs: DoubleArray
    val ycoeffs: DoubleArray
    val gain: Double

    private val twopi = 2.0 * PI

    init {
        require(order > 0 && corner >= 2.0)
        val rawAlpha = 1.0 / corner
        val spoles = splane(type, order)
        // prewarp（双线性变换）
        val warpedAlpha = tan(PI * rawAlpha) / PI
        val w1 = twopi * warpedAlpha
        val poles = spoles.map { it * w1 }
        // zplane: 极点双线性映射，零点补 -1
        val zpoles = poles.map { bilinear(it) }
        val zzeros = ArrayList<Cx>()
        while (zzeros.size < zpoles.size) zzeros.add(Cx.MINUS_ONE)

        val top = expand(zzeros)
        val bot = expand(zpoles)
        val dc = eval(top, Cx.ONE) / eval(bot, Cx.ONE)
        gain = sqrt(dc.abs2())

        val botBack = bot.last().re
        val xl = DoubleArray(top.size)
        var k = 0
        for (i in top.indices.reversed()) xl[k++] = top[i].re / botBack
        val yl = DoubleArray(bot.size)
        k = 0
        for (i in bot.indices.reversed()) yl[k++] = -(bot[i].re / botBack)
        xcoeffs = xl
        ycoeffs = yl
    }

    private fun splane(type: Type, order: Int): List<Cx> {
        val out = ArrayList<Cx>()
        if (type == Type.BESSEL) {
            var p = (order * order) / 4
            if (order and 1 == 1) out.add(BESSEL_POLES[p++])
            for (i in 0 until order / 2) {
                val z = BESSEL_POLES[p]
                out.add(z)
                out.add(Cx(z.re, -z.im))
                p++
            }
        } else {
            for (i in 0 until 2 * order) {
                val theta = if (order and 1 == 1) (i * PI) / order else ((i + 0.5) * PI) / order
                val z = Cx.polar(1.0, theta)
                if (z.re < 0.0) out.add(z)     // setpole(): 只留左半平面
            }
        }
        return out
    }

    private fun bilinear(pz: Cx): Cx = (Cx(2.0, 0.0) + pz) / (Cx(2.0, 0.0) - pz)

    private fun expand(pz: List<Cx>): List<Cx> {
        val coeffs = ArrayList<Cx>()
        coeffs.add(Cx.ONE)
        repeat(pz.size) { coeffs.add(Cx(0.0, 0.0)) }
        for (w in pz) {
            val nw = Cx(-w.re, -w.im)
            for (i in coeffs.size - 1 downTo 1) coeffs[i] = nw * coeffs[i] + coeffs[i - 1]
            coeffs[0] = nw * coeffs[0]
        }
        return coeffs
    }

    private fun eval(coeffs: List<Cx>, z: Cx): Cx {
        var sum = Cx(0.0, 0.0)
        for (i in coeffs.size - 1 downTo 0) sum = sum * z + coeffs[i]
        return sum
    }

    companion object {
        // zfilterfactory.cpp:52-84 的 Bessel 极点表
        private val BESSEL_POLES = listOf(
            Cx(-1.00000000000, 0.0),
            Cx(-1.10160133059, 6.36009824757e-01),
            Cx(-1.32267579991, 0.0),
            Cx(-1.04740916101, 9.99264436281e-01),
            Cx(-1.37006783055, 4.10249717494e-01),
            Cx(-9.95208764350e-01, 1.25710573945),
            Cx(-1.50231627145, 0.0),
            Cx(-1.38087732586, 7.17909587627e-01),
            Cx(-9.57676548563e-01, 1.47112432073),
            Cx(-1.57149040362, 3.20896374221e-01),
            Cx(-1.38185809760, 9.71471890712e-01),
            Cx(-9.30656522947e-01, 1.66186326894),
            Cx(-1.68436817927, 0.0),
            Cx(-1.61203876622, 5.89244506931e-01),
        )
    }
}

/**
 * 预测PEC（Predictive PEC）。PHD2 里它是个「高斯过程回归」，学的不是当前误差，
 * 而是**齿轮误差**（累计修正量 + 当前残差），用三组核对时间序列建模：
 *   - 长周期 SE 核（慢漂移）
 *   - 周期核（蜗轮周期，默认 200 s）
 *   - 短周期 SE 核（小尺度形变）
 * 下一曝光周期的齿轮误差增量预测出来，按 predictionGain 混进控制量。
 *
 * 默认值全部照 guide_algorithm_gaussian_process.cpp:53-74。
 * 说明：手机端把 PHD2 的 Eigen/FFT 部分换成「最近 100 点 GG 推断 + DFT 找周期」，
 * 结构与判据一致，数值不会与桌面端逐位相同。
 */
class PredictivePecAlgorithm(
    var minMove: Double = 0.2,
    var controlGain: Double = 0.6,
    var predictionGain: Double = 0.5,
    var periodSec: Double = 200.0,
    var computePeriod: Boolean = true,
    var exposureSec: Double = 2.0,
    // 核超参：SE0 长程 / PK 周期 / SE1 短程
    private var se0Len: Double = 700.0,
    private var se0Var: Double = 20.0,
    private var pkLen: Double = 10.0,
    private var pkVar: Double = 20.0,
    private var se1Len: Double = 25.0,
    private var se1Var: Double = 10.0,
) : GuideAlgorithm() {

    companion object {
        private const val MAX_POINTS = 100     // DefaultNumPointsForApproximation
        private const val MIN_PERIODS_INFER = 2.0
        private const val HYSTERESIS = 0.1
    }

    override val name = "预测PEC"

    private class Pt(var t: Double, var measurement: Double, var variance: Double, var control: Double)

    private val pts = ArrayList<Pt>()
    private var t0 = -1.0
    private var lastControl = 0.0
    private var lastError = 0.0
    private var lastPrediction = 0.0
    private var lastStopNs = 0L

    override fun reset() {
        pts.clear()
        t0 = -1.0
        lastControl = 0.0
        lastError = 0.0
        lastPrediction = 0.0
        lastStopNs = 0L
    }

    override fun result(input: Double): Double = result(input, 30.0)

    /** snr 用来估测量噪声（源码 CalculateVariance），没有 SNR 时按 30 处理 */
    override fun result(input: Double, snr: Double): Double {
        val nowNs = System.nanoTime()
        if (t0 < 0.0) t0 = nowNs / 1e9
        val t = nowNs / 1e9 - t0

        pts.add(Pt(t, input, varianceOf(snr), 0.0))
        if (pts.size > MAX_POINTS) pts.removeAt(0)

        // 混合模式：数据不足两个周期时退化成滞后算法（源码 :306-345）
        var hyst = ((1.0 - HYSTERESIS) * input + HYSTERESIS * lastControl) * controlGain

        var control = controlGain * input
        if (abs(input) < minMove) {
            // 源码 :316-320：小于最小移动时连滞后分量一起清零，只留预测
            control = 0.0
            hyst = 0.0
        }

        if (pts.size > 10) {
            val pred = inferPrediction(t + exposureSec)   // 下一曝光周期的齿轮误差增量
            lastPrediction = pred
            control += predictionGain * pred

            val collected = t / (MIN_PERIODS_INFER * periodSec)
            if (collected < 1.0) {
                val k = collected.coerceIn(0.0, 1.0)
                control = k * control + (1.0 - k) * hyst
            }
            if (computePeriod && t > MIN_PERIODS_INFER * periodSec) {
                val est = estimatePeriod()
                if (est.isFinite() && est > 10.0 && est < 1500.0) {
                    periodSec = 0.99 * periodSec + 0.01 * est   // 学习率 0.01
                }
            }
        }

        pts[pts.size - 1].control = control
        lastControl = control
        lastError = input
        lastStopNs = nowNs
        return control
    }

    private fun varianceOf(snr: Double): Double {
        val s = max(snr, 3.4)
        val sd = 2.1752 * 1.0 / (s - 3.3) + 0.5
        return sd * sd
    }

    /** 三核之和（covariance_functions 的 PeriodicSquareExponential2） */
    private fun kernel(dt: Double): Double {
        val se0 = se0Var * exp(-(dt * dt) / (2.0 * se0Len * se0Len))
        val pk = pkVar * exp(-2.0 * sin(PI * dt / periodSec).let { it * it } / (pkLen * pkLen))
        val se1 = se1Var * exp(-(dt * dt) / (2.0 * se1Len * se1Len))
        return se0 + pk + se1
    }

    /**
     * 用最近的点做一次 GP 后验，预测 t 处（相对首点）的齿轮误差。
     * 做法与 PHD2 一致：齿轮误差 = 累计控制量 + 测量残差；先扣线性漂移，再解 K α = y。
     */
    private fun inferPrediction(tFuture: Double): Double {
        // 源码 :773-793 只取 N-1 个点（丢掉刚进来的这一帧，它的控制量还是占位的 0）
        val n = pts.size - 1
        if (n < 4) return 0.0

        val ts = DoubleArray(n)
        val ys = DoubleArray(n)
        var acc = 0.0
        for (i in 0 until n) {
            acc += pts[i].control
            ts[i] = pts[i].t
            ys[i] = acc + pts[i].measurement
        }

        // 线性回归去趋势
        var sx = 0.0; var sy = 0.0; var sxy = 0.0; var sxx = 0.0
        for (i in 0 until n) { sx += ts[i]; sy += ys[i]; sxy += ts[i] * ys[i]; sxx += ts[i] * ts[i] }
        val den = n * sxx - sx * sx
        val b = if (abs(den) < 1e-9) 0.0 else (n * sxy - sx * sy) / den
        val a = (sy - b * sx) / n
        val res = DoubleArray(n) { ys[it] - (a + b * ts[it]) }

        // K = C + diag(方差) + 抖动
        val k = Array(n) { i ->
            DoubleArray(n) { j -> kernel(ts[i] - ts[j]) }
        }
        for (i in 0 until n) k[i][i] += pts[i].variance + 1e-6

        val alpha = choleskySolve(k, res) ?: return 0.0

        fun meanAt(tq: Double): Double {
            var s = 0.0
            for (i in 0 until n) s += kernel(tq - ts[i]) * alpha[i]
            return a + b * tq + s
        }

        // 拟合用 N-1 个点，但预测起点仍是「现在」（源码 HandleGuiding 把 last_prediction_end 设成最新一帧的时间）
        val tNow = pts[pts.size - 1].t
        val p0 = meanAt(tNow)
        val p1 = meanAt(if (tFuture > tNow) tFuture else tNow + exposureSec)
        return p1 - p0
    }

    /** Cholesky 分解解对称正定方程组；失败返回 null */
    private fun choleskySolve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val l = Array(n) { DoubleArray(n) }
        for (i in 0 until n) {
            for (j in 0..i) {
                var sum = a[i][j]
                for (k in 0 until j) sum -= l[i][k] * l[j][k]
                if (i == j) {
                    if (sum <= 0.0) return null
                    l[i][j] = sqrt(sum)
                } else {
                    l[i][j] = sum / l[j][j]
                }
            }
        }
        val yv = DoubleArray(n)
        for (i in 0 until n) {
            var sum = b[i]
            for (k in 0 until i) sum -= l[i][k] * yv[k]
            yv[i] = sum / l[i][i]
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var sum = yv[i]
            for (k in i + 1 until n) sum -= l[k][i] * x[k]
            x[i] = sum / l[i][i]
        }
        return x
    }

    /**
     * 用 DFT 找主周期（对应源码 EstimatePeriodLength：Hamming 窗 + 峰值 + 抛物线插值）。
     * 只扫 10–1500 s，40 个候选频率做粗扫再细化一次，避免手机上算 4096 点 FFT。
     */
    private fun estimatePeriod(): Double {
        val n = pts.size
        if (n < 20) return periodSec
        val tSpan = pts[n - 1].t - pts[0].t
        if (tSpan <= 0.0) return periodSec

        val ys = DoubleArray(n)
        var acc = 0.0
        var mean = 0.0
        for (i in 0 until n) {
            acc += pts[i].control
            ys[i] = acc + pts[i].measurement
            mean += ys[i]
        }
        mean /= n
        for (i in 0 until n) {
            val w = 0.54 - 0.46 * cos(2.0 * PI * i / (n - 1.0))   // Hamming
            ys[i] = (ys[i] - mean) * w
        }

        fun amplitude(period: Double): Double {
            val w = 2.0 * PI / period
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                re += ys[i] * cos(w * pts[i].t)
                im += ys[i] * sin(w * pts[i].t)
            }
            return sqrt(re * re + im * im)
        }

        var best = periodSec
        var bestAmp = -1.0
        // 粗扫：周期 10..1500 s
        for (i in 0 until 40) {
            val p = 10.0 * Math.pow(150.0, i / 39.0)    // 10 → 1500
            val amp = amplitude(p)
            if (amp > bestAmp) { bestAmp = amp; best = p }
        }
        // 细化：在最优点附近再扫 20 个
        val lo = best * 0.9
        val hi = best * 1.1
        for (i in 0 until 20) {
            val p = lo + (hi - lo) * i / 19.0
            val amp = amplitude(p)
            if (amp > bestAmp) { bestAmp = amp; best = p }
        }
        return best
    }

    override fun summary(): String =
        "预测PEC 控制增益%.0f%% 预测权重%.0f%% 周期%.0fs 最小移动%.2fpx"
            .format(controlGain * 100, predictionGain * 100, periodSec, minMove)

    /** 给界面显示「预测本期望」，也方便自测 */
    fun lastPredictedGearError(): Double = lastPrediction
    fun lastInput(): Double = lastError
}
