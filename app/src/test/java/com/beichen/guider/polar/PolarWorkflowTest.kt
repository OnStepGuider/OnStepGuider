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
        var active = false
        var flags = "NpET"
        val commands = mutableListOf<String>()
        private val readings = positions.iterator()
        private var ra = "00:00:00"
        val sweep = PolarSweep(
            read = {
                when (it) {
                    ":GU" -> flags + (if (active) "g" else "") + "0${gear}0"
                    ":GR" -> {
                        if (readings.hasNext()) ra = readings.next()
                        ra
                    }
                    ":GD" -> "+30*00:00"
                    else -> error("unexpected read $it")
                }
            },
            send = {
                commands.add(it)
                when {
                    it.startsWith(":R") && !ignoreGear -> gear = it.last().digitToInt()
                    it.startsWith(":M") -> active = true
                    it == ":Q" || it.startsWith(":Q") && !ignoreAxisStop -> active = false
                }
                true
            },
            now = { time }, pause = { time += it },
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
            if (next == "00:00:00") assertTrue(rig.time in 5000..5400)
            if (next == "00:15:00") assertTrue(failure is CancellationException)
            assertEquals(listOf(":R8", ":Me", ":Qe", ":R4"), rig.commands)
        }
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

    @Test fun repeatedImageIsRejectedEvenWithNewTimestampAndRaWrap() {
        val p = NinaPolarMath.SolvePoint(0.0, 79.46, 1700000000000L)
        val other = p.copy(raDeg = 1.6, decDeg = 79.49, epochMillis = p.epochMillis + 15_000)
        val repeat = p.copy(raDeg = 360.0, epochMillis = p.epochMillis + 30_000)
        for (points in listOf(listOf(p, other, repeat), listOf(p, repeat, other), listOf(other, p, repeat))) {
            assertNull(NinaPolarMath.determine(points, NinaAstro.Site(35.0, 110.0),
                NinaAstro.RefractionParams.GEOMETRIC))
        }
    }

    @Test fun manualWithoutMountRepositionsWithoutMisreportingSolveFailure() = runBlocking {
        val state = MutableStateFlow(PolarAlignController.State())
        val fields = listOf(350.0, 351.6, 5.0, 20.0)
        var shots = 0
        val solver = object : PlateSolver {
            override val displayName = "test"
            override fun solve(
                luma: ByteArray, width: Int, height: Int, focalMm: Double, pixelUm: Double,
                bin: Int, approxRaDeg: Double, approxDecDeg: Double,
            ) = SolveResult(PolarAlignSolver.SkyPoint(fields[luma[0].toInt()], 50.0), 1.0, 1, "ok")
        }
        val controller = PolarAlignController(OnStepClient(), solver, this, { state.value = it }, {})
        controller.manual = true
        controller.manualSite = true
        controller.exposureMs = 0
        controller.automaticRefresh = false
        controller.frameProvider = {
            FrameHub.Frame(byteArrayOf((shots++).toByte()), 1, 1, System.currentTimeMillis(), shots.toLong())
        }
        try {
            controller.start(350.0, 50.0)
            withTimeout(20_000) {
                state.first { it.action == PolarAlignController.Action.NEXT_POINT }
                controller.advance()
                val prompt = state.first { it.action != null && shots == 2 }
                assertEquals(prompt.message, PolarAlignController.Action.NEXT_POINT, prompt.action)
                assertTrue(prompt.message, "照片已解析" in prompt.message)
                assertNull(controller.sampleSession.adviceFor(1))
                assertEquals(PolarSamplePhase.REPOSITION, controller.sampleSession.samples.value[1].phase)
                controller.advance()
                state.first { it.step == 2 && it.action == PolarAlignController.Action.NEXT_POINT }
                controller.advance()
                val result = state.first { it.phase == PolarAlignController.Phase.RESULT }
                assertEquals(listOf(350.0, 5.0, 20.0), result.measuredPoints.map { it.raDeg })
                assertEquals(4, shots)
            }
        } finally {
            controller.stop()
        }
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
                if (it.action == PolarAlignController.Action.NEXT_POINT) {
                    prompts.add(it.step)
                    control.advance()
                }
                if (it.liveError != null) updates++
                // 在发布完成状态前记下本帧。state.first 可能在另一个线程立即返回。
                state.value = it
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
