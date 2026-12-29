package com.beichen.guider.link

import com.beichen.guider.link.CanonCard.Photo
import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class CanonCardTest {
    private val jpeg = byteArrayOf(-1, -40, 1, 2, 3, -1, -39)
    private val photo = Photo(42, 0x3801, jpeg.size.toLong(), "IMG.JPG")
    private val readOps = setOf(Ptp.OC_GET_PARTIAL_OBJECT, Ptp.OC_GET_OBJECT)

    @Test fun objectInfoUsesUtf16AndUnsignedSizeAndBoundsChecks() {
        val name = "星野.JPG\u0000"
        val info = ByteBuffer.allocate(53 + name.length * 2).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(4, 0x3801).putInt(8, -3).put(52, name.length.toByte()).array()
        name.toByteArray(Charsets.UTF_16LE).copyInto(info, 53)
        var payload = info
        val card = CanonCard(setOf(Ptp.OC_GET_OBJECT_INFO)) { op, args ->
            assertEquals(Ptp.OC_GET_OBJECT_INFO, op)
            assertArrayEquals(intArrayOf(42), args)
            Response(Ptp.RC_OK, intArrayOf(), payload)
        }
        assertEquals(Photo(42, 0x3801, 4294967293L, "星野.JPG"), card.info(42))
        payload = info.copyOf(info.size - 1)
        assertNull(card.info(42))
        payload = info.copyOf(52)
        assertNull(card.info(42))
    }

    @Test fun implausibleHighWordIsVerifiedAgainstSameObjectBeforeReading() {
        val size = jpeg.size
        val info = ByteBuffer.allocate(53).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(4, 0x3801).putInt(8, size).array()
        val card = CanonCard(setOf(Ptp.OC_GET_OBJECT_INFO, Ptp.OC_GET_OBJECT)) { op, args ->
            assertArrayEquals(intArrayOf(42), args)
            Response(Ptp.RC_OK, intArrayOf(), if (op == Ptp.OC_GET_OBJECT_INFO) info else jpeg)
        }
        val event = photo.copy(size = 0x100000000L + size)
        assertArrayEquals(jpeg, card.jpeg(event) { true })
        info[4] = 1
        info[5] = 0x30
        assertNull(card.jpeg(event) { true })
    }

    @Test fun chunkedTransferAdvancesByActualByteCount() {
        val large = jpeg.copyOf(1024 * 1024 + 200)
        jpeg.copyInto(large, large.size - jpeg.size)
        val requests = mutableListOf<List<Int>>()
        val card = CanonCard(readOps) { op, args ->
            assertEquals(Ptp.OC_GET_PARTIAL_OBJECT, op)
            requests += args.toList()
            val size = if (requests.size == 1) 55 else args[2]
            Response(Ptp.RC_OK, intArrayOf(size), large.copyOfRange(args[1], args[1] + size))
        }
        assertArrayEquals(large, card.jpeg(photo.copy(size = large.size.toLong())) { true })
        assertEquals(listOf(
            listOf(42, 0, 1048576), listOf(42, 55, 1048576), listOf(42, 1048631, 145)
        ), requests)
    }

    @Test fun onlyAnUnsupportedFirstChunkPermitsWholeObjectFallback() {
        val calls = mutableListOf<Int>()
        val card = CanonCard(readOps) { op, args ->
            calls += op
            assertEquals(42, args[0])
            if (op == Ptp.OC_GET_PARTIAL_OBJECT)
                Response(Ptp.RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null)
            else Response(Ptp.RC_OK, intArrayOf(), jpeg)
        }
        assertArrayEquals(jpeg, card.jpeg(photo) { true })
        assertEquals(listOf(Ptp.OC_GET_PARTIAL_OBJECT, Ptp.OC_GET_OBJECT), calls)
    }

    @Test fun interruptedOrInconsistentTransferNeverFallsBackOrReturnsPartialData() {
        for (failure in listOf(
            Response(Ptp.RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null),
            Response(Ptp.RC_LOCAL_IO, intArrayOf(), null),
            Response(Ptp.RC_OK, intArrayOf(), byteArrayOf()),
            Response(Ptp.RC_OK, intArrayOf(4), jpeg.copyOfRange(2, jpeg.size)),
            Response(Ptp.RC_OK, intArrayOf(), jpeg),
            Response(Ptp.RC_OK, intArrayOf(), ByteArray(jpeg.size - 2))
        )) {
            var calls = 0
            val card = CanonCard(readOps) { op, _ ->
                assertEquals(Ptp.OC_GET_PARTIAL_OBJECT, op)
                if (++calls == 1) Response(Ptp.RC_OK, intArrayOf(2), jpeg.copyOf(2)) else failure
            }
            assertNull(card.jpeg(photo) { true })
            assertEquals(2, calls)
        }
    }

    @Test fun cancelledAfterReadDiscardsEvenACompleteImage() {
        var active = true
        val card = CanonCard(readOps) { _, _ ->
            active = false
            Response(Ptp.RC_OK, intArrayOf(), jpeg)
        }
        assertNull(card.jpeg(photo) { active })
        assertFalse(active)
    }

    @Test fun invalidHandlesRawFilesFoldersAndOversizedPhotosAreNotRead() {
        val card = CanonCard(readOps) { _, _ -> error("Unexpected read") }
        for (invalid in listOf(
            photo.copy(handle = -1), photo.copy(handle = 0), photo.copy(format = 0x3001),
            photo.copy(name = "IMG.CR3"), photo.copy(size = 32L * 1024 * 1024),
            photo.copy(size = 0), photo.copy(size = 3)
        )) assertNull(card.jpeg(invalid) { true })
        assertNull(card.jpeg(photo) { false })
    }
}
