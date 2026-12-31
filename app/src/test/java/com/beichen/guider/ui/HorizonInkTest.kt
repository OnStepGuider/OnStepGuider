package com.beichen.guider.ui

import com.beichen.guider.ui.theme.EmberPalette
import com.beichen.guider.ui.theme.HorizonCustomSwatches
import com.beichen.guider.ui.theme.LunarPalette
import com.beichen.guider.ui.theme.NightRedPalette
import com.beichen.guider.ui.theme.paletteForAccentArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorizonInkTest {
    @Test fun homeAndToolsUseEveryCurrentPaletteIncludingCustomColors() {
        for (argb in HorizonCustomSwatches.map { it.argb } + 0xff84cdef.toInt()) {
            val palette = paletteForAccentArgb(argb)
            val ink = HorizonInk(palette)
            assertFalse(ink.night)
            assertEquals(palette.bgCanvas, ink.background)
            assertEquals(palette.surface, ink.panel)
            assertEquals(palette.textPrimary, ink.primary)
            assertEquals(palette.textSecondary, ink.secondary)
            assertEquals(palette.accent, ink.accent)
            assertEquals(palette.border, ink.stroke)
            assertEquals(palette.ok, ink.diagnostics)
            assertEquals(palette.raColor, ink.explore)
        }
    }

    @Test fun transitionKeepsTheHostSurfaceEvenWhenAccentAlreadyChanged() {
        val ink = HorizonInk(EmberPalette.copy(accent = LunarPalette.accent))
        assertEquals(LunarPalette.accent, ink.accent)
        assertEquals(EmberPalette.surface, ink.panel)
    }

    @Test fun redModeOverridesColoredToolIcons() {
        val ink = HorizonInk(NightRedPalette)
        assertTrue(ink.night)
        assertEquals(NightRedPalette.accent, ink.accent)
        assertEquals(ink.accent, ink.diagnostics)
        assertEquals(ink.accent, ink.explore)
    }
}
