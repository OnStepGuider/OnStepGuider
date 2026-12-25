package com.beichen.guider.camera

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executor

class UvcInputTest {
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
