package com.beichen.guider.sim

import com.beichen.guider.polar.CatalogPlateSolver
import com.beichen.guider.polar.PlateSolveMath
import com.beichen.guider.polar.StarCatalog
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 内置观测仿真 → 本 App 星表解算的端到端回归。
 * 场景取自仿真矩阵：默认 360mm/6s 的 M45（12 颗检出、8 颗饱和）曾盲解失败；
 * 600mm 窄视场（6 颗星，多数在星表亮星序列 18 名之后）曾候选正确却 0 匹配。
 */
class ObservatorySolveRegressionTest {
    private val assets = File("src/main/assets")
    private val survey by lazy { SkySurvey.load { assets.resolve(it).inputStream() } }
    private val catalog by lazy { StarCatalog.load(assets.resolve("catalog/stars_compact.csv")) }

    private fun blindSolve(overrides: Map<String, String>): Pair<PlateSolveMath.RaDec, Long> {
        val cfg = Scenario(Scenario.target("M45") + overrides)
        val frame = Observatory(cfg, survey).next().main.frame
        CatalogPlateSolver.injectForTest(catalog)
        try {
            val solver = CatalogPlateSolver()
            val res = solver.solve(frame.data, frame.width, frame.height,
                cfg.main.focalMm, cfg.main.pixelUm, 1, Double.NaN, Double.NaN, blind = true)
            assertNotNull("盲解失败：${solver.lastNote}", res)
            return PlateSolveMath.RaDec(res!!.center.raDeg, res.center.decDeg) to
                res.matchedStars.size.toLong()
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }
    }

    @Test fun saturatedM45DefaultBlindSolves() {
        // 默认主镜 360mm/65mm/6s → 12 颗检出中 8 颗过曝饱和
        val (center, _) = blindSolve(mapOf("faint" to "false"))
        val sep = PlateSolveMath.separationDeg(56.75, 24.1167, center.raDeg, center.decDeg)
        assertTrue("M45 默认场景盲解偏差 ${sep * 60}′", sep < 0.02)
    }

    @Test fun narrowFieldM45BlindSolves() {
        // 600mm 窄视场（约 0.5° 对角），只检出 6 颗星（5 颗非饱和、大部分在星表 18 名之后）
        val (center, matched) = blindSolve(mapOf("faint" to "false", "main.focal" to "600"))
        val sep = PlateSolveMath.separationDeg(56.75, 24.1167, center.raDeg, center.decDeg)
        assertTrue("M45 600mm 盲解偏差 ${sep * 60}′", sep < 0.02)
        assertTrue("600mm 应匹配全部 6 颗星，实际 $matched", matched >= 6)
    }
}
