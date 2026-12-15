package com.beichen.guider.onstep

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 连接赤道仪后的「时间 / 站点坐标一致性」检查与一键定位同步——纯逻辑层。
 * 只负责解析、对比、生成命令；UI 弹窗由调用方（MainActivity）负责，便于单元测试。
 *
 * 已核对 MAXESP4 固件 src/telescope/mount/site/Site.command.cpp：
 *  - `:GG` / `:SG` 的偏移含义是「本地时间 + 偏移 = UTC」，东八区应写 -08，
 *    与手机 TimeZone.getOffset()（东八 +8h）符号相反，故取负。
 *  - `:Gg` / `:Sg` 经度「东经为负」，与 Android Location.longitude（东经为正）符号相反。
 */
object SiteTimeSync {

    data class MountSnapshot(
        val timeRaw: String?,     // :GL  HH:MM:SS
        val dateRaw: String?,     // :GC  MM/DD/YY
        val utcOffsetRaw: String?,// :GG  [s]HH[:MM]
        val latRaw: String?,      // :Gt  [s]DD*MM
        val lonRaw: String?,      // :Gg  [s]DDD*MM
    )

    data class PhoneSnapshot(
        val timeSec: Int,          // 本地当天秒数
        val dateText: String,      // MM/DD/YY
        val utcOffsetHours: Double // OnStep 约定：东八 = -8.0
    )

    data class LocatedPhone(
        val base: PhoneSnapshot,
        val latDeg: Double,        // 北纬为正
        val lonDegEast: Double,    // 东经为正
    )

    data class CompareResult(
        val timeMismatch: Boolean,
        val coordMismatch: Boolean,
        val hasPhoneCoord: Boolean,
        val timeNote: String,
        val coordNote: String,
    ) {
        val anyMismatch: Boolean get() = timeMismatch || coordMismatch
    }

    /** 解析 :GG "[s]HH[:MM]" -> 小时（OnStep 约定，东八为 -8） */
    fun parseUtcOffset(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val t = text.trim().trimEnd('#')
        if (t.isEmpty()) return null
        val neg = t[0] == '-'
        val body = if (t[0] == '-' || t[0] == '+') t.substring(1) else t
        val parts = body.split(":")
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val v = h + m / 60.0
        return if (neg) -v else v
    }

    /** 解析 :GL "HH:MM:SS" -> 当天秒数 */
    fun parseHms(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val p = text.trim().trimEnd('#').split(":")
        if (p.size < 2) return null
        val h = p[0].toIntOrNull() ?: return null
        val m = p[1].toIntOrNull() ?: return null
        val s = p.getOrNull(2)?.toDoubleOrNull()?.roundToInt() ?: 0
        return h * 3600 + m * 60 + s
    }

    /** 解析 :Gt/:Gg "[s]DD*MM[:SS]" -> 度，符号沿用 OnStep（经度东经为负） */
    fun parseSiteAngle(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val t = text.trim().trimEnd('#')
        if (t.isEmpty()) return null
        val neg = t[0] == '-'
        val body = if (t[0] == '-' || t[0] == '+') t.substring(1) else t
        val p = body.split("*")
        val d = p[0].toIntOrNull() ?: return null
        val m = p.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val v = d + m / 60.0
        return if (neg) -v else v
    }

    /** 取手机当前时间与时区（不含定位） */
    fun phoneNow(): PhoneSnapshot {
        val c = Calendar.getInstance()
        val sec = c.get(Calendar.HOUR_OF_DAY) * 3600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND)
        val date = "%02d/%02d/%02d".format(
            c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.YEAR) % 100
        )
        // OnStep 偏移 = -手机相对 UTC 的偏移；东八区手机 +8h -> -8
        val off = -TimeZone.getDefault().getOffset(c.timeInMillis) / 3_600_000.0
        return PhoneSnapshot(sec, date, off)
    }

    fun formatHms(sec: Int): String =
        "%02d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)

    /** OnStep :SG 格式：[s]HH 或 [s]HH:MM */
    fun formatUtcOffset(v: Double): String {
        val sign = if (v < 0) "-" else "+"
        val a = abs(v)
        val h = floor(a).toInt()
        val m = ((a - h) * 60).roundToInt()
        return if (m == 0) "$sign%02d".format(h) else "$sign%02d:%02d".format(h, m)
    }

    /**
     * 分项对比：时间不一致 / 坐标不一致彼此独立，调用方据此只告警不同的项。
     */
    fun compare(
        mount: MountSnapshot,
        phone: PhoneSnapshot,
        phoneCoord: Pair<Double, Double>? = null, // (纬度北正, 经度东正)
        timeTolSec: Int = 120,
        coordTolDeg: Double = 0.02,
    ): CompareResult {
        val mDate = mount.dateRaw?.trim()?.trimEnd('#')
        val mSec = parseHms(mount.timeRaw)
        val mUtc = parseUtcOffset(mount.utcOffsetRaw)
        val timeMismatch = when {
            mDate != null && mDate != phone.dateText -> true
            mSec != null && abs(mSec - phone.timeSec) > timeTolSec -> true
            mUtc != null && abs(mUtc - phone.utcOffsetHours) > 0.01 -> true
            else -> false
        }

        val mLat = parseSiteAngle(mount.latRaw)
        val mLon = parseSiteAngle(mount.lonRaw)
        val hasCoord = phoneCoord != null
        val coordMismatch = hasCoord && mLat != null && mLon != null &&
            (abs(mLat - phoneCoord.first) > coordTolDeg ||
             abs(mLon - (-phoneCoord.second)) > coordTolDeg)

        val mountTimeText = listOfNotNull(
            mDate, mount.timeRaw?.trim()?.trimEnd('#'), mUtc?.let { "UT" + formatUtcOffset(it) }
        ).joinToString(" ")
        val phoneTimeText = "${phone.dateText} ${formatHms(phone.timeSec)} UT${formatUtcOffset(phone.utcOffsetHours)}"
        val timeNote = if (timeMismatch)
            "赤道仪 $mountTimeText ／ 手机 $phoneTimeText"
        else "一致：$mountTimeText（手机 $phoneTimeText）"

        val coordNote = when {
            !hasCoord -> "手机定位不可用，未对比坐标"
            mLat == null || mLon == null -> "赤道仪未回报坐标，未对比"
            coordMismatch -> "赤道仪 %.4f°, %.4f° ／ 手机 %.4f°, %.4f°（东经为正）"
                .format(mLat, mLon, phoneCoord.first, phoneCoord.second)
            else -> "一致：%.4f°, %.4f°".format(mLat, mLon)
        }

        return CompareResult(timeMismatch, coordMismatch, hasCoord, timeNote, coordNote)
    }

    /** 生成一键定位同步的 5 条命令：纬度 / 经度 / UTC偏移 / 日期 / 本地时间 */
    fun syncCommands(loc: LocatedPhone): List<String> = listOf(
        ":St" + MountCmd.dmsString(loc.latDeg.coerceIn(-90.0, 90.0), 2),
        ":Sg" + MountCmd.dmsString((-loc.lonDegEast).coerceIn(-180.0, 360.0), 3),
        ":SG" + formatUtcOffset(loc.base.utcOffsetHours),
        ":SC" + loc.base.dateText,
        ":SL" + formatHms(loc.base.timeSec),
    )
}
