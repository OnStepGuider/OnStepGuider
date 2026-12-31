package com.beichen.guider.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import com.beichen.guider.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** 系统开屏和首页共用同一次描线。只在普通桌面启动时接管，不延迟设备直达或恢复。 */
internal class LaunchLogo {
    private val systemEnd = CompletableDeferred<Long>()
    private var applyAlpha: ((Float) -> Unit)? = null
    private var remove: (() -> Unit)? = null
    private var dismissed = false

    fun install(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        activity.splashScreen.setOnExitAnimationListener { splash ->
            if (dismissed) {
                splash.remove()
                return@setOnExitAnimationListener
            }
            val remaining = remainingMillis(
                splash.iconAnimationStart?.toEpochMilli(), splash.iconAnimationDuration?.toMillis(),
                System.currentTimeMillis(),
            )
            applyAlpha = { splash.alpha = it }
            remove = { splash.remove() }
            systemEnd.complete(SystemClock.uptimeMillis() + remaining)
        }
    }

    suspend fun awaitDrawing(view: View) {
        if (dismissed || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // 部分启动器不交接启动窗口。没有回调时继续进入首页，不重播动画。
            val end = withTimeoutOrNull(250) { systemEnd.await() } ?: return
            delay(end - SystemClock.uptimeMillis())
        } else {
            drawLegacy(view)
        }
    }

    /** Android 7–11 的启动窗口只显示静态起笔，首帧后在同一位置播放原生矢量动画。 */
    private suspend fun drawLegacy(view: View) {
        val logo = AppCompatResources.getDrawable(view.context, R.drawable.avd_launch_logo)
            as? AnimatedVectorDrawable ?: return
        val half = (144 * view.resources.displayMetrics.density).roundToInt()
        val x = view.width / 2
        val y = view.height / 2
        logo.setBounds(x - half, y - half, x + half, y + half)
        val finished = CompletableDeferred<Unit>()
        logo.registerAnimationCallback(object : Animatable2.AnimationCallback() {
            override fun onAnimationEnd(drawable: Drawable) { finished.complete(Unit) }
        })
        applyAlpha = { logo.alpha = (255 * it).roundToInt() }
        remove = {
            logo.clearAnimationCallbacks()
            logo.stop()
            view.overlay.remove(logo)
        }
        view.overlay.add(logo)
        logo.start()
        // 老系统可能在切后台或关闭动画时丢失结束回调。
        withTimeoutOrNull(2_000) { finished.await() }
    }

    fun fade(alpha: Float) {
        if (alpha <= 0f) dismiss() else applyAlpha?.invoke(alpha)
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        applyAlpha = null
        remove?.invoke()
        remove = null
    }

    companion object {
        /** 按系统报告的动画开始时间计算剩余时长。时间缺失、异常或已播完时不再等待。 */
        internal fun remainingMillis(start: Long?, duration: Long?, now: Long): Long {
            if (start == null || duration == null || duration <= 0L || start !in 1L..now) return 0L
            return (duration.coerceAtMost(2_000L) - (now - start)).coerceAtLeast(0L)
        }
    }
}
