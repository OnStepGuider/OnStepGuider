package com.beichen.guider.guide

import android.os.SystemClock
import android.util.Log
import com.beichen.guider.camera.FrameHub
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.exp
import kotlin.math.roundToInt

/** 走 ART 和实际帧结构，不连接 USB 或架台。 */
class AutoFindDeviceTest {
    @Test fun fullHdFindsIsolatedStarWithoutMutatingPreviewOrRawSamples() {
        val width = 1920
        val height = 1080
        val raw = ShortArray(width * height) { 2048 }
        fun source(x: Int, value: Int) {
            for (dy in -18..18) for (dx in -18..18) {
                val v = 2048 + (value - 2048) * exp(-(dx * dx + dy * dy) / 12.5)
                raw[(540 + dy) * width + x + dx] = v.roundToInt().coerceAtMost(65532).toShort()
            }
        }
        source(260, 91_000)
        source(593, 44_000)
        source(960, 51_000)
        source(978, 49_000)
        source(1450, 30_000)
        val data = ByteArray(raw.size) { (raw[it].toInt() ushr 8).toByte() }
        val checksum = raw.contentHashCode() to data.contentHashCode()
        val detector = StarDetector().apply { minHfd = 1.5; minSnr = 6.0 }
        val frame = FrameHub.Frame(data, width, height, 0, 1, wide = raw, wideBits = 14)
        for (f in listOf(frame, frame.copy(wide = null, wideBits = 0, uvcSamples = 1))) {
            val before = SystemClock.elapsedRealtime()
            val result = Phd2AutoFind.find(f, detector, 15, 25, 1.0)
            val ms = SystemClock.elapsedRealtime() - before
            Log.i("AutoFindTest", "1920x1080 bits=${f.wideBits.takeIf { it > 0 } ?: 8} took ${ms}ms")
            val chosen = checkNotNull(result.primary) { result.toString() }
            assertEquals(593.0, chosen.x, .1)
            assertEquals(2, result.groupFor(chosen, 9).size)
            assertTrue(result.crowded >= 2)
            assertTrue(result.saturated > 0)
            assertEquals(checksum, raw.contentHashCode() to data.contentHashCode())
        }
    }
}
