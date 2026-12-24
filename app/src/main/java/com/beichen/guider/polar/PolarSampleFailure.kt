package com.beichen.guider.polar

/**
 * 采样失败诊断 —— 移植自IndigoObservatory PolarSampleFailure.kt，并适配地平线上的中文提示语。
 * 把 plate solve / 采样的原始失败信息归类，给出用户可执行的中文建议。
 */
enum class PolarSampleAdvice { CAPTURE, OPTICS, STARS, DATABASE, TIMEOUT, EXECUTION, SOLVE }

enum class PolarFailureReason { CAPTURE, OPTICS, STARS, DATABASE, TIMEOUT, EXECUTION, IMAGE, MEMORY, NO_SOLUTION }

data class PolarFailureDetails(
    val reason: PolarFailureReason,
    val detectedStars: Int?,
    val nativeMessage: String,
)

/**
 * 对一次采样失败做归类。
 * @param message 失败原因文本（来自 SolveResult.note / 异常信息 / 相机提示）
 * @param failedPhase 失败发生的阶段（CAPTURING / SOLVING）
 * @param log 附加日志（可选）
 */
fun diagnosePolarFailure(
    message: String,
    failedPhase: PolarSamplePhase? = null,
    log: String = "",
): PolarFailureDetails {
    val text = "$message\n$log".lowercase()
    if (failedPhase == PolarSamplePhase.CAPTURING) {
        return PolarFailureDetails(PolarFailureReason.CAPTURE, null, message)
    }
    // 从提示中提取检出星数
    val countPatterns = listOf(
        Regex("(?:检出|找到|检测到)\\s*(\\d+)\\s*颗星"),
        Regex("(\\d+)\\s*颗星"),
        Regex("(?:detected|found)\\s+(?:only\\s+)?(\\d+)\\s+stars?", RegexOption.IGNORE_CASE),
        Regex("(\\d+)\\s+stars?\\s+(?:found|detected)", RegexOption.IGNORE_CASE),
        Regex("stars?\\s+(?:detected|found)\\s*[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE),
    )
    val count = countPatterns.asSequence()
        .flatMap { it.findAll("$message\n$log") }
        .maxByOrNull { it.range.first }?.groupValues?.get(1)?.toIntOrNull()

    val reason = when {
        "could not start" in text || "cli is missing" in text || "permission denied" in text ||
            "cannot link executable" in text || "exec format error" in text ||
            "cannot locate symbol" in text || "无法运行" in text || "读写失败" in text -> PolarFailureReason.EXECUTION
        "not enough memory" in text || "out of memory" in text || "内存不足" in text -> PolarFailureReason.MEMORY
        "no star database" in text || "database is not installed" in text || "database not found" in text ||
            "星表未加载" in text || "星表加载失败" in text || "星表加载中" in text -> PolarFailureReason.DATABASE
        "timed out" in text || "timeout" in text || "超时" in text -> PolarFailureReason.TIMEOUT
        "未解出星场" in text || "匹配不足" in text || "全天搜索" in text -> PolarFailureReason.NO_SOLUTION
        "not enough stars" in text || "no stars" in text || "too few stars" in text ||
            "仅检出" in text || "需≥4" in text || "星点提取出错" in text -> PolarFailureReason.STARS
        "unsupported image" in text || "cannot read image" in text || "could not read image" in text ||
            "无新帧" in text || "没有图像" in text || "无图像" in text -> PolarFailureReason.IMAGE
        "optics" in text || "focal length" in text || "pixel size" in text ||
            "焦距" in text || "像元" in text -> PolarFailureReason.OPTICS
        else -> PolarFailureReason.NO_SOLUTION
    }
    return PolarFailureDetails(reason, count, message.take(1200))
}

/** 由失败原因映射到建议动作。 */
fun adviceFor(reason: PolarFailureReason): PolarSampleAdvice = when (reason) {
    PolarFailureReason.CAPTURE -> PolarSampleAdvice.CAPTURE
    PolarFailureReason.OPTICS -> PolarSampleAdvice.OPTICS
    PolarFailureReason.STARS -> PolarSampleAdvice.STARS
    PolarFailureReason.EXECUTION, PolarFailureReason.MEMORY -> PolarSampleAdvice.EXECUTION
    PolarFailureReason.DATABASE -> PolarSampleAdvice.DATABASE
    PolarFailureReason.TIMEOUT -> PolarSampleAdvice.TIMEOUT
    else -> PolarSampleAdvice.SOLVE
}

/** 给用户看的中文建议文案（界面展示用）。 */
fun adviceText(advice: PolarSampleAdvice): String = when (advice) {
    PolarSampleAdvice.CAPTURE -> "未收到相机图像，请检查相机曝光与连接。"
    PolarSampleAdvice.OPTICS -> "请检查焦距、像元尺寸与图像尺寸是否正确。"
    PolarSampleAdvice.STARS -> "星点太少或太暗：请检查对焦、曝光时间与天区选择。"
    PolarSampleAdvice.DATABASE -> "星表未就绪：请等待加载完成或先下载星表。"
    PolarSampleAdvice.TIMEOUT -> "解析超时：请缩短曝光或缩小搜索范围后重试。"
    PolarSampleAdvice.EXECUTION -> "请检查解析程序、可用内存和存储空间。"
    PolarSampleAdvice.SOLVE -> "解析失败：请尝试更换较亮的天区或调整曝光重试。"
}
