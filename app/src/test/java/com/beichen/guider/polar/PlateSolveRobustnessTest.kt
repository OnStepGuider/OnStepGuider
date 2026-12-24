package com.beichen.guider.polar

import com.beichen.guider.guide.StarDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 解算鲁棒性回归（由内置观测仿真矩阵发现）：
 * 1) 亮星野过曝饱和时，饱和星不能一删了之，否则只剩几颗暗星，盲解/局部解直接失败；
 * 2) 图像里只检出较暗星时，星表三角种子不能只取最亮 18 颗，否则候选中心对了也匹配 0 颗。
 */
class PlateSolveRobustnessTest {
    private val pixelUm = 3.0
    private val focalMm = 206.265 * pixelUm / 12.0 // 12"/px
    private val bin = 1

    private fun catalog(): StarCatalog = cached ?: StarCatalog.load(
        File("src/main/assets/catalog/stars_compact.csv"), magLimit = 9.0
    ).also { cached = it }

    private fun drawStar(luma: ByteArray, w: Int, h: Int, cx: Int, cy: Int, peak: Int) {
        val r = 3
        for (dy in -r..r) for (dx in -r..r) {
            val x = cx + dx
            val y = cy + dy
            if (x < 0 || x >= w || y < 0 || y >= h) continue
            val v = (peak * exp(-(dx * dx + dy * dy) / 2.0)).toInt()
            val i = y * w + x
            if (v > (luma[i].toInt() and 0xFF)) luma[i] = v.coerceAtMost(255).toByte()
        }
    }

    /** 画出中心天区最亮的 N 颗星；前 [saturatedCount] 颗过曝到 255，其余保持不饱和。 */
    private fun synthSaturated(
        w: Int, h: Int, ra: Double, dec: Double, count: Int, saturatedCount: Int,
    ): ByteArray {
        val cat = catalog()
        val luma = ByteArray(w * h)
        val approx = PlateSolveMath.RaDec(ra, dec)
        val pxPerRad = (180.0 / Math.PI) * 3600.0 / 12.0
        var drawn = 0
        for (s in cat.query(ra, dec, 2.0, maxStars = 150)) {
            val xy = PlateSolveMath.project(approx, s.raDeg, s.decDeg)
            if (!xy.x.isFinite() || !xy.y.isFinite()) continue
            val px = xy.x * pxPerRad + w / 2.0
            val py = -xy.y * pxPerRad + h / 2.0
            if (px < 18 || px > w - 18 || py < 18 || py > h - 18) continue
            val peak = if (drawn < saturatedCount) 255 else (118 - drawn * 3).coerceAtLeast(75)
            drawStar(luma, w, h, px.toInt(), py.toInt(), peak)
            if (++drawn >= count) break
        }
        assertTrue("合成星图至少要画出 10 颗星，实际 $drawn", drawn >= 10)
        return luma
    }

    @Test fun saturatedBrightFieldStillBlindSolves() {
        val cat = catalog()
        CatalogPlateSolver.injectForTest(cat)
        try {
            val w = 960
            val h = 540
            // 模拟亮星野 6 秒曝光：12 颗星里前 8 颗过曝（饱和），只剩 4 颗非饱和暗星
            val luma = synthSaturated(w, h, 56.75, 24.1167, count = 12, saturatedCount = 8)
            val detector = StarDetector()
            detector.minSnr = 8.0
            detector.minMass = 20.0
            val det = detector.detect(com.beichen.guider.camera.FrameHub.Frame(luma, w, h, 0L, 0L), maxStars = 16)
            assertEquals("应有 8 颗饱和星参与场景", 8, det.count { it.saturated })
            assertTrue("非饱和星应少于 6 颗", det.count { !it.saturated } < 6)

            val solver = CatalogPlateSolver()
            val res = solver.solve(luma, w, h, focalMm, pixelUm, bin, Double.NaN, Double.NaN, blind = true)
            assertNotNull("亮星饱和场景盲解失败：${solver.lastNote}", res)
            val sep = PlateSolveMath.separationDeg(56.75, 24.1167, res!!.center.raDeg, res.center.decDeg)
            assertTrue("盲解中心偏差 $sep°，note=${solver.lastNote}", sep < 0.02)
            assertTrue("note 应标注全天盲解：${solver.lastNote}", solver.lastNote.contains("全天盲解"))
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }
    }

    @Test fun triangleSeedLimitCoversFaintImageStars() {
        // 星表候选按星等排序；图像里只有排在第 20~25 位的暗星（前面 20 颗更亮的星不在画面/未检出）。
        // 三角种子若只取最亮 18 颗，候选中心完全正确也匹配 0 颗。
        val rnd = java.util.Random(7)
        val catPts = (0 until 40).map { i ->
            // 0.01 rad ≈ 0.57° 范围内散布，避免共线
            val x = (rnd.nextDouble() - 0.5) * 0.010
            val y = (rnd.nextDouble() - 0.5) * 0.008
            PlateSolveMath.CatPoint(PlateSolveMath.Xy(x, y), 0.0, 0.0, 5.0 + i * 0.1)
        }
        val scale = 20000.0
        val rot = 0.37
        val sim = PlateSolveMath.Sim(scale * cos(rot), scale * sin(rot), 470.0, 305.0)
        val imagePts = (20 until 26).map { sim.map(catPts[it].xy) }
        val centerPx = PlateSolveMath.Xy(470.0, 305.0)
        val approx = PlateSolveMath.RaDec(0.0, 0.0)

        val old = PlateSolveMath.solve(imagePts, catPts, approx, centerPx, tolPix = 4.0,
            ratioTol = 0.04, mirror = false, expectedPixelsPerRad = scale, catTriangleLimit = 18)
        assertTrue("只看前 18 颗星时应匹配不足（实际 ${old?.matched}）", (old?.matched ?: 0) < 6)

        val fixed = PlateSolveMath.solve(imagePts, catPts, approx, centerPx, tolPix = 4.0,
            ratioTol = 0.04, mirror = false, expectedPixelsPerRad = scale, catTriangleLimit = 40)
        assertNotNull("放宽到 40 颗应能解出", fixed)
        assertEquals(6, fixed!!.matched)
        assertTrue("拟合残差应接近 0：${fixed.rmsPix}", fixed.rmsPix < 1e-3)
    }

    companion object {
        private var cached: StarCatalog? = null
    }
}
