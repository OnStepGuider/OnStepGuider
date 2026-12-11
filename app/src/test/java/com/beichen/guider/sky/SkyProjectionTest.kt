package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * 投影比例必须让「整块画布」都落在 180° 那个圆盘（r=2）里：
 * 只要有一角落在外，那片区域就没有星点/网格，但银河贴图还在（画的是「你背后那片天」），
 * 屏幕边就会露出一圈和贴图对不上的缝。
 */
class SkyProjectionTest {

    @Test
    fun 各宽高比下四角都在圆盘内() {
        val sizes = listOf(
            2772 to 1160,   // 横屏手机
            2400 to 1014,   // 模拟器
            1280 to 2772,   // 竖屏
            1 to 1,         // 退化输入不能崩
        )
        for ((w, h) in sizes) {
            val maxFov = SkyMath.maxFovDeg(w, h)
            val scale = SkyMath.planeScale(w, h, maxFov)
            val cornerR = hypot(w / 2.0, h / 2.0) / scale
            assertTrue("w=$w h=$h 四角半径 $cornerR 应 ≤ 2", cornerR <= 2.0 + 1e-6)
            assertEquals(2.0, cornerR, 1e-6)
        }
    }

    @Test
    fun 视场内上限时竖边正好铺满高度() {
        val w = 2400
        val h = 1014
        val maxFov = SkyMath.maxFovDeg(w, h)
        // 竖边一半 = h/2 的像素，对应角距 maxFov/2
        val scale = SkyMath.planeScale(w, h, maxFov)
        val halfHeightR = (h / 2.0) / scale
        val halfAngle = 2.0 * Math.toDegrees(kotlin.math.atan(halfHeightR / 2.0))
        assertEquals(maxFov / 2.0, halfAngle, 1e-6)
    }

    @Test
    fun 缩小时比例不会被夹到比竖向要求更小() {
        val w = 2400
        val h = 1014
        // 小视场（放大）时竖向要求远大于铺满矩形的要求，应该原样返回
        val s = SkyMath.planeScale(w, h, 20.0)
        assertEquals(SkyMath.scaleForFov(20.0, h), s, 1e-9)
    }
}
