package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 移植自IndigoObservatory PolarErrorDeterminationTest / ContinuousPolarErrorEstimatorTest /
 * PolarMountRotationTest 的黄金回归测试。参考值来自 NINA TPPA + Astropy。
 */
class NinaPolarMathTest {
    private val site = NinaAstro.Site(40.0, 0.0, 250.0)
    private val epoch = 946_684_800_000L // 2000-01-01T00:00:00Z
    private val refr = NinaAstro.RefractionParams(1005.0, 7.0, 0.8, 0.574)
    private val arcsec = 1.0 / 3600.0

    private fun determine(
        s1: Pair<Double, Double>, s2: Pair<Double, Double>, s3: Pair<Double, Double>,
        correct: Boolean,
    ): NinaPolarMath.Determination? {
        // IndigoObservatory测试里 points = listOf(s3, s2, s1)，referenceFrame = s1
        val pts = listOf(s3, s2, s1).map { NinaPolarMath.SolvePoint(it.first, it.second, epoch) }
        return NinaPolarMath.determine(pts, site, refr, correct, NinaPolarMath.SolvePoint(s1.first, s1.second, epoch))
    }

    @Test
    fun astropyTruePoleVeryDifferentAltitudes() {
        val d = determine(
            186.4193401 to 27.75369312,
            156.6798968 to 27.40124463,
            127.00972423 to 27.34989335,
            true,
        )
        assertNotNull(d)
        assertEquals(1.0, d!!.initial.altitudeErrorDeg, arcsec)
        assertEquals(1.0, d.initial.azimuthErrorDeg, arcsec)
        // 照片解算的赤纬差了约 0.4°，但这里没有架台回读。
        assertNull(d.mountDeclination)
    }

    @Test
    fun mountDeclinationAdvisoryDoesNotChangeTheFit() {
        val points = listOf(
            NinaPolarMath.SolvePoint(186.4193401, 27.75369312, epoch),
            NinaPolarMath.SolvePoint(156.6798968, 27.40124463, epoch),
            NinaPolarMath.SolvePoint(127.00972423, 27.34989335, epoch),
        )
        val reference = checkNotNull(NinaPolarMath.determine(points, site, refr))
        val check = NinaPolarMath.MountDeclination(19.0, 1.0)
        val withWarning = checkNotNull(NinaPolarMath.determine(points, site, refr, mountDeclination = check))
        assertTrue(withWarning.mountDeclination!!.exceedsThreshold)
        assertEquals(reference.copy(mountDeclination = check), withWarning)
    }

    @Test
    fun astropyRefractedPoleVeryDifferentAltitudes() {
        val d = determine(
            186.4193401 to 27.75369312,
            156.6798968 to 27.40124463,
            127.00972423 to 27.34989335,
            false,
        )
        assertNotNull(d)
        assertEquals(1.0 - 69.3 / 3600.0, d!!.initial.altitudeErrorDeg, arcsec)
        assertEquals(1.0, d.initial.azimuthErrorDeg, arcsec)
    }

    @Test
    fun astropyTruePoleDefaultPoints() {
        val d = determine(
            120.40437197 to 87.88183512,
            133.73661393 to 87.76679023,
            147.13178399 to 87.8022287,
            true,
        )
        assertNotNull(d)
        assertEquals(1.0, d!!.initial.altitudeErrorDeg, arcsec)
        assertEquals(1.0, d.initial.azimuthErrorDeg, arcsec)
    }

    @Test
    fun astropyRefractedPoleDefaultPoints() {
        val d = determine(
            120.40437197 to 87.88183512,
            133.73661393 to 87.76679023,
            147.13178399 to 87.8022287,
            false,
        )
        assertNotNull(d)
        assertEquals(1.0 - 69.0 / 3600.0, d!!.initial.altitudeErrorDeg, 2 * arcsec)
        assertEquals(1.0, d.initial.azimuthErrorDeg, arcsec)
    }

    @Test
    fun perfectlyAlignedMountZeroError() {
        val axis = NinaAstro.Topo(site.latitudeDeg, 0.0)
        val pts = NinaPolarMath.simulate(axis, NinaAstro.Topo(50.0, 100.0), listOf(0.0, -30.0, -60.0), epoch, site, refr)
        val d = NinaPolarMath.determine(pts, site, refr, true)
        assertNotNull(d)
        assertEquals(0.0, d!!.initial.altitudeErrorDeg, arcsec)
        assertEquals(0.0, d.initial.azimuthErrorDeg, arcsec)
        assertEquals(0.0, d.initial.totalErrorDeg, arcsec)
    }

    @Test
    fun errorInvariantToPointOrder() {
        val axis = NinaAstro.Topo(site.latitudeDeg + 0.4, 359.3)
        val pts = NinaPolarMath.simulate(axis, NinaAstro.Topo(45.0, 80.0), listOf(0.0, -20.0, -40.0), epoch, site, refr)
        val fwd = NinaPolarMath.determine(pts, site, refr, true)!!
        val rev = NinaPolarMath.determine(pts.reversed(), site, refr, true)!!
        assertEquals(fwd.initial.altitudeErrorDeg, rev.initial.altitudeErrorDeg, arcsec)
        assertEquals(fwd.initial.azimuthErrorDeg, rev.initial.azimuthErrorDeg, arcsec)
    }

    @Test
    fun correctionFieldNearEastFlagged() {
        val near = NinaPolarMath.correctionFieldInfoForTopo(45.0, 94.5)
        val far = NinaPolarMath.correctionFieldInfoForTopo(45.0, 96.0)
        assertTrue(near.nearEastWest)
        assertEquals(4.5, near.distanceToEastWestDeg, 0.05)
        assertFalse(far.nearEastWest)
        assertEquals(6.0, far.distanceToEastWestDeg, 0.05)
    }

    @Test
    fun reticleUsesOneTwoFiveTenSteps() {
        val result = NinaPolarMath.AlignmentResult(0.0, 90.0, 0.2, 0.15, 0.25)
        val reticle = NinaCorrection.Reticle.from(result, 40.0)
        assertTrue("step should be one of 1/2/5/10 × decade", listOf(1.0, 2.0, 5.0, 10.0).any {
            kotlin.math.abs(it - reticle.stepArcMin) < 1e-9
        })
        assertEquals(3, reticle.rings.size)
    }

    @Test
    fun toleranceGateNeedsTwoConsecutive() {
        val gate = NinaCorrection.ToleranceGate(1.0)
        assertFalse(gate.accept(0.5))
        assertTrue(gate.accept(0.4))
        gate.reset()
        assertFalse(gate.accept(2.0))
        assertFalse(gate.accept(0.5))
    }
}
