package com.beichen.guider.guide

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.lang.reflect.Proxy

/** In-memory preferences for guide-engine tests. */
internal class GuideTestSettings : ContextWrapper(null) {
    val values = mutableMapOf<String, Any>("pulse_rate_x" to 0.25f, "expo_ms" to 150,
        "guide_output" to false)
    private val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) {
            proxy, method, args ->
        if (method.name.startsWith("put")) values[args[0] as String] = args[1]
        if (method.name == "apply") null else proxy
    } as SharedPreferences.Editor
    private val storage = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) {
            _, method, args ->
        when (method.name) {
            "edit" -> editor
            "contains" -> values.containsKey(args[0])
            else -> values[args[0]] ?: args[1]
        }
    } as SharedPreferences
    override fun getApplicationContext(): Context = this
    override fun getSharedPreferences(name: String?, mode: Int) = storage
}
