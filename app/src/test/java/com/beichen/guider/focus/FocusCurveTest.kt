package com.beichen.guider.focus

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class FocusCurveTest {
    private fun scan(center: Int = 5000, step: Int = 100, offset: Double = 0.0) =
        (-3..3).map { i -> FocusSample(center + i * step, 1.5 + 0.3 * (i - offset) * (i - offset), 8) }

    private fun readings(vararg hfr: Double) = scan().mapIndexed { i, p -> p.copy(value = hfr[i]) }

    private fun reject(samples: List<FocusSample>) {
        val failure = assertThrows(IllegalArgumentException::class.java) { FocusCurve.fit(samples) }
        assertFalse(failure.message.isNullOrBlank())
    }

    @Test fun findsSymmetricMinimumEvenInReverseOrder() {
        val fit = FocusCurve.fit(scan().reversed())
        assertEquals(5000, fit.target)
        assertEquals(1.5, fit.estimated, 1e-9)
        assertEquals(1.0, checkNotNull(fit.r2), 1e-9)
    }

    @Test fun resolvesFractionalStepOffsetAtLargeAbsolutePositions() {
        for (center in listOf(Int.MAX_VALUE - 400, Int.MIN_VALUE + 400)) {
            val fit = FocusCurve.fit(scan(center, offset = -0.736))
            assertEquals(center - 74, fit.target)
            assertEquals(1.5, fit.estimated, 1e-9)
        }
    }

    @Test fun wideScanUsesMeasuredPositionsIncludingOneStepReadbackErrors() {
        val errors = listOf(1, -1, 1, 0, 0, 1, -1)
        val points = scan().mapIndexed { i, sample ->
            val position = sample.position + errors[i]
            val distance = (position - 5067) / 100.0
            FocusSample(position, sqrt(1.4 * 1.4 + distance * distance), 3)
        }
        val fit = FocusCurve.fit(points)
        assertEquals(5067, fit.target)
        assertEquals(1.4, fit.estimated, 1e-9)
        assertEquals(1.0, checkNotNull(fit.r2), 1e-9)
    }

    @Test fun acceptsNoisyBowlAndAdjacentLowReadings() {
        val points = readings(2.92, 2.36, 1.96, 1.54, 1.55, 1.95, 2.50)
        val fit = FocusCurve.fit(points)
        assertTrue(abs(fit.target - 5040) < 12)
        assertTrue(checkNotNull(fit.r2) > 0.95)
        assertTrue(FocusCurve.verify(points, fit, FocusSample(fit.target - 1, 1.60, 4)))
    }

    @Test fun noisyScansStayWithinAQuarterOfTheSamplingInterval() {
        val random = java.util.Random(372)
        repeat(500) {
            val target = 4900 + random.nextInt(201)
            val slope = 0.65 + 0.6 * random.nextDouble()
            val points = scan().map { point ->
                val position = point.position + random.nextInt(3) - 1
                val blur = slope * (position - target) / 100.0
                val noise = 0.15 * (random.nextDouble() - 0.5)
                FocusSample(position, sqrt(1.5 * 1.5 + blur * blur) + noise, 10)
            }
            val fit = FocusCurve.fit(points)
            assertTrue("target=$target fit=$fit", abs(fit.target - target) <= 25)
        }
    }

    @Test fun rejectsMissingPositionsDuplicatesAndUnevenSpacing() {
        val points = scan().toMutableList()
        reject(emptyList())
        reject(points.drop(1))
        reject(points + points.last())
        points[1] = points.first()
        reject(points)
        points[1] = FocusSample(4850, 2.7, 8)
        reject(points)
    }

    @Test fun rejectsSparseStarsAndInvalidHfrAcrossTheWholeScan() {
        val points = scan().toMutableList()
        for (stars in listOf(0, 1, 2)) {
            points[0] = points[0].copy(stars = stars)
            reject(points)
        }
        for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.MAX_VALUE)) {
            points[0] = FocusSample(4700, bad, 3)
            reject(points)
        }
    }

    @Test fun rejectsFlatOneSidedAndUnsupportedMinima() {
        reject(readings(1.5, 1.5, 1.5, 1.5, 1.5, 1.5, 1.5))
        reject(readings(1.58, 1.54, 1.51, 1.50, 1.51, 1.54, 1.58))
        reject(readings(1.1, 1.3, 1.8, 2.4, 3.0, 3.8, 4.9))
        reject(scan(offset = -4.0))
        reject(scan(offset = 2.0)) // 即使精确拟合，右侧也只有一个采样点。
        reject(scan(offset = -2.0))
    }

    @Test fun rejectsInvertedNoisyAndCorruptedCurves() {
        reject(readings(1.5, 1.8, 2.0, 2.1, 2.0, 1.8, 1.5))
        reject(readings(3.2, 1.4, 2.5, 1.7, 2.5, 1.5, 3.1))
        reject(readings(2.5, 2.0, 1.7, 0.8, 1.7, 2.0, 2.5))
        reject(readings(2.4, 1.9, 1.6, 1.5, 1.6, 1.9, 4.0))
        for (i in 0..6) {
            val points = scan().toMutableList()
            points[i] = points[i].copy(value = 15.0)
            reject(points)
        }
    }

    @Test fun rejectsIsolatedFalseMinimumEvenWhenWideWingsKeepR2High() {
        val points = readings(4.37, 3.44, 2.60, 1.86, 0.75, 1.74, 2.42)
        reject(points)
        reject(points.reversed().mapIndexed { i, point -> point.copy(position = i * 100) })
    }

    @Test fun requiresFreshUsableFrameAtTargetWithNoSubstantialDegradation() {
        val points = scan()
        val fit = FocusCurve.fit(points)
        val check = FocusSample(fit.target, 1.5, 3)
        assertTrue(FocusCurve.verify(points, fit, check))
        assertTrue(FocusCurve.verify(points, fit, check.copy(position = fit.target + 1, value = 1.64)))
        assertFalse(FocusCurve.verify(points, fit, check.copy(value = 1.66)))
        assertFalse(FocusCurve.verify(points, fit, check.copy(value = Double.NaN)))
        assertFalse(FocusCurve.verify(points, fit, check.copy(value = 0.0)))
        assertFalse(FocusCurve.verify(points, fit, check.copy(stars = 2)))
        assertFalse(FocusCurve.verify(points, fit, check.copy(position = fit.target - 2)))
        assertFalse(FocusCurve.verify(emptyList(), fit, check))
    }
}
