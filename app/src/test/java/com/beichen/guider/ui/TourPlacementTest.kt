package com.beichen.guider.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TourPlacementTest {
    private val landscape = Rect(12f, 8f, 856f, 382f)
    private val stop = Rect(784f, 8f, 856f, 50f)

    private fun place(screen: Rect, stop: Rect, target: Rect?): Rect {
        val slot = tourSlot(screen, target, stop, 320f, 175f)
        val card = slot.place(minOf(320f, slot.bounds.width), minOf(175f, slot.bounds.height))
        assertTrue("气泡无可用空间 $card", card.width > 0f && card.height > 0f)
        assertTrue("气泡 $card 超出安全区 $screen", card.left >= screen.left && card.top >= screen.top &&
            card.right <= screen.right && card.bottom <= screen.bottom)
        assertFalse("气泡 $card 遮挡 STOP $stop", card.overlaps(stop))
        return card
    }

    private fun checkAnchor(screen: Rect, stop: Rect, target: Rect) {
        val card = place(screen, stop, target)
        assertFalse("气泡 $card 遮挡高亮 $target", card.overlaps(target))
        // 用短边的比例限制空隙，不依赖气泡朝向或箭头尺寸。
        assertTrue("气泡 $card 离高亮 $target 太远",
            target.inflate(minOf(screen.width, screen.height) / 4f).overlaps(card))
    }

    @Test fun followsLandscapeTabsAndPortraitDock() {
        checkAnchor(landscape, stop, Rect(454f, 8f, 712f, 50f))
        checkAnchor(Rect(12f, 28f, 378f, 824f), Rect(308f, 28f, 378f, 70f),
            Rect(12f, 766f, 378f, 824f))
    }

    @Test fun keepsStopVisibleOnConsoleAndFullScreenSkyChart() {
        checkAnchor(landscape, stop, stop)
        val skyStop = Rect(784f, 340f, 856f, 382f)
        checkAnchor(landscape, skyStop, skyStop)
        checkAnchor(landscape, skyStop, Rect(812f, 12f, 856f, 56f))
    }

    @Test fun toleratesMissingAndFullScreenTargets() {
        place(landscape, stop, null)
        place(landscape, stop, landscape)
    }

    @Test fun shrinksOnVerySmallScreensWithoutCoveringStop() {
        val small = Rect(8f, 6f, 248f, 162f)
        val smallStop = Rect(176f, 6f, 248f, 46f)
        place(small, smallStop, null)
        place(small, smallStop, small)
    }
}
