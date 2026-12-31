package com.beichen.guider.link

import com.beichen.guider.link.FujiCodec as Fuji
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class FujiCodecTest {
    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putInt(it) }
        }.array()

    private fun shorts(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putShort(it.toShort()) }
        }.array()

    @Test fun onlyWritableRemovableStorageCanConfirmCardOnly() {
        fun store(type: Int = 4, access: Int = 0, space: Int = 500, photos: Int = 10) =
            shorts(type, 2, access) + ints(1000, 0, space, 0, photos) + byteArrayOf(0, 0)
        assertTrue(Fuji.isWritableCard(store()))
        assertFalse(Fuji.isWritableCard(store(type = 3)))
        assertFalse(Fuji.isWritableCard(store(access = 1)))
        assertFalse(Fuji.isWritableCard(store(access = 2)))
        assertFalse(Fuji.isWritableCard(store(space = 0)))
        assertFalse(Fuji.isWritableCard(store(photos = 0)))
        for (n in 0..27) assertFalse(Fuji.isWritableCard(store().copyOf(n)))
    }

    @Test fun cardFormatAndFileEvidenceAreIndependentOfTransferSizeLimit() {
        assertEquals(listOf(null, 2, 3, 3, 1, 1, null), (0..6).map(Fuji::cardFormat))
        fun info(format: Int, size: Int) = ints(0x20000001, format, size) + ByteArray(41)
        assertEquals(Fuji.CARD_JPEG, Fuji.cardImage(info(0x3801, 40_000_000)))
        assertEquals(Fuji.CARD_RAW, Fuji.cardImage(info(0xb103, 60_000_000)))
        assertNull(Fuji.cardImage(info(0x3801, 0)))
        assertNull(Fuji.cardImage(info(0xb103, -1)))
        assertNull(Fuji.cardImage(info(0x3001, 65536)))
    }

    @Test fun fujiExposureTimeUsesThirdStopsAndMinuteCodes() {
        val samples = mapOf(
            30 to 1.0 / 32000, 122 to 1.0 / 8000, 976 to 1.0 / 1000, 7812 to 1.0 / 125,
            31_250 to 1.0 / 30, 314_980 to 1.0 / 3, 396_850 to .4, 629_960 to .6, 793_700 to .8,
            1_000_000 to 1.0, 1_587_401 to 1.6, 2_519_842 to 2.5, 3_174_802 to 3.0,
            10_079_368 to 10.0, 16_000_000 to 15.0, 32_000_000 to 30.0, 50_796_833 to 50.0,
            64_000_000 to 60.0, 64_000_030 to 120.0, 64_000_060 to 240.0, 64_000_090 to 480.0,
            64_000_120 to 900.0, 64_000_150 to 1800.0, 64_000_180 to 3600.0,
        )
        for ((raw, expected) in samples) {
            assertEquals("raw=$raw", expected, Fuji.shutterSeconds(raw)!!, 1e-10)
            assertFalse(Fuji.isBulb(raw))
        }
        assertTrue(Fuji.isBulb(-1))
        for (invalid in listOf(-1, -31, 0, 10_000, 64_000_001, 64_000_210, Int.MAX_VALUE)) {
            assertNull(Fuji.shutterSeconds(invalid))
        }
        assertNull(Fuji.shutterSeconds(1_000_000, 0xd100))
    }

    @Test fun legacyShutterIsASignedStepNotAMicrosecondValue() {
        val code = 0xd219
        assertEquals(1.0, Fuji.shutterSeconds(0, code)!!, 0.0)
        assertEquals(30.0, Fuji.shutterSeconds(-30, code)!!, 0.0)
        assertEquals(2.5, Fuji.shutterSeconds(-8, code)!!, 0.0)
        assertEquals(1.0 / 30, Fuji.shutterSeconds(30, code)!!, 0.0)
        assertEquals(1.0 / 8000, Fuji.shutterSeconds(78, code)!!, 0.0)
        assertTrue(Fuji.isBulb(-31, code))
        assertFalse(Fuji.isBulb(-1, code))
        for (invalid in listOf(Int.MIN_VALUE, -32, -31, 1, 79, 80)) {
            assertNull(Fuji.shutterSeconds(invalid, code))
        }
    }

    @Test fun scalarWidthsAreExactAndNegativeIsoValuesStaySigned() {
        assertEquals(-31, Fuji.value(3, shorts(-31)))
        assertEquals(65_505, Fuji.value(4, shorts(-31)))
        assertEquals(-1, Fuji.value(6, ints(-1)))
        assertArrayEquals(shorts(-31), Fuji.encode(3, -31))
        assertArrayEquals(ints(64_000_090), Fuji.encode(6, 64_000_090))
        assertNull(Fuji.value(5, shorts(400)))
        assertNull(Fuji.value(3, ints(400)))
        assertNull(Fuji.value(0xffff, ints(400)))
        assertTrue(runCatching { Fuji.encode(3, 65_536) }.isFailure)
        for (mode in -3..-1) {
            val raw = Fuji.value(5, ints(mode))!!
            assertTrue(Fuji.isAutoIso(raw))
            assertNull(Fuji.iso(raw))
            assertArrayEquals(ints(mode), Fuji.encode(5, raw))
        }
        assertEquals(51200, Fuji.iso(51200))
        assertFalse(Fuji.isAutoIso(51200))
        assertNull(Fuji.iso(0xffff))
        assertNull(Fuji.iso(0))
    }

    private val iso = shorts(0x500f, 5) + byteArrayOf(1) + ints(-1, 800) +
        byteArrayOf(2) + shorts(5) + ints(160, 800, -1, -2, -3)
    private val priority = shorts(0xd207, 4) + byteArrayOf(1) + shorts(1, 2) +
        byteArrayOf(1) + shorts(1, 2, 1)

    @Test fun descriptorsAcceptScalarRangeAndEnumerationOnlyWhenComplete() {
        val desc = checkNotNull(Fuji.propDesc(iso))
        assertEquals(0x500f, desc.code)
        assertFalse(desc.readOnly)
        assertEquals(800, Fuji.value(desc.dataType, desc.currentRaw))
        assertEquals(listOf(160, 800, -1, -2, -3), desc.enumValues.map { Fuji.value(desc.dataType, it) })
        val range = checkNotNull(Fuji.propDesc(priority))
        assertArrayEquals(shorts(1), range.rangeMin)
        assertArrayEquals(shorts(2), range.rangeMax)
        assertArrayEquals(shorts(1), range.rangeStep)
        val fixed = shorts(0xd209, 4) + byteArrayOf(0) + shorts(0, 2) + byteArrayOf(0)
        assertTrue(Fuji.propDesc(fixed)!!.readOnly)
        assertNull(Fuji.propDesc(iso.copyOf().apply { this[14] = -1; this[15] = -1 }))
        assertNull(Fuji.propDesc(fixed.copyOf().apply { this[9] = 3 }))
        for (sample in listOf(iso, priority, fixed)) {
            for (cut in sample.indices) assertNull("length=$cut", Fuji.propDesc(sample.copyOf(cut)))
        }
    }

    @Test fun extendedCapabilityTableHandlesBothLengthConventionsAndRejectsTruncation() {
        for (header in listOf(0, 4)) {
            val data = ints(2, priority.size + header) + priority + ints(iso.size + header) + iso
            assertEquals(setOf(0xd207, 0x500f), Fuji.extendedProps(data))
            for (cut in data.indices) assertTrue("length=$cut", Fuji.extendedProps(data.copyOf(cut)).isEmpty())
        }
        assertTrue(Fuji.extendedProps(ints(1, Int.MIN_VALUE) + iso).isEmpty())
        assertTrue(Fuji.extendedProps(ints(Int.MAX_VALUE, priority.size) + priority).isEmpty())
    }

    @Test fun invalidHandleListsMustNotLookLikeAnEmptyCard() {
        val preview = 0x80000001.toInt()
        assertEquals(listOf(7, preview, 9), Fuji.handles(ints(5, 7, 0, preview, -1, 9)))
        assertEquals(emptyList<Int>(), Fuji.handles(ints(0)))
        for (invalid in listOf(ints(1), ints(-1), ints(0, 9), ints(Int.MAX_VALUE), ints(2, 1))) {
            assertNull(Fuji.handles(invalid))
        }
    }

    private fun info(name: String, format: Int, size: Int = 123): ByteArray {
        val text = "$name\u0000".toByteArray(Charsets.UTF_16LE)
        return ByteBuffer.allocate(53 + text.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(4, format.toShort())
            putInt(8, size)
            position(52)
            put((text.size / 2).toByte())
            put(text)
        }.array()
    }

    @Test fun jpegReadsExcludeRawHeifFoldersAndInvalidSizes() {
        val jpeg = info("DSCF0001.JPG", 0x3801)
        assertEquals(123, Fuji.jpegSize(jpeg))
        assertEquals(123, Fuji.jpegSize(info("a.jpeg", 0x3000)))
        assertFalse(Fuji.isRaf(jpeg))
        assertTrue(Fuji.isRaf(info("photo.RAF", 0x3000)))
        assertTrue(Fuji.isRaf(info("", 0xb103)))
        assertNull(Fuji.jpegSize(info("photo.RAF", 0x3801)))
        assertNull(Fuji.jpegSize(info("photo.JPG", 0xb103)))
        assertNull(Fuji.jpegSize(info("photo.HIF", 0x3801)))
        assertNull(Fuji.jpegSize(info("photo.JPG", 0x3001)))
        assertNull(Fuji.jpegSize(info("photo.JPG", 0x3801, -1)))
        assertNull(Fuji.jpegSize(info("photo.JPG", 0x3801, 32 * 1024 * 1024)))
        assertTrue(Fuji.oversizedJpeg(info("photo.JPG", 0x3801, 32 * 1024 * 1024)))
        assertFalse(Fuji.oversizedJpeg(info("photo.RAF", 0xb103, 64 * 1024 * 1024)))
        for (cut in jpeg.indices) assertNull(Fuji.jpegSize(jpeg.copyOf(cut)))
    }

    @Test fun fullTransferRequiresBothMarkersAndDeclaredSize() {
        val image = byteArrayOf(-1, -40, -1, -32, 1, 2, 3, 4, -1, -39)
        assertSame(image, Fuji.jpeg(image, image.size))
        assertNull(Fuji.jpeg(image, image.size + 1))
        assertNull(Fuji.jpeg(image, -1))
        assertNull(Fuji.jpeg(image.copyOf().apply { this[1] = -1 }, image.size))
        assertNull(Fuji.jpeg(image.copyOf().apply { this[lastIndex] = 0 }, image.size))
        assertNull(Fuji.jpeg(byteArrayOf(), 0))
    }
}
