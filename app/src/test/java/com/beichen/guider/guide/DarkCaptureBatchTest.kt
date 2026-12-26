package com.beichen.guider.guide

import com.beichen.guider.camera.FrameGate
import com.beichen.guider.camera.FrameHub
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DarkCaptureBatchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val original = DarkFrameManager.Key(4, 3, 1500, 20, 1, 12, "cam-a", "kit")
    private val changes = mutableListOf<Int>()
    private val saved = mutableListOf<DarkFrameManager.MasterDark>()
    private var seq = 100L
    private var ready = true
    private var restored = true
    private fun frame(ms: Int) = FrameHub.Frame(ByteArray(12), 4, 3, 0L, ++seq,
        wide = ShortArray(12) { (ms shl 4).toShort() }, wideBits = 12, darkSource = "cam-a")

    private suspend fun runPlan(next: suspend (Int) -> FrameHub.Frame = { frame(it) },
                                reject: Int? = null, save: (DarkFrameManager.MasterDark) -> Boolean = { saved.add(it) }) {
        captureDarkBatch(tmp.root, original, listOf(500, 1000, 2000), 3,
            active = { ready }, change = { changes.add(it); it != reject }, latestSeq = { seq },
            nextFrame = { _, ms, _ -> next(ms) }, store = save, restoreFailed = { restored = false })
    }

    @Test fun eachSettingHasAnIndependentFullPrecisionStackAndRestoresTheOriginal() = runBlocking {
        runPlan()
        assertEquals(listOf(500, 1000, 2000, 1500), changes)
        assertEquals(changes.dropLast(1), saved.map { it.exposureMs })
        saved.forEach {
            assertEquals(3, it.frameCount)
            assertEquals(original.copy(exposureMs = it.exposureMs), it.key)
            assertEquals(it.exposureMs shl 4, ((it.data[1].toInt() and 255) shl 8) or (it.data[0].toInt() and 255))
        }
        assertTrue(tmp.root.list().isNullOrEmpty())
    }

    @Test fun cancellationKeepsOnlyFinishedSlotsAndDeletesScratch() = runBlocking {
        val capture = launch(start = CoroutineStart.UNDISPATCHED) {
            runPlan(next = { if (it == 1000) awaitCancellation() else frame(it) })
        }
        capture.cancelAndJoin()
        assertEquals(listOf(500, 1000, 1500), changes)
        assertEquals(listOf(500), saved.map { it.exposureMs })
        assertTrue(tmp.root.list().isNullOrEmpty())
    }

    @Test fun failureToSetExposureOrSaveStopsAtThatSlot() = runBlocking {
        assertTrue(runCatching { runPlan(reject = 1000) }.isFailure)
        assertEquals(listOf(500, 1000, 1500), changes)
        assertEquals(listOf(500), saved.map { it.exposureMs })
        changes.clear()
        assertTrue(runCatching { runPlan(save = { false }) }.isFailure)
        assertEquals(listOf(500, 1500), changes)
    }

    @Test fun restoreFailureIsReportedAndNoMixedOrDuplicateFrameIsWritten() = runBlocking {
        val stale = frame(500)
        assertTrue(runCatching { runPlan(next = { stale }, reject = 1500) }.isFailure)
        assertFalse(restored)
        assertTrue(runCatching { runPlan(next = { frame(it).copy(darkSource = "cam-b") }) }.isFailure)
        assertTrue(runCatching { runPlan(next = { ready = false; frame(it) }) }.isFailure)
        assertTrue(saved.isEmpty())
    }

    @Test fun oldSdkFrameIsNotPublishedWithTheNextExposure() {
        FrameHub.resetGateStateForTest()
        val gate = object : FrameGate {
            override val label = "test"
            override fun stopCapture() = true
            override fun startCapture() = true
        }
        val previous = FrameHub.framePreprocess
        try {
            FrameHub.setFrameGate(gate)
            FrameHub.push(ByteArray(12), 4, 3)
            assertNotNull(FrameHub.latest)
            FrameHub.exposureChanged(gate, 10, oldMs = 5000)
            FrameHub.framePreprocess = { error("旧帧不应参与新档暗场处理") }
            assertNull(FrameHub.latest)
            assertTrue(FrameHub.frameWaitMs(50) > 5000)
            repeat(2) {
                FrameHub.resetPushThrottleForTest()
                FrameHub.push(ByteArray(12), 4, 3)
                Thread.sleep(15)
            }
            assertNull(FrameHub.latest)
        } finally {
            FrameHub.framePreprocess = previous
            FrameHub.resetGateStateForTest()
        }
    }
}
