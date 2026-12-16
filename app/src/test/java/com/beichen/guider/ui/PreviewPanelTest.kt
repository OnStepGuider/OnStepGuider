package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import com.beichen.guider.ui.PreviewPanel.*

class PreviewPanelTest {
    @Test fun interiorBandStartsAfterSystemBackAndSpans144dp() {
        for (system in listOf(0f, 24f, 48f)) {
            val edge = maxOf(24f, system + 6f)
            assertEquals(CLEAN, CLEAN.swipe(edge - 1, system, -120f, 0f))
            assertEquals(FULL, CLEAN.swipe(edge, system, -120f, 0f))
            assertEquals(FULL, CLEAN.swipe(edge + 144, system, -120f, 0f))
            assertEquals(CLEAN, CLEAN.swipe(edge + 145, system, -120f, 0f))
        }
    }

    @Test fun smallOrVerticalDragsDoNotChangePanels() {
        for (level in PreviewPanel.entries) {
            assertEquals(level, level.swipe(90f, 20f, 31f, 1f))
            assertEquals(level, level.swipe(90f, 20f, -64f, 57f))
        }
    }

    @Test fun tapAndLongSwipeSkipQuickView() {
        assertEquals(QUICK, FULL.swipe(200f, 28f, 45f, 0f))
        assertEquals(CLEAN, FULL.swipe(200f, 28f, 110f, 0f))
        assertEquals(QUICK, CLEAN.swipe(110f, 28f, -45f, 0f))
        assertEquals(FULL, QUICK.tap())
        assertEquals(CLEAN, FULL.tap())
        assertEquals(FULL, CLEAN.tap())
    }
}
