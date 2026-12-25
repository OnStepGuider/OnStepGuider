package com.beichen.guider.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Test

/** FrameHub 硬停采/重启状态机单测：不依赖相机硬件与 Android 环境 */
class FrameHubGateTest {

    private class FakeGate(
        override val label: String = "测试相机",
        var stopResult: Boolean = true,
        var startResult: Boolean = true,
        override val continuousExposureMs: Long = 0,
    ) : FrameGate {
        var stops = 0
        var starts = 0
        override fun stopCapture(): Boolean {
            stops++
            return stopResult
        }

        override fun startCapture(): Boolean {
            starts++
            return startResult
        }
    }

    @Before
    @After
    fun setUp() {
        FrameHub.resetGateStateForTest()
        FrameHub.onNewFrame = null
        FrameHub.onPreviewOnly = null
        FrameHub.resetStats()
    }

    private fun pushFrame() {
        FrameHub.resetPushThrottleForTest()
        FrameHub.push(ByteArray(4), 2, 2)
    }

    @Test fun stopCaptureSurvivesPulseCleanupAndRestartsOnlyTheSameDevice() {
        val gate = FakeGate()
        FrameHub.setFrameGate(gate)
        pushFrame()
        assertTrue(FrameHub.isCameraFresh())
        FrameHub.stopRemoteCapture()
        FrameHub.stopRemoteCapture()
        FrameHub.forceResume()
        pushFrame()
        assertNull(FrameHub.latest)
        assertFalse(FrameHub.isCameraFresh())
        assertEquals(1, gate.stops)
        assertEquals(0, gate.starts)
        gate.startResult = false
        assertFalse(FrameHub.resumeRemoteCapture())
        assertTrue(FrameHub.remoteStopped)
        gate.startResult = true
        assertTrue(FrameHub.resumeRemoteCapture())
        pushFrame()
        assertTrue(FrameHub.isCameraFresh())
        FrameHub.stopRemoteCapture()
        val replacement = FakeGate()
        FrameHub.clearFrameGate(gate)
        FrameHub.setFrameGate(replacement)
        assertTrue(FrameHub.resumeRemoteCapture())
        assertEquals(2, gate.starts)
        assertEquals(0, replacement.starts)
    }

    @Test fun stopCaptureBlocksContinuousFramesWithoutInterruptingUsb() {
        val gate = FakeGate(continuousExposureMs = 200)
        FrameHub.setFrameGate(gate)
        FrameHub.stopRemoteCapture()
        pushFrame()
        assertNull(FrameHub.latest)
        assertEquals(0, gate.stops)
        assertTrue(FrameHub.resumeRemoteCapture())
        pushFrame()
        assertTrue(FrameHub.isCameraFresh())
        assertEquals(0, gate.starts)
    }

    @Test
    fun continuousStreamKeepsPreviewAndDoesNotPublishGuideSamplesAcrossPulse() {
        val gate = FakeGate("ToupTek", continuousExposureMs = 1)
        FrameHub.setFrameGate(gate)
        var previews = 0
        var samples = 0
        FrameHub.onPreviewOnly = { previews++ }
        FrameHub.onNewFrame = { samples++ }
        repeat(3) {
            assertFalse(FrameHub.stopCaptureForPulse())
            pushFrame()
            assertTrue(FrameHub.isStreamFresh())
            if (it == 0) assertFalse(FrameHub.isCameraFresh())
            val previous = FrameHub.latest
            if (it == 1) FrameHub.forceResume() else assertTrue(FrameHub.restartCaptureAfterPulse())
            pushFrame()
            assertTrue(previous === FrameHub.latest)
            assertEquals(it, samples)
            Thread.sleep(5)
            pushFrame()
            assertEquals(it + 1, samples)
        }
        assertEquals(6, previews)
        assertEquals(9L, FrameHub.stats().frames)
        assertEquals(0, gate.stops)
        assertEquals(0, gate.starts)
        assertTrue(FrameHub.lastGateNote.contains("连续采集"))
    }

    @Test
    fun rejectInFlightAndShortOrBufferedExposuresAfterSettling() {
        val start = 5_000_000L
        val window = PostPulseExposure(start, 800)
        assertFalse(window.ready(start + 30_000_000, 800))
        assertFalse(window.ready(start + 799_999_999, 800))
        assertFalse(window.ready(start + 800_000_000, 1000))
        assertTrue(window.ready(start + 1_000_000_000, 1000))
        val late = PostPulseExposure(start, 800)
        assertFalse(late.ready(start + 950_000_000, 800))
        assertTrue(late.ready(start + 1_750_000_000, 800))
    }

