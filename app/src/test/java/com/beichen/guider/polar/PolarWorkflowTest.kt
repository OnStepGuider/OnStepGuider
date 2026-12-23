package com.beichen.guider.polar

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.sky.SkyMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class PolarWorkflowTest {
    private class Rig(vararg positions: String) {
        var time = 0L
        var gear = 4
        var ignoreGear = false
        var ignoreAxisStop = false
        var ignoreAllStop = false
        val failedWrites = mutableSetOf<String>()
        val stopReplies = mutableListOf<String?>()
        val logs = mutableListOf<String>()
        var firstStopAt: Long? = null
        var allStopAt: Long? = null
        var active = false
        var flags = "NpET"
        val commands = mutableListOf<String>()
        private val readings = positions.iterator()
        private var ra = "00:00:00"
        val sweep = PolarSweep(
            read = {
                when (it) {
                    ":GU" -> if (firstStopAt != null && stopReplies.isNotEmpty()) stopReplies.removeAt(0)
                        else flags + (if (active) "g" else "") + "0${gear}0"
                    ":GR" -> {
                        if (readings.hasNext()) ra = readings.next()
                        ra
                    }
                    ":GD" -> "+30*00:00"
                    else -> error("unexpected read $it")
                }
            },
            send = write@{
                commands.add(it)
                if (it.startsWith(":Q") && firstStopAt == null) firstStopAt = time
                if (it == ":Q") allStopAt = time
                if (it in failedWrites) return@write false
                when {
                    it.startsWith(":R") && !ignoreGear -> gear = it.last().digitToInt()
                    it.startsWith(":M") -> active = true
                    it == ":Q" -> if (!ignoreAllStop) active = false
                    it.startsWith(":Q") && !ignoreAxisStop -> active = false
                }
                true
            },
            now = { time }, pause = { time += it },
            log = { logs.add(it) },
        )
    }

    @Test fun eastAcrossZeroAndSettle() = runBlocking {
        val rig = Rig("23:30:00", "00:00:00", "00:30:00")
        val progress = mutableListOf<Double>()
        rig.sweep.move(SweepDirection.EAST, 15.0, 8) { progress.add(it) }
        assertEquals(listOf(7.5, 15.0), progress)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":R4"), rig.commands)
        val point = rig.sweep.settled()
        assertTrue(rig.time >= 3000)
        assertEquals(7.5, point.raDeg, 0.001)
        assertEquals(30.0, point.decDeg, 0.001)
    }

    @Test fun westAcrossZeroAndRetryStop() = runBlocking {
        val rig = Rig("00:30:00", "23:30:00").apply { ignoreAxisStop = true }
        rig.sweep.move(SweepDirection.WEST, 15.0, 7) {}
        assertEquals(listOf(":R7", ":Mw", ":Qw", ":Q", ":R4"), rig.commands)
        assertFalse(rig.active)
    }

    @Test fun interruptAndBadReadingsAlwaysStop() = runBlocking {
        for (next in listOf("00:00:00", "23:00:00", "02:00:00", "?", "00:15:00")) {
            val rig = Rig("00:00:00", next)
            val failure = runCatching {
                rig.sweep.move(SweepDirection.EAST, 15.0, 8) {
                    if (next == "00:15:00") throw CancellationException("STOP")
                }
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            if (next == "00:00:00") assertTrue(rig.firstStopAt!! in 5000..5200)
            if (next == "00:15:00") assertTrue(failure is CancellationException)
            assertEquals(listOf(":R8", ":Me", ":Qe", ":R4"), rig.commands)
        }
    }

    @Test fun tenDegreeSweepAllowsDecelerationButWaitsForStableCoordinates() = runBlocking {
        val rig = Rig("00:00:00", "00:38:48", "00:40:48", "00:41:00", "00:41:12")
        rig.stopReplies.addAll(listOf("NpgET080#", "NpgET080#", "NpgET080#", "NpET080#", "NpET080#"))
        var stopping = 0
        rig.sweep.move(SweepDirection.EAST, 10.0, 8, onStopping = { stopping++ }) {}
        assertEquals(1, stopping)
        assertEquals(300L, rig.allStopAt!! - rig.firstStopAt!!)
        assertEquals(1500L, rig.time - rig.firstStopAt!!)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
        assertTrue(rig.logs.any { "NpgET080" in it })
        val confirmedAt = rig.time
        val point = rig.sweep.settled()
        assertTrue(rig.time - confirmedAt >= 3300L)
        assertEquals(10.3, point.raDeg, 0.001)
    }

    @Test fun badRepliesAndOneIdleReadingDoNotConfirmAStop() = runBlocking {
        val rig = Rig("00:00:00", "00:40:00")
        rig.stopReplies.addAll(listOf(null, "?", "NpET080", "NpGET080", "NpET080", "NpET080"))
        rig.sweep.move(SweepDirection.EAST, 10.0, 8) {}
        assertEquals(1800L, rig.time - rig.firstStopAt!!)
        assertEquals(1, rig.commands.count { it == ":Q" })
        assertEquals(1, rig.commands.count { it == ":Me" })
    }

    @Test fun missingStatusPersistentMotionOrTrackingLossNeverAdvance() = runBlocking {
        for (reply in listOf(null, "NpET", "NpET00", "NpgET080", "nNpET080", "pET080", "NpET081", "NPET080")) {
            val rig = Rig("00:00:00", "00:40:00")
            rig.stopReplies.addAll(List(20) { reply })
            val error = runCatching { rig.sweep.move(SweepDirection.EAST, 10.0, 8) {} }.exceptionOrNull()
            assertTrue("reply=$reply", error?.message?.contains("手动停机") == true)
            assertTrue(rig.time - rig.firstStopAt!! <= 4000L)
            assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
        }
    }

    @Test fun ignoredStopCommandsAbortAtDeadlineWithoutRestartingMotion() = runBlocking {
        val rig = Rig("00:00:00", "00:40:00").apply {
            ignoreAxisStop = true
            ignoreAllStop = true
        }
        val error = runCatching { rig.sweep.move(SweepDirection.EAST, 10.0, 8) {} }.exceptionOrNull()
        assertTrue(error?.message?.contains("仍报告移动") == true)
        assertTrue(rig.active)
        assertEquals(4000L, rig.time - rig.firstStopAt!!)
        assertEquals(listOf(":R8", ":Me", ":Qe", ":Q", ":R4"), rig.commands)
    }

    @Test fun failedWritesTriggerImmediateFallbackAndAreNeverTreatedAsSuccess() = runBlocking {
        val rig = Rig("00:00:00", "00:40:00")
        rig.failedWrites.add(":Qe")
        rig.sweep.move(SweepDirection.EAST, 10.0, 8) {}
        assertEquals(rig.firstStopAt, rig.allStopAt)
        assertFalse(rig.active)
        val lost = Rig("00:00:00", "00:40:00")
        lost.failedWrites.addAll(listOf(":Qe", ":Q"))
        val error = runCatching { lost.sweep.move(SweepDirection.EAST, 10.0, 8) {} }.exceptionOrNull()
        assertTrue(error?.message?.contains("写入失败") == true)
        assertEquals(4, lost.gear)
        val failedStart = Rig("00:00:00")
        failedStart.failedWrites.add(":Mw")
        assertTrue(runCatching { failedStart.sweep.move(SweepDirection.WEST, 10.0, 8) {} }.isFailure)
        assertEquals(listOf(":R8", ":Mw", ":Qw", ":R4"), failedStart.commands)
    }

    @Test fun cannotMoveWhenStateOrSpeedIsUnconfirmed() = runBlocking {
        for (flags in listOf("nNpET", "pET", "NPET", "NpAT", "NpETg", "NpET")) {
            val rig = Rig().apply { this.flags = flags; ignoreGear = true }
            assertTrue(runCatching { rig.sweep.move(SweepDirection.WEST, 15.0, 8) {} }.isFailure)
            assertFalse(rig.commands.contains(":Mw"))
        }
        assertTrue(runCatching { Rig().sweep.settled(2000) }.isFailure)
    }

    @Test fun onlyAcceptNewExposureAfterSettling() {
        val frame = FrameHub.Frame(ByteArray(1), 1, 1, 9000, 42)
        assertFalse(PolarCapture.fresh(frame, 42, 8000, 1000))
        assertFalse(PolarCapture.fresh(frame, 41, 8001, 1000))
        assertTrue(PolarCapture.fresh(frame, 41, 8000, 1000))
    }

    @Test fun duplicateSamplesAreRejected() {
        val p = NinaPolarMath.SolvePoint(90.0, 35.0, 1700000000000L)
        assertNull(NinaPolarMath.determine(listOf(p,p,p), NinaAstro.Site(35.0, 110.0),
            NinaAstro.RefractionParams.GEOMETRIC, true))
    }

    @Test fun disconnectedDslrStopsBeforeTrackingOrCapture() = runBlocking {
        val state = MutableStateFlow(PolarAlignController.State())
        val control = PolarAlignController(OnStepClient(), CatalogPlateSolver(), this, { state.value = it }, {})
        control.manualSite = true
        control.frameProviderName = "单反 · 实时取景"
        control.cameraReady = { false }
        control.prepareGuideCamera = { error("不得切换到导星相机") }
        control.frameProvider = { error("断开后不得拍照") }
        control.start(140.0, 45.0)
        val failed = withTimeout(3000) { state.first { it.phase == PolarAlignController.Phase.ERROR } }
        assertTrue(failed.message, failed.message.contains("实时取景 未就绪"))
        assertNull(control.previewFrame)
    }

    @Test fun noPhotoPausesWithoutFallingBackToAnotherCamera() = runBlocking {
        val state = MutableStateFlow(PolarAlignController.State())
        var photos = 0
        val control = PolarAlignController(OnStepClient(), CatalogPlateSolver(), this, { state.value = it }, {})
        control.manual = true
        control.manualSite = true
        control.frameProvider = { photos++; null }
        control.start(140.0, 45.0)
        val paused = withTimeout(6000) { state.first { it.action != null } }
        assertEquals(PolarAlignController.Action.RETRY, paused.action)
        assertEquals(0, paused.step)
        assertEquals(1, photos)
        assertNull(control.previewFrame)
        control.frameProvider = { photos++; throw PolarCaptureFailure("仅收到 NEF，请选择 JPEG。") }
        control.advance()
        val retry = withTimeout(6000) { state.first {
            it.action == PolarAlignController.Action.RETRY && it.message.contains("仅收到 NEF")
        } }
        assertEquals(0, retry.step)
        assertFalse(retry.message.contains("已保留前面的采点"))
        assertFalse(retry.message.contains("无新帧"))
        assertNull(control.previewFrame)
        control.stop()
        withTimeout(1000) { state.first { it.phase == PolarAlignController.Phase.IDLE } }
        assertEquals(2, photos)
    }

    @Test fun automaticAndManualMeasurementWithRetryAndLiveCorrection() = runBlocking {
        for (dir in SweepDirection.values()) {
            val solver = DemoPlateSolver().apply { failOnce = true }
            val state = MutableStateFlow(PolarAlignController.State())
            val prompts = mutableListOf<Int>()
            var updates = 0
            lateinit var control: PolarAlignController
            control = PolarAlignController(OnStepClient(), solver, this, {
                state.value = it
                if (it.action == PolarAlignController.Action.NEXT_POINT) {
                    prompts.add(it.step)
                    control.advance()
                }
                if (it.liveError != null) updates++
            }, {})
            control.direction = dir
            control.manual = dir == SweepDirection.WEST
            control.toleranceArcMin = 30.0
            val ra = SkyMath.localSiderealHours(System.currentTimeMillis(), control.longitudeDeg) * 15.0
            control.start(NinaAstro.normDeg(ra - dir.sign * 30), 50.0)
            val result = withTimeout(6000) {
                state.first { it.autoCompleted || it.phase == PolarAlignController.Phase.ERROR ||
                    it.action == PolarAlignController.Action.RETRY || it.nearEastWest }
            }
            control.stop()
            assertTrue(result.message, result.autoCompleted)
            assertEquals(3, result.measuredPoints.size)
            assertEquals(if (control.manual) listOf(1, 2) else emptyList<Int>(), prompts)
            assertEquals(2, updates)
            assertNotNull(result.geometry)
            assertEquals(12.0, result.liveError!!.altitudeErrorArcmin, 1.0)
        }
    }
}
