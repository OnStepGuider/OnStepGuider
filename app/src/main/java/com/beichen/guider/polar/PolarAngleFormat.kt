package com.beichen.guider.polar

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 角度格式化 —— 移植自IndigoObservatory PolarAngleFormat.kt。
 * 先在角秒位一次性四舍五入，避免进位把显示的「分/秒」变成 60。
 */
object PolarAngleFormat {
    /** 度 → 度分秒字符串。signed 控制正数是否显示 "+"；compact 为紧凑省略式。非有限值返回 "—"。 */
    fun format(degrees: Double, signed: Boolean = false, compact: Boolean = false): String {
        if (!degrees.isFinite()) return "—"
        val seconds = (abs(degrees) * 3600.0).roundToLong()
        val d = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        val sign = when {
            seconds == 0L -> ""
            degrees < 0.0 -> "−"
            signed -> "+"
            else -> ""
        }
        val value = if (compact) {
            buildString {
                if (d > 0) append("${d}°")
                if (m > 0) append("${m}′")
                if (s > 0 || isEmpty()) append("${s}″")
            }
        } else {
            "${d}° ${m.toString().padStart(2, '0')}′ ${s.toString().padStart(2, '0')}″"
        }
        return sign + value
    }
}
