package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.sign

/**
 * PHD2 导星算法层的 Kotlin 移植。
 *
 * 移植范围：PHD2 的 GuideAlgorithm 接口 + 四个最常用的单轴算法。
 * 原版是 C++（wxWidgets / OpenCV 那一层没法搬），但算法本身是纯数学、零依赖，
 * 下面每个类都能跟源码逐行对上：
 *   - Identity      src/guide_algorithm_identity.cpp:57-62
 *   - Hysteresis    src/guide_algorithm_hysteresis.cpp:75-91
 *   - ResistSwitch  src/guide_algorithm_resistswitch.cpp:93-177
 *   - Lowpass2      src/guide_algorithm_lowpass2.cpp:72-123
 *
 * 语义与 PHD2 一致：输入是「这一帧星点偏离参考点多少个像素」（沿该轴），
 * 输出是「这一帧应该打多少像素的修正量」，单位像素，符号沿用输入方向。
 * 像素 → 毫秒的换算留在 GuideEngine 里做（PHD2 是在 Mount::MoveOffset 里换算，
 * 见 src/mount.cpp:1034-1049）。
 */
abstract class GuideAlgorithm {
    abstract val name: String

    /** 开始/重新开始导星时清状态（PHD2 的 reset()） */
    abstract fun reset()

    /** 一帧一次；input 单位像素 */
    abstract fun result(input: Double): Double

    /** 需要星点信噪比的算法（预测PEC 用它估测量噪声），默认忽略 */
    open fun result(input: Double, snr: Double): Double = result(input)

    open fun summary(): String = name
}

/** 什么都不做，原样返回（src/guide_algorithm_identity.cpp:57-62） */
class IdentityAlgorithm : GuideAlgorithm() {
    override val name = "不修正"
    override fun reset() {}
    override fun result(input: Double): Double = input
}

/**
 * Hysteresis：PHD2 的 RA 默认算法。
 *   result = [(1-h)*input + h*lastMove] * aggression；|input| < minMove 时输出 0。
 * 默认 minMove 0.2 px、hysteresis 0.1、aggression 0.7（源码 :42-44）。
 */
class HysteresisAlgorithm(
    var minMove: Double = 0.2,
    var hysteresis: Double = 0.1,
    var aggression: Double = 0.7,
) : GuideAlgorithm() {

    private var lastMove = 0.0

    override val name = "滞后"

    override fun reset() {
        lastMove = 0.0
    }

    override fun result(input: Double): Double {
        var r = (1.0 - hysteresis) * input + hysteresis * lastMove
        r *= aggression
        if (abs(input) < minMove) r = 0.0
        lastMove = r
        return r
    }

    override fun summary(): String =
        "滞后 迟滞%.0f%% 修正强度%.0f%% 最小移动%.2fpx".format(hysteresis * 100, aggression * 100, minMove)
}

/**
 * ResistSwitch：PHD2 的 Dec 默认算法，专门对付「空程/回差」——
 * 它会先攒 10 帧的历史（HISTORY_SIZE=10, guide_algorithm_resistswitch.h:45），
 * 只有当同一方向的累计次数够多（>=3）而且"越来越糟"时才允许换向，否则一律把反向移动否决成 0。
 * 默认 minMove 0.2 px、aggression 1.0、fastSwitch 开（源码 :42-43,53）。
 */
