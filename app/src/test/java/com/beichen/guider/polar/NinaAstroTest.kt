package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 移植自IndigoObservatory astro.rs 的 ERFA 黄金校验值。
 * 这些数值来自 NINA TPPA / Astropy / ERFA 参考实现，确保视位置归算链路正确。
 */
class NinaAstroTest {
    private val j2000Millis = 946_684_800_000L
    private val arcsec = 1.0 / 3600.0

    @Test
    fun siderealTimeMatchesErfa() {
        val (mean, apparent) = NinaAstro.greenwichSidereal(j2000Millis)
        assertEquals(99.967798748, mean, 1e-6)
        assertEquals(99.964248757, apparent, 1e-5)
    }

    @Test
    fun refractionConstantsMatchErfa() {
        val c = NinaAstro.refractionConstants(
            NinaAstro.RefractionParams(1005.0, 7.0, 0.8, 0.574)
        )
        assertEquals(58.2433, c.a / NinaAstro.ARCSEC_TO_RAD, 1e-3)
        assertEquals(-0.06441, c.b / NinaAstro.ARCSEC_TO_RAD, 1e-5)
    }

    @Test
    fun observedPlaceMatchesErfaFixture() {
        val site = NinaAstro.Site(40.0, 0.0, 250.0)
        val refr = NinaAstro.RefractionParams(1005.0, 7.0, 0.8, 0.55)
        val topo = NinaAstro.j2000ToTopocentric(186.417909440, 27.753756453, j2000Millis, site, refr)
        assertEquals(20.0, topo.altitudeDeg, arcsec)
        val azOnSky = NinaAstro.normSignedDeg(topo.azimuthDeg - 70.0) * cosDeg(20.0)
        assertTrue("azimuth on sky should be < 1 arcsec, got $azOnSky deg", kotlin.math.abs(azOnSky) < arcsec)
    }

    @Test
    fun roundTripAltAzToJ2000AndBack() {
        val site = NinaAstro.Site(40.0, 118.7, 50.0)
        val epoch = 1_735_689_600_000L // 2025-01-01
        val refr = NinaAstro.RefractionParams.STANDARD
        val original = NinaAstro.Topo(45.0, 125.0)
        val eq = NinaAstro.topocentricToJ2000(original.altitudeDeg, original.azimuthDeg, epoch, site, refr)
        val back = NinaAstro.j2000ToTopocentric(eq.raDeg, eq.decDeg, epoch, site, refr)
        assertEquals(original.altitudeDeg, back.altitudeDeg, 2 * arcsec)
        assertEquals(original.azimuthDeg, back.azimuthDeg, 2 * arcsec)
    }

    private fun cosDeg(d: Double) = kotlin.math.cos(d * kotlin.math.PI / 180.0)
}
