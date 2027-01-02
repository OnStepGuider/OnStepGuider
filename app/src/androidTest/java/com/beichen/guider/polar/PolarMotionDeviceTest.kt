package com.beichen.guider.polar

import android.os.SystemClock
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.DiagnosticJournal
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.sky.SkyMath
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

/** Android 上用真实 OnStepClient 走串口协议，驱动端与相机均为内存模拟。 */
class PolarMotionDeviceTest {
    private class Mount : OnStepLink {
        override val displayName = "TPPA test"
        override var callback: OnStepLink.Callback? = null
        override fun open() { callback?.onState(true, null) }
        override fun close() = Unit
        var index = 0
        var gear = 4
        var stoppedAt = 0L
        var stops = 0
        var moves = 0
        var stall = false
        var brakeMs = 900L
        var raReadings = listOf("00:00:00#", "00:40:48#", "01:21:36#")
        var decReading: String? = null
        val writes = mutableListOf<String>()
        var deliver: (String, ByteArray) -> Unit = { _, bytes -> callback?.onData(bytes) }
        val braking get() = stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt < brakeMs

        override fun write(data: ByteArray) {
            val cmd = String(data)
            writes.add(cmd)
            val result = when (cmd) {
                ":Gt#" -> "+30*00:00#"
                ":Gg#" -> "-110*00:00#"
                ":TQ#", ":Te#" -> "1"
                ":GU#" -> "NpET" + (if (braking || stall && moves > 0) "g" else "") + "0${gear}0#"
                ":GR#" -> raReadings[index]
                ":GD#" -> decReading ?: if (index == 2) "+50*00:04#" else "+50*00:00#"
                ":R7#", ":R8#", ":R4#" -> { gear = cmd[2].digitToInt(); return }
                ":Me#" -> { index++; moves++; return }
                ":Qe#" -> { stoppedAt = SystemClock.elapsedRealtime(); return }
                ":Q#" -> { stops++; return }
                else -> error(cmd)
            }
            deliver(cmd, result.toByteArray())
        }
    }

    private class Solver(val fields: List<PolarAlignSolver.SkyPoint>? = null) : PlateSolver {
        override val displayName = "test"
        var localFrame: ByteArray? = null
        var blindCount = 0
        var repeatLocal = false
        val start = SkyMath.localSiderealHours(System.currentTimeMillis(), 110.0) * 15.0 - 20.4

        override fun solve(luma: ByteArray, width: Int, height: Int, focalMm: Double, pixelUm: Double,
                           bin: Int, approxRaDeg: Double, approxDecDeg: Double): SolveResult? = error("missing mode")

        override fun solve(luma: ByteArray, width: Int, height: Int, focalMm: Double, pixelUm: Double,
                           bin: Int, approxRaDeg: Double, approxDecDeg: Double, blind: Boolean): SolveResult? {
            val index = luma[0].toInt()
            fields?.let {
                if (index > 0 && !blind) localFrame = luma
                if (index == 1 && repeatLocal && !blind) {
                    return SolveResult(it[0], 1.0, 1, "repeated field")
                }
                if (index > 0 && blind) {
                    assertSame(localFrame, luma)
                    blindCount++
                }
                return SolveResult(it[index], 1.0, 1, "test field")
            }
            if (index == 0 && !blind) {
                localFrame = luma
                return null
            }
            if (blind) {
                assertSame(localFrame, luma)
                blindCount++
            }
            val p = PolarAlignSolver.SkyPoint(NinaAstro.normDeg(start + index * 10.2), 50.0)
            return SolveResult(p, 1.0, 1, "ok")
        }
    }

