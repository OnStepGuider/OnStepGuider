package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归测试：修正阶段的历元一致性。
 *
 * 望远镜跟踪参考星时，即使螺丝没动（残余误差 == 初始误差），经过若干分钟后
 * 估计器仍应返回初始误差——因为参考帧与观测帧必须在【同一历元】转到地平系比较。
 *
 * 若 topoForResidual 错误使用 ref.epochMillis（测量历元）而非当前帧历元，
 * 观测（当前历元）与预测（测量历元）会相差地球自转角度（20 分钟 ≈ 5°），
 * 估计结果完全错乱。演示模式历元固定，恰好掩盖此问题，故真实模式必现。
 */
class NinaEpochRegressionTest {
    private val site = NinaAstro.Site(40.0, 118.7, 0.0)
    private val refr = NinaAstro.RefractionParams.STANDARD

    private fun buildDetermination(t0: Long, initAzDeg: Double, initAltDeg: Double): NinaPolarMath.Determination {
        val axisAz = NinaAstro.normDeg(initAzDeg)
        val axisAlt = kotlin.math.abs(site.latitudeDeg) + initAltDeg
        val axisVec = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(axisAlt, axisAz)).unit()
        val third = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(55.0, 35.0))
        val second = NinaPolarMath.VecNWZ.rotate(third, axisVec, 30.0)
        val first = NinaPolarMath.VecNWZ.rotate(second, axisVec, 30.0)
        val pts = listOf(first, second, third).map { v ->
            val eq = NinaAstro.topocentricToJ2000(v.toTopo().altitudeDeg, v.toTopo().azimuthDeg, t0, site, refr)
            NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, t0)
        }
        return NinaPolarMath.determine(pts, site, refr, true, pts.last())!!
    }

    /**
     * 真实模式三点测量：每点相隔数分钟，必须用各自观测历元归算。
     * 统一历元会引入约 0.8′ 系统偏差（地球自转改变了视场的地平指向）。
     */
    @Test
    fun threePointMeasurementUsesPerFrameEpoch() {
        val site = NinaAstro.Site(40.0, 118.7, 0.0)
        val geom = NinaAstro.RefractionParams.GEOMETRIC
        val t0 = 1_735_689_600_000L
        val gap = 120_000L
        val injectAlt = 12.0
        val injectAz = 8.0
        val axis = NinaPolarMath.VecNWZ.fromTopo(
            NinaAstro.Topo(40.0 + injectAlt / 60.0, injectAz / 60.0)).unit()
        val first = NinaPolarMath.VecNWZ.fromTopo(NinaAstro.Topo(55.0, 100.0)).unit()
        // 模拟 plate solve 在各自历元给出的 J2000 视场中心
        val pts = listOf(0.0, 15.0, 30.0).mapIndexed { i, rot ->
            val v = NinaPolarMath.VecNWZ.rotate(first, axis, rot).toTopo()
            val eq = NinaAstro.topocentricToJ2000(v.altitudeDeg, v.azimuthDeg, t0 + i * gap, site, geom)
            NinaPolarMath.SolvePoint(eq.raDeg, eq.decDeg, t0 + i * gap)
        }
        val perFrame = NinaPolarMath.determine(pts, site, geom, true)!!
        // 各点历元用各自观测时刻 → 精确回收
        assertEquals("各自历元应精确回收高度误差", injectAlt, perFrame.initial.altitudeErrorArcMin, 0.05)
        assertEquals("各自历元应精确回收方位误差", injectAz, perFrame.initial.azimuthErrorArcMin, 0.05)

        // 统一历元（旧实现的错误）→ 产生系统偏差
        val shared = pts.map { NinaPolarMath.SolvePoint(it.raDeg, it.decDeg, t0) }
        val wrong = NinaPolarMath.determine(shared, site, geom, true)!!
        assertTrue("统一历元应表现出可察觉的偏差（回归保护）",
            kotlin.math.abs(wrong.initial.altitudeErrorArcMin - injectAlt) > 0.3)
    }

    @Test
    fun correctionUsesCurrentEpochNotReferenceEpoch() {
        val t0 = 1_735_689_600_000L
        val t1 = t0 + 20 * 60_000L // 20 分钟后，同一颗星地平方位已转约 5°
        val initAz = 0.5
        val initAlt = 0.3
        val det = buildDetermination(t0, initAz, initAlt)

        // 望远镜跟踪参考星、螺丝没动：20 分钟后 plate solve 仍是同一颗星（J2000 不变）
        val frame = NinaPolarMath.SolvePoint(det.referenceFrame.raDeg, det.referenceFrame.decDeg, t1)

        val est = NinaContinuousEstimator.estimate(det, frame, initAz, initAlt, site)
        println("epoch-regression: success=${est.success} az=${est.azimuthErrorDeg} alt=${est.altitudeErrorDeg} residual=${est.residualArcSeconds}\"")
        assertTrue("估计应成功: success=${est.success}", est.success)
        assertEquals("方位误差应仍为初始值（螺丝没动）", initAz, est.azimuthErrorDeg, 0.02)
        assertEquals("高度误差应仍为初始值（螺丝没动）", initAlt, est.altitudeErrorDeg, 0.02)
    }
}
