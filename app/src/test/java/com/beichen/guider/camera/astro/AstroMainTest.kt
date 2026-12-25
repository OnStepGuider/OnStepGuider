package com.beichen.guider.camera.astro

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AstroMainTest {
    private data class Camera(val id: Int, val model: String = "Same model")

    @Test fun onePromptPerAttachmentAndManualRetry() {
        val queue = AstroRoles<Camera> { it.id }
        val a = Camera(1)
        val b = Camera(2)
        queue.offer(a)
        queue.offer(a.copy())
        queue.offer(a.copy(), manual = true)
        queue.offer(b)
        assertTrue(queue.begin(a))
        assertNull(queue.next)
        queue.offer(a)
        queue.finish()
        assertSame(b, queue.next)
        assertFalse(queue.begin(a))
        assertTrue(queue.begin(b))
        queue.finish()
        queue.offer(a)
        assertFalse(queue.busy)
        queue.offer(a, manual = true)
        assertSame(a, queue.next)
        assertTrue(queue.detach(a.id))
        assertFalse(queue.begin(a))
        val replug = a.copy()
        queue.offer(replug)
        assertSame(replug, queue.next)
        assertTrue(queue.known(b.id))
    }

    @Test fun firmwareReenumerationDoesNotReassignOrReprompt() {
        val queue = AstroRoles<Camera> { it.id }
        val boot = Camera(1)
        val ready = Camera(3)
        queue.offer(boot)
        assertTrue(queue.begin(boot))
        queue.detach(1)
        queue.offer(Camera(2))
        queue.offer(ready)
        queue.reenumerated(ready)
        assertSame(ready, queue.active)
        queue.finish()
        queue.offer(ready)
        queue.detach(2)
        assertFalse(queue.busy)
        assertTrue(queue.known(3))
        assertFalse(queue.known(1))
    }

    @Test fun wideFitsRoundTripsUnsignedLittleEndianAndBayer() {
        val pixels = byteArrayOf(0, 0, -1, 15, 0, -128, -1, -1)
        val photo = AstroPhoto(pixels, 2, 2, true, bayerPattern("GR"), 0)
        val output = ByteArrayOutputStream()
        photo.writeFits(output, "test", 1_500_000, 72, "2026-01-01T00:00:00.000")
        val data = output.toByteArray()
        assertEquals(5760, data.size)
        val header = String(data, 0, 2880, Charsets.US_ASCII).chunked(80)
        fun value(key: String) = header.first { it.take(8).trim() == key }.drop(10).trim()
        assertEquals("16", value("BITPIX"))
        assertEquals("32768", value("BZERO"))
        assertEquals("'GRBG'", value("BAYERPAT"))
        assertEquals("1.500000", value("EXPTIME"))
        assertEquals("72", value("GAIN"))
        assertEquals(listOf(0, 4095, 32768, 65535), (0..3).map(photo::sample))
        assertArrayEquals(byteArrayOf(-128, 0, -113, -1, 0, 0, 127, -1), data.copyOfRange(2880, 2888))
        assertTrue(data.drop(2888).all { it == 0.toByte() })
    }

    @Test fun raw8KeepsFullWidthAndNoExtraBlock() {
        val pixels = ByteArray(2880) { it.toByte() }
        val output = ByteArrayOutputStream()
        AstroPhoto(pixels, 1440, 2, false, null, 0).writeFits(output, "mono", 1000, 0, "")
        val data = output.toByteArray()
        val header = String(data, 0, 2880, Charsets.US_ASCII)
        assertFalse(header.contains("BZERO"))
        assertFalse(header.contains("BAYERPAT"))
        assertTrue(header.contains("1440"))
        assertArrayEquals(pixels, data.copyOfRange(2880, data.size))
    }

    @Test fun inboxOwnsPixelsAndSkipsStaleFramesAndUsbTrailer() = runBlocking {
        val inbox = AstroPhotoInbox()
        val buffer = byteArrayOf(42, 43, -1, -1, -1, -1, -1)
        fun send() = inbox.frame(buffer, 2, 1, false, null)
        send()
        buffer[0] = 44
        assertArrayEquals(byteArrayOf(42, 43), inbox.next(500).bytes)
        send()
        inbox.requestNext()
        buffer[0] = 45
        send()
        assertEquals(45, inbox.next(500).sample(0))
        inbox.close()
        send()
    }

    @Test fun truncatedFrameAbortsCapture() {
        val inbox = AstroPhotoInbox()
        inbox.frame(ByteArray(7), 2, 2, true, null)
        assertThrows(IllegalStateException::class.java) { runBlocking { inbox.next(500) } }
    }

    @Test fun directSdkBufferCanBeReusedAcrossBurstWithoutChangingItsPosition() = runBlocking {
        val buffer = ByteBuffer.allocateDirect(6)
        val inbox = AstroPhotoInbox()
        val shots = (1..3).map { index ->
            if (index > 1) inbox.requestNext()
            buffer.position(2)
            buffer.put(2, index.toByte())
            buffer.put(3, 0x10)
            inbox.frame(buffer, 2, 1, true, "RGGB")
            assertEquals(2, buffer.position())
            inbox.next(500)
        }
        assertEquals(listOf(4097, 4098, 4099), shots.map { it.sample(0) })
        inbox.close()
    }

    @Test fun timeoutAndDisconnectEndTheWait() {
        val inbox = AstroPhotoInbox()
        assertThrows(TimeoutCancellationException::class.java) { runBlocking { inbox.next(10) } }
        inbox.fail("USB disconnected")
        val error = assertThrows(IllegalStateException::class.java) { runBlocking { inbox.next(500) } }
        assertEquals("USB disconnected", error.message)
    }

    @Test fun exposureAndGainRespectCameraLimits() {
        val caps = AstroCameraCapabilities(AstroVendor.ZWO, "test", 8, 8, 3.75, false,
            5000, 30_000_000, 5, 300)
        assertEquals(MainExposure(5000, 5, 1), MainExposure(1000, 0, 1).forCamera(caps))
        assertEquals(MainExposure(30_000_000, 300, 999), MainExposure(300_000_000, 800, 999).forCamera(caps))
        assertThrows(IllegalArgumentException::class.java) { MainExposure(1000, 0, 1000) }
    }
}
