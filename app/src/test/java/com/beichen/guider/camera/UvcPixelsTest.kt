package com.beichen.guider.camera

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class UvcPixelsTest {
    private val nv21 = ByteArray(24) { it.toByte() }

    @Test fun planarWithPaddingAndOffset() {
        for (i in 0..2) {
            val target = ByteBuffer.allocate(32).apply { position(2) }
            UvcPixels.writePlane(nv21, 4, 4, i, target, 7, 1, ByteArray(8))
            val expected = when (i) {
                0 -> listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15)
                1 -> listOf(17, 19, 21, 23)
                else -> listOf(16, 18, 20, 22)
            }
            val width = if (i == 0) 4 else 2
            assertEquals(expected, expected.indices.map { target.get(2 + (it / width) * 7 + it % width).toInt() })
            assertEquals(0, target.get(2 + width).toInt())
        }
    }

    @Test fun sharedChromaHandlesBothNv12AndNv21WithoutClobberingTheOtherPlane() {
        for (uOffset in 0..1) {
            val target = ByteBuffer.allocateDirect(10)
            for (plane in 1..2) {
                val view = target.duplicate().apply { position(if (plane == 1) uOffset else 1 - uOffset) }
                UvcPixels.writePlane(nv21, 4, 4, plane, view, 6, 2, ByteArray(4))
            }
            val expected = if (uOffset == 0) listOf(17, 16, 19, 18, 0, 0, 21, 20, 23, 22)
                else listOf(16, 17, 18, 19, 0, 0, 20, 21, 22, 23)
            assertEquals(expected, (0 until 10).map { target.get(it).toInt() })
        }
    }

    @Test fun previewRetainsRedAndBlueOnOppositeSides() {
        val data = byteArrayOf(82, 82, 41, 41, 82, 82, 41, 41, 240.toByte(), 90, 110, 240.toByte())
        val pixels = UvcPixels.preview(data, 4, 2, 2)
        assertEquals(2, pixels.size)
        assertTrue((pixels[0] shr 16 and 255) > 245 && (pixels[0] and 255) < 8)
        assertTrue((pixels[1] shr 16 and 255) < 8 && (pixels[1] and 255) > 245)
    }

    @Test fun independentUsbRolesNeverSelectTheFirstOtherCamera() {
        val guide = UvcLifecycle(selected = true, started = true, deviceId = 42, backgroundGuiding = true)
        val main = UvcLifecycle(selected = true, started = true, deviceId = 49)
        assertTrue(guide.owns(42) && main.owns(49))
        assertFalse(guide.owns(49) || main.owns(42))
        assertFalse(guide.copy(selected = false).owns(42))
        assertFalse(main.copy(deviceId = null).owns(49))
        assertTrue(guide.copy(started = false).keepStream)
        assertFalse(main.copy(started = false).keepStream)
    }
}
