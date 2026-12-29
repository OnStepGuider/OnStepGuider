package com.beichen.guider.link

import com.beichen.guider.link.CanonEosCodec as Eos
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** 合成协议帧。每个长度字段包括记录头的 8 字节。 */
class CanonEosCodecTest {
    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(4 * values.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putInt(it) }
        }.array()

    private fun record(type: Int, data: ByteArray) = ints(8 + data.size, type) + data
    private val end = ints(8, 0)

    @Test fun exposureStepsAndBulbAreDifferentModes() {
        assertTrue(Eos.isBulb(4))
        assertTrue(Eos.isBulb(0x0c))
        assertFalse(Eos.isBulb(null))
        assertNull(Eos.seconds(0x0c))
        for ((code, sec) in mapOf(
            0x10 to 30.0, 0x14 to 20.0, 0x15 to 20.0, 0x18 to 15.0, 0x23 to 6.0, 0x28 to 4.0,
            0x30 to 2.0, 0x38 to 1.0, 0x43 to .4, 0x4d to 1.0 / 6, 0x70 to 1.0 / 125,
            0xa0 to 1.0 / 8000, 0xb0 to 1.0 / 32000,
        )) {
            assertEquals(sec, Eos.seconds(code)!!, 1e-10)
            assertEquals(code, Eos.shutterCode(sec, listOf(0, Eos.BULB, code)))
        }
        assertNull(Eos.seconds(0x39))
        assertNull(Eos.seconds(0xa4))
        assertNull(Eos.shutterCode(180.0, listOf(Eos.BULB, 0x10)))
        assertNull(Eos.shutterCode(1.0, listOf(0x30, 0x40)))
        assertNull(Eos.shutterCode(Double.NaN, listOf(0x10)))
        assertNull(Eos.shutterCode(1.0, emptyList()))
    }

    @Test fun manualIsoOnlyUsesStepsReportedByTheBody() {
        assertNull(Eos.iso(0))
        assertNull(Eos.iso(1))
        assertNull(Eos.iso(0xffff))
        assertNull(Eos.iso(0x49))
        for ((code, iso) in mapOf(0x48 to 100, 0x4d to 160, 0x65 to 1250, 0x70 to 3200, 0x98 to 102400)) {
            assertEquals(iso, Eos.iso(code))
            assertEquals(code, Eos.isoCode(iso, listOf(1, code)))
        }
        assertNull(Eos.isoCode(3200, listOf(0, 0x48, 0x68)))
        assertNull(Eos.isoCode(100, emptyList()))
    }

    @Test fun setPropertyIncludesLengthAndLittleEndianCode() {
        assertArrayEquals(byteArrayOf(12, 0, 0, 0, 2, 0xd1.toByte(), 0, 0, 0x30, 0, 0, 0),
            Eos.propertyPayload(0xd102, 0x30))
        assertArrayEquals(ints(12, 0xd11c, 0x12345678), Eos.propertyPayload(0xd11c, 0x12345678))
    }

    @Test fun propertyChangesPreserveOrderAndClearStaleChoices() {
        val list = record(0xc189, ints(0xd102) + byteArrayOf(0x30, 0)) +
            record(0xc18a, ints(0xd102, 3, 3, 0xc, 0x10, 0x20)) +
            record(0xc189, ints(0xd103, 0x48)) +
            record(0xc189, ints(0xd11c, 0x12345678)) +
            record(0xc18a, ints(0xd120, 3, 1, 2, 3, 4)) + // 结构化照片格式不按标量解析
            record(0xc18a, ints(0xd102, 3, 0)) +
            record(0xc1ff, byteArrayOf(1)) + record(0xc18b, ints(1)) +
            record(0xc189, ints(0xd1c4, 7)) + ints(8, 0x400e) + end
        assertEquals(listOf(Eos.Property(0xd102, 0x30), Eos.Options(0xd102, listOf(0xc, 0x10, 0x20)),
            Eos.Property(0xd103, 0x48), Eos.Property(0xd11c, 0x12345678), Eos.Options(0xd102, emptyList()),
            Eos.State(1), Eos.CaptureError(7), Eos.Lost), Eos.parseEvents(list))
        assertTrue(Eos.parseEvents(end)!!.isEmpty())
    }

    @Test fun cameraDialChangesUseReportedLayoutAndMask() {
        val old = record(0xc1a5, ints(25, 15) + byteArrayOf(1, 2, 1, 0, 0, 0, 0, 0x30) +
            ByteArray(5) + byteArrayOf(1, 0, 0, 0x58))
        assertTrue(Eos.parseEvents(old)!!.isEmpty())
        assertEquals(listOf(Eos.Property(0xd102, 0x30), Eos.Property(0xd103, 0x58)),
            Eos.parseEvents(old, 7))
        val recent = record(0xc189, ints(0xd199, 20)) + record(0xc1a5, ints(28, 10) +
            ByteArray(7) + byteArrayOf(0x20, 0, 0, 1, 0, 0x48, 0, 0, 0))
        assertEquals(listOf(Eos.Property(0xd199, 20), Eos.Property(0xd102, 0x20), Eos.Property(0xd103, 0x48)),
            Eos.parseEvents(recent))
    }

    @Test fun onCardObjectsAndTransferRequestsAreNotInterchangeable() {
        val name = "IMG_1234.JPG".toByteArray()
        val card = record(0xc181, ints(-3, 1, 0x3801, 0, 0, -10, 7, 0) + name)
        val card64 = record(0xc1a7, ints(9, 1, 0x3801, 0, 0, 5, 1, 7, 0) + name + byteArrayOf(0))
        val ram = record(0xc186, ints(3, 0xb108, 0, 8192, 0) + "NEW.CR3".toByteArray())
        val ram64 = record(0xc1a9, ints(4, 0x3801, 0, 1234, 0) + name)
        assertEquals(listOf(
            Eos.ObjectAdded(-3, 0x3801, 4294967286L, "IMG_1234.JPG"),
            Eos.ObjectAdded(9, 0x3801, 4294967301L, "IMG_1234.JPG"),
            Eos.Transfer(3, 0xb108, 8192, "NEW.CR3"), Eos.Transfer(4, 0x3801, 1234, "IMG_1234.JPG"),
        ), Eos.parseEvents(card + card64 + ram + ram64 + end))
    }

    @Test fun longFilenameIsBoundedByTheRecord() {
        val filename = "星空.JPG\u0000"
        val meta = ints(4, 1, 0x3801, 0, 0, 2345, 0, 7, 8, 9) + filename.length.toByte()
        val data = meta + filename.toByteArray(Charsets.UTF_16LE)
        assertEquals(listOf(Eos.ObjectAdded(4, 0x3801, 2345, "星空.JPG")), Eos.parseEvents(record(0xc1b6, data)))
        assertNull(Eos.parseEvents(record(0xc1b6, data.copyOf(data.size - 1)) + end))
        val request = record(0xc1b8, ints(7, 0x3801, 0, 456, 0, 0, 0, 0))
        assertEquals(listOf(Eos.Transfer(7, 0x3801, 456, "")), Eos.parseEvents(request))
    }

    @Test fun malformedBatchDoesNotLeakPartialState() {
        val prefix = record(0xc189, ints(0xd102, 0x38))
        for (bad in listOf(
            ints(0, 0), ints(7, 0xc18b), ints(-1, 0xc18a), ints(Int.MAX_VALUE, 0),
            record(0xc18a, ints(0xd102, 3, 2, 0x10)), record(0xc18a, ints(0xd103, 3, Int.MAX_VALUE)),
            record(0xc189, ints(0xd102)), ints(8, 0xc18b), record(0xc186, ByteArray(19)),
            record(0xc181, ByteArray(32)), end + byteArrayOf(0),
        )) assertNull(Eos.parseEvents(prefix + bad + end))
    }

    @Test fun viewfinderOnlyReturnsOneCompleteJpegSegment() {
        val jpg = byteArrayOf(-1, -40, 1, -1, -40, 2, -1, -39, 3, 4, -1, -39)
        val metadata = record(17, jpg)
        for (type in listOf(1, 9, 11)) {
            val preview = metadata + record(type, jpg + byteArrayOf(0, 0)) + record(5, ints(123))
            assertArrayEquals(jpg, Eos.previewJpeg(preview))
            assertNull(Eos.previewJpeg(preview + ints(7, 0)))
        }
        assertNull(Eos.previewJpeg(metadata))
        assertNull(Eos.previewJpeg(record(1, jpg.copyOf(10)) + record(11, byteArrayOf(-1, -39))))
    }
}
