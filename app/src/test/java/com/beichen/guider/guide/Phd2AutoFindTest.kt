package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import java.util.concurrent.CancellationException
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

class Phd2AutoFindTest {
    private val detector = StarDetector().apply { minSnr = 6.0; minHfd = 1.5 }
    private data class Source(val x: Int, val peak: Int, val y: Int = 96, val sigma: Double = 1.8)

    private fun field(
        vararg sources: Source, width: Int = 256, height: Int = 192, noise: Double = 0.0, seed: Long = 0,
    ): FrameHub.Frame {
        val rng = Random(seed)
        val values = DoubleArray(width * height) { 10.0 + if (noise > 0) noise * rng.nextGaussian() else 0.0 }
        for (s in sources) for (y in s.y - 16..s.y + 16) for (x in s.x - 16..s.x + 16) {
            if (x !in 0 until width || y !in 0 until height) continue
            val d2 = (x - s.x) * (x - s.x) + (y - s.y) * (y - s.y)
            values[y * width + x] += (s.peak - 10.0) * exp(-d2 / (2.0 * s.sigma * s.sigma))
        }
        return FrameHub.Frame(ByteArray(values.size) { values[it].roundToInt().coerceIn(0, 255).toByte() },
            width, height, 0, 1)
    }

    private fun select(
        frame: FrameHub.Frame, search: Int = 15, extra: Int = 0, scale: Double = 1.0,
        bin: Int = 1, roi: IntArray? = null,
    ) = Phd2AutoFind.find(frame, detector, search, extra, scale, bin, roi)

    @Test fun prefersACompactPsfOverAHigherSinglePixelPeak() {
        val frame = field(Source(114, 215, sigma = 1.0), Source(170, 165, sigma = 1.9))
        val auto = select(frame)
        assertEquals(170.0, auto.primary!!.x, .05)
        assertTrue(auto.stars.maxOf { it.peak } > auto.primary.peak)
        assertTrue(auto.scores.values.zipWithNext().all { (a, b) -> a >= b })
    }

    @Test fun keepsEqualPeaksAtDistinctPositionsToDetectTwinsAndRetainDistantReferences() {
        val twins = select(field(Source(91, 170), Source(111, 170), Source(182, 100)))
        assertEquals(2, twins.crowded)
        assertEquals(182.0, twins.primary!!.x, .05)
        val isolated = select(field(Source(75, 170), Source(128, 170), Source(198, 170)))
        assertEquals(128.0, isolated.primary!!.x, .05)
        assertEquals(3, isolated.groupFor(isolated.primary, 9).size)
    }

    @Test fun confusionUsesBothAxesTheConfiguredSearchBoxAndFiveToOneException() {
        val field = field(Source(90, 200), Source(110, 163, y = 116))
        assertNull(select(field).primary)
        assertEquals(90.0, select(field, search = 14).primary!!.x, .05)
        assertEquals(90.0, select(field(Source(90, 210), Source(108, 35))).primary!!.x, .05)
    }

    @Test fun registrationRespectsPsfOrderSpacingAndLimitAcrossTheWholeFrame() {
        val auto = select(field(Source(48, 190), Source(164, 165), Source(187, 150), Source(212, 120)))
        val group = auto.groupFor(auto.primary!!, 9)
        assertEquals(listOf(48, 164, 212), group.map { it.x.roundToInt() })
        assertEquals(group.take(2), auto.groupFor(auto.primary, 2))
        val tracker = MultiStarTracker()
        assertEquals(auto.primary, tracker.registerAuto(group, 256, 192))
        assertEquals(group.map { it.x }, tracker.stars.map { it.x })
        tracker.multiStar = false
        tracker.registerAuto(group, 256, 192)
        assertEquals(1, tracker.stars.size)
    }

    @Test fun preferredLimitThenBrightFallbackNeverPermitsSaturationEvenAsASecondary() {
        val auto = select(field(Source(70, 240), Source(128, 160), Source(201, 390)))
        assertEquals(128.0, auto.primary!!.x, .05)
        assertEquals(1, auto.groupFor(auto.primary, 9).size)
        assertEquals(70.0, select(field(Source(70, 240))).primary!!.x, .05)
        assertNull(select(field(Source(70, 251))).primary)
        detector.saturation = StarSaturation(80, 65, false)
        assertNull(select(field(Source(70, 205))).primary)
        assertEquals(176.0, select(field(Source(70, 200), Source(176, 154))).primary!!.x, .05)
    }

