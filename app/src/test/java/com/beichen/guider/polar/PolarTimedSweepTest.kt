package com.beichen.guider.polar

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import kotlin.math.roundToInt

class PolarTimedSweepTest {
    // OnStepX GUIDE_TIME_LIMIT=10，按 48× 每秒走约 0.2°，到期自行停止且不报错。
    private class Mount(val direction: SweepDirection = SweepDirection.EAST, val cap: Long = 10000) {
        var time = 0L
        var gear = 9
        var start: Long? = null
        var travel = 0.0
        var fault = 0
        var duringStop: () -> Unit = {}
        var stopOk = true
        val runs = mutableListOf<Long>()
        val commands = mutableListOf<String>()
        val sweep = PolarSweep(
            now = { time }, pause = { time += it },
            read = { command ->
                time += 46
                val elapsed = start?.let { time - it }
                when (command) {
                    ":GU" -> "Np" + (if (elapsed != null && elapsed < cap) "g" else "") + "EW2$gear$fault"
                    ":GR" -> {
                        val moved = travel + minOf(elapsed ?: 0L, cap) / 5000.0
                        val ra = direction.target(if (direction == SweepDirection.EAST) 359.0 else 1.0, moved)
                        val seconds = (ra * 240).roundToInt() % 86400
                        String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                    }
                    ":GD" -> "+30*00:00"
                    else -> error(command)
                }
            },
            send = { cmd ->
                commands.add(cmd)
                when {
                    cmd.startsWith(":R") -> gear = cmd.last().digitToInt()
                    cmd.startsWith(":M") -> {
                        check(start == null && gear == 7 && cmd.last() == direction.command)
                        start = time
                    }
                    cmd.startsWith(":Q") -> start?.let {
                        runs.add(time - it)
                        travel += minOf(time - it, cap) / 5000.0
                        start = null
                        duringStop()
                    }
                }
                !cmd.startsWith(":Q") || stopOk
            }
        )
        suspend fun move(degrees: Double = 15.0) = sweep.move(direction, degrees, 7) {}
    }

    @Test fun slowSweepDoesNotHitTenSecondCutoffOrResetTotalTravelAcrossZero() = runBlocking {
        for (direction in SweepDirection.entries) for (degrees in listOf(5.0, 15.0, 40.0)) {
            val m = Mount(direction)
            val move = m.move(degrees)
            m.sweep.settled(move = move)
            assertEquals(degrees, m.travel, 0.12)
            assertTrue(m.runs.size > 1 && m.runs.all { it < 10000L })
            assertEquals(9, m.gear)
        }
    }

    @Test fun unplannedStopOrFaultMustNeverRestart() = runBlocking {
        for (m in listOf(Mount(cap = 4000), Mount().apply { duringStop = { fault = 3 } },
            Mount().apply { stopOk = false }, Mount().apply { duringStop = { gear = 8 } })) {
            assertTrue(runCatching { m.move() }.isFailure)
            assertEquals(1, m.commands.count { it.startsWith(":M") })
            assertEquals(9, m.gear)
        }
    }

    @Test fun stopButtonDuringHandoffCancelsNextSegment() = runBlocking {
        val m = Mount()
        val task = launch {
            m.duringStop = { cancel() }
            m.move()
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, m.commands.count { it.startsWith(":M") })
        assertEquals(9, m.gear)
    }

    @Test fun manualReleaseStopsWithoutContinuingOrChangingRatePermanently() = runBlocking {
        for (direction in SweepDirection.entries) {
            val m = Mount(direction)
            val released = CompletableDeferred<Unit>()
            val initial = if (direction == SweepDirection.EAST) 359.0 else 1.0
            var stops = 0
            m.sweep.jog(direction, 15.0, released, { ra ->
                if (direction.distance(initial, ra) >= 0.35) released.complete(Unit)
                false
            }, { stops++ })
            assertEquals(1, stops)
            assertEquals(1, m.runs.size)
            assertTrue(m.travel in 0.34..0.44)
            assertEquals(9, m.gear)
            assertEquals(listOf(":R7", ":M${direction.command}", ":Q${direction.command}", ":R9"), m.commands)
            m.sweep.jog(direction, 15.0, released, { false }, {})
            assertEquals(1, m.runs.size)
        }
    }

    @Test fun manualHoldStopsAtBoundaryOrAfterOneLeg() = runBlocking {
        val m = Mount()
        m.sweep.jog(m.direction, 15.0, CompletableDeferred(), { true }, {})
        assertTrue(m.commands.isEmpty())
        m.sweep.jog(m.direction, 15.0, CompletableDeferred(), { false }, {})
        assertTrue(m.runs.single() in 8000L..9000L)
        assertEquals(9, m.gear)
    }
}
