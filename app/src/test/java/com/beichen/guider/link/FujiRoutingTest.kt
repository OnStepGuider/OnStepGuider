package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.DeviceInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class FujiRoutingTest {
    @Test fun usbIdentityPrecedesGenericOrConflictingPtpInfo() {
        val fuji = DeviceInfo(manufacturer = "Fujifilm Corporation", model = "X-T5")
        assertTrue(Ptp.useFujiProtocol(0x04cb, null))
        assertTrue(Ptp.useFujiProtocol(0, fuji))
        assertTrue(Ptp.useFujiProtocol(0, DeviceInfo(model = "FUJIFILM GFX100 II")))
        assertTrue(Ptp.useFujiProtocol(0, DeviceInfo(vendorExtensionId = 14)))
        assertFalse(Ptp.useFujiProtocol(0, DeviceInfo()))
        assertFalse(Ptp.useFujiProtocol(0, DeviceInfo(model = "X-T5")))
        for (vid in listOf(Ptp.VID_CANON, Ptp.VID_NIKON, Ptp.VID_SONY)) {
            assertFalse(Ptp.useFujiProtocol(vid, fuji))
        }
        val r10 = DeviceInfo(manufacturer = "Canon Inc.", model = "Canon EOS R10", vendorExtensionId = 11)
        assertTrue(r10.isCanon)
        assertFalse(Ptp.useFujiProtocol(0, r10))
        assertFalse(fuji.isNikon)
        assertFalse(fuji.isSony)
        assertFalse(fuji.isCanon)
    }

    @Test fun deviceInfoRetainsDeclaredControlsAndPreviewNeedsAllOperations() {
        val bytes = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        fun ids(vararg values: Int) {
            bytes.putInt(values.size)
            values.forEach { bytes.putShort(it.toShort()) }
        }
        fun string(s: String) {
            bytes.put((s.length + 1).toByte()).put(s.toByteArray(Charsets.UTF_16LE)).putShort(0)
        }
        bytes.putShort(100).putInt(14).putShort(100).put(0).putShort(0)
        ids(0x1007, 0x1008, 0x1009, 0x100b, 0x1018, 0x101c, 0x902b)
        ids(0x4002)
        ids(0xd207, 0xd208, 0xd209, 0x500d, 0x500f)
        ids(0x3801)
        ids(0x3801, 0xb103)
        string("FUJIFILM")
        string("GFX100S")
        string("1.00")
        string("")
        val info = DeviceInfo.parse(bytes.array().copyOf(bytes.position()))
        assertEquals("GFX100S", info.model)
        assertEquals(setOf(0x4002), info.events)
        assertEquals(setOf(0xd207, 0xd208, 0xd209, 0x500d, 0x500f), info.properties)
        assertTrue(info.isFuji)
        assertTrue(info.supportLiveView)
        for (op in info.operations - 0x902b) assertFalse(info.copy(operations = info.operations - op).supportLiveView)
    }

    @Test fun releaseOnlyAllowsTheExactVirtualPreviewHandle() {
        val preview = 0x80000001.toInt()
        assertTrue(Ptp.allowFujiCommand(Ptp.OC_DELETE_OBJECT, intArrayOf(preview, 0)))
        for (args in listOf(intArrayOf(), intArrayOf(preview), intArrayOf(preview, 1),
            intArrayOf(0, 0), intArrayOf(-1, 0), intArrayOf(123, 0), intArrayOf(preview, 0, 0))) {
            assertFalse(Ptp.allowFujiCommand(Ptp.OC_DELETE_OBJECT, args))
        }
        assertTrue(Ptp.allowFujiCommand(Ptp.OC_GET_OBJECT, intArrayOf(123)))
    }

    @Test fun fragmentedObjectKeepsNextPtpResponseIntact() {
        val jpeg = ByteArray(512 * 1024 + 13) { it.toByte() }
        val response = byteArrayOf(12, 0, 0, 0, 3, 0, 1, 32, 45, 0, 0, 0)
        val data = ByteArray(12) + jpeg + response
        for (packetSize in listOf(12, 512, 16384, data.size)) {
            var offset = packetSize
            val (payload, tail) = Ptp.readPayload(data.copyOf(packetSize), jpeg.size + 12) {
                val end = minOf(offset + 16384, data.size)
                data.copyOfRange(offset, end).also { offset = end }
            }!!
            assertArrayEquals(jpeg, payload)
            assertArrayEquals(response, tail + data.copyOfRange(offset, data.size))
        }
        val empty = Ptp.readPayload(ByteArray(12) + response, 12) { error("no more data") }!!
        assertEquals(0, empty.first.size)
        assertArrayEquals(response, empty.second)
    }

    @Test fun partialAndOversizeObjectsCannotBecomeImages() {
        val head = ByteArray(12)
        assertNull(Ptp.readPayload(head, 32 * 1024 * 1024 + 1) { error("oversize") })
        assertNull(Ptp.readPayload(head, 11) { error("short header") })
        assertNull(Ptp.readPayload(head, 1024) { null })
        var reads = 0
        assertNull(Ptp.readPayload(head, 1024) { reads++; byteArrayOf() })
        assertEquals(4, reads)
    }
}
