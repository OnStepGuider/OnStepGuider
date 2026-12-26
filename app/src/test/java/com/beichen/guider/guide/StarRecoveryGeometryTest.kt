package com.beichen.guider.guide

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 合成检测结果都具有相同的亮度和 HFD，检验位置关系能否区分主星与邻星。 */
class StarRecoveryGeometryTest {
    private val primary = Star(250.0, 200.0, 35.0, 185, hfd = 3.0, mass = 4200.0)
    private fun Star.shift(dx: Double, dy: Double) = copy(x = x + dx, y = y + dy)
    private val field = listOf(primary, primary.shift(-40.0, 65.0),
        primary.shift(40.0, -90.0), primary.shift(112.0, 77.0))
    private val moved = field.map { it.shift(72.0, 5.0) }
    private val interloper = primary.shift(27.0, 0.0)

    private fun lost(initial: List<Star> = field, w: Int = 500, h: Int = 400) = MultiStarTracker().apply {
        register(initial, initial.first().x, initial.first().y, w, h)
        assertFalse(track(emptyList()).primaryFound)
    }

    @Test fun coherentShiftBeatsCloserLookalikeDespiteJitterAndOneMissingStar() {
        val frame = listOf(interloper, moved[1].shift(1.3, -0.6), moved[0], moved[2].shift(-0.6, 0.8))
        for (stars in listOf(frame, frame.reversed())) {
            val tracker = lost()
            assertSame(moved[0], tracker.reacquire(stars, 120.0))
            assertEquals(0.0, tracker.track(stars).offsetX, 1e-9)
        }
    }

    @Test fun missingPrimaryDoesNotRebaseOntoLookalikeOrSecondary() {
        val tracker = lost()
        assertNull(tracker.reacquire(moved.drop(1) + interloper, 120.0))
        assertTrue(tracker.primary!!.wasLost)
        assertNull(tracker.primaryMeasurement)
        assertSame(moved[0], tracker.reacquire(moved, 120.0))
    }

    @Test fun displacedSecondaryInsideNarrowWindowCannotDriveMountAfterLoss() {
        val initial = field + primary.shift(-70.0, -5.0)
        val shifted = initial.map { it.shift(72.0, 5.0) }
        val tracker = lost(initial)
        // 旧主星附近恰有一颗等亮副星，若按距离直接锁定会虚构 +2 px 的偏移。
        repeat(3) {
            val result = tracker.track(shifted)
            assertFalse("secondary mistaken for primary at dx=${result.offsetX}", result.primaryFound)
            assertSame(shifted.last(), result.rejectedStar)
            assertNull(tracker.primaryMeasurement)
            assertEquals(0.0, result.offsetX, 0.0)
            assertEquals(primary.x, tracker.primary!!.refX, 0.0)
        }
        assertSame(shifted.first(), tracker.reacquire(shifted, 120.0))
        assertEquals(0.0, tracker.track(shifted).offsetX, 1e-9)
    }

    @Test fun temporaryCloudCanRecoverNearTheLockWithoutRebasing() {
        // 稀疏星场保持窄窗恢复。星群允许一颗副星暂未恢复，保留原始参考点。
        for (count in listOf(1, 2, 4)) {
            val initial = field.take(count)
            val tracker = lost(initial)
            val visible = initial.take(3).map { it.shift(1.5, 0.25) }
            val result = tracker.track(visible)
            assertTrue("failed near recovery with $count registered stars", result.primaryFound)
            assertSame(visible.first(), tracker.primaryMeasurement)
            assertEquals(1.5, result.offsetX, 1e-6)
            assertEquals(primary.x, tracker.primary!!.refX, 0.0)
        }
    }

    @Test fun competingPatternsDoNotChooseByDistance() {
        val alias = field.map { it.shift(-46.0, 13.0) }
        assertNull(lost().reacquire(alias + moved, 120.0))
    }

    @Test fun clippedStarsCannotSupplyVotesOrBecomePrimary() {
        val frame = listOf(moved[0], moved[1], moved[2].copy(saturated = true), moved[3].copy(clippedCore = true))
        assertNull(lost().reacquire(frame, 120.0))
        assertNull(lost().reacquire(moved.drop(1) + moved[0].copy(saturated = true), 120.0))
    }

