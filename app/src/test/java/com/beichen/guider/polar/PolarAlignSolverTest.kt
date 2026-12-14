package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 三点极轴求解器单测：用球面旋转合成「已知极轴误差」的三点视场中心，
 * 验证求解器能把误差精确还原，覆盖南北半球、纯高度/纯方位/混合误差、以及质量指标。
 */
class PolarAlignSolverTest {

    /**
     * 合成辅助：给定站点+真实极轴误差，模拟望远镜「以为」指向的天区，
     * 用与 DemoPlateSolver 相同的模型生成三点真实视场中心。
     */
    private fun synth(
        lat: Double,
        lstHours: Double,
        altErr: Double,
        azErr: Double,
        raStart: Double,
        decStart: Double,
        spacing: Double,
    ): List<PolarAlignSolver.SkyPoint> {
        val tilted = PolarAlignSolver.misalignedPole(lat, lstHours, altErr, azErr)
        val axis = PolarAlignSolver.poleTiltAxis(lat, tilted)
        val angle = PolarAlignSolver.poleTiltAngle(lat, tilted)
        return (0 until 3).map { i ->
            val nominal = PolarAlignSolver.SkyPoint((raStart + i * spacing) % 360.0, decStart)
            PolarAlignSolver.rotateAboutAxis(nominal, axis, angle)
        }
    }

    @Test
    fun pureAltitudeError_north() {
        val lat = 40.0
        val lst = 6.0
        val pts = synth(lat, lst, altErr = 10.0, azErr = 0.0, 120.0, 55.0, 15.0)
        val r = PolarAlignSolver.solve(pts, lat, lst)
        assertNotNull(r)
        assertEquals(10.0, r!!.altitudeErrorArcmin, 0.5)
        assertEquals(0.0, r.azimuthErrorArcmin, 0.5)
        assertEquals(10.0, r.totalErrorArcmin, 0.5)
    }

    @Test
    fun pureAzimuthError_north() {
        val lat = 40.0
        val lst = 6.0
        val pts = synth(lat, lst, altErr = 0.0, azErr = 14.0, 120.0, 55.0, 15.0)
        val r = PolarAlignSolver.solve(pts, lat, lst)
        assertNotNull(r)
        assertEquals(0.0, r!!.altitudeErrorArcmin, 0.5)
        assertEquals(14.0, r.azimuthErrorArcmin, 0.5)
        assertEquals(14.0, r.totalErrorArcmin, 0.5)
    }

    @Test
    fun mixedError_north() {
        val lat = 45.0
        val lst = 2.0
        val pts = synth(lat, lst, altErr = -8.0, azErr = 11.0, 80.0, 60.0, 18.0)
        val r = PolarAlignSolver.solve(pts, lat, lst)
        assertNotNull(r)
        assertEquals(-8.0, r!!.altitudeErrorArcmin, 0.6)
        assertEquals(11.0, r.azimuthErrorArcmin, 0.6)
        assertEquals(kotlin.math.hypot(8.0, 11.0), r.totalErrorArcmin, 0.8)
    }

    @Test
    fun southernHemisphere() {
        val lat = -35.0
        val lst = 10.0
        val pts = synth(lat, lst, altErr = 9.0, azErr = -7.0, 300.0, -55.0, 15.0)
        val r = PolarAlignSolver.solve(pts, lat, lst)
        assertNotNull(r)
        assertTrue("南半球极轴 Dec 应为负：${r!!.poleDecDeg}", r.poleDecDeg < 0)
        assertEquals(9.0, r.altitudeErrorArcmin, 0.8)
        assertEquals(-7.0, r.azimuthErrorArcmin, 0.8)
    }

    @Test
    fun alignedMount_nearZero() {
        val lat = 30.0
        val lst = 4.0
        val pts = synth(lat, lst, altErr = 0.0, azErr = 0.0, 100.0, 50.0, 20.0)
        val r = PolarAlignSolver.solve(pts, lat, lst)
        assertNotNull(r)
        assertTrue(r!!.totalErrorArcmin < 0.3)
    }

    @Test
    fun quality_highForWideSpacing() {
        val lat = 40.0
        val lst = 6.0
        val wide = synth(lat, lst, 5.0, 3.0, 120.0, 55.0, 25.0)
        val narrow = synth(lat, lst, 5.0, 3.0, 120.0, 55.0, 3.0)
        val rw = PolarAlignSolver.solve(wide, lat, lst)!!
        val rn = PolarAlignSolver.solve(narrow, lat, lst)!!
        assertTrue("大间隔质量应更高：wide=${rw.quality} narrow=${rn.quality}", rw.quality >= rn.quality)
    }

    @Test
    fun advice_containsDirection() {
        val lat = 40.0
        val lst = 6.0
        val pts = synth(lat, lst, altErr = 12.0, azErr = 8.0, 120.0, 55.0, 15.0)
        val r = PolarAlignSolver.solve(pts, lat, lst)!!
        val advice = r.advice()
        assertTrue(advice.contains("降低"))
        assertTrue(advice.contains("向西"))
        assertTrue(advice.contains("误差"))
    }

    @Test
    fun degeneratePoints_returnNull() {
        // 三点完全相同 → 无法确定平面
        val p = PolarAlignSolver.SkyPoint(100.0, 50.0)
        val r = PolarAlignSolver.solve(listOf(p, p, p), 40.0, 6.0)
        assertTrue(r == null || r.totalErrorArcmin < 0.001)
    }
}
