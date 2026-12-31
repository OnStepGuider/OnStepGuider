package com.beichen.guider.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class BeichenThemeTest {

    @Test
    fun solarSiteUsesLocalDayAndIncludesDaylightSavingOffset() {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
            clear()
            set(2025, Calendar.JUNE, 21, 12, 0)
        }
        assertEquals(computeSolarWindow(172, 40.7, -74.0, -240), calendar.solarWindowAt(40.7, -74.0))
        calendar.set(2025, Calendar.JANUARY, 1, 12, 0)
        assertEquals(computeSolarWindow(1, 40.7, -74.0, -300), calendar.solarWindowAt(40.7, -74.0))
    }

    @Test
    fun scheduleMode_defaultsToWallpaperAndPreservesExistingCodes() {
        assertEquals(HorizonThemeScheduleMode.LOCKED, HorizonThemeScheduleMode.fromPrefCode(0))
        assertEquals(HorizonThemeScheduleMode.DAY_NIGHT, HorizonThemeScheduleMode.fromPrefCode(1))
        assertEquals(HorizonThemeScheduleMode.THREE_PERIOD, HorizonThemeScheduleMode.fromPrefCode(2))
        assertEquals(HorizonThemeScheduleMode.WALLPAPER, HorizonThemeScheduleMode.fromPrefCode(3))
        assertEquals(HorizonThemeScheduleMode.WALLPAPER, HorizonThemeScheduleMode.fromPrefCode(99))
    }

    @Test
    fun wallpaperIgnoresClockAndNightRedWins() {
        val mode = HorizonThemeScheduleMode.WALLPAPER
        val palette = paletteForAccentArgb(0xFF7BD9B1.toInt())
        for (minute in listOf(0, 420, 720, 1079, 1260)) {
            assertEquals(ThemeSlot.WALLPAPER, resolveActiveSlot(mode, minute))
            fun resolve(red: Boolean) = resolvePalette(red, mode, 1, 2, 3, 4, 5, 6, minute,
                wallpaperPalette = palette)
            assertEquals(palette, resolve(false))
            assertEquals(NightRedPalette, resolve(true))
        }
    }

    @Test
    fun starsGrayAndTransparencyDoNotWashOutTheDominantHue() {
        val pixels = IntArray(4096) { i -> when {
            i < 3100 -> 0xFF04080D.toInt()
            i < 3200 -> 0xFFFFFFFF.toInt()
            i < 3410 -> 0x00FF0000
            i < 3510 -> 0xFFFF6A00.toInt()
            else -> 0xFF164997.toInt()
        } }
        val accent = Color(WallpaperAccent.fromPixels(pixels))
        assertTrue(accent.blue > accent.green && accent.green > accent.red)
        assertEquals(0xFFD9DEE8.toInt(), WallpaperAccent.fromPixels(IntArray(500) { 0xFF808080.toInt() }))
        assertEquals(WallpaperAccent.DEFAULT, WallpaperAccent.fromPixels(intArrayOf(0, 0x00FFCC55)))
    }

    @Test
    fun adjacentRedsOutvoteBlueEvenAcrossHueBoundary() {
        val accent = Color(WallpaperAccent.fromPixels(IntArray(100) {
            when {
                it < 40 -> 0xFF0000FF.toInt()
                it < 70 -> 0xFFFF002E.toInt()
                else -> 0xFFFF2E00.toInt()
            }
        }))
        assertTrue(accent.red > accent.blue && accent.red > accent.green)
    }

    @Test
    fun allWallpaperHuesAreLegibleOnButtonsAndDarkPanels() {
        for (hue in 0 until 360 step 5) {
            val pixel = Color.hsl(hue.toFloat(), .74f, .21f).toArgb()
            val palette = paletteForAccentArgb(WallpaperAccent.fromPixels(intArrayOf(pixel)))
            for (bg in listOf(palette.onAccent, palette.surfaceHighest, palette.bgCanvas)) {
                val contrast = (palette.accent.luminance() + .05f) / (bg.luminance() + .05f)
                assertTrue("hue=$hue contrast=$contrast", contrast >= 4.5f)
            }
        }
    }

    @Test
    fun computeSolarWindow_accurateForBeijingAndGracefulFallback() {
        // Beijing (39.9N, 116.4E, UTC+8) near vernal equinox (~Mar 21, day 80)
        val eq = computeSolarWindow(dayOfYear = 80, latDeg = 39.9, lonDeg = 116.4, utcOffsetMinutes = 480)
        assertTrue(eq.fromLocation)
        assertTrue("Equinox sunrise around 06:18, got ${eq.sunriseMin}", eq.sunriseMin in 360..400)
        assertTrue("Equinox sunset around 18:26, got ${eq.sunsetMin}", eq.sunsetMin in 1085..1125)

        // Beijing summer solstice (~Jun 21, day 172): earlier sunrise, later sunset
        val summer = computeSolarWindow(dayOfYear = 172, latDeg = 39.9, lonDeg = 116.4, utcOffsetMinutes = 480)
        assertTrue("Summer sunrise < equinox", summer.sunriseMin < eq.sunriseMin - 60)
        assertTrue("Summer sunset > equinox", summer.sunsetMin > eq.sunsetMin + 60)

        // Polar / invalid coordinates fall back cleanly to 06:00 / 18:00
        val polar = computeSolarWindow(dayOfYear = 172, latDeg = 85.0, lonDeg = 0.0, utcOffsetMinutes = 0)
        assertFalse(polar.fromLocation)
        assertEquals(360, polar.sunriseMin)
        assertEquals(1080, polar.sunsetMin)
    }

    @Test
    fun resolveTwoPeriodSlot_switchesAtSunriseAndSunset() {
        val solar = SolarWindow(sunriseMin = 360, sunsetMin = 1080)
        assertEquals(ThemeSlot.TWO_NIGHT, resolveTwoPeriodSlot(0, solar))
        assertEquals(ThemeSlot.TWO_NIGHT, resolveTwoPeriodSlot(359, solar))
        assertEquals(ThemeSlot.TWO_DAY, resolveTwoPeriodSlot(360, solar))
        assertEquals(ThemeSlot.TWO_DAY, resolveTwoPeriodSlot(720, solar))
        assertEquals(ThemeSlot.TWO_DAY, resolveTwoPeriodSlot(1079, solar))
        assertEquals(ThemeSlot.TWO_NIGHT, resolveTwoPeriodSlot(1080, solar))
        assertEquals(ThemeSlot.TWO_NIGHT, resolveTwoPeriodSlot(1439, solar))
        assertEquals(ThemeSlot.TWO_NIGHT, resolveTwoPeriodSlot(-1, solar))
    }

    @Test
    fun resolveThreePeriodSlot_coversDaySunsetAndNight() {
        // Default 06:00 sunrise, 18:00 sunset -> Day 06:00..16:59, Sunset 17:00..19:59, Night 20:00..05:59
        val solar = SolarWindow(sunriseMin = 360, sunsetMin = 1080)
        assertEquals(ThemeSlot.THREE_NIGHT, resolveThreePeriodSlot(5 * 60 + 59, solar))
        assertEquals(ThemeSlot.THREE_DAY, resolveThreePeriodSlot(6 * 60, solar))
        assertEquals(ThemeSlot.THREE_DAY, resolveThreePeriodSlot(16 * 60 + 59, solar))
        assertEquals(ThemeSlot.THREE_SUNSET, resolveThreePeriodSlot(17 * 60, solar))
        assertEquals(ThemeSlot.THREE_SUNSET, resolveThreePeriodSlot(19 * 60 + 59, solar))
        assertEquals(ThemeSlot.THREE_NIGHT, resolveThreePeriodSlot(20 * 60, solar))
        assertEquals(ThemeSlot.THREE_NIGHT, resolveThreePeriodSlot(23 * 60 + 59, solar))
    }

    @Test
    fun mockupPalettes_matchExactReferenceHexTokensAndLookup() {
        assertEquals(0xFF131415.toInt(), EmberPalette.bgCanvas.toArgb())
        assertEquals(0xFFF7F2E9.toInt(), EmberPalette.textPrimary.toArgb())
        assertEquals(0xFFFF814B.toInt(), EmberPalette.accent.toArgb())
        assertEquals(EmberPalette, paletteForAccentArgb(0xFFFF814B.toInt()))

        assertEquals(0xFF14131B.toInt(), LunarPalette.bgCanvas.toArgb())
        assertEquals(0xFFF1EFF9.toInt(), LunarPalette.textPrimary.toArgb())
        assertEquals(0xFFB9ACFF.toInt(), LunarPalette.accent.toArgb())
        assertEquals(LunarPalette, paletteForAccentArgb(0xFFB9ACFF.toInt()))

        assertEquals(0xFF10130F.toInt(), TransitPalette.bgCanvas.toArgb())
        assertEquals(0xFFF1F4E9.toInt(), TransitPalette.textPrimary.toArgb())
        assertEquals(0xFFDCF56A.toInt(), TransitPalette.accent.toArgb())
        assertEquals(TransitPalette, paletteForAccentArgb(0xFFDCF56A.toInt()))

        assertEquals(AuroraPalette, paletteForAccentArgb(0xFF45D6C0.toInt()))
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
    fun parseAndFormatHelpers_workProperly() {
        assertEquals(0xFFFF814B.toInt(), parseHexColor("#FF814B"))
        assertEquals(0xFFB9ACFF.toInt(), parseHexColor("b9acff"))
        assertEquals(0xFFDCF56A.toInt(), parseHexColor(" #dcf56a "))
        assertNull(parseHexColor("#FFF"))
        assertNull(parseHexColor("#GGGGGG"))
        assertNull(parseHexColor(""))
        assertEquals("#FF814B", formatHexColor(0xFFFF814B.toInt()))
        assertEquals("#DCF56A", formatHexColor(0xFFDCF56A.toInt()))
        assertEquals("06:05", formatMinuteOfDay(6 * 60 + 5))
        assertEquals("18:30", formatMinuteOfDay(18 * 60 + 30))
    }

    @Test
    fun resolvePalette_supportsAllThreeModesAndNightRedOverride() {
        val solar = SolarWindow(sunriseMin = 360, sunsetMin = 1080)
        val lockedCol = 0xFF66B8FF.toInt()
        val twoDayCol = 0xFF45D6C0.toInt()
        val twoNightCol = 0xFFFF7EB6.toInt()
        val threeDayCol = 0xFFDCF56A.toInt()
        val threeSunsetCol = 0xFFFF814B.toInt()
        val threeNightCol = 0xFFB9ACFF.toInt()

        // Night red always wins
        assertEquals(
            NightRedPalette,
            resolvePalette(true, HorizonThemeScheduleMode.LOCKED, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 12 * 60, solar),
        )

        // LOCKED ignores time of day
        assertEquals(
            Color(lockedCol),
            resolvePalette(false, HorizonThemeScheduleMode.LOCKED, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 12 * 60, solar).accent,
        )
        assertEquals(
            Color(lockedCol),
            resolvePalette(false, HorizonThemeScheduleMode.LOCKED, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 23 * 60, solar).accent,
        )

        // DAY_NIGHT switches freely between custom day & night colors
        assertEquals(
            AuroraPalette,
            resolvePalette(false, HorizonThemeScheduleMode.DAY_NIGHT, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 10 * 60, solar),
        )
        assertEquals(
            Color(twoNightCol),
            resolvePalette(false, HorizonThemeScheduleMode.DAY_NIGHT, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 21 * 60, solar).accent,
        )

        // THREE_PERIOD switches between Day / Sunset / Night
        assertEquals(
            TransitPalette,
            resolvePalette(false, HorizonThemeScheduleMode.THREE_PERIOD, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 12 * 60, solar),
        )
        assertEquals(
            EmberPalette,
            resolvePalette(false, HorizonThemeScheduleMode.THREE_PERIOD, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 18 * 60, solar),
        )
        assertEquals(
            LunarPalette,
            resolvePalette(false, HorizonThemeScheduleMode.THREE_PERIOD, lockedCol, twoDayCol, twoNightCol, threeDayCol, threeSunsetCol, threeNightCol, 22 * 60, solar),
        )
    }
}
