package com.beichen.guider.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PtpCameraProtocolTest {

    @Test
    fun recordingMediaEncodesAsSingleByteUint8() {
        val sdCard = PtpCameraLink.encodePropValue(PtpCameraLink.DT_UINT8, 0)
        val sdram = PtpCameraLink.encodePropValue(PtpCameraLink.DT_UINT8, 1)
        assertEquals(1, sdCard.size)
        assertEquals(1, sdram.size)
        assertEquals(0, sdCard[0].toInt())
        assertEquals(1, sdram[0].toInt())
    }

    @Test
    fun nikonShutterRoundTripSupportsShortAndLongExposures() {
        val cases = listOf(
            0.000125 to "1/8000s",
            0.004 to "1/250s",
            1.0 to "1s",
            1.3 to "1.3s",
            5.0 to "5s",
            15.0 to "15s",
            30.0 to "30s",
        )
        for ((sec, expectedLabel) in cases) {
            val raw = PtpCameraLink.secondsToNikonShutterRaw(sec)
            val decoded = PtpCameraLink.shutterRawToSec(raw)
            assertEquals("round-trip failed for $sec", sec, decoded, sec * 0.02 + 1e-6)
            val label = PtpCameraLink.nikonShutterText(PtpCameraLink.uint32(raw))
            assertEquals("label mismatch for $sec", expectedLabel, label)
        }
    }

    @Test
    fun standardPtpExposureTimeUsesTenthMillisecondUnits() {
        assertEquals(10000, PtpCameraLink.secondsToPtpShutterRaw(1.0))
        assertEquals(50000, PtpCameraLink.secondsToPtpShutterRaw(5.0))
        assertEquals(100, PtpCameraLink.secondsToPtpShutterRaw(0.01))

        assertEquals("1s", PtpCameraLink.exposureText(PtpCameraLink.uint32(10000), PtpCameraLink.DT_UINT32))
        assertEquals("5s", PtpCameraLink.exposureText(PtpCameraLink.uint32(50000), PtpCameraLink.DT_UINT32))
        assertEquals("1/100s", PtpCameraLink.exposureText(PtpCameraLink.uint32(100), PtpCameraLink.DT_UINT32))
    }

    @Test
    fun fnumberAndBatteryDecodeStandardPtpWidths() {
        // PTP standard 0x5007 FNumber = UINT16 (f * 100)
        assertEquals("f/2.8", PtpCameraLink.fnumberText(PtpCameraLink.uint16(280)))
        assertEquals("f/5.6", PtpCameraLink.fnumberText(PtpCameraLink.uint16(560)))
        // Legacy 4-byte 16.16 fixed point fallback
        val fixed28 = (28L * 65536 / 10).toInt()
        assertEquals("f/2.8", PtpCameraLink.fnumberText(PtpCameraLink.uint32(fixed28)))

        // PTP standard 0x5001 BatteryLevel = 1-byte UINT8
        assertEquals(85, PtpCameraLink.batteryPercent(byteArrayOf(85)))
        assertEquals(100, PtpCameraLink.batteryPercent(byteArrayOf(100)))
        assertEquals(42, PtpCameraLink.batteryPercent(PtpCameraLink.uint16(42)))
    }

    @Test
    fun nikonEventParserSeparatesObjectHandlesFromCaptureComplete() {
        // 3 events: CaptureComplete(0x400D, tid=12), ObjectAdded(0x4002, handle=0x29110001),
        // NikonObjectAddedInSdram(0xC101, handle=0xFFFF0001)
        val bb = ByteBuffer.allocate(2 + 3 * 6).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(3)
        bb.putShort(PtpCameraLink.EV_CAPTURE_COMPLETE.toShort())
        bb.putInt(12)
        bb.putShort(PtpCameraLink.EV_OBJECT_ADDED.toShort())
        bb.putInt(0x29110001)
        bb.putShort(PtpCameraLink.EV_NIKON_OBJECT_ADDED_SDRAM.toShort())
        bb.putInt(0xFFFF0001.toInt())

        val batch = PtpCameraLink.parseNikonEvents(bb.array())
        assertTrue(batch.captureCompleted)
        // 0x400D's tid=12 must NOT pollute objectHandles!
        assertEquals(listOf(0x29110001, 0xFFFF0001.toInt()), batch.objectHandles)
    }

    @Test
    fun extractJpegDoesNotTruncateAtEmbeddedExifThumbnailEoi() {
        val payload = byteArrayOf(
            // Nikon live-view vendor header garbage
            0x01, 0x02, 0x03, 0x04,
            // Main JPEG SOI
            0xFF.toByte(), 0xD8.toByte(),
            // Embedded EXIF thumbnail SOI..EOI
            0xFF.toByte(), 0xE1.toByte(), 0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte(),
            // Main JPEG scan body + final EOI
            0x33, 0x44, 0x55, 0xFF.toByte(), 0xD9.toByte(),
            // Trailing padding
            0x00, 0x00,
        )
        val extracted = PtpCameraLink.extractJpegStatic(payload)
        assertNotNull(extracted)
        assertArrayEquals(payload.copyOfRange(4, 19), extracted)
    }

    @Test
    fun propDescParsesReadOnlyAndEnumerationFormFlag() {
        // PropCode=0xD10B, DataType=DT_UINT8(0x0002), GetSet=0x00 (ReadOnly),
        // Default=0, Current=0, FormFlag=0x02 (Enum), Count=2, Values=[0, 1]
        val bb = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(PtpCameraLink.DP_NIKON_RECORDING_MEDIA.toShort())
        bb.putShort(PtpCameraLink.DT_UINT8.toShort())
        bb.put(0x00) // ReadOnly
        bb.put(0x00) // Default
        bb.put(0x00) // Current
        bb.put(0x02) // Enumeration
        bb.putShort(2) // Count
        bb.put(0x00)
        bb.put(0x01)

        val desc = PtpCameraLink.parsePropDescStatic(bb.array())
        assertNotNull(desc)
        assertTrue(desc!!.readOnly)
        assertEquals(PtpCameraLink.DT_UINT8, desc.dataType)
        assertEquals(2, desc.enumValues.size)
        assertEquals(0, PtpCameraLink.decodePropValue(desc.dataType, desc.enumValues[0]))
        assertEquals(1, PtpCameraLink.decodePropValue(desc.dataType, desc.enumValues[1]))
    }

    @Test
    fun propDescParsesWritableRangeFormFlag() {
        val bb = ByteBuffer.allocate(2 + 2 + 1 + 4 + 4 + 1 + 4 * 3).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(PtpCameraLink.DPC_EXPOSURE_TIME.toShort())
        bb.putShort(PtpCameraLink.DT_UINT32.toShort())
        bb.put(0x01) // ReadWrite
        bb.putInt(10000) // Default 1s
        bb.putInt(50000) // Current 5s
        bb.put(0x01) // Range
        bb.putInt(1) // min
        bb.putInt(300000) // max 30s
        bb.putInt(1) // step

        val desc = PtpCameraLink.parsePropDescStatic(bb.array())
        assertNotNull(desc)
        assertFalse(desc!!.readOnly)
        assertEquals(1, PtpCameraLink.toUInt32(desc.rangeMin))
        assertEquals(300000, PtpCameraLink.toUInt32(desc.rangeMax))
    }

    @Test
    fun needsBulbModeTriggersAboveThirtySeconds() {
        assertFalse(PtpCameraLink.needsBulbMode(0.004))
        assertFalse(PtpCameraLink.needsBulbMode(15.0))
        assertFalse(PtpCameraLink.needsBulbMode(30.0))
        assertTrue(PtpCameraLink.needsBulbMode(30.5))
        assertTrue(PtpCameraLink.needsBulbMode(60.0))
        assertTrue(PtpCameraLink.needsBulbMode(300.0))
        assertTrue(PtpCameraLink.needsBulbMode(1800.0))
        // Custom body max (e.g. 60s)
        assertFalse(PtpCameraLink.needsBulbMode(60.0, maxTimedSec = 60.0))
        assertTrue(PtpCameraLink.needsBulbMode(61.0, maxTimedSec = 60.0))
    }

    @Test
    fun nikonAndStandardShutterDecodeBulbTimeAndX250() {
        val bulbRaw = PtpCameraLink.uint32(PtpCameraLink.NIKON_SHUTTER_BULB)
        val timeRaw = PtpCameraLink.uint32(PtpCameraLink.NIKON_SHUTTER_TIME)
        val x250Raw = PtpCameraLink.uint32(PtpCameraLink.NIKON_SHUTTER_X250)

        assertEquals("Bulb", PtpCameraLink.nikonShutterText(bulbRaw))
        assertEquals("Time", PtpCameraLink.nikonShutterText(timeRaw))
        assertEquals("X250", PtpCameraLink.nikonShutterText(x250Raw))
        assertEquals("Bulb", PtpCameraLink.exposureText(bulbRaw, PtpCameraLink.DT_UINT32))

        assertTrue(PtpCameraLink.isBulbShutterRaw(PtpCameraLink.NIKON_SHUTTER_BULB))
        assertFalse(PtpCameraLink.isBulbShutterRaw(PtpCameraLink.secondsToNikonShutterRaw(30.0)))
        assertEquals(0.0, PtpCameraLink.shutterRawToSec(PtpCameraLink.NIKON_SHUTTER_BULB), 1e-9)
        assertEquals(0.0, PtpCameraLink.shutterRawToSec(PtpCameraLink.NIKON_SHUTTER_TIME), 1e-9)
    }

    @Test
    fun propDescDetectsBulbInNikonShutterEnum() {
        // 0xD100 enum: [1s, 30s, Bulb(0xFFFFFFFF), Time(0xFFFFFFFD)]
        val vals = intArrayOf(
            PtpCameraLink.secondsToNikonShutterRaw(1.0),
            PtpCameraLink.secondsToNikonShutterRaw(30.0),
            PtpCameraLink.NIKON_SHUTTER_BULB,
            PtpCameraLink.NIKON_SHUTTER_TIME,
        )
        val bb = ByteBuffer.allocate(2 + 2 + 1 + 4 + 4 + 1 + 2 + vals.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(PtpCameraLink.DP_NIKON_SHUTTER.toShort())
        bb.putShort(PtpCameraLink.DT_UINT32.toShort())
        bb.put(0x01) // ReadWrite
        bb.putInt(vals[0])
        bb.putInt(vals[1])
        bb.put(0x02) // Enumeration
        bb.putShort(vals.size.toShort())
        vals.forEach { bb.putInt(it) }

        val desc = PtpCameraLink.parsePropDescStatic(bb.array())
        assertNotNull(desc)
        assertTrue(PtpCameraLink.hasBulbInPropDesc(desc))
    }

    @Test
    fun formatDurationClockFormatsMinutesAndHours() {
        assertEquals("00:00", PtpCameraLink.formatDurationClock(0.0))
        assertEquals("00:45", PtpCameraLink.formatDurationClock(45.2))
        assertEquals("02:00", PtpCameraLink.formatDurationClock(120.0))
        assertEquals("05:05", PtpCameraLink.formatDurationClock(305.0))
        assertEquals("1:00:00", PtpCameraLink.formatDurationClock(3600.0))
    }

    @Test
    fun sdramHandleAndNikonCaptureRetryClassification() {
        assertTrue(PtpCameraLink.isSdramHandle(0xFFFF0001.toInt()))
        assertTrue(PtpCameraLink.isSdramHandle(0xFFFF0002.toInt()))
        assertFalse(PtpCameraLink.isSdramHandle(0x29110001))
        assertFalse(PtpCameraLink.isSdramHandle(0x00010001))
        assertTrue(PtpCameraLink.isNikonCaptureRetryable(PtpCameraLink.RC_DEVICE_BUSY))
        assertTrue(PtpCameraLink.isNikonCaptureRetryable(PtpCameraLink.RC_NIKON_NOT_READY))
        assertTrue(PtpCameraLink.isNikonCaptureRetryable(PtpCameraLink.RC_NIKON_WAITING_2ND_RELEASE))
        assertFalse(PtpCameraLink.isNikonCaptureRetryable(PtpCameraLink.RC_ACCESS_DENIED))
        assertFalse(PtpCameraLink.isNikonCaptureRetryable(PtpCameraLink.RC_OK))
    }

    @Test
    fun deviceInfoReportsBulbTerminateCapabilities() {
        val d610 = PtpCameraLink.DeviceInfo(
            manufacturer = "Nikon Corporation",
            model = "D610",
            vendorExtensionId = 6L,
            operations = setOf(
                PtpCameraLink.OC_NIKON_CAPTURE_REC_MEDIA,
                PtpCameraLink.OC_NIKON_TERMINATE_CAPTURE,
            ),
        )
        assertTrue(d610.isNikon)
        assertTrue(d610.supportNikonCapture)
        assertTrue(d610.supportNikonBulbTerminate)
        assertFalse(d610.supportOpenCaptureTerminate)
    }
}