    @Test fun correctedAndBinnedPhotometryCannotHideTheOriginalPeakOrFlatTop() {
        val corrected = field(Source(68, 218), Source(167, 137))
        val original = corrected.data.copyOf().also { it[96 * 256 + 68] = 255.toByte() }
        val source = corrected.copy(sourceLuma = original)
        for (bin in 1..4) {
            val result = select(source, bin = bin)
            assertEquals("bin=$bin $result", 167.0, result.primary!!.x, .05)
            assertEquals(255, result.stars.first { it.saturated }.sourcePeak!!.value)
        }
        val flat = field(Source(105, 195))
        for (x in 104..106) flat.data[96 * 256 + x] = 195.toByte()
        assertNull(select(flat).primary)
        detector.saturation = StarSaturation(0, 90, false)
        assertNotNull(select(flat).primary)
    }

    @Test fun highResolutionMinEdgeMustLeaveRoomForTrackingTheNextFrame() {
        val frame = field(Source(21, 189, 530, 2.3), Source(701, 155, 481, 2.2),
            width = 1920, height = 1080).copy(uvcSamples = 1)
        val auto = select(frame)
        val next = detector.detect(frame)
        val s = auto.primary!!
        assertTrue("untrackable star $s, next $next", next.any { hypot(it.x - s.x, it.y - s.y) < 1 })
        assertEquals(701.0, s.x, .1)
    }

    @Test fun edgeAllowanceDependsOnSearchRegionAndActualCalibrationTravel() {
        val frame = field(Source(45, 210), Source(166, 135))
        assertEquals(45.0, select(frame, search = 19, extra = 25).primary!!.x, .05)
        assertEquals(166.0, select(frame, search = 20, extra = 25).primary!!.x, .05)
        assertEquals(166.0, select(frame, search = 15, extra = 35).primary!!.x, .05)
        assertEquals(45.0, select(frame, search = 15, extra = 0).primary!!.x, .05)
    }

    @Test fun automaticDownsamplingChangesOnlyTheSearchAndKeepsTheMeasuredCentroidAndMass() {
        val f = field(Source(91, 139, y = 87))
        val first = select(f, scale = .601)
        assertEquals(1, first.bin)
        assertEquals(2, select(f, scale = .6).bin)
        assertEquals(1, select(f, scale = Double.NaN).bin)
        assertNotNull(first.primary)
        for (b in 2..4) {
            val auto = select(f, scale = .59, bin = b)
            assertEquals(b, auto.bin)
            assertEquals(first.primary, auto.primary)
        }
    }

    @Test fun roiIsClippedInOriginalCoordinatesAndCannotRecenterOutsideIt() {
        val frame = field(Source(82, 150), Source(173, 215))
        val roi = intArrayOf(-15, 23, 151, 157)
        assertEquals(82.0, select(frame, roi = roi, bin = 2).primary!!.x, .05)
        for (bad in listOf(intArrayOf(162, 92, 12, 12), intArrayOf(Int.MAX_VALUE, 0, 40, 40),
            intArrayOf(0, 0, -1, 50), intArrayOf(0, 0, 2), intArrayOf(0, 0, 160, 192))) {
            val onlyOutside = field(Source(164, 185))
            assertNull(bad.contentToString(), select(onlyOutside, roi = bad).primary)
        }
    }

    @Test fun noLockOnFlatFramesHotPixelsMalformedBuffersOrReadNoise() {
        val flat = field()
        assertNull(select(flat).primary)
        assertNull(select(flat.copy(data = ByteArray(7))).primary)
        assertNull(select(flat.copy(width = 8, height = 8)).primary)
        for (i in 0..23) flat.data[256 * (18 + i * 6) + 39 + i * 5] = 255.toByte()
        assertNull(select(flat).primary)
        for (seed in 1L..12L) {
            val noise = field(noise = 2.0, seed = seed)
            assertNull("seed=$seed", select(noise).primary)
        }
    }

    @Test fun snrAndHfdCannotBeBypassedWhenThereIsOnlyOneStar() {
        val frame = field(Source(115, 138))
        detector.minSnr = 1e6
        assertTrue(select(frame).let { it.primary == null && it.lowSnr > 0 })
        detector.minSnr = 6.0
        detector.minHfd = 8.0
        assertTrue(select(frame).let { it.primary == null && it.badHfd > 0 })
        detector.minHfd = 1.5
        detector.maxHfd = 1.8
        assertTrue(select(frame).let { it.primary == null && it.badHfd > 0 })
    }

    @Test fun highAppSnrDoesNotMakeAnUntrackableQuantizedPeakUsable() {
        val weak = field(Source(113, 14))
        assertTrue(detector.measureAt(weak, 113.0, 96.0)!!.snr > detector.minSnr)
        assertTrue(detector.detect(weak).isEmpty())
        val result = select(weak)
        assertNull(result.primary)
        assertTrue(result.lowContrast > 0)
    }

    @Test fun cancellationInterruptsRowProcessingBeforeMeasurement() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            Phd2AutoFind.find(field(Source(100, 180)), detector, 15, 0, 1.0) {
                if (++checks == 4) throw CancellationException()
            }
        }
        assertEquals(4, checks)
    }
}
