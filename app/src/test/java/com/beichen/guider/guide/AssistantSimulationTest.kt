package com.beichen.guider.guide

import com.beichen.guider.sim.*
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** All movements are virtual. These tests never write to the live FrameHub. */
class AssistantSimulationTest {
    @Test fun renderedGuideFramesSeparateSeeingFromPeriodicMotion() {
        val survey = SkySurvey.load { File("src/main/assets", it).inputStream() }
        fun measure(seeing: Double, pe: Double): AssistantReport {
            val c = Scenario(mapOf(
                "guiding" to "false", "altError" to "0", "azError" to "0", "drift" to "0",
                "pe" to pe.toString(), "period" to "120", "seeing" to seeing.toString(),
                "main.seconds" to "124", "main.width" to "96", "main.height" to "96",
                "guide.seconds" to "2", "guide.focal" to "200", "guide.width" to "384", "guide.height" to "288",
            ))
            val points = mutableListOf<DriftPoint>()
            val scale = c.guide.scale
            Observatory(c, survey).next { frame ->
                assertEquals(LockState.MONITOR, frame.state)
                assertEquals(Pulse(), frame.pulse)
                // The detector reports star motion. Positive Dec calibration is a north pointing pulse.
                val measured = frame.measured!!
                points.add(DriftPoint(frame.seconds - 2, measured.east / scale, -measured.north / scale, frame.star!!))
            }
            return analyzeDrift(points, scale, 2000, true)
        }
        val quiet = measure(1.5, 0.0)
        val blurred = measure(10.0, 0.0)
        val worm = measure(1.5, 18.0)
        assertTrue(quiet.toString(), quiet.usable)
        assertTrue(blurred.meanHfd > quiet.meanHfd + .4)
        assertTrue(worm.toString(), worm.usable)
        assertTrue(worm.filteredRange > quiet.filteredRange + 4)
        assertTrue(worm.raMaxRate > quiet.raMaxRate)
        assertTrue(worm.projectedArcMin!! < 1.0)
    }

    @Test fun mechanicalReversalsAndPolarDriftInBothHemispheres() = runBlocking {
        val rate = 360.0 * 3600 / 86164.0905 * 0.5 / 1000 // arcsec/ms
        val scale = 1.5
        val w = doubleArrayOf(-rate / scale, 0.0)
        val n = doubleArrayOf(0.0, rate / scale)
        val star = Star(400.0, 300.0, 48.0, 135, 2.5, 1000.0)
        val modes = mutableSetOf<DecGuideMode>()
        for (lat in listOf(30, -30)) for (az in listOf(-12, 12)) for (ms in listOf(0, 740, 3600)) {
            val c = Scenario(mapOf("latitude" to lat.toString(), "altError" to "0", "azError" to az.toString(),
                "backlash" to (ms * rate).toString(), "guideRate" to "0.5", "pe" to "0", "drift" to "0"))
            val mount = EquatorialMount(c)
            val data = (0..120).map {
                val position = mount.pointing(it.toDouble())
                DriftPoint(it.toDouble(), -position.east / scale, position.north / scale, star)
            }
            val report = analyzeDrift(data, scale, 1000, true)
            assertTrue(report.projectedArcMin!! in 0.2..12.1)
            val start = StarFrame(star, 120000, 800, 600)
            val origin = mount.pointing(120.0)
            val run = runAssistantBacklash(report, start, w, n, 2000, 1000, {}) { dir, pulse, prev, _ ->
                val time = prev.timeMs / 1000.0
                val command = if (dir == 'n') pulse else -pulse
                mount.pulse(time, Offset(north = command * rate), 2000.0)
                val next = prev.timeMs + pulse + 1000L
                val pos = mount.pointing(next / 1000.0) - origin
                prev.copy(star = star.copy(x = star.x + pos.east / scale, y = star.y + pos.north / scale),
                    timeMs = next)
            }
            val r = run.report
            assertEquals(r.backlashNote, "valid", r.backlashState)
            assertNotNull(run.finalFrame)
            assertEquals(ms.toDouble(), r.backlashMs.toDouble(), 8.0)
            assertEquals(ms == 0, r.suggestLowpass2)
            assertEquals(ms == 740, r.canApplyBacklash)
            if (ms > 3000) {
                val direction = requireNotNull(r.suggestDirection)
                modes.add(direction)
                // A pulse in the proposed direction must oppose the measured natural drift.
                assertEquals(origin.north > 0, direction == DecGuideMode.SOUTH)
            } else assertNull(r.suggestDirection)
        }
        assertEquals(setOf(DecGuideMode.NORTH, DecGuideMode.SOUTH), modes)
    }
}
