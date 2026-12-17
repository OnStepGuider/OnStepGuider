package com.beichen.guider.camera.astro

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import java.io.File
import kotlin.math.exp
import org.junit.Assert.*
import org.junit.Test

class QhyGuideTest {
    private data class Transfer(val type: Int, val request: Int, val value: Int, val index: Int, val data: ByteArray) {
        val word: Int get() = ((data[0].toInt() and 255) shl 8) or (data[1].toInt() and 255)
    }

    private val calls = mutableListOf<Transfer>()
    private fun protocol(id: Int = 6, color: Int = 0, failAt: Int = -1) =
        Qhy5Protocol { type, request, value, index, data ->
            calls += Transfer(type, request, value, index, data)
            if (request == 0xca) {
                data[0] = id.toByte()
                data[1] = color.toByte()
            }
            if (calls.size == failAt) data.size - 1 else data.size
        }

    private fun asset(path: String) = File("src/main/assets", path).readBytes()
    private fun reg(addr: Int) = calls.last { it.request == 0xbb && it.index == addr }.word

    @Test fun classifiesOnlySupportedUsbPairs() {
        for (pid in listOf(0x0920, 0x0921)) {
            assertEquals(AstroVendor.QHY, AstroVendorRegistry.classifyVendor(0x1618, pid, interfaceClasses = listOf(255)))
            for (cls in listOf(3, 6, 8, 14)) {
                assertNull(AstroVendorRegistry.classifyVendor(0x1618, pid, interfaceClasses = listOf(cls)))
            }
            assertNull(AstroVendorRegistry.classifyVendor(0x1618, pid, productName = "PoleMaster"))
            assertNull(AstroVendorRegistry.classifyVendor(0x1618, pid, productName = "QHY Focuser"))
        }
        for (pid in listOf(0x0901, 0x0290, 0x0291, 0x6000, 0x0940)) {
            assertNull(AstroVendorRegistry.classifyVendor(0x1618, pid))
        }
    }

    @Test fun bootIsLimitedToVerifiedVolatileImage() {
        val image = asset(Qhy5Protocol.FIRMWARE)
        val driver = protocol()
        assertTrue(runCatching { driver.boot(0x1618, 0x0921, image) }.isFailure)
        assertTrue(runCatching { driver.boot(0x04b4, 0x0920, image) }.isFailure)
        assertTrue(runCatching { driver.boot(0x1618, 0x0920, image.copyOf(100)) }.isFailure)
        assertTrue(calls.isEmpty())
        driver.boot(0x1618, 0x0920, image)
        assertTrue(calls.all { it.type == 0x40 && it.request == 0xa0 && it.index == 0 })
        assertEquals(listOf(1, 0), calls.filter { it.value == 0xe600 }.map { it.data.single().toInt() })
        val memory = ByteArray(image.size)
        for (call in calls.drop(1).dropLast(1)) {
            assertTrue(call.data.size in 1..64)
            call.data.copyInto(memory, call.value)
        }
        assertArrayEquals(image, memory)
        assertArrayEquals(byteArrayOf(0x18, 0x16, 0x21, 9), memory.copyOfRange(0x1f08, 0x1f0c))
    }

    @Test fun incompleteBootDoesNotRunPartialFirmware() {
        val driver = protocol(failAt = 4)
        assertTrue(runCatching { driver.boot(0x1618, 0x0920, asset(Qhy5Protocol.FIRMWARE)) }.isFailure)
        assertEquals(4, calls.size)
        assertEquals(1, calls.count { it.value == 0xe600 })
    }

    @Test fun readsEepromBeforeDecidingWhichSensorToWrite() {
        assertEquals(QhySensor.M001, protocol(1).identify())
        assertEquals(QhySensor.M034, protocol(6).identify())
        assertEquals(QhySensor.M034_COLOR, protocol(6, 1).identify())
        assertTrue(runCatching { protocol(5).identify() }.isFailure)
        assertTrue(runCatching { protocol(6, 2).identify() }.isFailure)
        assertTrue(runCatching { protocol(failAt = calls.size + 1).identify() }.isFailure)
        assertTrue(calls.all { it.type == 0xc0 && it.request == 0xca && it.index == 16 && it.data.size == 16 })
    }