    @Test
    fun changingCameraClearsPendingExposureAndDefaultTimeoutIsRestored() {
        val gate = FakeGate("ToupTek", continuousExposureMs = 5000)
        FrameHub.setFrameGate(gate)
        assertTrue(FrameHub.frameWaitMs(3000) >= 10_000L)
        FrameHub.stopCaptureForPulse()
        FrameHub.restartCaptureAfterPulse()
        FrameHub.clearFrameGate(gate)
        assertEquals(3000L, FrameHub.frameWaitMs(3000))
        pushFrame()
        assertTrue(FrameHub.isCameraFresh())
    }

    @Test
    fun hardStopPausesPublishingAndRestartResumes() {
        pushFrame()
        val seq0 = FrameHub.latest!!.seq
        val gate = FakeGate(label = "ZWO")
        FrameHub.setFrameGate(gate)

        assertTrue(FrameHub.stopCaptureForPulse())
        assertEquals(1, gate.stops)
        assertTrue(FrameHub.publishPaused)
        assertTrue(FrameHub.lastGateNote.contains("硬停采"))
        assertTrue(FrameHub.lastGateNote.contains("ZWO"))

        // 停采窗口内的帧不发布
        pushFrame()
        assertEquals(seq0, FrameHub.latest!!.seq)

        assertTrue(FrameHub.restartCaptureAfterPulse())
        assertEquals(1, gate.starts)
        assertFalse(FrameHub.publishPaused)
        assertTrue(FrameHub.lastGateNote.contains("已重启采集"))

        // 重启之后的新帧正常发布
        pushFrame()
        assertEquals(seq0 + 1, FrameHub.latest!!.seq)
    }

    @Test
    fun noGateFallsBackToSoftGateAndNeverCallsStart() {
        val gate = FakeGate()
        // 不注册闸门：走软闸门
        assertFalse(FrameHub.stopCaptureForPulse())
        assertTrue(FrameHub.publishPaused)
        assertTrue(FrameHub.lastGateNote.contains("软闸门"))
        assertTrue(FrameHub.restartCaptureAfterPulse())
        assertEquals(0, gate.starts)
        assertFalse(FrameHub.publishPaused)
    }

    @Test
    fun gateStopFailureKeepsSoftGateAndSkipsRestart() {
        val gate = FakeGate(stopResult = false)
        FrameHub.setFrameGate(gate)

        assertFalse(FrameHub.stopCaptureForPulse())
        assertEquals(1, gate.stops)
        assertTrue(FrameHub.publishPaused)  // 软闸门仍然挡住发布
        assertTrue(FrameHub.lastGateNote.contains("软闸门"))

        assertTrue(FrameHub.restartCaptureAfterPulse())
        assertEquals(0, gate.starts)       // 没停成功就不该重启
        assertFalse(FrameHub.publishPaused)
    }

    @Test
    fun restartFailureReportsErrorButStillResumesPublishing() {
        val gate = FakeGate(startResult = false)
        FrameHub.setFrameGate(gate)

        assertTrue(FrameHub.stopCaptureForPulse())
        assertFalse(FrameHub.restartCaptureAfterPulse())
        assertEquals(1, gate.starts)
        assertFalse(FrameHub.publishPaused)            // 失败也不能把画面冻死
        assertTrue(FrameHub.lastError!!.contains("重启采集失败"))
    }

    @Test
    fun forceResumeRestartsCaptureStoppedForPulse() {
        pushFrame()
        val seq0 = FrameHub.latest!!.seq
        val gate = FakeGate()
        FrameHub.setFrameGate(gate)

        assertTrue(FrameHub.stopCaptureForPulse())
        pushFrame()
        assertEquals(seq0, FrameHub.latest!!.seq)

        FrameHub.forceResume()
        assertEquals(1, gate.starts)
        assertFalse(FrameHub.publishPaused)

        // forceResume 之后再次 forceResume 不应重复重启
        FrameHub.forceResume()
        assertEquals(1, gate.starts)

        pushFrame()
        assertEquals(seq0 + 1, FrameHub.latest!!.seq)
    }

    @Test
    fun gateRegistrationOnlyOwnerCanClear() {
        val a = FakeGate("A")
        val b = FakeGate("B")
        FrameHub.setFrameGate(a)
        FrameHub.clearFrameGate(b)
        assertEquals(a, FrameHub.frameGate)
        FrameHub.clearFrameGate(a)
        assertNull(FrameHub.frameGate)
    }

    @Test
    fun staleWindowAfterRestart() {
        // 20ms 曝光：至少丢 10ms；100ms 曝光：丢 50ms；2s 曝光：封顶 100ms
        assertEquals(10L, PulseCapture.staleWindowMs(20_000L))
        assertEquals(50L, PulseCapture.staleWindowMs(100_000L))
        assertEquals(100L, PulseCapture.staleWindowMs(2_000_000L))
        assertEquals(10L, PulseCapture.staleWindowMs(0L))
    }
}
