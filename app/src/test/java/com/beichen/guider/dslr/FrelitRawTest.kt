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
        val raw = writeRaw(w, h) { _, _ -> FrelitRaw.MAX_VALUE }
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
        // R 位=4095，G=1024，B=0，2×2 单元的 R/G/B 应分别反映。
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
            val gray = px and 255
            assertTrue("未过曝的均匀背景不应发白", gray in 15..65)
            assertEquals(gray, (px ushr 16) and 255)
            assertEquals(gray, (px ushr 8) and 255)
        }
    }

    @Test fun skyAndFaintStarsStaySeparatedInPreviewAndJpegWithoutChangingRaw() {
        val w = 160
        val h = 120
        for (sky in listOf(150, 800, 1200, 2000, 8000)) {
            // 星点远少于 0.5%，旧白点会落在带噪声的天光上。
            val raw = writeRaw(w, h) { x, y ->
                when {
                    y < 4 && x < 4 -> sky
                    y < 4 && x < 8 -> sky + 100
                    y < 4 && x < 12 -> sky + 2000
                    y < 4 && x < 16 -> FrelitRaw.MAX_VALUE
                    else -> sky + ((x / 4 + y / 4) % 25) - 12
                }
            }
            val copy = raw.copyOf()
            val levels = FrelitRaw.analyzeLevels(raw, w, h)
            fun checkPixels(argb: IntArray, factor: Int) {
                fun green(x: Int) = (argb[(1 / factor) * (w / factor) + x / factor] ushr 8) and 255
                val skyValue = green(1)
                val faint = green(5)
                val bright = green(9)
                assertTrue("sky=$sky factor=$factor gray=$skyValue", skyValue in 15..65)
                assertTrue("暗星应清晰可见", faint >= skyValue + 45)
                assertTrue("亮星仍有层次", bright > faint && bright < 255)
                assertEquals(255, green(13))
            }
            checkPixels(FrelitRaw.previewArgb(raw, w, h, 4, levels), 4)
            checkPixels(FrelitRaw.superPixelArgb(raw, w, h, levels), 2)
            checkPixels(FrelitRaw.fullArgb(raw, w, h, levels), 1)
            assertTrue("显示拉伸不应改写 FITS 原值", raw.contentEquals(copy))
        }
    }

    @Test fun smallStarsInAnyBayerCellSurviveTheQuarterSizePreview() {
        val raw = writeRaw(80, 80) { x, y ->
            // 相邻四格分别把星放在左上、右上、左下、右下。
            val cell = (y % 4 / 2) * 2 + x % 4 / 2
            if (y < 4 && x / 4 == cell) 2600 else 2000
        }
        val argb = FrelitRaw.previewArgb(raw, 80, 80, 4)
        for (i in 1..3) assertEquals(argb.first(), argb[i])
        for (shift in listOf(0, 8, 16)) {
            val star = (argb[0] ushr shift) and 255
            val sky = (argb[4] ushr shift) and 255
            assertTrue("合并后应保留星点", star > sky + 50)
        }
    }

    @Test fun coloredBackgroundAndSparseRedHighlightsDoNotTintTheSkyOrClippedStars() {
        val raw = writeRaw(160, 120) { x, y ->
            when {
                x < 4 && y < 4 -> FrelitRaw.MAX_VALUE
                x % 2 == 0 && y % 2 == 0 -> if (x < 16 && y < 16) 15000 else 3000
                x % 2 == 1 && y % 2 == 1 -> 1000
                else -> 2000
            }
        }
        val pixels = FrelitRaw.previewArgb(raw, 160, 120, 4)
        assertEquals(0xFFFFFFFF.toInt(), pixels.first())
        val background = pixels.last()
        val green = (background ushr 8) and 255
        assertEquals(green, (background ushr 16) and 255)
        assertEquals(green, background and 255)
        assertTrue(((pixels[1] ushr 16) and 255) > green + 100)
    }

    @Test fun wideDaylightGradientRetainsNormalGammaAndMidtones() {
        val raw = writeRaw(256, 16) { x, _ -> x / 4 * 256 }
        val pixels = FrelitRaw.previewArgb(raw, 256, 16, 4)
        val row = pixels.take(64).map { it and 255 }
        assertTrue(row.zipWithNext().all { (a, b) -> a <= b })
        assertTrue(row[32] in 180..195)
    }

    @Test fun previewPreservesBlackAndWarnsOfTrueOverexposure() {
        for (v in listOf(0, 16000, FrelitRaw.MAX_VALUE)) {
            val raw = writeRaw(16, 16) { _, _ -> v }
            val gray = FrelitRaw.previewArgb(raw, 16, 16, 4).first() and 255
            if (v == 0) assertEquals(0, gray) else assertTrue(gray >= 200)
        }
    }

    @Test fun autoMatchesNinaMidtonesForNormalAndHighMedianFields() {
        // N.I.N.A. 217bd4c9 的 GetStretchMap，BitDepth=14，MAD=8，目标 0.2，裁切 -2.8。
        val offsets = listOf(-50, -33, -25, -10, 0, 10, 25, 50, 100, 1000)
        fun verify(center: Int, reference: List<Int>) {
            val curve = FrelitRaw.Channel(center.toDouble(), 8.0)
            offsets.zip(reference).forEach { (delta, expected) ->
                assertEquals(expected.toDouble(), curve.map(center + delta) * 65535.0, 1.01)
            }
            assertTrue((1..FrelitRaw.MAX_VALUE).all { curve.map(it) >= curve.map(it - 1) })
        }
        verify(2000, listOf(0, 103, 3809, 9742, 13107, 16092, 19989, 25288, 32913, 58476))
        verify(10000, listOf(5929, 7289, 8170, 10557, 13107, 17274, 32975, 65535, 65535, 65535))
    }

    @Test fun autoUsesSeparateBayerMediansAndAbsoluteDeviations() {
        val raw = writeRaw(16, 8) { x, y ->
            val ramp = x / 4 * 2 + y / 4
            when {
                x % 2 == 0 && y % 2 == 0 -> 3000 + ramp
                x % 2 == 1 && y % 2 == 1 -> 1000 + 12 * ramp
                else -> 2000 + 4 * ramp
            }
        }
        val levels = FrelitRaw.displayLevels(raw, 16, 8, RawStretch())
        assertEquals(FrelitRaw.Channel(3003.5, 2.0), levels.red)
        assertEquals(FrelitRaw.Channel(2014.0, 8.0), levels.green)
        assertEquals(FrelitRaw.Channel(1042.0, 24.0), levels.blue)
        assertEquals(1f, levels.skyWeight, 0f)
    }

    @Test fun fixedStretchIgnoresSceneChangesAndManualLevelsAreBounded() {
        val raw = writeRaw(16, 4) { x, _ -> listOf(0, 1000, 2000, 3000)[x / 4] }
        fun ramp(style: RawStretch): List<Int> {
            val lv = FrelitRaw.displayLevels(raw, 16, 4, style)
            return FrelitRaw.previewArgb(raw, 16, 4, 4, lv).map { it and 255 }
        }
        val manual = RawStretch(StretchMode.MANUAL, 1000, 3000, 1f)
        assertEquals(listOf(0, 0, 128, 255), ramp(manual))
        assertEquals(listOf(0, 0, 180, 255), ramp(manual.copy(gamma = 2f)))
        assertEquals(listOf(0, 16, 31, 47), ramp(manual.copy(mode = StretchMode.LINEAR)))
        val invalid = manual.copy(black = 99999, white = -1, gamma = Float.NaN).validated()
        assertEquals(RawStretch(StretchMode.MANUAL, 16382, 16383, 2.2f), invalid)
        assertEquals(listOf(0, 0, 0, 0), ramp(invalid))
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
