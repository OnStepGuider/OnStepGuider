package com.beichen.guider.polar

import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

enum class SweepDirection(val command: Char, val sign: Int, val label: String) {
    EAST('e', 1, "向东"), WEST('w', -1, "向西");

    fun distance(from: Double, to: Double) = sign * NinaAstro.normSignedDeg(to - from)
    fun target(from: Double, degrees: Double) = NinaAstro.normDeg(from + sign * degrees)
}

/** OnStep 的单轴手动移动指令。只在明确确认停止、跟踪和档位后启动，绝不下发 DEC 目标。 */
internal class PolarSweep(
    private val read: suspend (String) -> String?,
    private val send: suspend (String) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private suspend fun status(): OnStepCmd.Status {
        val raw = read(OnStepCmd.STATUS)?.trim()?.trimEnd('#')
        check(!raw.isNullOrBlank() && raw.length >= 4) { "无法确认赤道仪状态，请检查连接" }
        val status = OnStepCmd.parseStatus(raw)
        check(!status.parked && !status.slewing && status.tracking && status.mountType in listOf('E', 'K') &&
            status.trackingRate == OnStepCmd.TrackingRate.SIDEREAL && 'p' in raw && 'h' !in raw) {
            "请确认赤道仪处于赤道模式，已解除停泊并开启恒星速跟踪"
        }
        check(status.errorCode == 0) { "赤道仪状态异常（${status.errorCode}），请先检查限位和连接" }
        return status
    }

    private suspend fun ra(): Double {
        val hours = read(MountCmd.GET_RA)?.let { MountCmd.parseRa(it.trimEnd('#')) }
        check(hours != null && hours in 0.0..24.0) { "无法读取赤经，已中断转轴" }
        return hours * 15.0
    }

    suspend fun move(direction: SweepDirection, degrees: Double, gear: Int, progress: (Double) -> Unit) {
        require(degrees in 5.0..40.0 && gear in 7..8)
        val original = status()
        check(!original.guideActive) { "赤道仪正在移动或导星，请先停止" }
        val previous = original.guideRateSelect
        check(previous != null && previous in 0..9) { "无法读取移动档位，请改用手动采点" }
        val start = ra()
        val axis = direction.command
        var issued = false
        try {
            send(OnStepCmd.rateSelect(gear))
            check(status().guideRateSelect == gear) { "无法确认移动档位，请改用手动采点" }
            currentCoroutineContext().ensureActive()
            issued = true
            send(OnStepCmd.moveGuide(axis))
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
                    if (issued) {
                        send(OnStepCmd.stopAxis(axis))
                        // 写入链路并不代表电机已停。给固件留出减速时间，再确认状态。
                        pause(300)
                        if (runCatching { status() }.getOrNull()?.guideActive != false) {
                            send(OnStepCmd.STOP_ALL)
                            pause(300)
                            check(runCatching { status() }.getOrNull()?.guideActive == false) {
                                "无法确认已停轴，请立即检查架台并手动停机"
                            }
                        }
                    }
                } finally {
                    if (previous != gear) send(OnStepCmd.rateSelect(previous))
                }
            }
        }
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
