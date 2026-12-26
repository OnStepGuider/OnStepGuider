package com.beichen.guider.guide

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GuideSettlingTest {
    private var ns = 0L
    private val events = mutableListOf<SettleEvent>()
    private val monitor = GuideSettling { ns }.apply { listener = { events.add(it) } }
    private val rules = SettleRequest(1.5, 2.0, 8.0)

    @Test fun duplicateOrOlderSamplesCannotCompleteSettling() {
        monitor.request(rules, 4)
        monitor.measure(8, 0.8)
        ns += 2_000_000_000L
        monitor.measure(8, 0.8)
        monitor.measure(7, 0.3)
        assertTrue(monitor.active)
        monitor.measure(9, 0.7)
        assertEquals(SettleEvent.Done(2, 0, null), events.last())
    }

    @Test fun invalidDistancesBreakTheStableIntervalAndCountAsDropped() {
        monitor.request(rules, 1)
        monitor.measure(2, 0.3)
        ns += 2_000_000_000L
        monitor.measure(3, Double.NaN)
        monitor.measure(4, Double.POSITIVE_INFINITY)
        monitor.measure(5, -0.2)
        assertTrue(monitor.active)
        assertNull((events.last() as SettleEvent.Progress).distance)
        monitor.measure(6, 0.2)
        assertTrue(monitor.active)
        ns += 2_000_000_000L
        monitor.measure(7, 0.2)
        assertEquals(SettleEvent.Done(6, 3, null), events.last())
    }

    @Test fun calibrationAndPreRequestFramesDoNotStartTheSettleTimer() {
        monitor.request(rules, 9L, waitForGuide = true)
        ns = 100_000_000_000L
        assertFalse(monitor.expire())
        monitor.begin()
        monitor.measure(9L, 0.1)
        assertEquals(listOf(SettleEvent.Begin), events)
        monitor.measure(10L, 1.0)
        ns += 1_900_000_000L
        monitor.measure(11L, null)
        ns += 200_000_000L
        monitor.measure(12L, 1.0)
        ns += 1_000_000_000L
        monitor.measure(13L, 2.0)
        ns += 1_000_000_000L
        monitor.measure(14L, 1.0)
        assertTrue(monitor.active)
        ns += 2_000_000_000L
        monitor.measure(15L, 0.2)
        assertEquals(SettleEvent.Done(6, 1, null), events.last())
        monitor.finish("Stopped")
        assertEquals(1, events.count { it is SettleEvent.Done })
    }

    @Test fun timeoutAndCancelCannotMoveALateFrameOrReportSuccess() {
        monitor.request(rules, 5, DitherMove(3.0, 4.0))
        assertThrows(IllegalStateException::class.java) { monitor.request(rules, 5) }
        ns += 8_000_000_000L
        assertTrue(monitor.expire())
        assertFalse(monitor.applyMove(6) { error("expired") })
        assertNotNull((events.last() as SettleEvent.Done).error)
        monitor.request(rules, 7, DitherMove(2.0, -1.0))
        monitor.finish("Stopped")
        assertFalse(monitor.applyMove(8) { error("cancelled") })
        assertEquals(2, events.count { it is SettleEvent.Done })
        assertThrows(IllegalArgumentException::class.java) { SettleRequest(0.0, 2.0, 4.0) }
        assertThrows(IllegalArgumentException::class.java) { SettleRequest(1.0, 5.0, 4.0) }
    }

    @Test fun gapWithoutImagesDoesNotCountAsStableTracking() {
        monitor.request(rules, 10)
        monitor.measure(11, 0.5)
        ns += 3_000_000_000L
        monitor.frameGap()
        monitor.measure(12, 0.5)
        assertTrue(monitor.active)
        assertEquals(0.0, (events.last() as SettleEvent.Progress).time, 0.0)
    }

    @Test fun ditherMovesAllReferencePointsOnlyOnceAndKeepsCentroids() {
        val tracker = MultiStarTracker()
        val stars = listOf(Star(80.0, 70.0, 50.0, 0, 3.0, 800.0), Star(110.0, 80.0, 30.0, 0, 3.0, 600.0))
        tracker.register(stars, 80.0, 70.0, 200, 200)
        val shift = DitherMove(3.0, -2.0)
        monitor.request(rules, 1, shift)
        assertFalse(monitor.applyMove(1, tracker::shiftReferences))
        assertTrue(monitor.applyMove(2, tracker::shiftReferences))
        assertFalse(monitor.applyMove(3, tracker::shiftReferences))
        assertEquals(SettleEvent.Moved(shift, 83.0, 68.0), events.last())
        assertEquals(2, tracker.stars.size)
        tracker.stars.forEach {
            assertEquals(3.0, it.refX - it.x, 1e-6)
            assertEquals(-2.0, it.refY - it.y, 1e-6)
        }
        val result = tracker.track(stars)
        assertEquals(-3.0, result.offsetX, 1e-6)
        assertEquals(2.0, result.offsetY, 1e-6)
    }

    @Test fun calibratedDirectionsControlDitherAndDisplayedErrors() {
        val rng = Random(171)
        val lock = doubleArrayOf(70.0, 80.0)
        val w = doubleArrayOf(0.0, 0.02)
        val n = doubleArrayOf(-0.04, 0.0)
        repeat(20) {
            val shift = DitherMove.choose(8.0, true, w, n, lock, 160, 160, rng)!!
            assertEquals(0.0, shift.dx, 1e-10)
            assertTrue(kotlin.math.abs(shift.dy) in 0.1..8.0)
        }
        assertNull(DitherMove.choose(8.0, true, w, w, lock, 160, 160, rng))
        fun checkAxes(west: DoubleArray, north: DoubleArray, x: Double, y: Double) {
            val c = projectErrorToAxes(west, north, x, y)
            val sample = GuideSample(1, x, y, 0, 0, 50.0, raCorrPx = c[0], decCorrPx = c[1])
            assertEquals(3.0, sample.raErrorPx, 1e-6)
            assertEquals(-2.0, sample.decErrorPx, 1e-6)
        }
        checkAxes(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0), 3.0, -2.0)
        checkAxes(w, n, 2.0, 3.0)
        checkAxes(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.6, 0.8), 1.8, -1.6)
    }
}
