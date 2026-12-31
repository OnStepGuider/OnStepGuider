package com.beichen.guider.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.UvcCapture
import com.beichen.guider.camera.UvcConfig
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcMainSession
import com.beichen.guider.camera.UvcStream
import com.beichen.guider.camera.astro.MainExposure
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

/** 仅用内存图像和虚拟回调，验证 Android 解码与相机锁。 */
class FocusSamplingDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun focusJpegKeepsCentralPixelsWhilePlateSolveStillScales() {
        val image = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        Canvas(image).drawRect(640f, 128f, 704f, 192f, Paint().apply { color = Color.WHITE })
        val bytes = ByteArrayOutputStream()
        try { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 98, bytes)) } finally { image.recycle() }
        val jpeg = bytes.toByteArray()
        val focus = checkNotNull(decodeFocusJpeg(jpeg, 123, 1000))
        assertEquals(768, focus.width)
        assertEquals(768, focus.height)
        assertEquals(1.0, focus.pixelScaleFactor, 0.0)
        assertTrue((focus.data[16 * 768 + 16].toInt() and 255) > 245)
        assertTrue((focus.data[16 * 768 + 80].toInt() and 255) < 10)
        assertTrue(checkNotNull(decodePolarJpeg(jpeg, 123, 1000)).pixelScaleFactor > 2)
    }

    @Test fun astroFocusKeepsOneFrameAndReleasesOnStop() = runBlocking {
        val started = CompletableDeferred<MainExposure>()
        val camera = MainAstroSession(1, "模拟") { _, _, params, preview, _, _ ->
            check(!preview)
            started.complete(params)
            awaitCancellation()
        }
        camera.settings = MainExposure(120_000L, 48, 7)
        val task = launch(Dispatchers.Main) { camera.withFocus(app) { capture -> capture() } }
        assertEquals(camera.settings.copy(frames = 1), withTimeout(3000) { started.await() })
        assertTrue(camera.busy)
        camera.stop()
        withTimeout(3000) { task.join() }
        assertTrue(task.isCancelled)
        assertFalse(camera.busy)
        assertEquals(7, camera.settings.frames)
        assertEquals("", camera.lastSaved)
    }

    @Test fun hiddenUvcAbortsWithoutSavingOrAcceptingAnotherStream() = runBlocking<Unit> {
        val stream = UvcStream(320, 240, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO)
        UvcMainSession(app, 42, "模拟").use { camera ->
            withTimeout(3000) {
                camera.connected(stream, emptyList())
                camera.state.first { it.stream != null }
                camera.frame(ByteBuffer.allocate(stream.bytes), stream)
                camera.preview.first { it != null }
                assertFalse(camera.focusReady(stream.copy()))
                camera.withFocus(stream) {
                    assertEquals(UvcCapture.FOCUS, camera.state.value.capture)
                    launch { delay(100); camera.setVisible(false) }
                    val error = runCatching { camera.focusFrame(stream) }.exceptionOrNull()
                    assertTrue(error is IllegalStateException)
                }
                assertNull(camera.state.first { !it.busy }.lastSaved)
                assertFalse(camera.focusReady(stream))
            }
        }
    }
}
