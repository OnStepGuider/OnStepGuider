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
    private suspend fun readStatusRaw() = read(OnStepCmd.STATUS)?.trim()?.trimEnd('#')

    private fun parseStatus(raw: String?): OnStepCmd.Status? {
        if (raw.isNullOrBlank()) return null
        val status = OnStepCmd.parseStatus(raw)
        // 防止串口迟到的坐标、空包或半截状态被当作已停轴。
        return status.takeIf { it.mountType != null && it.pulseRateSelect in 0..9 &&
            it.guideRateSelect in 0..9 && it.errorCode != null }
    }

    private fun trackingIssue(status: OnStepCmd.Status): String? = when {
        status.errorCode != 0 -> "赤道仪状态异常（${status.errorCode}），请检查限位和连接"
        status.parked || 'p' !in status.raw -> "赤道仪未解除停泊"
        'h' in status.raw -> "赤道仪正在回零"
        status.mountType != 'E' && status.mountType != 'K' -> "请确认赤道仪处于赤道模式"
        status.slewing -> "赤道仪仍在回转"
        !status.tracking || status.trackingRate != OnStepCmd.TrackingRate.SIDEREAL -> "未确认恒星速跟踪"
        else -> null
    }

    private suspend fun status(): OnStepCmd.Status {
        val state = checkNotNull(parseStatus(readStatusRaw())) { "无法确认赤道仪状态，请检查连接" }
        trackingIssue(state)?.let { error(it) }
        return state
    }

    private suspend fun ra(): Double {
        val hours = read(MountCmd.GET_RA)?.let { MountCmd.parseRa(it.trimEnd('#')) }
        check(hours != null && hours in 0.0..24.0) { "无法读取赤经，已中断转轴" }
        return hours * 15.0
    }

    suspend fun move(
        direction: SweepDirection, degrees: Double, gear: Int,
        onStopping: () -> Unit = {}, progress: (Double) -> Unit,
    ) {
        require(degrees in 5.0..40.0 && gear in 7..8)
        val original = status()
        check(!original.guideActive) { "赤道仪正在移动或导星，请先停止" }
        val previous = original.guideRateSelect
        check(previous != null && previous in 0..9) { "无法读取移动档位，请改用手动采点" }
        val start = ra()
        val axis = direction.command
        var issued = false
        try {
            check(send(OnStepCmd.rateSelect(gear))) { "移动档位指令未发出，请检查连接" }
            val ready = status()
            check(!ready.guideActive && ready.guideRateSelect == gear) { "无法确认静止状态和移动档位，请检查架台" }
            currentCoroutineContext().ensureActive()
            issued = true
            check(send(OnStepCmd.moveGuide(axis))) { "转轴指令写入失败，请检查连接" }
            var last = 0.0
            val began = now()
            var changed = began
            while (true) {
                pause(180)
                val moved = direction.distance(start, ra())
                check(moved >= -0.25 && moved >= last - 0.25) { "赤经移动方向异常，请检查安装及方向设置" }
                check(moved <= degrees + 3.0) { "赤经移动超过目标范围，请检查架台" }
                progress(moved)
                if (moved >= degrees) break
                if (moved > last + 0.01) {
                    last = moved
                    changed = now()
                }
                check(now() - changed < 5000 && now() - began < 300000) { "转轴未启动、意外停止或超时，请检查限位" }
                status()
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    if (issued) stopAndConfirm(axis, onStopping)
                } finally {
                    if (previous != gear && !send(OnStepCmd.rateSelect(previous))) {
                        log("未能恢复移动档位 $previous，请检查连接和档位")
                    }
                }
            }
        }
    }

    // :Qe/:Qw 和 :Q 都没有应答。OnStepX 在减速期间可以继续报告 g。
    // 仍在首次复查异常时立即全停，只延长复查窗口，不延迟发出停止指令。
    private suspend fun stopAndConfirm(axis: Char, onStopping: () -> Unit) {
        val axisSent = send(OnStepCmd.stopAxis(axis))
        val start = now()
        var allSent = false
        suspend fun stopAll() {
            allSent = send(OnStepCmd.STOP_ALL)
            log(if (allSent) "已发送全停指令 :Q#，继续确认停轴" else "全停指令 :Q# 写入失败")
            check(axisSent || allSent) { "停轴指令写入失败，请立即检查架台并手动停机" }
        }
        if (!axisSent) stopAll()
        onStopping()
        val deadline = start + 4000L
        var idleCount = 0
        var last: String? = null
        var reason = "未收到有效状态"
        while (now() < deadline) {
            pause(minOf(300L, deadline - now()).coerceAtLeast(0))
            val remaining = deadline - now()
            if (remaining <= 0) break
            val reply = withTimeoutOrNull(remaining) { readStatusRaw() }
            val state = parseStatus(reply)
            val raw = state?.raw ?: if (reply.isNullOrBlank()) "无应答" else "无效回包 ${reply.take(48)}"
            if (raw != last) log("停轴复查 +${now() - start} ms · :GU# $raw")
            last = raw
            val issue = state?.let(::trackingIssue)
            if (state != null && !state.guideActive && issue == null) {
                if (++idleCount == 2) {
                    log("已确认停轴，用时 ${now() - start} ms，继续核对坐标稳定性")
                    return
                }
                reason = "未连续确认静止"
                continue
            }
            idleCount = 0
            reason = issue ?: if (state == null) "状态查询超时或回包不完整" else "赤道仪仍报告移动"
            if (!allSent) stopAll()
            if (state != null && (state.errorCode != 0 || state.parked || 'p' !in state.raw || 'h' in state.raw)) {
                error("停轴时$reason，请立即检查架台并手动停机")
            }
        }
        error("无法确认已停轴（$reason），请立即检查架台并手动停机")
    }

    /** 稳定窗口同时约束相邻位移和累计漂移。读取失败、跟踪停止均不允许采样。 */
    suspend fun settled(timeoutMs: Long = 30_000): PolarAlignSolver.SkyPoint {
        val deadline = now() + timeoutMs
        var anchor: PolarAlignSolver.SkyPoint? = null
        var since = now()
        while (now() < deadline) {
            val status = status()
            val dec = read(MountCmd.GET_DEC)?.let { MountCmd.parseDec(it.trimEnd('#')) }
            check(dec != null && dec in -90.0..90.0) { "无法读取赤纬" }
            val position = PolarAlignSolver.SkyPoint(ra(), dec)
            val ref = anchor
            if (status.guideActive || ref == null ||
                abs(NinaAstro.normSignedDeg(ref.raDeg - position.raDeg)) > 0.01 ||
                abs(ref.decDeg - dec) > 0.01) {
                anchor = if (status.guideActive) null else position
                since = now()
            } else if (now() - since >= 3000) return position
            pause(300)
        }
        error("架台未稳定，已停止采点")
    }
}
