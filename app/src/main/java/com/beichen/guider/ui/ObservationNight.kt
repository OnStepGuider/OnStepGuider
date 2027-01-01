package com.beichen.guider.ui

import com.beichen.guider.polar.NinaAstro
import com.beichen.guider.sim.Ephemeris
import com.beichen.guider.sky.SkySiteFix
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

internal data class ObservationNight(
    val moonName: String,
    val illuminationPercent: Int,
    val darkWindow: String?,
    val waxing: Boolean,
)

internal const val HOME_FIX_MAX_AGE_MS = 30 * 60_000L

// 首页可用系统最近的大致定位。较旧的回调不能覆盖新位置或延长原定位的有效期。
internal fun homeSiteFix(
    previous: SkySiteFix?, update: SkySiteFix?, nowMs: Long, enabled: Boolean,
): SkySiteFix? {
    if (!enabled) return null
    val last = previous?.takeIf { it.usableAt(nowMs, HOME_FIX_MAX_AGE_MS) }
    return update?.takeIf { it.usableAt(nowMs, HOME_FIX_MAX_AGE_MS) && (last == null || it.elapsedMs > last.elapsedMs) }
        ?: last
}

internal fun darkWindowLabel(window: String?): String = when (window) {
    null -> "天文黑夜   --"
    "暂无天文黑夜", "持续天文黑夜" -> window
    else -> "天文黑夜   $window"
}

/** 月面照亮比例和月相取地心值。只有明确的观测地才能计算当地的天文黑夜。 */
internal fun observationNight(
    nowMs: Long,
    site: NinaAstro.Site?,
    zone: TimeZone = TimeZone.getDefault(),
): ObservationNight {
    val moon = Ephemeris(site ?: NinaAstro.Site(0.0, 0.0), nowMs)
    // 四个主要月相各取约一天（黄经差在相位点前后 6°）。
    val name = when (moon.moonPhaseDeg) {
        in 6.0..<84.0 -> "娥眉月"
        in 84.0..<96.0 -> "上弦月"
        in 96.0..<174.0 -> "盈凸月"
        in 174.0..<186.0 -> "满月"
        in 186.0..<264.0 -> "亏凸月"
        in 264.0..<276.0 -> "下弦月"
        in 276.0..<354.0 -> "残月"
        else -> "新月"
    }
    return ObservationNight(name, (moon.illuminated * 100).roundToInt(),
        site?.let { darkWindow(nowMs, it, zone) }, moon.moonPhaseDeg < 180.0)
}

private const val MINUTE = 60_000L
private const val DAY = 1_440 * MINUTE

/** 当前或未来 24 小时内开始的黑夜。沿实际时间轴找太阳中心跨过 -18° 的时刻。 */
private fun darkWindow(now: Long, site: NinaAstro.Site, zone: TimeZone): String {
    fun offset(t: Long) = Ephemeris(site, t).sunAlt + 18.0
    // 周日运动在高度上的最大速率随纬度减小，另留出太阳赤纬变化的余量。
    val maxDegPerHour = 16 * cos(Math.toRadians(site.latitudeDeg)) + 0.05
    fun crossing(from: Long, direction: Int): Long? {
        var t = from
        var h = offset(t)
        val limit = from + direction * DAY
        while (t != limit) {
            val step = (abs(h) * 60 * MINUTE / maxDegPerHour).toLong().coerceAtLeast(MINUTE)
            var next = t + direction * minOf(step, abs(limit - t))
            val value = offset(next)
            if ((h < 0) != (value < 0)) {
                while (abs(next - t) > 1_000L) {
                    val mid = t + (next - t) / 2
                    if ((offset(mid) < 0) == (h < 0)) t = mid else next = mid
                }
                return next
            }
            t = next
            h = value
        }
        return null
    }

    val format = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = zone }
    fun clock(t: Long) = format.format(Date(t + MINUTE / 2))
    val start: Long
    val end: Long
    if (offset(now) < 0) {
        end = crossing(now, 1) ?: return "持续天文黑夜"
        start = crossing(now, -1) ?: return "至 ${clock(end)}"
    } else {
        start = crossing(now, 1) ?: return "暂无天文黑夜"
        end = crossing(start, 1) ?: return "${clock(start)} 起"
    }
    return when {
        end - start >= DAY -> "持续天文黑夜"
        end - start < MINUTE -> "不足 1 分钟"
        else -> "${clock(start)}–${clock(end)}"
    }
}
