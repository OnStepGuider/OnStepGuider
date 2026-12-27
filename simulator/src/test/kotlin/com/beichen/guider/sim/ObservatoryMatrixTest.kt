package com.beichen.guider.sim

import com.beichen.guider.guide.StarDetector
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.abs

/** Run both virtual shutters against the bundled sky survey. No USB, wall clock or external star files. */
@RunWith(Parameterized::class)
class ObservatoryMatrixTest(private val scene: Case) {
    enum class Sky(val brightness: Double, val moon: Int, val seeing: Double) {
        DARK(21.5, 0, 2.0), SUBURB(20.0, 0, 3.0), MOON(21.5, 95, 3.5), CITY(16.5, 0, 5.0)
    }

    enum class Mode(val angle: Int, val drops: Int, val guiding: Boolean) {
        GUIDED(12, 0, true), MONITOR(97, 0, false), GAPS(-34, 3, true), CROP(12, 0, true)
    }

    data class Case(val target: String, val sky: Sky, val mode: Mode, val seed: Int) {
        override fun toString() = "$target-$sky-$mode-s$seed"
    }

    companion object {
        private val survey by lazy { desktopSurvey() }

        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun scenarios() = buildList {
            for ((i, target) in Scenario.targets.keys.withIndex()) {
                for (sky in Sky.entries) for (mode in Mode.entries) {
                    if (mode == Mode.CROP && target != "M31") continue
                    add(Case(target, sky, mode, 321 + i))
                }
            }
        }
    }

    @Test fun observeWithMainAndGuideScopes() {
        val (target, sky, mode, seed) = scene
        val crop = mode == Mode.CROP
        val width = if (crop) 320 else 384
        val height = if (crop) 240 else 288
        val config = Scenario(Scenario.target(target) + mapOf(
            "sky" to sky.brightness.toString(), "seeing" to sky.seeing.toString(),
            "moon" to if (sky.moon > 0) "manual" else "off",
            "illumination" to sky.moon.toString(), "moonDistance" to "25", "moonAlt" to "50",
            "seed" to seed.toString(), "guiding" to mode.guiding.toString(),
            "pe" to "18", "period" to "100", "altError" to "10", "azError" to "-16", "backlash" to "3",
            "dropEvery" to mode.drops.toString(), "guide.angle" to mode.angle.toString(),
            "guide.width" to width.toString(), "guide.height" to height.toString(), "guide.focal" to "55",
            "guide.seconds" to "1", "guide.well" to "12000",
            "main.width" to "288", "main.height" to "192", "main.seconds" to "4"
        ))
        val rig = Observatory(config, survey)
        val readings = mutableListOf<GuideReading>()
        val photos = List(2) { rig.next { readings.add(it) } }
        assertEquals(8, readings.size)
        assertEquals(listOf(4.0, 8.0), photos.map { it.seconds })
        assertEquals(listOf(4L, 8L), photos.map { it.guide.index })
        for (photo in photos) {
            assertTrue(photo.main.trailRms.isFinite() && photo.main.trailRms >= 0.0)
            assertTrue(photo.main.backgroundElectrons > 0)
            assertEquals(288 * 192, photo.main.raw16.size)
            assertEquals(config.epochMs + (photo.seconds * 1000).toLong(), photo.main.frame.timestampMs)
        }

        var locked = 0
        var gaps = 0
        for ((i, r) in readings.withIndex()) {
            val frame = (i + 1).toLong()
            assertEquals(frame, r.index)
            assertEquals(frame.toDouble(), r.seconds, 1e-8)
            if (mode.drops > 0 && frame % mode.drops == 0L) {
                gaps++
                assertEquals(LockState.DROPPED, r.state)
                assertNull(r.exposure)
                assertNull(r.star)
                assertEquals(Pulse(), r.pulse)
                continue
            }
            val exposure = checkNotNull(r.exposure) { "Missing guide image at $frame" }
            assertEquals(config.epochMs + 1000 * frame, exposure.frame.timestampMs)
            assertEquals(width * height, exposure.raw16.size)
            assertTrue(exposure.backgroundElectrons > 0)
            if (r.state == LockState.LOST) {
                assertNull(r.star)
                assertEquals(Pulse(), r.pulse)
                continue
            }
            val star = checkNotNull(r.star)
            if (locked == 0) assertFalse("chose a clipped star at $frame", star.saturated)
            locked++
            assertTrue(star.snr.isFinite() && star.snr >= 4)
            assertTrue(checkNotNull(r.measured).length.isFinite())
            assertEquals(if (mode.guiding) LockState.LOCKED else LockState.MONITOR, r.state)
            if (!mode.guiding) assertEquals(Pulse(), r.pulse)
            assertTrue(abs(r.pulse.raMs) <= 1000 && abs(r.pulse.decMs) <= 1000)
        }
        assertEquals((8 - locked).toLong(), photos.last().lost)
        if (crop) {
            // Same optics, seed and 12-degree rotation as GUIDED. This crop of M31 has no detectable guide star.
            assertTrue(StarDetector().detect(readings.first().exposure!!.frame).isEmpty())
            assertTrue("Unexpected lock in $scene at ${readings.firstOrNull { it.star != null }?.star}",
                readings.all { it.state == LockState.LOST && it.pulse == Pulse() })
            assertNull(photos.last().rms)
            return
        }
        assertTrue("lost lock $scene " + readings.map { it.state }, locked >= 7 - gaps)
        assertTrue(checkNotNull(photos.last().rms).isFinite())
        if (mode == Mode.GAPS) {
            assertEquals(2, gaps)
            assertEquals(LockState.LOCKED, readings[3].state)
            assertEquals(LockState.LOCKED, readings[6].state)
        }
    }
}
