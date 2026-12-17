package com.beichen.guider.polar

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 端到端单测：合成一张带高斯星点的灰度图 → StarDetector 提星点 → 三角形匹配 → 反解中心。
 * 验证「真实链路」（除相机硬件外）能把视场中心解回已知值。
 */
class PlateSolveEndToEndTest {

    private val W = 640
    private val H = 480

    /** 在已知中心附近生成星表星，并按像素尺度投影到图像，画成高斯点 */
    private fun synth(
        centerRa: Double, centerDec: Double,
        cat: StarCatalog,
        pixelScaleArcsec: Double,
        rotDeg: Double,
        outLuma: ByteArray,
    ): Pair<List<PlateSolveMath.CatPoint>, Double> {
        val approx = PlateSolveMath.RaDec(centerRa, centerDec)
        val scalePxPerRad = (pixelScaleArcsec / 3600.0) * (180.0 / Math.PI) // rad→px: 1rad = (180/pi)deg, /degPerPx
        // 更直接：px = deg / (arcsec/3600) = deg*3600/arcsec；rad→deg=180/pi
        val pxPerRad = (180.0 / Math.PI) * 3600.0 / pixelScaleArcsec
        val rot = Math.toRadians(rotDeg)
        val cr = cos(rot); val sr = sin(rot)
        // 取中心附近最亮的星（2"/px × 640px ≈ 0.36° 视场，取 0.16° 半径）
        val near = cat.query(centerRa, centerDec, 0.16, maxStars = 30)
        val catPts = ArrayList<PlateSolveMath.CatPoint>()
        for (s in near) {
            val xy = PlateSolveMath.project(approx, s.raDeg, s.decDeg)
            if (!xy.x.isFinite()) continue
            var u = xy.x * pxPerRad
            var v = xy.y * pxPerRad
            val px = cr * u - sr * v + W / 2.0
            val py = sr * u + cr * v + H / 2.0
            if (px < 12 || px > W - 12 || py < 12 || py > H - 12) continue
            drawStar(outLuma, px.toInt(), py.toInt(), (200 - s.mag * 12).toInt().coerceIn(90, 250))
            catPts.add(PlateSolveMath.CatPoint(xy, s.raDeg, s.decDeg, s.mag))
        }
        return catPts to pxPerRad
    }

    private fun drawStar(luma: ByteArray, cx: Int, cy: Int, peak: Int) {
        val r = 3
        for (dy in -r..r) for (dx in -r..r) {
            val x = cx + dx; val y = cy + dy
            if (x < 0 || x >= W || y < 0 || y >= H) continue
            val d2 = dx * dx + dy * dy
            val v = (peak * kotlin.math.exp(-d2 / 2.0)).toInt()
            val i = y * W + x
            if (v > (luma[i].toInt() and 0xFF)) luma[i] = v.coerceAtMost(255).toByte()
        }
    }

    @Test
    fun endToEnd_recoversCenter() {
        // 构造一个小型合成星表：中心 RA=120 Dec=55，周围按已知 RA/Dec 撒 20 颗星
        val centerRa = 120.0; val centerDec = 55.0
        val n = 24
        val ras = FloatArray(n); val decs = FloatArray(n); val mags = FloatArray(n)
        for (i in 0 until n) {
            val ang = i * 2.399963
            val r = 0.14 * sqrt((i + 1.0) / n)
            ras[i] = (centerRa + r * cos(ang) / cos(Math.toRadians(centerDec))).toFloat()
            decs[i] = (centerDec + r * sin(ang)).toFloat()
            mags[i] = (4.0 + i * 0.15).toFloat()
        }
        val cat = StarCatalog.fromArrays(ras, decs, mags, magLimit = 9.0)

        val luma = ByteArray(W * H) // 背景 0
        val pixelScale = 2.0 // arcsec/px
        val (catPts, _) = synth(centerRa, centerDec, cat, pixelScale, rotDeg = 23.0, luma)

        CatalogPlateSolver.injectForTest(cat)
        try {
            val solver = CatalogPlateSolver()
            val solved = checkNotNull(solver.solve(luma, W, H, 412.53, 4.0, 1, centerRa, centerDec)) {
                solver.lastNote
            }
            val star = checkNotNull(solved.referenceStar(null))
            val position = checkNotNull(solved.wcs?.pixel(star.raDeg, star.decDeg))
            assertTrue((luma[position.y.toInt() * W + position.x.toInt()].toInt() and 255) > 15)
            assertEquals(solved.matchedStars.last(), solved.referenceStar(solved.matchedStars.last()))
            assertEquals(centerDec, solved.center.decDeg, 0.002)
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }

        // StarDetector 提星点
        val det = StarDetector()
        det.minSnr = 5.0
        det.minMass = 10.0
        val frame = FrameHub.Frame(luma, W, H, 0L, 0L)
        val stars = det.detect(frame, maxStars = 12)
        assertTrue("应检出多颗星，实际 ${stars.size}", stars.size >= 4)

        val imgPts = stars.take(10).map { PlateSolveMath.Xy(it.x, it.y) }
        val approx = PlateSolveMath.RaDec(centerRa, centerDec)
        val best = listOf(false, true).mapNotNull { m ->
            PlateSolveMath.solve(imgPts, catPts, approx, PlateSolveMath.Xy(W / 2.0, H / 2.0),
                tolPix = 4.0, mirror = m)
        }.maxByOrNull { it.matched }

        assertNotNull(best)
        assertTrue("至少匹配 4 颗，实际 ${best!!.matched}", best.matched >= 4)
        assertEquals(centerRa, best.center.raDeg, 0.2)
        assertEquals(centerDec, best.center.decDeg, 0.2)
    }
}
