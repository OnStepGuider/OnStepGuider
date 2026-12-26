package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.WordAlignment
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Subpixel centres are intentional. A symmetric star hides the 249 -> 250 discontinuity. */
class StationaryStarTest {
    private val raw8 = AstroFormat("RAW8", false)
    private val formats = listOf(null, raw8) + listOf(10, 12, 14, 16).flatMap { bits ->
        listOf(WordAlignment.RIGHT, WordAlignment.LEFT).map { AstroFormat("RAW16", true, bits, it) }
    }

    // RAW8 peaks 249 and 250 use the exact A=240 and A=241 images from docs/STAR_COMPARISON.md.
    private fun render(
        peak: Int, format: AstroFormat? = raw8, shift: Int = 0, w: Int = 96, h: Int = 96,
        phaseX: Double = 0.25, phaseY: Double = 0.0, companion: Boolean = false,
    ): FrameHub.Frame {
        val bits = format?.bits ?: 8
        val stride = if (bits == 8) 1 else 2
        val sky = 10 shl (bits - 8)
        val denom = 2 * 3.25 * 3.25
        val amplitude = if (bits == 8) peak - sky + 1.0 else (peak - sky) / exp(-(phaseX * phaseX + phaseY * phaseY) / denom)
        val bytes = ByteArray(w * h * stride)
        for (i in 0 until w * h) {
            val x = i % w - (w / 2 + phaseX + shift)
            val y = i / w - (h / 2 + phaseY)
            val adjacent = if (companion) 0.12 * exp(-((x-4.5)*(x-4.5) + (y+1.2)*(y+1.2)) / (2 * 1.4 * 1.4)) else 0.0
            val raw = (sky + amplitude * (exp(-(x*x + y*y) / denom) + adjacent)).roundToInt().coerceAtMost((1 shl bits) - 1)
            val word = if (format?.alignment == WordAlignment.LEFT) raw shl (16 - bits) else raw
            bytes[i * stride] = word.toByte()
            if (stride == 2) bytes[i * stride + 1] = (word ushr 8).toByte()
        }
        if (format == null) return FrameHub.Frame(bytes, w, h, 0, 0)
        val f = AstroFrameConverter.guideLuma(bytes, w, h, false, format)
        return FrameHub.Frame(f.luma, w, h, 0, 0, lsbScale = f.lsbScale, wide = f.wide,
            wideBits = f.wideBits, sourceWide = f.sourceWide)
    }

    private fun detect(frame: FrameHub.Frame, limit: Int = 0): Star {
        val detector = StarDetector().apply {
            minSnr = 6.0
            saturation = StarSaturation(limit, preferredPercent = 75)
        }
        return detector.detect(frame).single()
    }

    @Test fun raw8CentroidAcrossThreshold() {
        val reference = detect(render(249))
        for (peak in 240..255) {
            val s = detect(render(peak))
            assertEquals(peak, s.sourcePeak!!.value)
            assertEquals(peak >= 250, s.saturated)
            // Quantization moves this synthetic star <0.005 px with a consistent aperture.
            assertEquals("RAW8 peak=$peak", 0.0, hypot(s.x - reference.x, s.y - reference.y), 0.01)
        }
        // Continue beyond full scale. At these phases the clipped core grows from 8 to 9 pixels.
        for ((x, y) in listOf(0.45 to 0.05, 0.65 to 0.25, 0.25 to 0.75)) {
            var previous = detect(render(255, phaseX = x, phaseY = y))
            for (peak in 256..330) {
                val s = detect(render(peak, phaseX = x, phaseY = y))
                assertTrue(s.saturated)
                val step = hypot(s.x - previous.x, s.y - previous.y)
                assertEquals("RAW8 phase=($x,$y) unclipped peak=$peak", 0.0, step, 0.04)
                previous = s
            }
        }
    }

    @Test fun effectiveBitDepthsStayContinuous() {
        val jumps = mutableListOf<String>()
        for (format in formats) {
            val bits = format?.bits ?: 8
            val threshold = 64000 shr (16 - bits)
            val before = detect(render(threshold - 1, format))
            val after = detect(render(threshold, format))
            assertEquals(StarPeak(threshold, (1 shl bits) - 1), after.sourcePeak)
            assertFalse(before.saturated)
            assertTrue(after.saturated)
            val delta = hypot(after.x - before.x, after.y - before.y)
            val ratio = after.mass / before.mass
            if (delta > 0.01 || ratio !in 0.98..1.02)
                jumps.add("$format delta=$delta massRatio=$ratio")
        }
        assertTrue(jumps.toString(), jumps.isEmpty())
    }

