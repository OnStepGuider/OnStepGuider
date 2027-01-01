package com.beichen.guider.onstep

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** OnStep 与 OnStepX 用命令大小写区分相对位移单位。 */
enum class FocusUnit(val label: String, val symbol: String) {
    STEPS("步数", "步"),
    MICRONS("微米", "μm"),
}

/**
 * 官方 OnStep App 那套控制指令，全部对着 MAXESP4 固件源码核过（file:line 见每处注释）。
 * 所有命令都不带结尾的 '#'，由 OnStepClient 统一补。
 */
object MountCmd {

    // ------------------------------------------------------------------ 时间 / 站点
    // :SL[HH:MM:SS]# 本地标准时间；:SC[MM/DD/YY]# 日期；:SG[sHH]# UTC 偏移 → Site.command.cpp:139-193
    fun setLocalTime(h: Int, m: Int, s: Int) = ":SL%02d:%02d:%02d".format(h, m, s)
    fun setDate(month: Int, day: Int, yy: Int) = ":SC%02d/%02d/%02d".format(month, day, yy)
    /** :SG[sHH]# 整点偏移；含分钟时用 :SG[sHH:MM]#（固件 Site.command.cpp 支持 ":mm" 后缀） */
    fun setUtcOffset(hours: Int, minutes: Int = 0) =
        if (minutes == 0) ":SG%+03d".format(hours) else ":SG%+03d:%02d".format(hours, kotlin.math.abs(minutes))

    // 读取当前站点时间（与上面的写入指令成对）→ Site.command.cpp
    // :GL# 本地标准时间 HH:MM:SS；:GC# 日期 MM/DD/YY；:GG# UTC 偏移 sHH[:MM]
    const val GET_LOCAL_TIME = ":GL"
    const val GET_DATE = ":GC"
    const val GET_UTC_OFFSET = ":GG"

    // :W[n]# 选站点 0..3，:W?# 问当前站点 → Site.command.cpp:252-269
    fun selectSite(n: Int) = ":W$n"
    const val SITE_QUERY = ":W?"

    // 站点名 :SM/:SN/:SO/:SP[名字]#（第 1..4 个站点）→ Site.command.cpp:194-206
    fun setSiteName(slot: Int, name: String) = ":S" + "MNOP"[slot.coerceIn(0, 3)] + name

    // 纬度 :St[sDD*MM]#、经度 :Sg[sDDD*MM]#、海拔 :Sv[n.n]# → Site.command.cpp:164-179, 209-249
    fun setLatitude(deg: Double) = ":St" + dmsString(deg, degDigits = 2)
    fun setLongitude(deg: Double) = ":Sg" + dmsString(deg, degDigits = 3)
    fun setElevation(m: Double) = ":Sv%.1f".format(m)

    const val GET_LAT = ":Gt"
    const val GET_LON = ":Gg"
    const val GET_ELEV = ":Gv"

    // ------------------------------------------------------------------ 对齐 / 停泊 / Home
    // :A[n]# 开始 n 星对齐，:A+# 接受当前修正，:AW# 写入 EEPROM，:A?# 对齐状态
    //   → Goto.command.cpp:21-83
    fun startAlign(stars: Int) = ":A$stars"
    const val ALIGN_ACCEPT = ":A+"
    const val ALIGN_WRITE = ":AW"
    const val ALIGN_STATUS = ":A?"

    // :hC# 走到 Home；:hF# 在 Home 位置重置（冷启动必需）→ Home.command.cpp:33-78
    const val GOTO_HOME = ":hC"
    const val RESET_AT_HOME = ":hF"

    // :hP# 停泊，:hR# 解除停泊，:hQ# 把当前位置设为停泊位 → Park.command.cpp:13-31
    const val PARK = ":hP"
    const val UNPARK = ":hR"
    const val SET_PARK = ":hQ"

    // :MP# 走到当前位置用于修正极轴（Refine PA）→ Goto.command.cpp:305-306
    const val REFINE_PA = ":MP"

