package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRevealTest {
    @Test fun wallpaperHasTimeToSettleBeforeTheControlsRise() {
        fun at(ms: Int) = ms.toFloat() / HomeReveal.DURATION_MS
        assertEquals(0f, HomeReveal.wallpaperAlpha(0f), 0f)
        assertTrue(HomeReveal.wallpaperAlpha(at(500)) in 0.3f..0.8f)
        for (ms in 1_050..1_150 step 10) {
            assertEquals(0f, HomeReveal.logoAlpha(at(ms)), 0f)
            assertEquals(1f, HomeReveal.wallpaperAlpha(at(ms)), 0f)
            assertEquals(0f, HomeReveal.controlsAlpha(at(ms)), 0f)
        }
        assertTrue(HomeReveal.controlsAlpha(at(1_550)) in 0.3f..0.9f)
        assertEquals(1f, HomeReveal.wallpaperAlpha(1f), 0f)
        assertEquals(1f, HomeReveal.controlsAlpha(1f), 0f)
    }

    @Test fun neitherLayerFlashesOrOvershootsDuringTheFade() {
        var logo = 1f
        var wallpaper = 0f
        var controls = 0f
        for (frame in 0..100) {
            val progress = frame / 100f
            val ink = HomeReveal.logoAlpha(progress)
            val next = HomeReveal.wallpaperAlpha(progress)
            val foreground = HomeReveal.controlsAlpha(progress)
            assertTrue(ink in 0f..logo)
            assertTrue(ink + next > 0.5f)
            if (foreground > 0f) {
                assertEquals(0f, ink, 0f)
                assertEquals(1f, next, 0f)
            }
            logo = ink
            assertTrue(next in wallpaper..1f)
            assertTrue(foreground in controls..next)
            wallpaper = next
            controls = foreground
        }
    }

    @Test fun fasterLaunchOnlyNeedsTheUnfinishedPartOfTheDrawing() {
        assertEquals(640L, LaunchLogo.remainingMillis(1_000L, 1_740L, 2_100L))
        assertEquals(0L, LaunchLogo.remainingMillis(1_000L, 1_740L, 3_000L))
        assertEquals(0L, LaunchLogo.remainingMillis(1_100L, 1_740L, 1_000L))
        assertEquals(0L, LaunchLogo.remainingMillis(null, 1_740L, 1_000L))
        assertEquals(0L, LaunchLogo.remainingMillis(200L, null, 1_000L))
        assertEquals(0L, LaunchLogo.remainingMillis(600L, 0L, 1_000L))
        assertEquals(2_000L, LaunchLogo.remainingMillis(1_000L, Long.MAX_VALUE, 1_000L))
    }
}
