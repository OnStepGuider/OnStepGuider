package com.beichen.guider.camera

import android.util.Log
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UvcPreviewDeviceTest {
    @Test fun fullHdWindowSamplesFourFramesAtThirtyFps() {
        val data = ByteArray(1920 * 1080)
        val average = UvcAverage()
        val config = UvcDenoise()
        for (window in 0..3) {
            val start = System.nanoTime()
            val base = window * 264L
            if (window == 0) average.offer(data, 1920, 1080, base, 250, 4, this)
            for (i in 1..7) {
                data.fill((i * 10).toByte())
                assertNull(average.offer(data, 1920, 1080, base + i * 33, 250, 4, this))
            }
            data.fill(80)
            val sample = average.offer(data, 1920, 1080, base + 264, 250, 4, this)!!
            assertEquals(4, sample.frames)
            val image = UvcSpatialFilter.apply(sample.luma, 1920, 1080, config)
            assertEquals(50, image[10000].toInt())
            Log.i("UvcPreviewTest", "1080p window $window processing ${(System.nanoTime() - start) / 1_000_000}ms")
        }
    }

    @Test fun whitePointDoesNotChangeGuideData() {
        val pixels = ByteArray(100) { 30 }
        val frame = FrameHub.Frame(pixels, 10, 10, 0, 1, uvcSamples = 4)
        fun brightness(white: Int): Int {
            val bitmap = FrameRender.toBitmap(frame, white)
            val gray = bitmap.getPixel(5, 5) and 255
            bitmap.recycle()
            return gray
        }
        assertEquals(30, brightness(255))
        assertEquals(59, brightness(128))
        assertEquals(127, brightness(0))
        assertTrue(frame.data.all { it == 30.toByte() })
    }

    @Test fun fullHdFrameCanBeProcessedOnTheWorkerWithoutSharingTheCameraArray() {
        val w = 1920
        val h = 1080
        val pixels = ByteArray(w * h) { (16 + it % 12).toByte() }
        val hot = w * 500 + 120
        try {
            for (median in listOf(false, true)) {
                pixels[hot] = 255.toByte()
                val latch = CountDownLatch(1)
                FrameHub.configureUvc(UvcDenoise(median = median))
                FrameHub.onNewFrame = { latch.countDown() }
                val input = FrameHub.UvcInput()
                val start = System.nanoTime()
                input.push(pixels, w, h) { true }
                pixels[hot] = 0
                assertTrue(latch.await(5, TimeUnit.SECONDS))
                val elapsed = (System.nanoTime() - start) / 1_000_000
                Log.i("UvcPreviewTest", "1080p median=$median first frame ${elapsed}ms")
                val result = FrameHub.latest!!
                assertTrue(result.data[hot].toInt() in 16..27)
                assertEquals(1, result.uvcSamples)
            }
        } finally {
            FrameHub.onNewFrame = null
            FrameHub.configureUvc(UvcDenoise())
            FrameHub.reset()
        }
    }
}
