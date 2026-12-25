package com.beichen.guider.camera.astro

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class AstroDepthTest {
    private fun words(vararg values: Int) = ByteBuffer.allocate(values.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putShort(it.toShort()) } }.array()

    @Test fun allRightAndLeftAlignedModesUseTheSameUnsignedGuideScale() {
        for (bits in listOf(10, 11, 12, 14, 16)) {
            val shift = 16 - bits
            val raw = intArrayOf(0, 1, 511, (1 shl bits) - 1)
            val scaled = raw.map { it shl shift }.toIntArray()
            val left = AstroFrameConverter.grey16ToLuma(words(*scaled), 2, 2, bits, WordAlignment.LEFT)
            val right = AstroFrameConverter.grey16ToLuma(words(*raw), 2, 2, bits, WordAlignment.RIGHT)
            assertArrayEquals(left.wide, right.wide)
            assertArrayEquals(left.luma, right.luma)
            assertEquals(scaled.toList(), right.wide!!.map { it.toInt() and 65535 })
        }
    }

    @Test fun eightBitAndBayerAveragesKeepFractionalCounts() {
        val values = ByteArray(16) { if (it == 1) 1 else 0 }
        val f = AstroFormat("RAW8", false)
        val mono = AstroFrameConverter.guideLuma(values, 4, 4, false, f)
        assertEquals(256, mono.wide!![1].toInt())
        val color = AstroFrameConverter.guideLuma(values, 4, 4, true, f)
        assertEquals(64, color.wide!![0].toInt())
        assertEquals(8, color.wideBits)
        assertEquals(64, qhyLuma(values, 4, 4, true, 2).wide!![0].toInt())
    }

    @Test fun dimFourteenBitSceneCannotSwitchScalingBetweenFrames() {
        val session = DepthSession()
        val fmt = toupFormat(true, true, intArrayOf(3, 14, 1), 1)
        session.configure(fmt)
        for (peak in listOf(16380, 4, 12, 65532, 4)) {
            val src = words(4, 12, 20, peak)
            session.observe(src, 4)
            val frame = AstroFrameConverter.guideLuma(src, 2, 2, false, session.current)
            assertEquals(12, frame.wide!![1].toInt())
            assertEquals(fmt, session.current)
        }
    }

    @Test fun rawReadbackUsesCurrentFormatNotSensorCeiling() {
        val f = toupFormat(true, true, intArrayOf(2, 12, 0), 2)
        assertEquals(12, f.bits)
        assertEquals(4, f.shift)
        assertEquals(0, toupFormat(true, true, intArrayOf(2, 12, 1), 2).shift)
        assertEquals(8, toupFormat(false, false, intArrayOf(3, 14, 0), 1).bits)
        val conflict = toupFormat(true, true, intArrayOf(2, 14, 0), 1)
        assertNull(conflict.bits)
        assertNotNull(conflict.warning)
        assertEquals(0, conflict.shift)
        assertNull(toupFormat(true, true, intArrayOf(-1, 0, -1), 1).bits)
    }

    @Test fun threeSamplesProduceOnlyAHintNeverChangeTheScaleOrDarkIdentity() {
        val d = DepthSession()
        val original = AstroFormat("RAW16", true)
        d.configure(original)
        val sample = words(*IntArray(200) { (2048 + it) shl 4 })
        repeat(2) { d.observe(sample, 200) }
        assertNull(d.current.estimate)
        d.observe(sample, 200)
        assertEquals(12, d.current.estimate)
        assertNull(d.current.bits)
        assertEquals(0, d.current.shift)
        assertEquals(original.darkTag, d.current.darkTag)
        repeat(5) { d.observe(words(1, 2, 3, 65535), 4) }
        assertEquals(12, d.current.estimate)
        d.configure(original)
        repeat(3) { d.observe(ByteArray(800), 400) }
        assertNull(d.current.estimate)
    }

    @Test fun darkIdentitySeparatesSourceModesAndAlignment() {
        val f = AstroFormat("RAW16", true, 12, WordAlignment.LEFT)
        val modes = listOf(f, f.copy(output = "Grey16"), f.copy(bits = 14), f.copy(hardwareBin = 2),
            f.copy(alignment = WordAlignment.RIGHT), f.copy(bits = null), AstroFormat("RAW8", false))
        assertEquals(modes.size, modes.map { it.darkTag }.distinct().size)
    }

    @Test fun guideAutoRespectsPayloadAndManualOverride() {
        assertTrue(DepthMode.AUTO.requestWide(false, true, 2_000_000, 1_000_000))
        assertFalse(DepthMode.AUTO.requestWide(false, true, 2_000_000, 20_000))
        assertTrue(DepthMode.AUTO.requestWide(true, true, 2_000_000, 20_000))
        assertFalse(DepthMode.LOW.requestWide(true, true, 1, 1_000_000))
        assertTrue(DepthMode.HIGH.requestWide(false, true, 2_000_000, 20_000))
        assertFalse(DepthMode.HIGH.requestWide(false, false, 1, 1_000_000))
    }

    @Test fun fitsRetainsOriginalRightAlignedWordsAndOnlyVerifiedMetadata() {
        val sensor = words(1, 4095)
        val fmt = AstroFormat("RAW16", true, 12, WordAlignment.RIGHT)
        fun save(f: AstroFormat) = ByteArrayOutputStream().also {
            AstroPhoto(sensor, 2, 1, true, null, 0L, f).writeFits(it, "CMOS", 3000, 10, "")
        }.toByteArray()
        val fits = save(fmt)
        assertTrue(String(fits, 0, 2880).contains("SRCBITS"))
        assertArrayEquals(byteArrayOf(-128, 1, -113, -1), fits.copyOfRange(2880, 2884))
        assertFalse(String(save(fmt.copy(bits = null, estimate = 12)), 0, 2880).contains("SRCBITS"))
    }

    @Test fun centroidRecoversAStarInvisibleInTheBytePreview() {
        val w = 128
        val raw = IntArray(w * w) { i ->
            val x = i % w - 61.5
            val y = i / w - 54.0
            2048 + (17 * exp(-(x * x + y * y) / 7)).roundToInt()
        }
        val f = AstroFrameConverter.grey16ToLuma(words(*raw), w, w, 14, WordAlignment.RIGHT)
        assertEquals(1, f.luma.distinct().size)
        val guide = FrameHub.Frame(f.luma, w, w, 0, 1, wide = f.wide, wideBits = f.wideBits)
        val detector = StarDetector().apply { minSnr = 3.0; minHfd = 0.0; maxHfd = 100.0 }
        val star = detector.detect(guide).first()
        assertNotNull(detector.measureAt(guide, 61.5, 54.0))
        assertEquals(61.5, star.x, 0.2)
        assertEquals(54.0, star.y, 0.2)
        assertTrue(star.snr.isFinite() && star.hfd > 0)
    }
}
