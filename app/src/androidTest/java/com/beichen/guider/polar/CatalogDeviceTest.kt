package com.beichen.guider.polar

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.dslr.FrelitD5100Camera
import com.beichen.guider.dslr.FrelitRaw
import com.beichen.guider.dslr.FrelitSensor
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.FrelitPolarSession
import com.beichen.guider.ui.PolarLiveImage
import com.beichen.guider.ui.decodePolarJpeg
import com.beichen.guider.ui.nextPolarImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp

class CatalogDeviceTest {
    private fun starField(vararg points: Pair<Int, Int>): ByteArray {
        val image = ByteArray(960 * 540)
        points.forEachIndexed { i, (x, y) ->
            for (dy in -3..3) for (dx in -3..3) {
                image[(y + dy) * 960 + x + dx] =
                    ((230 - i * 8) * exp(-(dx * dx + dy * dy) / 2.0)).toInt().toByte()
            }
        }

        return image
    }

    private fun jpeg(image: ByteArray, fullSize: Boolean): ByteArray {
        val pixels = IntArray(image.size) { (image[it].toInt() and 255) * 0x010101 or 0xff000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, 960, 540, Bitmap.Config.ARGB_8888)
        val encoded = if (fullSize) Bitmap.createScaledBitmap(bitmap, 1920, 1080, false) else bitmap
        val output = ByteArrayOutputStream()
        check(encoded.compress(Bitmap.CompressFormat.JPEG, 95, output))
        if (bitmap !== encoded) encoded.recycle()
        bitmap.recycle()
        return output.toByteArray()
    }

    private enum class Source { JPEG, LIVE, RAW, UVC }

    @Test fun packagedStarsSolveManualCaptureWithoutMount() = runBlocking { solveFrames(Source.JPEG) }

    @Test fun liveViewSolvesWithoutShutterOrGuideCamera() = runBlocking { solveFrames(Source.LIVE) }

    @Test fun d5100RawSolvesAllThreePointsWithoutJpeg() = runBlocking { solveFrames(Source.RAW) }

    @Test fun uvcSolvesThreeFieldsWithTwoSecondSampling() = runBlocking { solveFrames(Source.UVC) }

    /** 保持参考星场的角尺度，居中放到 1232 × 816 的解算视场，再扩展回全幅 Bayer。 */
    private class RawStars(val images: List<ByteArray>) : FrelitSensor {
        var taken = 0
        override fun heartbeat() {}
        override fun effectiveUs(requestedUs: Long) = requestedUs.toFloat()
        override fun close() {}
        override fun capture(us: Long, gain: Int, cancel: AtomicBoolean, dst: ByteArray): Boolean {
            assertEquals(100000L, us)
            val image = images[taken++]
            dst.fill(0)
            for (i in image.indices) {
                val intensity = image[i].toInt() and 255
                if (intensity == 0) continue
                val x = (i % 960 + 136) * 4
                val y = (i / 960 + 138) * 4
                for (dy in 0..3) for (dx in 0..3) {
                    val pos = ((y + dy) * FrelitRaw.WIDTH + x + dx) * 2
                    val value = intensity * 48
                    dst[pos] = value.toByte()
                    dst[pos + 1] = (value shr 8).toByte()
                }
            }
            return !cancel.get()
        }
    }

    @Test fun liveViewDiscardsFramesRequestedBeforeSettling() = runBlocking {
        val preview = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val now = System.currentTimeMillis()
        val stream = MutableStateFlow<PolarLiveImage?>(PolarLiveImage(byteArrayOf(1), preview, now))
        val sample = async { stream.nextPolarImage(now) }
        delay(60)
        val next = PolarLiveImage(byteArrayOf(2), preview, System.currentTimeMillis())
        stream.value = next
        assertEquals(next, sample.await())
        stream.value = null
        assertNull(stream.nextPolarImage(now))
        assertNull(decodePolarJpeg(byteArrayOf(1), now, 0, 1920))
        preview.recycle()
    }

