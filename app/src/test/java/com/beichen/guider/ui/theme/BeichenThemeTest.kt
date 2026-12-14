package com.beichen.guider.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeichenThemeTest {

    @Test
    fun resolveTimePreset_coversAll24HoursCorrectly() {
        for (h in 17..20) {
            assertEquals("hour=$h should be EMBER", HorizonThemePreset.EMBER, resolveTimePreset(h))
        }
        for (h in listOf(21, 22, 23, 0, 1, 2)) {
            assertEquals("hour=$h should be LUNAR", HorizonThemePreset.LUNAR, resolveTimePreset(h))
        }
        for (h in 3..16) {
            assertEquals("hour=$h should be TRANSIT", HorizonThemePreset.TRANSIT, resolveTimePreset(h))
        }
        assertEquals(HorizonThemePreset.LUNAR, resolveTimePreset(-1))
        assertEquals(HorizonThemePreset.LUNAR, resolveTimePreset(24))
    }

    @Test
    fun mockupPalettes_matchExactReferenceHexTokens() {
        assertEquals(0xFF131415.toInt(), EmberPalette.bgCanvas.toArgb())
        assertEquals(0xFFF7F2E9.toInt(), EmberPalette.textPrimary.toArgb())
        assertEquals(0xFFFF814B.toInt(), EmberPalette.accent.toArgb())

        assertEquals(0xFF14131B.toInt(), LunarPalette.bgCanvas.toArgb())
        assertEquals(0xFFF1EFF9.toInt(), LunarPalette.textPrimary.toArgb())
        assertEquals(0xFFB9ACFF.toInt(), LunarPalette.accent.toArgb())

        assertEquals(0xFF10130F.toInt(), TransitPalette.bgCanvas.toArgb())
        assertEquals(0xFFF1F4E9.toInt(), TransitPalette.textPrimary.toArgb())
        assertEquals(0xFFDCF56A.toInt(), TransitPalette.accent.toArgb())
    }

    @Test
    fun buildCustomPalette_picksHighContrastOnAccent() {
        val brightLime = buildCustomPalette(0xFFDCF56A.toInt())
        assertTrue("Bright lime should get dark onAccent", brightLime.onAccent.luminance() < 0.1f)

        val coral = buildCustomPalette(0xFFFF814B.toInt())
        assertTrue("Coral ember should get dark onAccent", coral.onAccent.luminance() < 0.1f)

        val deepIndigo = buildCustomPalette(0xFF1E3A8A.toInt())
        assertTrue("Deep indigo should get light onAccent", deepIndigo.onAccent.luminance() > 0.7f)
    }

    @Test
    fun parseAndFormatHexColor_handlesValidAndInvalidInputs() {
        assertEquals(0xFFFF814B.toInt(), parseHexColor("#FF814B"))
        assertEquals(0xFFB9ACFF.toInt(), parseHexColor("b9acff"))
        assertEquals(0xFFDCF56A.toInt(), parseHexColor(" #dcf56a "))
        assertNull(parseHexColor("#FFF"))
        assertNull(parseHexColor("#GGGGGG"))
        assertNull(parseHexColor(""))
        assertEquals("#FF814B", formatHexColor(0xFFFF814B.toInt()))
        assertEquals("#DCF56A", formatHexColor(0xFFDCF56A.toInt()))
    }

    @Test
    fun resolvePalette_nightRedAlwaysWinsAndAutoTracksHour() {
        val red = resolvePalette(
            nightRed = true,
            preset = HorizonThemePreset.TRANSIT,
            customAccentArgb = 0xFFDCF56A.toInt(),
            hourOfDay = 12,
        )
        assertEquals(NightRedPalette, red)

        assertEquals(
            EmberPalette,
            resolvePalette(false, HorizonThemePreset.AUTO, 0xFF00FF00.toInt(), 18),
        )
        assertEquals(
            LunarPalette,
            resolvePalette(false, HorizonThemePreset.AUTO, 0xFF00FF00.toInt(), 23),
        )
        assertEquals(
            TransitPalette,
            resolvePalette(false, HorizonThemePreset.AUTO, 0xFF00FF00.toInt(), 9),
        )
        val custom = resolvePalette(false, HorizonThemePreset.CUSTOM, 0xFF66B8FF.toInt(), 9)
        assertEquals(Color(0xFF66B8FF), custom.accent)
    }
}
