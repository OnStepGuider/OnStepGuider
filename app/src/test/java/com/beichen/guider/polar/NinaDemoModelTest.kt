package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 验证「误差注入 → 三点合成 → IndigoObservatory求解」闭环，以及连续估计器对旋钮运动的回收。
 * 测试构造完全对照IndigoObservatory ContinuousPolarErrorEstimatorTest。
 */
class NinaDemoModelTest {
    private val site = NinaAstro.Site(48.0, 7.0, 250.0)
    private val epoch = 1_729_506_600_000L // 2024-10-01T21:00:00Z
    private val refr = NinaAstro.RefractionParams(1005.0, 7.0, 0.8, 0.55)

    @Test
    fun injectedErrorRecoveredNorth() {
        val lat = 40.0
        val localSite = NinaAstro.Site(lat, 118.7, 50.0)
        val injectAlt = 12.0
        val injectAz = 8.0
        val axisTopo = NinaAstro.Topo(kotlin.math.abs(lat) + injectAlt / 60.0, injectAz / 60.0)
        val pts = NinaPolarMath.simulate(axisTopo, NinaAstro.Topo(55.0, 100.0), listOf(0.0, 15.0, 30.0), epoch, localSite, NinaAstro.RefractionParams.STANDARD)
        val d = NinaPolarMath.determine(pts, localSite, NinaAstro.RefractionParams.STANDARD, true)!!
        assertEquals(injectAlt, d.initial.altitudeErrorArcMin, 0.5)
        assertEquals(injectAz, d.initial.azimuthErrorArcMin, 0.5)
    }

    /** 按IndigoObservatory createDetermination 构造：三点绕已知误差极轴旋转，referenceFrame = 最后一点 */
    private fun createDetermination(initAz: Double, initAlt: Double): NinaPolarMath.Determination {
        val northern = site.latitudeDeg > 0.0
        val poleAlt = kotlin.math.abs(site.latitudeDeg)
        val axisAz = if (northern) NinaAstro.normDeg(initAz) else NinaAstro.normDeg(initAz - 180.0)
        val axisAlt = if (northern) poleAlt + initAlt else poleAlt - initAlt
        val axisVec = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(axisAlt, axisAz))
        val third = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(55.0, 35.0))
        val second = NinaPolarMath.VecNWZ.rotate(third, axisVec, 30.0)
        val first = NinaPolarMath.VecNWZ.rotate(second, axisVec, 30.0)
        val points = listOf(first, second, third).map { v ->
            val eq = NinaAstro.topocentricToJ2000(v.toTopo().altitudeDeg, v.toTopo().azimuthDeg, epoch, site, refr)
            NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, epoch)
        }
        return NinaPolarMath.determine(points, site, refr, true, points.last())!!
    }

    /** 按IndigoObservatory createCurrentFrame：用旋钮运动学把参考视场投到给定残余误差处 */
    private fun currentFrame(d: NinaPolarMath.Determination, resAz: Double, resAlt: Double, atEpoch: Long): NinaPolarMath.SolvePoint {
        val topo = NinaContinuousEstimator.topoForResidual(
            d.referenceFrame, d.initial.azimuthErrorDeg, d.initial.altitudeErrorDeg,
            resAz, resAlt, atEpoch, site, refr,
        )
        val eq = NinaAstro.topocentricToJ2000(topo.altitudeDeg, topo.azimuthDeg, atEpoch, site, refr)
        return NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, atEpoch)
    }

    @Test
    fun exactRecoveryNorthernHemisphere() {
        val d = createDetermination(1.2, -0.7)
        val frame = currentFrame(d, 0.18, -0.11, epoch + 9 * 60_000L)
        val est = NinaContinuousEstimator.estimate(d, frame, 0.7, -0.4, site)
        assertEquals(true, est.success)
        assertEquals(0.18, est.azimuthErrorDeg, 0.1 / 3600.0)
        assertEquals(-0.11, est.altitudeErrorDeg, 0.1 / 3600.0)
        assertEquals(true, est.residualArcSeconds < 0.1)
    }

    @Test
    fun reportsSmallerErrorAfterPhysicalImprovement() {
        val d = createDetermination(3.0, -0.4)
        val frame = currentFrame(d, 2.0, -0.4, epoch + 9 * 60_000L)
        val est = NinaContinuousEstimator.estimate(d, frame, 3.0, -0.4, site)
        assertEquals(true, est.success)
        assertEquals(2.0, est.azimuthErrorDeg, 0.1 / 3600.0)
        assertEquals(-0.4, est.altitudeErrorDeg, 0.1 / 3600.0)
    }

    @Test
    fun residualZeroMeansFullyCorrected() {
        val d = createDetermination(1.2, -0.7)
        val frame = currentFrame(d, 0.0, 0.0, epoch + 4 * 60_000L)
        val est = NinaContinuousEstimator.estimate(d, frame, 1.2, -0.7, site)
        assertEquals(true, est.success)
        assertEquals(0.0, est.azimuthErrorDeg, 0.1 / 3600.0)
        assertEquals(0.0, est.altitudeErrorDeg, 0.1 / 3600.0)
    }

    @Test
    fun exactRecoverySouthernHemisphere() {
        val south = NinaAstro.Site(-33.0, 151.0, 40.0)
        val northern = createDetermination(-0.9, 0.6) // 占位，下面用南半球重建
        val poleAlt = 33.0
        val axisAz = NinaAstro.normDeg(-0.9 - 180.0)
        val axisAlt = poleAlt - 0.6
        val axisVec = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(axisAlt, axisAz))
        val third = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(50.0, 210.0))
        val second = NinaPolarMath.VecNWZ.rotate(third, axisVec, 30.0)
        val first = NinaPolarMath.VecNWZ.rotate(second, axisVec, 30.0)
        val pts = listOf(first, second, third).map { v ->
            val eq = NinaAstro.topocentricToJ2000(v.toTopo().altitudeDeg, v.toTopo().azimuthDeg, epoch, south, refr)
            NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, epoch)
        }
        val d = NinaPolarMath.determine(pts, south, refr, true, pts.last())!!
        val topo = NinaContinuousEstimator.topoForResidual(
            d.referenceFrame, d.initial.azimuthErrorDeg, d.initial.altitudeErrorDeg,
            -0.25, 0.15, epoch, south, refr,
        )
        val eq = NinaAstro.topocentricToJ2000(topo.altitudeDeg, topo.azimuthDeg, epoch, south, refr)
        val est = NinaContinuousEstimator.estimate(d, NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, epoch), -0.9, 0.6, south)
        assertEquals(true, est.success)
        assertEquals(-0.25, est.azimuthErrorDeg, 0.1 / 3600.0)
        assertEquals(0.15, est.altitudeErrorDeg, 0.1 / 3600.0)
    }
}
