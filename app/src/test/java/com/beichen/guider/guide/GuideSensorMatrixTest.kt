package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.WordAlignment
import com.beichen.guider.camera.astro.qhyLuma
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.Random
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A five-frame, fixed-seed guide sequence. All coordinates and intensities are known before detection. */
@RunWith(Parameterized::class)
class GuideSensorMatrixTest(private val scenario: Case) {
    enum class Sensor(val bits: Int, val left: Boolean = false, val merge: Boolean = false) {
        Y8(8), RAW8(8), RAW10_R(10), RAW10_L(10, true), RAW12_R(12), RAW12_L(12, true),
        RAW14_R(14), RAW14_L(14, true), RAW16(16), BAYER8(8, merge = true),
        BAYER12(12, merge = true), QHY8(8, merge = true)
    }

    enum class Field(val seconds: Double, val gain: Double, val sky: Double, val noise: Double, val sigma: Double) {
        DARK(1.0, 1.0, 0.013, 0.004, 1.8),
        CITY(0.5, 2.4, 0.10, 0.009, 2.4),
        SHORT(0.25, 3.0, 0.035, 0.018, 1.9),
        DEFOCUSED(2.0, 0.6, 0.045, 0.006, 3.0)
    }

    data class Case(val sensor: Sensor, val field: Field, val bin: Int, val dark: Boolean, val seed: Long) {
        override fun toString() = "$sensor-$field-bin$bin-" + (if (dark) "dark" else "raw") + "-s$seed"
    }

    companion object {
        private const val W = 192
        private const val H = 144
        private const val BIAS = 0.025

        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun scenarios() = buildList {
            for (sensor in Sensor.entries) for (field in Field.entries) for (bin in 1..2)
                for (dark in listOf(false, true)) for (seed in listOf(17L, 9043L))
                    add(Case(sensor, field, bin, dark, seed))
        }
    }

    private val sensor = scenario.sensor
    private val field = scenario.field
    private val detector = StarDetector()
    private val x0 = 70.0 + Random(scenario.seed).nextDouble()
    private val y0 = 72.0 + Random(scenario.seed + 1).nextDouble()

