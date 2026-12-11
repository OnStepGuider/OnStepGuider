package com.beichen.guider.util

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * 读当前窗口真正的可用像素数，给界面自适应用。
 *
 * 为什么要单拎出来：`resources.displayMetrics` 在带刘海/手势导航条的机器上
 * 拿到的可能不是真正可画区域，界面按它算出来要么宽度多算、要么高度多算，
 * 结果右栏最后一行被顶到屏幕外。`WindowMetrics`（API 30+）给的是本 Activity
 * 实际能用的大小，退化成老 API 时再回退到 DisplayMetrics。
 */
object ScreenInfo {

    data class Info(
        val wPx: Int,
        val hPx: Int,
        val density: Float,
        val navBarPx: Int = 0,
        val cutoutPx: Int = 0,
    ) {
        val dpW: Int get() = (wPx / density).toInt()
        val dpH: Int get() = (hPx / density).toInt()
        val landscape: Boolean get() = wPx >= hPx
        fun text(): String =
            "${wPx}×${hPx}（${dpW}×${dpH}dp，density ${"%.2f".format(density)}" +
                (if (navBarPx > 0) "，导航 ${(navBarPx / density).toInt()}dp" else "") +
                (if (cutoutPx > 0) "，刘海 ${(cutoutPx / density).toInt()}dp" else "") + "）"
    }

    fun read(a: Activity): Info {
        val wm = a.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val metrics = wm.currentWindowMetrics
                val bounds = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.navigationBars() or
                        android.view.WindowInsets.Type.displayCutout()
                )
                val dm = a.resources.displayMetrics
                // bounds 是含系统栏的整块，减掉栏才是真正能摆控件的区域
                return Info(
                    wPx = bounds.width() - insets.left - insets.right,
                    hPx = bounds.height() - insets.top - insets.bottom,
                    density = dm.density,
                    navBarPx = insets.bottom,
                    cutoutPx = 0,
                )
            }
        }
        val dm: DisplayMetrics = a.resources.displayMetrics
        return Info(dm.widthPixels, dm.heightPixels, dm.density)
    }
}
