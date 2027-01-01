package com.beichen.guider.polar

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executor

class PolarUvcTest {
    @Test fun intervalUsesTheSameBoundsAndUnitsAsTheKeypad() {
        assertEquals(100, PolarExposure.parseMs("0.1"))
        assertEquals(2500, PolarExposure.parseMs("2,5"))
        assertEquals(30_000, PolarExposure.parseMs("30"))
        for (bad in listOf("", "-1", "0", "0.099", "30.001", "NaN", "Infinity")) {
            assertNull(bad, PolarExposure.parseMs(bad))
        }
    }

    @Test fun firstFrameIsImmediateAndExtraVideoFramesAreSkipped() {
        for (interval in listOf(100, 300, 2000, 5000, 30_000)) {
            val clock = PolarPreviewCadence()
            val times = (0L..3L * interval step 10).filter { now ->
                (clock.remainingMs(now, interval) == 0L).also { if (it) clock.presented(now) }
            }
            assertEquals(listOf(0L, 1L * interval, 2L * interval, 3L * interval), times)
        }
    }

    @Test fun changingTheIntervalRestartsItAndALateFrameNeverCausesABurst() {
        val clock = PolarPreviewCadence()
        assertEquals(0L, clock.remainingMs(100, 300))
        clock.presented(100)
        assertEquals(5000L, clock.remainingMs(399, 5000))
        assertEquals(2000L, clock.remainingMs(500, 2000))
        assertEquals(1L, clock.remainingMs(2499, 2000))
        assertEquals(0L, clock.remainingMs(8000, 2000))
        clock.presented(8000)
        assertEquals(1999L, clock.remainingMs(8001, 2000))
    }

    @Test fun solvedFramesAndOtherCamerasBypassTheWaitAndReconnectionStartsFresh() {
        val clock = PolarPreviewCadence()
        assertEquals(0L, clock.remainingMs(10, 30_000))
        clock.presented(10)
        assertEquals(0L, clock.remainingMs(11, 0))
        clock.presented(11)
        assertEquals(0L, clock.remainingMs(12, 0))
        assertEquals(0L, clock.remainingMs(13, 30_000))
    }

    @Test fun uvcWaitsForANewFrameAfterSettlingButUsesItsOwnTimestamp() {
        val frame = FrameHub.Frame(ByteArray(4), 2, 2, 20_000L, 5L, uvcSamples = 4)
        assertFalse(PolarCapture.fresh(frame, 4L, 18_001L, 2000))
        assertFalse(PolarCapture.fresh(frame, 5L, 18_000L, 2000))
        assertTrue(PolarCapture.fresh(frame, 4L, 18_000L, 2000))
        assertEquals(20_000L, PolarCapture.epochMs(frame, 2000))
        assertEquals(20_000L, PolarCapture.epochMs(frame.copy(uvcSamples = 1), 5000))
        assertEquals(17_500L, PolarCapture.epochMs(frame.copy(uvcSamples = 0), 5000))
    }

    @Test fun actualUvcCaptureLeavesGuideSettingsAloneAndDisplaysTheSolvedFrame() = runBlocking {
        val state = MutableStateFlow(PolarAlignController.State())
        var appliedExposure: Int? = null
        val solver = object : PlateSolver {
            override val displayName = "test"
            override fun solve(
                luma: ByteArray, width: Int, height: Int, focalMm: Double, pixelUm: Double,
                bin: Int, approxRaDeg: Double, approxDecDeg: Double,
            ) = SolveResult(PolarAlignSolver.SkyPoint(120.0, 50.0), 1.0, 1, "ok")
        }
        val control = PolarAlignController(OnStepClient(), solver, this, { state.value = it }, {})
        control.manual = true
        control.manualSite = true
        control.uvcGuide = true
        control.exposureMs = 300
        control.prepareGuideCamera = { appliedExposure = it }
        val input = FrameHub.UvcInput(Executor { it.run() })
        val pixels = ByteArray(80 * 60) { 16 }
        FrameHub.resetGateStateForTest()
        val stream = launch {
            while (true) {
                input.push(pixels, 80, 60) { true }
                delay(33)
            }
        }
        try {
            val start = System.currentTimeMillis()
            control.start(120.0, 50.0)
            withTimeout(10_000) { state.first { it.action == PolarAlignController.Action.NEXT_POINT } }
            val solved = checkNotNull(control.previewFrame)
            assertTrue(solved.uvcSamples > 0)
            assertTrue(solved.timestampMs >= start + 300)
            assertEquals(solved.timestampMs, control.sampleSession.samples.value.first().capturedAt)
            assertNull(appliedExposure)
        } finally {
            stream.cancel()
            control.stop()
            input.detach()
            FrameHub.resetGateStateForTest()
        }
    }
}
