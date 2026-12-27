package com.beichen.guider.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** 合成 libuvc 回调，仍走真实的系统 JPEG、AVC 编码器、MP4 封装和媒体库。 */
class UvcMainSessionTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val w = 640
    private val h = 480
    private val stream = UvcStream(w, h, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO)
    private val data = ByteBuffer.wrap(ByteArray(stream.bytes) { i ->
        val left = i % w < w / 2
        when {
            i < w * h -> if (left) 82 else 41
            i % 2 == 0 -> if (left) 240 else 110
            else -> if (left) 90 else 240
        }.toByte()
    })

    private fun verifyPicture(bitmap: Bitmap) {
        assertEquals(w, bitmap.width)
        assertEquals(h, bitmap.height)
        val red = bitmap.getPixel(w / 4, h / 2)
        val blue = bitmap.getPixel(w * 3 / 4, h / 2)
        assertTrue("左侧应为红色", Color.red(red) > 190 && Color.blue(red) < 50)
        assertTrue("右侧应为蓝色", Color.blue(blue) > 190 && Color.red(blue) < 50)
    }

    private fun remove(output: UvcSaved) {
        if (Build.VERSION.SDK_INT >= 29) app.contentResolver.delete(output.uri, null, null)
        else File(output.path).delete()
    }

    @Test fun fullHdRecordingPreservesBottomRowsWithEncoderPadding() {
        val width = 1920
        val height = 1080
        val y = width * height
        val frame = ByteArray(y * 3 / 2) { 128.toByte() }.apply {
            fill(16, 0, y - width * 32)
            fill(235.toByte(), y - width * 32, y)
        }
        val movie = UvcVideo(app, width, height).use { recorder ->
            repeat(6) { i -> recorder.write(frame, 100_000L * i) }
            recorder.finish()
        }
        try {
            val decoder = MediaMetadataRetriever()
            try {
                decoder.setDataSource(app, movie.uri)
                val bitmap = checkNotNull(decoder.getFrameAtTime(0))
                assertEquals(width, bitmap.width)
                assertEquals(height, bitmap.height)
                assertTrue(Color.green(bitmap.getPixel(960, 1000)) < 40)
                assertTrue(Color.green(bitmap.getPixel(960, 1072)) > 210)
            } finally { decoder.release() }
        } finally { remove(movie) }
    }

    @Test fun colorJpegAndPlayableVideoWithCameraTimestamps() = runBlocking {
        val files = mutableListOf<UvcSaved>()
        val camera = UvcMainSession(app, 42, "测试 UVC")
        try {
            withTimeout(25_000) {
                camera.connected(stream, listOf(w to h))
                camera.state.first { it.stream != null }
                camera.frame(ByteBuffer.allocate(8), stream)
                camera.frame(data, stream.copy())
                delay(80)
                assertNull("不接受旧会话和错误帧长", camera.preview.value)
                camera.frame(data, stream)
                verifyPicture(camera.preview.first { it != null }!!)
                camera.takePhoto()
                camera.state.first { it.capture == UvcCapture.PHOTO }
                camera.frame(data, stream)
                val photo = camera.state.first { !it.busy }
                assertFalse(photo.status, photo.error)
                val jpeg = checkNotNull(photo.lastSaved)
                files.add(jpeg)
                verifyPicture(app.contentResolver.openInputStream(jpeg.uri).use { BitmapFactory.decodeStream(it)!! })

                camera.record()
                camera.state.first { it.capture == UvcCapture.RECORDING }
                val start = SystemClock.elapsedRealtime()
                repeat(22) {
                    delay(85)
                    camera.frame(data, stream)
                }
                camera.stopRecording()
                val elapsed = SystemClock.elapsedRealtime() - start
                val movie = camera.state.first { !it.busy }
                assertFalse(movie.status, movie.error)
                val video = checkNotNull(movie.lastSaved)
                assertNotEquals(jpeg.uri, video.uri)
                files.add(video)
                val decoder = MediaMetadataRetriever()
                try {
                    decoder.setDataSource(app, video.uri)
                    val duration = decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                    assertTrue("视频时长 $duration / 采集 $elapsed", duration in (elapsed - 800)..(elapsed + 500))
                    assertNull(decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                    verifyPicture(checkNotNull(decoder.getFrameAtTime(0)))
                } finally { decoder.release() }
            }
        } finally {
            camera.close()
            files.forEach(::remove)
        }
    }

    @Test fun leavingOrUnpluggingFinalizesRecordingAndEmptyRecordingIsNotPublished() = runBlocking {
        withTimeout(25_000) {
            for (unplug in listOf(false, true)) {
                val camera = UvcMainSession(app, 43, "测试 UVC")
                try {
                    camera.connected(stream, emptyList())
                    camera.state.first { it.stream != null }
                    camera.frame(data, stream)
                    camera.preview.first { it != null }
                    camera.record()
                    camera.state.first { it.busy }
                    camera.stopRecording()
                    assertNull(camera.state.first { !it.busy }.lastSaved)
                    camera.record()
                    camera.state.first { it.busy }
                    repeat(12) {
                        delay(90)
                        camera.frame(data, stream)
                    }
                    if (unplug) camera.close() else camera.setVisible(false)
                    val result = camera.state.first { !it.busy }
                    assertFalse(result.status, result.error)
                    val video = checkNotNull(result.lastSaved)
                    try {
                        val decoder = MediaMetadataRetriever()
                        try {
                            decoder.setDataSource(app, video.uri)
                            verifyPicture(checkNotNull(decoder.getFrameAtTime(0)))
                        } finally { decoder.release() }
                    } finally { remove(video) }
                } finally { camera.close() }
            }
        }
    }
}