    private suspend fun solveFrames(source: Source) = coroutineScope {
        val live = source == Source.LIVE
        val raw = source == Source.RAW
        val uvc = source == Source.UVC
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = CatalogPlateSolver.prepare(context, useCustom = false)
        assertTrue(status.note, status.ready && status.count > 110_000)
        assertEquals("内置亮星表", status.name)
        assertEquals(status, CatalogPlateSolver.prepare(context, useCustom = false))

        // 独立投影的参考星场，赤经 80°、65°、50°，赤纬 45°，200 mm，3.75 µm，回传缩小一半。
        val images = listOf(
            starField(659 to 231, 412 to 264, 265 to 85, 393 to 154, 555 to 145,
                914 to 160, 415 to 431, 507 to 70, 90 to 406, 320 to 354),
            starField(86 to 375, 552 to 53, 129 to 414, 340 to 416, 133 to 85, 649 to 17, 567 to 319),
            starField(159 to 107, 359 to 400, 602 to 89, 938 to 26, 722 to 284,
                776 to 14, 393 to 128, 801 to 23, 329 to 157, 75 to 497),
        )
        val state = MutableStateFlow(PolarAlignController.State())
        lateinit var controller: PolarAlignController
        controller = PolarAlignController(OnStepClient(), CatalogPlateSolver(), this, {
            state.value = it
            if (it.action == PolarAlignController.Action.NEXT_POINT) controller.advance()
        }, {})
        controller.direction = SweepDirection.WEST
        controller.manual = true
        controller.manualSite = true
        controller.latitudeDeg = 32.0
        controller.longitudeDeg = 118.0
        controller.focalMm = if (raw) 400.0 else 200.0
        // UVC 直接输入 960 × 540 的亮度帧，不经过 JPEG 的 2 倍缩图。
        controller.pixelUm = if (uvc) 7.5 else 3.75
        controller.uvcGuide = uvc
        controller.exposureMs = when (source) {
            Source.LIVE -> 0
            Source.UVC -> 2000
            else -> 100
        }
        controller.prepareGuideCamera = { error("不应操作导星相机") }
        val sensor = RawStars(images)
        val camera = if (raw) FrelitD5100Camera(5, sensor) else null
        val session = camera?.let { FrelitPolarSession(it, { false }, { false }) { 100 } }
        fun fieldIndex() = controller.sampleSession.samples.value.take(3).count {
            it.phase == PolarSamplePhase.COMPLETE
        }.coerceAtMost(2)
        val input = if (uvc) FrameHub.UvcInput(darkSource = "polar-test") else null
        val stream = input?.let {
            controller.automaticRefresh = false
            FrameHub.reset()
            launch {
                while (true) {
                    input.push(images[fieldIndex()], 960, 540) { true }
                    delay(33)
                }
            }
        }
        try {
            if (session != null) {
                check(Core.polarDslr.compareAndSet(null, session))
                controller.cameraReady = { session.ready(false) }
                controller.frameProvider = {
                    session.sample(context.contentResolver, controller.exposureMs, null) {}
                }
            } else if (!uvc) {
                val jpegs = images.map { jpeg(it, fullSize = !live) }
                controller.frameProvider = {
                    val started = System.currentTimeMillis()
                    delay(120)
                    val image = jpegs[fieldIndex()]
                    decodePolarJpeg(image, started, controller.exposureMs, if (live) 1920 else null)
                }
            }
            var previous = System.currentTimeMillis()
            controller.start(80.35, 44.88)
            val finished = withTimeout(30_000) {
                state.first { it.result != null || it.action == PolarAlignController.Action.RETRY ||
                    it.phase == PolarAlignController.Phase.ERROR }
            }
            assertEquals(finished.message, status.name, finished.result?.solverLabel)
            if (raw) assertEquals(3, sensor.taken)
            controller.sampleSession.samples.value.take(3).forEachIndexed { i, sample ->
                if (uvc) {
                    val taken = checkNotNull(sample.capturedAt)
                    assertTrue("第 $i 点采样太早", taken - previous >= controller.exposureMs)
                    previous = taken
                }
                val result = checkNotNull(sample.result)
                assertTrue(result.note, result.note.contains(status.name))
                assertEquals(80.0 - 15 * i, result.center.raDeg, 0.004)
                assertEquals(45.0, result.center.decDeg, 0.004)
            }
            if (uvc) assertEquals(previous, controller.previewFrame?.timestampMs)
        } finally {
            controller.stop()
            stream?.cancel()
            input?.detach()
            if (uvc) FrameHub.reset()
            if (session != null) {
                Core.polarDslr.compareAndSet(session, null)
                session.release()
            }
            camera?.close()
        }
    }
}
