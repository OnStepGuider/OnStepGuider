package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UvcFieldMatcherTest {
    private fun star(x: Number, y: Number) =
        Star(x.toDouble(), y.toDouble(), snr = 42.0, peak = 134, hfd = 2.8, mass = 1200.0)

    private val four = listOf(star(136, 129), star(304, 156), star(247, 295), star(489, 318))
    private fun List<Star>.scaled(r: Double, dx: Double = 0.0, dy: Double = 0.0) =
        map { it.copy(x = it.x * r + dx, y = it.y * r + dy) }

    @Test fun sparseFieldNoisyCentroidsAndDifferentBrightnessRanks() {
        val before = four.mapIndexed { i, s -> s.copy(snr = 10.0 + i, peak = 80 + i * 30) }
        val after = before.scaled(2.85, 17.4, -82.0).mapIndexed { i, s ->
            s.copy(x = s.x + (i - 1.4) * 0.2, y = s.y + if (i % 2 == 0) 0.34 else -0.21,
                snr = 20.0 - i, peak = 180 - 20 * i)
        }.reversed()
        val fit = checkNotNull(UvcFieldMatcher.match(before, after))
        assertEquals(4, fit.inliers)
        assertEquals(2.85, fit.ratio, 0.005)
        assertTrue(fit.residualPx in 0.1..0.6)
        val inverse = checkNotNull(UvcFieldMatcher.match(after, before))
        assertEquals(1 / fit.ratio, inverse.ratio, 0.00001)
        assertEquals(fit.residualPx / fit.ratio, inverse.residualPx, 0.0001)
    }

    @Test fun cropAndNewStarsDoNotImplyDifferentSampling() {
        val before = four + listOf(star(16, 23), star(45, 407))
        val after = four.scaled(1.0, -102.0, -41.0) + star(548, 106)
        val fit = checkNotNull(UvcFieldMatcher.match(before, after.shuffled(Random(74))))
        assertEquals(4, fit.inliers)
        assertEquals(1.0, fit.ratio, 1e-9)
        assertEquals(0.0, fit.residualPx, 1e-9)
    }

    @Test fun scaleLimitsApplyToTheFinalFit() {
        val large = four.scaled(5.0)
        assertEquals(5.0, UvcFieldMatcher.match(four, large)!!.ratio, 1e-9)
        assertEquals(0.2, UvcFieldMatcher.match(large, four)!!.ratio, 1e-9)
        for (ratio in listOf(0.19, 5.01, 6.0)) assertNull(UvcFieldMatcher.match(four, four.scaled(ratio)))
    }

    @Test fun fourRealDetectionsSurviveAChangeOfAspectRatioAndSampling() {
        fun detect(w: Int, h: Int, r: Int): List<Star> {
            val pixels = ByteArray(w * h) { 15 }
            for (s in four) {
                val x = (s.x.toInt() - 320) * r + w / 2
                val y = (s.y.toInt() - 240) * r + h / 2
                val radius = 8 * r
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    val intensity = 132 * exp(-(dx * dx + dy * dy) / (4.5 * r * r))
                    pixels[(y + dy) * w + x + dx] = (15 + intensity.roundToInt()).toByte()
                }
            }
            return StarDetector().detect(FrameHub.Frame(pixels, w, h, 0, 1, uvcSamples = 4))
        }
        val before = detect(640, 480, 1)
        for (scale in listOf(1, 2, 3)) {
            val fit = checkNotNull(UvcFieldMatcher.match(before, detect(1920, 1080, scale)))
            assertEquals(4, fit.inliers)
            assertEquals(scale.toDouble(), fit.ratio, 0.001)
        }
    }

    @Test fun neitherAPoorMeasurementNorADuplicateCanSupplyTheFourthVote() {
        val three = four.take(3)
        val s = four.last()
        assertNull(UvcFieldMatcher.match(emptyList(), four))
        assertNull(UvcFieldMatcher.match(three, four))
        for (bad in listOf(s.copy(saturated = true), s.copy(clippedCore = true), s.copy(flatTopSaturation = true),
            s.copy(peak = 0), s.copy(hfd = 0.2), s.copy(mass = 0.0), s.copy(snr = 1.0),
            s.copy(x = Double.NaN), s.copy(y = Double.POSITIVE_INFINITY), s.copy(snr = Double.NaN),
            s.copy(hfd = Double.NaN), s.copy(mass = Double.POSITIVE_INFINITY),
            three.last(), three.last().copy(x = three.last().x + 1.5))) {
            assertNull(bad.toString(), UvcFieldMatcher.match(four, three + bad))
            assertNull(bad.toString(), UvcFieldMatcher.match(three + bad, four))
        }
    }

    @Test fun rejectDegenerateGeometry() {
        val line = List(7) { i -> star(100 + 45 * i, 24 + 17 * i + i % 2) }
        val tight = listOf(star(20, 20), star(40, 20), star(20, 40), star(40, 40))
        val elongated = listOf(star(20, 20), star(320, 20), star(20, 39), star(320, 39))
        for (field in listOf(line, tight, elongated)) {
            assertNull(UvcFieldMatcher.match(field, field.scaled(3.0)))
            assertNull(UvcFieldMatcher.match(field.scaled(3.0), field))
        }
    }

    @Test fun rejectStretchRotationReflectionAndDifferentSky() {
        assertNull(UvcFieldMatcher.match(four, four.map { it.copy(x = it.x * 3, y = it.y * 2.25) }))
        assertNull(UvcFieldMatcher.match(four, four.map { it.copy(x = it.y, y = 640 - it.x) }))
        assertNull(UvcFieldMatcher.match(four, four.map { it.copy(y = 480 - it.y) }))
        assertNull(UvcFieldMatcher.match(four, four.dropLast(1) + star(536, 314)))
        val rng = Random(12)
        fun sky() = List(32) { star(rng.nextInt(1100), rng.nextInt(900)) }
        repeat(10) { assertNull(UvcFieldMatcher.match(sky(), sky())) }
        // 两组大部分星点都不相干，只有四个相同的固定噪点。
        assertNull(UvcFieldMatcher.match(four + sky(), four + sky()))
    }

    @Test fun rejectCompetingCopiesEvenWhenOneHasAnExtraStar() {
        val five = four + star(386, 231)
        for (other in listOf(1.0, 1.7)) {
            val copies = five + four.scaled(other, dx = 615.0)
            assertNull(UvcFieldMatcher.match(four, copies))
            assertNull(UvcFieldMatcher.match(five, copies))
            assertNull(UvcFieldMatcher.match(copies, five))
        }
    }
}
