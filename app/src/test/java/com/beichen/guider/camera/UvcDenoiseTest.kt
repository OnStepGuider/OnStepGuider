package com.beichen.guider.camera

import com.beichen.guider.guide.StarDetector
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class UvcDenoiseTest {
    @Test fun shortWindowUsesUnsignedLumaAndIncludesNewestWithoutBorrowingTheBuffer() {
        val avg = UvcAverage()
        val data = ByteArray(6)
        fun push(time: Long, value: Int): UvcAverage.Sample? {
            data.fill(value.toByte())
            return avg.offer(data, 2, 2, time, 200, 4, this)
        }
        assertEquals(1, push(0, 240)!!.frames)
        assertNull(push(10, 240))
        assertNull(push(50, 10))
        assertNull(push(100, 130))
        assertNull(push(150, 170))
        assertNull(push(190, 0))
        val result = push(200, 255)!!
        data.fill(0)
        assertEquals(4, result.frames)
        assertArrayEquals(ByteArray(4) { 141.toByte() }, result.luma)
        assertEquals(1, push(450, 20)!!.frames)
    }

    @Test fun pulsesSizeChangesGapsAndClockJumpsDiscardHistory() {
        val avg = UvcAverage()
        var token = Any()
        fun push(ms: Long, value: Int, width: Int = 2) =
            avg.offer(ByteArray(6) { value.toByte() }, width, 6 / width, ms, 100, 4, token)
        push(0, 0)
        push(40, 230)
        token = Any()
        assertNull(push(60, 0))
        push(100, 10)
        assertEquals(10, push(160, 10)!!.luma[0].toInt())
        push(190, 200)
        assertNull(push(210, 0, 3))
        assertEquals(5, push(310, 5, 3)!!.luma[0].toInt())
        push(350, 150, 3)
        assertEquals(1, push(1000, 50, 3)!!.frames)
        push(1050, 220, 3)
        assertEquals(1, push(800, 0, 3)!!.frames)
    }

    @Test fun medianMatchesSortedNeighborhoodAndDoesNotCascade() {
        val random = Random(17)
        val w = 49
        val h = 35
        val original = random.nextBytes(w * h)
        val expected = original.copyOf()
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val values = (0..8).map {
                original[(y - 1 + it / 3) * w + x - 1 + it % 3].toInt() and 255
            }
            expected[y * w + x] = values.sorted()[4].toByte()
        }
        val actual = UvcSpatialFilter.apply(original, w, h, UvcDenoise(median = true))
        assertArrayEquals(expected, actual)
        assertArrayEquals(Random(17).nextBytes(w * h), original)
        assertSame(original, UvcSpatialFilter.apply(original, w, h, UvcDenoise(hotPixels = false)))
    }

    @Test fun isolatedHotPixelRemovedButStarCentroidAndMotionPreserved() {
        val w = 192
        val h = 128
        val detector = StarDetector()
        for (x0 in listOf(75.25, 80.75)) {
            val pixels = ByteArray(w * h) {
                val dx = it % w - x0
                val dy = it / w - 62.4
                (16 + 185 * exp(-(dx * dx + dy * dy) / 3.5)).roundToInt().toByte()
            }
            val hot = w * 40 + 145
            pixels[hot] = 255.toByte()
            for (median in listOf(false, true)) {
                val clean = UvcSpatialFilter.apply(pixels, w, h, UvcDenoise(median = median))
                assertEquals(16, clean[hot].toInt())
                val star = detector.detect(FrameHub.Frame(clean, w, h, 1L, 1L)).single()
                assertEquals(x0, star.x, 0.25)
                assertEquals(62.4, star.y, 0.25)
            }
        }
    }

    @Test fun randomNoiseDropsAtBothSamplingLimits() {
        for (limit in listOf(4, 8)) {
            val average = UvcAverage()
            val random = Random(128)
            val data = ByteArray(256 * 128)
            fun frame(t: Int): UvcAverage.Sample? {
                for (i in data.indices) data[i] = random.nextInt(10, 51).toByte()
                return average.offer(data, 256, 128, t.toLong(), 250, limit, this)
            }
            frame(0)
            for (i in 1..7) assertNull(frame(33 * i))
            val sample = frame(264)!!
            assertEquals(limit, sample.frames)
            fun rms(a: ByteArray) = sqrt(a.sumOf { (it - 30.0) * (it - 30.0) } / a.size)
            val ratio = rms(sample.luma) / rms(data)
            assertEquals(1.0 / sqrt(limit.toDouble()), ratio, 0.025)
        }
    }
}