    @Test fun overlappingSearchWindowsCannotReuseOneDetection() {
        val closePair = listOf(primary, field[1], field[1].shift(4.0, 0.0))
        assertNull(lost(closePair).reacquire(listOf(moved[0], moved[1].shift(2.0, 0.0)), 120.0))
    }

    @Test fun sparseFieldsKeepOriginalWideRecoveryAndExcludeStationarySecondary() {
        for (dx in listOf(-70.0, 70.0)) {
            val target = primary.shift(dx, 0.0)
            assertSame(target, lost(listOf(primary)).reacquire(listOf(target), 120.0))
            val sparse = lost(field.take(2))
            assertNull(sparse.reacquire(listOf(field[1]), 120.0))
            assertSame(target, sparse.reacquire(listOf(field[1], target), 120.0))
        }
    }

    @Test fun crowdedFieldsRejectWrongStarsWithoutDisablingRecovery() {
        val rng = java.util.Random(2614)
        val center = primary.copy(x = 450.0, y = 350.0)
        fun Star.distance(other: Star) = hypot(x - other.x, y - other.y)
        fun point(min: Double, max: Double): Star {
            val radius = min + (max - min) * rng.nextDouble()
            val angle = 2 * PI * rng.nextDouble()
            return center.shift(radius * cos(angle), radius * sin(angle))
        }

        val cases = 500
        var recovered = 0
        repeat(cases) { case ->
            val initial = mutableListOf(center)
            while (initial.size < 7) {
                val star = point(45.0, 230.0)
                if (initial.none { it.distance(star) < 30.0 }) initial.add(star)
            }
            val target = point(48.0, 105.0)
            // 6 颗副星随主星平移，加独立 0.45 px 质心抖动。只模拟主星窄窗搜索失败后的帧。
            val neighbors = initial.drop(1).map {
                it.shift(target.x - center.x + rng.nextGaussian() * 0.45,
                    target.y - center.y + rng.nextGaussian() * 0.45)
            }.filter { it.distance(center) > 16 }.toMutableList()
            // 至少一颗同亮星离旧锁定点更近，不能按列表顺序或距离直接选。
            while (neighbors.size < 13) {
                val star = point(18.0, if (neighbors.size < 7) 25.0 else 160.0)
                if (neighbors.none { it.distance(star) < 7.0 } && star.distance(target) > 8.0) neighbors.add(star)
            }
            neighbors.shuffle(rng)
            val found = lost(initial, 900, 700).reacquire(neighbors + target, 120.0)
            if (found != null) {
                assertSame("wrong lock in field $case", target, found)
                recovered++
            }
            assertNull("false lock without primary in field $case",
                lost(initial, 900, 700).reacquire(neighbors, 120.0))
        }
        assertTrue("only $recovered/$cases recovered", recovered >= cases * 0.90)
    }

    @Test fun recoveryComparesFluxAfterExposureChangeDuringLoss() {
        val tracker = MultiStarTracker().apply {
            autoExposure = true
            exposureMs = 500
            register(field, 250.0, 200.0, 500, 400)
        }
        tracker.exposureMs = 2000
        assertFalse(tracker.track(emptyList()).primaryFound)
        // 旧曝光下同样亮的星在长曝光帧上仅为原星预期通量的四分之一。
        assertNull(tracker.reacquire(moved, 120.0))
        val longer = moved.map { it.copy(mass = it.mass * 4) }
        assertSame(longer.first(), tracker.reacquire(longer, 120.0))
    }

    @Test fun autoExposureReportsRejectedMassAndMedianInTheSameUnits() {
        val tracker = MultiStarTracker().apply {
            autoExposure = true
            exposureMs = 500
            register(field, 250.0, 200.0, 500, 400)
        }
        repeat(6) { assertFalse(tracker.track(field).massRejected) }
        tracker.exposureMs = 2000
        val result = tracker.track(field)
        assertTrue(result.massRejected)
        assertEquals(primary.mass, result.rejectedMass, 1e-6)
        assertEquals(4 * primary.mass, result.medianMass, 1e-6)
    }
}
