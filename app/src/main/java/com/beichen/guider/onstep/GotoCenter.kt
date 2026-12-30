package com.beichen.guider.onstep

import com.beichen.guider.polar.NinaAstro.Vec3
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.atan2

/**
 * 「GOTO 后自动解析居中」状态机（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 流程：
 *  1. 按当前指令坐标下发 GOTO（:Sr/:Sd/:MS）；
 *  2. 等待连续两次有效静止，没看到起转的短位移还要等满起转宽限期；
 *  3. 再等 [settleMs] 并复查静止，之后由调用方拍照并解析出实际视场中心；
 *  4. 若实测与目标的大圆角距超过 [toleranceArcsec]，把实测方向转向本次指令方向的
 *     最短旋转作用于目标，按修正后的坐标重新 GOTO，不改动赤道仪的同步模型；
 *  5. 偏差进入容差即居中成功；最多尝试 [maxIterations] 次（含首次）。
 *
 * 注意：以「解析出的实际中心」闭环，所以赤道仪侧的指向模型偏差（极轴误差、对齐模型等
 * 系统性偏移）会在后续迭代中被自动抵消。解析结果与目标的坐标系必须一致（星表为 J2000）；
 * 赤道仪指令坐标若是 JNOW，首次传入原星图坐标，后续通过 [run] 的 toCommandEpoch 做岁差转换。
 */
