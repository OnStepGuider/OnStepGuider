package com.beichen.guider.dslr

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FrelitPhotoOutputTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun fitsStreamsWithoutClosingTheDirectoryWriterOrChangingPixelOrder() {
        val raw = byteArrayOf(1, 0, 2, 0, 3, 0, -1, 63)
        val output = object : ByteArrayOutputStream() {
            var closed = false
            override fun close() { closed = true; super.close() }
        }
        FrelitFits.write(raw, 2, 2, output, 0.25, 100, "2026-12-24T00:00:00")
        assertFalse(output.closed)
        val block = FrelitFits.BLOCK
        val bytes = output.toByteArray()
        assertEquals(block * 2, bytes.size)
        assertArrayEquals(byteArrayOf(-128, 3, -65, -1, -128, 1, -128, 2), bytes.copyOfRange(block, block + 8))
        val file = File(folder.root, "FRELIT_sample.fits")
        FrelitFits.write(raw, 2, 2, file, 0.25, 100, "2026-12-24T00:00:00")
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun failedSiblingAndRepeatedNameNeverRemoveAPreviouslySavedPhoto() {
        val original = folder.newFile("FRELIT_sample.fits").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val sibling = File(folder.root, "FRELIT_sample.jpg")
        assertThrows(IOException::class.java) {
            writeFrelitFile(sibling) { it.write(0); throw IOException("写入中断") }
        }
        assertThrows(IOException::class.java) { writeFrelitFile(original) { it.write(4) } }
        assertArrayEquals(byteArrayOf(1, 2, 3), original.readBytes())
        assertEquals(listOf(original), folder.root.listFiles()!!.toList())
    }

    @Test fun malformedRawProducesNoPartialFits() {
        val output = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            FrelitFits.write(ByteArray(7), 2, 2, output, 1.0, 80, "2026-12-24T00:00:00")
        }
        assertEquals(0, output.size())
    }
}
