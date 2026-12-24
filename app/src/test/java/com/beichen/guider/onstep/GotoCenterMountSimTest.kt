package com.beichen.guider.onstep

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「GOTO 后自动解析居中」的虚拟赤道仪 + 单反仿真（纯 JVM，无真实硬件）。
 *
 * 用离散事件时钟模拟 OnStep 协议时序：
 *  - `:MS` 返回码（开始 / 被拒绝）；
 *  - `:D` 转动状态（转动中 / 静止 / 无应答 / 作答中断）；
 *  - 真实赤道仪转动耗时、停稳后的曝光与回传耗时；
 *  - 解析器输出的指向模型偏差，以及注入的「离谱误配」。
 *
 * 重点覆盖现场最容易出的两类怪状态：
 *  1. 无法确认已停稳（`:D` 无应答 / 中途断答）时，不能当作已到位直接拍照；
 *  2. 解析结果与指令指向相差几十度（误配 / 指向异常）时，不能盲目发修正 GOTO。
 */
class GotoCenterMountSimTest {

    private class Clock(var now: Long = 0L) {
        val pause: suspend (Long) -> Unit = { ms -> now += ms }
    }

    /** 虚拟赤道仪：真实指向 = 最近一次 GOTO 指令 + 固定模型偏差；转动按时钟推进。 */
    private class VirtualMount(private val clock: Clock) {
        var biasRaDeg = 0.0
        var biasDecDeg = 0.0
        /** 单次 GOTO 从开始到停稳的物理转动耗时 */
        var slewMs = 20_000L
        /** `:D` 永远无应答（固件不支持 / 链路异常） */
        var dAlwaysSilent = false
        /** 一旦转起来 `:D` 就断答（模拟运动中连接中断） */
        var dSilentAfterMoveStart = false
        /** 注入误配：解析直接返回这个中心（度，J2000） */
        var wildSolvedCenter: Pair<Double, Double>? = null
        /** 注入 GOTO 被拒绝时的中文原因 */
        var gotoReject: String? = null
        var exposeMs = 2000L

        private var cmdRa = Double.NaN
        private var cmdDec = Double.NaN
        private var movingSince = Long.MAX_VALUE
        private var movingUntil = Long.MIN_VALUE
        var gotoCount = 0
        var captureCount = 0
        var capturedWhileMoving = 0
        val gotos = mutableListOf<Pair<Double, Double>>()

        fun isMoving(t: Long): Boolean = t in movingSince until movingUntil

        suspend fun goto(ra: Double, dec: Double): GotoCenter.StartResult {
            gotoCount++
            gotoReject?.let { return GotoCenter.StartResult.Rejected(it) }
            cmdRa = ra
            cmdDec = dec
            gotos += ra to dec
            movingSince = clock.now
            movingUntil = clock.now + slewMs
            return GotoCenter.StartResult.Started
        }

        suspend fun moving(): Boolean? {
            val t = clock.now
            if (dAlwaysSilent) return null
            if (dSilentAfterMoveStart && isMoving(t)) return null
            return isMoving(t)
        }

        suspend fun capture(approxRa: Double, approxDec: Double): GotoCenter.Solved {
            captureCount++
            val t0 = clock.now
            val movingDuringExposure = isMoving(t0) || isMoving(t0 + exposeMs)
            // 曝光 + 回传 + 解析所需的时间
            clock.now += exposeMs + 800
            if (movingDuringExposure) {
                capturedWhileMoving++
                return GotoCenter.Solved.Fail("星点拖线（曝光期间赤道仪仍在转动）")
            }
            wildSolvedCenter?.let { return GotoCenter.Solved.Ok(it.first, it.second) }
            return GotoCenter.Solved.Ok(
                GotoCenter.normRa(cmdRa + biasRaDeg), (cmdDec + biasDecDeg).coerceIn(-89.9, 89.9)
            )
        }
    }

    private fun engine(clock: Clock, maxIterations: Int = 4, maxSlewMs: Long = 180_000) = GotoCenter(
        toleranceArcsec = 40.0,
        maxIterations = maxIterations,
        settleMs = 1200,
        pollMs = 400,
        startGraceMs = 3000,
        maxSlewMs = maxSlewMs,
        nowMs = { clock.now },
        pause = clock.pause,
    )

