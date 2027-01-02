package com.beichen.guider.polar

import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.sky.SkyMath
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class PolarRecoveryTest {
    private class Rig {
        var now = 0L
        var stopAt = -1L
        var gear = 4
        var started = false
        var stopReply: (Long) -> String? = { "NpET0${gear}0" }
        var writeOk: (String) -> Boolean = { true }
        var ra: () -> String = { if (started) "00:40:48" else "00:00:00" }
        var dec = "+30*00:00"
        val commands = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val sweep = PolarSweep(
            read = { cmd ->
                when (cmd) {
                    ":GU" -> if (stopAt >= 0) stopReply(now - stopAt) else "NpET0${gear}0"
                    ":GR" -> ra()
                    ":GD" -> dec
                    else -> error(cmd)
                }
            },
            send = { cmd ->
                commands.add(cmd)
                if (cmd == ":Qe") stopAt = now
                if (!writeOk(cmd)) false else {
                    if (cmd.startsWith(":R")) gear = cmd.last().digitToInt()
                    if (cmd == ":Me") started = true
                    true
                }
            },
            now = { now }, pause = { now += it },
            log = { logs.add(it) },
        )

        suspend fun move(gear: Int = 8) = sweep.move(SweepDirection.EAST, 10.0, gear) {}
    }

    @Test fun slowReadingsCannotExtendTheNoProgressLimit() = runBlocking {
        val rig = Rig().apply {
            var readings = 0
            ra = {
                if (started) {
                    now += 2_500
                    readings++
                }
                if (readings < 2) "00:00:00" else "00:40:48"
            }
        }
        val failure = runCatching { rig.move() }.exceptionOrNull()
        assertTrue(failure?.message, failure?.message?.contains("未启动") == true)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":R4"), rig.commands)
    }

    @Test fun decelerationAndOneMissingReplyDoNotLoseThePoint() = runBlocking {
        val rig = Rig().apply {
            stopReply = { elapsed -> when {
                elapsed <= 300 -> null
                elapsed < 900 -> "NpETg080"
                else -> "NpET0${gear}0"
            } }
        }
        val motion = rig.move()
        assertTrue(rig.now - rig.stopAt >= 900)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
        val pos = rig.sweep.settled(move = motion)
        assertEquals(10.2, pos.raDeg, 1e-6)
        assertTrue(rig.now - rig.stopAt >= 3900)
    }

    @Test fun fastSweepCanBrakeForMoreThanFiveSecondsBeforeStabilityCheck() = runBlocking {
        val rig = Rig().apply {
            stopReply = { elapsed -> if (elapsed < 6_400) "NpgEW180#" else "NpEW1${gear}0#" }
            ra = { when {
                !started -> "00:00:00"
                stopAt < 0 -> "00:40:00"
                now - stopAt < 6_000 -> "00:41:00"
                else -> "00:41:12"
            } }
        }
        val motion = rig.move()
        assertTrue(rig.now - rig.stopAt in 6_400L..6_650L)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
        assertEquals(1, rig.logs.count { "继续核对" in it })
        val cleared = rig.now
        val position = rig.sweep.settled(move = motion)
        assertTrue(rig.now - cleared >= 3_000L)
        assertEquals(10.3, position.raDeg, 1e-6)
    }

    @Test fun slowSweepClearsAsSoonAsTheMountReportsIdle() = runBlocking {
        val rig = Rig().apply {
            stopReply = { elapsed -> if (elapsed < 2_869) "NpgEW170" else "NpEW170" }
        }
        rig.move(gear = 7)
        assertTrue(rig.now - rig.stopAt in 2_869L..3_119L)
        assertEquals(listOf(":R7", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
    }

    @Test fun validBrakeReplyStraddlingFiveSecondsIsNotCutOff() = runBlocking {
        val rig = Rig().apply {
            stopReply = { elapsed ->
                now += 11 // 第 19 次状态查询在 4998ms 发出，5009ms 到达。
                if (elapsed < 5_800) "NpgEW180" else "NpEW180"
            }
        }
        rig.move()
        assertTrue(rig.now - rig.stopAt in 5_800L..6_100L)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
    }

    @Test fun extendedBrakeCheckHasAHardLimitAndStillRestoresTheGear() = runBlocking {
        val rig = Rig().apply { stopReply = { "NpgEW180" } }
        val failure = runCatching { rig.move() }.exceptionOrNull()
        assertTrue(failure?.message, failure?.message?.contains("仍报告移动") == true)
        assertTrue(rig.now - rig.stopAt in 15_000L..15_250L)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
    }

    @Test fun extensionRequiresTheFastGearAndBothStopWrites() = runBlocking {
        for ((gear, badWrite) in listOf(7 to "", 8 to ":Qe", 8 to ":Q", 8 to ":Me")) {
            val rig = Rig().apply {
                stopReply = { "NpgEW1${gear}0" }
                writeOk = { it != badWrite }
            }
            assertTrue(runCatching { rig.move(gear) }.isFailure)
            assertTrue(rig.now - rig.stopAt <= 5_250L)
            assertTrue(rig.logs.none { "继续核对" in it })
            assertEquals(4, rig.gear)
        }
    }

    @Test fun cancellationEndsExtraWaitWithoutStartingAnotherMove() = runBlocking {
        val rig = Rig()
        var failure: Throwable? = null
        val task = launch {
            rig.stopReply = { elapsed ->
                if (elapsed >= 5_600L) cancel()
                "NpgEW180"
            }
            failure = runCatching { rig.move() }.exceptionOrNull()
        }
        task.join()
        assertTrue(task.isCancelled)
        assertNotNull(failure)
        assertTrue(rig.now - rig.stopAt in 5_600L..5_850L)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
    }

    @Test fun invalidStatusOrUnexpectedTravelDuringExtendedWaitStopsTheSweep() = runBlocking {
        for ((reply, position, reason) in listOf(
            Triple(null, "00:40:48", "无回包"),
            Triple("NpEW181", "00:40:48", "错误码 1"),
            Triple("nNpEW180", "00:40:48", "跟踪已关闭"),
            Triple("NpGEW180", "00:40:48", "仍报告移动"),
            Triple("NpgEW180", "?", "无法读取赤经"),
            Triple("NpgEW180", "00:55:00", "减速期间赤经位移"),
            Triple("NpgEW180", "23:59:00", "减速期间赤经位移"),
        )) {
            val rig = Rig().apply {
                stopReply = { if (it < 5_600) "NpgEW180" else reply }
                ra = { when {
                    !started -> "00:00:00"
                    stopAt < 0 || now - stopAt < 5_600 -> "00:40:48"
                    else -> position
                } }
            }
            val failure = runCatching { rig.move() }.exceptionOrNull()
            assertTrue(failure?.message, failure?.message?.contains(reason) == true)
            assertTrue(rig.now - rig.stopAt in 5_600L..5_850L)
            assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
        }
    }

    @Test fun customSpeedCanReadStatusButCannotBeOverwrittenByAutomaticSweep() = runBlocking {
        val commands = mutableListOf<String>()
        val sweep = PolarSweep(
            read = { assertEquals(":GU", it); "NpEW1:0#" },
            send = { commands.add(it); true },
        )
        sweep.ensureTracking()
        val failure = runCatching { sweep.move(SweepDirection.EAST, 15.0, 8) {} }.exceptionOrNull()
        assertTrue(failure?.message, failure?.message?.contains("自定义移动速率") == true)
        assertTrue(commands.isEmpty())
    }

    @Test fun trackingIsEnabledOnlyAtStartAndVerifiedBeforeProceeding() = runBlocking {
        val commands = mutableListOf<String>()
        var reply = "nNpET040"
        var pending = false
        val sweep = PolarSweep(
            read = { cmd ->
                commands.add(cmd)
                when (cmd) {
                    ":GU" -> reply
                    ":Te" -> { pending = true; "1" }
                    else -> error(cmd)
                }
            },
            send = { error("No movement expected: $it") },
            pause = { if (pending) reply = "NpET040" },
        )
        sweep.ensureTracking()
        sweep.ensureTracking()
        assertEquals(listOf(":GU", ":Te", ":GU", ":GU", ":GU"), commands)
        reply = "nNpET040"
        assertTrue(runCatching { sweep.settled() }.isFailure)
        assertEquals(1, commands.count { it == ":Te" })
        reply = "nNpET041"
        assertTrue(runCatching { sweep.ensureTracking() }.isFailure)
        assertEquals(1, commands.count { it == ":Te" })
    }

    @Test fun cancellingAnActiveMoveWaitsForPhysicalStopAndRestoresGear() = runBlocking {
        val rig = Rig().apply {
            stopReply = { if (it < 900) "NpETg080" else "NpET080" }
        }
        val job = launch {
            rig.sweep.move(SweepDirection.EAST, 10.0, 8) { cancel() }
            fail("cancelled move must not advance")
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(rig.now - rig.stopAt >= 900L)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
    }

    @Test fun motionLostRepliesAndTrackingFaultsAreDistinctAndBlockCapture() = runBlocking {
        for ((reply, reason) in listOf(
            "NpETg070" to "仍报告移动", "NpETG080" to "仍报告移动",
            "nNpET080" to "跟踪已关闭", "NpET081" to "错误码 1",
            "00:40:48" to "回包无效", "NpET08" to "回包无效", null to "无回包"
        )) {
            val rig = Rig().apply { stopReply = { reply } }
            val failure = runCatching { rig.move() }.exceptionOrNull()
            assertTrue(failure?.message, failure?.message?.contains(reason) == true)
            assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
            assertTrue(rig.now - rig.stopAt <= 5250)
        }
    }

    @Test fun failedMotionWriteStillSendsStopAndFailedStopFallsBackImmediately() = runBlocking {
        val failedStart = Rig().apply { writeOk = { it != ":Me" } }
        assertTrue(runCatching { failedStart.move() }.isFailure)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":R4"), failedStart.commands)
        val failedStop = Rig().apply { writeOk = { it != ":Qe" } }
        failedStop.move()
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), failedStop.commands)
        val neither = Rig().apply { writeOk = { !it.startsWith(":Q") } }
        assertTrue(runCatching { neither.move() }.isFailure)
        assertEquals(4, neither.gear)
    }

    @Test fun motionMustStillMatchTargetAfterBraking() = runBlocking {
        for (finalRa in listOf("00:34:00", "00:55:00", "23:20:00")) {
            val rig = Rig()
            val move = rig.move()
            rig.ra = { finalRa }
            val failure = runCatching { rig.sweep.settled(move = move) }.exceptionOrNull()
            assertTrue(failure?.message, failure?.message?.contains("停稳后赤经位移") == true)
        }
    }

    @Test fun oscillationDriftAndPolarPlaceholderRestartStabilityWindow() = runBlocking {
        for (dec in listOf("+30*00:00", "+90*00:00")) {
            val rig = Rig()
            rig.dec = dec
            rig.ra = {
                val n = (rig.now / 500).toInt()
                val offset = if (n in 1..8) (if (n % 2 == 0) 2 else -2) else 0
                "00:40:" + (48 + offset)
            }
            rig.sweep.settled()
            assertTrue("dec=$dec t=${rig.now}", rig.now >= 7000)
        }
        val drift = Rig()
        drift.ra = { "00:40:" + (48 + (drift.now / 500).coerceAtMost(8)) }
        drift.sweep.settled()
        assertTrue(drift.now >= 6000)
    }

    @Test fun malformedCoordinatesCannotQualifyAsStill() = runBlocking {
        for (bad in listOf("1", "+15*xx:00", "+22*10:73", "NpET040")) {
            val rig = Rig().apply { dec = bad }
            assertTrue(runCatching { rig.sweep.settled() }.isFailure)
        }
    }

    @Test fun resumeDependsOnConfirmedPositionAndNeverMovesTwice() {
        val first = PolarAlignSolver.SkyPoint(359.99, 30.0)
        val samples = PolarSampleSession()
        val run = PolarMeasurement(first, false, NinaAstro.Site(30.0, 110.0), "test")
        run.confirm(0, first)
        samples.complete(0, SolveResult(first, 1.0, 1, "ok"), 1)
        assertTrue(run.resumePlan(samples.samples.value)!!.moveFirst)
        run.verifyPosition(first.copy(raDeg = 0.01))
        run.invalidatePosition()
        assertNull(run.resumePlan(samples.samples.value))
        run.confirm(1, first.copy(raDeg = 10.0))
        samples.fail(1, PolarSamplePhase.CAPTURING, "无回包")
        val plan = run.resumePlan(samples.samples.value)!!
        assertEquals(1, plan.startIndex)
        assertFalse(plan.moveFirst)
        assertTrue(runCatching { run.verifyPosition(first) }.isFailure)
    }

    @Test fun executionAndPointingFailuresHaveDifferentAdvice() {
        assertEquals(PolarFailureReason.EXECUTION, diagnosePolarFailure("ASTAP 无法运行（返回码 1）").reason)
        assertEquals(PolarFailureReason.NO_SOLUTION, diagnosePolarFailure("未解出星场，请检查焦距").reason)
    }

    @Test fun declinationWarningRequiresThreeMountReadingsAndRespectsPrecision() {
        val p = PolarAlignSolver.SkyPoint(100.0, 30.0)
        val run = PolarMeasurement(p, false, NinaAstro.Site(30.0, 110.0), "test")
        run.confirm(0, p)
        run.confirm(1, p.copy(decDeg = 30.001))
        run.confirm(2, null)
        assertNull(run.mountDeclination())
        run.confirm(2, p)
        assertNotNull(run.mountDeclination()?.warningText())
        run.confirm(2, p, 60.0)
        assertNull(run.mountDeclination()!!.warningText())
        run.confirm(2, p, 1.0)
        assertNotNull(run.mountDeclination()?.warningText())
    }

    @Test fun declinationCheckSkipsDisconnectedOrInvalidReadings() {
        val p = PolarAlignSolver.SkyPoint(100.0, 45.0)
        val site = NinaAstro.Site(30.0, 110.0)
        val manual = PolarMeasurement(p, false, site, null)
        val connected = PolarMeasurement(p, false, site, "OnStep")
        repeat(3) { index ->
            manual.confirm(index, p.copy(decDeg = 45.0 + index))
            connected.confirm(index, p)
        }
        assertNull(manual.mountDeclination())
        connected.confirm(1, p.copy(decDeg = Double.NaN))
        assertNull(connected.mountDeclination())
        connected.confirm(1, p, Double.NaN)
        assertNull(connected.mountDeclination())
    }

    @Test fun declinationWarningDescribesReadingsWithoutDiagnosingLooseHardware() {
        val p = PolarAlignSolver.SkyPoint(100.0, 45.0)
        val run = PolarMeasurement(p, false, NinaAstro.Site(30.0, 110.0), "OnStep")
        fun warning(vararg offsets: Int): String? {
            offsets.forEachIndexed { i, seconds ->
                run.confirm(i, p.copy(decDeg = p.decDeg + seconds / 3600.0))
            }
            return run.mountDeclination()?.warningText()
        }
        assertNull(warning(0, 1, 2))
        assertNotNull(warning(0, 1, 3))
        // 模拟固定赤纬轴时包含折射修正的回读，以及现场 19″ 的提示。
        for ((message, delta) in listOf(warning(12, 6, -4) to "16.0″", warning(0, 19, 4) to "19.0″")) {
            val text = checkNotNull(message)
            assertTrue(text, text.contains(delta) && text.contains("读数") && text.contains("精度"))
            assertFalse(text, text.contains("锁紧") || text.contains("重测"))
        }
    }

    @Test fun onDemandCorrectionTakesExactlyOneAdditionalFrame() = runBlocking {
        val state = MutableStateFlow(PolarAlignController.State())
        val c = PolarAlignController(OnStepClient(), DemoPlateSolver(), this, { state.value = it }, {})
        c.automaticRefresh = false
        val ra = SkyMath.localSiderealHours(System.currentTimeMillis(), c.longitudeDeg) * 15.0
        c.start(NinaAstro.normDeg(ra - 30.0), 50.0)
        val measurement = coroutineContext.job.children.toList()
        withTimeout(3000) { measurement.joinAll() }
        assertEquals(PolarAlignController.Phase.RESULT, state.value.phase)
        assertNotNull(state.value.geometry)
        val preview = PolarSampleSession.PREVIEW_INDEX
        assertEquals(PolarSamplePhase.EMPTY, c.sampleSession.samples.value[preview].phase)
        val seq = c.sampleSession.samples.value[2].displaySequence
        c.startCorrection(single = true)
        val result = withTimeout(3000) { state.first { it.phase == PolarAlignController.Phase.RESULT && it.liveError != null } }
        assertTrue(result.message, result.geometry != null)
        assertEquals(seq + 3, c.sampleSession.samples.value[preview].displaySequence)
    }
}
