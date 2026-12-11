package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.hypot

/**
 * 双指缩放的锚定校验：捏合时焦点底下的天球点必须留在同一个像素上。
 * 之前的表现是「对着星捏合，整张图往中心滑」= 用户说的乱飘。
 */
class SkyZoomAnchorTest {

    private val h = 1000
    private val w = 2400

    /** 正投影：天球点 → 像素（与 SkyView.screen 一致，非 ±中心） */
    private fun px(alt: Double, az: Double, cAlt: Double, cAz: Double, fov: Double): Pair<Double, Double> {
        val p = SkyMath.project(alt, az, cAlt, cAz)!!
        val s = SkyMath.planeScale(w, h, fov)
        val x = w / 2.0 + p.first * s
        val y = h / 2.0 - p.second * s
        return x to y
    }

    @Test
    fun 焦点处的星在缩放前后落在同一像素() {
        val cAlt = 40.0
        val cAz = 180.0
        val oldFov = 90.0
        val newFov = 45.0
        // 手指捏合的中点：中心右上方 300/150 像素
        val fx = w / 2.0 + 300.0
        val fy = h / 2.0 - 150.0
        val pxOff = fx - w / 2.0
        val pyOff = h / 2.0 - fy

        // 旧视场下焦点对的是哪颗星
        val s1 = SkyMath.planeScale(w, h, oldFov)
        val (altP, azP) = SkyMath.unproject(pxOff / s1, pyOff / s1, cAlt, cAz)

        // 新中心
        val (altC, azC) = SkyMath.zoomCenterAnchor(pxOff, pyOff, w, h, oldFov, newFov, cAlt, cAz)
        val (x2, y2) = px(altP, azP, altC, azC, newFov)

        assertEquals(fx, x2, 1.0)
        assertEquals(fy, y2, 1.0)
        // 顺带确认新中心不是原地不动（那样等于没做锚定）
        assertEquals(true, hypot(altC - cAlt, SkyMath.norm180(azC - cAz)) > 1.0)
    }

    @Test
    fun 反向缩放回到原来的中心() {
        val cAlt = 25.0
        val cAz = 95.0
        val fx = w / 2.0 - 420.0
        val fy = h / 2.0 + 260.0
        val pxOff = fx - w / 2.0
        val pyOff = h / 2.0 - fy

        val fov1 = 60.0
        val fov2 = 30.0
        val fov3 = 60.0

        val (a1, z1) = SkyMath.zoomCenterAnchor(pxOff, pyOff, w, h, fov1, fov2, cAlt, cAz)
        val (a2, z2) = SkyMath.zoomCenterAnchor(pxOff, pyOff, w, h, fov2, fov3, a1, z1)

        assertEquals(cAlt, a2, 0.5)
        assertEquals(cAz, z2, 0.5)
    }

    @Test
    fun 焦点在正中心时不移动画面() {
        val (a, z) = SkyMath.zoomCenterAnchor(0.0, 0.0, w, h, 90.0, 60.0, 40.0, 180.0)
        assertEquals(40.0, a, 0.001)
        assertEquals(180.0, z, 0.001)
    }
}

