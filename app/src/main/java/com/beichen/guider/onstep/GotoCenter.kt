package com.beichen.guider.onstep

import kotlin.math.cos
import kotlin.math.hypot

/**
 * 「GOTO 后自动解析居中」状态机（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 流程：
 *  1. 按当前指令坐标下发 GOTO（:Sr/:Sd/:MS）；
 *  2. 轮询赤道仪是否停稳（:D）：看到移动后再连续两次静止即到位；短位移/原地不动时等宽限期后直接认为到位；
 *  3. 停稳后等待 [settleMs]，由调用方拍照并解析出实际视场中心；
 *  4. 若实际中心与目标的偏差（天球切平面，东西/南北）超过 [toleranceArcsec]，
 *     把指令坐标朝偏差的反方向修正「指令 += 目标 − 实测」后重新 GOTO；
 *  5. 偏差进入容差即居中成功；最多尝试 [maxIterations] 次（含首次）。
 *
 * 注意：以「解析出的实际中心」闭环，所以赤道仪侧的指向模型偏差（极轴误差、对齐模型等
 * 系统性偏移）会在后续迭代中被自动抵消。解析结果与目标的坐标系必须一致（星表为 J2000）；
 * 赤道仪指令坐标若是 JNOW，可用 [run] 的 initialRaDeg/initialDecDeg 单独传入首次指令。
 */
