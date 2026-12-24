package com.beichen.guider.sim

import com.beichen.guider.polar.CatalogPlateSolver
import com.beichen.guider.polar.NinaAstro
import com.beichen.guider.polar.NinaPolarMath
import com.beichen.guider.polar.PlateSolveMath
import com.beichen.guider.polar.StarCatalog
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Synthetic photons -> real detector + bundled catalog -> three solved fields -> axis error. */
class ObservatoryPolarTest {
    @Test fun solveThreePhotographs() {
        val assets = File("src/main/assets")
        val sky = SkySurvey.load { assets.resolve(it).inputStream() }
        val setup = Scenario(mapOf(
            "ra" to "55", "dec" to "40", "main.focal" to "105", "main.aperture" to "35",
            "main.seconds" to "2", "guide.seconds" to "1", "guiding" to "false",
            "pe" to "0", "drift" to "0", "faint" to "false",
        ))
        val mount = EquatorialMount(setup)
        // Match against the independent CSV used by the app, not renderer coordinates.
        CatalogPlateSolver.injectForTest(StarCatalog.load(assets.resolve("catalog/stars_compact.csv")))
        try {
            val solver = CatalogPlateSolver()
            val points = (0..2).map { i ->
                val seconds = i*35.0
                val target = mount.fieldAfterTurn(i*15.0, seconds)
                val ms = setup.epochMs + (seconds*1000).toLong()
                val config = Scenario(setup.values + mapOf("ra" to target.raDeg.toString(),
                    "dec" to target.decDeg.toString(), "utc" to Scenario.formatUtc(ms)))
                val frame = Observatory(config,sky).next().main.frame
                val solution = checkNotNull(solver.solve(frame.data,frame.width,frame.height,
                    config.main.focalMm,config.main.pixelUm,1,target.raDeg+0.08,target.decDeg-0.04)) {
                    "point $i $target: ${solver.lastNote}"
                }
                val pos = solution.center
                val separation = PlateSolveMath.separationDeg(pos.raDeg,pos.decDeg,target.raDeg,target.decDeg)
                assertTrue("point $i $target -> $pos (${solver.lastNote})",separation < 0.006)
                NinaPolarMath.SolvePoint(pos.raDeg,pos.decDeg,ms+1000)
            }
            val actual = checkNotNull(NinaPolarMath.determine(points,setup.site,
                NinaAstro.RefractionParams.GEOMETRIC)).initial
            assertEquals(setup.num("altError"),actual.altitudeErrorArcMin,1.5)
            assertEquals(setup.num("azError"),actual.azimuthErrorArcMin,1.5)
        } finally {
            CatalogPlateSolver.injectForTest(null)
        }
    }
}
