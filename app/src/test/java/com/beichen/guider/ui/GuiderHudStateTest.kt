package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GuiderHudStateTest {

    @Test
    fun `drag tracks the entire width in either direction and clamps at the handle`() {
        val stops = HudStops(320, 240)
        assertEquals(230f, stops.drag(0f, 230f))
        assertEquals(60f, stops.drag(320f, -260f))
        assertEquals(0f, stops.drag(80f, -100f))
        assertEquals(320f, stops.drag(160f, 250f))
    }

    @Test
    fun `slow releases snap to nearest measured anchor across densities`() {
        for (scale in 1..4) {
            val stops = HudStops(300 * scale, 220 * scale)
            for (level in GuiderHudLevel.values()) {
                assertEquals(level, stops.settle(stops.position(level), 0f, 360f * scale))
            }
            assertEquals(GuiderHudLevel.FULL, stops.settle(39f * scale, 300f * scale, 360f * scale))
            assertEquals(GuiderHudLevel.HALF, stops.settle(41f * scale, 0f, 360f * scale))
            assertEquals(GuiderHudLevel.HALF, stops.settle(189f * scale, 0f, 360f * scale))
            assertEquals(GuiderHudLevel.COLLAPSED, stops.settle(191f * scale, 0f, 360f * scale))
        }
    }

    @Test
    fun `fling respects final direction and can skip the middle anchor`() {
        val stops = HudStops(300, 220)
        assertEquals(GuiderHudLevel.HALF, stops.settle(20f, 600f, 360f))
        assertEquals(GuiderHudLevel.COLLAPSED, stops.settle(30f, 1800f, 360f))
        assertEquals(GuiderHudLevel.FULL, stops.settle(240f, -2200f, 360f))
        assertEquals(GuiderHudLevel.HALF, stops.settle(210f, -650f, 360f))
    }

    @Test
    fun `interrupted motion starts at displayed offset and has bounded duration`() {
        val stops = HudStops(300, 220)
        val interrupted = 174.8f
        assertEquals(interrupted, stops.drag(interrupted, 0f))
        assertEquals(144.8f, stops.drag(interrupted, -30f))
        assertEquals(90L, stops.durationMs(5f, 1500f))
        assertEquals(250L, stops.durationMs(-300f, 0f))
        assertEquals(stops.durationMs(70f, 0f), stops.durationMs(70f, -3000f))
    }

    @Test
    fun `compact top bar reserves space for all four tabs and stop`() {
        for (width in 464..820) {
            for (scale in listOf(1f, 1.3f, 1.6f, 2f)) {
                val bar = consoleBarLayout(width, scale)
                if (!bar.compact) continue
                val tabs = width - 239 - bar.linkWidth - bar.trackWidth
                org.junit.Assert.assertTrue("width=$width scale=$scale", tabs >= 4 * 28)
            }
        }
        assertEquals(false, consoleBarLayout(882, 1f).compact)
    }

    @Test
    fun `short camera hint stays between star readout and direction keys`() {
        assertEquals(0, cameraHintHeight(-1))
        assertEquals(0, cameraHintHeight(23))
        assertEquals(25, cameraHintHeight(25))
        assertEquals(34, cameraHintHeight(100))
    }

    @Test
    fun `small drag below step threshold keeps current level`() {
        for (level in GuiderHudLevel.values()) {
            assertEquals(level, resolveNextHudLevel(level, collapseDeltaPx = 0f, stepThresholdPx = 42f))
            assertEquals(level, resolveNextHudLevel(level, collapseDeltaPx = 41.9f, stepThresholdPx = 42f))
            assertEquals(level, resolveNextHudLevel(level, collapseDeltaPx = -41.9f, stepThresholdPx = 42f))
        }
    }

    @Test
    fun `medium collapse gesture steps down one level from FULL to HALF to COLLAPSED`() {
        assertEquals(
            GuiderHudLevel.HALF,
            resolveNextHudLevel(GuiderHudLevel.FULL, collapseDeltaPx = 60f, stepThresholdPx = 42f),
        )
        assertEquals(
            GuiderHudLevel.COLLAPSED,
            resolveNextHudLevel(GuiderHudLevel.HALF, collapseDeltaPx = 60f, stepThresholdPx = 42f),
        )
        assertEquals(
            GuiderHudLevel.COLLAPSED,
            resolveNextHudLevel(GuiderHudLevel.COLLAPSED, collapseDeltaPx = 60f, stepThresholdPx = 42f),
        )
    }

    @Test
    fun `medium expand gesture steps up one level from COLLAPSED to HALF to FULL`() {
        assertEquals(
            GuiderHudLevel.HALF,
            resolveNextHudLevel(GuiderHudLevel.COLLAPSED, collapseDeltaPx = -60f, stepThresholdPx = 42f),
        )
        assertEquals(
            GuiderHudLevel.FULL,
            resolveNextHudLevel(GuiderHudLevel.HALF, collapseDeltaPx = -60f, stepThresholdPx = 42f),
        )
        assertEquals(
            GuiderHudLevel.FULL,
            resolveNextHudLevel(GuiderHudLevel.FULL, collapseDeltaPx = -60f, stepThresholdPx = 42f),
        )
    }

    @Test
    fun `large swipe jumps two levels directly between FULL and COLLAPSED`() {
        assertEquals(
            GuiderHudLevel.COLLAPSED,
            resolveNextHudLevel(GuiderHudLevel.FULL, collapseDeltaPx = 150f, stepThresholdPx = 42f, bigThresholdPx = 140f),
        )
        assertEquals(
            GuiderHudLevel.FULL,
            resolveNextHudLevel(GuiderHudLevel.COLLAPSED, collapseDeltaPx = -150f, stepThresholdPx = 42f, bigThresholdPx = 140f),
        )
        assertEquals(
            GuiderHudLevel.COLLAPSED,
            resolveNextHudLevel(GuiderHudLevel.HALF, collapseDeltaPx = 180f, stepThresholdPx = 42f, bigThresholdPx = 140f),
        )
        assertEquals(
            GuiderHudLevel.FULL,
            resolveNextHudLevel(GuiderHudLevel.HALF, collapseDeltaPx = -180f, stepThresholdPx = 42f, bigThresholdPx = 140f),
        )
    }

    @Test
    fun `tap cycle transitions COLLAPSED to HALF to FULL to COLLAPSED`() {
        assertEquals(GuiderHudLevel.HALF, cycleHudLevelOnTap(GuiderHudLevel.COLLAPSED))
        assertEquals(GuiderHudLevel.FULL, cycleHudLevelOnTap(GuiderHudLevel.HALF))
        assertEquals(GuiderHudLevel.COLLAPSED, cycleHudLevelOnTap(GuiderHudLevel.FULL))
    }
}
