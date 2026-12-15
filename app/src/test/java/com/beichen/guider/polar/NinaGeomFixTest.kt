package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

/** 验证：演示合成与求解都用"几何视场"(零折射) 时，任何历元/天区都能精确回收 */
class NinaGeomFixTest {
    private fun run(label: String, lat: Double, startRa: Double, dec: Double, epoch: Long,
                    altErr: Double, azErr: Double) {
        val lon = 118.7
        val site = NinaAstro.Site(lat, lon, 0.0)
        // 零折射参数：pressure=0 -> 折射量为 0，等价纯几何
        val geom = NinaAstro.RefractionParams(pressureHPa = 0.0)
        val axisTopo = NinaAstro.Topo(
            if (lat >= 0) abs(lat) + altErr / 60.0 else abs(lat) - altErr / 60.0,
            if (lat >= 0) azErr / 60.0 else NinaAstro.normDeg(azErr / 60.0 - 180.0)
        )
        val axis = NinaPolarMath.VecNWZ.fromTopo(axisTopo).unit()
        val field = NinaAstro.j2000ToTopocentric(startRa, dec, epoch, site, geom)
        val pts = (0 until 3).map { i ->
            val rot = i * 15.0
            val rotated = NinaPolarMath.VecNWZ.rotate(
                NinaPolarMath.VecNWZ.fromTopo(field), axis, rot).toTopo()
            val eq = NinaAstro.topocentricToJ2000(rotated.altitudeDeg, rotated.azimuthDeg, epoch, site, geom)
            NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, epoch)
        }
        val d = NinaPolarMath.determine(pts, site, geom, true, pts.last())!!
        println("[$label] alt=%.2f' az=%.2f' total=%.2f'".format(
            d.initial.altitudeErrorArcMin, d.initial.azimuthErrorArcMin, d.initial.totalErrorArcMin))
        assertEquals(altErr, d.initial.altitudeErrorArcMin, 1.0)
        assertEquals(azErr, d.initial.azimuthErrorArcMin, 1.0)
    }

    @Test
    fun geomWorksAtAnyEpochAndAltitude() {
        val now = System.currentTimeMillis()
        val fixed = 1_735_689_600_000L
        run("now-lat30-lowsky-12/8", 30.0, 120.0, 55.0, now, 12.0, 8.0)
        run("now-lat30-lowsky-0/0", 30.0, 120.0, 55.0, now, 0.0, 0.0)
        run("fixed-lat30-12/8", 30.0, 120.0, 55.0, fixed, 12.0, 8.0)
        run("now-lat40-12/8", 40.0, 120.0, 55.0, now, 12.0, 8.0)
        run("now-lat30-other-sky", 30.0, 60.0, 10.0, now, 20.0, -15.0)
    }
}
