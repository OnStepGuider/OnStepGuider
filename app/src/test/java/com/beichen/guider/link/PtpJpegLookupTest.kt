package com.beichen.guider.link

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PtpJpegLookupTest {
    private val jpeg = byteArrayOf(-1, -40, -1, -39)
    private val memory = 0xFFFF0001.toInt()

    @Test fun onlyNikonMemoryObjectAddedCanOmitTheHandle() {
        val events = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(4)
            .putShort(PtpCameraLink.EV_OBJECT_ADDED.toShort()).putInt(0)
            .putShort(PtpCameraLink.EV_CAPTURE_COMPLETE.toShort()).putInt(21)
            .putShort(PtpCameraLink.EV_NIKON_CAPTURE_COMPLETE_SDRAM.toShort()).putInt(22)
            .putShort(PtpCameraLink.EV_NIKON_OBJECT_ADDED_SDRAM.toShort()).putInt(0)
        val batch = PtpCameraLink.parseNikonEvents(events.array())
        assertTrue(batch.captureCompleted)
        assertEquals(listOf(memory), batch.objectHandles)
        val lookup = PtpJpegLookup(setOf(memory))
        assertNull(lookup.find(emptyList(), { listOf(memory) }, { null }, { error("stale") }))
        assertArrayEquals(jpeg, lookup.find(batch.objectHandles, { null }, { null }, { jpeg }))
    }

    @Test fun retriesLateFileAndTransientReadWithoutUsingAnOldPicture() {
        val lookup = PtpJpegLookup(setOf(100))
        assertNull(lookup.find(emptyList(), { listOf(100) }, { null }, { error("stale") }))
        assertNull(lookup.find(emptyList(), { listOf(100, 101) }, { null }, { assertEquals(101, it); null }))
        assertTrue(lookup.failure().contains("读取原片"))
        assertArrayEquals(jpeg, lookup.find(emptyList(), { null }, { null }, { assertEquals(101, it); jpeg }))
    }

    @Test fun failedBaselineRequiresNewEvent() {
        val lookup = PtpJpegLookup(null)
        assertNull(lookup.find(emptyList(), { listOf(100) }, { null }, { error("unknown age") }))
        assertTrue(lookup.failure().contains("文件列表"))
        assertArrayEquals(jpeg, lookup.find(listOf(memory), { null }, { null }, { jpeg }))
    }

    @Test fun rawThenJpegAtSameMemoryHandle() {
        val lookup = PtpJpegLookup(emptySet())
        val name = "DSC_0001.NEF\u0000"
        val rawInfo = ByteArray(53) + name.toByteArray(Charsets.UTF_16LE)
        rawInfo[52] = name.length.toByte()
        assertNull(lookup.find(listOf(memory), { null }, { rawInfo }, { error("read NEF") }))
        assertTrue(lookup.failure().contains("非 JPEG"))
        assertNull(lookup.find(emptyList(), { listOf(memory) }, { null }, { error("retry NEF") }))
        assertArrayEquals(jpeg, lookup.find(listOf(memory), { null }, { null }, { jpeg }))
    }

    @Test fun sdramFallbackHandleIsProbedWhenNoEventArrives() {
        // 尼康 SDRAM 拍摄后若 0xC101 事件丢失/未到达，仍应按 libgphoto2 默认句柄 0xFFFF0001 探测并取回
        val lookup = PtpJpegLookup(setOf(100), sdramFallback = memory)
        assertArrayEquals(jpeg, lookup.find(emptyList(), { listOf(100) }, { null }, {
            assertEquals(memory, it); jpeg
        }))
    }

    @Test fun sdramFallbackDoesNotHideNewCardFile() {
        val lookup = PtpJpegLookup(setOf(100), sdramFallback = memory)
        assertArrayEquals(jpeg, lookup.find(emptyList(), { listOf(100, 101) }, { null }, {
            assertEquals(101, it); jpeg
        }))
    }

    @Test fun ignoresEmbeddedJpegAndStillFindsNewCardFile() {
        val lookup = PtpJpegLookup(setOf(100))
        assertNull(lookup.find(listOf(memory), { null }, { null }, { byteArrayOf(73, 73, 42, 0) + jpeg }))
        assertTrue(lookup.failure().contains("非 JPEG"))
        assertArrayEquals(jpeg, lookup.find(emptyList(), { listOf(100, 101) }, { null }, { assertEquals(101, it); jpeg }))
    }
}
