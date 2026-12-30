package com.beichen.guider.ui

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** 只保存显示选项。手机跟随、跟随赤道仪等操作状态由每次会话重新决定。 */
internal class SkyDisplayPreferences(preferences: () -> SharedPreferences) {
    // Fragment 构造时尚未附着到 Activity，首次使用显示选项时才读取。
    private val prefs by lazy(preferences)

    val nightVision = Flag("night_vision", false)
    val constellationLines = Flag("constellation_lines", false)
    val atmosphere = Flag("atmosphere", false)
    val equatorialGrid = Flag("equatorial_grid", true)
    val horizontalGrid = Flag("horizontal_grid", false)
    val meridian = Flag("meridian", true)
    val landscape = Flag("landscape", true)
    val dss = Flag("dss", true)

    inner class Flag(private val key: String, default: Boolean) : ReadWriteProperty<Any?, Boolean> {
        private val state by lazy { mutableStateOf(prefs.getBoolean(key, default)) }

        override fun getValue(thisRef: Any?, property: KProperty<*>) = state.value

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            state.value = value
            prefs.edit { putBoolean(key, value) }
        }
    }
}
