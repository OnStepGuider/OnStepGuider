package com.beichen.guider.ui

import android.app.ActivityOptions
import android.app.AppOpsManager
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.beichen.guider.observing.ObservationReading
import com.beichen.guider.observing.observing
import com.beichen.guider.ui.theme.BeichenTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

internal fun Context.canShowGuidePip() = Build.VERSION.SDK_INT >= 26 &&
    packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

/**
 * 独立、只读的小窗。用户从系统小窗点关闭只销毁此 Activity，绝不能连带结束持有
 * USB 会话的 MainActivity。自动小窗在主任务重新显示时收起，手动小窗保留原来的行为。
 */
class GuidePipActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_AUTO = "automatic"
        private var current: WeakReference<GuidePipActivity>? = null

        @RequiresApi(26)
        private fun params(): PictureInPictureParams {
            val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
            if (Build.VERSION.SDK_INT >= 31) builder.setSeamlessResizeEnabled(false)
            return builder.build()
        }

        @Suppress("DEPRECATION")
        internal fun launch(host: MainActivity, automatic: Boolean) {
            if (Build.VERSION.SDK_INT < 26 || current?.get()?.isFinishing == false) return
            if (automatic) {
                val ops = host.getSystemService(AppOpsManager::class.java) ?: return
                if (ops.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                        android.os.Process.myUid(), host.packageName) != AppOpsManager.MODE_ALLOWED) return
            }
            val intent = Intent(host, GuidePipActivity::class.java)
                .putExtra(EXTRA_AUTO, automatic)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            val options = if (automatic && Build.VERSION.SDK_INT >= 33)
                ActivityOptions.makeLaunchIntoPip(params()).toBundle() else null
            host.startActivity(intent, options)
        }

        internal fun dismissAutomatic() {
            current?.get()?.takeIf { it.automatic && !it.isFinishing }?.finishAndRemoveTask()
        }
    }

    private val automatic get() = intent.getBooleanExtra(EXTRA_AUTO, false)
    private var observation by mutableStateOf<ObservationReading?>(null)
    private var entered = false
    private var requested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observation = ObservationFeed.active?.read?.invoke()
        if (observation?.guide?.phase?.observing != true || !canShowGuidePip()) {
            finishAndRemoveTask()
            return
        }
        current = WeakReference(this)
        entered = isInPictureInPictureMode
        setContent { BeichenTheme(manageWindow = false) { observation?.let { PipGuideView(it.guide, it.thermal) } } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val reading = ObservationFeed.active?.read?.invoke()
                    if (reading == null || !reading.guide.phase.observing) {
                        finishAndRemoveTask()
                        break
                    }
                    observation = reading
                    delay(if (reading.thermal.severe) 1_000 else 400)
                }
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (Build.VERSION.SDK_INT < 26 || isFinishing || isInPictureInPictureMode) return
        if (entered) return returnToWorkspace()
        if (requested) return
        requested = true
        window.decorView.post {
            if (isFinishing || isDestroyed || isInPictureInPictureMode) return@post
            val ok = runCatching { enterPictureInPictureMode(params()) }.getOrDefault(false)
            if (!ok) {
                if (!automatic) Toast.makeText(this, "未能开启导星小窗，请检查系统画中画权限", Toast.LENGTH_LONG).show()
                finishAndRemoveTask()
            }
        }
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    @RequiresApi(26)
    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) entered = true
        // 关闭小窗时不抢回前台。放大时两个生命周期回调的先后顺序依系统而异。
        else if (entered && lifecycle.currentState == Lifecycle.State.RESUMED) returnToWorkspace()
    }

    private fun returnToWorkspace() {
        if (isFinishing) return
        if (ObservationFeed.active != null) {
            startActivity(Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finishAndRemoveTask()
    }
}
