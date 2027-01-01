package com.beichen.guider.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.dslr.RawStretch
import com.beichen.guider.dslr.StretchMode
import com.beichen.guider.observing.ObservingOptions
import com.beichen.guider.observing.ThermalMode
import com.beichen.guider.observing.WorkspaceMode
import com.beichen.guider.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Test

class ObservingOptionsDeviceTest {
    @Test fun loadDefaultsPersistAcrossReadersAndRecoverFromUnknownChoices() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val store = app.getSharedPreferences("test_observing_options", Context.MODE_PRIVATE)
        val isolated = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = store
        }
        store.edit { clear() }
        try {
            val prefs = Prefs(isolated)
            assertEquals(ObservingOptions(), prefs.observing)
            val manual = RawStretch(StretchMode.MANUAL, 1024, 6010, 1.8f)
            val options = ObservingOptions(false, true, ThermalMode.PERFORMANCE, WorkspaceMode.OVERVIEW, manual)
            prefs.observing = options
            assertEquals(options, Prefs(isolated).observing)
            prefs.observing = options.copy(stretch = manual.copy(mode = StretchMode.AUTO))
            assertEquals(manual.copy(mode = StretchMode.AUTO), Prefs(isolated).rawStretch)
            store.edit {
                putString("raw14_stretch", "UNKNOWN")
                putString("guide_layout", "UNKNOWN")
                putString("phone_thermal", "UNKNOWN")
            }
            assertEquals(ObservingOptions(false, true, stretch = manual.copy(mode = StretchMode.AUTO)),
                Prefs(isolated).observing)
        } finally {
            store.edit { clear() }
        }
    }
}
