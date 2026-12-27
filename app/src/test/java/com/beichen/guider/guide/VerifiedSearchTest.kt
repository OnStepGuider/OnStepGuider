package com.beichen.guider.guide

import org.junit.Assert.*
import org.junit.Test

/** 模拟已测得较大采样倍率的 UVC 帧；全场同亮，避免靠峰值排序碰巧选对。 */
class VerifiedSearchTest {
    private val p = Star(600.0, 470.0, 35.0, 185, hfd = 3.0, mass = 4200.0)
    private fun Star.shift(dx: Double, dy: Double) = copy(x = x + dx, y = y + dy)
    private val field = listOf(p, p.shift(96.0, 52.0), p.shift(-18.0, -116.0), p.shift(130.0, -110.0))
    private val moved = field.map { it.shift(30.0, 4.0) }

    private fun tracker(initial: List<Star> = field, radius: Int = 45) = MultiStarTracker().apply {
        verifiedSearchRegion = radius
        register(initial, p.x, p.y, 1280, 960)
    }

    private fun MultiStarTracker.assertReject(frame: List<Star>) {
        val result = track(frame)
        assertFalse(result.primaryFound)
        assertFalse(result.verifiedSearch)
        assertNull(primaryMeasurement)
        assertEquals(p.x, primary!!.refX, 0.0)
        assertEquals(p.x, primary!!.x, 0.0)
        assertEquals(0, result.starsUsed)
    }

    @Test fun coherentTranslationPreservesTheLockAndTracksTheNextFrameNormally() {
        val tracker = tracker()
        val result = tracker.track(moved.reversed())
        assertTrue(result.verifiedSearch)
        assertSame(moved[0], tracker.primaryMeasurement)
        assertEquals(30.0, result.offsetX, 1e-8)
        assertEquals(4.0, result.offsetY, 1e-8)
        assertEquals(field.size, result.starsUsed)
        assertEquals(field.map { it.x }, tracker.stars.map { it.refX })
        val next = tracker.track(moved.map { it.shift(0.5, 0.3) })
        assertFalse(next.verifiedSearch)
        assertEquals(30.5, next.offsetX, 1e-8)
        assertEquals(4.3, next.offsetY, 1e-8)
    }

    @Test fun secondaryOccupyingOldPrimaryCannotStealTheLock() {
        val extra = p.shift(-28.0, -4.0)
        val original = field + extra
        val shifted = moved + extra.shift(30.0, 4.0)
        val lost = tracker(original)
        lost.assertReject(shifted.drop(1))
        for (t in listOf(lost, tracker(original))) {
            val result = t.track(shifted)
            assertTrue(result.verifiedSearch)
            assertSame(moved[0], t.primaryMeasurement)
            assertEquals(30.0, result.offsetX, 1e-8)
            assertEquals(4.0, result.offsetY, 1e-8)
        }
        // 位移超出上限时不能回捕，更不能追错刚好落入小窗的副星。
        val farther = field + p.shift(-55.0, -4.0)
        tracker(farther).assertReject(farther.map { it.shift(57.0, 4.0) })
    }

    @Test fun lookalikeInNarrowWindowMustNotHideTheOriginalOrBreakATie() {
        val near = p.shift(1.0, 2.0)
        val shifted = tracker()
        assertTrue(shifted.track(moved + near).verifiedSearch)
        assertSame(moved[0], shifted.primaryMeasurement)
        val competing = moved + field.map { it.shift(1.0, 2.0) }
        tracker().assertReject(competing)
        tracker().assertReject(competing.reversed())
    }

    @Test fun expansionRequiresAtLeastTwoDistinctVotesAndStrictMajority() {
        val pair = listOf(p, field[1], field[1].shift(4.0, 0.0))
        tracker(pair).assertReject(listOf(moved[0], moved[1].shift(2.0, 0.0)))
        tracker().assertReject(moved.take(2))
        tracker(field + p.shift(180.0, 50.0)).assertReject(moved.take(3))
        assertTrue(tracker().track(moved.take(3)).verifiedSearch)
        tracker().assertReject(moved.take(2) + moved[2].shift(3.1, 0.0))
        tracker().assertReject(moved.take(2) + moved[2].copy(saturated = true))
        tracker().assertReject(moved.take(2) + moved[2].copy(clippedCore = true))
    }

    @Test fun saturatedOrUnmeasurableOrInconsistentPrimaryNeverQualifies() {
        val target = moved[0]
        for (bad in listOf(target.copy(saturated = true), target.copy(clippedCore = true),
            target.copy(hfd = 0.0), target.copy(mass = 0.0), target.copy(mass = 600.0), target.copy(hfd = 9.0))) {
            tracker().assertReject(moved.drop(1) + bad)
        }
    }

    @Test fun disabledSparseAndOutOfRangeNeverExpand() {
        for (radius in listOf(-10, 0, 13, 15, 30)) tracker(radius = radius).assertReject(moved)
        for (count in 1..2) tracker(field.take(count)).assertReject(moved)
        tracker().apply { multiStar = false }.assertReject(moved)
        tracker().apply { maxStars = 2 }.assertReject(moved)
        val capped = tracker(radius = 1000)
        assertEquals(50, capped.verifiedSearchRegion)
        assertEquals(15, capped.searchRegion)
        capped.assertReject(field.map { it.shift(50.0, 0.0) })
    }

    @Test fun narrowTrackingStillWorksUnderCloudAndProtectsAgainstClipping() {
        val tracker = tracker()
        val single = p.shift(1.0, 0.5)
        val cloud = tracker.track(listOf(single))
        assertTrue(cloud.primaryFound)
        assertFalse(cloud.verifiedSearch)
        assertSame(single, tracker.primaryMeasurement)
        val clipped = tracker.track(listOf(single.copy(clippedCore = true)))
        assertTrue(clipped.clippingRejected)
        assertFalse(clipped.verifiedSearch)
    }

    @Test fun verifiedCandidateMustStillPassTheRunningMassCheck() {
        val tracker = tracker()
        repeat(6) { assertTrue(tracker.track(field).primaryFound) }
        val result = tracker.track(moved.drop(1) + moved.first().copy(mass = 2.2 * p.mass))
        assertTrue(result.massRejected)
        assertFalse(result.verifiedSearch)
        assertEquals(p.x, tracker.primary!!.x, 0.0)
        assertTrue(tracker.track(moved).verifiedSearch)
    }

    @Test fun interruptionAndWideRecoveryStillRebaseIndependently() {
        val interrupted = tracker()
        assertFalse(interrupted.recoverAfterInterruption(moved, wide = false).primaryFound)
        assertTrue(interrupted.recoverAfterInterruption(moved, wide = true).primaryFound)
        assertEquals(moved[0].x, interrupted.primary!!.refX, 0.0)
        val ordinary = tracker(radius = 0)
        ordinary.assertReject(moved)
        assertSame(moved[0], ordinary.reacquire(moved, 120.0))
        assertEquals(moved[0].x, ordinary.primary!!.refX, 0.0)
    }
}
