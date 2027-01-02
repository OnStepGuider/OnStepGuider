package com.beichen.guider.polar

import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

    private suspend fun readRa(): Double? {
        val hours = query(MountCmd.GET_RA)?.takeIf { RA_FORMAT.matches(it) }?.let(MountCmd::parseRa)
        return hours?.takeIf { it in 0.0..24.0 }?.times(15.0)
    }

    private suspend fun ra(): Double = checkNotNull(readRa()) { "无法读取赤经，已中断转轴" }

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
    ): Move = traverse(direction, degrees, gear, onStopping, progress)

    /** 一次按住只走一段。松手取消读数等待，等待停轴清理完成后才交还采点权。 */
    suspend fun jog(
        direction: SweepDirection, degrees: Double, released: Deferred<Unit>,
        atBoundary: (Double) -> Boolean, onStopping: () -> Unit,
    ) = coroutineScope {
        val driver = launch {
            pause(180) // 避免滚动面板、误触和短点启动电机
            if (!released.isCompleted) traverse(direction, degrees, 7, onStopping, {}, atBoundary)
        }
        val handle = released.invokeOnCompletion { driver.cancel() }
        try { driver.join() } finally { handle.dispose() }
    }

    private suspend fun traverse(
        direction: SweepDirection, degrees: Double, gear: Int, onStopping: () -> Unit,
        progress: (Double) -> Unit, atBoundary: ((Double) -> Boolean)? = null,
    ): Move {
        require(degrees in 5.0..40.0 && gear in 7..8)
        val original = status()
        check(!original.guideActive) { "赤道仪正在移动或导星，请先停止" }
        val previous = original.guideRateSelect
        // :R0 至 :R9 无法恢复 OnStepX 的自定义速率，自动转轴前先拦截。
        check(previous != 10) { "当前为自定义移动速率，请改用手动采点或先选择固定档位" }
        check(previous != null && previous in 0..9) { "无法读取移动档位，请改用手动采点" }
        val start = ra()
        val move = Move(start, direction, degrees)
        if (atBoundary?.invoke(start) == true) return move
        val motionContext = currentCoroutineContext()
        var issued = false
        var reachedTarget = false
        try {
            check(send(OnStepCmd.rateSelect(gear))) { "移动档位写入失败，请检查连接" }
            val ready = status()
            check(!ready.guideActive && ready.guideRateSelect == gear) { "无法确认静止状态和移动档位，请检查架台" }
            currentCoroutineContext().ensureActive()
            issued = true
            check(send(OnStepCmd.moveGuide(direction.command))) { "转轴指令写入失败，请检查连接" }
            var last = 0.0
            var changed = now()
            var legStart = changed
            var legFrom = 0.0
            var seenMotion = false
            val motionDeadline = changed + 300_000L
            var first = true
            while (true) {
                // 两条慢回包不能叠加突破 5 秒无进展或 5 分钟总时限。
                val deadline = minOf(changed + 5_000L, motionDeadline)
                val current = withTimeoutOrNull(deadline - now()) {
                    if (!first) {
                        val s = status()
                        if (gear == 7) {
                            check(s.guideRateSelect == gear && !s.pulseGuideActive) { "转轴档位或导星状态已变化，已中止" }
                            check(!seenMotion || s.guideActive) { "架台提前停止转轴，未自动重启。请检查移动时限或手动停止状态" }
                            seenMotion = s.guideActive
                        }
                    }
                    pause(180)
                    ra()
                }
                check(current != null && now() < deadline) {
                    when {
                        deadline == motionDeadline -> "转轴超时，请检查架台"
                        last == 0.0 -> "赤经轴未启动，5 秒内未确认位移，请检查架台"
                        else -> "转轴中断，5 秒内未确认赤经继续变化，请检查架台及移动时限"
                    }
                }
                first = false
                val moved = direction.distance(start, current)
                check(moved >= -0.25 && moved >= last - 0.25) { "赤经移动方向异常，请检查安装及方向设置" }
                check(moved <= degrees + 3.0) { "赤经移动超过目标范围，请检查架台" }
                progress(moved)
                if (atBoundary != null && (atBoundary(current) || now() - legStart >= SLOW_LEG_MS)) break
                if (moved >= degrees) {
                    reachedTarget = true
                    break
                }
                if (moved > last + 0.01) {
                    last = moved
                    changed = now()
                }
                // OnStepX 可将单次 :Me/:Mw 限制为 10 秒，48× 时约 2°。
                // 只在仍有明确运动和进展时主动分段，绝不对意外停转或超时发重试。
                if (gear == 7 && now() - legStart >= SLOW_LEG_MS) {
                    val running = status()
                    check(running.guideActive && !running.pulseGuideActive && running.guideRateSelect == gear &&
                        seenMotion && moved - legFrom >= 0.25 && now() - changed < 1000 &&
                        now() - legStart < 9500 && now() < motionDeadline) {
                        "无法确认慢速转轴仍正常进行，已中止。请检查架台及移动时限"
                    }
                    issued = false
                    withContext(NonCancellable) {
                        stopAndConfirm(move, onStopping, intermediate = true) { false }
                    }
                    currentCoroutineContext().ensureActive()
                    val stopped = direction.distance(start, ra())
                    pause(300)
                    val verified = direction.distance(start, ra())
                    val idle = status()
                    check(!idle.guideActive && idle.guideRateSelect == gear &&
                        abs(verified - stopped) <= STABLE_DEG && verified in (last - STABLE_DEG)..(moved + 0.5)) {
                        "慢速分段停轴后位置或状态异常，已停止转轴"
                    }
                    log("慢速分段停稳，累计 %.2f° / %.1f°".format(verified, degrees))
                    progress(verified)
                    if (verified >= degrees) break
                    currentCoroutineContext().ensureActive()
                    check(now() < motionDeadline) { "转轴超时，请检查架台" }
                    last = verified
                    legFrom = verified
                    first = true
                    seenMotion = false
                    legStart = now()
                    changed = legStart
                    issued = true
                    check(send(OnStepCmd.moveGuide(direction.command))) { "转轴指令写入失败，请检查连接" }
                }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    if (issued) stopAndConfirm(move, onStopping) {
                        reachedTarget && gear == 8 && motionContext.isActive
                    }
                } finally {
                    if (previous != gear && !send(OnStepCmd.rateSelect(previous))) log("恢复移动档位 $previous 失败，请检查架台")
                }
            }
        }
        currentCoroutineContext().ensureActive()
        return move
    }

    // 停轴没有设备应答。第一次复查异常立即补全停，之后只读状态，给固件留出减速时间。
    // 本阶段只确认命令已发出、运动标志已清除和跟踪正常。曝光还必须通过下面的坐标检查。
    private suspend fun stopAndConfirm(
        move: Move, onStopping: () -> Unit, intermediate: Boolean = false, allowExtraWait: () -> Boolean,
    ) {
        val started = now()
        val axis = move.direction.command
        val axisSent = send(OnStepCmd.stopAxis(axis))
        var allSent: Boolean? = null
        suspend fun stopAll() {
            allSent = send(OnStepCmd.STOP_ALL)
            log("停轴 +${now() - started}ms · 全停${if (allSent == true) "已写出" else "写入失败"}")
        }
        if (!axisSent) stopAll()
        log("赤经停轴 :Q$axis# ${if (axisSent) "已写出" else "写入失败"}")
        onStopping()
        var cleanStop = axisSent
        var reason = "架台状态读取超时"
        val confirmed = withTimeoutOrNull(started + FAST_STOP_LIMIT_MS - now()) {
            var lastRaw: String? = null
            var first = true
            var braking = false
            var extended = false
            while (now() - started < FAST_STOP_LIMIT_MS) {
                // 按上一条有效回包决定本次查询的截止时间，避免在第 5 秒截断正在返回的 GU。
                val limitMs = if (braking && allowExtraWait()) FAST_STOP_LIMIT_MS else STOP_LIMIT_MS
                val remaining = started + limitMs - now()
                if (remaining <= 0) break
                val raw = withTimeoutOrNull(remaining) {
                    pause(if (first) 300 else 250)
                    if (now() - started < limitMs) query(OnStepCmd.STATUS) else null
                }
                if (now() - started >= limitMs) break
                if (first || raw != lastRaw) log("停轴 +${now() - started}ms · GU ${raw ?: "无回包"}")
                lastRaw = raw
                val s = decode(raw)
                val failure = s?.let(::fault)
                if (intermediate && (s == null || s.pulseGuideActive || s.guideRateSelect != 7 ||
                        trackingIssue(s) != null)) cleanStop = false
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
                // 只有正常到位后仍报告手动移动的 R8 档可多等。脉冲导星、回转或失联都不能据此放行。
                braking = axisSent && allSent == true && s != null && s.guideActive && !s.pulseGuideActive &&
                    s.guideRateSelect == 8 && trackingIssue(s) == null
                if (now() - started >= STOP_LIMIT_MS) {
                    if (!braking || !allowExtraWait()) break
                    if (!extended) {
                        extended = true
                        log("停轴 +${now() - started}ms · 半速档仍报告移动，继续核对状态和赤经，停轴确认总时限 ${FAST_STOP_LIMIT_MS / 1000} 秒")
                    }
                    val position = readRa()
                    if (position == null) {
                        reason = "减速期间无法读取赤经"
                        break
                    }
                    val travel = move.direction.distance(move.from, position)
                    if (!Move.withinTarget(travel, move.target)) {
                        reason = "减速期间赤经位移 %.2f°，目标 %.1f°，请核对方向和限位".format(travel, move.target)
                        break
                    }
                }
            }
            false
        }
        if (confirmed == true) {
            check(!intermediate || (cleanStop && allSent != false)) { "分段停轴时通信或架台状态异常，已取消后续转轴" }
            return
        }
        log("停轴 +${now() - started}ms · $reason")
        if (allSent != true) stopAll()
        error("$reason。无法确认停轴和跟踪状态，请立即检查架台并手动停机")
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
        const val SLOW_LEG_MS = 8_000L
        const val STOP_LIMIT_MS = 5000L
        const val FAST_STOP_LIMIT_MS = 15_000L
        const val STABLE_DEG = 0.01
        val RA_FORMAT = Regex("""\d{1,2}:[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
        val DEC_FORMAT = Regex("""[+-]?\d{1,3}\*[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
    }
}