    // ------------------------------------------------------------------ 十字线 / 蜂鸣器 / 翻转
    // :B+# 更亮、:B-# 更暗 → Telescope.command.cpp（LX200 标准），St4.cpp:141-151 里也用到
    const val RETICLE_BRIGHTER = ":B+"
    const val RETICLE_DIMMER = ":B-"

    // :SX97,[n]# 蜂鸣器开关 → Status.command.cpp:169
    fun setBuzzer(on: Boolean) = ":SX97,${if (on) 1 else 0}"

    // :SX98,[n]# 中天翻转时在 Home 暂停；:SX99,1# 继续
    // :SX95,[n]# 自动中天翻转；:MN# 立即翻到另一侧 → Goto.command.cpp:256-280, 524-573
    fun setFlipPause(on: Boolean) = ":SX98,${if (on) 1 else 0}"
    fun setAutoFlip(on: Boolean) = ":SX95,${if (on) 1 else 0}"
    const val FLIP_NOW = ":MN"

    // :SXEM,[n]# 赤道仪类型（下次重启生效）：1=GEM 2=叉臂 3=地平式
    //   → Mount.command.cpp:348-358，取值来自 Constants.h:63-65
    fun setMountType(n: Int) = ":SXEM,$n"

    // ------------------------------------------------------------------ 跟踪
    // :Te# 开 / :Td# 关 → Mount.command.cpp:424-436
    const val TRACK_ENABLE = ":Te"
    const val TRACK_DISABLE = ":Td"

    // :TQ# 恒星时、:TL# 月亮、:TS# 太阳、:TK# 王（king）→ Mount.command.cpp:383-420
    const val RATE_SIDEREAL = ":TQ"
    const val RATE_LUNAR = ":TL"
    const val RATE_SOLAR = ":TS"
    const val RATE_KING = ":TK"

    // 补偿：:To# 全模型、:Tr# 折射、:Tn# 关；:T2# 双轴、:T1# 单轴 → Mount.command.cpp:398-416
    const val COMP_FULL = ":To"
    const val COMP_REFRACTION = ":Tr"
    const val COMP_OFF = ":Tn"
    const val COMP_DUAL = ":T2"
    const val COMP_SINGLE = ":T1"

    // 主恒星时基频微调 ±0.02Hz → Mount.command.cpp:390-393, 421-423
    const val FREQ_FASTER = ":T+"
    const val FREQ_SLOWER = ":T-"
    const val FREQ_RESET = ":TR"

    // ------------------------------------------------------------------ Goto / Sync
    // :Sr[HH:MM:SS]# / :Sd[sDD*MM:SS]# 设目标；:MS# 开始 Goto；:CM# 同步 → Goto.command.cpp:87-91, 328, 352-379
    fun setTargetRa(hours: Double) = ":Sr" + raString(hours)
    fun setTargetDec(deg: Double) = ":Sd" + decString(deg)
    const val GOTO = ":MS"
    const val SYNC = ":CM"
    const val IS_MOVING = ":D"

    /** :D 的单独 '#' 由接收层保留；没有收到帧与收到空帧含义不同。 */
    fun parseGotoMoving(reply: String?): Boolean? = when (reply?.trim()) {
        "#", "0", "N", "n" -> false
        "\u007f", "1" -> true
        else -> null
    }

    // 地平坐标 GOTO（AltAz mount）：:Sa[sDD*MM]# 设高度、:Sz[DDD*MM]# 设方位、:MA# 开始 Goto
    //   → Goto.command.cpp；仅地平式/ALTALT 赤道仪支持，GEM 用 :Sr/:Sd/:MS
    // 注意：:Sz 的方位角是 0~360 的无符号值，固件按固定 3 位解析。
    // 之前复用 dmsString 会发出 ":Sz+123*30#"，多出来的 '+' 让解析失败，
    // 表现就是「高度角对了、方位角完全不对」。这里单独格式化。
    fun setTargetAlt(deg: Double) = ":Sa" + dmsString(deg, degDigits = 2)
    fun setTargetAz(deg: Double) = ":Sz" + azString(deg)
    const val GOTO_ALTAZ = ":MA"

