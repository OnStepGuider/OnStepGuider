package com.beichen.guider.camera.astro

import kotlin.math.exp
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class AstroImageQualityTest {
    private val analyzer = AstroImageAnalyzer()
    private val stars = listOf(41.2 to 48.3, 146.4 to 90.1, 91.9 to 139.7)

    private fun field(
        bits: Int = 12, left: Boolean = false, color: Boolean = false,
        sigma: Double = 1.6, centers: List<Pair<Double, Double>> = stars,
        size: Int = 192, saturateFirst: Boolean = false,
    ): AstroPhoto {
        val wide = bits > 8
        val step = if (wide) 2 else 1
        val bytes = ByteArray(size * size * step)
        val max = (1 shl bits) - 1
        for (i in 0 until size * size) {
            val x = i % size
            val y = i / size
            var signal = 0.0
            for ((k, star) in centers.withIndex()) {
                val dx = x - star.first
                val dy = y - star.second
                val amplitude = if (k == 0 && saturateFirst) 2.5 else 0.65
                signal += amplitude * exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))
            }
            val channel = if (color && x % 2 == y % 2) 0.55 else 1.0
            val raw = ((0.10 + signal * channel) * max).roundToInt().coerceAtMost(max)
            val word = if (left) raw shl (16 - bits) else raw
            bytes[i * step] = word.toByte()
            if (wide) bytes[i * step + 1] = (word ushr 8).toByte()
        }
        val format = AstroFormat(if (wide) "RAW16" else "RAW8", wide, bits,
            if (left) WordAlignment.LEFT else WordAlignment.RIGHT)
        return AstroPhoto(bytes, size, size, wide, if (color) "RGGB" else null, 0, format)
    }

    @Test fun focusWorsensAsGaussianWidensAndHfrIsARadius() {
        val sharp = analyzer.measure(field())
        val soft = analyzer.measure(field(sigma = 2.6))
        assertEquals(3, sharp.stars)
        assertEquals(3, soft.stars)
        // A circular Gaussian encloses half its total flux at sqrt(2 ln 2) sigma.
        assertEquals(1.17741 * 1.6, sharp.meanHfrPx!!, 0.18)
        assertEquals(1.17741 * 2.6, soft.meanHfrPx!!, 0.28)
        assertTrue(sharp.sigmaHfrPx!! < 0.25)
    }

    @Test fun rawDepthAndAlignmentDoNotChangeFocusOrSource() {
        for (bits in listOf(8, 10, 12, 14, 16)) for (left in listOf(false, true)) {
            if (bits == 8 && left) continue
            val frame = field(bits, left)
            val raw = frame.bytes.clone()
            val q = analyzer.measure(frame)
            assertEquals(3, q.stars)
            assertEquals(1.88, q.meanHfrPx!!, 0.18)
            val max = (1 shl bits) - 1
            assertEquals(max, q.fullScale)
            assertEquals((0.10 * max).roundToInt().toDouble(), q.median, 0.0)
            assertEquals(0, q.clipped)
            assertArrayEquals(raw, frame.bytes)
        }
    }

    @Test fun saturationIsMeasuredBeforeBayerAveragingAndHfrUsesSensorPixels() {
        val frame = field(color = true, sigma = 2.3)
        val q = analyzer.measure(frame)
        assertEquals(3, q.stars)
        assertEquals(2.3 * 1.17741, q.meanHfrPx!!, 0.35)
        // One clipped color channel, invisible after averaging a whole Bayer cell.
        val i = 2 * (48 * frame.width + 41)
        frame.bytes[i] = 0xff.toByte()
        frame.bytes[i + 1] = 0x0f
        val clipped = analyzer.measure(frame)
        assertEquals(1, clipped.clipped)
        assertEquals(2, clipped.stars)
    }

    @Test fun aClippedStarAndASingleHotPixelDoNotEnterTheAverage() {
        val frame = field(bits = 8, saturateFirst = true)
        frame.bytes[47 * frame.width + 103] = 230.toByte()
        val q = analyzer.measure(frame)
        assertEquals(2, q.stars)
        assertTrue(q.clipped!! > 1)
        assertEquals(1.88, q.meanHfrPx!!, 0.2)
    }

    @Test fun emptyOrClippedFieldCannotShowPreviousFocus() {
        assertNotNull(analyzer.measure(field()).meanHfrPx)
        val dark = field(centers = emptyList())
        assertNull(analyzer.measure(dark).meanHfrPx)
        val white = field(bits = 8)
        white.bytes.fill(0xff.toByte())
        val q = analyzer.measure(white)
        assertEquals(0, q.stars)
        assertEquals(white.width * white.height, q.clipped)
        assertNull(q.meanHfrPx)
        assertNull(q.sigmaHfrPx)
    }

    @Test fun unknownAlignmentDoesNotInventACameraLimit() {
        val frame = field()
        for (format in listOf(null, AstroFormat("RAW16", true, estimate = 12),
            AstroFormat("RAW16", true, 12), frame.format!!.copy(warning = "inconsistent"))) {
            val q = analyzer.measure(frame.copy(format = format))
            assertNull(q.fullScale)
            assertNull(q.clipped)
            assertEquals(3, q.stars)
        }
    }

    @Test fun contradictoryRawWordsDoNotReportZeroSaturation() {
        val right = field()
        right.bytes[1] = 0xff.toByte()
        val left = field(left = true)
        left.bytes[0] = 1
        for (invalid in listOf(left, right)) {
            val q = analyzer.measure(invalid)
            assertNull(q.fullScale)
            assertNull(q.clipped)
        }
        val raw8 = field(bits = 8)
        val q = analyzer.measure(raw8.copy(format = AstroFormat("RAW8", false, 8, WordAlignment.LEFT)))
        assertEquals(26.0, q.median, 0.0)
    }

    @Test fun tinyEvenSampleUsesBothMedianValuesAndSkipsDetection() {
        val q = analyzer.measure(AstroPhoto(byteArrayOf(2, 8, 13, -1), 2, 2, false, null, 0))
        assertEquals(10.5, q.median, 0.0)
        assertEquals(1, q.clipped)
        assertEquals(0, q.stars)
    }

    @Test fun centeredCropIgnoresStarsAndClippingOutsideTheReportedArea() {
        val frame = field(size = 1024, centers = listOf(25.0 to 26.0, 540.0 to 500.0), saturateFirst = true)
        val q = analyzer.measure(frame)
        assertTrue(q.width in 128..512 && q.height in 128..512)
        assertEquals(0, q.clipped)
        assertEquals(1, q.stars)
        assertNull(q.sigmaHfrPx)
    }
}
