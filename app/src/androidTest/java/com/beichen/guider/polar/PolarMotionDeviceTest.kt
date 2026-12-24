package com.beichen.guider.polar

import android.os.SystemClock
import com.beichen.guider.camera.FrameHub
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
        val braking get() = stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt < 900

        override fun write(data: ByteArray) {
            val cmd = String(data)
            val result = when (cmd) {
                ":Gt#" -> "+30*00:00#"
                ":Gg#" -> "-110*00:00#"
                ":TQ#", ":Te#" -> "1"
                ":GU#" -> "NpET" + (if (braking || stall && moves > 0) "g" else "") + "0${gear}0#"
                ":GR#" -> listOf("00:00:00#", "00:40:48#", "01:21:36#")[index]
                ":GD#" -> if (index == 2) "+50*00:04#" else "+50*00:00#"
                ":R8#", ":R4#" -> { gear = cmd[2].digitToInt(); return }
                ":Me#" -> { index++; moves++; return }
                ":Qe#" -> { stoppedAt = SystemClock.elapsedRealtime(); return }
                ":Q#" -> { stops++; return }
                else -> error(cmd)
            }
            callback?.onData(result.toByteArray())
        }
    }

    private class Solver : PlateSolver {
        override val displayName = "test"
        var localFrame: ByteArray? = null
        var blindCount = 0
        val start = SkyMath.localSiderealHours(System.currentTimeMillis(), 110.0) * 15.0 - 20.4

        override fun solve(luma: ByteArray, width: Int, height: Int, focalMm: Double, pixelUm: Double,
                           bin: Int, approxRaDeg: Double, approxDecDeg: Double): SolveResult? = error("missing mode")

        override fun solve(luma: ByteArray, width: Int, height: Int, focalMm: Double, pixelUm: Double,
                           bin: Int, approxRaDeg: Double, approxDecDeg: Double, blind: Boolean): SolveResult? {
            val index = luma[0].toInt()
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

    private suspend fun exercise(stall: Boolean, movedWhilePaused: Boolean) = coroutineScope {
        val mount = Mount().apply { this.stall = stall }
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
            if (mount.index > 0) assertTrue(SystemClock.elapsedRealtime() - mount.stoppedAt >= 3900)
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
            assertEquals(1, solver.blindCount)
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
                assertNotNull(state.value.declinationWarning)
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

    @Test fun delayedStopBlindFallbackAndResumeSamePosition() = runBlocking { exercise(false, false) }
    @Test fun resumeRefusesChangedPosition() = runBlocking { exercise(false, true) }
    @Test fun stuckMotionBlocksCaptureAndResume() = runBlocking { exercise(true, false) }
}
