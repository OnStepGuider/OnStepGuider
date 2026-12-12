package com.beichen.guider.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.applyOrientationPreference
import com.beichen.guider.ui.theme.configureAstroWindow

/**
 * 赤道仪控制中心轻量外壳 Activity（保留外部调用兼容；主流程已嵌入 MainActivity 单窗口横向切换舞台）。
 */
class MountControlActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(this)
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, MountControlFragment.newInstance(embedded = false), TAG_FRAGMENT)
                .commitNow()
        }
    }

    override fun onResume() {
        super.onResume()
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)
    }

    companion object {
        private const val TAG_FRAGMENT = "mount_standalone"
    }
}
