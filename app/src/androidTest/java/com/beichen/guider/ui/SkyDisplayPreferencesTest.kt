package com.beichen.guider.ui

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyDisplayPreferencesTest {
    private class Display(prefs: SkyDisplayPreferences) {
        var lines by prefs.constellationLines
        var atmosphere by prefs.atmosphere
        var equatorial by prefs.equatorialGrid
        var horizontal by prefs.horizontalGrid
        var meridian by prefs.meridian
        var landscape by prefs.landscape
        var dss by prefs.dss
        var night by prefs.nightVision
    }

    @Test fun legacySiteKeepsItsValuesAndDisplayChangesSurviveRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test_sky_display"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            prefs.edit().clear().putFloat("lat", 29f).putString("scope_name", "RigA")
                .putBoolean("goto_center", false).apply()
            val original = prefs.all
            var attached = false
            val first = Display(SkyDisplayPreferences { check(attached); prefs })
            attached = true
            with(first) {
                assertFalse(lines || atmosphere || horizontal || night)
                assertTrue(equatorial && meridian && landscape && dss)
                assertEquals(original, prefs.all)
                lines = true
                assertEquals(original.size + 1, prefs.all.size)
                assertTrue(Display(SkyDisplayPreferences { prefs }).lines)
                atmosphere = true
                horizontal = true
                night = true
                equatorial = false
                meridian = false
                landscape = false
                dss = false
            }
            with(Display(SkyDisplayPreferences { prefs })) {
                assertTrue(lines && atmosphere && horizontal && night)
                assertFalse(equatorial || meridian || landscape || dss)
                lines = false
            }
            assertFalse(Display(SkyDisplayPreferences { prefs }).lines)
            assertEquals(original.size + 8, prefs.all.size)
            assertEquals(original, prefs.all.filterKeys { it in original })
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