class ResistSwitchAlgorithm(
    var minMove: Double = 0.2,
    var aggression: Double = 1.0,
    var fastSwitchEnabled: Boolean = true,
) : GuideAlgorithm() {

    companion object {
        private const val HISTORY_SIZE = 10
    }

    private val history = DoubleArray(HISTORY_SIZE)
    private var currentSide = 0

    override val name = "抵抗切换"

    override fun reset() {
        for (i in history.indices) history[i] = 0.0
        currentSide = 0
    }

    override fun result(input: Double): Double {
        var rslt = input

        // 先进先出地记历史（源码 :97-98）
        for (i in 0 until HISTORY_SIZE - 1) history[i] = history[i + 1]
        history[HISTORY_SIZE - 1] = input

        var reject = false
        if (abs(input) < minMove) reject = true

        if (!reject && fastSwitchEnabled) {
            // 大幅越界：直接强制换向并重置历史（源码 :107-122）
            val thresh = 3.0 * minMove
            if (sign(input) != currentSide.toDouble() && abs(input) > thresh) {
                currentSide = 0
                for (i in 0 until HISTORY_SIZE - 3) history[i] = 0.0
                for (i in HISTORY_SIZE - 3 until HISTORY_SIZE) history[i] = input
            }
        }

        if (!reject) {
            // 统计历史里"有效移动"的方向和（源码 :124-132）
            var decHistory = 0
            for (v in history) {
                if (abs(v) > minMove) decHistory += sign(v).toInt()
            }

            if (currentSide == 0 || Integer.signum(currentSide) == -Integer.signum(decHistory)) {
                if (abs(decHistory) < 3) {
                    reject = true            // "not compelling enough"
                } else {
                    // 最近 3 帧比最早 3 帧偏得更多，才承认是真的要换向（源码 :141-158）
                    var oldest = 0.0
                    var newest = 0.0
                    for (i in 0 until 3) {
                        oldest += history[i]
                        newest += history[HISTORY_SIZE - (i + 1)]
                    }
                    if (abs(newest) <= abs(oldest)) {
                        reject = true        // "Not getting worse"
                    } else {
                        currentSide = Integer.signum(decHistory)
                    }
                }
            }

            if (currentSide != sign(input).toInt()) reject = true   // 反向一律否决
        }

        if (reject) rslt = 0.0
        rslt *= aggression
        return rslt
    }

    override fun summary(): String =
        "抵抗切换 修正强度%.0f%% 最小移动%.2fpx %s".format(
            aggression * 100, minMove, if (fastSwitchEnabled) "快换向" else "慢换向"
        )
}

/**
 * Lowpass2：PHD2 的「低通」算法，用最近 10 帧做线性拟合，按斜率推下一帧该补多少，
 * 离群点会清空历史。默认 minMove 0.2 px、aggressiveness 80%（源码 :42-43）。
 */
class Lowpass2Algorithm(
    var minMove: Double = 0.2,
    var aggressiveness: Double = 80.0,
) : GuideAlgorithm() {

    companion object {
        private const val HISTORY_SIZE = 10
    }

    private val xs = DoubleArray(HISTORY_SIZE)
    private val ys = DoubleArray(HISTORY_SIZE)
    private var count = 0
    private var timeBase = 0
    private var rejects = 0

    override val name = "低通2"

    override fun reset() {
        count = 0
        timeBase = 0
        rejects = 0
    }

    override fun result(input: Double): Double {
        // WindowedAxisStats：自动窗口 10 条，满了丢最旧的（src/guiding_stats.cpp:577-581）
        if (count == HISTORY_SIZE) {
            for (i in 0 until HISTORY_SIZE - 1) {
                xs[i] = xs[i + 1]
                ys[i] = ys[i + 1]
            }
            count--
        }
        xs[count] = timeBase.toDouble()
        ys[count] = input
        count++
        timeBase++

        val att = aggressiveness / 100.0
        var dReturn: Double
        var newSlope = 0.0
        var cleared = false

        if (count < 4) {
            dReturn = input * att          // 样本不够，别落后（源码 :80-81）
        } else if (abs(input) > 4.0 * minMove) {
            dReturn = input * att          // 离群点清历史（源码 :84-90）
            cleared = true
        } else {
            newSlope = linearSlope()
            dReturn = newSlope * count * att
            if (input * dReturn < 0) dReturn = 0.0   // 别往反方向推
        }

        if (cleared) {
            reset()
        } else {
            if (abs(dReturn) > abs(input)) {         // 修正不能大于本次偏差（源码 :102-115）
                dReturn = input * att
                rejects++
                if (rejects > 3) {
                    reset()
                }
            } else {
                rejects = 0
            }
            if (abs(input) < minMove) dReturn = 0.0
        }

        return dReturn
    }

    /** 最小二乘斜率（src/guiding_stats.cpp:524-575） */
    private fun linearSlope(): Double {
        val n = count.toDouble()
        var sx = 0.0
        var sy = 0.0
        var sxy = 0.0
        var sxx = 0.0
        for (i in 0 until count) {
            sx += xs[i]
            sy += ys[i]
            sxy += xs[i] * ys[i]
            sxx += xs[i] * xs[i]
        }
        val den = n * sxx - sx * sx
        if (abs(den) < 1e-9) return 0.0
        return (n * sxy - sx * sy) / den
    }

    override fun summary(): String =
        "低通2 修正强度%.0f%% 最小移动%.2fpx".format(aggressiveness, minMove)
}

/** Dec 导星方向（PHD2 的 DEC_GUIDE_MODE：双向 / 仅北 / 仅南 / 关闭） */
enum class DecGuideMode(val label: String) {
    BOTH("双向"),
    NORTH("仅北"),
    SOUTH("仅南"),
    OFF("关闭"),
}