    // Generate sensor words independently of the production converter. Flux is a fraction of full
    // scale per second at unit gain. Sky and read noise are synthetic, not a particular camera profile.
    private fun render(index: Int, x: Double, y: Double, flux: Double, dark: Boolean = false): FrameHub.Frame {
        val scale = if (sensor.merge) 2 else 1
        val w = W * scale
        val h = H * scale
        val max = (1 shl sensor.bits) - 1
        val stride = if (sensor.bits == 8) 1 else 2
        val raw = ByteArray(w * h * stride)
        val rng = Random(scenario.seed + index * 1009L)
        val exposure = field.gain * field.seconds
        val signal = DoubleArray(w * h)
        fun star(cx: Double, cy: Double, amplitude: Double) {
            val u = (cx + 0.5) * scale - 0.5
            val v = (cy + 0.5) * scale - 0.5
            val radius = 12 * scale
            val sigma = field.sigma * scale
            for (iy in v.toInt() - radius..v.toInt() + radius) {
                for (ix in u.toInt() - radius..u.toInt() + radius) {
                    val dx = ix - u
                    val dy = iy - v
                    signal[iy * w + ix] += amplitude * exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))
                }
            }
        }
        if (!dark) {
            if (flux > 0) star(x, y, flux)
            star(118.0, 77.0, 2.5) // A brighter, clipped neighbour survives the guide star's disappearance.
        }
        val hot = (30 * w + 37) * scale
        for (i in signal.indices) {
            val level = when {
                i == hot -> 1.0
                dark -> BIAS
                else -> BIAS + (field.sky + signal[i]) * exposure + field.noise * rng.nextGaussian()
            }
            val word = (level * max).roundToInt().coerceIn(0, max) shl (if (sensor.left) 16 - sensor.bits else 0)
            raw[i * stride] = word.toByte()
            if (stride == 2) raw[i * stride + 1] = (word ushr 8).toByte()
        }
        if (sensor == Sensor.Y8) return FrameHub.Frame(raw, W, H, index * 1000L, index.toLong())
        val output = if (sensor == Sensor.QHY8) qhyLuma(raw, w, h, true, 2) else {
            val format = if (stride == 1) AstroFormat("RAW8", false) else
                AstroFormat("RAW16", true, sensor.bits, if (sensor.left) WordAlignment.LEFT else WordAlignment.RIGHT)
            AstroFrameConverter.guideLuma(raw, w, h, sensor.merge, format)
        }
        assertEquals(W, output.width)
        assertEquals(H, output.height)
        assertEquals(sensor.bits, output.wideBits)
        return FrameHub.Frame(output.luma, W, H, index * 1000L, index.toLong(), wide = output.wide,
            wideBits = output.wideBits, sourceWide = output.sourceWide)
    }

    private fun masterDark(): DarkFrameManager.MasterDark {
        val source = render(0, x0, y0, 0.0, dark = true)
        val bytes = source.wide?.let { words ->
            ByteArray(words.size * 2) { (words[it / 2].toInt() ushr (8 * (it % 2))).toByte() }
        } ?: source.data
        return DarkFrameManager.MasterDark(W, H, (field.seconds * 1000).toInt(), (field.gain * 100).toInt(),
            1, 5, bytes, 0L, source.wideBits)
    }

    @Test fun selectTrackLoseAndRecover() {
        val dark = if (scenario.dark) masterDark() else null
        val tracker = MultiStarTracker()
        fun detect(i: Int, dx: Double, dy: Double, flux: Double): Pair<FrameHub.Frame, List<Star>> {
            val raw = render(i, x0 + dx, y0 + dy, flux)
            val frame = if (dark == null) raw else DarkFrameManager.apply(raw, dark.key)
            if (dark != null) assertNotSame("frame $i dark not applied", raw, frame)
            val stars = detector.detect(frame, bin = scenario.bin)
            assertTrue("frame $i failed to flag clipped neighbour $stars",
                stars.any { it.saturated && hypot(it.x - 118.0, it.y - 77.0) < 1.0 })
            return frame to stars
        }

        if (dark != null) DarkFrameManager.setCurrent(dark)
        try {
            val (first, stars) = detect(1, 0.0, 0.0, 0.47)
            val auto = Phd2AutoFind.find(first, detector, searchRegion = 15, extraEdge = 25,
                arcsecPerPixel = 1.0, detectBin = scenario.bin)
            val primary = checkNotNull(auto.primary) {
                "No primary in $scenario, detected $stars, AutoFind $auto"
            }
            assertTrue("wrong primary $primary", hypot(primary.x - x0, primary.y - y0) < 0.45)
            assertTrue(primary.snr.isFinite() && primary.snr >= detector.minSnr && primary.hfd > 0)
            assertEquals(primary, tracker.registerAuto(auto.groupFor(primary, 9), W, H))
            assertFalse(tracker.stars.any { hypot(it.x - 118.0, it.y - 77.0) < 2.0 })

            val moved = tracker.track(detect(2, 1.65, -1.25, 0.47).second)
            assertTrue("lost the moving star", moved.primaryFound && !moved.massRejected)
            assertEquals(1.65, moved.offsetX, 0.45)
            assertEquals(-1.25, moved.offsetY, 0.45)

            val absent = tracker.track(detect(3, 0.0, 0.0, 0.0).second)
            assertFalse("locked background noise", absent.primaryFound)
            assertEquals(0, absent.starsUsed)
            val blown = detect(4, 1.65, -1.25, 2.5).second
            assertFalse("locked a clipped star", tracker.track(blown).primaryFound)
            assertNull(tracker.reacquire(blown, 32.0))

            val returned = detect(5, -20.0, 2.25, 0.47).second
            val recovered = checkNotNull(tracker.reacquire(returned, 32.0)) { "recovery failed $returned" }
            assertTrue("incorrect recovery $recovered", hypot(recovered.x - x0 + 20, recovered.y - y0 - 2.25) < 0.45)
            assertTrue(tracker.track(returned).primaryFound)
        } finally {
            if (dark != null) DarkFrameManager.clearCurrent()
        }
    }
}
