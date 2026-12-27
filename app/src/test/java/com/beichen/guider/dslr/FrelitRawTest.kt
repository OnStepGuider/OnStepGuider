package com.beichen.guider.dslr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.roundToLong

class FrelitRawTest {

    private fun writeRaw(width: Int, height: Int, valueAt: (x: Int, y: Int) -> Int): ByteArray {
        val out = ByteArray(width * height * 2)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val v = valueAt(x, y) and 0x3FFF
                val o = (y * width + x) shl 1
                out[o] = (v and 0xFF).toByte()
                out[o + 1] = (v ushr 8).toByte()
            }
        }
        return out
    }

    @Test
    fun sampleReadsLittleEndian14Bit() {
        val raw = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0x40, 0xEF.toByte(), 0x27)
        assertEquals(0x3FFF, FrelitRaw.sample(raw, 0))
        assertEquals(0, FrelitRaw.sample(raw, 1)) // 第 14/15 位被屏蔽
        assertEquals(0x27EF, FrelitRaw.sample(raw, 2))
    }

    @Test fun solveUsesAllBayerSitesWithOriginalScaleAndTime() {
        // 把星点放到原取景降采样会跳过的位置。
        val raw = writeRaw(12, 8) { x, y ->
            when {
                x >= 8 && y >= 4 -> 16383
                x == 7 && y == 3 -> 4100
                else -> 100
            }
        }
        val frame = FrelitRaw.solveFrame(raw, 12, 8, 1234, 2000)
        assertEquals(3, frame.width)
        assertEquals(2, frame.height)
        assertEquals(4.0, frame.pixelScaleFactor, 0.0)
        assertEquals(3234L, frame.timestampMs)
        assertEquals(1234L, frame.seq)
        assertEquals(14, frame.wideBits)
        assertEquals(listOf(400, 1400, 400, 400, 400, 65532), frame.wide!!.map { it.toInt() and 65535 })
        assertEquals(0, frame.data.first().toInt())
        assertTrue((frame.data[1].toInt() and 255) > 0)
        assertEquals(255, frame.data.last().toInt() and 255)
    }

    @Test fun solveDistinguishesDimStarsAboveBrightBackground() {
        val raw = writeRaw(40, 40) { x, y -> if (x < 4 && y < 4) 8060 else 8052 }
        val frame = FrelitRaw.solveFrame(raw, 40, 40, 0L, 1000)
        raw.fill(0)
        assertTrue((frame.data[0].toInt() and 255) > 0)
        assertEquals(0, frame.data[1].toInt())
        assertEquals(8060 * 4, frame.wide!!.first().toInt() and 65535)
    }

    @Test(expected = IllegalArgumentException::class)
    fun solveRejectsTruncatedRaw() {
        FrelitRaw.solveFrame(ByteArray(127), 8, 8, 0L, 1000)
    }

    @Test
    fun analyzeLevelsComputesWhiteBalanceAndPercentile() {
        val w = 16
        val h = 16
        val raw = writeRaw(w, h) { x, y ->
            when {
                (y and 1) == 0 && (x and 1) == 0 -> 100   // R
                (y and 1) == 1 && (x and 1) == 1 -> 50    // B
                else -> 200                               // G
            }
        }
        val lv = FrelitRaw.analyzeLevels(raw, w, h)
        // 99.5 分位 = 200，但白点下限 1024 防止暗帧过度放大
        assertEquals(1024, lv.white)
        assertEquals(2f, lv.wbR, 0.01f)
        assertEquals(3.5f, lv.wbB, 0.01f) // 4.0 被限制在上限
    }

    @Test
    fun previewArgbFactorRespectsRggbAndAlpha() {
        val w = 8
        val h = 8
        val raw = writeRaw(w, h) { _, _ -> 4095 }
        val argb = FrelitRaw.previewArgb(raw, w, h, 2)
        assertEquals(4 * 4, argb.size)
        for (px in argb) {
            assertEquals(0xFF, (px ushr 24) and 0xFF)
            assertEquals(0xFF, (px ushr 16) and 0xFF)
            assertEquals(0xFF, (px ushr 8) and 0xFF)
            assertEquals(0xFF, px and 0xFF)
        }
    }

    @Test
    fun previewArgbMapsChannelsToExpectedColors() {
        val w = 8
        val h = 8
        // R 位=16383，G=8192，B=0，2×2 单元的 R/G/B 应分别反映。
        val raw = writeRaw(w, h) { x, y ->
            when {
                (y and 1) == 0 && (x and 1) == 0 -> 4095
                (y and 1) == 1 && (x and 1) == 1 -> 0
                else -> 1024
            }
        }
        val lv = FrelitRaw.analyzeLevels(raw, w, h)
        val argb = FrelitRaw.previewArgb(raw, w, h, 2, lv)
        val px = argb[0]
        val r = (px ushr 16) and 0xFF
        val b = px and 0xFF
        assertTrue("红色分量应高于蓝色分量 (r=$r b=$b)", r > b)
    }

    @Test
    fun fullArgbBilinearProducesOpaqueGrayForUniformFrame() {
        val w = 6
        val h = 4
        val raw = writeRaw(w, h) { _, _ -> 4095 }
        val argb = FrelitRaw.fullArgb(raw, w, h)
        assertEquals(w * h, argb.size)
        for (px in argb) {
            assertEquals(0xFF, (px ushr 24) and 0xFF)
            assertEquals(0xFF, (px ushr 16) and 0xFF)
            assertEquals(0xFF, (px ushr 8) and 0xFF)
            assertEquals(0xFF, px and 0xFF)
        }
    }

    @Test
    fun fitHeaderIsCardAlignedAndContainsExpectedKeys() {
        val header = FrelitFits.buildHeader(4928, 3264, 30.000007, 100, "2026-12-24T00:00:00")
        assertEquals(0, header.size % 2880)
        val text = String(header, Charsets.US_ASCII)
        val lines = text.chunked(80)
        assertTrue(lines.any { it.trim() == "SIMPLE  =                    T" })
        assertTrue(text.contains("NAXIS1  =")) // NAXIS1 描述符存在
        assertTrue(text.contains("4928"))
        assertTrue(text.contains("3264"))
        assertTrue(text.contains("'RGGB    '"))
        assertTrue(text.contains("BAYERPAT"))
        assertTrue(text.contains("BZERO   =                32768"))
        val cards = text.chunked(80).filter { it.isNotBlank() }
        assertTrue(cards.all { it.length == 80 })
        assertTrue(cards.any { it.startsWith("END") })
    }

    @Test
    fun fitsWriteFlipsRowsAndAppliesZeroPoint() {
        val w = 4
        val h = 3
        val raw = writeRaw(w, h) { x, y -> y * 100 + x }
        val dir = Files.createTempDirectory("frelit-fits").toFile()
        val file = File(dir, "t.fits")
        try {
            FrelitFits.write(raw, w, h, file, 1.5, 100, "2026-12-24T00:00:00")
            val bytes = file.readBytes()
            assertEquals(2880 * 2, bytes.size)
            var pos = 2880
            // FITS 自下而上：先写原始第 2 行
            for (y in h - 1 downTo 0) {
                for (x in 0 until w) {
                    val stored = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                    assertEquals(32768 + y * 100 + x, stored)
                    pos += 2
                }
            }
            // 尾部补齐 2880 块
            assertTrue((pos until bytes.size).all { bytes[it] == 0.toByte() })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exposureAndGainClampMatchDriverLimits() {
        assertEquals(FrelitD5100Camera.MIN_EXPOSURE_US, FrelitD5100Camera.clampExposureUs(0.0))
        assertEquals(250L, FrelitD5100Camera.clampExposureUs(0.00025))
        assertEquals(30_000_000L, FrelitD5100Camera.clampExposureUs(30.0))
        assertEquals(FrelitD5100Camera.MAX_EXPOSURE_US, FrelitD5100Camera.clampExposureUs(99999.0))
        assertEquals(0, FrelitD5100Camera.clampGain(-5))
        assertEquals(300, FrelitD5100Camera.clampGain(800))
        assertTrue(FrelitD5100Camera.isD5100(0x04B0, 0x0429))
        assertTrue(!FrelitD5100Camera.isD5100(0x04B0, 0x0430))
    }
}