    private suspend fun exercise(stall: Boolean, movedWhilePaused: Boolean, mount: Mount = Mount()) = coroutineScope {
        mount.stall = stall
        val client = OnStepClient().apply { attach(mount); mount.open() }
        val state = MutableStateFlow(PolarAlignController.State())
        val solver = Solver()
        val c = PolarAlignController(client, solver, this, { state.value = it }, {})
        val shots = mutableListOf<Int>()
        c.pointSpacingDeg = 10.0
        c.exposureMs = 0
        c.automaticRefresh = false
        c.frameProvider = {
            assertFalse(mount.braking)
            if (mount.index > 0) assertTrue(SystemClock.elapsedRealtime() - mount.stoppedAt >= mount.brakeMs + 3_000L)
            shots.add(mount.index)
            if (shots.size == 2) null else FrameHub.Frame(
                byteArrayOf(mount.index.toByte()), 1, 1, System.currentTimeMillis(), shots.size.toLong())
        }
        suspend fun awaitIdle() {
            val tasks = this@coroutineScope.coroutineContext.job.children.toList()
            withTimeout(25_000) { tasks.joinAll() }
        }
        try {
            c.start(0.0, 50.0)
            val paused = withTimeout(20_000) {
                state.first { it.action != null || it.phase == PolarAlignController.Phase.ERROR }
            }
            assertEquals(paused.message, 0L, client.timeoutCount)
            assertEquals(paused.message, 1, solver.blindCount)
            assertEquals(1, mount.moves)
            assertEquals(1, mount.stops)
            assertEquals(4, mount.gear)
            if (stall) {
                assertTrue(paused.message, paused.message.contains("仍报告移动"))
                assertNull(paused.resumePlan)
                assertEquals(listOf(0), shots)
                return@coroutineScope
            }
            assertEquals(paused.message, PolarAlignController.Action.RETRY, paused.action)
            c.stop()
            awaitIdle()
            val plan = checkNotNull(state.value.resumePlan)
            assertEquals(1, plan.startIndex)
            assertFalse(plan.moveFirst)
            if (movedWhilePaused) mount.index = 0
            c.resumeMeasurement()
            awaitIdle()
            if (movedWhilePaused) {
                assertTrue(state.value.message, state.value.message.contains("指向与暂停时不符"))
                assertEquals(listOf(0, 1), shots)
                assertEquals(1, mount.moves)
                assertNull(state.value.resumePlan)
            } else {
                assertEquals(state.value.message, PolarAlignController.Phase.RESULT, state.value.phase)
                assertTrue(checkNotNull(state.value.declinationWarning).contains("4.0″"))
                assertEquals(3, state.value.measuredPoints.size)
                assertEquals(listOf(0, 1, 1, 2), shots)
                assertEquals(2, mount.moves)
                assertEquals(2, mount.stops)
                assertEquals(4, mount.gear)
            }
        } finally {
            c.stop()
            client.detach()
        }
    }

    @Test fun delayedStopBlindFallbackAndResumeSamePosition() = runBlocking {
        val mount = Mount()
        val slow = mutableSetOf(":Gt#", ":GU#", "stop:GU#")
        mount.deliver = { cmd, bytes ->
            val key = if (mount.stoppedAt > 0) "stop$cmd" else cmd
            // write 返回后再异步送达，覆盖真实串口的等待回包阶段。
            if (slow.remove(key)) launch {
                delay(2_200)
                mount.callback?.onData(bytes)
            } else mount.callback?.onData(bytes)
        }
        exercise(false, false, mount)
        assertTrue(slow.isEmpty())
    }

    @Test fun missingInitialStatusTimesOutWithoutExposureOrMotion() = runBlocking {
        val mount = Mount()
        mount.deliver = { cmd, bytes -> if (cmd != ":GU#") mount.callback?.onData(bytes) }
        val client = OnStepClient().apply { attach(mount); mount.open() }
        val state = MutableStateFlow(PolarAlignController.State())
        val c = PolarAlignController(client, Solver(), this, { state.value = it }, {})
        var shots = 0
        c.frameProvider = { shots++; null }
        try {
            val start = SystemClock.elapsedRealtime()
            c.start(0.0, 50.0)
            val failure = withTimeout(5_000) { state.first { it.phase == PolarAlignController.Phase.ERROR } }
            assertTrue(failure.message, failure.message.contains("无法确认架台状态"))
            assertTrue(SystemClock.elapsedRealtime() - start >= 2_900)
            assertEquals(1L, client.timeoutCount)
            assertEquals(0, shots)
            assertEquals(0, mount.moves)
        } finally {
            c.stop()
            client.detach()
        }
    }

    @Test fun resumeRefusesChangedPosition() = runBlocking { exercise(false, true) }
    @Test fun longBrakingFinishesBeforeExposureAndSamePointRetry() = runBlocking {
        exercise(false, false, Mount().apply { brakeMs = 6_400L })
    }
    @Test fun stuckMotionBlocksCaptureAndResume() = runBlocking { exercise(true, false) }

