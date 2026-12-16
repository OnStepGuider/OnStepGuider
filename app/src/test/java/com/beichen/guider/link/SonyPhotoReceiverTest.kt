package com.beichen.guider.link

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class SonyPhotoReceiverTest {
    @Test fun rawLargerThanStandardContainerStreamsWithoutHoldingWholeImage() {
        val size = 48 * 1024 * 1024
        var written = 0
        val out = object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        val packet = ByteArray(8192)
        val rest = streamSonyObject(ByteArray(12), size + 12, size, out) { packet }
        assertEquals(size, written)
        assertEquals(0, rest!!.size)
    }

    @Test fun preservesResponseInLastPacketAndRejectsTruncation() {
        val out = ByteArrayOutputStream()
        val head = ByteArray(12) + byteArrayOf(1,2)
        val rest = streamSonyObject(head, 16, 4, out) { byteArrayOf(3,4,5,6) }
        assertArrayEquals(byteArrayOf(1,2,3,4), out.toByteArray())
        assertArrayEquals(byteArrayOf(5,6), rest)
        assertNull(streamSonyObject(head, 16, 5, out) { null })
        assertNull(streamSonyObject(head, 16, 4, out) { null })
        assertNull(streamSonyObject(head, 16, 4, out) { ByteArray(0) })
    }

    @Test fun usesOnlyWhitelistedExtensionAndBoundedSize() {
        val name = "../DSC001.ARW\u0000"
        val bytes = ByteBuffer.allocate(53 + 2 * name.length).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(4, 0x3801).putInt(8, 45000000)
        bytes.position(52)
        bytes.put(name.length.toByte()).put(name.toByteArray(Charsets.UTF_16LE))
        assertEquals(SonyObject(45000000, "arw"), SonyObject.parse(bytes.array()))
        assertNull(SonyObject.parse(bytes.array().copyOf(56)))
        assertNull(SonyObject.parse(bytes.putInt(8, Int.MAX_VALUE).array()))
    }
}
