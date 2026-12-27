package com.beichen.guider.camera

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executor

class UvcInputTest {
    private fun input() = FrameHub.UvcInput(Executor { it.run() }, darkSource = "usb-A_1")

    @Before @After fun reset() {
        FrameHub.resetGateStateForTest()
        FrameHub.framePreprocess = null
        FrameHub.onNewFrame = null
        FrameHub.configureUvc(UvcDenoise())
    }

    @Test fun workerDropsInFlightResultsAcrossPulseReconfigurationAndDisconnect() {
        val tasks = mutableListOf<Runnable>()
        val input = FrameHub.UvcInput(Executor { tasks.add(it) })
        var active = true
        fun push() = input.push(ByteArray(9), 3, 3) { active }
        fun finish() = tasks.removeAt(0).run()
        FrameHub.configureUvc(UvcDenoise(frames = 1))
        push()
        FrameHub.stopCaptureForPulse()
        push()
        FrameHub.restartCaptureAfterPulse()
        finish()
        assertTrue(tasks.isEmpty())
        assertNull(FrameHub.latest)
        push()
        FrameHub.configureUvc(UvcDenoise(frames = 1, hotPixels = false))
        finish()
        assertNull(FrameHub.latest)
        push()
        active = false
        finish()
        assertNull(FrameHub.latest)
        active = true
        FrameHub.reset()
        push()
        finish()
        assertEquals(1, FrameHub.latest!!.uvcSamples)
    }

    @Test fun snapshotSurvivesBufferReuseButNeverBelongsToAnotherTrialEvenAfterFallback() {
        val first = input()
        val pixels = ByteArray(128) { 17 }
        first.push(pixels, 16, 8) { true }
        val old = requireNotNull(first.snapshotForModeChange(16, 8))
        pixels.fill(63)
        first.detach()
        assertNull(FrameHub.latestUvcForSampling())
        assertNull(first.snapshotForModeChange(16, 8))
        FrameHub.reset()
        val failed = input()
        val restored = input()
        assertNull(failed.snapshotForModeChange(16, 8))
        restored.push(pixels, 16, 8) { true }
        failed.detach()
        assertNull(first.snapshotForModeChange(16, 8))
        assertNull(failed.snapshotForModeChange(16, 8))
        val fresh = requireNotNull(restored.snapshotForModeChange(16, 8))
        assertSame(fresh, FrameHub.latestUvcForSampling())
        assertTrue(fresh.seq > old.seq)
        assertEquals(old.darkSource, fresh.darkSource)
        assertArrayEquals(ByteArray(128) { 17 }, old.data)
        assertArrayEquals(pixels, fresh.data)
    }

    @Test fun snapshotRejectsWrongGeometryStaleFramesAndClockRewindsEvenWithLongGuideInterval() {
        val input = input()
        FrameHub.expectedFrameGapMs = 30_000
        input.push(ByteArray(128), 16, 8) { true }
        val timestamp = requireNotNull(FrameHub.latest).timestampMs
        assertNotNull(input.snapshotForModeChange(16, 8, timestamp))
        assertNull(input.snapshotForModeChange(8, 16, timestamp))
        assertNull(input.snapshotForModeChange(16, 8, timestamp + 2_001))
        assertNull(input.snapshotForModeChange(16, 8, timestamp - 1))
    }

    @Test fun samplingExcludesPausedDarkAndNonUvcFrames() {
        val input = input()
        val pixels = ByteArray(128) { 35 }
        input.push(pixels, 16, 8) { true }
        FrameHub.pausePublishing()
        assertNull(input.snapshotForModeChange(16, 8))
        assertNull(FrameHub.latestUvcForSampling())
        FrameHub.resumePublishing()
        FrameHub.configureUvc(UvcDenoise(frames = 1), rawDark = true)
        input.push(pixels, 16, 8) { true }
        assertNotNull(FrameHub.latest)
        assertNull(FrameHub.latestUvcForSampling())
        assertNull(input.snapshotForModeChange(16, 8))
        FrameHub.configureUvc(UvcDenoise())
        assertNull(FrameHub.latestUvcForSampling())
        FrameHub.push(pixels, 16, 8)
        assertEquals(0, FrameHub.latest!!.uvcSamples)
        assertNull(input.snapshotForModeChange(16, 8))
        assertNull(FrameHub.latestUvcForSampling())
    }

    @Test fun darkCaptureIsRawAndGuideReceivesSameFilteredFrameAsPreview() {
        val input = FrameHub.UvcInput(Executor { it.run() }, darkSource = "camera-A")
        val data = ByteArray(9) { 20 }.also { it[4] = 250.toByte() }
        var calls = 0
        var shown: FrameHub.Frame? = null
        FrameHub.onNewFrame = { shown = it }
        FrameHub.framePreprocess = { frame ->
            val pixels = frame.data
            calls++
            assertEquals(250, pixels[4].toInt() and 255)
            frame.copy(data = ByteArray(pixels.size) { (pixels[it] - 15).toByte() })
        }
        FrameHub.configureUvc(UvcDenoise(median = true), rawDark = true)
        input.push(data, 3, 3) { true }
        assertArrayEquals(data, shown!!.data)
        assertEquals("camera-A", shown!!.darkSource)
        assertEquals(0, calls)
        FrameHub.configureUvc(UvcDenoise(frames = 1))
        input.push(data, 3, 3) { true }
        assertEquals(1, calls)
        assertSame(FrameHub.latest, shown)
        assertArrayEquals(ByteArray(9) { 5 }, shown!!.data)
        FrameHub.push(data, 3, 3)
        assertEquals(0, shown!!.uvcSamples)
        assertEquals(235, shown!!.data[4].toInt() and 255)
    }
}
