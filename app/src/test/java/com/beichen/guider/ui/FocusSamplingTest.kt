package com.beichen.guider.ui

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcFocusRequest
import com.beichen.guider.camera.astro.AstroCameraCapabilities
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.AstroPhoto
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.camera.astro.WordAlignment
import com.beichen.guider.focus.FocusSubject
import com.beichen.guider.polar.PolarCaptureFailure
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FocusSamplingTest {
    private fun field(sigma: Double = 1.6, peak: Int = 180, scale: Double = 1.0): FrameHub.Frame {
        val stars = listOf(41.2 to 48.3, 146.4 to 90.1, 91.9 to 139.7)
        val pixels = ByteArray(192 * 192) { i ->
            val flux = stars.mapIndexed { index, (x, y) ->
                val dx = i % 192 - x
                val dy = i / 192 - y
                (if (index == 0) peak else 180) * exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))
            }.sum()
            (20 + flux.roundToInt()).coerceAtMost(235).toByte()
        }
        return FrameHub.Frame(pixels, 192, 192, 1, 1, pixelScaleFactor = scale)
    }

    @Test fun hfrUsesSensorPixelsAndAReplayWithDifferentTimestampsIsRejected() {
        val meter = FocusMeter()
        val sharp = field()
        val value = meter.measure(sharp)
        assertEquals(3, value.stars)
        assertEquals(FocusSubject.STARS, value.subject)
        assertEquals(1.17741 * 1.6, value.value, 0.2)
        assertTrue(meter.measure(field(sigma = 2.4)).value > value.value)
        val replay = sharp.copy(data = sharp.data.copyOf(), timestampMs = 2, seq = 2)
        assertTrue(runCatching { meter.measure(replay) }.exceptionOrNull() is IllegalStateException)
        assertEquals(value.value * 4, FocusMeter().measure(field(scale = 4.0)).value, 0.001)
    }

    @Test fun objectUsesLinearRaw14OrJpegLumaAndExpandsLimitedUvc() {
        val y = byteArrayOf(0, 16, 89, 162.toByte(), 235.toByte(), -1)
        val frame = FrameHub.Frame(y, 3, 2, 0, 1)
        assertSame(y, frame.objectLuma(false))
        assertArrayEquals(byteArrayOf(0, 0, 85, 170.toByte(), -1, -1), frame.objectLuma(true))
        val wide = shortArrayOf(0, 256, 32767, -32768, -256, -4)
        assertArrayEquals(byteArrayOf(0, 1, 127, -128, -1, -1),
            frame.copy(wide = wide, wideBits = 14).objectLuma(false))
    }

    @Test fun terrestrialSceneDoesNotRequireStarsAndReturnsSameScoreAcrossCameras() {
        val board = ByteArray(192 * 192) { if ((it / 192 / 16 + it % 192 / 16) % 2 == 0) 48 else 200.toByte() }
        val frame = FrameHub.Frame(board, 192, 192, 0, 1)
        val meter = FocusMeter(FocusSubject.OBJECT)
        val result = meter.measure(frame)
        assertEquals(FocusSubject.OBJECT, result.subject)
        assertEquals(0, result.stars)
        assertTrue(result.value.isFinite() && result.value > 0)
        assertTrue(runCatching { meter.measure(frame.copy(seq = 2)) }.isFailure)
        val wide = ShortArray(board.size) { (board[it].toInt() shl 8).toShort() }
        assertEquals(result, FocusMeter(FocusSubject.OBJECT).measure(
            frame.copy(data = ByteArray(board.size), wide = wide, wideBits = 14)))
        val caps = AstroCameraCapabilities(AstroVendor.QHY, "QHY", 384, 384, 4.0, true, 1000, 3000000, 0, 100)
        // 彩色 QHY 可以不报告具体拜耳顺序。完整 2×2 的平均值应恰好还原棋盘亮度。
        val raw = ByteArray(384 * 384) {
            val base = board[it / 384 / 2 * 192 + it % 384 / 2].toInt()
            (base + if (it % 2 == 0) 16 else -16).toByte()
        }
        val photo = AstroPhoto(raw, 384, 384, false, null, 0)
        assertEquals(result, FocusMeter(FocusSubject.OBJECT).measure(photo, caps))
        val blank = frame.copy(data = ByteArray(board.size) { 235.toByte() })
        assertTrue(runCatching { meter.measure(blank, uvc = true) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun highBitDepthUsesDeclaredAlignmentAndBayerDoesNotCreateTexture() {
        for (left in listOf(false, true)) {
            val format = AstroFormat("RAW16", true, 12, if (left) WordAlignment.LEFT else WordAlignment.RIGHT)
            val bytes = ByteArray(96 * 96 * 2)
            for (i in 0 until 96 * 96) {
                val v = if ((i % 2) == (i / 96 % 2)) 512 else 3072
                val word = if (left) v shl 4 else v
                bytes[i * 2] = word.toByte()
                bytes[i * 2 + 1] = (word ushr 8).toByte()
            }
            val raw = AstroPhoto(bytes, 96, 96, true, "BGGR", 0, format)
            val bayer = raw.focusLuma(false)
            assertEquals(48, bayer.width)
            assertTrue(bayer.luma.all { it.toInt() == 112 })
            val mono = raw.copy(bayer = null).focusLuma(false)
            assertEquals(96, mono.width)
            assertEquals(32, mono.luma.first().toInt())
            assertEquals(192, mono.luma[1].toInt() and 255)
        }
    }

    @Test fun shortPtpShutterMustBeConfirmedBeforeExposure() = runBlocking {
        var reads = 0
        confirmFocusShutter(4) { if (++reads == 1) 1.0 else 1.0 / 250 }
        assertEquals(2, reads)
        confirmFocusShutter(1000) { 1.0 }
        for (actual in listOf(null, 1.0 / 125, Double.NaN)) {
            val failure = runCatching { confirmFocusShutter(4) { actual } }.exceptionOrNull()
            assertTrue(failure is PolarCaptureFailure && failure.message.orEmpty().contains("未触发快门"))
        }
    }

    @Test fun clippedOrEmptyScenesAndInvalidMeasurementsStopTheScan() {
        val meter = FocusMeter()
        val clipped = field(peak = 500)
        assertTrue(runCatching { meter.measure(clipped, uvc = true) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { meter.measure(clipped.copy(data = ByteArray(192 * 192))) }.isFailure)
        for (hfr in listOf(null, 0.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(runCatching { meter.reading(hfr, 3) }.isFailure)
        }
        assertTrue(runCatching { meter.reading(1.5, 2) }.isFailure)
    }

    @Test fun uvcWaitsForTwoNewFramesAndSettlingThenCopiesOnlyCentralLuma() = runBlocking {
        val request = UvcFocusRequest(100_000)
        val w = 772
        val h = 770
        val nv21 = ByteArray(w * h * 3 / 2)
        for (time in listOf(90_000L, 100_000L, 120_000L, 120_000L, 110_000L, 200_000L, 340_000L)) {
            request.offer(nv21, w, h, time)
            assertFalse(request.result.isCompleted)
        }
        nv21[w + 2] = 37
        nv21[w * 768 + 769] = 99
        request.offer(nv21, w, h, 360_000)
        assertTrue(request.result.isCompleted)
        nv21.fill(5)
        request.offer(nv21, w, h, 460_000)
        val frame = request.result.await()
        assertEquals(768 * 768, frame.data.size)
        assertEquals(37, frame.data.first().toInt())
        assertEquals(99, frame.data.last().toInt())
        assertEquals(360_000L, frame.seq)
    }

    @Test fun slowUvcStillDiscardsFirstTwoFrames() {
        val request = UvcFocusRequest(0)
        repeat(2) { request.offer(ByteArray(24), 4, 4, (it + 1) * 500_000L) }
        assertFalse(request.result.isCompleted)
        request.offer(ByteArray(24), 4, 4, 1_500_000L)
        assertTrue(request.result.isCompleted)
    }
}
