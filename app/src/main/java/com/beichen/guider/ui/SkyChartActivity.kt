package com.beichen.guider.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.applyOrientationPreference
import com.beichen.guider.ui.theme.configureAstroWindow

/**
 * 星图轻量外壳 Activity（保留外部调用兼容；主流程已嵌入 MainActivity 单窗口横向切换舞台）。
 */
class SkyChartActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(this)
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)

        if (savedInstanceState == null) {
            val query = intent?.getStringExtra("search_query")
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, SkyChartFragment.newInstance(embedded = false, searchQuery = query), TAG_FRAGMENT)
                .commitNow()
        }
    }

    override fun onResume() {
        super.onResume()
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("search_query")?.takeIf { it.isNotEmpty() }?.let { q ->
            val frag = supportFragmentManager.findFragmentByTag(TAG_FRAGMENT) as? SkyChartFragment
            frag?.openSearch(q)
        }
    }

    companion object {
        private const val TAG_FRAGMENT = "sky_standalone"
    }
}
