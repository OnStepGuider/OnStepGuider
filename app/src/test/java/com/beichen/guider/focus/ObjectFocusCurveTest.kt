package com.beichen.guider.focus

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ObjectFocusCurveTest {
    private fun point(i: Int, score: Double) = FocusSample(1000 + i * 50, score, 0, FocusSubject.OBJECT)

    @Test fun rejectsFlatAmbiguousOneSidedAndIsolatedPeaks() {
        for (scores in listOf(
            listOf(30, 30, 30, 31, 30, 30, 30),
            listOf(20, 30, 60, 25, 50, 25, 20),
            listOf(40, 39, 38, 37, 36, 35, 34),
            listOf(30, 30, 30, 70, 30, 30, 30),
            listOf(20, 30, 60, 60, 60, 30, 20),
            listOf(10, 55, 30, 20, 15, 12, 11),
        )) {
            val samples = scores.mapIndexed { i, s -> point(i - 3, s.toDouble()) }
            assertTrue(scores.toString(), runCatching { FocusCurve.fit(samples) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun smoothPeaksAtSubstepOffsetsAndModerateNoise() {
        val rng = Random(47)
        repeat(300) {
            val optimum = 1000.0 + rng.nextDouble(-60.0, 60.0)
            val width = rng.nextDouble(50.0, 100.0)
            fun score(x: Int) = 60 / hypot(1.0, (x - optimum) / width)
            val frames = (-3..3).map { i -> point(i, score(1000 + 50 * i) + rng.nextDouble(-.3, .3)) }
            val peak = FocusCurve.fit(frames.shuffled(rng))
            assertTrue("expected $optimum, fitted $peak", abs(peak.target - optimum) < 7)
            val actual = FocusSample(peak.target, score(peak.target), 0, FocusSubject.OBJECT)
            assertTrue(FocusCurve.verify(frames, peak, actual))
            assertFalse(FocusCurve.verify(frames, peak, actual.copy(value = actual.value * .82)))
            assertFalse(FocusCurve.verify(frames, peak, actual.copy(position = peak.target + 2)))
        }
    }

    @Test fun centralEdgeImagesThroughMeasurementAndFit() {
        val rng = Random(82)
        fun frame(x: Int): FocusSample {
            val blur = hypot(1.0, (x - 1012) / 55.0)
            val pixels = ByteArray(160 * 160) { index ->
                val u = index % 160
                val v = index / 160
                fun stripe(z: Int) = tanh(8.0 * sin(PI * (z - .5) / 24) / blur)
                (128 + 72 * stripe(u) * stripe(v) + rng.nextInt(-2, 3)).roundToInt().toByte()
            }
            return FocusSample(x, ObjectSharpness.measure(pixels, 160, 160), 0, FocusSubject.OBJECT)
        }
        val points = (-3..3).map { frame(1000 + it * 50) }
        val fit = FocusCurve.fit(points)
        assertTrue("peak $fit in $points", abs(fit.target - 1012) <= 10)
        assertTrue(FocusCurve.verify(points, fit, frame(fit.target)))
    }
}
