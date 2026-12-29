package com.beichen.guider.polar

import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

enum class SweepDirection(val command: Char, val sign: Int, val label: String) {
    EAST('e', 1, "向东"), WEST('w', -1, "向西");

    fun distance(from: Double, to: Double) = sign * NinaAstro.normSignedDeg(to - from)
    fun target(from: Double, degrees: Double) = NinaAstro.normDeg(from + sign * degrees)
}

/** OnStep 的单轴手动移动指令。只在明确确认停止、跟踪和档位后启动，绝不下发 DEC 目标。 */
internal class PolarSweep(
    private val read: suspend (String) -> String?,
    private val send: suspend (String) -> Boolean,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val log: (String) -> Unit = {},
) {
    // OnStep 的指令回包可能迟到。坐标、半截状态、单字节应答都不能用来确认静止。
    private suspend fun query(command: String): String? {
        val raw = read(command)?.trim()?.trimEnd('#')
        currentCoroutineContext().ensureActive()
        return raw
    }

    private fun decode(raw: String?): OnStepCmd.Status? {
        if (raw.isNullOrBlank()) return null
        return OnStepCmd.parseStatus(raw).takeIf {
            it.mountType != null && it.errorCode != null &&
                it.pulseRateSelect in 0..9 && it.guideRateSelect in 0..10
        }
    }

    private fun fault(s: OnStepCmd.Status): String? = when {
        s.errorCode != 0 -> "架台错误码 ${s.errorCode}，请检查限位和设备状态"
        s.parked || 'p' !in s.raw -> "架台未解除停泊"
        'h' in s.raw -> "架台正在回零"
        s.mountType != 'E' && s.mountType != 'K' -> "请确认架台处于赤道模式"
        else -> null
    }

    private fun trackingIssue(s: OnStepCmd.Status): String? = when {
        s.slewing -> "架台仍在回转"
        !s.tracking -> "恒星跟踪已关闭"
        s.trackingRate != OnStepCmd.TrackingRate.SIDEREAL -> "架台未使用恒星速跟踪"
        else -> null
    }

    private suspend fun status(): OnStepCmd.Status {
        val s = checkNotNull(decode(query(OnStepCmd.STATUS))) { "架台状态回包缺失或无效，请检查连接" }
        (fault(s) ?: trackingIssue(s))?.let { error(it) }
        return s
    }

    /** 只允许明确开始新一轮测量或选择天区时开启跟踪。运行中跟踪意外关闭则中止。 */
    suspend fun ensureTracking() {
        fun idle(raw: String?): OnStepCmd.Status {
            val s = checkNotNull(decode(raw)) { "无法确认架台状态，请检查连接" }
            fault(s)?.let { error(it) }
            check(!s.slewing && !s.guideActive) { "请先停止导星和回转" }
            return s
        }
        val original = idle(query(OnStepCmd.STATUS))
        if (trackingIssue(original) == null) return
        if (original.trackingRate != OnStepCmd.TrackingRate.SIDEREAL) query(MountCmd.RATE_SIDEREAL)
        if (!original.tracking) query(MountCmd.TRACK_ENABLE)
        repeat(3) {
            if (it > 0) pause(150)
            if (trackingIssue(idle(query(OnStepCmd.STATUS))) == null) return
        }
        error("无法确认恒星速跟踪，请检查赤道仪")
    }

    private suspend fun ra(): Double {
        val hours = query(MountCmd.GET_RA)?.takeIf { RA_FORMAT.matches(it) }?.let(MountCmd::parseRa)
        check(hours != null && hours in 0.0..24.0) { "无法读取赤经，已中断转轴" }
        return hours * 15.0
    }

    /** 以启动前的架台读数为准。减速距离和赤经跨零都要计入最终行程。 */
    data class Move(val from: Double, val direction: SweepDirection, val target: Double) {
        companion object {
            fun withinTarget(travelled: Double, target: Double) = travelled in target - 1.0..target + 3.0
        }

        fun verify(raDeg: Double): Double {
            val travelled = direction.distance(from, raDeg)
            check(withinTarget(travelled, target)) {
                "停稳后赤经位移 %.2f°，目标 %.1f°，请核对方向和限位".format(travelled, target)
            }
            return travelled
        }
    }

    suspend fun move(
        direction: SweepDirection, degrees: Double, gear: Int,
        onStopping: () -> Unit = {}, progress: (Double) -> Unit,
    ): Move {
        require(degrees in 5.0..40.0 && gear in 7..8)
        val original = status()
        check(!original.guideActive) { "赤道仪正在移动或导星，请先停止" }
        val previous = original.guideRateSelect
        // :R0 至 :R9 无法恢复 OnStepX 的自定义速率，自动转轴前先拦截。
        check(previous != 10) { "当前为自定义移动速率，请改用手动采点或先选择固定档位" }
        check(previous != null && previous in 0..9) { "无法读取移动档位，请改用手动采点" }
        val start = ra()
        val axis = direction.command
        var issued = false
        try {
            check(send(OnStepCmd.rateSelect(gear))) { "移动档位写入失败，请检查连接" }
            val ready = status()
            check(!ready.guideActive && ready.guideRateSelect == gear) { "无法确认静止状态和移动档位，请检查架台" }
            currentCoroutineContext().ensureActive()
            issued = true
            check(send(OnStepCmd.moveGuide(axis))) { "转轴指令写入失败，请检查连接" }
            var last = 0.0
            var changed = now()
            val motionDeadline = changed + 300_000L
            var first = true
            while (true) {
                // 两条慢回包不能叠加突破 5 秒无进展或 5 分钟总时限。
                val deadline = minOf(changed + 5_000L, motionDeadline)
                val current = withTimeoutOrNull(deadline - now()) {
                    if (!first) status()
                    pause(180)
                    ra()
                }
                check(current != null && now() < deadline) {
                    when {
                        deadline == motionDeadline -> "转轴超时，请检查架台"
                        last == 0.0 -> "赤经轴未启动，请检查限位"
                        else -> "转轴中断，请检查限位"
                    }
                }
                first = false
                val moved = direction.distance(start, current)
                check(moved >= -0.25 && moved >= last - 0.25) { "赤经移动方向异常，请检查安装及方向设置" }
                check(moved <= degrees + 3.0) { "赤经移动超过目标范围，请检查架台" }
                progress(moved)
                if (moved >= degrees) break
                if (moved > last + 0.01) {
                    last = moved
                    changed = now()
                }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    if (issued) stopAndConfirm(axis, onStopping)
                } finally {
                    if (previous != gear && !send(OnStepCmd.rateSelect(previous))) log("恢复移动档位 $previous 失败，请检查架台")
                }
            }
        }
        currentCoroutineContext().ensureActive()
        return Move(start, direction, degrees)
    }

    // 停轴没有设备应答。第一次复查异常立即补全停，之后只读状态，给固件留出减速时间。
    // 本阶段只确认命令已发出、运动标志已清除和跟踪正常。曝光还必须通过下面的坐标检查。
    private suspend fun stopAndConfirm(axis: Char, onStopping: () -> Unit) {
        val started = now()
        val axisSent = send(OnStepCmd.stopAxis(axis))
        var allSent: Boolean? = null
        suspend fun stopAll() {
            allSent = send(OnStepCmd.STOP_ALL)
            log("停轴 +${now() - started}ms · 全停${if (allSent == true) "已写出" else "写入失败"}")
        }
        if (!axisSent) stopAll()
        log("赤经停轴 :Q$axis# ${if (axisSent) "已写出" else "写入失败"}")
        onStopping()
        var reason = "架台状态读取超时"
        val confirmed = withTimeoutOrNull(STOP_LIMIT_MS) {
            var lastRaw: String? = null
            var first = true
            while (now() - started < STOP_LIMIT_MS) {
                pause(if (first) 300 else 250)
                if (now() - started >= STOP_LIMIT_MS) break
                val raw = query(OnStepCmd.STATUS)
                if (first || raw != lastRaw) log("停轴 +${now() - started}ms · GU ${raw ?: "无回包"}")
                lastRaw = raw
                val s = decode(raw)
                val failure = s?.let(::fault)
                reason = when {
                    !axisSent && allSent != true -> "停轴指令未写出"
                    s == null -> if (raw.isNullOrBlank()) "架台无回包，请检查连接" else "架台状态回包无效"
                    failure != null -> failure
                    s.guideActive -> "架台仍报告移动或导星"
                    else -> trackingIssue(s) ?: return@withTimeoutOrNull true
                }
                if (allSent == null) stopAll()
                if (failure != null || (!axisSent && allSent != true)) break
                first = false
            }
            false
        }
        if (confirmed != true) {
            if (allSent != true) stopAll()
            error("$reason。无法确认停轴和跟踪状态，请立即检查架台并手动停机")
        }
    }

    // 天极附近（含 +90° 占位读数）球面距离会掩盖赤经轴的实际移动。
    private fun changed(a: PolarAlignSolver.SkyPoint, b: PolarAlignSolver.SkyPoint): Boolean =
        PlateSolveMath.separationDeg(a.raDeg, a.decDeg, b.raDeg, b.decDeg) > STABLE_DEG ||
            abs(NinaAstro.normSignedDeg(a.raDeg - b.raDeg)) > STABLE_DEG

    var decResolutionArcsec = 1.0
        private set

    suspend fun settled(timeoutMs: Long = 30_000, move: Move? = null): PolarAlignSolver.SkyPoint {
        val deadline = now() + timeoutMs
        var anchor: PolarAlignSolver.SkyPoint? = null
        var previous: PolarAlignSolver.SkyPoint? = null
        var since = now()
        while (now() < deadline) {
            val status = status()
            val rawDec = checkNotNull(query(MountCmd.GET_DEC)?.takeIf { DEC_FORMAT.matches(it) }) { "赤纬回包无效" }
            val dec = MountCmd.parseDec(rawDec)
            check(dec != null && dec in -90.0..90.0) { "无法读取赤纬" }
            val position = PolarAlignSolver.SkyPoint(ra(), dec)
            if (now() >= deadline) break
            if (status.guideActive || anchor == null || previous == null ||
                changed(previous, position) || changed(anchor, position)) {
                anchor = if (status.guideActive) null else position
                since = now()
            } else if (now() - since >= 3000) {
                decResolutionArcsec = when {
                    ':' in rawDec -> 1.0
                    '.' in rawDec -> 6.0
                    else -> 60.0
                }
                if (move != null) log("停稳后赤经位移 %.2f° / %.1f°".format(move.verify(position.raDeg), move.target))
                return position
            }
            previous = position
            pause(250)
        }
        error("架台未稳定，已停止采点")
    }

    private companion object {
        const val STOP_LIMIT_MS = 5000L
        const val STABLE_DEG = 0.01
        val RA_FORMAT = Regex("""\d{1,2}:[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
        val DEC_FORMAT = Regex("""[+-]?\d{1,3}\*[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
    }
}
