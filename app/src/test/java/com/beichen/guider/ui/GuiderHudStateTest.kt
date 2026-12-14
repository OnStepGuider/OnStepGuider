package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GuiderHudStateTest {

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