    @Test fun qhy5LProgramsRaw8SequencerAndExposure() {
        val p = protocol(6, 1)
        val sensor = p.identify()
        p.initialize(sensor, ::asset)
        assertEquals(276, calls.count { it.index == 0x3086 })
        assertEquals(3150, reg(0x300c))
        assertEquals(1280, reg(0x3008) - reg(0x3004) + 1)
        assertEquals(960, reg(0x3006) - reg(0x3002) + 1)
        p.configure(sensor, 2_000_000, 0)
        assertEquals(15238, reg(0x3012))
        assertEquals(32, reg(0x305e))
        p.start()
        assertEquals(0xb3, calls.last().request)
        assertEquals(100, calls.last().data.single().toInt())
        p.configure(sensor, 30_000_000, 1000)
        assertEquals(65000, reg(0x3012))
        assertEquals(124, reg(0x305e))
        assertArrayEquals(byteArrayOf(0, 0, 0x53, 0xdd.toByte()), calls.last().data)
        p.configure(sensor, 100_000, 200)
        assertEquals(762, reg(0x3012))
        assertArrayEquals(ByteArray(4), calls.last { it.request == 0xc1 }.data)
        val profile = ActiveCameraProfile.fromAstro(sensor.caps())
        assertEquals(3.75, profile.sdkPixelSizeUm!!, 0.001)
        assertTrue(sensor.caps().isColor)
        assertEquals(listOf(1, 2, 4), profile.supportedBins)
    }

    @Test fun qhy5IIUsesSeparateRegistersAndTiming() {
        val p = protocol(1)
        val sensor = p.identify()
        p.initialize(sensor) { error("M001 无需 M034 时序表") }
        p.configure(sensor, 1_000_000, 0)
        assertEquals(1023, reg(3))
        assertEquals(7963, reg(9))
        assertEquals(8, reg(0x35))
        p.configure(sensor, 2_000_000, 1000)
        assertEquals(15000, reg(9))
        assertEquals(0x67, reg(0x35))
        assertArrayEquals(byteArrayOf(0, 0, 0, 116), calls.last().data)
        assertTrue(calls.none { it.index == 0x3086 })
        assertEquals(5.2, sensor.caps().pixelSizeUm, 0.001)
    }

    @Test fun preservesFrameBoundariesAcrossPacketsAndDiscardsIncompleteData() {
        val trailer = byteArrayOf(0xaa.toByte(), 0x11, 0xcc.toByte(), 0xee.toByte(), 12)
        val data = ByteArray(32) { it.toByte() }
        val frame = data + trailer
        val frames = QhyFrames(data.size)
        var count = 0
        fun add(bytes: ByteArray) = frames.accept(bytes, bytes.size) {
            assertArrayEquals(data, it.copyOf(data.size))
            count++
        }
        add(data.copyOf(10) + trailer)
        add(frame + frame.copyOf(34))
        add(frame.copyOfRange(34, frame.size))
        add(data.copyOf(10) + trailer + frame)
        assertEquals(3, count)
        add(data)
        frames.reset()
        add(trailer)
        assertEquals(3, count)
    }

    @Test fun syntheticStarSurvivesPacketAssemblyAndGuideDetection() {
        for (sensor in QhySensor.entries) {
            val caps = sensor.caps()
            val width = caps.sensorWidth
            val height = caps.sensorHeight
            val n = width * height
            val frame = ByteArray(n + 5) { 12 }
            val cx = 819
            val cy = 321
            for (dy in -12..12) for (dx in -12..12) {
                val adu = 12 + 190 * exp(-(dx * dx + dy * dy) / 8.0)
                frame[(cy + dy) * width + cx + dx] = adu.toInt().toByte()
            }
            byteArrayOf(-86, 17, -52, -18, 1).copyInto(frame, n)
            val stream = QhyFrames(n)
            var delivered = false
            for (start in frame.indices step 16384) {
                val packet = frame.copyOfRange(start, minOf(frame.size, start + 16384))
                stream.accept(packet, packet.size) { raw ->
                    val luma = qhyLuma(raw, width, height, sensor.color, 1)
                    val f = FrameHub.Frame(luma.luma, width, height, 0, 1, luma.lsbScale)
                    val star = StarDetector().detect(f).single()
                    assertEquals(cx.toDouble(), star.x, 0.6)
                    assertEquals(cy.toDouble(), star.y, 0.6)
                    delivered = true
                }
            }
            assertTrue(sensor.model, delivered)
        }
    }

    @Test fun fullFrameWithSeparateUsbTrailerAndSoftwareBins() {
        val image = ByteArray(1280 * 960) { if (it % 2 == 0) 0 else 0xff.toByte() }
        val frames = QhyFrames(image.size)
        var delivered = false
        val packet = image.copyOf(16384)
        repeat(75) { frames.accept(packet, packet.size) { fail("缺少帧尾") } }
        frames.accept(byteArrayOf(-86, 17, -52, -18, 0), 5) { raw ->
            delivered = true
            val mono = qhyLuma(raw, 1280, 960, false, 1)
            assertArrayEquals(image, mono.luma)
            for (bin in listOf(1, 2, 4)) {
                val gray = qhyLuma(raw, 1280, 960, true, bin)
                assertEquals(1280 / bin, gray.width)
                assertEquals(960 / bin, gray.height)
                assertTrue(gray.luma.all { it == 128.toByte() })
            }
        }
        assertTrue(delivered)
    }
}
