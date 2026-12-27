package com.beichen.guider.guide

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.util.Prefs
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class UvcSamplingTest {
    private val low = UvcMode("usb-A", 320, 240)
    private val mid = UvcMode("usb-A", 640, 480)
    private val high = UvcMode("usb-A", 960, 540)

    @Test fun relativeScaleUsesFinestSamplingAndAnAnchorWorksInEitherDirection() {
        val table = UvcScaleTable()
        assertEquals(UvcScale(2.0, 1.0, false, false), table.scale(mid, 2.0))
        table.anchor(mid, 2.5)
        assertEquals(UvcScale(2.5, 1.0, false, true), table.scale(mid, 2.0))
        assertTrue(table.link(mid, high, 1.5, 1.5))
        assertTrue(table.link(low, mid, 2.0, 2.0))
        assertEquals(UvcScale(5.0, 1.0, true, true), table.scale(low, 2.0))
        assertEquals(UvcScale(2.5, 2.0, true, true), table.scale(mid, 2.0))
        assertEquals(5.0 / 3, table.scale(high, 2.0).arcsecPerPixel, 1e-8)
        table.anchor(mid, null)
        assertEquals(UvcScale(6.0, 1.0, true, false), table.scale(low, 2.0))
        assertEquals(UvcScale(3.0, 2.0, true, false), table.scale(mid, 2.0))
        assertEquals(UvcScale(2.0, 3.0, true, false), table.scale(high, 2.0))
    }

    @Test fun cropKeepsOriginalSearchWindowAndMeasuredSamplingIsCapped() {
        val table = UvcScaleTable()
        assertTrue(table.link(low, mid, 1.004, 0.998))
        assertEquals(15, table.scale(mid, 3.0).searchLimit(15))
        assertTrue(table.link(mid, high, 2.99, 3.01))
        val fine = table.scale(high, 3.0)
        assertEquals(45, fine.searchLimit(15))
        assertEquals(50, fine.searchLimit(22))
        assertEquals(50, fine.searchLimit(50))
        assertEquals(15, fine.copy(matched = false).searchLimit(15))
        assertEquals(15, fine.copy(density = 0.25).searchLimit(15))
    }

    @Test fun inconsistentMeasurementsCannotRewriteAnExistingLoop() {
        val table = UvcScaleTable()
        assertTrue(table.link(low, mid, 2.0, 2.0))
        assertTrue(table.link(mid, high, 1.5, 1.5))
        val saved = table.scale(high, 2.5)
        repeat(10) { assertTrue(table.link(high, low, 0.332, 0.333)) }
        assertFalse(table.link(high, low, 0.4, 0.4))
        assertFalse(table.link(low, high, 3.0, 2.9))
        assertFalse(table.link(low, low, 1.0, 1.0))
        assertFalse(table.link(low, high.copy(source = "usb-B"), 3.0, 3.0))
        for (bad in listOf(0.0, 0.19, 5.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(table.link(low, high, bad, bad))
        }
        for (bad in listOf(0.0, -1.0, 601.0, Double.NaN)) {
            assertThrows(IllegalArgumentException::class.java) { table.anchor(high, bad) }
        }
        assertEquals(saved, table.scale(high, 2.5))
    }

    @Test fun disconnectedPairDoesNotInheritAnUnrelatedAnchor() {
        val table = UvcScaleTable()
        table.anchor(low, 4.0)
        assertTrue(table.link(low, mid, 2.0, 2.0))
        val other = high.copy(width = 1920, height = 1080)
        assertTrue(table.link(high, other, 2.0, 2.0))
        assertEquals(UvcScale(2.0, 2.0, true, false), table.scale(other, 2.0))
        assertFalse(table.scale(mid, 2.0).matched)
    }

    @Test fun calibrationUsesActualModeEvenWhenPreferencesSayAuto() {
        val auto = "200.0|3.75|1|0.5|0|0,0.002,0,0,0.002"
        val actual = "$auto,${mid.calibrationKey}"
        assertTrue(mid.acceptsCalibration(actual))
        assertFalse(low.acceptsCalibration(actual))
        assertFalse(mid.copy(source = "usb-B").acceptsCalibration(actual))
        assertFalse(mid.acceptsCalibration(auto))
        assertTrue(mid.acceptsCalibration("200.0|3.75|1|0.5|640|480,0.002,0,0,0.002"))
    }

    // 仅替代 Android 的偏好读取。星点、帧序列、检星和两次比对均走真实路径。
    private class Settings : ContextWrapper(null) {
        @Volatile var focal = 200f
        @Volatile var pixel = 3.75f
        @Volatile var bin = 1
        private val storage = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when {
                method.name == "contains" -> false
                args[0] == "focal_mm" -> focal
                args[0] == "pixel_um" -> pixel
                args[0] == "binning" -> bin
                else -> args[1]
            }
        } as SharedPreferences
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int) = storage
    }

    private class Rig(scope: CoroutineScope) {
        val settings = Settings()
        val prefs = Prefs(settings)
        val messages = CopyOnWriteArrayList<String>()
        val frames = ConcurrentLinkedQueue<FrameHub.Frame>()
        val reads = AtomicInteger()
        val sampling = UvcSampling(scope, prefs, { messages.add(it) }) {
            frames.poll().also { reads.incrementAndGet() }
        }

        fun ready(mode: UvcMode, attachment: String = "port-1") =
            sampling.ready(attachment, mode.source, mode.width, mode.height)

        suspend fun waitForFirstRead() {
            while (reads.get() == 0) delay(5)
        }
    }

    private fun exercise(block: suspend Rig.() -> Unit) = runBlocking {
        withTimeout(3_000) {
            val rig = Rig(this)
            try {
                rig.ready(low)
                rig.block()
            } finally {
                rig.sampling.clear()
            }
        }
    }

    private fun field(mode: UvcMode, seq: Long, scale: Int, blank: Boolean = false): FrameHub.Frame {
        val pixels = ByteArray(mode.width * mode.height) { 15 }
        if (!blank) for ((x, y) in listOf(-64 to 31, -49 to -39, 54 to 46, 68 to -22)) {
            val cx = mode.width / 2 + x * scale
            val cy = mode.height / 2 + y * scale
            val radius = 7 * scale
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val signal = 149 * exp(-(dx * dx + dy * dy) / (3.5 * scale * scale))
                pixels[(cy + dy) * mode.width + cx + dx] = (15 + signal.roundToInt()).toByte()
            }
        }
        return FrameHub.Frame(pixels, mode.width, mode.height, System.currentTimeMillis(), seq,
            darkSource = mode.source, uvcSamples = 4)
    }

    @Test fun twoFreshFramesConfirmTheAnchorAndIgnoreWrongSourcesAndOldSequences() = exercise {
        assertTrue(sampling.setAnchor(low, 6.0))
        sampling.beforeChange(field(low, 10, 1), "port-1")
        val image = field(high, 14, 3)
        frames.addAll(listOf(image.copy(seq = 10), image.copy(seq = 11, darkSource = "usb-B"),
            image.copy(seq = 12, uvcSamples = 0), field(mid, 13, 2), image, image.copy(seq = 15)))
        ready(high)
        sampling.awaitMeasurement()
        assertTrue(frames.isEmpty())
        assertEquals(1, messages.size)
        val scale = checkNotNull(sampling.scale())
        assertTrue(scale.matched && scale.anchored)
        assertEquals(2.0, scale.arcsecPerPixel, 0.005)
        assertEquals(45, scale.searchLimit(15))
        assertFalse(sampling.setAnchor(low, 5.0))
        assertTrue(sampling.setAnchor(high, null))
        assertEquals(prefs.pixelScale, sampling.scale()!!.arcsecPerPixel, 1e-8)
    }

    @Test fun repeatingOneFrameCannotConfirmAndFourAttemptsEndTheMeasurement() = exercise {
        sampling.beforeChange(field(low, 1, 1), "port-1")
        val one = field(mid, 2, 2)
        val blank = field(mid, 3, 2, blank = true)
        frames.addAll(listOf(one, one, one, blank, blank.copy(seq = 4), blank.copy(seq = 5)))
        ready(mid)
        sampling.awaitMeasurement()
        assertEquals(6, reads.get())
        assertEquals(1, messages.size)
        assertEquals(UvcScale(prefs.pixelScale, 1.0, false, false), sampling.scale())
    }

    @Test fun aCropIsMeasuredButTwoDisagreeingFramesAreNot() = exercise {
        sampling.beforeChange(field(low, 1, 1), "port-1")
        frames.addAll(listOf(field(mid, 2, 1), field(mid, 3, 1)))
        ready(mid)
        sampling.awaitMeasurement()
        assertEquals(UvcScale(prefs.pixelScale, 1.0, true, false), sampling.scale())
        sampling.beforeChange(field(mid, 3, 1), "port-1")
        frames.addAll(listOf(field(high, 4, 2), field(high, 5, 3)))
        ready(high)
        sampling.awaitMeasurement()
        assertFalse(sampling.scale()!!.matched)
        assertEquals(2, messages.size)
    }

    @Test fun invalidSnapshotDifferentAttachmentAndUnplugCannotLinkAcrossStreams() = exercise {
        val valid = field(low, 1, 1)
        for (old in listOf(null, valid.copy(darkSource = "usb-B"), valid.copy(uvcSamples = 0), field(mid, 1, 2))) {
            ready(low)
            sampling.beforeChange(old, "port-1")
            ready(mid)
            sampling.awaitMeasurement()
            assertFalse(sampling.scale()!!.matched)
        }
        for ((key, mode) in listOf("port-2" to mid, "port-1" to mid.copy(source = "usb-B"))) {
            ready(low)
            assertTrue(sampling.setAnchor(low, 6.0))
            sampling.beforeChange(valid, "port-1")
            ready(mode, key)
            sampling.awaitMeasurement()
            assertFalse(sampling.scale()!!.matched)
            ready(low)
            assertFalse(sampling.scale()!!.anchored)
        }
        assertEquals(0, reads.get())
        assertTrue(messages.isEmpty())
    }

    @Test fun changingOpticsInvalidatesTheOldImageAndInFlightResults() = exercise {
        assertTrue(sampling.setAnchor(low, 6.0))
        settings.focal = 350f
        assertNull(sampling.scale())
        sampling.beforeChange(field(low, 1, 1), "port-1")
        ready(mid)
        sampling.awaitMeasurement()
        assertEquals(0, reads.get())
        assertFalse(sampling.scale()!!.anchored)
        sampling.beforeChange(field(mid, 2, 2), "port-1")
        frames.add(field(high, 3, 3))
        ready(high)
        waitForFirstRead()
        assertFalse(sampling.setAnchor(high, 2.0))
        settings.bin = 2
        frames.add(field(high, 4, 3))
        sampling.awaitMeasurement()
        assertNull(sampling.scale())
        assertTrue(messages.isEmpty())
        ready(high)
        assertEquals(UvcScale(prefs.pixelScale, 1.0, false, false), sampling.scale())
        settings.pixel = 2.5f
        assertNull(sampling.scale())
    }

    @Test fun fastSecondChangeCancelsTheFirstPairAndOnlyPublishesTheLastMeasurement() = exercise {
        assertTrue(sampling.setAnchor(low, 6.0))
        val middle = field(mid, 2, 2)
        sampling.beforeChange(field(low, 1, 1), "port-1")
        frames.add(middle)
        ready(mid)
        waitForFirstRead()
        sampling.beforeChange(middle, "port-1")
        frames.addAll(listOf(field(high, 3, 3), field(high, 4, 3)))
        ready(high)
        sampling.awaitMeasurement()
        val scale = checkNotNull(sampling.scale())
        assertTrue(scale.matched)
        assertFalse(scale.anchored)
        assertEquals(1.5, scale.density, 0.005)
        assertEquals(1, messages.size)
    }

    @Test fun disconnectCancelsPendingWorkAndClearsCalibrationOfThePreviousAttachment() = exercise {
        assertTrue(sampling.setAnchor(low, 6.0))
        sampling.beforeChange(field(low, 1, 1), "port-1")
        frames.add(field(mid, 2, 2))
        ready(mid)
        waitForFirstRead()
        sampling.clear()
        assertNull(sampling.scale())
        assertNull(sampling.current)
        ready(low)
        assertFalse(sampling.scale()!!.anchored)
        assertTrue(messages.isEmpty())
    }
}
