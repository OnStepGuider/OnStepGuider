package com.beichen.guider.guide

import com.beichen.guider.polar.NinaAstro
import com.beichen.guider.sim.EquatorialMount
import com.beichen.guider.sim.Offset
import com.beichen.guider.sim.Scenario
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PolarDriftMonitorTest {
    @Test fun onlyReliableTotalCanConfirmUserTolerance() {
        val projection = PolarEstimate(projectedArcMin = 0.4, uncertaintyArcMin = 0.3, confidence = "中")
        assertTrue(projection.assessment(5).contains("尚不能"))
        val total = projection.copy(totalArcMin = 2.6, totalUncertaintyArcMin = 0.6)
        assertTrue(total.assessment(5).contains("目标内"))
        assertTrue(total.assessment(3).contains("临界值"))
        assertTrue(total.assessment(1).contains("超过"))
        assertTrue(total.copy(confidence = "低").assessment(5).contains("暂不判断"))
    }

    @Test fun currentPulseOnlyAffectsTheFollowingCentroid() {
        val monitor = PolarDriftMonitor()
        var applied = 0.0
        var result = PolarEstimate()
        for (s in 0..600 step 2) {
            val pos = -s * 1.5 / 60 + applied
            val correction = if (s == 600) 6.0 else if (pos < -0.4) 0.4 else 0.0
            result = monitor.observe(s * 1000L, pos, correction)
            applied += correction
            if (s < 120) assertNull(result.projectedArcMin)
        }
        assertEquals(-1.5, result.driftPerMin!!, 1e-8)
        assertEquals(1.5 / POLAR_RATE, result.projectedArcMin!!, 1e-8)
        assertEquals("较高", result.confidence)
        assertNull(result.totalArcMin)
    }

    @Test fun noFalseAlignmentFromASingleDirectionOrSilentPulses() {
        val m = PolarDriftMonitor()
        val r = (0..300).map { m.observe(it * 2000L, 0.0, 0.02, confirmed = false) }.last()
        assertEquals("低", r.confidence)
        assertNull(r.totalArcMin)
        assertNull(m.reset().projectedArcMin)
    }

    @Test fun resetOnGapJumpReversedClockOrBadValue() {
        val m = PolarDriftMonitor()
        repeat(100) { m.observe(it * 2000L, 0.0, 0.0) }
        assertEquals(1, m.observe(203000, 25.0, 0.0).samples)
        assertEquals(1, m.observe(250000, 25.0, 0.0).samples)
        assertEquals(1, m.observe(1000, 25.0, 0.0).samples)
        assertEquals(0, m.observe(2000, Double.NaN, 0.0).samples)
    }

    @Test fun reversalsOrUnknownDeclinationLimitConfidence() {
        val m = PolarDriftMonitor()
        val r = (0..300).map { m.observe(it * 2000L, 0.0, if (it % 2 == 0) 0.1 else -0.1) }.last()
        assertEquals("低", r.confidence)
        assertEquals("低", m.observe(602000L, 0.0, 0.0, knownDeclination = false).confidence)
    }

    @Test fun useExistingMountSimulatorForClosedLoopAndLongHourAngleFit() {
        val base = Scenario()
        val eq = NinaAstro.topocentricToJ2000(30.0, 90.0, base.epochMs, base.site, null)
        val config = Scenario(mapOf("pe" to "0", "drift" to "0", "backlash" to "0",
            "guideRate" to "0.5", "altError" to "5", "azError" to "4",
            "ra" to eq.raDeg.toString(), "dec" to eq.decDeg.toString()))
        val guided = EquatorialMount(config)
        val natural = EquatorialMount(config)
        val rate = 360.0 * 3600 / 86164.0905 * 0.5 / 1000
        val m = PolarDriftMonitor()
        val ref = PolarDriftMonitor()
        var r = PolarEstimate()
        var impulses = 0
        for (s in 0..9000 step 2) {
            val t = s.toDouble()
            val measured = guided.pointing(t).north
            val pulse = guided.pulse(t, Offset(0.0, round(-measured * 0.75 / rate) * rate), 1500.0)
            if (pulse.decMs != 0.0) impulses++
            r = m.observe(s * 1000L, measured, pulse.decMs * rate)
            val raw = ref.observe(s * 1000L, natural.pointing(t).north, 0.0)
            if (s >= 120) assertEquals(raw.driftPerMin!!, r.driftPerMin!!, 1e-6)
            if (s < 7200) assertNull(r.totalArcMin)
        }
        val expected = hypot(5.0, 4.0 * cos(Math.toRadians(config.site.latitudeDeg)))
        assertTrue(impulses > 500)
        assertEquals(expected, r.totalArcMin!!, 0.1)
        println("Simulated PA expected=$expected measured=${r.totalArcMin} uncertainty=${r.totalUncertaintyArcMin} commands=$impulses")
    }
}
