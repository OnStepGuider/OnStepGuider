package com.beichen.guider.dslr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.polar.PolarCaptureFailure
import com.beichen.guider.storage.PhotoFolder
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.FrelitPolarSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** 只替换相机 SDK 的输出，仍使用实际全幅、USB 串行队列、Android 编码器和极轴会话。 */
class FrelitTransferTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    private class Sensor : FrelitSensor {
        val requests = mutableListOf<Pair<Long, Int>>()
        var buffer: ByteArray? = null
        var expose: (AtomicBoolean, ByteArray) -> Boolean = { _, dst ->
            // 非零天光 0x0808 和一个小亮斑，足以在 JPEG 缩图里取样。
            dst.fill(0x08)
            for (y in 400 until 432) {
                val start = (y * FrelitRaw.WIDTH + 400) * 2
                dst.fill(0x18, start, start + 32 * 2)
            }
            // 右下角的 Bayer 单元，每一帧都不同。
            dst[dst.lastIndex - 1] = requests.size.toByte()
            dst[dst.lastIndex] = 0x20
            true
        }

        override fun heartbeat() {}
        override fun effectiveUs(requestedUs: Long) = requestedUs.toFloat()
        override fun close() { buffer = null }
        override fun capture(us: Long, gain: Int, cancel: AtomicBoolean, dst: ByteArray): Boolean {
            assertEquals(4928 * 3264 * 2, dst.size)
            if (buffer == null) buffer = dst else assertSame(buffer, dst)
            requests += us to gain
            return expose(cancel, dst)
        }
    }

    @Test fun previewThenSaveNewExposureWithoutCameraJpeg() {
        val sensor = Sensor()
        val dir = File(app.cacheDir, "raw-test-${System.nanoTime()}")
        fun checkPreview(bitmap: Bitmap) {
            try {
                assertEquals(1232, bitmap.width)
                assertEquals(816, bitmap.height)
                assertTrue((bitmap.getPixel(50, 50) and 255) in 15..65)
                assertTrue((bitmap.getPixel(104, 104) and 255) > 180)
            } finally {
                bitmap.recycle()
            }
        }
        try {
            FrelitD5100Camera(1, sensor).use { cam ->
                checkPreview(cam.previewFrame(100000, 20, AtomicBoolean())!!)
                var previewed = false
                val photo = cam.capturePhoto(2000000, 115, dir, AtomicBoolean()) { bitmap ->
                    assertFalse(dir.exists())
                    checkPreview(bitmap)
                    previewed = true
                }!!
                assertTrue(previewed)
                assertEquals(listOf(100000L to 20, 2000000L to 115), sensor.requests)
                val jpeg = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                photo.jpegFile.open().use { BitmapFactory.decodeStream(it, null, jpeg) }
                assertEquals(4928, jpeg.outWidth)
                assertEquals(3264, jpeg.outHeight)
                photo.jpegFile.open().use {
                    val options = BitmapFactory.Options().apply { inSampleSize = 4 }
                    checkPreview(checkNotNull(BitmapFactory.decodeStream(it, null, options)))
                }
                val raw = checkNotNull(photo.fitsFile)
                assertEquals(photo.jpegFile.name.removeSuffix(".jpg"), raw.name.removeSuffix(".fits"))
                assertEquals(0L, raw.size % FrelitFits.BLOCK)
                DataInputStream(raw.open()).use { fits ->
                    // FITS 自底向上存放，核对新曝光的最后一个像素和 BZERO。
                    assertEquals(FrelitFits.BLOCK, fits.skipBytes(FrelitFits.BLOCK))
                    assertEquals(0x0808, fits.readShort().toInt() + 32768)
                    val offset = (4928 - 2) * 2
                    assertEquals(offset, fits.skipBytes(offset))
                    assertEquals(0x2002, fits.readShort().toInt() + 32768)
                }
                assertEquals(2, dir.listFiles()!!.size)
                sensor.expose = { _, _ -> false }
                assertNull(cam.capturePhoto(100000, 20, dir, AtomicBoolean()) { fail("复用了旧图") })
                assertEquals(2, dir.listFiles()!!.size)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun diskFailureKeepsSessionButUsbFailureInvalidatesIt() {
        val sensor = Sensor()
        val invalidDir = File.createTempFile("raw-test", ".tmp", app.cacheDir)
        try {
            FrelitD5100Camera(2, sensor).use { cam ->
                var lost = false
                cam.onLinkLost = { lost = true }
                val err = runCatching {
                    cam.capturePhoto(100000, 30, invalidDir, AtomicBoolean()) { it.recycle() }
                }.exceptionOrNull()
                assertTrue(err is IOException && err.message.orEmpty().contains("已收到 RAW14"))
                assertFalse(lost)
                assertNotNull(cam.captureForSolve(500, 50, AtomicBoolean()))
                sensor.expose = { _, _ -> throw IOException("USB disconnected") }
                assertTrue(runCatching { cam.captureForSolve(500, 50, AtomicBoolean()) }.exceptionOrNull() is IOException)
                assertTrue(lost)
                assertFalse(cam.usable)
                assertTrue(runCatching { cam.captureForSolve(500, 50, AtomicBoolean()) }.isFailure)
                assertEquals(3, sensor.requests.size)
            }
        } finally {
            invalidDir.delete()
        }
    }

    @Test fun changingStretchAppliesToNextFrameWithoutReopeningOrChangingExposure() {
        val sensor = Sensor()
        var stretch = RawStretch()
        FrelitD5100Camera(7, sensor) { stretch }.use { cam ->
            fun level(): Int {
                val bitmap = checkNotNull(cam.previewFrame(100000, 20, AtomicBoolean()))
                return try { bitmap.getPixel(50, 50) and 255 } finally { bitmap.recycle() }
            }
            assertEquals(51, level())
            stretch = RawStretch(StretchMode.LINEAR)
            assertEquals(32, level())
            stretch = RawStretch(StretchMode.MANUAL, black = 1800, white = 2824, gamma = 1f)
            assertEquals(64, level())
            assertTrue(cam.usable)
            assertEquals(List(3) { 100000L to 20 }, sensor.requests)
        }
    }

    @Test fun unavailableChosenFolderNeverTriggersExposureOrWritesToDefaultFolder() {
        val sensor = Sensor()
        val tree = DocumentsContract.buildTreeDocumentUri("${app.packageName}.missing.documents", "offline")
        val folder = PhotoFolder(app.contentResolver, tree, "已离线")
        val unused = File(app.cacheDir, "raw-unused-${System.nanoTime()}")
        FrelitD5100Camera(5, sensor).use { cam ->
            val failure = runCatching {
                cam.capturePhoto(100000, 30, unused, AtomicBoolean(), folder = folder) { fail("不可写时已曝光") }
            }.exceptionOrNull()
            assertTrue(failure is IOException && failure.message.orEmpty().contains("目录"))
            assertTrue(sensor.requests.isEmpty())
            assertFalse(unused.exists())
            assertTrue(cam.usable)
        }
    }

    @Test fun rawSessionStopsPreviewAndNeverReusesAnOldFrame() = runBlocking<Unit> {
        val sensor = Sensor()
        FrelitD5100Camera(3, sensor).use { cam ->
            var preview = true
            var busy = true
            val session = FrelitPolarSession(cam, { busy }, { preview }) { preview = false; 123 }
            check(Core.polarDslr.compareAndSet(null, session))
            try {
                suspend fun get(width: Int? = null) = session.sample(app.contentResolver, 2000, width) {}
                assertFalse(session.ready(false))
                assertTrue(runCatching { get() }.exceptionOrNull() is PolarCaptureFailure)
                busy = false
                assertTrue(session.ready(false))
                assertFalse(session.ready(true))
                assertTrue(runCatching { get(4928) }.exceptionOrNull() is PolarCaptureFailure)
                assertTrue(sensor.requests.isEmpty())
                val frame = get()
                assertFalse(preview)
                assertEquals(1232, frame.width)
                assertEquals(816, frame.height)
                assertEquals(4.0, frame.pixelScaleFactor, 0.0)
                assertEquals(255, frame.data.last().toInt() and 255)
                assertEquals(2000000L to 123, sensor.requests.single())
                sensor.expose = { _, dst -> dst.fill(0); false }
                assertTrue(runCatching { get() }.exceptionOrNull() is PolarCaptureFailure)
                assertEquals(255, frame.data.last().toInt() and 255)
                Core.polarDslr.compareAndSet(session, null)
                assertTrue(runCatching { get() }.exceptionOrNull() is PolarCaptureFailure)
                assertEquals(2, sensor.requests.size)
            } finally {
                Core.polarDslr.compareAndSet(session, null)
                session.release()
            }
        }
    }

    @Test fun stopAndDisconnectCancelRealReadFlagAndPreventOverlappingExposures() = runBlocking<Unit> {
        val sensor = Sensor()
        FrelitD5100Camera(4, sensor).use { cam ->
            val session = FrelitPolarSession(cam, { false }, { false }) { 100 }
            check(Core.polarDslr.compareAndSet(null, session))
            try {
                suspend fun read() = session.sample(app.contentResolver, 30000, null) {}
                for (disconnect in listOf(false, true)) {
                    val entered = CompletableDeferred<AtomicBoolean>()
                    sensor.expose = { cancel, _ ->
                        entered.complete(cancel)
                        val end = SystemClock.elapsedRealtime() + 5000
                        while (!cancel.get() && SystemClock.elapsedRealtime() < end) Thread.sleep(10)
                        false
                    }
                    val job = launch {
                        try {
                            read()
                            fail("取消的曝光不能回传")
                        } catch (_: PolarCaptureFailure) {
                            assertTrue(disconnect)
                        }
                    }
                    val flag = withTimeout(3000) { entered.await() }
                    assertTrue(session.occupied)
                    assertTrue(runCatching { read() }.exceptionOrNull() is PolarCaptureFailure)
                    if (disconnect) {
                        Core.polarDslr.compareAndSet(session, null)
                        session.release()
                        job.join()
                    } else job.cancelAndJoin()
                    assertTrue(flag.get())
                    assertFalse(session.reading)
                }
                assertEquals(2, sensor.requests.size)
            } finally {
                Core.polarDslr.compareAndSet(session, null)
                session.release()
            }
        }
    }
}
