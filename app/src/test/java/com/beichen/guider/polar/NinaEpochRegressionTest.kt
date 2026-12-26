package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归测试：修正阶段的历元一致性。
 *
 * 固定 J2000 星场只适用于几何天极已对准的理想跟踪。存在极轴误差时，
 * 望远镜围绕偏离天极的实测轴转动，视场中心也会漂移，参见 NinaTrackingAxisTest。
 */
class NinaEpochRegressionTest {
    private val site = NinaAstro.Site(40.0, 118.7, 0.0)

    /**
     * 真实模式三点测量：每点相隔数分钟，必须用各自观测历元归算。
     * 统一历元会引入约 0.8′ 系统偏差（地球自转改变了视场的地平指向）。
     */
    @Test
    fun threePointMeasurementUsesPerFrameEpoch() {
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
        val t1 = t0 + 20 * 60_000L
        val geom = NinaAstro.RefractionParams.GEOMETRIC
        val points = NinaPolarMath.simulate(NinaAstro.Topo(site.latitudeDeg, 0.0), NinaAstro.Topo(55.0, 35.0),
            listOf(60.0, 30.0, 0.0), t0, site, geom)
        val det = checkNotNull(NinaPolarMath.determine(points, site, geom))
        // 同一 J2000 视场在 20 分钟后对应不同地平坐标。用非零初值避免直接返回种子也能通过。
        val frame = NinaPolarMath.SolvePoint(det.referenceFrame.raDeg, det.referenceFrame.decDeg, t1)
        val est = NinaContinuousEstimator.estimate(det, frame, 0.5, 0.3, site)
        assertTrue("估计应成功: success=${est.success}", est.success)
        assertEquals("理想跟踪方位漂移", 0.0, est.azimuthErrorDeg, 1.0 / 3600.0)
        assertEquals("理想跟踪高度漂移", 0.0, est.altitudeErrorDeg, 1.0 / 3600.0)
    }
}
