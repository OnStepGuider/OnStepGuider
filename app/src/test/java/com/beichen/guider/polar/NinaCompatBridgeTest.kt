package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 验证新 DemoPlateSolver（IndigoObservatory模型）合成的点，能被新求解器精确回收注入误差。
 * 这是演示模式「模拟拧螺丝 → 实时误差跟随」正确性的关键闭环。
 */
class NinaCompatBridgeTest {
    @Test
    fun demoSolverMeasureRecoversInjectedError() {
        val lat = 40.0
        val lon = 118.7
        val injectAlt = 12.0
        val injectAz = 8.0
        val startRa = 120.0
        val dec = 55.0
        val spacing = 15.0
        val demo = DemoPlateSolver(altErrorArcmin = injectAlt, azErrorArcmin = injectAz).apply {
            this.latitudeDeg = lat
            this.longitudeDeg = lon
            this.startRaDeg = startRa
            this.startDecDeg = dec
            this.epochMillis = 1_735_689_600_000L
            this.mode = DemoPlateSolver.Mode.MEASURE
        }
        val dummy = ByteArray(10)
        val pts = (0 until 3).map { i ->
            val nominalRa = (startRa + i * spacing) % 360.0
            val r = demo.solve(dummy, 10, 10, 400.0, 3.75, 1, nominalRa, dec)!!
            NinaPolarMath.SolvePoint(r.center.raDeg, r.center.decDeg, demo.epochMillis)
        }
        val d = NinaPolarMath.determine(
            pts, NinaAstro.Site(lat, lon, 0.0), NinaAstro.RefractionParams.GEOMETRIC, true,
        )
        assertNotNull(d)
        println("recovered alt=%.3f' az=%.3f'".format(d!!.initial.altitudeErrorArcMin, d.initial.azimuthErrorArcMin))
        assertEquals(injectAlt, d.initial.altitudeErrorArcMin, 0.5)
        assertEquals(injectAz, d.initial.azimuthErrorArcMin, 0.5)
    }

    @Test
    fun demoSolverCorrectionModeTracksScrewTurn() {
        val lat = 40.0
        val lon = 118.7
        val startRa = 120.0
        val dec = 55.0
        val site = NinaAstro.Site(lat, lon, 0.0)
        val refr = NinaAstro.RefractionParams.GEOMETRIC
        // 先测量注入 12'/8'
        val demo = DemoPlateSolver(altErrorArcmin = 12.0, azErrorArcmin = 8.0).apply {
            this.latitudeDeg = lat; this.longitudeDeg = lon
            this.startRaDeg = startRa; this.startDecDeg = dec
            this.epochMillis = 1_735_689_600_000L
            this.mode = DemoPlateSolver.Mode.MEASURE
        }
        val dummy = ByteArray(10)
        val pts = (0 until 3).map { i ->
            val r = demo.solve(dummy, 10, 10, 400.0, 3.75, 1, (startRa + i * 15.0) % 360.0, dec)!!
            NinaPolarMath.SolvePoint(r.center.raDeg, r.center.decDeg, demo.epochMillis)
        }
        val det = NinaPolarMath.determine(pts, site, refr, true, pts.last())!!

        // 切修正模式，用户把螺丝拧到 6'/4'
        demo.mode = DemoPlateSolver.Mode.CORRECT
        demo.referenceFrame = det.referenceFrame
        demo.initialAzErrDeg = det.initial.azimuthErrorDeg
        demo.initialAltErrDeg = det.initial.altitudeErrorDeg
        demo.altErrorArcmin = 6.0
        demo.azErrorArcmin = 4.0
        val r = demo.solve(dummy, 10, 10, 400.0, 3.75, 1, startRa, dec)!!
        val frame = NinaPolarMath.SolvePoint(r.center.raDeg, r.center.decDeg, demo.epochMillis)
        val est = NinaContinuousEstimator.estimate(
            det, frame, det.initial.azimuthErrorDeg, det.initial.altitudeErrorDeg, site,
        )
        assertEquals(true, est.success)
        println("tracked alt=%.3f' az=%.3f'".format(est.altitudeErrorDeg * 60, est.azimuthErrorDeg * 60))
        assertEquals(6.0, est.altitudeErrorDeg * 60, 1.0)
        assertEquals(4.0, est.azimuthErrorDeg * 60, 1.0)
    }
}
