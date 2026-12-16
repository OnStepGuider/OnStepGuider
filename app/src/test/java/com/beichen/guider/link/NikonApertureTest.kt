package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink.Companion as Ptp
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** 合成 USB 数据。档位取自 libgphoto2 的 nikon-z5.txt 样本，仅代表当时的镜头和焦距。 */
class NikonApertureTest {
    private val stops = listOf(630, 710, 800, 900, 1000, 1100, 1300, 1400, 1600, 1800, 2000, 2200, 2500, 2900, 3200, 3600)
    private val descriptor = ByteBuffer.allocate(12 + stops.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
        putShort(0x5007)
        putShort(4)
        put(1)
        putShort(630)
        putShort(630)
        put(2)
        putShort(stops.size.toShort())
        stops.forEach { putShort(it.toShort()) }
    }.array().let { requireNotNull(Ptp.parsePropDescStatic(it)) }
    private var desc: PtpCameraLink.PropDesc? = descriptor
    private var current: ByteArray? = Ptp.uint16(630)
    private val writes = mutableListOf<ByteArray>()
    private fun controller(
        read: () -> ByteArray? = { current },
        write: (ByteArray) -> Int = { current = it; Ptp.RC_OK },
    ) = CameraAperture({ desc }, read, { writes += it; write(it) }, pause = {})

    @Test fun z5DescriptorAndLittleEndianFNumber() {
        val camera = controller()
        assertEquals(stops, camera.options().values)
        assertEquals(630, camera.options().current)
        assertEquals("f/6.3", CameraAperture.label(630))
        val result = camera.set(800)
        assertEquals(800, result.actual)
        assertTrue(result.detail.contains("回读=800"))
        assertArrayEquals(byteArrayOf(0x20, 0x03), writes.single())
    }

    @Test fun rechecksZoomLimitsAndModeBeforeWriting() {
        val camera = controller()
        assertTrue(710 in camera.options().values)
        desc = descriptor.copy(enumValues = listOf(Ptp.uint16(800), Ptp.uint16(900)))
        assertTrue(camera.set(710).message.contains("已变化"))
        desc = descriptor.copy(readOnly = true)
        assertTrue(camera.set(800).message.contains("只读"))
        assertTrue(writes.isEmpty())
    }

    @Test fun noGuessingWhenLensMissingOrPropertyInvalid() {
        val camera = controller()
        for (bad in listOf(null, descriptor.copy(code = 0xD1A9), descriptor.copy(dataType = Ptp.DT_UINT32),
            descriptor.copy(enumValues = listOf(Ptp.uint16(0), Ptp.uint16(65535))),
            descriptor.copy(enumValues = listOf(Ptp.uint16(630))))) {
            desc = bad
            assertTrue(camera.options().values.isEmpty())
            camera.set(800)
        }
        assertTrue(writes.isEmpty())
    }

    @Test fun rangeMustUseActualStepAndNeverRoundOrWrap() {
        desc = descriptor.copy(enumValues = emptyList(), rangeMin = Ptp.uint16(400),
            rangeMax = Ptp.uint16(800), rangeStep = Ptp.uint16(100))
        val camera = controller()
        assertEquals(listOf(400, 500, 600, 700, 800), camera.options().values)
        camera.set(560)
        camera.set(65536 + 800)
        assertTrue(writes.isEmpty())
        desc = desc?.copy(rangeStep = Ptp.uint16(0))
        assertTrue(camera.options().values.isEmpty())
    }

    @Test fun currentValueDoesNotTriggerWrite() {
        assertEquals(630, controller().set(630).actual)
        assertTrue(writes.isEmpty())
    }

    @Test fun standardPtpManualInputRequiresWritableValueAndValidLens() {
        val camera = controller()
        desc = descriptor.copy(enumValues = emptyList(), allowManual = true)
        assertEquals(800, camera.set(800).actual)
        desc = desc!!.copy(currentRaw = Ptp.uint16(0))
        assertNull(camera.set(560).actual)
        desc = descriptor.copy(enumValues = emptyList(), allowManual = false)
        camera.set(560)
        assertEquals(1, writes.size)
    }

    @Test fun broadRangesPreserveStepAndExcludeSentinels() {
        desc = descriptor.copy(enumValues = emptyList(), rangeMin = Ptp.uint16(0),
            rangeMax = Ptp.uint16(65535), rangeStep = Ptp.uint16(5))
        val camera = controller()
        assertTrue(800 in camera.options().manual!!)
        for (invalid in listOf(0, 41, 802, 65535)) camera.set(invalid)
        assertTrue(writes.isEmpty())
        assertEquals(800, camera.set(800).actual)
    }

    @Test fun successfulTransportButUnchangedLensIsReported() {
        val result = controller { Ptp.RC_OK }.set(800)
        assertEquals(630, result.actual)
        assertTrue(result.message.contains("未生效"))
        assertFalse(result.retryAfterLive)
        assertEquals(1, writes.size)
    }

    @Test fun delayedReadbackDoesNotDuplicateWrite() {
        var attempts = 0
        val result = controller(read = { if (++attempts < 3) Ptp.uint16(630) else current }).set(800)
        assertEquals(800, result.actual)
        assertEquals(3, attempts)
        assertEquals(1, writes.size)
    }

    @Test fun missingReadbackCannotReportSuccess() {
        val result = controller(read = { null }) { desc = null; Ptp.RC_OK }.set(800)
        assertNull(result.actual)
        assertTrue(result.message.contains("未能确认"))
    }

    @Test fun descriptorCanConfirmWhenGetValueUnsupported() {
        val result = controller(read = { null }) {
            desc = descriptor.copy(currentRaw = it)
            Ptp.RC_OK
        }.set(800)
        assertEquals(800, result.actual)
    }

    @Test fun transientBusyRetriesAndVerifies() {
        val result = controller {
            if (writes.size == 1) Ptp.RC_NIKON_NOT_READY else { current = it; Ptp.RC_OK }
        }.set(800)
        assertEquals(800, result.actual)
        assertEquals(2, writes.size)
    }

    @Test fun busyRetryIsBoundedAndIoFailureIsNotRetried() {
        val busy = controller { Ptp.RC_DEVICE_BUSY }.set(800)
        assertTrue(busy.retryAfterLive)
        assertEquals(3, writes.size)
        writes.clear()
        val io = controller { Ptp.RC_LOCAL_IO }.set(800)
        assertFalse(io.retryAfterLive)
        assertEquals(1, writes.size)
        assertNull(io.actual)
    }
}
