package com.beichen.guider.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画面缩放/平移的几何：屏幕↔相机像素互逆、缩放焦点不跑、平移不拖出黑边 */
class ViewTransformTest {

    /** 640×480 的帧放在 800×600 的控件里：等比缩放 1.25，上下留 0，左右留 0（比例相同则满屏） */
    private fun t1(): ViewTransform = ViewTransform().apply {
        setViewport(800, 600)
        setFrame(640, 480)
    }

    @Test
    fun identityMapsCenterAndCorners() {
        val t = t1()
        // 满屏：fit 就是整块控件
        assertEquals(0f, t.toViewX(0.0), 1e-3f)
        assertEquals(800f, t.toViewX(640.0), 1e-3f)
        assertEquals(400f, t.toViewX(320.0), 1e-3f)
        assertEquals(300f, t.toViewY(240.0), 1e-3f)
        assertTrue(t.isIdentity)
    }

    @Test
    fun croppedFrameFillsViewportWithoutBlackBars() {
        // 640×480 (4:3) 铺进 960×540 (16:9)：CENTER_CROP 宽度满屏、高度放大裁掉上下。
        // 缩放比取 max(960/640=1.5, 540/480=1.125)=1.5，画面 960×720，left=0、top=-90。
        val t = ViewTransform().apply {
            setViewport(960, 540)
            setFrame(640, 480)
        }
        val f = t.fit()
        assertEquals(0f, f.left, 1e-3f)
        assertEquals(-90f, f.top, 1e-3f)
        assertEquals(960f, f.w, 1e-3f)
        assertEquals(720f, f.h, 1e-3f)
        // 左右两端刚好贴住视口，不再有黑边
        assertEquals(0f, t.toViewX(0.0), 1e-3f)
        assertEquals(960f, t.toViewX(640.0), 1e-3f)
    }

    @Test
    fun zoomKeepsFocusPixelFixed() {
        val t = t1()
        val focusX = 500f
        val focusY = 200f
        val before = t.toFrameX(focusX)
        t.applyZoom(2.0f, focusX, focusY)
        assertEquals(2f, t.scale, 1e-3f)
        // 焦点下的那个相机像素，缩放后仍然在同一个屏幕位置
        assertEquals(before, t.toFrameX(focusX), 0.01)
        assertEquals(focusX, t.toViewX(before), 0.5f)
    }

    @Test
    fun roundTripViewToFrameAndBack() {
        val t = t1()
        t.applyZoom(3.0f, 400f, 300f)
        for (px in listOf(0.0, 100.0, 320.0, 639.0)) {
            for (py in listOf(0.0, 200.0, 479.0)) {
                val vx = t.toViewX(px)
                val vy = t.toViewY(py)
                assertEquals(px, t.toFrameX(vx), 0.01)
                assertEquals(py, t.toFrameY(vy), 0.01)
            }
        }
    }

    @Test
    fun panIsClampedToImageEdges() {
        val t = t1()
        t.applyZoom(2.0f, 400f, 300f)
        // 放大 2 倍后画面比控件大，往死里拖也不该露出黑边
        t.pan(5000f, 5000f)
        val f = t.fit()
        assertTrue(t.tx <= 0f || t.tx + 1e-3f >= 0f)
        assertTrue((f.left * t.scale + t.tx) <= 1e-3f)
        t.pan(-10000f, -10000f)
        assertTrue((f.left * t.scale + f.w * t.scale + t.tx) >= 800f - 1e-3f)
    }

    @Test
    fun panDoesNothingAtIdentity() {
        val t = t1()
        t.pan(200f, 120f)
        // 未放大时平移会被夹回居中，等于没动
        assertTrue(t.isIdentity)
        assertEquals(0f, t.tx, 1e-3f)
        assertEquals(0f, t.ty, 1e-3f)
    }

    @Test
    fun zoomOutBelowOneIsClamped() {
        val t = t1()
        t.applyZoom(0.3f, 400f, 300f)
        assertEquals(1f, t.scale, 1e-3f)
        assertTrue(t.isIdentity)
    }

    @Test
    fun resetReturnsToIdentity() {
        val t = t1()
        t.applyZoom(4.0f, 100f, 100f)
        t.pan(-300f, -200f)
        assertFalse(t.isIdentity)
        t.reset()
        assertTrue(t.isIdentity)
    }
}