class GotoCenter(
    private val toleranceArcsec: Double = 30.0,
    /** 最多 GOTO 次数（含首次）；默认 1 次初始 + 3 次修正 */
    private val maxIterations: Int = 4,
    /** 停稳后再等多久才拍照（避开赤道仪刚停的残余抖动/回差） */
    private val settleMs: Long = 1200,
    private val pollMs: Long = 400,
    /** 没看到起转时，最早允许确认静止的时刻。无应答不能靠等待通过。 */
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
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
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
     * @param initialRaDeg 同一目标在指令历元的赤经（度），默认与解算历元相同。
     * @param initialDecDeg 首次下发给赤道仪的赤纬（度）；默认同目标
     * @param goto 下发一次 GOTO（含 :Sr/:Sd/:MS），返回是否已开始转动
     * @param moving 查询赤道仪是否在物理转动：true=移动中、false=静止、null=查询无应答
     * @param capture 用当前指令坐标作为附近解析起点，拍一帧并返回解析出的实际中心（与目标同坐标系）
     * @param toCommandEpoch 把修正后的星表坐标转换到指令历元，输入输出均为度。
     *   仅知道目标与首次指令的对应关系时，默认沿用二者之间的最短旋转。
     * @param onMeasurement 仅报告轮次、目标角距及指令角距（角秒）和误配保护判定，不含绝对指向。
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
        toCommandEpoch: ((raDeg: Double, decDeg: Double) -> Pair<Double, Double>)? = null,
        onMeasurement: (Int, Double, Double, Boolean) -> Unit = { _, _, _, _ -> },
        onEvent: (String) -> Unit = {},
    ): Result {
        if (!valid(targetRaDeg, targetDecDeg) || !valid(initialRaDeg, initialDecDeg)) {
            return Result.GotoRejected(1, "目标或指令坐标无效，未发送 GOTO")
        }
        val target = direction(targetRaDeg, targetDecDeg)
        val initial = direction(initialRaDeg, initialDecDeg)
        // 两次角距判断和修正都在星表历元进行，只有发送给架台的坐标需要转换。
        var commandInCatalog = target
        var cmdRa = normRa(initialRaDeg)
        var cmdDec = initialDecDeg
        var iteration = 0
        while (true) {
            iteration++
            val start = nowMs()
            onEvent("居中第 $iteration/$maxIterations 次 GOTO：指令 RA %.4f° Dec %.4f°".format(cmdRa, cmdDec))
            when (val r = goto(cmdRa, cmdDec)) {
                is StartResult.Rejected -> return Result.GotoRejected(iteration, r.message)
                StartResult.Started -> Unit
            }
            when (awaitSlewDoneOutcome(moving, settleMs)) {
                AwaitOutcome.STOPPED -> Unit
                AwaitOutcome.TIMEOUT -> {
                    onEvent("居中第 $iteration 次等待到位超时（${maxSlewMs} ms）")
                    return Result.SlewTimeout(iteration, maxSlewMs)
                }
                AwaitOutcome.UNCONFIRMED -> {
                    val waited = nowMs() - start
                    onEvent("居中第 $iteration 次无法确认赤道仪已停稳（已等待 $waited ms，停稳复查缺少有效读数）")
                    return Result.StopUnconfirmed(iteration, waited)
                }
            }
            onEvent("居中第 $iteration 次已确认停稳（%d ms），开始拍照解析".format(nowMs() - start))
            val solved = when (val s = capture(cmdRa, cmdDec)) {
                is Solved.Fail -> return Result.SolveFailed(iteration, s.reason)
                is Solved.Ok -> s
            }
            if (!valid(solved.raDeg, solved.decDeg)) {
                return Result.SolveFailed(iteration, "解析中心坐标无效，未发送修正 GOTO")
            }
            val measured = direction(solved.raDeg, solved.decDeg)
            val errArcsec = target.separationArcsec(measured)
            onEvent(
                "居中第 $iteration 次解析：实测 RA %.4f° Dec %.4f°，偏差 %.1f″".format(
                    solved.raDeg, solved.decDeg, errArcsec
                )
            )
            // 解析结果与本次指令指向相差太远：星表误配或赤道仪没指向该天区，
            // 此时按偏差反推的修正量可能是几十度，绝不能据此继续转动赤道仪。
            val offFromCmdArcsec = commandInCatalog.separationArcsec(measured)
            val rejected = offFromCmdArcsec > maxSolveOffsetArcsec
            onMeasurement(iteration, errArcsec, offFromCmdArcsec, rejected)
            if (rejected) {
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
            commandInCatalog = target.rotatedFromTo(measured, commandInCatalog)
                ?: return Result.SolveFailed(iteration, "指令与实测方向相反，无法确定修正方向")
            val command = if (toCommandEpoch != null) {
                val (ra, dec) = commandInCatalog.degrees()
                toCommandEpoch(ra, dec)
            } else {
                commandInCatalog.rotatedFromTo(target, initial)?.degrees()
                    ?: return Result.SolveFailed(iteration, "无法确定星表坐标与指令坐标的转换")
            }
            if (!valid(command.first, command.second)) {
                return Result.SolveFailed(iteration, "修正坐标无效，未发送修正 GOTO")
            }
            cmdRa = normRa(command.first)
            cmdDec = command.second
        }
    }

    private enum class AwaitOutcome { STOPPED, TIMEOUT, UNCONFIRMED }

    /**
     * 等本次 GOTO 停稳，并区分「已停稳 / 一直转到超时 / 无法确认是否停稳」。
     * - 连续两次静止才允许进入消振等待。没看到移动时还需等满 [startGraceMs]。
     * - 消振等待后再查一次。运动或读数中断都必须重新累计，不能拿等待前的读数曝光。
     * - 无应答（null）**不算静止**：一直没收到有效应答、或转动中作答中断达到 [noReplyTimeoutMs]，
     *   返回 [AwaitOutcome.UNCONFIRMED]，由调用方停止 GOTO 并提示，绝不当作已到位去拍照；
     * - 持续有效报告在转动、超过 [maxSlewMs] 返回 [AwaitOutcome.TIMEOUT]。
     */
    private suspend fun awaitSlewDoneOutcome(moving: suspend () -> Boolean?, settle: Long = 0): AwaitOutcome {
        val start = nowMs()
        var sawMoving = false
        var still = 0
        var checkingAfterSettle = false
        var lastValidAt = start
        while (true) {
            // 轮询间隔和查询都占用同一段超时预算。截止后不再查询，也不让迟到的结果刷新计时。
            val remainingMs = noReplyTimeoutMs - (nowMs() - lastValidAt)
            if (remainingMs <= 0) return AwaitOutcome.UNCONFIRMED
            val m = withTimeoutOrNull(remainingMs) { moving() }
            val t = nowMs()
            if (t - lastValidAt >= noReplyTimeoutMs) return AwaitOutcome.UNCONFIRMED
            if (t - start >= maxSlewMs) return AwaitOutcome.TIMEOUT
            if (m != null) lastValidAt = t
            if (m == false) {
                still++
                if (still >= 2 && (sawMoving || t - start >= startGraceMs)) {
                    if (checkingAfterSettle || settle <= 0) return AwaitOutcome.STOPPED
                    checkingAfterSettle = true
                    pause(minOf(settle, noReplyTimeoutMs))
                    continue
                }
            } else {
                if (m == true) sawMoving = true
                still = 0
                checkingAfterSettle = false
            }
            pause(minOf(pollMs, noReplyTimeoutMs - (t - lastValidAt)))
        }
    }

    /**
     * 等本次 GOTO 停稳（true=确认已停稳；false=超时或无法确认停稳）。
     * 需要区分失败原因时用 [run]，这里只给只关心成败的调用方/测试用。
     */
    suspend fun awaitSlewDone(moving: suspend () -> Boolean?): Boolean =
        awaitSlewDoneOutcome(moving) == AwaitOutcome.STOPPED

    companion object {
        private fun valid(ra: Double, dec: Double) = ra.isFinite() && dec in -90.0..90.0
        private fun direction(ra: Double, dec: Double) =
            Vec3.spherical(Math.toRadians(normRa(ra)), Math.toRadians(dec))
        private fun Vec3.degrees() = Math.toDegrees(longitudeRad()) to Math.toDegrees(latitudeRad())
        private fun Vec3.dot(v: Vec3) = x * v.x + y * v.y + z * v.z
        private fun Vec3.cross(v: Vec3) = Vec3(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x)

        // atan2 在几乎重合和接近对跖点时都能保持角距精度。
        private fun Vec3.separationArcsec(v: Vec3) =
            Math.toDegrees(atan2(cross(v).length(), dot(v))) * 3600.0

        /** 单位向量间的最短旋转，Rodrigues 公式用叉积直接计算，避免小角度下归一化转轴。 */
        private fun Vec3.rotatedFromTo(from: Vec3, to: Vec3): Vec3? {
            val denominator = 1.0 + from.dot(to)
            if (denominator < 1e-12) return null
            val axis = from.cross(to)
            val first = axis.cross(this)
            return (this + first + axis.cross(first) * (1.0 / denominator)).unit()
        }

        fun normRa(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

        /** 归一化到 (-180, 180]，用于跨 0°/360° 的赤经求差 */
        fun wrapDeg(deg: Double): Double {
            var d = (deg + 180.0) % 360.0
            if (d < 0) d += 360.0
            return d - 180.0
        }
    }
}
