package com.beichen.guider.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** FrameHub 硬停采/重启状态机单测：不依赖相机硬件与 Android 环境 */
class FrameHubGateTest {

    private class FakeGate(
        override val label: String = "测试相机",
        var stopResult: Boolean = true,
        var startResult: Boolean = true,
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
    fun setUp() {
        FrameHub.resetGateStateForTest()
    }

    private fun pushFrame() {
        FrameHub.resetPushThrottleForTest()
        FrameHub.push(ByteArray(4), 2, 2)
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
