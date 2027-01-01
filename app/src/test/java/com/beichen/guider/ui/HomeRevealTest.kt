package com.beichen.guider.ui

import com.beichen.guider.ui.HomeReveal.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRevealTest {
    @Test fun wallpaperHasTimeToSettleBeforeTheControlsRise() {
        assertEquals(0f, HomeReveal.wallpaperAlpha(0f), 0f)
        assertTrue(HomeReveal.wallpaperAlpha(500f) in 0.3f..0.8f)
        for (ms in 1_050..1_150 step 10) {
            assertEquals(0f, HomeReveal.logoAlpha(ms.toFloat()), 0f)
            assertEquals(1f, HomeReveal.wallpaperAlpha(ms.toFloat()), 0f)
            Part.entries.forEach { assertEquals(0f, HomeReveal.controlsAlpha(ms.toFloat(), it), 0f) }
        }
    }

    @Test fun controlsRiseInReadingOrderWithoutFlashingOrOvershooting() {
        val order = listOf(Part.HEADER, Part.CLOCK, Part.PREPARATION, Part.NAVIGATION)
        val halfway = order.map { HomeReveal.controlsAlpha(1_750f, it) }
        assertTrue(halfway.zipWithNext().all { (first, second) -> first > second })
        assertTrue(halfway.last() > 0f && halfway.first() < 1f)
        var logo = 1f
        var wallpaper = 0f
        var controls = List(order.size) { 0f }
        for (ms in 0..HomeReveal.DURATION_MS) {
            val elapsed = ms.toFloat()
            val ink = HomeReveal.logoAlpha(elapsed)
            val next = HomeReveal.wallpaperAlpha(elapsed)
            val foreground = order.map { HomeReveal.controlsAlpha(elapsed, it) }
            assertTrue(ink in 0f..logo)
            assertTrue(ink + next > 0.5f)
            assertTrue(next in wallpaper..1f)
            foreground.forEachIndexed { index, opacity ->
                assertTrue(opacity in controls[index]..next)
                if (opacity > 0f) {
                    assertEquals(0f, ink, 0f)
                    assertEquals(1f, next, 0f)
                }
            }
            logo = ink
            wallpaper = next
            controls = foreground
        }
        assertEquals(List(order.size) { 1f }, controls)
    }

    @Test fun stopIsAvailableBeforeTheBottomTabsBecomeVisible() {
        Part.entries.forEach { part ->
            assertTrue(!HomeReveal.interactive(0f, part))
            assertTrue(HomeReveal.interactive(HomeReveal.DURATION_MS.toFloat(), part))
        }
        assertTrue(HomeReveal.interactive(1_430f, Part.HEADER))
        assertTrue(!HomeReveal.interactive(1_430f, Part.NAVIGATION))
    }

    @Test fun slowFirstDrawDoesNotSkipTheFade() {
        // 冷启动实录在按钮首次绘制时连续丢了约 550 ms 的帧。
        for (ms in 1_150..HomeReveal.DURATION_MS step 10) {
            val before = ms.toFloat()
            val after = HomeReveal.advance(before, 550f, 1f)
            assertTrue(after > before || ms == HomeReveal.DURATION_MS)
            Part.entries.forEach { part ->
                val change = HomeReveal.controlsAlpha(after, part) - HomeReveal.controlsAlpha(before, part)
                assertTrue(change in 0f..0.1f)
            }
        }
    }

    @Test fun regularFramesRespectSystemAnimationSpeedAndDisabledAnimations() {
        assertEquals(1166f, HomeReveal.advance(1150f, 16f, 1f), 0f)
        assertEquals(1158f, HomeReveal.advance(1150f, 16f, 2f), 0f)
        assertEquals(1182f, HomeReveal.advance(1150f, 16f, 0.5f), 0f)
        val end = HomeReveal.DURATION_MS.toFloat()
        assertEquals(end, HomeReveal.advance(0f, 16f, 0f), 0f)
        assertEquals(end, HomeReveal.advance(end - 3f, 16f, 1f), 0f)
    }

    @Test fun artworkCoversTheWindowAndKeepsTheObserverTelescopeAndMoonInFrame() {
        for ((w, h) in listOf(2400 to 1080, 1080 to 2400, 1920 to 1080, 1280 to 800,
            1080 to 1080, 1440 to 1920, 2560 to 1080, 360 to 900, 800 to 320)) {
            val frame = requireNotNull(launchFrame(w, h))
            val scale = frame.side / 600f
            fun x(pos: Float) = frame.left + (200f + pos) * scale
            fun y(pos: Float) = frame.top + (190f + pos) * scale
            assertTrue(x(-200f) <= 0 && x(400f) >= w)
            assertTrue(y(-190f) <= 0 && y(410f) >= h)
            assertTrue(x(32f) > 0 && x(179f) < w)
            assertTrue(y(26f) > 0 && y(193f) < h)
            assertTrue(y(192f) - y(27f) > minOf(w, h) * 0.8f)
            assertTrue(y(170f) / h in 0.69f..0.84f)
        }
    }

    @Test fun waitForLayoutBeforeChoosingTheFullScreenBounds() {
        assertEquals(null, launchFrame(0, 0))
        assertEquals(null, launchFrame(960, 0))
        assertEquals(null, launchFrame(0, 460))
    }
}
