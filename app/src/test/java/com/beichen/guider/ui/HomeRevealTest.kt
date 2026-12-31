package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRevealTest {
    @Test fun wallpaperAppearsBeforeTheControlsAndBothReachTheSavedAppearance() {
        assertEquals(0f, HomeReveal.wallpaperAlpha(0f), 0f)
        assertTrue(HomeReveal.wallpaperAlpha(0.3f) > 0f)
        assertEquals(0f, HomeReveal.controlsAlpha(0.3f), 0f)
        assertTrue(HomeReveal.controlsAlpha(0.6f) > 0f)
        assertEquals(1f, HomeReveal.wallpaperAlpha(1f), 0f)
        assertEquals(1f, HomeReveal.controlsAlpha(1f), 0f)
    }

    @Test fun neitherLayerFlashesOrOvershootsDuringTheFade() {
        var wallpaper = 0f
        var controls = 0f
        for (frame in 0..100) {
            val progress = frame / 100f
            val next = HomeReveal.wallpaperAlpha(progress)
            val foreground = HomeReveal.controlsAlpha(progress)
            assertTrue(next in wallpaper..1f)
            assertTrue(foreground in controls..next)
            wallpaper = next
            controls = foreground
        }
    }
}
