package com.beichen.guider.ui

import com.beichen.guider.camera.FrameHub
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

class GotoCenterPreviewTest {
    private fun frame(w: Int, h: Int, data: ByteArray) = FrameHub.Frame(data, w, h, 123L, 42L)

    @Test fun invalidDimensionsOverflowAndShortLumaAreRejected() {
        val data = ByteArray(4)
        assertNull(gotoThumbnailFrame(frame(0, 1, data)))
        assertNull(gotoThumbnailFrame(frame(1, -1, data)))
        assertNull(gotoThumbnailFrame(frame(Int.MAX_VALUE, Int.MAX_VALUE, data)))
        assertNull(gotoThumbnailFrame(frame(3, 2, data)))
    }

    @Test fun smallFramesKeepOriginalSizeAndExcludeChromaAndSourceBuffers() {
        val data = byteArrayOf(1, 2, 3, 4, -1, -1)
        val input = frame(2, 2, data).copy(wide = ShortArray(4), sourceLuma = data)
        val out = checkNotNull(gotoThumbnailFrame(input))
        assertEquals(2, out.width)
        assertEquals(2, out.height)
        assertEquals(input.seq, out.seq)
        assertEquals(input.timestampMs, out.timestampMs)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), out.data)
        assertNotSame(data, out.data)
        assertNull(out.wide)
        assertNull(out.sourceLuma)
    }

    @Test fun oddSizedBlocksRetainUnsignedPeaksIncludingLastRowAndColumn() {
        val data = ByteArray(481 * 321)
        data[0] = 127
        data[481 + 1] = 240.toByte()
        data[2] = 80
        data[2 * 481] = 110
        data[data.lastIndex] = 255.toByte()
        val out = checkNotNull(gotoThumbnailFrame(frame(481, 321, data)))
        assertEquals(240, out.width)
        assertEquals(160, out.height)
        val expected = ByteArray(240 * 160)
        expected[0] = 240.toByte()
        expected[1] = 80
        expected[240] = 110
        expected[expected.lastIndex] = 255.toByte()
        assertArrayEquals(expected, out.data)
    }

    @Test fun portraitAndNarrowFramesRespectAspectRatioAndNonzeroDimensions() {
        val portrait = checkNotNull(gotoThumbnailFrame(frame(360, 640, ByteArray(360 * 640))))
        assertEquals(135, portrait.width)
        assertEquals(240, portrait.height)
        val strip = checkNotNull(gotoThumbnailFrame(frame(1, 1000, ByteArray(1000) { 20 })))
        assertEquals(1, strip.width)
        assertEquals(240, strip.height)
        assertArrayEquals(ByteArray(240) { 20 }, strip.data)
    }
}
