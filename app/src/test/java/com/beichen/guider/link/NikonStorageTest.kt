package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.Response
import com.beichen.guider.link.PtpCameraLink.StorageTarget
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NikonStorageTest {
    private val read = setOf(Ptp.OC_GET_OBJECT_INFO, Ptp.OC_GET_OBJECT)
    private val standard = read + Ptp.OC_GET_OBJECT_HANDLES + Ptp.OC_INITIATE_CAPTURE
    private val modern = standard + Ptp.OC_NIKON_CAPTURE_REC_MEDIA
    private val jpeg = byteArrayOf(-1, -40, 7, -1, -39)
    private fun meta(size: Int = jpeg.size) = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(0x10001).putShort(0x3801).putShort(0).putInt(size).array()
    private fun response(code: Int = Ptp.RC_OK) = Response(code, intArrayOf(), null, tid = 53)

    @Test fun capabilitiesAreDerivedFromCaptureAndReadCommands() {
        assertEquals(PhotoDestination.values().toSet(), NikonStorage.modes(modern, true))
        assertEquals(setOf(PhotoDestination.CARD, PhotoDestination.BOTH), NikonStorage.modes(standard, true))
        assertEquals(setOf(PhotoDestination.CARD, PhotoDestination.BOTH), NikonStorage.modes(modern, false))
        assertEquals(setOf(PhotoDestination.PHONE), NikonStorage.modes(read + Ptp.OC_NIKON_CAPTURE, true))
        assertEquals(setOf(PhotoDestination.CARD), NikonStorage.modes(modern - Ptp.OC_GET_OBJECT, true))
        assertEquals(setOf(PhotoDestination.CARD), NikonStorage.modes(emptySet(), true))
        assertFalse(PhotoDestination.BOTH in NikonStorage.modes(modern - Ptp.OC_GET_OBJECT_HANDLES, true))
    }

    @Test fun timedAndBulbUseOneExplicitMediaCommandForEveryDestination() {
        for (bulb in listOf(false, true)) {
            for ((target, media) in listOf(
                StorageTarget.CAMERA_SD to 0, StorageTarget.BOTH to 0, StorageTarget.PHONE_ONLY to 1,
            )) {
                var sent = 0
                val result = NikonStorage.trigger(modern, true, target, bulb, { error("changed 0xD10B") }) { op, args ->
                    sent++
                    assertEquals(Ptp.OC_NIKON_CAPTURE_REC_MEDIA, op)
                    assertArrayEquals(intArrayOf(-1, media), args)
                    response()
                }
                assertEquals(1, sent)
                assertEquals(53, result.tid)
            }
        }
    }

    @Test fun noSingleArgumentOrDefaultCardFallbackForPhone() {
        for (bulb in listOf(false, true)) {
            var sent = 0
            val result = NikonStorage.trigger(modern + Ptp.OC_INITIATE_OPEN_CAPTURE, true,
                StorageTarget.PHONE_ONLY, bulb, { error("card fallback") }) { op, args ->
                sent++
                assertEquals(Ptp.OC_NIKON_CAPTURE_REC_MEDIA, op)
                assertArrayEquals(intArrayOf(-1, 1), args)
                response(Ptp.RC_PARAMETER_NOT_SUPPORTED)
            }
            assertFalse(result.ok)
            assertEquals(1, sent)
        }
    }

    @Test fun legacyMemoryOnlyCommandIsNeverUsedForCardOrBulb() {
        val old = standard + Ptp.OC_NIKON_CAPTURE
        for (target in listOf(StorageTarget.CAMERA_SD, StorageTarget.BOTH, StorageTarget.PHONE_ONLY)) {
            val result = NikonStorage.trigger(old, true, target, false, { true }) { op, args ->
                if (target == StorageTarget.PHONE_ONLY) {
                    assertEquals(Ptp.OC_NIKON_CAPTURE, op)
                    assertArrayEquals(intArrayOf(-1), args)
                } else assertEquals(Ptp.OC_INITIATE_CAPTURE, op)
                response()
            }
            assertTrue(result.ok)
        }
        assertFalse(NikonStorage.trigger(old, true, StorageTarget.PHONE_ONLY, true, { true }) { _, _ ->
            error("unsupported bulb")
        }.ok)
    }

    @Test fun neverRepeatShutterOnAmbiguousFailureOrChangeMediaWhenCardRestoreFailed() {
        for (code in listOf(Ptp.RC_LOCAL_IO, Ptp.RC_DEVICE_BUSY, Ptp.RC_SESSION_NOT_OPEN, Ptp.RC_GENERAL_ERROR)) {
            var sent = 0
            val r = NikonStorage.trigger(modern + Ptp.OC_NIKON_CAPTURE, true, StorageTarget.BOTH, true,
                { error("fallback after ambiguous result") }) { _, _ -> sent++; response(code) }
            assertEquals(code, r.code)
            assertEquals(1, sent)
        }
        val denied = NikonStorage.trigger(standard, true, StorageTarget.BOTH, false, { false }) { _, _ ->
            error("card mode unconfirmed")
        }
        assertEquals(Ptp.RC_ACCESS_DENIED, denied.code)
    }

    @Test fun genericPtpUsesStandardCaptureWithNoVendorCommand() {
        val result = NikonStorage.trigger(modern, false, StorageTarget.BOTH, false, { error("Nikon property") }) { op, args ->
            assertEquals(Ptp.OC_INITIATE_CAPTURE, op)
            assertArrayEquals(intArrayOf(0, 0), args)
            response()
        }
        assertTrue(result.ok)
    }

    @Test fun dualSaveRequiresNewCardFileEvenWhenOldEventsArriveLate() {
        val memory = Ptp.SDRAM_OBJECT_HANDLE
        val lookup = PtpJpegLookup(setOf(23), memory, PtpJpegLookup.Source.NEW_CARD)
        val stale = listOf(23, memory, -1, 0)
        assertNull(lookup.find(stale, { stale }, { error("stale metadata") }, { error("old photo") }))
        assertArrayEquals(jpeg, lookup.find(stale, { stale + 24 }, { meta() }, { assertEquals(24, it); jpeg }))
        val unknown = PtpJpegLookup(null, source = PtpJpegLookup.Source.NEW_CARD)
        assertNull(unknown.find(listOf(24), { listOf(24) }, { error("unknown") }, { error("unknown") }))
    }

    @Test fun dualSaveIgnoresFoldersAndRawCompanionsButRejectsAmbiguousBursts() {
        val name = "DSC_0001.NEF\u0000"
        val raw = meta().copyOf(53) + name.toByteArray(Charsets.UTF_16LE)
        raw[52] = name.length.toByte()
        val folder = meta().apply { this[5] = 0x30 }
        val lookup = PtpJpegLookup(emptySet(), source = PtpJpegLookup.Source.NEW_CARD)
        assertArrayEquals(jpeg, lookup.find(emptyList(), { listOf(1, 2, 3) }, {
            when (it) { 1 -> folder; 2 -> raw; else -> meta() }
        }, { assertEquals(3, it); jpeg }))
        val burst = PtpJpegLookup(emptySet(), source = PtpJpegLookup.Source.NEW_CARD)
        assertNull(burst.find(listOf(3), { listOf(3, 4) }, { meta() }, { error("ambiguous JPEG") }))
        assertTrue(burst.failure().contains("多张新照片"))
    }

    @Test fun phoneSkipsCardAndWildcardAndWaitsForCompleteMemoryImage() {
        val lookup = PtpJpegLookup(null, Ptp.SDRAM_OBJECT_HANDLE, PtpJpegLookup.Source.SDRAM)
        val invalid = listOf(25, 0, -1, 0xffff0000.toInt())
        assertTrue(invalid.none(NikonStorage::memoryObject))
        assertNull(lookup.find(invalid, { error("SD") }, { null }, { error("missing metadata") }))
        assertNull(lookup.find(invalid, { null }, { meta(jpeg.size + 1) }, { jpeg }))
        assertNull(lookup.find(invalid, { null }, { meta() }, { jpeg.copyOf().apply { this[lastIndex] = 0 } }))
        assertArrayEquals(jpeg, lookup.find(invalid, { null }, { meta() }, { assertEquals(Ptp.SDRAM_OBJECT_HANDLE, it); jpeg }))
    }

    @Test fun originalNeedsAByteIdenticalSavedCopy() {
        val dir = java.nio.file.Files.createTempDirectory("nikon-shot-").toFile()
        try {
            val file = PtpPhotoFiles.save(dir, jpeg)
            assertEquals("jpg", file.extension)
            assertEquals(listOf(file), dir.listFiles()?.toList())
            assertTrue(PtpPhotoFiles.matches(file, jpeg))
            file.writeBytes(jpeg.copyOf().apply { this[2] = 8 })
            assertFalse(PtpPhotoFiles.matches(file, jpeg))
            file.writeBytes(jpeg.copyOf(3))
            assertFalse(PtpPhotoFiles.matches(file, jpeg))
            assertFalse(PtpPhotoFiles.ready(file))
            assertTrue(runCatching { PtpPhotoFiles.save(file, jpeg) }.isFailure)
            assertEquals(3L, file.length())
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }
}
