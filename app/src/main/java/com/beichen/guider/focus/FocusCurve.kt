package com.beichen.guider.focus

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class FocusSubject { STARS, OBJECT }
internal data class FocusSample(
    val position: Int,
    val value: Double,
    val stars: Int,
    val subject: FocusSubject = FocusSubject.STARS,
) {
    fun usableFor(mode: FocusSubject) = subject == mode && value.isFinite() && value > 0 &&
        (mode == FocusSubject.OBJECT || stars >= 3)

    fun summary() = when (subject) {
        FocusSubject.STARS -> "HFR %.2f px · %d 星".format(value, stars)
        FocusSubject.OBJECT -> "清晰度 %.2f".format(value)
    }
}
internal data class FocusFit(val target: Int, val estimated: Double, val r2: Double? = null)

/** 同一曝光、同一星场的七点扫描。调焦位置用 µm，HFR 用主相机像素。 */
internal object FocusCurve {
    private const val POINTS = 7
    private const val MIN_R2 = 0.92

    fun fit(samples: List<FocusSample>): FocusFit {
        require(samples.size == POINTS) { "采样不全，请重新扫描 7 个位置" }
        val subject = samples.first().subject
        require(samples.all { it.usableFor(subject) }) { "测焦帧无效，请检查粗调和曝光" }
        val points = samples.sortedBy { it.position }
        val span = points.last().position.toLong() - points.first().position
        val step = (span.toDouble() / (POINTS - 1)).roundToInt()
        // 逐点回推起点。每次读数允许 ±1 µm，推得的起点之间最多相差 2 µm。
        val starts = points.mapIndexed { i, p -> p.position.toLong() - i.toLong() * step }
        require(step > 0 && starts.max() - starts.min() <= 2 &&
            points.zipWithNext().all { (a, b) -> a.position < b.position }) {
            "采样位置偏差过大，请检查电调行程和步长"
        }

        if (subject == FocusSubject.OBJECT) return peak(points)
        val best = points.minBy { it.value }
        val rise = minOf(points.first().value, points.last().value) - best.value
        require(rise >= maxOf(0.10, best.value * 0.15)) { "焦点两侧变化不足，请先粗调或增大步长" }

        // 平移到平均位置并按扫描步长缩放，避免大绝对坐标平方后损失精度。
        val center = points.map { it.position }.average()
        val x = points.map { (it.position - center) / step }
        val xx = x.sumOf { it * it }
        val z = x.map { it * it - xx / POINTS }
        val zz = z.sumOf { it * it }
        val xz = x.indices.sumOf { x[it] * z[it] }
        val determinant = xx * zz - xz * xz
        val mean = points.map { it.value }.average()
        val total = points.sumOf { (it.value - mean) * (it.value - mean) }
        val range = points.maxOf { it.value } - best.value

        // 近焦用抛物线，较宽的扫描也尝试双曲线（HFR² 为二次式）。
        // 两者均在原始 HFR 上检验残差，保留全部 7 帧，避免丢弃坏点后误判。
        fun model(squared: Boolean): FocusFit? {
            val y = points.map { if (squared) it.value * it.value else it.value }
            val xy = x.indices.sumOf { x[it] * y[it] }
            val zy = x.indices.sumOf { z[it] * y[it] }
            val a = (xx * zy - xz * xy) / determinant
            val b = (zz * xy - xz * zy) / determinant
            val vertex = -b / (2 * a)
            val floor = y.average() - a * (xx / POINTS + vertex * vertex)
            if (a <= 0 || !floor.isFinite() || floor <= 0) return null
            fun hfr(value: Double) = if (squared) sqrt(value) else value
            var error = 0.0
            for (i in x.indices) {
                val dx = x[i] - vertex
                val residual = points[i].value - hfr(floor + a * dx * dx)
                // 宽扫描的两端会拉大量程，不能让一个异常小的 HFR 伪装成谷底。
                if (abs(residual) > minOf(range * 0.20, points[i].value * 0.50)) return null
                error += residual * residual
            }
            val r2 = 1.0 - error / total
            if (!r2.isFinite() || r2 < MIN_R2) return null
            return FocusFit((center + vertex * step).roundToInt(), hfr(floor), r2)
        }

        val fit = listOfNotNull(model(false), model(true)).maxByOrNull { checkNotNull(it.r2) }
        requireNotNull(fit) { "焦点曲线不稳定，请检查星点和曝光后重试" }
        require(fit.target > points[1].position && fit.target < points[POINTS - 2].position &&
            abs(fit.target.toLong() - best.position) <= step + 2) {
            "焦点偏离扫描中心，请先粗调再重试"
        }
        return fit
    }

    /** 普通物体的清晰度曲线远离峰值时常有较长的平尾，只用峰顶三个实测位置抛物线插值。 */
    private fun peak(points: List<FocusSample>): FocusFit {
        val i = points.indices.maxBy { points[it].value }
        require(i in 2..4) { "清晰度最高点偏离中心，请先粗调再重试" }
        val best = points[i]
        val drop = best.value - maxOf(points.first().value, points.last().value)
        require(drop >= best.value * .08) { "清晰度变化不足，请增大步长或换有纹理的目标" }
        // 两点接近峰值可能是焦点落在中间；三点几乎同高则没有可定位的峰顶。
        require(points.count { best.value - it.value < drop * .04 } <= 2) {
            "峰顶不明显，请增大步长后重试"
        }
        for (wing in listOf(points.take(i + 1), points.drop(i).asReversed())) {
            var highest = wing.first().value
            for (p in wing) {
                require(highest - p.value <= drop * .20) { "清晰度出现多个峰，请固定目标和曝光后重试" }
                highest = maxOf(highest, p.value)
            }
            require(wing[wing.lastIndex - 1].value - wing.first().value >= drop * .05) {
                "峰值过窄，请减小步长后重试"
            }
        }
        val left = points[i - 1]
        val right = points[i + 1]
        val a = (best.position.toLong() - left.position).toDouble()
        val b = (right.position.toLong() - best.position).toDouble()
        val up = (best.value - left.value) / a
        val down = (best.value - right.value) / b
        require(up * a + down * b >= drop * .04) { "峰顶不明显，请调整步长后重试" }
        val curvature = (up + down) / (a + b)
        val offset = (up * b - down * a) / (2 * (up + down))
        val target = (best.position + offset).roundToInt()
        require(target > points[1].position && target < points[5].position) { "请先粗调至焦点附近" }
        return FocusFit(target, best.value + curvature * offset * offset)
    }

    fun verify(samples: List<FocusSample>, fit: FocusFit, check: FocusSample): Boolean {
        if (samples.size != POINTS || !check.usableFor(check.subject) ||
            samples.any { !it.usableFor(check.subject) } || abs(check.position.toLong() - fit.target) > 1) return false
        return when (check.subject) {
            FocusSubject.STARS -> check.value <= samples.minOf { it.value } * 1.10
            FocusSubject.OBJECT -> check.value >= samples.maxOf { it.value } * .95
        }
    }
}