    @Test fun thresholdOnlyChangesClassification() {
        val frame = render(250)
        val control = detect(frame, 100)
        assertFalse(control.saturated)
        for (limit in listOf(0, 80, 93, 98)) {
            val s = detect(frame, limit)
            assertTrue(s.saturated)
            assertEquals("limit=$limit", control.x, s.x, 1e-9)
            assertEquals(control.y, s.y, 1e-9)
            assertEquals(control.mass, s.mass, 1e-6)
            assertEquals(control.hfd, s.hfd, 1e-9)
            assertEquals(control.snr, s.snr, 1e-9)
        }
    }

    @Test fun raw8NoFalsePulse() = replay()
    @Test fun realMotionStillTracked() = replay(moved = true)
    @Test fun clippedBlendHoldsLockUntilRecovery() = replay(companion = true)

    // Run the production engine with output enabled. Only the OnStep transport is simulated.
    private fun replay(moved: Boolean = false, companion: Boolean = false) = runBlocking {
        val commands = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<String>()
        val client = OnStepClient().apply {
            demoMode = true
            onIo = { if (":MG" in it) commands.add(it) }
        }
        val prefs = Prefs(GuideTestSettings()).apply {
            guideOutput = true
            decCompensation = false
            calibrationRecord = calibrationFingerprint() + ",0.002,0,0,0.002,750,25,25,25,0,10,10,0,0,1"
        }
        val job = Job()
        val engine = GuideEngine(client, CoroutineScope(job + Dispatchers.Default), prefs, onSample = {},
            onStars = { _, _ -> }, onMessage = {}, onState = {})
        suspend fun feed(frame: FrameHub.Frame, done: () -> Boolean) = withTimeout(15000) {
            while (!done()) {
                FrameHub.resetPushThrottleForTest()
                FrameHub.push(frame.data, frame.width, frame.height, frame.lsbScale, frame.wide, frame.wideBits)
                delay(25)
            }
        }
        FrameHub.resetGateStateForTest()
        val previous = GuideDiagnostics.sink
        try {
            GuideDiagnostics.sink = { type, data -> events.add("$type\t$data") }
            assertTrue(engine.restoreCalibration())
            engine.startGuiding()
            fun blend(peak: Int, shift: Int = 0) = render(peak, shift = shift, w = 640, h = 480,
                phaseX = 0.45, phaseY = 0.05, companion = true)
            feed(if (companion) blend(216) else render(249, w = 640, h = 480)) {
                events.count { it.startsWith("correction\t") } >= 6
            }
            assertTrue("baseline $commands", commands.isEmpty())
            if (companion) {
                // The core reaches 13 full-scale pixels. The neighbour shifts the measured
                // centroid by >0.2 px despite both stars being stationary. Keep the original lock.
                val lock = engine.lockPosition()!!.copyOf()
                feed(blend(305)) { events.count { it.startsWith("guide\t") && "\tpeak=255\t" in it } >= 12 }
                assertTrue("Clipped blend generated corrections $commands", commands.isEmpty())
                assertTrue(events.any { "status=clipped" in it })
                assertFalse(events.any { "status=lost" in it })
                assertArrayEquals(lock, engine.lockPosition()!!, 1e-9)
                feed(blend(216, shift = 1)) { commands.any { ":MGe" in it } }
                assertEquals(GuideState.GUIDING, engine.state)
                return@runBlocking
            }
            // Count processed frames, not pushes. Wait past the old seven-frame Mass rejection.
            val peak = if (moved) 248 else 250
            fun samples() = events.filter { it.startsWith("guide\t") && "\tpeak=$peak\t" in it }
            feed(render(peak, shift = if (moved) 1 else 0, w = 640, h = 480)) {
                val rows = samples()
                rows.size >= (if (moved) 2 else 12) && ("status=mass_rejected" in rows.last() ||
                    events.any { it.startsWith("correction\t" + rows.last().split('\t')[1] + "\t") })
            }
            engine.stopAndJoin()
            if (moved) {
                assertTrue("Expected eastward correction after +1 px, got $commands", commands.any { ":MGe" in it })
            } else {
                assertTrue("Stationary star generated corrections $commands", commands.isEmpty())
                assertFalse(events.any { it.startsWith("pulse\t") })
            }
            val rejected = samples().firstOrNull { "status=tracked" !in it }
            assertNull("Lost or rejected measurement: $rejected", rejected)
        } finally {
            engine.stop()
            job.cancelAndJoin()
            GuideDiagnostics.sink = previous
            FrameHub.resetGateStateForTest()
        }
    }
}