    // 现场记录中停轴后约 1.8 秒才首次读到运动标志清除。后两点为合成值，
    // 从截图首点绕偏轴转 15° 两次，第二点解算赤经仅变 1.60°。
    private suspend fun nearPole(manual: Boolean, jump: Boolean = false, jog: Boolean = false) = coroutineScope {
        val mount = Mount().apply {
            brakeMs = 1_802L
            raReadings = listOf("23:30:00#", "00:30:00#", "01:30:00#")
            decReading = "+90*00:00#"
        }
        val client = OnStepClient().apply { attach(mount); mount.open() }
        val fields = listOf(
            PolarAlignSolver.SkyPoint(141.244, 79.460),
            if (jump) PolarAlignSolver.SkyPoint(142.848147, 20.0) else PolarAlignSolver.SkyPoint(142.848147, 79.494469),
            PolarAlignSolver.SkyPoint(144.374078, 79.596177),
        )
        val states = MutableStateFlow(PolarAlignController.State())
        val shots = mutableListOf<Int>()
        val logs = mutableListOf<String>()
        var prompts = 0
        lateinit var c: PolarAlignController
        val solver = Solver(fields).apply { repeatLocal = manual }
        c = PolarAlignController(client, solver, this, {
            states.value = it
            if (jog && it.canJog) {
                if (it.jogging == null) {
                    if (mount.index < it.step) c.beginJog(SweepDirection.EAST) else c.advance()
                } else {
                    c.advance() // 按住时误触采点，必须等停轴并再次确认
                    if (mount.index == it.step) c.endJog()
                }
            } else if (manual && it.action == PolarAlignController.Action.NEXT_POINT) {
                // 第一次误按确认，架台尚未动，不应曝光或丢掉第 1 点。
                if (++prompts > 1) mount.index = it.step
                c.advance()
            }
        }, { logs.add(it) })
        c.manual = manual
        c.exposureMs = 0
        c.automaticRefresh = false
        c.frameProvider = {
            if ((!manual || jog) && mount.index > 0) {
                assertTrue(SystemClock.elapsedRealtime() - mount.stoppedAt >= mount.brakeMs + 3_000)
            }
            shots.add(mount.index)
            FrameHub.Frame(byteArrayOf(mount.index.toByte()), 1, 1, System.currentTimeMillis(), shots.size.toLong())
        }
        val journal = DiagnosticJournal(SystemClock::elapsedRealtime)
        val previousSink = ConnectionDiagnostics.sink
        ConnectionDiagnostics.sink = journal.link
        try {
            c.start(Double.NaN, Double.NaN)
            val end = withTimeout(30_000) {
                states.first { it.result != null || it.phase == PolarAlignController.Phase.ERROR ||
                    it.action == PolarAlignController.Action.RETRY }
            }
            assertEquals(listOf(0, 1, 2), shots)
            assertEquals(if (manual && !jog) 0 else 2, mount.moves)
            assertTrue(logs.any { "解算赤经" in it && "架台" in it })
            assertNull(c.sampleSession.adviceFor(1))
            val events = journal.snapshot().events.filter { it.event == "polar_point" }.map { it.values() }
            val second = events.single { it["stage"] == "ACCEPTED" && it["point"] == "2" }
            assertEquals(15.0, second.getValue("mount_delta_deg").toDouble(), 1e-6)
            assertEquals(1.604147, second.getValue("solved_ra_delta_deg").toDouble(), 1e-6)
            assertFalse(events.toString().contains("141.244"))
            if (jump) {
                assertEquals(PolarAlignController.Phase.ERROR, end.phase)
                assertTrue(end.message, "星场角距超过架台行程" in end.message)
                assertNull(end.result)
                assertEquals("GEOMETRY_REJECTED", events.last()["stage"])
                return@coroutineScope
            }
            assertEquals(end.message, PolarAlignController.Phase.RESULT, end.phase)
            assertEquals(fields, end.measuredPoints)
            assertEquals("COMPLETE", events.last()["stage"])
            assertNull(end.declinationWarning)
            assertEquals(0.0, events.last().getValue("dec_spread_arcsec").toDouble(), 1e-6)
            assertEquals("false", events.last()["dec_warning"])
            assertEquals(if (manual) 1 else 0, solver.blindCount)
            if (jog) {
                assertEquals(2, mount.writes.count { it == ":Qe#" })
                assertEquals(4, mount.gear)
            } else if (manual) {
                assertEquals(3, prompts)
                assertTrue(mount.writes.all { it.startsWith(":G") })
            }
        } finally {
            ConnectionDiagnostics.sink = previousSink
            c.stop()
            client.detach()
        }
    }

    @Test fun automaticNearPoleTrustsSettledMountTravel() = runBlocking { nearPole(false) }
    @Test fun manualNearPoleChecksConnectedMountBeforeExposure() = runBlocking { nearPole(true) }
    @Test fun manualJogKeepsFirstPointAndNeedsConfirmationBeforeEachShot() = runBlocking { nearPole(true, jog = true) }
    @Test fun impossibleFieldJumpRejectedAfterAllThreeExposures() = runBlocking { nearPole(true, jump = true) }
}
