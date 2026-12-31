package com.beichen.guider.focus

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class FocusRunTest {
    private val sweep = listOf(850, 900, 950, 1000, 1050, 1100, 1150)

    private class Rig {
        val replies = mutableMapOf(":FT" to "S2#", ":FI" to "0#", ":FM" to "2000#", ":Fp" to "0", ":Fc" to "0")
        val moves = mutableListOf<Int>()
        val photos = mutableListOf<Int>()
        val updates = mutableListOf<FocusProgress>()
        val last get() = updates.last()
        var position = 1000
        var connected = true
        var stuck = false
        var roundTravel = 0
        var ack = "1"
        var stopAccepted = true
        var stops = 0
        var polls = 0
        var onPoll: (() -> String)? = null

        private fun query(command: String): String {
            check(connected) { "调焦连接已更换" }
            if (command.startsWith(":FS")) {
                val target = command.removePrefix(":FS").toInt()
                moves += target
                if (!stuck && ack == "1") position = target + roundTravel
                return ack
            }
            if (command == ":FT" && moves.isNotEmpty() && stops == 0) {
                polls++
                onPoll?.let { return it() }
            }
            return replies[command] ?: when (command) {
                ":FG" -> " $position# "
                else -> throw AssertionError("意外指令 $command")
            }
        }

        fun run(timeoutMs: Long = 1000) = FocusRun(
            query = { query(it) },
            stop = { stops++; connected && stopAccepted },
            update = { updates += it },
            settleMs = 0, pollMs = 1, timeoutMs = timeoutMs,
        )

        fun frame(at: Int): FocusSample {
            val distance = (at - 1025) / 50.0
            return FocusSample(at, 1.5 + 0.2 * distance * distance, 9)
        }

        suspend fun scan(
            step: Int = 50, probe: Boolean = false, timeoutMs: Long = 1000,
            subject: FocusSubject = FocusSubject.STARS, capture: suspend (Int) -> FocusSample = { frame(it) },
        ) {
            run(timeoutMs).scan(step, probe, subject) { at ->
                assertEquals("只能在预期位置拍摄", at, position)
                photos += at
                capture(at)
            }
        }
    }

    @Test fun readAndProbeNeverMoveTheFocuser() = runBlocking {
        val rig = Rig()
        rig.run().adjust(0)
        assertEquals(0..2000, rig.last.range)
        assertEquals(1000, rig.last.position)
        rig.scan(probe = true)
        assertFalse(rig.last.failure)
        assertTrue(rig.last.message.contains("9 星"))
        assertEquals(listOf(1000), rig.photos)
        assertTrue(rig.moves.isEmpty())
        assertEquals(0, rig.stops)
    }

    @Test fun fineAdjustmentWaitsForTwoConsecutiveIdlePollsAtAbsoluteTarget() = runBlocking {
        for (delta in listOf(-100, -1, 1, 100)) {
            val rig = Rig()
            rig.onPoll = { if (rig.polls == 2) "M2#" else "S2#" }
            rig.run().adjust(delta)
            assertFalse(rig.last.message, rig.last.failure)
            assertEquals(listOf(1000 + delta), rig.moves)
            assertEquals(1000 + delta, rig.last.position)
            assertTrue(rig.polls >= 4)
            assertEquals(0, rig.stops)
        }
    }

    @Test fun scanProbesSweepsApproachesFromBelowAndVerifiesAtTheFit() = runBlocking {
        val rig = Rig()
        rig.scan()
        assertFalse(rig.last.message, rig.last.failure)
        assertEquals(sweep + listOf(975, 1025), rig.moves)
        assertEquals(listOf(1000) + sweep + 1025, rig.photos)
        assertEquals(sweep.map(rig::frame), rig.last.samples)
        assertEquals(1025, rig.last.fit?.target)
        assertEquals(1025, rig.last.position)
        assertEquals(0, rig.stops)
    }

    @Test fun usesRoundedActualPositionsOnlyForScansAndRequiresRealMotion() = runBlocking {
        val rig = Rig()
        rig.roundTravel = -1
        rig.scan()
        assertFalse(rig.last.message, rig.last.failure)
        assertEquals(sweep.map { it - 1 }, rig.last.samples.map { it.position })
        assertEquals(1024, rig.last.position)
        rig.run(timeoutMs = 40).adjust(1)
        assertTrue(rig.last.failure)
        assertEquals(1, rig.stops)
    }

    @Test fun changingCompensationDuringExposureBlocksNextMoveAndReturn() = runBlocking {
        val rig = Rig()
        rig.scan { at ->
            if (at == 850) rig.replies[":Fc"] = "1"
            rig.frame(at)
        }
        assertTrue(rig.last.failure)
        assertEquals(listOf(850), rig.moves)
        assertEquals(1, rig.stops)
    }

    @Test fun ordinarySceneNeedsNoStarsAndRejectsBadVerificationOrSubjectSwitch() = runBlocking {
        for (failure in listOf("", "worse", "mixed", "blank")) {
            val rig = Rig()
            rig.scan(subject = FocusSubject.OBJECT) { at ->
                val score = 60 / kotlin.math.hypot(1.0, (at - 973) / 80.0)
                val p = FocusSample(at, score, 0, FocusSubject.OBJECT)
                when {
                    failure == "worse" && rig.photos.size == 9 -> p.copy(value = 30.0)
                    failure == "mixed" && rig.photos.size == 4 -> rig.frame(at)
                    failure == "blank" -> error("目标缺少纹理")
                    else -> p
                }
            }
            assertEquals(failure.isNotEmpty(), rig.last.failure)
            if (failure.isEmpty()) {
                assertTrue(rig.last.message.contains("清晰度"))
                assertTrue(rig.position in 968..978)
                assertEquals(9, rig.photos.size)
            } else {
                assertEquals(1000, rig.position)
                if (failure == "blank") assertTrue(rig.moves.isEmpty())
            }
        }
    }

    @Test fun refusesMotionWhenBusyPseudoAbsoluteCompensatedOrMissingReliableReadback() = runBlocking {
        for ((command, reply) in listOf(
            ":FT" to "M1#", ":FT" to "S?#", ":FT" to "", ":Fp" to "1", ":Fp" to "",
            ":Fc" to "1", ":Fc" to "?", ":FG" to "--#", ":FI" to "1100#", ":FM" to "0#",
        )) {
            val rig = Rig()
            rig.replies[command] = reply
            rig.run().adjust(5)
            assertTrue("$command $reply", rig.last.failure)
            rig.scan()
            assertTrue("$command $reply", rig.last.failure)
            assertTrue(rig.moves.isEmpty())
            assertTrue(rig.photos.isEmpty())
            assertEquals(0, rig.stops)
        }
    }

    @Test fun checksEntireTravelAndInputBoundsBeforeTheFirstExposure() = runBlocking {
        for ((limit, value) in listOf(":FI" to "851#", ":FM" to "1149#")) {
            val rig = Rig()
            rig.replies[limit] = value
            rig.scan()
            assertTrue(rig.last.failure)
            assertTrue(rig.moves.isEmpty())
            assertTrue(rig.photos.isEmpty())
        }
        val rig = Rig()
        for (step in listOf(4, 201)) {
            rig.scan(step)
            assertTrue(rig.last.failure)
        }
        rig.run().adjust(101)
        assertTrue(rig.last.failure)
        rig.position = Int.MAX_VALUE - 2
        rig.replies[":FM"] = Int.MAX_VALUE.toString()
        rig.run().adjust(5)
        assertTrue(rig.last.failure)
        assertTrue(rig.moves.isEmpty())
        assertTrue(rig.photos.isEmpty())
    }

    @Test fun noStarsAtProbePreventsAnyMove() = runBlocking {
        val rig = Rig()
        rig.scan { rig.frame(it).copy(stars = 2) }
        assertTrue(rig.last.failure)
        assertEquals(listOf(1000), rig.photos)
        assertTrue(rig.moves.isEmpty())
        assertEquals(0, rig.stops)
    }

    @Test fun oneSidedCurveReturnsToOriginWithoutAnotherExposure() = runBlocking {
        val rig = Rig()
        rig.scan { FocusSample(it, it / 500.0, 5) }
        assertTrue(rig.last.failure)
        assertNull(rig.last.fit)
        assertEquals(sweep + 1000, rig.moves)
        assertEquals(listOf(1000) + sweep, rig.photos)
        assertEquals(1000, rig.last.position)
        assertEquals(0, rig.stops)
    }

    @Test fun badFrameOrCameraFailureAbortsSweepAndReturnsToOrigin() = runBlocking {
        for (mode in listOf("stars", "position", "hfr", "camera")) {
            val rig = Rig()
            rig.scan { at ->
                val frame = rig.frame(at)
                if (at != 900) frame else when (mode) {
                    "stars" -> frame.copy(stars = 2)
                    "position" -> frame.copy(position = 850)
                    "hfr" -> frame.copy(value = Double.NaN)
                    else -> error("取图失败")
                }
            }
            assertTrue(rig.last.failure)
            assertEquals(listOf(850, 900, 1000), rig.moves)
            assertEquals(listOf(1000, 850, 900), rig.photos)
            assertEquals(1000, rig.last.position)
            assertEquals(0, rig.stops)
        }
    }

    @Test fun finalExposureMustCompareWellWithBothScanAndStartingFrame() = runBlocking {
        for (sharperStart in listOf(false, true)) {
            val rig = Rig()
            rig.scan { at ->
                val frame = rig.frame(at)
                when {
                    sharperStart && rig.photos.size == 1 -> frame.copy(value = 1.2)
                    !sharperStart && at == 1025 -> frame.copy(value = 2.1)
                    else -> frame
                }
            }
            assertTrue(rig.last.failure)
            assertEquals(1025, rig.last.fit?.target)
            assertEquals(sweep + listOf(975, 1025, 1000), rig.moves)
            assertEquals(1000, rig.last.position)
        }
    }

    @Test fun lostConnectionOrUnexpectedMovementPreventsFurtherTravelEvenOnBadFrames() = runBlocking {
        for (disconnect in listOf(true, false)) {
            val rig = Rig()
            rig.scan { at ->
                if (at == 850) {
                    if (disconnect) rig.connected = false else rig.position++
                }
                rig.frame(at).copy(stars = if (at == 850) 0 else 10)
            }
            assertTrue(rig.last.failure)
            assertEquals(listOf(850), rig.moves)
            assertEquals(listOf(1000, 850), rig.photos)
            assertEquals(1, rig.stops)
            if (disconnect) assertNull(rig.last.position) else assertEquals(851, rig.last.position)
        }
    }

    @Test fun stalePositionAndMovingStatusBothTimeOutWithoutMoreMoves() = runBlocking {
        for (status in listOf("S#", "M#")) {
            val rig = Rig()
            rig.stuck = true
            rig.onPoll = { status }
            rig.scan(timeoutMs = 35)
            assertTrue(rig.last.failure)
            assertEquals(listOf(850), rig.moves)
            assertEquals(listOf(1000), rig.photos)
            assertEquals(1, rig.stops)
            assertEquals(1000, rig.last.position)
        }
    }

    @Test fun cancellingDuringExposureStopsAndNeverReturnsToOrigin() = runBlocking {
        val rig = Rig()
        val exposing = CompletableDeferred<Unit>()
        val job = launch {
            rig.scan { at ->
                if (at == 850) {
                    exposing.complete(Unit)
                    awaitCancellation()
                }
                rig.frame(at)
            }
        }
        withTimeout(2000) { exposing.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(listOf(850), rig.moves)
        assertEquals(listOf(1000, 850), rig.photos)
        assertEquals(1, rig.stops)
        assertEquals(850, rig.last.position)
        assertTrue(rig.last.message.contains("取消"))
    }

    @Test fun cancellationWhileMovingRequiresIdleReadbackEvenWhenStopIsAccepted() = runBlocking {
        val rig = Rig()
        val moving = CompletableDeferred<Unit>()
        rig.onPoll = {
            rig.replies[":FT"] = "M1#"
            moving.complete(Unit)
            "M1#"
        }
        val job = launch { rig.scan() }
        withTimeout(2000) { moving.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(listOf(850), rig.moves)
        assertEquals(listOf(1000), rig.photos)
        assertEquals(1, rig.stops)
        assertNull(rig.last.position)
        assertTrue(rig.last.message.contains("停机未确认"))
    }

    @Test fun rejectedOrMissingTargetAckStopsAndUnconfirmedStopClearsPosition() = runBlocking {
        for (ack in listOf("0", "")) {
            val rig = Rig()
            rig.ack = ack
            rig.stopAccepted = false
            rig.scan()
            assertTrue(rig.last.failure)
            assertEquals(listOf(850), rig.moves)
            assertEquals(listOf(1000), rig.photos)
            assertEquals(1, rig.stops)
            assertNull(rig.last.position)
            assertTrue(rig.last.message.contains("停机未确认"))
        }
    }
}
