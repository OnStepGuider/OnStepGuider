package com.beichen.guider.polar

import com.beichen.guider.onstep.Epoch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** 用内置星表生成主相机画面，覆盖局部解算在错误天区也能匹配少量星的情况。 */
class GotoCenterFieldTest {
    private companion object {
        const val WIDTH = 1232
        const val HEIGHT = 816
        const val PIXEL_UM = 4.8 * 4.0 // 原图缩小 4 倍
        const val FOCAL_MM = 400.0
        const val TOLERANCE_ARCSEC = 40.0
        val catalog by lazy {
            StarCatalog.load(File("src/main/assets/catalog/stars_compact.csv"), magLimit = 9.0)
        }
    }

    private val targets = listOf(
        PlateSolveMath.RaDec(83.82, -5.39), // M42
        PlateSolveMath.RaDec(56.75, 24.12) // M45
    )

    @Before fun loadCatalog() = CatalogPlateSolver.injectForTest(catalog)
    @After fun resetCatalog() = CatalogPlateSolver.injectForTest(null)

    @Test fun wrongLocalMatchConflictsWithBlindSolveOfSameFrameAndBlocksCorrection() = runBlocking {
        for (target in targets) {
            val attempts = mutableListOf<Boolean>()
            val verdict = solveField(target, 4.0, -3.0, attempts)
            assertEquals(target.toString(), listOf(false, true), attempts)
            assertEquals(target.toString(), GotoFieldCheck.Outcome.CONFLICT, verdict.outcome)
            assertNull(target.toString(), verdict.solution)
        }
    }

    @Test fun accurateLocalMatchNeedsNoBlindPass() = runBlocking {
        for (target in targets) {
            val attempts = mutableListOf<Boolean>()
            val verdict = solveField(target, 0.15, -0.10, attempts)
            assertEquals(target.toString(), listOf(false), attempts)
            assertEquals(target.toString(), GotoFieldCheck.Outcome.LOCAL, verdict.outcome)
            assertNotNull(target.toString(), verdict.solution)
        }
    }

    private suspend fun solveField(
        target: PlateSolveMath.RaDec,
        offsetRa: Double,
        offsetDec: Double,
        attempts: MutableList<Boolean>
    ): GotoFieldCheck.Verdict {
        // 与星图 GOTO 一样，先转成架台指令历元，再转回星表 J2000 坐标。
        val command = Epoch.precess(target.raDeg / 15, target.decDeg, 2000.0, 2026.99)
        val (raHours, dec) = Epoch.precess(command.first, command.second, 2026.99, 2000.0)
        val center = PlateSolveMath.RaDec(raHours * 15 + offsetRa, dec + offsetDec)
        val frame = render(center)
        val solver = CatalogPlateSolver()
        return GotoFieldCheck.solve(astap = false, blindFirst = false, toleranceArcsec = TOLERANCE_ARCSEC) { blind ->
            attempts += blind
            val result = checkNotNull(
                solver.solve(frame, WIDTH, HEIGHT, FOCAL_MM, PIXEL_UM, 1, raHours * 15, dec, blind)
            ) { "$target blind=$blind ${solver.lastNote}" }
            val error = 3600 * PlateSolveMath.separationDeg(
                center.raDeg, center.decDeg, result.center.raDeg, result.center.decDeg
            )
            val details = "$target blind=$blind error=$error arcsec ${solver.lastNote}"
            if (!blind && offsetRa == 4.0) {
                assertTrue(details, error > 3600)
                assertTrue(details, result.matchedStars.size < 8)
            } else {
                assertTrue(details, error < TOLERANCE_ARCSEC)
                assertTrue(details, result.matchedStars.size >= 8)
            }
            GotoFieldCheck.Pass(result, solver.canRetryBlind, solver.usedBlind, solver.lastNote)
        }
    }

    private fun render(center: PlateSolveMath.RaDec): ByteArray {
        val pixels = ByteArray(WIDTH * HEIGHT)
        val pxPerRad = (180 / Math.PI) * 3600 / (206.265 * PIXEL_UM / FOCAL_MM)
        val cr = cos(Math.toRadians(23.0))
        val sr = sin(Math.toRadians(23.0))
        var drawn = 0
        for (star in catalog.query(center.raDeg, center.decDeg, 2.0, maxStars = 150)) {
            val projected = PlateSolveMath.project(center, star.raDeg, star.decDeg)
            val u = projected.x * pxPerRad
            val v = projected.y * pxPerRad
            val px = cr * u - sr * v + WIDTH / 2.0
            val py = sr * u + cr * v + HEIGHT / 2.0
            if (px !in 16.0..(WIDTH - 16.0) || py !in 16.0..(HEIGHT - 16.0)) continue
            val peak = (250 - (star.mag + 1.5) * 18).toInt().coerceIn(55, 240)
            for (dy in -3..3) for (dx in -3..3) {
                val i = (py.toInt() + dy) * WIDTH + px.toInt() + dx
                val value = (peak * exp(-(dx * dx + dy * dy) / 2.0)).toInt()
                if (value > (pixels[i].toInt() and 0xff)) pixels[i] = value.toByte()
            }
            if (++drawn == 12) break
        }
        assertTrue("星场 $center 只画出了 $drawn 颗星", drawn >= 6)
        return pixels
    }
}