    @Test
    fun normalSlewWithModelBiasConvergesAutomatically() = runBlocking {
        val clock = Clock()
        val mount = VirtualMount(clock).apply {
            slewMs = 20_000
            biasRaDeg = 0.03   // 赤经偏东 0.03°（Dec 20° 处约 101″）
            biasDecDeg = -0.01 // 偏南 36″
        }
        val result = engine(clock).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = mount::goto, moving = mount::moving, capture = mount::capture,
        )
        val c = result as GotoCenter.Result.Centered
        assertEquals(2, c.iterations)
        assertEquals(2, mount.gotoCount)
        assertEquals(2, mount.captureCount)
        assertEquals(0, mount.capturedWhileMoving)
        assertTrue("修正后应居中，实际残差 ${c.errorArcsec}″", c.errorArcsec <= 1.0)
    }

    @Test
    fun alreadyAtTargetStillSolvesAndConverges() = runBlocking {
        val clock = Clock()
        val mount = VirtualMount(clock).apply {
            slewMs = 0 // 原地 / 极短位移：:D 一直回 0
            biasRaDeg = 0.02 // 偏东 0.02°（Dec 20° 处约 68″），超过 40″ 容差需修正一次
        }
        val result = engine(clock).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = mount::goto, moving = mount::moving, capture = mount::capture,
        )
        val c = result as GotoCenter.Result.Centered
        assertEquals(2, c.iterations)
        assertEquals(2, mount.gotoCount)
        assertTrue(c.errorArcsec <= 1.0)
    }

    @Test
    fun dNoReplyDuringSlewIsNotTakenAsStopped() = runBlocking {
        val clock = Clock()
        val mount = VirtualMount(clock).apply {
            slewMs = 20_000
            dAlwaysSilent = true
        }
        val result = engine(clock).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = mount::goto, moving = mount::moving, capture = mount::capture,
        )
        assertTrue("转动状态无应答时不能当作已到位，实际=$result", result is GotoCenter.Result.StopUnconfirmed)
        assertEquals(0, mount.captureCount)
        assertEquals(0, mount.capturedWhileMoving)
        assertEquals(1, mount.gotoCount)
        assertTrue("应在无应答超时后尽早中止，实际等待 ${clock.now}ms", clock.now < 15_000)
    }

    @Test
    fun dRepliesStoppingMidSlewAbortsAsUnconfirmed() = runBlocking {
        val clock = Clock()
        val mount = VirtualMount(clock).apply {
            slewMs = 60_000
            dSilentAfterMoveStart = true
        }
        val result = engine(clock).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = mount::goto, moving = mount::moving, capture = mount::capture,
        )
        assertTrue("作答中断后不能盲等超时也不能当作到位，实际=$result", result is GotoCenter.Result.StopUnconfirmed)
        assertTrue("应在作答中断数秒内中止，实际 ${clock.now}ms", clock.now < 20_000)
        assertEquals(0, mount.captureCount)
        assertEquals(1, mount.gotoCount)
    }

    @Test
    fun wildPlateSolveDoesNotCommandAbsurdSlew() = runBlocking {
        val clock = Clock()
        val mount = VirtualMount(clock).apply {
            slewMs = 4_000
            wildSolvedCenter = 210.0 to -30.0 // 严重误配：目标实际在 150°/+20°
        }
        val result = engine(clock).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = mount::goto, moving = mount::moving, capture = mount::capture,
        )
        assertTrue("相距几十度的解析结果应判为误配而不是继续发修正 GOTO，实际=$result",
            result is GotoCenter.Result.SolveFailed)
        assertEquals(1, mount.gotoCount)
        assertEquals(1, mount.captureCount)
    }

    @Test
    fun gotoRejectedStopsImmediatelyWithReason() = runBlocking {
        val clock = Clock()
        val mount = VirtualMount(clock).apply {
            gotoReject = "GOTO M42：失败，原因：赤道仪已停放（代码 4）"
        }
        val result = engine(clock).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = mount::goto, moving = mount::moving, capture = mount::capture,
        )
        val r = result as GotoCenter.Result.GotoRejected
        assertTrue(r.message.contains("停放"))
        assertEquals(0, mount.captureCount)
        assertEquals(0L, clock.now)
    }
}
