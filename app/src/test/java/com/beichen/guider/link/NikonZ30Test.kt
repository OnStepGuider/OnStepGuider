package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.DeviceInfo
import com.beichen.guider.link.PtpCameraLink.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class NikonZ30Test {
    @Test fun usbIdentityIsExactAndDoesNotRequireProductStrings() {
        assertTrue(NikonZ30.matches(0x04b0, 0x0452))
        assertFalse(NikonZ30.matches(0x04b0, 0x0453))
        assertFalse(NikonZ30.matches(0x04a9, 0x0452))
        assertFalse(NikonZ30.matches(0x1a86, 0x0452))
    }

    @Test fun compositeInterfacePrefersStillImageAndExcludesNonCameraPipes() {
        val vendor = NikonZ30.interfaceRank(255, 1, 1, true)
        assertTrue(vendor > NikonZ30.interfaceRank(255, 1, 1, false))
        assertTrue(NikonZ30.interfaceRank(6, 1, 1, false) > vendor)
        for (cls in listOf(1, 2, 3, 7, 8, 9, 10, 14)) {
            assertEquals(0, NikonZ30.interfaceRank(cls, 1, 1, true))
        }
    }

    @Test fun nikonExtensionIdentifiesCameraWhenManufacturerIsEmpty() {
        val info = DeviceInfo(vendorExtensionId = 0x0a, operations = setOf(Ptp.OC_NIKON_START_LIVE_VIEW))
        assertTrue(info.isNikon)
        assertTrue(info.supportLiveView)
    }

    @Test fun microsoftMtpDoesNotByItselfIdentifyANikon() {
        assertFalse(DeviceInfo(vendorExtensionId = 6, manufacturer = "Android").isNikon)
        assertTrue(DeviceInfo(vendorExtensionId = 6, model = "NIKON Z 30").isNikon)
        assertTrue(DeviceInfo(vendorExtensionId = 6, manufacturer = "Nikon Corporation", model = "D610").isNikon)
    }

    @Test fun existingSessionMayOmitItsNumber() {
        assertEquals(1, NikonZ30.sessionId(response(Ptp.RC_OK), 1))
        assertEquals(2, NikonZ30.sessionId(response(0x201e), 2))
        assertEquals(7, NikonZ30.sessionId(Response(0x201e, intArrayOf(7), null), 1))
        assertEquals(0, NikonZ30.sessionId(response(0x2019), 1))
    }

    @Test fun warmupRetriesOnlyReadDeviceInfoAndKeepsReportedCapabilities() {
        val frames = ArrayDeque(listOf(response(0x2019), response(0xa004), info("Nikon", "NIKON Z 30")))
        var pauses = 0
        val camera = requireNotNull(NikonZ30.identify({ frames.removeFirst() }, { pauses++ }))
        assertEquals(2, pauses)
        assertTrue(frames.isEmpty())
        assertEquals("NIKON Z 30", camera.model)
        assertTrue(camera.isNikon && camera.supportLiveView)
        assertFalse(camera.supportNikonBulbTerminate)
    }

    @Test fun blankMtpStringsCanUseKnownUsbIdentity() {
        val camera = requireNotNull(NikonZ30.identify({ info("", "") }, { fail() }))
        assertEquals(6L, camera.vendorExtensionId)
        assertEquals("Z 30", camera.model)
        assertTrue(camera.isNikon)
    }

    @Test fun busyIsBoundedAndSessionErrorsCannotMasqueradeAsConnected() {
        var attempts = 0
        assertNull(NikonZ30.identify({ attempts++; response(0x2019) }, {}))
        assertEquals(3, attempts)
        for (r in listOf(response(0x2003), response(0x200f), response(Ptp.RC_LOCAL_IO),
            response(Ptp.RC_OK), response(Ptp.RC_OK, byteArrayOf(1, 2)), info("Sony", "ILCE"))) {
            assertNull(NikonZ30.identify({ r }, { fail("unexpected retry") }))
        }
    }

    @Test fun truncatedOperationListIsNotProofOfACamera() {
        val partial = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(100).putInt(10).putShort(100).put(0).putShort(0)
            .putInt(100).putShort(0x1001).array()
        assertNull(NikonZ30.identify({ response(Ptp.RC_OK, partial) }, { fail() }))
    }

    private fun response(code: Int, data: ByteArray? = null) = Response(code, intArrayOf(), data)

    /** 合成标准 PTP DeviceInfo，故意不声明 B 门终止命令。 */
    private fun info(brand: String, model: String): Response {
        val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        fun string(s: String) {
            if (s.isEmpty()) b.put(0) else {
                b.put((s.length + 1).toByte())
                b.put(s.toByteArray(Charsets.UTF_16LE)).putShort(0)
            }
        }
        b.putShort(100).putInt(6).putShort(100)
        string("microsoft.com: 1.0;")
        b.putShort(0).putInt(3).putShort(0x1001).putShort(0x1002).putShort(0x9201.toShort())
        repeat(4) { b.putInt(0) }
        string(brand)
        string(model)
        string("1.20")
        string("")
        return response(Ptp.RC_OK, b.array().copyOf(b.position()))
    }
}
