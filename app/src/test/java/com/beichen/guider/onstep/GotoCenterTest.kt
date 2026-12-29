package com.beichen.guider.onstep

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GotoCenterTest {

    private class FakeClock(var now: Long = 0L) {
        val pause: suspend (Long) -> Unit = { ms -> now += ms }
    }

    /** 假赤道仪 + 假解析器：实际指向 = 最近一次下发坐标 + 固定偏差（或直接指定实测中心） */
    private class Rig(
        val clock: FakeClock = FakeClock(),
        var biasRaDeg: Double = 0.0,
        var biasDecDeg: Double = 0.0,
        var fixedActual: Pair<Double, Double>? = null,
        var movingPattern: List<Boolean?>? = null,
        var rejectGoto: String? = null,
        var solveFail: String? = null,
        var motionPolls: Int = 1,
        var alwaysMoving: Boolean = false,
    ) {
        var cmdRa = Double.NaN
        var cmdDec = Double.NaN
        var gotoCount = 0
        var captureCount = 0
        var motionLeft = 0
        var patternIdx = 0
        val gotos = mutableListOf<Pair<Double, Double>>()
        val captureApprox = mutableListOf<Pair<Double, Double>>()
        val events = mutableListOf<String>()

        suspend fun goto(ra: Double, dec: Double): GotoCenter.StartResult {
            gotoCount++
            rejectGoto?.let { return GotoCenter.StartResult.Rejected(it) }
            cmdRa = ra
            cmdDec = dec
            gotos += ra to dec
            motionLeft = motionPolls
            return GotoCenter.StartResult.Started
        }

        suspend fun moving(): Boolean? {
            movingPattern?.let { p ->
                return when {
                    patternIdx >= p.size -> false
                    // 列表里 null 元素用于测试「查询无应答」
                    p[patternIdx] == null -> { patternIdx++; null }
                    else -> p[patternIdx++]
                }
            }
            if (alwaysMoving) return true
            if (motionLeft > 0) {
                motionLeft--
                return true
            }
            return false
        }

        suspend fun capture(approxRa: Double, approxDec: Double): GotoCenter.Solved {
            captureCount++
            captureApprox += approxRa to approxDec
            solveFail?.let { return GotoCenter.Solved.Fail(it) }
            val actual = fixedActual ?: (GotoCenter.normRa(cmdRa + biasRaDeg) to (cmdDec + biasDecDeg))
            return GotoCenter.Solved.Ok(actual.first, actual.second)
        }
    }

    private fun engine(
        rig: Rig, tolerance: Double = 30.0, maxIterations: Int = 4,
        settleMs: Long = 1200, pollMs: Long = 400, startGraceMs: Long = 3000, maxSlewMs: Long = 180_000,
        noReplyTimeoutMs: Long = 6000, maxSolveOffsetArcsec: Double = 15.0 * 3600.0,
    ) = GotoCenter(
        toleranceArcsec = tolerance,
        maxIterations = maxIterations,
        settleMs = settleMs,
        pollMs = pollMs,
        startGraceMs = startGraceMs,
        maxSlewMs = maxSlewMs,
        noReplyTimeoutMs = noReplyTimeoutMs,
        maxSolveOffsetArcsec = maxSolveOffsetArcsec,
        nowMs = { rig.clock.now },
        pause = rig.clock.pause,
    )

    @Test
    fun nearPoleSolveOutsideTrueFifteenDegreesStopsBeforeCorrection() = runBlocking {
        // ΔRA·cos(88°) 的平面近似得到 14.9025°，两方向在天球上的实际夹角为 15.5877°。
        for (sign in listOf(1.0, -1.0)) {
            val rig = Rig(fixedActual = 50.0 to sign * 73.2)
            val result = engine(rig).run(
                targetRaDeg = 0.0, targetDecDeg = sign * 88.0,
                goto = rig::goto, moving = rig::moving, capture = rig::capture,
            )
            assertEquals("异常解算不应触发第二次转动，$result", 1, rig.gotoCount)
            assertTrue(result is GotoCenter.Result.SolveFailed)
        }
    }

    @Test
    fun offsetAcrossEitherPoleUsesTheShortGreatCircleArc() = runBlocking {
        // 两点同在距极点 1° 的小圆上，赤经差 180°，最短弧穿过极点，恰好 2°。
        for (dec in listOf(89.0, -89.0)) {
            val rig = Rig(fixedActual = 180.0 to dec)
            val result = engine(rig, maxIterations = 1).run(
                targetRaDeg = 0.0, targetDecDeg = dec,
                goto = rig::goto, moving = rig::moving, capture = rig::capture,
            )
            assertTrue(result is GotoCenter.Result.OffTarget)
            assertEquals(7200.0, (result as GotoCenter.Result.OffTarget).errorArcsec, 0.001)
        }
    }

    @Test
    fun invalidSolvedCoordinatesNeverReachAnotherGoto() = runBlocking {
        for (actual in listOf(10.0 to 90.01, 10.0 to -90.01, Double.NaN to 89.0,
            Double.POSITIVE_INFINITY to 89.0, 10.0 to Double.NaN, 10.0 to Double.NEGATIVE_INFINITY)) {
            val rig = Rig(fixedActual = actual)
            val result = engine(rig).run(
                targetRaDeg = 10.0, targetDecDeg = if (actual.second < 0.0) -89.0 else 89.0,
                goto = rig::goto, moving = rig::moving, capture = rig::capture,
            )
            assertEquals("非法解算值 $actual 不能参与修正", 1, rig.gotoCount)
            assertTrue("非法解算值 $actual 应报解算失败", result is GotoCenter.Result.SolveFailed)
        }
    }

    @Test
    fun solveLimitDoesNotCountPrecessionAsPointingError() = runBlocking {
        // 在同一天球方向首次居中，岁差远大于本次人为收紧的 60″ 误配上限。
        val jnow = Epoch.precess(0.0, 0.0, Epoch.J2000, 2030.0)
        val rig = Rig(fixedActual = 0.0 to 0.0)
        val result = engine(rig, maxSolveOffsetArcsec = 60.0).run(
            targetRaDeg = 0.0, targetDecDeg = 0.0,
            initialRaDeg = jnow.first * 15.0, initialDecDeg = jnow.second,
            goto = rig::goto, moving = rig::moving, capture = rig::capture,
        )
        assertTrue("同一天球方向不能被误判为超限，$result", result is GotoCenter.Result.Centered)
        assertEquals(1, rig.gotoCount)
        assertEquals(jnow.first * 15.0, rig.cmdRa, 1e-9)
    }

    @Test
    fun crossPoleCorrectionIsConvertedBackToMountEpoch() = runBlocking {
        fun jnow(ra: Double, dec: Double): Pair<Double, Double> {
            val position = Epoch.precess(ra / 15.0, dec, Epoch.J2000, 2030.0)
            return position.first * 15.0 to position.second
        }
        for (sign in listOf(-1.0, 1.0)) {
            val rig = Rig()
            val target = jnow(359.95, sign * 88.0)
            // 解算中心在极点另一侧 2°。沿同一子午圈反向补偿 4°，所得指令距极点应为 6°。
            val expected = jnow(359.95, sign * 84.0)
            val result = engine(rig).run(
                targetRaDeg = 359.95, targetDecDeg = sign * 88.0,
                initialRaDeg = target.first, initialDecDeg = target.second,
                goto = rig::goto, moving = rig::moving,
                capture = { _, _ ->
                    GotoCenter.Solved.Ok(if (rig.gotoCount == 1) 179.95 else 359.95, sign * 88.0)
                },
                toCommandEpoch = ::jnow,
            )
            assertTrue(result is GotoCenter.Result.Centered)
            assertEquals(2, rig.gotoCount)
            assertEquals(expected.first, rig.cmdRa, 1e-8)
            assertEquals(expected.second, rig.cmdDec, 1e-8)
        }
    }

    @Test
    fun invalidTargetOrEpochConversionStopsBeforeIssuingBadCoordinates() = runBlocking {
        val rig = Rig(fixedActual = 9.0 to 20.0)
        val rejected = engine(rig).run(
            targetRaDeg = 10.0, targetDecDeg = 91.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture,
        )
        assertTrue(rejected is GotoCenter.Result.GotoRejected)
        assertEquals(0, rig.gotoCount)
        val result = engine(rig).run(
            targetRaDeg = 10.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture,
            toCommandEpoch = { _, _ -> Double.NaN to 20.0 },
        )
        assertTrue(result is GotoCenter.Result.SolveFailed)
        assertEquals(1, rig.gotoCount)
    }

    @Test
    fun alreadyCenteredStopsAfterFirstCapture() = runBlocking {
        val rig = Rig()
        val result = engine(rig).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val c = result as GotoCenter.Result.Centered
        assertEquals(1, c.iterations)
        assertEquals(0.0, c.errorArcsec, 0.01)
        assertEquals(1, rig.gotoCount)
        assertEquals(1, rig.captureCount)
        assertEquals(150.0, rig.gotos[0].first, 1e-9)
        assertEquals(20.0, rig.gotos[0].second, 1e-9)
    }

    @Test
    fun mountBiasIsCorrectedUntilCentered() = runBlocking {
        // 假架台按经纬度相加模拟偏差，首帧球面误差约 76.64″。
        val rig = Rig(biasRaDeg = 0.02, biasDecDeg = -0.01)
        val result = engine(rig).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val c = result as GotoCenter.Result.Centered
        assertEquals(2, c.iterations)
        // 球面补偿后，坐标加法模型的二阶残差约为 0.0118″。
        assertEquals(0.011796, c.errorArcsec, 1e-5)
        assertEquals(2, rig.gotoCount)
        assertEquals(2, rig.captureCount)
        // 首次球面修正的独立参考值：目标单位向量 T，实测 S，反射方向为 2(T·S)T − S。
        assertEquals(149.9799974591, rig.gotos[1].first, 1e-8)
        assertEquals(20.0099977560, rig.gotos[1].second, 1e-8)
        // 解析起点始终是当前这一次的指令坐标
        assertEquals(rig.gotos, rig.captureApprox)
        // 首帧误差 = hypot(0.02°·cos20°, 0.01°)·3600 ≈ 76.6″
        assertTrue(rig.events.any { "偏差 76.6" in it })
    }

    @Test
    fun raWrapAcrossZeroDoesNotProduceHugeCorrection() = runBlocking {
        // 目标 359.995°，实际偏到 0.015°：跨 0/360 的偏差只有 0.02°，不能算成 ~360°
        val rig = Rig(biasRaDeg = 0.02, biasDecDeg = 0.0)
        val result = engine(rig).run(
            targetRaDeg = 359.995, targetDecDeg = 10.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val c = result as GotoCenter.Result.Centered
        assertEquals(2, c.iterations)
        assertTrue(c.errorArcsec <= 0.01)
        assertEquals(359.995 - 0.02, rig.gotos[1].first, 1e-6)
        assertEquals(9.9999988061, rig.gotos[1].second, 1e-8)
    }

    @Test
    fun offTargetWhenCorrectionsDoNotConverge() = runBlocking {
        // 实测始终离目标 60"，无论怎么改指令都无法进入 30" 容差 → 达到上限返回 OffTarget
        val rig = Rig(fixedActual = 150.02 to 20.0)
        val result = engine(rig, maxIterations = 3).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val off = result as GotoCenter.Result.OffTarget
        assertEquals(3, off.iterations)
        // 0.02° 赤经 × cos(20°) × 3600 ≈ 67.66″
        assertEquals(67.66, off.errorArcsec, 0.5)
        assertEquals(3, rig.gotoCount)
        assertEquals(3, rig.captureCount)
    }

    @Test
    fun gotoRejectedAbortsBeforeCapture() = runBlocking {
        val rig = Rig(rejectGoto = "GOTO M42：失败，原因：目标在地平线下")
        val result = engine(rig).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val r = result as GotoCenter.Result.GotoRejected
        assertEquals(1, r.iteration)
        assertTrue(r.message.contains("地平线下"))
        assertEquals(0, rig.captureCount)
    }

    @Test
    fun solveFailureAbortsWithReason() = runBlocking {
        val rig = Rig(solveFail = "仅检出 2 颗星（需≥4）：检查对焦/曝光/星野")
        val result = engine(rig).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val r = result as GotoCenter.Result.SolveFailed
        assertEquals(1, r.iteration)
        assertTrue(r.reason.contains("仅检出 2 颗星"))
        assertEquals(1, rig.gotoCount)
        assertEquals(1, rig.captureCount)
    }

    @Test
    fun slewTimeoutWhenMountNeverStops() = runBlocking {
        val rig = Rig(alwaysMoving = true)
        val result = engine(rig, maxSlewMs = 5000).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        val t = result as GotoCenter.Result.SlewTimeout
        assertEquals(1, t.iteration)
        assertEquals(5000, t.waitedMs)
        assertEquals(0, rig.captureCount)
    }

    @Test
    fun awaitsMotionThenTwoConsecutiveStops() = runBlocking {
        val rig = Rig(movingPattern = listOf(true, true, false, true, false, false))
        val ok = engine(rig).awaitSlewDone(rig::moving)
        assertTrue(ok)
        // true,true,false(still=1),true(重置),false(still=1),false(still=2) → 正好消费 6 次
        assertEquals(6, rig.patternIdx)
    }

    @Test
    fun graceWhenMountReportsStoppedFromStart() = runBlocking {
        // 原地不动：:D 一直有效回 0，宽限期满后认为到位
        val rig = Rig(movingPattern = listOf(false, false, false, false, false, false, false, false, false, false))
        val e = engine(rig, pollMs = 400, startGraceMs = 3000)
        assertTrue(e.awaitSlewDone(rig::moving))
        assertEquals(9, rig.patternIdx) // t=0,400,…,2800 共 8 次都未满 3000ms，第 9 次（t=3200）返回
    }

    @Test
    fun noReplyIsNeverTakenAsStopped() = runBlocking {
        // 查询一直无应答（:D 不支持 / 链路异常）：不能当作已到位，无应答超时后失败
        val rigNull = Rig(movingPattern = List(40) { null })
        val e2 = engine(rigNull, pollMs = 400, startGraceMs = 3000, noReplyTimeoutMs = 4000)
        assertFalse(e2.awaitSlewDone(rigNull::moving))
        assertTrue(rigNull.clock.now <= 5000)
        // 先回 0 再断答：同样不能按宽限期当成停稳
        val rigMix = Rig(movingPattern = listOf(false, false, null, null, null, null, null, null, null, null, null, null, null, null, null, null))
        val e3 = engine(rigMix, pollMs = 400, startGraceMs = 3000, noReplyTimeoutMs = 4000)
        assertFalse(e3.awaitSlewDone(rigMix::moving))
    }

    @Test
    fun timeoutAfterMotionWhenRepliesStop() = runBlocking {
        // 看到移动后一直无应答/静止判定不出来 → 不能误认为到位，按超时失败
        val rig = Rig(movingPattern = listOf(true, null, null, null, null, null, null, null, null, null, null, null), alwaysMoving = false)
        val e = engine(rig, pollMs = 400, maxSlewMs = 2000, startGraceMs = 3000)
        assertFalse(e.awaitSlewDone(rig::moving))
    }

    @Test
    fun recoveredReplyMustFinishBeforeSilenceDeadline() = runBlocking {
        for (gap in listOf(5999L, 6000L, 6001L)) {
            val rig = Rig()
            var polls = 0
            val result = engine(rig).run(150.0, 20.0, goto = rig::goto, moving = {
                when (polls++) {
                    0 -> true
                    // 4 次查询未收到应答，加上 5 次轮询间隔，第 6 次查询在 5900 ms 发出。
                    in 1..4 -> { rig.clock.now += 975; null }
                    5 -> { rig.clock.now = gap; false }
                    else -> false
                }
            }, capture = rig::capture)
            assertEquals(1, rig.gotoCount)
            if (gap < 6000) {
                assertTrue(result is GotoCenter.Result.Centered)
                assertEquals(8, polls) // 恢复后仍须连续两次静止和消振后复查。
                assertEquals(1, rig.captureCount)
            } else {
                assertEquals(GotoCenter.Result.StopUnconfirmed(1, gap), result)
                assertEquals(6, polls)
                assertEquals(0, rig.captureCount)
            }
        }
    }

    @Test
    fun fourLostRepliesReachDeadlineBeforeNextPoll() = runBlocking {
        val rig = Rig()
        var polls = 0
        val result = engine(rig).run(150.0, 20.0, goto = rig::goto, moving = {
            when (polls++) {
                0 -> true
                in 1..4 -> { rig.clock.now += 1000; null }
                else -> error("到达无应答时限后仍在查询")
            }
        }, capture = rig::capture)
        assertEquals(GotoCenter.Result.StopUnconfirmed(1, 6000), result)
        assertEquals(0, rig.captureCount)
    }

    @Test
    fun lateFinalConfirmationCannotReleaseShutter() = runBlocking {
        val rig = Rig()
        var polls = 0
        val result = engine(rig).run(150.0, 20.0, goto = rig::goto, moving = {
            // 最后一次静止在 800 ms。消振 1200 ms 后，复查又耗时 4800 ms。
            if (++polls == 4) rig.clock.now += 4800
            polls == 1
        }, capture = rig::capture)
        assertEquals(GotoCenter.Result.StopUnconfirmed(1, 6800), result)
        assertEquals(1, rig.gotoCount)
        assertEquals(0, rig.captureCount)
    }

    @Test
    fun correctionUsesCurrentCommandAsApproxAndDecUpdate() = runBlocking {
        val rig = Rig(biasRaDeg = -0.006, biasDecDeg = 0.01) // 西 21.6"、北 36" → 首帧误差 ~42"
        val result = engine(rig).run(
            targetRaDeg = 45.0, targetDecDeg = -15.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        assertTrue(result is GotoCenter.Result.Centered)
        assertEquals(2, rig.gotoCount)
        assertEquals(45.0 + 0.006, rig.gotos[1].first, 1e-6)
        assertEquals(-15.0 - 0.01, rig.gotos[1].second, 1e-6)
        // 第二次实际 = (45.006-0.006, -15.01+0.01) = (45, -15) → 误差 0
        assertTrue(abs(rig.gotos[1].first - 45.0) < 0.01)
    }

    @Test
    fun separateInitialCommandFrameIsUsedOnlyForFirstGoto() = runBlocking {
        // 目标(J2000) RA=150°，首次指令发 JNOW RA=150.3°，赤道仪无偏：
        // 物理实际就是目标 → 第一次解析即居中，后续不会再发修正；若首帧有偏差则修正叠在指令上
        // 赤道仪把 JNOW 150.3° 当物理指向：换算回 J2000 正好是目标 150.0°（岁差 0.3°）
        val rig = Rig(biasRaDeg = -0.3)
        val result = engine(rig).run(
            targetRaDeg = 150.0, targetDecDeg = 20.0,
            initialRaDeg = 150.3, initialDecDeg = 20.0,
            goto = rig::goto, moving = rig::moving, capture = rig::capture, onEvent = rig.events::add,
        )
        assertTrue(result is GotoCenter.Result.Centered)
        assertEquals(150.3, rig.gotos[0].first, 1e-9)
        assertEquals(20.0, rig.gotos[0].second, 1e-9)
        assertEquals(1, rig.gotoCount)
        // 解析起点会按 J2000 换算：这里直接收到当前指令坐标（由调用方换算）
        assertEquals(150.3, rig.captureApprox[0].first, 1e-9)
    }

    @Test
    fun chartJnowTargetConvergesAgainstJ2000CatalogSolve() = runBlocking {
        // 星图目标给 JNOW，解析中心是 J2000：目标先岁差回 J2000 比较，首次指令仍发 JNOW 原坐标。
        // 模拟一台「完美按 JNOW 转动」的赤道仪：实际 J2000 中心 = 把指令坐标岁差回 J2000。
        val now = 2026.5
        val targetJ2000RaHours = 5.5881 // M42 附近
        val targetJ2000Dec = -5.3911
        val targetJnow = Epoch.precess(targetJ2000RaHours, targetJ2000Dec, Epoch.J2000, now)
        val rig = Rig()
        val result = engine(rig).run(
            targetRaDeg = targetJ2000RaHours * 15.0,
            targetDecDeg = targetJ2000Dec,
            initialRaDeg = targetJnow.first * 15.0,
            initialDecDeg = targetJnow.second,
            goto = rig::goto,
            moving = { false },
            capture = { _, _ ->
                // 赤道仪按 JNOW 指令指向；星表解析给出 J2000 中心
                val solvedJ2000 = Epoch.precess(rig.cmdRa / 15.0, rig.cmdDec, now, Epoch.J2000)
                GotoCenter.Solved.Ok(solvedJ2000.first * 15.0, solvedJ2000.second)
            },
            onEvent = rig.events::add,
        )
        val c = result as GotoCenter.Result.Centered
        assertEquals(1, c.iterations)
        assertEquals(1, rig.gotoCount)
        // 首次 GOTO 发的是星图给的 JNOW 坐标，与普通 GOTO 一致
        assertEquals(targetJnow.first * 15.0, rig.gotos[0].first, 1e-9)
        assertEquals(targetJnow.second, rig.gotos[0].second, 1e-9)
        // 若把 JNOW 当 J2000 直接比较，岁差 ~0.35° 会让首次判断偏差上千角秒；
        // 实际残差只剩 IAU1976 岁差往返的数值误差（约 0.1″）
        assertTrue(c.errorArcsec <= 0.2)
    }
}