    /**
     * 解析 :MS# / :MA# 的返回码（OnStep Goto.command.cpp）。
     * 返回 null 表示无法识别（不同固件回包可能是 "1#"/"0"/空）。
     * 1=低于地平限位 2=超过天顶限位 6=超出限位 → 都应触发限位告警。
     */
    fun gotoResult(raw: String): GotoResult? {
        val code = raw.trim().trimEnd('#').toIntOrNull() ?: return null
        return when (code) {
            0 -> GotoResult.STARTED
            1 -> GotoResult.BELOW_HORIZON
            2 -> GotoResult.OVERHEAD
            3 -> GotoResult.STANDBY
            4 -> GotoResult.PARKED
            5 -> GotoResult.GOTO_IN_PROGRESS
            6 -> GotoResult.LIMIT_ERROR
            7 -> GotoResult.HARDWARE_FAULT
            8 -> GotoResult.ALREADY_MOVING
            else -> GotoResult.UNKNOWN
        }
    }

    enum class GotoResult(val isLimit: Boolean) {
        STARTED(false), BELOW_HORIZON(true), OVERHEAD(true), LIMIT_ERROR(true),
        STANDBY(false), PARKED(false), GOTO_IN_PROGRESS(false),
        HARDWARE_FAULT(false), ALREADY_MOVING(false), UNKNOWN(false),
    }

    // Goto 速度档位 :SX93,[n]#（1=200% 2=150% 3=100% 4=75% 5=50%）→ Goto.command.cpp:505-522
    fun setGotoSpeedPreset(n: Int) = ":SX93,$n"

    // 导星/手控速率档 :Rn#（0=0.25X 1=0.5X 2=1X 3=2X …）→ Guide.command.cpp:168-189
    fun setGuideRate(n: Int) = ":R${n.coerceIn(0, 9)}"

    // ------------------------------------------------------------------ 限位
    // 读：:Gh# 地平线、:Go# 天顶、:GXE9#/:GXEA# 子午线东/西（分钟）→ Limits.command.cpp:17-47
    // 写：:Sh[sDD]#、:So[DD]#、:SXE9,[min]#、:SXEA,[min]# → Limits.command.cpp:50-101
    const val GET_HORIZON = ":Gh"
    const val GET_OVERHEAD = ":Go"
    const val GET_MERIDIAN_E = ":GXE9"
    const val GET_MERIDIAN_W = ":GXEA"
    fun setHorizon(deg: Int) = ":Sh%+03d".format(java.util.Locale.US, deg)
    fun setOverhead(deg: Int) = ":So%02d".format(java.util.Locale.US, deg)
    fun setMeridianEast(minutes: Int) = ":SXE9,$minutes"
    fun setMeridianWest(minutes: Int) = ":SXEA,$minutes"

    // ------------------------------------------------------------------ 空程
    // :$BR[n]# RA 空程、:$BD[n]# Dec 空程（角秒）；读 :%BR# / :%BD# → Mount.command.cpp:451-490
    fun setBacklashRa(arcsec: Int) = ":\$BR$arcsec"
    fun setBacklashDec(arcsec: Int) = ":\$BD$arcsec"
    const val GET_BACKLASH_RA = ":%BR"
    const val GET_BACKLASH_DEC = ":%BD"

    // ------------------------------------------------------------------ 旋转器 / 对焦
    // :r># 顺时针、:r<# 逆时针、:rQ# 停、:rZ# 置零、:rC# 到半行程、:rG# 读角度
    //   → Rotator.command.cpp:97-195
    const val ROT_CW = ":r>"
    const val ROT_CCW = ":r<"
    const val ROT_STOP = ":rQ"
    const val ROT_ZERO = ":rZ"
    const val ROT_HALF = ":rC"
    const val GET_ROT_ANGLE = ":rG"
    fun setRotRate(n: Int) = ":r$n"

