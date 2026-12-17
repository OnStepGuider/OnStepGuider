package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertNull
import kotlin.math.cos
import kotlin.math.sin

/**
 * Plate solve 数学核心单测：合成一个视场（已知中心 + 已知相机相似变换），
 * 把星表星投影成"观测像素坐标"，验证求解器能把视场中心反解回来。
 */
class PlateSolveMathTest {

    /** 合成场景：真实中心、相机相似变换（缩放+旋转+平移），返回图像点 + 星表候选点 */
    private data class Scene(
        val imagePts: List<PlateSolveMath.Xy>,
        val catPts: List<PlateSolveMath.CatPoint>,
        val approx: PlateSolveMath.RaDec,
        val centerPx: PlateSolveMath.Xy,
        val trueCenter: PlateSolveMath.RaDec,
    )

    private fun buildScene(
        centerRa: Double, centerDec: Double,
        nStars: Int, spreadDeg: Double,
        scale: Double, rotDeg: Double, offX: Double, offY: Double,
        approxRa: Double = centerRa, approxDec: Double = centerDec,
        w: Int = 640, h: Int = 480,
        mirror: Boolean = false,
    ): Scene {
        val trueC = PlateSolveMath.RaDec(centerRa, centerDec)
        val approx = PlateSolveMath.RaDec(approxRa, approxDec)
        val img = ArrayList<PlateSolveMath.Xy>()
        val cat = ArrayList<PlateSolveMath.CatPoint>()
        val rot = Math.toRadians(rotDeg)
        val cosR = cos(rot); val sinR = sin(rot)
        // 真实中心在 approx 切平面上的位置；图像要让它落在画面中心，
        // 否则"图像中心"对应的就不是 trueCenter（approx 偏离时尤其明显）
        val centerProj = PlateSolveMath.project(approx, centerRa, centerDec)
        for (i in 0 until nStars) {
            // 在真实中心周围撒星（螺旋分布，避免共线）
            val ang = i * 2.399963 // 黄金角
            val r = spreadDeg * kotlin.math.sqrt((i + 1.0) / nStars)
            val starRa = centerRa + r * cos(ang) / cos(Math.toRadians(centerDec))
            val starDec = centerDec + r * sin(ang)
            // 星表投影（用 approx 中心，模拟"大致知道指向"）
            val xy = PlateSolveMath.project(approx, starRa, starDec)
            if (!xy.x.isFinite()) continue
            // 相机相似变换：切平面(弧度) → 像素。减去中心投影，使真实中心落在画面中心
            var u = (xy.x - centerProj.x) * scale
            var v = (xy.y - centerProj.y) * scale
            if (mirror) v = -v
            val px = cosR * u - sinR * v + w / 2.0 + offX
            val py = sinR * u + cosR * v + h / 2.0 + offY
            img.add(PlateSolveMath.Xy(px, py))
            cat.add(PlateSolveMath.CatPoint(xy, starRa, starDec, 5.0 + i * 0.1))
        }
        return Scene(img, cat, approx, PlateSolveMath.Xy(w / 2.0, h / 2.0), trueC)
    }

    private fun solveScene(s: Scene, mirror: Boolean = false): PlateSolveMath.Solve? =
        PlateSolveMath.solve(s.imagePts, s.catPts, s.approx, s.centerPx, tolPix = 4.0, mirror = mirror)

    @Test
    fun gnomonic_roundTrip() {
        val c = PlateSolveMath.RaDec(120.0, 55.0)
        val ra = 121.5; val dec = 54.2
        val xy = PlateSolveMath.project(c, ra, dec)
        val back = PlateSolveMath.unproject(c, xy.x, xy.y)
        assertEquals(ra, back.raDeg, 1e-6)
        assertEquals(dec, back.decDeg, 1e-6)
    }

    @Test
    fun solve_noRotationNoOffset() {
        val s = buildScene(120.0, 55.0, 12, 1.0, scale = 20000.0, rotDeg = 0.0, offX = 0.0, offY = 0.0)
        val r = solveScene(s)
        assertNotNull(r)
        assertEquals(s.trueCenter.raDeg, r!!.center.raDeg, 0.05)
        assertEquals(s.trueCenter.decDeg, r.center.decDeg, 0.05)
        assertTrue(r.matched >= 6)
    }

    @Test
    fun solve_withRotationAndOffset() {
        val s = buildScene(80.0, 30.0, 14, 1.2, scale = 18000.0, rotDeg = 37.0, offX = 25.0, offY = -18.0)
        val r = solveScene(s)
        assertNotNull(r)
        assertEquals(s.trueCenter.raDeg, r!!.center.raDeg, 0.15)
        assertEquals(s.trueCenter.decDeg, r.center.decDeg, 0.15)
    }

    @Test
    fun scaleAndDistinctStarChecks() {
        val s = buildScene(80.0, 30.0, 8, 1.2, 18000.0, 37.0, 25.0, -18.0)
        val duplicated = s.imagePts.take(3) + s.imagePts.take(2)
        val fit = PlateSolveMath.solve(duplicated, s.catPts, s.approx, s.centerPx, 3.0,
            expectedPixelsPerRad = 18000.0)
        assertEquals(3, fit?.matched)
        assertNull(PlateSolveMath.solve(s.imagePts, s.catPts, s.approx, s.centerPx, 3.0,
            expectedPixelsPerRad = 100.0))
    }

    @Test
    fun solve_mirroredCamera() {
        val s = buildScene(200.0, -25.0, 14, 1.0, scale = 20000.0, rotDeg = 15.0, offX = 10.0, offY = 10.0, mirror = true)
        val r = solveScene(s, mirror = true)
        val transform = checkNotNull(r).sim
        s.catPts.zip(s.imagePts).forEach { (star, pixel) ->
            val projected = transform.map(star.xy)
            assertEquals(pixel.x, projected.x, 1e-5)
            assertEquals(pixel.y, projected.y, 1e-5)
            val inverse = transform.inv(pixel)
            assertEquals(star.xy.y, inverse.y, 1e-9)
        }
        assertNotNull(r)
        assertEquals(s.trueCenter.raDeg, r!!.center.raDeg, 0.08)
        assertEquals(s.trueCenter.decDeg, r.center.decDeg, 0.08)
    }

    @Test
    fun solve_approxCenterOffByOneDegree() {
        // Goto 指向误差 ~1°：approx 与真实中心不一致
        val s = buildScene(120.0, 55.0, 14, 1.2, scale = 19000.0, rotDeg = 22.0, offX = 0.0, offY = 0.0,
            approxRa = 119.2, approxDec = 55.6)
        val r = solveScene(s)
        assertNotNull(r)
        assertEquals(s.trueCenter.raDeg, r!!.center.raDeg, 0.12)
        assertEquals(s.trueCenter.decDeg, r.center.decDeg, 0.12)
    }

    @Test
    fun separation_known() {
        // 天狼星(101.29,-16.72) 与 参宿四(88.79,7.41) 角距约 27.1°
        val d = PlateSolveMath.separationDeg(101.287, -16.716, 88.793, 7.407)
        assertEquals(27.1, d, 0.5)
    }
}
