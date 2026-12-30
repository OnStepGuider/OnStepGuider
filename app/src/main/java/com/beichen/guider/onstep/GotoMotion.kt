package com.beichen.guider.onstep

import kotlin.math.abs
import kotlin.math.min

/** 星图自动居中专用。每次 GOTO 后重新取样，不使用界面缓存的赤经、赤纬。 */
internal class GotoMotion(private val read: suspend (String) -> String?) {
    enum class Sample(val moving: Boolean?, val detail: String) {
        SLEWING(true, "赤道仪正在回转"),
        ACTIVE(true, "架台仍报告运动或导星"),
        DRIFT(true, "指向仍在变化"),
        IDLE(false, "本次读数静止"),
        NO_DISTANCE(null, "转动状态无应答或格式异常"),
        NO_STATUS(null, "架台状态无应答或格式异常"),
        BLOCKED(null, "架台报错、停泊或回零中"),
        NO_POSITION(null, "赤经或赤纬无应答或格式异常"),
    }

    private data class Position(val raDeg: Double, val decDeg: Double) {
        fun changedFrom(other: Position): Boolean {
            val delta = abs(raDeg - other.raDeg)
            // 单独比较两轴，天极附近也不能把仍在转动的赤经轴当作静止。
            return min(delta, 360.0 - delta) > STABLE_DEG || abs(decDeg - other.decDeg) > STABLE_DEG
        }
    }

    var last: Sample? = null
        private set
    private var anchor: Position? = null

    fun reset() {
        last = null
        anchor = null
    }

    suspend fun poll(): Boolean? {
        val sample = sample()
        last = sample
        if (sample != Sample.IDLE) anchor = null
        return sample.moving
    }

    /** 解算期间可能经过几十秒，不能把重新停稳后的另一处指向作为旧帧的基准。 */
    suspend fun stillAtCapturePosition(): Boolean =
        anchor != null && last == Sample.IDLE && poll() == false

    private suspend fun sample(): Sample {
        when (MountCmd.parseGotoMoving(read(MountCmd.IS_MOVING))) {
            true -> return Sample.SLEWING
            null -> return Sample.NO_DISTANCE
            false -> Unit
        }
        // 上一条裸数字应答迟到的 '#' 也可能被 :D 收到。必须用独立的完整 :GU 复核。
        val status = parseStatus(read(OnStepCmd.STATUS)) ?: return Sample.NO_STATUS
        if (status.errorCode != 0 || 'p' !in status.raw || 'h' in status.raw || 'w' in status.raw) return Sample.BLOCKED
        if (status.slewing || status.guideActive) return Sample.ACTIVE

        val ra = read(OnStepCmd.RA)?.trim()?.removeSuffix("#")?.takeIf(RA::matches)
            ?.let(MountCmd::parseRa)?.takeIf { it in 0.0..24.0 } ?: return Sample.NO_POSITION
        val dec = read(OnStepCmd.DEC)?.trim()?.removeSuffix("#")?.takeIf(DEC::matches)
            ?.let(MountCmd::parseDec)?.takeIf { it in -90.0..90.0 } ?: return Sample.NO_POSITION
        val position = Position(ra * 15.0, dec)
        val first = anchor
        if (first == null) anchor = position
        else if (position.changedFrom(first)) return Sample.DRIFT
        // 第一个读数只建立基准。GotoCenter 必须连续多次读到静止，且在曝光前复查。
        return Sample.IDLE
    }

    companion object {
        fun parseStatus(raw: String?): OnStepCmd.Status? =
            raw?.trim()?.removeSuffix("#")?.takeIf(STATUS::matches)?.let(OnStepCmd::parseStatus)

        private const val STABLE_DEG = 0.01
        // 末三位为脉冲档、移动档、错误码。OnStepX 将自定义移动档写为 '0' + 10，即 ':'。
        // 只有倒数第二位的 ':' 表示自定义速率，末位的 ':' 仍是错误码 10。
        private val STATUS = Regex("""n?N?[pIPF][ReHhBSGgrst(Okwvuza/,~;^]*[EKAL][TWo][0-9][0-9:][0-?]""")
        private val RA = Regex("""\d{1,2}:[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
        private val DEC = Regex("""[+-]?\d{1,2}\*[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
    }
}
