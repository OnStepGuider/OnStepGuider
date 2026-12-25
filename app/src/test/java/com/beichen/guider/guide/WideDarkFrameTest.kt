package com.beichen.guider.guide

import com.beichen.guider.camera.FrameGate
import com.beichen.guider.camera.DarkSource
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcDenoise
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.WordAlignment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WideDarkFrameTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dm = DarkFrameManager

    @After fun reset() {
        FrameHub.framePreprocess = null
        FrameHub.onPreviewOnly = null
        FrameHub.onNewFrame = null
        FrameHub.resetGateStateForTest()
        FrameHub.configureUvc(UvcDenoise())
        dm.clearCurrent()
    }

    private fun key(f: FrameHub.Frame) = dm.key(f, 2000, 150, 1)

    private fun wide(vararg v: Int, bits: Int = 12): FrameHub.Frame =
        FrameHub.Frame(ByteArray(v.size) { (v[it] ushr 8).toByte() }, v.size, 1, 0L, 0L,
            wide = ShortArray(v.size) { v[it].toShort() }, wideBits = bits, darkSource = "camera-A")

    private fun combine(vararg frames: FrameHub.Frame) = runBlocking {
        DarkFrameStack(tmp.root, key(frames.first())).use { stack ->
            frames.forEach(stack::add)
            stack.combine()
        }
    }

    private fun publish(f: FrameHub.Frame) {
        FrameHub.resetPushThrottleForTest()
        FrameHub.push(f.data, f.width, f.height, f.lsbScale, f.wide, f.wideBits, f.darkSource)
    }

    @Test fun toupTekFixedPatternRemovedBeforeStarDetectionAndPreview() {
        val w = 320
        val h = 240
        fun gaussian(x: Int, y: Int) = exp(-(x*x + y*y) / 5.0)
        fun image(star: Boolean): FrameHub.Frame {
            val raw = ByteArray(w * h * 2)
            val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (y in 0 until h) for (x in 0 until w) {
                val fixed = (3000 * gaussian(x - 160, y - 120)).roundToInt()
                val real = if (star) (1201 * gaussian(x - 84, y - 80)).roundToInt() else 0
                buffer.put((245 + fixed + real).toShort())
            }
            val f = AstroFrameConverter.grey16ToLuma(raw, w, h, 12, WordAlignment.RIGHT)
            return FrameHub.Frame(f.luma, w, h, 0L, 0L, f.lsbScale,
                wide = f.wide, wideBits = f.wideBits, darkSource = "camera-A")
        }
        val dark = image(false)
        val detector = StarDetector()
        assertEquals(1, detector.detect(dark).size)
        val master = combine(dark, dark, dark)
        assertTrue(dm.save(tmp.root, master))
        assertEquals(3, master.frameCount)
        dm.clearCurrent()
        val library = DarkFrameManager.Library(tmp.root)
        FrameHub.framePreprocess = { f ->
            library.select(key(f), true)
            dm.apply(f, key(f))
        }
        var preview: FrameHub.Frame? = null
        FrameHub.onNewFrame = { preview = it }
        publish(dark)
        val corrected = FrameHub.latest!!
        assertSame(corrected, preview)
        assertTrue(corrected.data.all { it.toInt() == 0 })
        assertTrue(corrected.wide!!.all { it.toInt() == 0 })
        assertTrue(detector.detect(corrected).isEmpty())
        assertEquals(1, detector.detect(dark).size)

        val light = image(true)
        publish(light)
        val result = FrameHub.latest!!
        val star = detector.detect(result).single()
        assertEquals(84.0, star.x, 0.1)
        assertEquals(80.0, star.y, 0.1)
        assertEquals(1201 shl 4, result.wide!![80*w+84].toInt())
        assertEquals(1201 ushr 4, result.data[80*w+84].toInt() and 255)
        assertEquals(12, result.wideBits)
        assertEquals("camera-A", result.darkSource)

        // 拍第二组暗场时，已启用的旧暗场不能再扣一次。
        FrameHub.configureUvc(UvcDenoise(), rawDark = true)
        publish(dark)
        assertArrayEquals(dark.data, FrameHub.latest!!.data)
        assertArrayEquals(dark.wide, FrameHub.latest!!.wide)
    }

    @Test fun wideMedianAndSubtractionKeepLowBitsAndClampUnsignedValues() {
        // 0x00f0, 0x0100, 0x0210 逐字节取中值会错误地得到 0x0110。
        val master = combine(wide(240, 60000, 65520), wide(256, 48000, 65520), wide(528, 416, 65520))
        dm.setCurrent(master)
        val light = wide(272, 65152, 32)
        val result = dm.apply(light, key(light))
        assertArrayEquals(shortArrayOf(16, 17152, 0), result.wide)
        assertArrayEquals(byteArrayOf(0, 67, 0), result.data)
        assertEquals(32, light.wide!![2].toInt())
        assertEquals(1, light.data[0].toInt())
        // 偶数帧取两个样本平均，需先扩展成 Int。
        for (bits in listOf(12, 14, 16)) {
            val even = combine(wide(65520, 240, bits = bits), wide(65504, 256, bits = bits))
            dm.setCurrent(even)
            val input = wide(65520, 256, bits = bits)
            val diff = dm.apply(input, key(input))
            assertArrayEquals(shortArrayOf(8, 8), diff.wide)
            assertArrayEquals(byteArrayOf(0, 0), diff.data)
        }
    }

    @Test fun rawDarkSelectionUsesActualBitDepthAndSensorAfterRestart() {
        val f = wide(40000, 480)
        val small = FrameHub.Frame(byteArrayOf(4, 20, 7), 2, 1, 0, 0)
        val old = combine(small, small, small)
        val full = combine(f, f, f)
        val other = full.copy(darkSource = "camera-B")
        for (master in listOf(old, full, other)) assertTrue(dm.save(tmp.root, master))
        assertEquals(3, dm.listLibrary(tmp.root).size)
        val library = DarkFrameManager.Library(tmp.root)
        library.select(key(small), true)
        assertArrayEquals(byteArrayOf(0, 0, 7), dm.apply(small, key(small)).data)
        assertSame(f, dm.apply(f, key(f)))
        library.select(key(f), true)
        assertArrayEquals(shortArrayOf(0, 0), dm.apply(f, key(f)).wide)
        assertSame(small, dm.apply(small, key(small)))
        assertSame(f, dm.apply(f, key(f).copy(gain = 151)))
        assertSame(f, dm.apply(f, key(f).copy(bin = 2)))
        library.select(key(f), false)
        assertSame(f, dm.apply(f, key(f)))
        library.select(key(f), true)
        assertArrayEquals(shortArrayOf(0, 0), dm.apply(f, key(f)).wide)
        assertNull(dm.load(tmp.root, key(f).copy(wideBits = 14)))
        assertNull(dm.load(tmp.root, key(f).copy(darkSource = "camera-C")))
        assertNull(dm.load(tmp.root, key(f).copy(exposureMs = 2002)))
        assertNotNull(dm.load(tmp.root, key(f).copy(exposureMs = 2001)))
        assertTrue(library.remove(dm.current()!!))
        assertNull(dm.load(tmp.root, key(f)))
        assertNotNull(dm.load(tmp.root, key(small)))
        assertNotNull(dm.load(tmp.root, other.key))
    }

    @Test fun incompleteOrMixedWidthCaptureIsRejectedAndScratchRemoved() {
        val f = wide(65520, 16)
        for (bad in listOf(f.copy(wide = null), f.copy(wide = shortArrayOf(1)),
                f.copy(wideBits = 14), f.copy(width = 1), f.copy(darkSource = "camera-B"))) {
            assertThrows(IllegalArgumentException::class.java) { combine(f, bad) }
        }
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    @Test fun identifiedEightBitCamerasAndProfilesSurviveRestartWithoutLegacyFallback() {
        val a = DarkSource.usb(1, 2, "uvc", "serial-A")
        val b = DarkSource.usb(1, 2, "uvc", "serial-B")
        assertEquals(a, DarkSource.usb(1, 2, "uvc", "serial-A"))
        assertNotEquals(a, b)
        assertNotEquals(DarkSource.usb(1, 2, "uvc", null), DarkSource.usb(1, 2, "uvc", null))
        val old = FrameHub.Frame(byteArrayOf(4, 4), 2, 1, 0, 1)
        val frame = old.copy(darkSource = a)
        val k = key(frame)
        val library = DarkFrameManager.Library(tmp.root)
        assertTrue(library.store(combine(old)))
        assertNull(dm.load(tmp.root, k))
        val setups = listOf(k to 11, k.copy(darkSource = b) to 46, k.copy(profile = "80/400") to 33)
        for ((id, value) in setups) {
            val raw = frame.copy(data = ByteArray(2) { value.toByte() }, darkSource = id.darkSource)
            val m = runBlocking { DarkFrameStack(tmp.root, id).use { s -> s.add(raw); s.combine() } }
            assertTrue(library.store(m))
        }
        dm.clearCurrent()
        val restored = DarkFrameManager.Library(tmp.root)
        for ((id, value) in setups) {
            restored.select(id, true)
            val f = frame.copy(data = byteArrayOf(60, 60), darkSource = id.darkSource)
            assertEquals(60 - value, dm.apply(f, id).data[0].toInt())
        }
        assertEquals(4, dm.listLibrary(tmp.root).size)
        assertTrue(restored.remove(dm.current()!!))
        assertNull(dm.load(tmp.root, setups.last().first))
        assertNotNull(dm.load(tmp.root, k))
        assertNotNull(dm.load(tmp.root, key(old)))
        val wide = wide(320)
        val master = combine(wide)
        assertTrue(library.store(master.copy(profile = "A")))
        assertNull(dm.load(tmp.root, key(wide).copy(profile = "B")))
        assertArrayEquals(master.data, dm.load(tmp.root, key(wide).copy(profile = "A"))!!.data)
    }

    @Test fun pulsePreviewUsesCorrectedPixelsWithoutPublishingGuideFrame() {
        val dark = wide(256, 160)
        dm.setCurrent(combine(dark))
        FrameHub.framePreprocess = { dm.apply(it, key(it)) }
        var preview: FrameHub.Frame? = null
        FrameHub.onPreviewOnly = { preview = it }
        FrameHub.resetGateStateForTest()
        FrameHub.setFrameGate(object : FrameGate {
            override val label = "continuous"
            override val continuousExposureMs = 10L
            override fun stopCapture() = false
            override fun startCapture() = false
        })
        FrameHub.stopCaptureForPulse()
        publish(wide(528, 80))
        assertNull(FrameHub.latest)
        assertArrayEquals(shortArrayOf(272, 0), preview!!.wide)
        assertArrayEquals(byteArrayOf(1, 0), preview!!.data)
    }
}
