package com.beichen.guider.onstep

/**
 * OnStep 指令常量与状态解析。
 *
 * 每条指令都注明固件里的出处，方便你对着源码核：
 *  - 导星脉冲  : d = w/e/n/s，n = 毫秒 → Guide.command.cpp:26-49
 *  - 连续移动  : :Mw# :Me# :Mn# :Ms#（走到 GUIDE_TIME_LIMIT 自动停）→ Guide.command.cpp:52-75
 *  - 停止      : :Q# 全停，:Qw# / :Qe# / :Qn# / :Qs# 单轴停 → Guide.command.cpp:87-106
 *  - 读脉冲速率: :GX90# 返回 rateSelectToRate(pulseRateSelect)，单位「倍恒星时」→ Guide.command.cpp:16-19
 *  - 跟踪      : :Te# 开、:Td# 关、:TQ# 恒星时 → Mount.command.cpp:385-402
 *  - 状态      : :GU# 字母串 → Status.command.cpp:35-92
 *  - 赤经/赤纬 : :GR# / :GD# → Mount.command.cpp:36-59
 */
object OnStepCmd {

    const val STATUS = ":GU"
    const val RA = ":GR"
    const val DEC = ":GD"
    const val PIER_SIDE = ":Gm"
    const val PULSE_RATE = ":GX90"

    /** 固件版本（:GVN# → "4.24s" 之类）：用来确认对端真的是 OnStep，而不是回环/别的串口设备 */
    const val VERSION = ":GVN"

    const val TRACK_ON = ":Te"
    const val TRACK_OFF = ":Td"
    const val TRACK_SIDEREAL = ":TQ"
    const val TRACK_LUNAR = ":TL"
    const val TRACK_SOLAR = ":TS"
    const val TRACK_KING = ":TK"
    const val STOP_ALL = ":Q"

    /** OnStep 固件标准追踪速率 */
    enum class TrackingRate(
        val cmd: String,
        val label: String,
        val shortLabel: String,
        val desc: String,
    ) {
        SIDEREAL(TRACK_SIDEREAL, "恒星速", "恒星", "深空星云 · 恒星与行星"),
        LUNAR(TRACK_LUNAR, "月球速", "月球", "月面追踪与特写拍摄"),
        SOLAR(TRACK_SOLAR, "太阳速", "太阳", "日面拍摄（需配滤镜）"),
        KING(TRACK_KING, "King 速", "King", "含大气折射修正速率"),
    }

    /** 脉冲导星，dir 取 w/e/n/s，durationMs 为毫秒。大写 G 才会回 1/0。 */
    fun pulseGuide(dir: Char, durationMs: Int): String = ":MG$dir$durationMs"

    /** 连续导星速率移动，dir 取 w/e/n/s */
    fun moveGuide(dir: Char): String = ":M$dir"

    /**
     * 设手册移动档位 :Rn#，n=0..9（Guide.command.cpp:165）。
     * 注意：n ≤ 2（0.25×/0.5×/1×）会连带改写脉冲导星速率（同上文件 183-186 行）。
     */
    fun rateSelect(n: Int): String = ":R" + n.coerceIn(0, 9)

    /** 停单轴，dir 取 w/e/n/s */
    fun stopAxis(dir: Char): String = ":Q$dir"

    /**
     * 解析 :GX90# 的应答。固件回 rateSelectToRate() 的浮点，单位就是「倍恒星时」
     * （Guide.cpp:248-251 里 1X 返回 1.0F），不是角秒也不是 Hz。
     */
    fun parsePulseRateX(raw: String): Double? =
        raw.trim().substringBefore('#').toDoubleOrNull()?.takeIf { it > 0.0 && it < 1000.0 }

    data class Status(
        val raw: String,
        val tracking: Boolean,
        val slewing: Boolean,
        val parked: Boolean,
        val guideActive: Boolean,
        val pulseGuideActive: Boolean,
        val atHome: Boolean,
        val mountType: Char?,
        val pierSide: Char?,
        val pulseRateSelect: Int?,
        val guideRateSelect: Int?,
        val errorCode: Int?,
        val trackingRate: TrackingRate = TrackingRate.SIDEREAL,
    ) {
        fun describe(): String {
            val sb = StringBuilder()
            sb.append(if (tracking) "跟踪中" else "未跟踪")
            if (slewing) sb.append(" · 转动中")
            if (parked) sb.append(" · 已停泊")
            if (atHome) sb.append(" · 在 Home")
            if (pulseGuideActive) sb.append(" · 脉冲导星")
            else if (guideActive) sb.append(" · 导星中")
            mountType?.let {
                sb.append(" · ")
                sb.append(
                    when (it) {
                        'E' -> "GEM"
                        'K' -> "叉臂"
                        'A' -> "地平式"
                        'L' -> "ALTALT"
                        else -> it.toString()
                    }
                )
            }
            pierSide?.let {
                sb.append(" · 子午线侧 ")
                sb.append(if (it == 'T') "东" else if (it == 'W') "西" else "无")
            }
            pulseRateSelect?.let { sb.append(" · 脉冲档 ").append(it) }
            errorCode?.let { if (it != 0) sb.append(" · 错误码 ").append(it) }
            return sb.toString()
        }
    }

    fun parseStatus(raw: String): Status {
        val s = raw.trim()
        val letters = s.filter { it.isLetter() }
        // Status.command.cpp:86-90 末尾依次追加：脉冲导星档、导星档、通用错误码。
        // 固件写的是 '0' + errorCode，因此错误码 10..15 会变成 ':' ';' '<' '=' '>' '?'，
        // 不能简单用 digitToInt()（会抛 NumberFormatException）。
        val tail = s.takeLast(3)
        fun code(c: Char?): Int? {
            if (c == null) return null
            return when (c) {
                in '0'..'9' -> c - '0'
                in ':'..'?' -> c - ':' + 10
                else -> null
            }
        }
        val pulse = code(tail.getOrNull(0))
        val guide = code(tail.getOrNull(1))
        val err = code(tail.getOrNull(2))
        val rate = when {
            s.contains('(') -> TrackingRate.LUNAR
            letters.contains('O') -> TrackingRate.SOLAR
            letters.contains('k') -> TrackingRate.KING
            else -> TrackingRate.SIDEREAL
        }
        return Status(
            raw = s,
            tracking = !letters.contains('n'),
            slewing = !letters.contains('N'),
            parked = letters.contains('P'),
            guideActive = letters.contains('g') || letters.contains('G'),
            pulseGuideActive = letters.contains('G'),
            atHome = letters.contains('H'),
            mountType = listOf('E', 'K', 'A', 'L').firstOrNull { letters.contains(it) },
            pierSide = listOf('T', 'W', 'o').firstOrNull { letters.contains(it) },
            pulseRateSelect = pulse,
            guideRateSelect = guide,
            errorCode = err,
            trackingRate = rate,
        )
    }
}
