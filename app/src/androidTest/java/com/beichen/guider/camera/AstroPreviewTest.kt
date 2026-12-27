package com.beichen.guider.camera

import android.graphics.Bitmap
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.AstroPhoto
import com.beichen.guider.camera.astro.previewBitmap
import com.beichen.guider.camera.astro.toupFormat
import com.beichen.guider.guide.StarDetector
import kotlin.math.exp
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

/** 运行实际的图谱格式转换、检星和 Bitmap 显示，USB 输入用合成 RAW 代替。 */
class AstroPreviewTest {
    private fun Bitmap.grey(x: Int, y: Int) = getPixel(x, y) and 255

    @Test fun toupTekRaw12StarVisibleEvenWhenTheHighBytesAreIdentical() {
        val w = 160
        val h = 120
        for (leftAligned in listOf(false, true)) {
            val format = toupFormat(true, true, intArrayOf(2, 12, if (leftAligned) 1 else 0), 1)
            val raw = ByteArray(w * h * 2)
            for (i in 0 until w * h) {
                val x = i % w - 80
                val y = i / w - 60
                val value = 96 + (14 * exp(-(x * x + y * y) / 5.0)).roundToInt()
                val word = if (leftAligned) value shl 4 else value
                raw[i * 2] = word.toByte()
                raw[i * 2 + 1] = (word shr 8).toByte()
            }
            val source = AstroFrameConverter.guideLuma(raw, w, h, false, format)
            assertTrue(source.luma.all { it.toInt() == 6 })
            val frame = FrameHub.Frame(source.luma, w, h, 0, 1, wide = source.wide, wideBits = source.wideBits)
            val detector = StarDetector()
            val original = detector.detect(frame)
            assertEquals(1, original.size)
            assertFalse(original.first().saturated)
            val bitmap = FrameRender.toBitmap(frame)
            try {
                val star = bitmap.grey(80, 60)
                val sky = bitmap.grey(10, 10)
                assertTrue("图谱 RAW12 预览亮度，星点 $star，背景 $sky", star - sky >= 80)
                assertEquals(original, detector.detect(frame))
                assertTrue(frame.data.all { it.toInt() == 6 })
            } finally { bitmap.recycle() }
        }
    }

    @Test fun mainCameraPreviewKeepsStarsBetweenDecimatedPixels() {
        val w = 1280
        val h = 960
        val raw = ByteArray(w * h * 2)
        val index = 481 * w + 641
        raw[index * 2 + 1] = 8
        val photo = AstroPhoto(raw, w, h, true, null, 0)
        val bitmap = photo.previewBitmap()
        try {
            assertTrue(bitmap.grey(320, 240) > bitmap.grey(0, 0) + 80)
            assertEquals(2048, photo.sample(index))
        } finally { bitmap.recycle() }
    }

    @Test fun bayerPreviewIncludesEveryCfaSiteAndThePartialLastBlock() {
        val w = 2433
        val h = 65
        val raw = ByteArray(w * h)
        for (i in 0..3) {
            val x = 128 + i * 4 + i % 2 + 2
            val y = 32 + i / 2 + 2
            raw[y * w + x] = 240.toByte()
        }
        raw[raw.lastIndex] = 240.toByte()
        val bmp = AstroPhoto(raw, w, h, false, "RGGB", 0).previewBitmap()
        try {
            for (x in 32..35) assertTrue(bmp.grey(x, 8) > 80)
            assertTrue(bmp.grey(bmp.width - 1, bmp.height - 1) > 80)
        } finally { bmp.recycle() }
    }

    @Test fun uvcWhitePointRemainsIndependentOfAstroPreview() {
        val frame = FrameHub.Frame(ByteArray(100) { 30 }, 10, 10, 0, 1, uvcSamples = 5)
        val auto = FrameRender.toBitmap(frame)
        val manual = FrameRender.toBitmap(frame, 150)
        try {
            assertEquals(127, auto.grey(0, 0))
            assertEquals(51, manual.grey(0, 0))
        } finally {
            auto.recycle()
            manual.recycle()
        }
    }
}
