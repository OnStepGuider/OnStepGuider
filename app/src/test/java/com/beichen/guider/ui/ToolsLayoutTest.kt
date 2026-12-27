package com.beichen.guider.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ToolsLayoutTest {
    @Test fun contributorCardsFitBelowShortcutsAndLeaveRoomForLongNames() {
        for (height in listOf(300, 315, 322)) {
            val layout = ToolsLayout(612.dp, height.dp, 1f)
            assertTrue(layout.inlineContributorTitle && layout.alignContributorColumns)
            assertTrue(layout.headingHeight + layout.rowHeight * 3 + 2.dp + layout.gap * 2 +
                layout.footerHeight + layout.contributorHeight <= height.dp)
        }
        val narrow = ToolsLayout(430.dp, 235.dp, 1f)
        assertTrue(narrow.inlineContributorTitle)
        assertFalse(narrow.alignContributorColumns)
        assertFalse(ToolsLayout(430.dp, 235.dp, 1.3f).inlineContributorTitle)
    }

    @Test fun landscapeIncludesAllToolsAndShortcutsWithoutScrolling() {
        for ((width, height, scale) in listOf(
            Triple(612, 322, 1f), // 1600 × 720，280 dpi
            Triple(372, 231, 1f), // 800 × 480，240 dpi
            Triple(430, 235, 1.3f),
        )) {
            val layout = ToolsLayout(width.dp, height.dp, scale)
            assertFalse(layout.stacked)
            assertFalse(layout.stackShortcuts)
            assertTrue(layout.rowHeight >= 48.dp)
            assertTrue(layout.headingHeight + layout.rowHeight * 3 + 2.dp +
                layout.gap + layout.footerHeight <= height.dp)
            assertEquals(scale == 1f, layout.showHints)
            assertEquals(width == 612, layout.showDetails)
        }
    }

    @Test fun narrowOrMagnifiedWindowsStackInsteadOfSqueezingTheButtons() {
        val largeType = ToolsLayout(430.dp, 244.dp, 2f)
        assertFalse(largeType.stacked)
        assertFalse(largeType.showIcons)
        assertFalse(largeType.showHints)
        assertTrue(largeType.headingHeight + largeType.rowHeight * 3 + 2.dp +
            largeType.gap + largeType.footerHeight <= 244.dp)
        val layout = ToolsLayout(288.dp, 210.dp, 2f)
        assertTrue(layout.stacked)
        assertTrue(layout.stackShortcuts)
        assertFalse(layout.showDetails)
        assertTrue(layout.rowHeight >= 48.dp)
        assertTrue(ToolsLayout(380.dp, 152.dp, 1f).rowHeight >= 48.dp)
    }
}
