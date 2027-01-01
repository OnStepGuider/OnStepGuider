package com.beichen.guider.camera.astro

import com.beichen.guider.guide.CaptureDither
import com.beichen.guider.guide.DitherOptions
import com.beichen.guider.observing.CaptureRun
import com.beichen.guider.observing.CapturePause
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MainAstroSequenceTest {
    private val caps = AstroCameraCapabilities(AstroVendor.ZWO, "test", 1, 1, 3.75, false,
        5_000, 30_000_000, 5, 300)
    private val opened = mutableListOf<Int>()
    private val startedAt = mutableListOf<Int>()
    private val closedAt = mutableListOf<Int>()
    private val stops = mutableListOf<Int>()
    private val saved = mutableListOf<Int>()
    private var previous: AstroPhotoInbox? = null
    private var connected = true
    private var inStream = false

    private suspend fun shoot(
        total: Int = 5, every: Int = 2, preview: Boolean = false,
        wait: suspend (Int) -> Unit = {}, save: (Int) -> Unit = {},
        truncate: Boolean = false, run: CaptureRun? = null,
    ) {
        val settings = MainExposure(1_000, 1, total)
        val plan = CaptureDither(DitherOptions(enabled = every > 0, every = every.coerceAtLeast(1)), total,
            ready = { check(connected) { "guide lost" } },
            move = {
                assertFalse("must close the sensor stream before moving", inStream)
                stops += saved.size
                wait(saved.size)
            })
        captureMainSequence(settings, preview, plan, run,
            stream = { segment, start, receive ->
                val inbox = AstroPhotoInbox()
                val actual = segment.forCamera(caps)
                try {
                    inStream = true
                    opened += segment.frames
                    start(caps, actual)
                    val count = if (preview) 3 else if (truncate) segment.frames - 1 else segment.frames
                    repeat(count) { i ->
                        if (i > 0) inbox.requestNext()
                        // 模拟上个驱动在重开之后才返回积压帧，旧收件箱不能污染新段。
                        previous?.frame(byteArrayOf(99), 1, 1, false, null)
                        inbox.frame(byteArrayOf((saved.size + 1).toByte()), 1, 1, false, null)
                        receive(i + 1, inbox.next(500), caps, actual)
                    }
                } finally {
                    inbox.close()
                    inStream = false
                    previous = inbox
                    closedAt += saved.size
                }
            },
            started = { next, _, all ->
                assertEquals(settings.forCamera(caps), all)
                startedAt += next
            },
            received = { index, photo, _, all ->
                assertEquals(total, all.frames)
                assertEquals(saved.size + 1, index)
                assertEquals(index, photo.sample(0))
                save(index)
                saved += index
            })
    }

    @Test fun closesBeforeTheMoveAndResumesInANewStreamWithGlobalNumbering() = runBlocking {
        shoot()
        assertEquals(listOf(2, 2, 1), opened)
        assertEquals(listOf(1, 3, 5), startedAt)
        assertEquals(listOf(2, 4), stops)
        assertEquals(listOf(2, 4, 5), closedAt)
        assertEquals((1..5).toList(), saved)
    }

    @Test fun pauseDuringWriteReleasesInboxAndResumesWithoutExtraDither() = runBlocking {
        val run = CaptureRun(5, 1)
        val task = launch {
            shoot(run = run, save = { index ->
                if (index == 1) {
                    assertTrue(run.toggle(run.current.id, run.current.revision))
                    assertEquals(0, run.current.completed)
                    assertEquals(CapturePause.REQUESTED, run.current.pause)
                }
            })
        }
        withTimeout(2000) { run.state.first { it.pause == CapturePause.PAUSED } }
        assertFalse(inStream)
        assertEquals(1, run.current.completed)
        assertEquals(5L, run.current.exposureMs)
        assertEquals(listOf(1), saved)
        assertEquals(listOf(1), closedAt)
        assertTrue(stops.isEmpty())
        assertTrue(run.toggle(run.current.id, run.current.revision))
        withTimeout(2000) { task.join() }
        assertEquals(listOf(2, 4), stops)
        assertEquals(listOf(1, 2, 3, 5), startedAt)
        assertEquals((1..5).toList(), saved)
        assertEquals(5, run.current.completed)
    }

    @Test fun lostGuideWhilePausedDoesNotExposeOrMoveOnResume() = runBlocking {
        val run = CaptureRun(5, 1)
        var error: String? = null
        val task = launch {
            error = runCatching {
                shoot(run = run, save = { if (it == 2) run.toggle(run.current.id, run.current.revision) })
            }.exceptionOrNull()?.message
        }
        withTimeout(2000) { run.state.first { it.pause == CapturePause.PAUSED } }
        assertFalse(inStream)
        connected = false
        assertTrue(run.toggle(run.current.id, run.current.revision))
        withTimeout(2000) { task.join() }
        assertEquals("guide lost", error)
        assertEquals(listOf(1, 2), saved)
        assertTrue(stops.isEmpty())
        assertEquals(listOf(2), opened)
    }

    @Test fun noMoveAfterFinalFrameAtAnExactBoundary() = runBlocking {
        shoot(total = 4)
        assertEquals(listOf(2), stops)
        assertEquals(listOf(2, 2), opened)
    }

    @Test fun previewAndSingleFrameRequireNoGuiding() = runBlocking {
        connected = false
        shoot(total = 1, every = 1)
        saved.clear()
        shoot(preview = true)
        assertEquals(listOf(1, 5), opened)
        assertEquals(3, saved.size)
        assertTrue(stops.isEmpty())
    }

    @Test fun noBoundariesPreservesContinuousMode() = runBlocking {
        connected = false
        shoot(every = 0)
        assertEquals(listOf(5), opened)
        assertEquals(5, saved.size)
    }

    @Test fun lostGuideDuringSettlePreventsTheNextOpen() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { shoot(wait = { if (it == 2) connected = false }) }
        }
        assertEquals(listOf(2), opened)
        assertEquals(listOf(1, 2), saved)
    }

    @Test fun cancellationDuringSettleDoesNotStartAnotherExposure() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val job = launch {
            shoot(wait = { if (it == 2) { waiting.complete(Unit); awaitCancellation() } })
        }
        withTimeout(2_000) { waiting.await() }
        job.cancelAndJoin()
        assertEquals(listOf(2), opened)
        assertEquals(listOf(2), closedAt)
    }

    @Test fun writeFailureDoesNotCountOrDither() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { shoot(save = { if (it == 2) error("disk full") }) }
        }
        assertEquals(listOf(1), saved)
        assertTrue(stops.isEmpty())
        assertEquals(listOf(1), closedAt)
    }

    @Test fun canceledSaveDoesNotDitherOrOpenAnotherStream() {
        assertThrows(CancellationException::class.java) {
            runBlocking { shoot(save = { if (it == 2) throw CancellationException() }) }
        }
        assertTrue(stops.isEmpty())
        assertEquals(listOf(1), saved)
    }

    @Test fun truncatedStreamMustNotAdvanceThePlan() {
        assertThrows(IllegalStateException::class.java) { runBlocking { shoot(truncate = true) } }
        assertEquals(listOf(1), saved)
        assertTrue(stops.isEmpty())
    }

    @Test fun missingGuideWithDitheringEnabledPreventsOpeningTheFirstStream() {
        connected = false
        assertThrows(IllegalStateException::class.java) { runBlocking { shoot() } }
        assertTrue(opened.isEmpty())
    }

    @Test fun losingGuideWithinASegmentRejectsTheNextFrame() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { shoot(save = { if (it == 1) connected = false }) }
        }
        assertEquals(listOf(1), saved)
        assertEquals(listOf(1), closedAt)
        assertTrue(stops.isEmpty())
    }
}