class GotoCenter(
    private val toleranceArcsec: Double = 30.0,
    /** 最多 GOTO 次数（含首次）；默认 1 次初始 + 3 次修正 */
    private val maxIterations: Int = 4,
    /** 停稳后再等多久才拍照（避开赤道仪刚停的残余抖动/回差） */
    private val settleMs: Long = 1200,
    private val pollMs: Long = 400,
    /** GOTO 后最初多久没看到 :D 报移动就认为已到位（原地不动/极短位移/固件不报 :D） */
    private val startGraceMs: Long = 3000,
    /** 单次 GOTO 等待停稳的最长时间 */
    private val maxSlewMs: Long = 300_000,
    /** 转动状态查询连续无有效应答多久后判定「无法确认已停稳」并中止（不再盲等超时） */
    private val noReplyTimeoutMs: Long = 6000,
    /**
     * 解析中心与本次 GOTO 指令指向的最大允许偏差（角秒）。
     * 超过它说明星表误配或赤道仪根本没指向该天区，绝不据此下发修正 GOTO。
     */
    private val maxSolveOffsetArcsec: Double = 15.0 * 3600.0,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val pause: suspend (Long) -> Unit = { ms -> if (ms > 0) kotlinx.coroutines.delay(ms) },
) {
    sealed interface StartResult {
        data object Started : StartResult
        /** [message] 为已格式化好、可直接展示给用户的失败原因 */
        data class Rejected(val message: String) : StartResult
    }

    sealed interface Solved {
        data class Ok(val raDeg: Double, val decDeg: Double) : Solved
        data class Fail(val reason: String) : Solved
    }

    sealed interface Result {
        /** 已居中：实际中心与目标偏差 ≤ 容差 */
        data class Centered(
            val raDeg: Double, val decDeg: Double, val errorArcsec: Double, val iterations: Int,
        ) : Result

        /** 尝试次数用尽，仍偏离目标 */
        data class OffTarget(
            val errorArcsec: Double, val iterations: Int,
        ) : Result

        /** 某次 GOTO 被赤道仪拒绝（[message] 可直接展示） */
        data class GotoRejected(val iteration: Int, val message: String) : Result

        /** 某次 GOTO 后等待停稳超时（赤道仪一直报告在转动） */
        data class SlewTimeout(val iteration: Int, val waitedMs: Long) : Result

        /**
         * 某次 GOTO 后无法确认赤道仪已停稳：转动状态查询（:D）连续无应答或作答中断。
         * 与 [SlewTimeout] 不同，此时不知道架台是否还在转，调用方必须停止 GOTO 并提示检查架台/连接。
         */
        data class StopUnconfirmed(val iteration: Int, val waitedMs: Long) : Result

        /** 某次拍照/解析失败 */
        data class SolveFailed(val iteration: Int, val reason: String) : Result
    }

    /**
     * @param targetRaDeg 目标视场中心赤经（度，0–360，须与 [capture] 解析结果同一坐标系，通常是 J2000）
     * @param targetDecDeg 目标视场中心赤纬（度，-90–90，同上）
     * @param initialRaDeg 首次下发给赤道仪的赤经（度）；默认同目标。
     *   星图给的是 JNOW、解析星表是 J2000 时，首次指令可传 JNOW 坐标，闭环比较仍用 J2000 目标，
     *   修正量直接叠加到指令坐标上（偏差很小时两坐标系的方向差可忽略）。
     * @param initialDecDeg 首次下发给赤道仪的赤纬（度）；默认同目标
     * @param goto 下发一次 GOTO（含 :Sr/:Sd/:MS），返回是否已开始转动
     * @param moving 查询赤道仪是否在物理转动：true=移动中、false=静止、null=查询无应答
     * @param capture 用当前指令坐标作为附近解析起点，拍一帧并返回解析出的实际中心（与目标同坐标系）
     * @param onEvent 过程日志（每一步 GOTO/到位/解析偏差），调用方可写入 App 日志
     */
    suspend fun run(
        targetRaDeg: Double,
        targetDecDeg: Double,
        initialRaDeg: Double = targetRaDeg,
        initialDecDeg: Double = targetDecDeg,
        goto: suspend (raDeg: Double, decDeg: Double) -> StartResult,
        moving: suspend () -> Boolean?,
        capture: suspend (approxRaDeg: Double, approxDecDeg: Double) -> Solved,
        onEvent: (String) -> Unit = {},
    ): Result {
        val targetRa = normRa(targetRaDeg)
        val targetDec = targetDecDeg.coerceIn(-89.9, 89.9)
        var cmdRa = normRa(initialRaDeg)
        var cmdDec = initialDecDeg.coerceIn(-89.9, 89.9)
        var iteration = 0
        while (true) {
            iteration++
            val start = nowMs()
            onEvent("居中第 $iteration/$maxIterations 次 GOTO：指令 RA %.4f° Dec %.4f°".format(cmdRa, cmdDec))
            when (val r = goto(cmdRa, cmdDec)) {
                is StartResult.Rejected -> return Result.GotoRejected(iteration, r.message)
                StartResult.Started -> Unit
            }
            when (awaitSlewDoneOutcome(moving)) {
                AwaitOutcome.STOPPED -> Unit
                AwaitOutcome.TIMEOUT -> {
                    onEvent("居中第 $iteration 次等待到位超时（${maxSlewMs} ms）")
                    return Result.SlewTimeout(iteration, maxSlewMs)
                }
                AwaitOutcome.UNCONFIRMED -> {
                    val waited = nowMs() - start
                    onEvent("居中第 $iteration 次无法确认赤道仪已停稳（$waited ms 内转动状态查询无有效应答）")
                    return Result.StopUnconfirmed(iteration, waited)
                }
            }
            onEvent("居中第 $iteration 次已到位（%d ms），等待 %d ms 后拍照解析".format(nowMs() - start, settleMs))
            pause(settleMs)
            val solved = when (val s = capture(cmdRa, cmdDec)) {
                is Solved.Fail -> return Result.SolveFailed(iteration, s.reason)
                is Solved.Ok -> s
            }
            val dEast = wrapDeg(targetRa - normRa(solved.raDeg)) * cos(Math.toRadians(targetDec))
            val dNorth = targetDec - solved.decDeg
            val errArcsec = hypot(dEast, dNorth) * 3600.0
            onEvent(
                "居中第 $iteration 次解析：实测 RA %.4f° Dec %.4f°，偏差 %.1f″（东 %.1f″ / 北 %.1f″）".format(
                    solved.raDeg, solved.decDeg, errArcsec, dEast * 3600.0, dNorth * 3600.0
                )
            )
            // 解析结果与本次指令指向相差太远：星表误配或赤道仪没指向该天区，
            // 此时按偏差反推的修正量可能是几十度，绝不能据此继续转动赤道仪。
            val offFromCmdEast = wrapDeg(normRa(solved.raDeg) - cmdRa) * cos(Math.toRadians(cmdDec))
            val offFromCmdNorth = solved.decDeg - cmdDec
            val offFromCmdArcsec = hypot(offFromCmdEast, offFromCmdNorth) * 3600.0
            if (offFromCmdArcsec > maxSolveOffsetArcsec) {
                onEvent("居中第 $iteration 次解析结果与指令指向相差 %.1f°，超过上限 %.0f°，判定异常，不发送修正 GOTO".format(
                    offFromCmdArcsec / 3600.0, maxSolveOffsetArcsec / 3600.0))
                return Result.SolveFailed(
                    iteration,
                    "解析结果与 GOTO 指令指向相差 %.1f°，判定为误配或赤道仪指向异常（未发送修正 GOTO）；请检查单反焦距/像元/曝光、星表与赤道仪指向"
                        .format(offFromCmdArcsec / 3600.0)
                )
            }
            if (errArcsec <= toleranceArcsec) {
                return Result.Centered(normRa(solved.raDeg), solved.decDeg, errArcsec, iteration)
            }
            if (iteration >= maxIterations) {
                return Result.OffTarget(errArcsec, iteration)
            }
            // 实测相对目标向东偏 dEast、向北偏 dNorth：把指令目标同方向再挪这么多，实际指向就回到目标
            val cosDec = cos(Math.toRadians(cmdDec)).coerceAtLeast(0.01)
            cmdRa = normRa(cmdRa + dEast / cosDec)
            cmdDec = (cmdDec + dNorth).coerceIn(-89.9, 89.9)
        }
    }

    private enum class AwaitOutcome { STOPPED, TIMEOUT, UNCONFIRMED }

    /**
     * 等本次 GOTO 停稳，并区分「已停稳 / 一直转到超时 / 无法确认是否停稳」。
     * - 看到移动后，连续两次静止才返回 [AwaitOutcome.STOPPED]（过滤 :MS 刚下发还来不及起转时 :D 偶尔先回 0）；
     * - 一直没看到移动但 :D 有效回 0（原地不动/极小位移/已被限位拦住），等 [startGraceMs] 后返回 STOPPED；
     * - :D 无应答（null）**不算静止**：一直没收到有效应答、或转动中作答中断超过 [noReplyTimeoutMs]，
     *   返回 [AwaitOutcome.UNCONFIRMED]，由调用方停止 GOTO 并提示，绝不当作已到位去拍照；
     * - 持续有效报告在转动、超过 [maxSlewMs] 返回 [AwaitOutcome.TIMEOUT]。
     */
    private suspend fun awaitSlewDoneOutcome(moving: suspend () -> Boolean?): AwaitOutcome {
        val start = nowMs()
        var sawMoving = false
        var still = 0
        var lastValidAt = -1L
        while (true) {
            val m = moving()
            val t = nowMs()
            if (m == true) {
                sawMoving = true
                still = 0
                lastValidAt = t
            } else if (m == false) {
                lastValidAt = t
                if (sawMoving) {
                    still++
                    if (still >= 2) return AwaitOutcome.STOPPED
                } else if (t - start >= startGraceMs) {
                    return AwaitOutcome.STOPPED
                }
            }
            // 没有任何有效应答 → 从开始计；转动中作答中断 → 从最后一次有效应答计
            val silenceSince = if (lastValidAt < 0) start else maxOf(start, lastValidAt)
            if (t - silenceSince >= noReplyTimeoutMs) return AwaitOutcome.UNCONFIRMED
            if (t - start >= maxSlewMs) return AwaitOutcome.TIMEOUT
            pause(pollMs)
        }
    }

    /**
     * 等本次 GOTO 停稳（true=确认已停稳；false=超时或无法确认停稳）。
     * 需要区分失败原因时用 [run]，这里只给只关心成败的调用方/测试用。
     */
    suspend fun awaitSlewDone(moving: suspend () -> Boolean?): Boolean =
        awaitSlewDoneOutcome(moving) == AwaitOutcome.STOPPED

    companion object {
        fun normRa(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

        /** 归一化到 (-180, 180]，用于跨 0°/360° 的赤经求差 */
        fun wrapDeg(deg: Double): Double {
            var d = (deg + 180.0) % 360.0
            if (d < 0) d += 360.0
            return d - 180.0
        }
    }
}
