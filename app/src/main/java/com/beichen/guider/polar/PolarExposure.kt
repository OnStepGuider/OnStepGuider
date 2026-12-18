package com.beichen.guider.polar

import java.math.BigDecimal
import kotlin.math.round

/**
 * 曝光硬件步进校验 —— 移植自IndigoObservatory PolarExposure.kt。
 * 相机 SDK 会把曝光量化到硬件步进，旧设置若读回不符必须显式失败，避免「设 2s 实际拍 10s」。
 */
object PolarExposure {
    /** 请求曝光与实际读回是否一致（容差 1% 或 1µs）。 */
    fun matchesReadback(requestedUs: Float, actualUs: Float): Boolean =
        requestedUs.isFinite() && actualUs.isFinite() && requestedUs > 0f && actualUs > 0f &&
            kotlin.math.abs(requestedUs - actualUs) <= maxOf(1f, requestedUs * .01f)

    /** 解析秒数字符串 → 微秒（在 [minimumUs, maximumUs] 内，否则 null）。 */
    fun parseUs(seconds: String, minimumUs: Float, maximumUs: Float): Float? {
        val value = seconds.trim().replace(',', '.').toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0 || !minimumUs.isFinite() || !maximumUs.isFinite()) return null
        val us = round(value * 1_000_000).toFloat()
        return us.takeIf { it.isFinite() && it > 0 && it in minimumUs..maximumUs }
    }

    /** 微秒 → 秒数字符串（去尾零）。 */
    fun secondsText(us: Float): String =
        BigDecimal.valueOf(us.toDouble() / 1_000_000).stripTrailingZeros().toPlainString()
}
