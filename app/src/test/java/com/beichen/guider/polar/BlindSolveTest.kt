package com.beichen.guider.polar

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 首点全天盲解（不依赖赤道仪 :GR/:GD）验证：
 * 合成星图 → StarDetector → 星表盲解，模拟赤道仪未校准回报 +90° 占位值/起点未知的场景。
 */
class BlindSolveTest {

    private val W = 960
    private val H = 540
    private val pixelScale = 12.0 // arcsec/px（约 3.2°×1.8° 视场，接近 50mm 单反）
    private val pixelUm = 3.0
    private val focalMm = 206.265 * pixelUm / pixelScale
    private val bin = 1

    private fun catalog(): StarCatalog = cachedCatalog ?: StarCatalog.load(
        File("src/main/assets/catalog/stars_compact.csv"), magLimit = 9.0
    ).also { cachedCatalog = it }

    private fun drawStar(luma: ByteArray, cx: Int, cy: Int, peak: Int) {
        val r = 3
        for (dy in -r..r) for (dx in -r..r) {
            val x = cx + dx
            val y = cy + dy
            if (x < 0 || x >= W || y < 0 || y >= H) continue
            val d2 = dx * dx + dy * dy
            val v = (peak * kotlin.math.exp(-d2 / 2.0)).toInt()
            val i = y * W + x
            if (v > (luma[i].toInt() and 0xFF)) luma[i] = v.coerceAtMost(255).toByte()
        }
    }

    /** 在已知中心附近按真实星表画一张星图（可旋转 / 镜像），返回灰度图 */
    private fun synth(centerRa: Double, centerDec: Double, rotDeg: Double = 0.0, mirror: Boolean = false): ByteArray {
        val cat = catalog()
        val luma = ByteArray(W * H)
        val approx = PlateSolveMath.RaDec(centerRa, centerDec)
        val pxPerRad = (180.0 / Math.PI) * 3600.0 / pixelScale
        val rot = Math.toRadians(rotDeg)
        val cr = cos(rot)
        val sr = sin(rot)
        val near = cat.query(centerRa, centerDec, 2.0, maxStars = 150)
        var drawn = 0
        for (s in near) {
            val xy = PlateSolveMath.project(approx, s.raDeg, s.decDeg)
            if (!xy.x.isFinite() || !xy.y.isFinite()) continue
            val u = xy.x * pxPerRad
            val v = xy.y * pxPerRad * (if (mirror) -1.0 else 1.0)
            val px = cr * u - sr * v + W / 2.0
            val py = sr * u + cr * v + H / 2.0
            if (px < 16 || px > W - 16 || py < 16 || py > H - 16) continue
            val peak = (250 - (s.mag + 1.5) * 18).toInt().coerceIn(55, 240)
            drawStar(luma, px.toInt(), py.toInt(), peak)
            if (++drawn >= 12) break
        }
        assertTrue("合成星图至少应有 6 颗星，实际 $drawn", drawn >= 6)
        return luma
    }

    @Test
    fun placeholderDec90TriggersBlindSolveAndFindsRealCenter() {
        val cat = catalog()
        CatalogPlateSolver.injectForTest(cat)
        try {
            // 模拟赤道仪未校准/归位时 :GR/:GD 的占位读数（Dec=+90°）
            val cases = listOf(80.0 to 45.0, 200.0 to -30.0, 310.0 to 55.0)
            for ((ra, dec) in cases) {
                val luma = synth(ra, dec, rotDeg = 23.0)
                val solver = CatalogPlateSolver()
                val t0 = System.currentTimeMillis()
                // 注意：这里故意不传 blind，靠 approxDec>89 自动转全天盲解（用户截图场景）
                val result = solver.solve(luma, W, H, focalMm, pixelUm, bin, 123.0, 90.0)
                val ms = System.currentTimeMillis() - t0
                assertNotNull("blind solve failed at ($ra,$dec): ${solver.lastNote}", result)
                val got = result!!.center
                val sep = PlateSolveMath.separationDeg(ra, dec, got.raDeg, got.decDeg)
                assertTrue("center error $sep° at ($ra,$dec), note=${solver.lastNote}", sep < 0.02)
                assertTrue("note should mention blind: ${solver.lastNote}", solver.lastNote.contains("全天盲解"))
                println("blind solve ($ra,$dec) -> (${"%.3f".format(got.raDeg)}, ${"%.3f".format(got.decDeg)}) err=${"%.4f".format(sep)}° in ${ms}ms")
            }
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }
    }

    @Test
    fun blindTrueSolvesWithoutAnyApprox() {
        val cat = catalog()
        CatalogPlateSolver.injectForTest(cat)
        try {
            val luma = synth(45.0, 10.0, rotDeg = 0.0)
            val solver = CatalogPlateSolver()
            val result = solver.solve(luma, W, H, focalMm, pixelUm, bin, 0.0, 0.0, blind = true)
            assertNotNull(solver.lastNote, result)
            val got = result!!.center
            val sep = PlateSolveMath.separationDeg(45.0, 10.0, got.raDeg, got.decDeg)
            assertTrue("center error $sep°, note=${solver.lastNote}", sep < 0.02)
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }
    }

    @Test
    fun blindSolveHandlesMirroredImage() {
        val cat = catalog()
        CatalogPlateSolver.injectForTest(cat)
        try {
            val center = 150.0 to 20.0
            val luma = synth(center.first, center.second, rotDeg = 11.0, mirror = true)
            val solver = CatalogPlateSolver()
            val result = solver.solve(luma, W, H, focalMm, pixelUm, bin, 0.0, 90.0)
            assertNotNull(solver.lastNote, result)
            val got = result!!.center
            val sep = PlateSolveMath.separationDeg(center.first, center.second, got.raDeg, got.decDeg)
            assertTrue("mirrored center error $sep°, note=${solver.lastNote}", sep < 0.02)
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }
    }

    companion object {
        @Volatile private var cachedCatalog: StarCatalog? = null
    }
}
