package com.beichen.guider.observing

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class CaptureRunTest {
    private fun CaptureRun.request() = current.let { toggle(it.id, it.revision) }

    @Test fun pauseCanOnlyTakeEffectBetweenFrames() = runBlocking {
        val run = CaptureRun(3, 120_000, 2500) { 100L }
        run.beginFrame()
        assertEquals(365_000L, run.current.remainingMs(100))
        assertEquals(305_000L, run.current.remainingMs(60_100))
        assertTrue(run.request())
        assertEquals(CapturePause.REQUESTED, run.current.pause)
        assertEquals("本张完成后暂停", run.current.stageLabel)
        assertNull(run.current.remainingMs(0))
        run.saved(1)
        assertFalse(run.tryExposing())
        val shooter = launch { run.beginFrame() }
        withTimeout(1500) { run.state.first { it.pause == CapturePause.PAUSED } }
        assertTrue(shooter.isActive)
        assertEquals(1, run.current.completed)
        assertNull(run.current.frameStartMs)
        assertTrue(run.request())
        withTimeout(1500) { shooter.join() }
        assertEquals(100L, run.current.frameStartMs)
        run.saved(2)
        run.beginFrame()
        assertFalse(run.request())
        assertFalse(run.current.canPause)
        run.saved(3)
        assertNull(run.current.remainingMs(100))
    }

    @Test fun staleActionsCannotAffectAnotherRunOrRepeat() = runBlocking {
        val first = CaptureRun(0, null)
        val second = CaptureRun(0, null)
        val old = first.current
        assertFalse(second.toggle(old.id, old.revision))
        assertTrue(first.toggle(old.id, old.revision))
        assertFalse(first.toggle(old.id, old.revision))
        assertEquals("取消暂停", first.current.actionLabel)
        assertTrue(first.request())
        first.beginFrame()
        assertTrue(first.current.canPause)
        assertNull(first.current.remainingMs(30_000))
        assertEquals(CapturePause.RUNNING, first.current.pause)
    }

    @Test fun lastFrameSingleAndUnboundedDurationsAreNotMisleading() {
        val single = CaptureRun(1, 2000)
        assertFalse(single.request())
        assertTrue(single.tryExposing())
        assertFalse(single.current.canPause)
        assertNull(CaptureRun(5, null).current.remainingMs(10))
        assertNull(CaptureRun(0, 1000).current.remainingMs(10))
        assertEquals("35 ms", durationMs(35))
        assertEquals("1.5 s", durationMs(1500))
    }

    @Test fun displayedExposurePreservesMillisecondsAtSecondBoundaries() {
        assertEquals("—", durationMs(0))
        assertEquals("0.125 s", durationMs(125))
        assertEquals("0.999 s", durationMs(999))
        assertEquals("1 s", durationMs(1000))
        assertEquals("1.001 s", durationMs(1001))
        assertEquals("1.01 s", durationMs(1010))
    }

    @Test fun disconnectCancelsAHeldShutterInsteadOfStartingOne() = runBlocking {
        val run = CaptureRun(4, 1_000)
        assertTrue(run.request())
        var pressed = false
        val job = launch { run.beginFrame(); pressed = true }
        withTimeout(1500) { run.state.first { it.pause == CapturePause.PAUSED } }
        job.cancelAndJoin()
        assertTrue(run.request())
        yield()
        assertFalse(pressed)
        assertEquals(0, run.current.completed)
    }

    @Test fun longIntervalIsInterruptibleAndPauseCountsTowardIt() = runBlocking {
        var now = 100L
        val run = CaptureRun(5, 1000, gapMs = 120_000) { now }
        run.beginFrame()
        run.saved(1)
        assertEquals(484_000L, run.current.remainingMs(now))
        assertEquals(424_000L, run.current.remainingMs(now + 60_000))
        val interval = launch(start = CoroutineStart.UNDISPATCHED) { run.waitInterval() }
        assertTrue(run.request())
        withTimeout(1500) { run.state.first { it.pause == CapturePause.PAUSED } }
        now += 125_000
        assertTrue(run.request())
        withTimeout(1500) { interval.join() }
        assertEquals(1, run.current.completed)
    }
}
