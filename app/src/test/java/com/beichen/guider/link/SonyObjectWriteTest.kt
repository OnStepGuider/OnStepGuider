package com.beichen.guider.link

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SonyObjectWriteTest {
    private fun photo(suffix: String): SonyObject {
        val name = "DSC001.$suffix\u0000"
        val info = ByteBuffer.allocate(53 + name.length * 2).order(ByteOrder.LITTLE_ENDIAN)
        info.putInt(8, 4)
        info.position(52)
        info.put(name.length.toByte()).put(name.toByteArray(Charsets.UTF_16LE))
        return checkNotNull(SonyObject.parse(info.array()))
    }

    @Test fun keepsOriginalTypeAndOnlyMarksJpegForPreview() {
        for ((suffix, mime) in listOf(
            "ARW" to "image/x-sony-arw", "JPG" to "image/jpeg", "JPEG" to "image/jpeg",
            "HIF" to "image/heif", "HEIC" to "image/heif", "HEIF" to "image/heif",
        )) {
            val obj = photo(suffix)
            assertEquals(suffix.lowercase(), obj.extension)
            assertEquals(mime, obj.mime)
            assertEquals(mime == "image/jpeg", obj.jpeg)
            val output = ByteArrayOutputStream()
            obj.writeTo(output) { stream, size ->
                assertEquals(4, size)
                val head = ByteArray(12) + byteArrayOf(1, 2)
                val rest = streamSonyObject(head, 16, size, stream) { byteArrayOf(3, 4, 5, 6) }
                assertArrayEquals(byteArrayOf(5, 6), rest)
                rest != null
            }
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), output.toByteArray())
        }
    }

    @Test fun incompleteDataAndMissingFinalAckBothAbortSave() {
        val obj = photo("ARW")
        for ((written, acknowledged) in listOf(0 to false, 2 to true, 5 to true, obj.bytes to false)) {
            val out = ByteArrayOutputStream()
            assertThrows(IOException::class.java) {
                obj.writeTo(out) { stream, _ ->
                    stream.write(ByteArray(written))
                    acknowledged
                }
            }
            assertEquals(written, out.size())
        }
    }

    @Test fun providerFailureReachesSaveForCleanup() {
        val failure = IOException("目录不可写")
        val output = object : OutputStream() {
            override fun write(b: Int) = throw failure
        }
        val error = assertThrows(IOException::class.java) {
            photo("JPG").writeTo(output) { stream, size ->
                stream.write(ByteArray(size))
                true
            }
        }
        assertSame(failure, error)
    }
}
