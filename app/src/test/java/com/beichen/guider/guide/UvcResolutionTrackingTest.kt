package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlin.math.exp
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

/** A UVC mode can change the readout area, the sampling, or both. Keep the two cases separate. */
class UvcResolutionTrackingTest {
    private val modes = listOf(640 to 480, 1280 to 720, 1920 to 1080)
    private val detector = StarDetector().apply { minHfd = 1.5 }

    private fun field(w: Int, h: Int, scale: Int, move: Int, sigma: Double = 1.2): FrameHub.Frame {
        val pixels = ByteArray(w * h) { 15 }
        for ((sx, sy) in listOf(0 to 0, -86 to 48, 65 to -54, 90 to 45)) {
            val x = w / 2 + (sx + move) * scale
            val y = h / 2 + sy * scale
            val r = 6 * scale
            for (dy in -r..r) for (dx in -r..r) {
                val d2 = dx * dx + dy * dy
                val signal = (if (sx == 0) 168 else 106) * exp(-d2 / (2.0 * sigma * sigma * scale * scale))
                pixels[(y + dy) * w + x + dx] = (15 + signal.roundToInt()).toByte()
            }
        }
        pixels[w * 65 + 95] = 210.toByte() // A hot pixel must never become a guide candidate.
        return FrameHub.Frame(pixels, w, h, 0L, 1L, uvcSamples = 4)
    }

    @Test fun unchangedPsfAcrossReadoutSizes() {
        for ((w, h) in modes) {
            val tracker = MultiStarTracker()
            for (step in 0..3) {
                val rejected = mutableListOf<String>()
                val stars = detector.detect(field(w, h, 1, step, if (step % 2 == 0) 1.35 else 1.0),
                    onRejected = { s, reason -> rejected.add("$reason HFD=${s.hfd}") })
                assertEquals("${w}x$h step=$step rejected=$rejected", 4, stars.size)
                if (step == 0) tracker.register(stars, w / 2.0, h / 2.0, w, h)
                val result = tracker.track(stars)
                assertTrue(result.primaryFound)
                assertEquals(step.toDouble(), result.offsetX, 0.1)
            }
        }
    }

    @Test fun narrowUvcStarsStillRespectTheConfiguredFloorAndExplainLoss() {
        val frame = field(1920, 1080, 1, 0, sigma = 1.0)
        val stars = detector.detect(frame)
        assertEquals(4, stars.size)
        val tracker = MultiStarTracker()
        tracker.register(stars, 960.0, 540.0, 1920, 1080)
        val trace = GuideDiagnostics.Detection(frame, tracker.primary)
        detector.minHfd = 3.5
        val filtered = detector.detect(frame, onRejected = trace::rejected)
        trace.finish(filtered)
        assertTrue(filtered.isEmpty())
        assertFalse(tracker.track(filtered).primaryFound)
        val fields = trace.fields(lost = true)
        assertTrue(fields.contains("nearestReject=SMALL_HFD"))
        assertTrue(fields.contains("rejectPx=0.0"))
        assertTrue(fields.contains("detectUs="))
        // The UVC fix must not change selection thresholds for other camera sources.
        detector.minHfd = 1.5
        assertTrue(detector.detect(frame.copy(uvcSamples = 0)).isEmpty())
    }

    @Test fun sameSkyMotionStaysLockedAtAllThreeMeasuredSamplings() {
        val base = UvcMode("uvc", 640, 480)
        val reference = detector.detect(field(640, 480, 1, 0))
        val table = UvcScaleTable().apply { anchor(base, 6.0) }
        for ((w, h) in modes) {
            val scale = w / 640
            val stars = detector.detect(field(w, h, scale, 0))
            assertEquals(4, stars.size)
            val mode = UvcMode(base.source, w, h)
            val next = detector.detect(field(w, h, scale, 2))
            if (mode != base) {
                val a = checkNotNull(UvcFieldMatcher.match(reference, stars))
                val b = checkNotNull(UvcFieldMatcher.match(reference, next))
                assertTrue(table.link(base, mode, a.ratio, b.ratio))
            }
            val measured = table.scale(mode, 2.0)
            val tracker = MultiStarTracker()
            tracker.register(stars, w / 2.0, h / 2.0, w, h)
            val smallMove = tracker.track(next)
            assertTrue(smallMove.primaryFound)
            assertEquals(2.0, smallMove.offsetX / scale, 0.1)
            val shifted = detector.detect(field(w, h, scale, 10))
            val result = tracker.track(shifted)
            // At 2x and 3x sampling the same translation leaves the normal 15 px window.
            assertEquals(scale == 1, result.primaryFound)
            if (!result.primaryFound) assertNotNull(tracker.reacquire(shifted, 120.0))

            val guided = MultiStarTracker().apply { verifiedSearchRegion = measured.searchLimit(searchRegion) }
            assertEquals(15 * scale, guided.verifiedSearchRegion)
            guided.register(stars, w / 2.0, h / 2.0, w, h)
            assertTrue(guided.track(next).primaryFound)
            val moved = guided.track(shifted)
            assertTrue(moved.primaryFound)
            assertEquals(scale > 1, moved.verifiedSearch)
            val confirmed = guided.track(shifted)
            assertTrue(confirmed.primaryFound && !confirmed.verifiedSearch)
            assertEquals(60.0, confirmed.offsetX * measured.arcsecPerPixel, 0.2)
        }
    }
}
