package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** TPPA ContinuousPolarErrorEstimator.cs, isbeorn/nina.plugin.polaralignment at 56d2778a. */
class NinaTrackingAxisTest {
    private val t0 = 1_735_689_600_000L
    private val geometric = NinaAstro.RefractionParams.GEOMETRIC

    private fun determine(site: NinaAstro.Site, reference: NinaAstro.Topo): NinaPolarMath.Determination {
        val axis = if (site.latitudeDeg > 0) NinaAstro.Topo(40.3, 0.5) else NinaAstro.Topo(39.7, 180.5)
        val points = NinaPolarMath.simulate(axis, reference, listOf(30.0, 15.0, 0.0), t0, site, geometric)
        return checkNotNull(NinaPolarMath.determine(points, site, geometric))
    }

    private fun solve(site: NinaAstro.Site, field: NinaAstro.Topo, time: Long): NinaPolarMath.SolvePoint {
        val eq = NinaAstro.topocentricToJ2000(field.altitudeDeg, field.azimuthDeg, time, site, geometric)
        return NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, time)
    }

    private fun checkTracking(latitude: Double, azimuth: Double, after: NinaAstro.Topo) {
        val site = NinaAstro.Site(latitude, 118.7)
        val det = determine(site, NinaAstro.Topo(55.0, azimuth))
        val frame = solve(site, after, t0 + 1_200_000L)
        val result = NinaContinuousEstimator.estimate(det, frame, 0.5, 0.3, site)
        assertTrue(result.toString(), result.success)
        assertEquals("Azimuth error drifted", 0.5, result.azimuthErrorDeg, 1.0 / 3600)
        assertEquals("Altitude error drifted", 0.3, result.altitudeErrorDeg, 1.0 / 3600)
    }

    // Independent Rodrigues rotation of the initial NWZ field around the physical mount axis
    // by ±2π × 1200 / 86164.09053083288. Neither adjustment knob moved during tracking.
    @Test fun northernSiderealTrackingPreservesError() {
        checkTracking(40.0, 35.0, NinaAstro.Topo(57.12692535246565, 33.51714271097883))
    }

    @Test fun southernSiderealTrackingPreservesError() {
        checkTracking(-40.0, 215.0, NinaAstro.Topo(52.782059856197385, 216.12683392184266))
    }

    @Test fun incompatibleSolveIsRejectedEvenWithFiniteConditionNumber() {
        val site = NinaAstro.Site(40.0, 118.7)
        val det = determine(site, NinaAstro.Topo(25.0, 84.0))
        val frame = solve(site, NinaAstro.Topo(27.0, 84.0), t0)
        // Outside the ±5° exclusion zone but unreachable by the two adjustment axes.
        assertFalse(det.correctionFieldInfo(frame, site).nearEastWest)
        val estimate = NinaContinuousEstimator.estimate(det, frame, 0.5, 0.3, site)
        assertFalse("An inconsistent plate solve must not update the correction: $estimate", estimate.success)
    }
}