    // OnStep / OnStepX：连续移动、停止、有限相对移动均无应答。禁止因没有回执再换一个单位重发。
    const val FOCUS_IN = ":F+"
    const val FOCUS_OUT = ":F-"
    const val FOCUS_STOP = ":FQ"
    fun focusRelative(delta: Int, unit: FocusUnit = FocusUnit.STEPS): String {
        require(delta in -1200..1200 && delta != 0)
        return when (unit) {
            FocusUnit.STEPS -> ":Fr$delta"
            FocusUnit.MICRONS -> ":FR$delta"
        }
    }

    // ------------------------------------------------------------------ 状态
    const val STATUS = ":GU"
    const val GET_RA = ":GR"
    const val GET_DEC = ":GD"

    // ------------------------------------------------------------------ 格式化

    /** HH:MM:SS，秒取整并处理进位 */
    fun raString(hours: Double): String {
        var h = hours
        h = ((h % 24) + 24) % 24
        var hh = floor(h).toInt()
        val mFloat = (h - hh) * 60.0
        var mm = floor(mFloat).toInt()
        var ss = ((mFloat - mm) * 60.0).roundToInt()
        if (ss >= 60) { ss -= 60; mm += 1 }
        if (mm >= 60) { mm -= 60; hh += 1 }
        if (hh >= 24) hh -= 24
        return "%02d:%02d:%02d".format(hh, mm, ss)
    }

    /** ±DD*MM:SS */
    fun decString(deg: Double): String {
        val sign = if (deg < 0) "-" else "+"
        val absDeg = abs(deg)
        var d = floor(absDeg).toInt()
        val mFloat = (absDeg - d) * 60.0
        var m = floor(mFloat).toInt()
        var s = ((mFloat - m) * 60.0).roundToInt()
        if (s >= 60) { s -= 60; m += 1 }
        if (m >= 60) { m -= 60; d += 1 }
        return "%s%02d*%02d:%02d".format(sign, d, m, s)
    }

    /** ±DD*MM（用于经纬度，不带秒） */
    fun dmsString(deg: Double, degDigits: Int): String {
        val sign = if (deg < 0) "-" else "+"
        val absDeg = abs(deg)
        var d = floor(absDeg).toInt()
        var m = ((absDeg - d) * 60.0).roundToInt()
        if (m >= 60) { m -= 60; d += 1 }
        return "%s%0${degDigits}d*%02d".format(sign, d, m)
    }

    /** DDD*MM：方位角专用，0~360 环绕、无符号、固定 3 位整数（LX200 :Sz 要求）。 */
    fun azString(deg: Double): String {
        var z = deg % 360.0
        if (z < 0) z += 360.0
        var d = floor(z).toInt()
        var m = ((z - d) * 60.0).roundToInt()
        if (m >= 60) { m -= 60; d += 1 }
        if (d >= 360) d -= 360
        return "%03d*%02d".format(d, m)
    }

    /** 解析 :GR# 返回的 HH:MM:SS / HH:MM.T 之类，得到小时 */
    fun parseRa(text: String): Double? {
        val parts = text.trim().split(":")
        if (parts.size < 2) return null
        val h = parts[0].trim().toDoubleOrNull() ?: return null
        val m = parts[1].trim().toDoubleOrNull() ?: return null
        val s = parts.getOrNull(2)?.trim()?.toDoubleOrNull() ?: 0.0
        return h + m / 60.0 + s / 3600.0
    }

    /** 解析 :GD# 返回的 sDD*MM:SS，得到度 */
    fun parseDec(text: String): Double? {
        val t = text.trim()
        val neg = t.startsWith("-")
        val body = t.removePrefix("+").removePrefix("-")
        val degPart = body.substringBefore("*").toDoubleOrNull() ?: return null
        val rest = body.substringAfter("*", "")
        val m = rest.substringBefore(":").trim().toDoubleOrNull() ?: 0.0
        val s = rest.substringAfter(":", "0").trim().toDoubleOrNull() ?: 0.0
        val v = degPart + m / 60.0 + s / 3600.0
        return if (neg) -v else v
    }
}
