package com.beichen.guider.guide

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class GuidePreviewLayoutTest {
    @Test
    fun opaqueLayerSeparatesCaptureSurfacesFromGuideOverlayInBothLayouts() {
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for (layout in listOf("layout", "layout-land")) {
            val xml = parser.parse(File("src/main/res/$layout/activity_main.xml"))
            val nodes = xml.getElementsByTagName("*")
            val views = (0 until nodes.length).map { nodes.item(it) as Element }
            fun view(id: String) = views.single { it.getAttribute("android:id") == "@+id/$id" }
            val preview = view("previewBox")
            val layer = view("liveFrameLayer")
            val frame = view("liveFrame")
            for (id in listOf("cameraHost", "uvcHost", "liveFrameLayer", "overlay")) {
                assertEquals(layout, preview, view(id).parentNode)
            }
            val order = listOf("cameraHost", "uvcHost", "liveFrameLayer", "overlay")
                .map { views.indexOf(view(it)) }
            assertTrue(layout, order.take(2).all { it < order[2] } && order[2] < order[3])
            assertEquals(layout, "@android:color/black", layer.getAttribute("android:background"))
            assertEquals(layout, "match_parent", layer.getAttribute("android:layout_width"))
            assertEquals(layout, "match_parent", layer.getAttribute("android:layout_height"))
            assertEquals(layout, layer, frame.parentNode)
            assertEquals(layout, "fitCenter", frame.getAttribute("android:scaleType"))
        }
    }

    @Test
    fun panningKeepsSmallAxesCenteredAndLargeAxesInsideFrame() {
        for ((w, h) in listOf(1920 to 864, 864 to 1920)) {
            val view = ViewTransform().apply {
                setFrame(640, 480)
                setViewport(w, h)
            }
            view.pan(5000f, 5000f)
            assertTrue(view.isIdentity)
            for ((fw, fh) in listOf(640 to 480, 1280 to 960, 1280 to 1024)) {
                view.reset()
                view.setFrame(fw, fh)
                view.applyZoom(2f, w / 2f, h / 2f)
                val ratio = 2f * minOf(w.toFloat() / fw, h.toFloat() / fh)
                val gapX = w - fw * ratio
                val gapY = h - fh * ratio
                view.pan(-10000f, -10000f)
                assertEquals(if (gapX > 0) gapX / 2 else gapX, view.toViewX(0.0), 0.01f)
                assertEquals(if (gapY > 0) gapY / 2 else gapY, view.toViewY(0.0), 0.01f)
                view.pan(10000f, 10000f)
                assertEquals(maxOf(0f, gapX / 2), view.toViewX(0.0), 0.01f)
                assertEquals(maxOf(0f, gapY / 2), view.toViewY(0.0), 0.01f)
            }
        }
    }

    @Test
    fun guideCoordinatesRoundTripAcrossRotationsAndZoom() {
        val view = ViewTransform().apply { setFrame(640, 480) }
        view.setViewport(1920, 864)
        // FIT_CENTER 将 640×480 等比放大至 1152×864，左右各留 384 像素。
        assertEquals(384f, view.fit().left, 0.01f)
        assertEquals(0f, view.fit().top, 0.01f)
        assertEquals(0.0, view.toFrameX(384f), 0.01)
        assertEquals(640.0, view.toFrameX(1536f), 0.01)
        assertEquals(0.0, view.toFrameY(0f), 0.01)
        assertEquals(480.0, view.toFrameY(864f), 0.01)
        view.applyZoom(2f, 960f, 432f)
        view.pan(140f, -80f)
        for ((w, h) in listOf(864 to 1920, 1200 to 900, 1920 to 864)) {
            view.setViewport(w, h)
            val x = view.toFrameX(w / 2f)
            val y = view.toFrameY(h / 2f)
            assertTrue(x in 0.0..640.0 && y in 0.0..480.0)
            assertEquals(w / 2f, view.toViewX(x), 0.01f)
            assertEquals(h / 2f, view.toViewY(y), 0.01f)
        }
    }
}
