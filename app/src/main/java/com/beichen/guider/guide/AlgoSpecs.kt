package com.beichen.guider.guide

import com.beichen.guider.util.Prefs

/**
 * 一个算法在主界面上暴露的参数格子。
 * 顺序、量程、步长、默认值全部照 PHD2 各算法 GraphControlPane 里的 DoAdd：
 *   guide_algorithm_hysteresis.cpp:298-332   Agr(0..100) Hys(0..99) MnMo(0..20, .01, 2dp)
 *   guide_algorithm_lowpass.cpp:265-285      Sl W(0..20, .5, 2dp) MnMo
 *   guide_algorithm_lowpass2.cpp:294-306     Agg(0..100) MnMo
 *   guide_algorithm_resistswitch.cpp:377-391 Agr(0..100) MnMo
 *   guide_algorithm_gaussian_process.cpp:233-267 PredWt(0..100) ReactWt(0..100) MnMo
 *   guide_algorithm_zfilter.cpp:331-355      XFac(1..20, 1.0, 1dp) MnMo(0..20, .05, 2dp)
 * 默认值：Hyst 70/10/0.20、Lowpass 5.00/0.20、Lowpass2 80/0.20、ResistSwitch 100/0.20、
 *         PPEC 50/60/0.20、ZFilter 2.0/0.10
 */
data class AlgoParam(
    val label: String,
    val percent: Boolean,
    val min: Double,
    val max: Double,
    val step: Double,
    val decimals: Int,
    val default: Double,
    val help: String = "",
) {
    fun format(v: Double): String =
        if (percent) "%d%%".format(Math.round(v)) else "%.${decimals}f".format(v)
}

object AlgoSpecs {

    private val HYST = listOf(
        AlgoParam("强度", true, 0.0, 100.0, 1.0, 0, 70.0, "PHD2 的 Agr（Aggressiveness）：每帧算出的修正里执行多大比例。默认 70%。"),
        AlgoParam("迟滞", true, 0.0, 99.0, 1.0, 0, 10.0, "PHD2 的 Hys（Hysteresis）：保留多少上一次修正，越大越平滑、响应越慢。默认 10%。"),
        AlgoParam("最小移动", false, 0.0, 20.0, 0.01, 2, 0.20, "PHD2 的 MnMo：星点至少移动这么多像素才发脉冲。默认 0.20 像素。"),
    )

    private val LOWPASS = listOf(
        AlgoParam("斜率权重", false, 0.0, 20.0, 0.5, 2, 5.0, "PHD2 的 Sl W（Slope Weight）：用最近 10 次修正的斜率外推，权重越大跟趋势越紧。默认 5.00。"),
        AlgoParam("最小移动", false, 0.0, 20.0, 0.01, 2, 0.20, "PHD2 的 MnMo：星点至少移动这么多像素才发脉冲。默认 0.20 像素。"),
    )

    private val LOWPASS2 = listOf(
        AlgoParam("强度", true, 0.0, 100.0, 1.0, 0, 80.0, "PHD2 的 Agg：低通2 的修正比例。默认 80%。"),
        AlgoParam("最小移动", false, 0.0, 20.0, 0.01, 2, 0.20, "PHD2 的 MnMo：星点至少移动这么多像素才发脉冲。默认 0.20 像素。"),
    )

    private val RESIST = listOf(
        AlgoParam("强度", true, 0.0, 100.0, 1.0, 0, 100.0, "PHD2 的 Agr：抵抗切换的修正比例。默认 100%。"),
        AlgoParam("最小移动", false, 0.0, 20.0, 0.01, 2, 0.20, "PHD2 的 MnMo：星点至少移动这么多像素才发脉冲。默认 0.20 像素。"),
    )

    private val GP = listOf(
        AlgoParam("预测权重", true, 0.0, 100.0, 1.0, 0, 50.0, "PHD2 的 PredWt（Prediction Weight）：预测修正占多少。越依赖预测越能提前压住蜗轮周期误差。默认 50%。"),
        AlgoParam("反应权重", true, 0.0, 100.0, 1.0, 0, 60.0, "PHD2 的 ReactWt（Reactive Weight）：当前误差的即时修正占多少，相当于别的算法的修正强度。默认 60%。"),
        AlgoParam("最小移动", false, 0.0, 20.0, 0.01, 2, 0.20, "PHD2 的 MnMo：只作用于反应修正，预测修正不受它限制。默认 0.20 像素。"),
    )

    private val ZFILTER = listOf(
        AlgoParam("等效曝光倍数", false, 1.0, 20.0, 1.0, 1, 2.0, "PHD2 的 XFac（Exposure Factor）：滤波后的等效曝光 = 曝光 × 这个倍数。默认 2.0。"),
        AlgoParam("最小移动", false, 0.0, 20.0, 0.05, 2, 0.10, "PHD2 的 MnMo：星点至少移动这么多像素才发脉冲。默认 0.10 像素。"),
    )

    /** 0 不修正 1 滞后 2 低通 3 低通2 4 抵抗切换 5 预测PEC 6 ZFilter */
    fun of(algo: Int): List<AlgoParam> = when (algo) {
        1 -> HYST
        2 -> LOWPASS
        3 -> LOWPASS2
        4 -> RESIST
        5 -> GP
        6 -> ZFILTER
        else -> emptyList()
    }

    fun defaultsText(algo: Int): String =
        of(algo).joinToString("，") { "${it.label} ${it.format(it.default)}" }

    fun read(prefs: Prefs, axis: String, algo: Int, idx: Int): Double {
        val spec = of(algo).getOrNull(idx) ?: return 0.0
        val raw = prefs.algoParams(axis, algo)
        if (raw.isEmpty()) return spec.default
        return raw.split('|').getOrNull(idx)?.toDoubleOrNull() ?: spec.default
    }

    fun write(prefs: Prefs, axis: String, algo: Int, idx: Int, v: Double) {
        val spec = of(algo).getOrNull(idx) ?: return
        val specs = of(algo)
        val vals = specs.indices.map { read(prefs, axis, algo, it) }.toMutableList()
        vals[idx] = v.coerceIn(spec.min, spec.max)
        prefs.setAlgoParams(axis, algo, vals.joinToString("|"))
    }

    fun reset(prefs: Prefs, axis: String, algo: Int) {
        prefs.setAlgoParams(axis, algo, of(algo).joinToString("|") { it.default.toString() })
    }

    /** 这个算法的最小移动量（像素）；不修正没有这个概念，返回 0.2 兜底 */
    fun minMoveIndex(algo: Int): Int? = when (algo) {
        1, 5 -> 2
        2, 3, 4, 6 -> 1
        else -> null
    }

    fun minMove(prefs: Prefs, axis: String, algo: Int): Double =
        minMoveIndex(algo)?.let { read(prefs, axis, algo, it) } ?: 0.2

    /** Prepare Lowpass2 before the running guide loop sees the new algorithm. */
    internal fun applyAssistantLowpass2(prefs: Prefs, report: AssistantReport): Boolean {
        if (!report.suggestLowpass2 || prefs.demoMode || prefs.decAlgo != 4 || prefs.decGuideMode != 0 ||
            report.fingerprint != prefs.calibrationFingerprint() || report.decMinMove !in 0.05..2.0) return false
        prefs.setAlgoParams("DEC", 3, "80.0|${report.decMinMove}")
        prefs.decAlgo = 3
        return true
    }
}
