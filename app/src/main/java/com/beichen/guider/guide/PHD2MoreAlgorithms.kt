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
 * 对照 PHD2 GaussianProcessGuider。手机端用原采样时刻做加窗频谱扫描，
 * 周期学习与 GP 矩阵各有独立预算，不把矩阵点数当作学习时长。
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
    private val clockNs: () -> Long = System::nanoTime,
) : GuideAlgorithm() {

    companion object {
        private const val MAX_POINTS = 100     // DefaultNumPointsForApproximation
        private const val HISTORY = 8192
        private const val LEARN_EVERY = 10
        private const val MIN_PERIODS_INFER = 2.0
        private const val HYSTERESIS = 0.1
    }

    override val name = "预测PEC"

    private class Pt(val t: Double, val gear: Double, val variance: Double) {
        var similarity = 0.0
    }

    private val pts = ArrayDeque<Pt>()
    private var startNs = 0L
    private var previousEnd = 0.0
    private var accumulated = 0.0
    private var lastControl = 0.0
    private var lastError = 0.0
    private var lastPrediction = 0.0
    private var sinceLearn = 0
    private var spectralWeight = 0.0

    override fun reset() {
        pts.clear()
        previousEnd = 0.0
        accumulated = 0.0
        lastControl = 0.0
        lastError = 0.0
        lastPrediction = 0.0
        sinceLearn = 0
        spectralWeight = 0.0
    }

    override fun result(input: Double): Double = result(input, 30.0)

    /** 以实际确认的等效像素替换本帧请求量，限幅、毫秒取整或取消都可能改变它。 */
    internal fun appliedControl(actual: Double) {
        if (!actual.isFinite()) return reset()
        accumulated += actual - lastControl
        lastControl = actual
    }

    override fun result(input: Double, snr: Double): Double {
        if (!input.isFinite() || !periodSec.isFinite() || periodSec <= 0.0) {
            reset()
            return 0.0
        }
        val now = clockNs()
        val elapsed = (now - startNs) / 1e9
        if (elapsed < previousEnd || elapsed - previousEnd > 0.4 * periodSec) reset()
        if (pts.isEmpty()) startNs = now
        val end = (now - startNs) / 1e9
        val midpoint = (previousEnd + end) * 0.5
        previousEnd = end

        // 本帧测到的是上一帧动作后的残差，本帧还未发出的脉冲不能算在内。
        if (pts.size == HISTORY) pts.removeFirst()
        pts.addLast(Pt(midpoint, input + accumulated, varianceOf(snr)))
        val moving = abs(input) >= minMove
        var control = if (moving) controlGain * input else 0.0
        if (pts.size > 10) {
            val span = midpoint - pts.first().t
            if (computePeriod && span >= MIN_PERIODS_INFER * periodSec && ++sinceLearn >= LEARN_EVERY) {
                // 合并十次 1% 的学习步长，减少移动端频谱扫描开销。
                periodSec += (estimatePeriod() - periodSec) * (1.0 - Math.pow(0.99, sinceLearn.toDouble()))
                sinceLearn = 0
            }
            // 自动周期从两圈实测数据确认可重复信号。人工指定周期时保留原预测权重。
            val weight = if (computePeriod) spectralWeight else 1.0
            lastPrediction = if (weight == 0.0) 0.0 else
                (weight * inferPrediction(end + exposureSec)).takeIf { it.isFinite() } ?: 0.0
            val hyst = if (moving) ((1.0 - HYSTERESIS) * input + HYSTERESIS * lastControl) * controlGain else 0.0
            val mix = (span / (MIN_PERIODS_INFER * periodSec)).coerceIn(0.0, 1.0)
            control = mix * (control + predictionGain * lastPrediction) + (1.0 - mix) * hyst
        }
        lastError = input
        // 独立调用默认执行请求量。设备端在收到回执后用 appliedControl 更正。
        lastControl = control
        accumulated += control
        return control
    }

    private fun varianceOf(snr: Double): Double {
        val s = if (snr.isFinite()) max(snr, 3.4) else 3.4
        val sd = 2.1752 / (s - 3.3) + 0.5
        return sd * sd
    }

    /** 时间、位置均相对均值计算，防止长时间导星后线性拟合损失精度。 */
    private class Trend(val t: Double, val y: Double, val slope: Double) {
        fun residual(p: Pt) = (p.gear - y) - slope * (p.t - t)
    }

    private fun trend(from: Int, end: Int): Trend {
        var t = 0.0
        var y = 0.0
        for (i in from until end) {
            t += pts[i].t
            y += pts[i].gear
        }
        t /= end - from
        y /= end - from
        var tt = 0.0
        var ty = 0.0
        for (i in from until end) {
            val dt = pts[i].t - t
            tt += dt * dt
            ty += dt * (pts[i].gear - y)
        }
        return Trend(t, y, if (tt > 1e-9) ty / tt else 0.0)
    }

    private fun inferPrediction(future: Double): Double {
        // PHD2 的周期核长度参数以秒输入。短时噪声只参加拟合，不投射到下一帧。
        val scale = 4 * sin(PI * min(pkLen / periodSec, 0.5))
        fun kernel(dt: Double, training: Boolean): Double {
            val phase = sin(PI * dt / periodSec) / scale
            val long = se0Var * se0Var * exp(-dt * dt / (2 * se0Len * se0Len))
            val periodic = pkVar * pkVar * exp(-2 * phase * phase)
            val short = if (training) se1Var * se1Var * exp(-dt * dt / (2 * se1Len * se1Len)) else 0.0
            return long + periodic + short
        }

        // 用 N-1 个已完成的样本拟合。按与预测区间的协方差选择至多 100 点。
        val end = pts.lastIndex
        val fit = trend(0, end)
        val best = java.util.PriorityQueue<Pt>(MAX_POINTS) { a, b -> a.similarity.compareTo(b.similarity) }
        val target = future - 0.5 * exposureSec
        for (i in end - 1 downTo 0) {
            val p = pts[i]
            p.similarity = kernel(target - p.t, true)
            if (best.size == MAX_POINTS) {
                if (p.similarity <= best.peek().similarity) continue
                best.remove()
            }
            best.add(p)
        }
        val selected = best.toTypedArray()
        val n = selected.size
        val k = Array(n) { i ->
            // Cholesky 只读下三角。
            DoubleArray(i + 1) { j -> kernel(selected[i].t - selected[j].t, true) }
        }
        for (i in 0 until n) k[i][i] += selected[i].variance + 1e-6
        val alpha = choleskySolve(k, DoubleArray(n) { fit.residual(selected[it]) }) ?: return 0.0
        val now = pts.last().t
        var delta = fit.slope * (future - now)
        for (i in 0 until n) {
            val t = selected[i].t
            delta += (kernel(future - t, false) - kernel(now - t, false)) * alpha[i]
        }
        return delta
    }

    /** Cholesky 分解解对称正定方程组；失败返回 null */
    private fun choleskySolve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val l = a // 下三角就地求解，无需每帧再分配一个 100×100 矩阵。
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

    /** 按真实采样时间去趋势并加 Hamming 窗。限制扫描跨度以分辨窄峰，避免把纯漂移当周期。 */
    private fun estimatePeriod(): Double {
        spectralWeight = 0.0
        val end = pts.lastIndex
        val last = pts[end - 1].t
        var start = 0
        while (start < end - 1 && last - pts[start].t > 8 * periodSec) start++
        val n = end - start
        val span = last - pts[start].t
        if (n < 20 || span < MIN_PERIODS_INFER * periodSec) return periodSec
        val lo = max(10.0, 2 * span / (n - 1))
        val hi = min(2000.0, span / MIN_PERIODS_INFER)
        if (lo >= hi) return periodSec
        val fit = trend(start, end)
        var energy = 0.0
        val ys = DoubleArray(n) { i ->
            val p = pts[start + i]
            val y = fit.residual(p) * (0.54 - 0.46 * cos(2 * PI * (p.t - pts[start].t) / span))
            energy += y * y
            y
        }
        if (energy < 1e-12 * n) return periodSec
        var best = periodSec
        var peak = 0.0
        fun scan(period: Double) {
            val omega = 2 * PI / period
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val phase = omega * pts[start + i].t
                re += ys[i] * cos(phase)
                im += ys[i] * sin(phase)
            }
            val power = re * re + im * im
            if (power > peak) {
                peak = power
                best = period
            }
        }
        val step = Math.pow(hi / lo, 1.0 / 64)
        for (i in 0..64) scan(lo * Math.pow(step, i.toDouble()))
        val left = max(lo, best / step)
        val right = min(hi, best * step)
        for (i in 0..20) scan(left + (right - left) * i / 20)
        // Hamming 窗下纯正弦的归一化单边峰值约 0.37。主频占比约 2/3 才开始
        // 混入预测，约 90% 时用完整权重。弱峰仍可缓慢更新周期，避免追逐噪声。
        val strength = peak / (n * energy)
        spectralWeight = ((strength - 0.24) / 0.09).coerceIn(0.0, 1.0)
        return if (strength > 0.1) best else periodSec
    }

    override fun summary(): String =
        "预测PEC 控制增益%.0f%% 预测权重%.0f%% 周期%.0fs 最小移动%.2fpx"
            .format(controlGain * 100, predictionGain * 100, periodSec, minMove)

    /** 给界面显示「预测本期望」，也方便自测 */
    fun lastPredictedGearError(): Double = lastPrediction
    fun lastInput(): Double = lastError
}
