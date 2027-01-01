package com.beichen.guider.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.runtime.withFrameNanos
import com.beichen.guider.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** 普通桌面启动时只绘制一次。系统启动窗口仅显示起笔，完整矢量由应用绘制，避免系统图标遮罩。 */
internal class LaunchLogo {
    private var drawing: AnimatedVectorDrawable? = null
    private var remove: (() -> Unit)? = null
    private var dismissed = false
    private val windowReady = CompletableDeferred<Unit>()
    private val finished = CompletableDeferred<Unit>()
    private var restoreBars: (() -> Unit)? = null
    val immersive get() = restoreBars != null

    fun install(activity: Activity, onDismiss: () -> Unit) {
        restoreBars = onDismiss
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            activity.splashScreen.setOnExitAnimationListener {
                it.remove()
                windowReady.complete(Unit)
            }
        } else windowReady.complete(Unit)
    }

    suspend fun awaitDrawing(view: View) {
        if (dismissed || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) return
        val logo = AppCompatResources.getDrawable(view.context, R.drawable.avd_launch_logo)
            as? AnimatedVectorDrawable ?: return
        drawing = logo
        val overlay = view.overlay
        fun layout() {
            val frame = launchFrame(view.width, view.height) ?: return
            logo.setBounds(frame.left, frame.top, frame.left + frame.side, frame.top + frame.side)
        }
        val resize = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
        view.addOnLayoutChangeListener(resize)
        layout()
        logo.registerAnimationCallback(object : Animatable2.AnimationCallback() {
            override fun onAnimationEnd(drawable: Drawable) { finished.complete(Unit) }
        })
        remove = {
            view.removeOnLayoutChangeListener(resize)
            logo.clearAnimationCallbacks()
            logo.stop()
            overlay.remove(logo)
        }
        overlay.add(logo)
        // 首次合成时系统窗口可能还在上层。等应用真正可见再走第一笔，缺少交接回调时也能继续。
        withTimeoutOrNull(500L) { windowReady.await() }
        withFrameNanos { }
        if (dismissed) return
        logo.start()
        // 切后台或系统关闭动画时，矢量动画可能没有结束回调。
        withTimeoutOrNull(2_400L) { finished.await() }
    }

    fun fade(alpha: Float) {
        if (alpha <= 0f) dismiss() else drawing?.alpha = (255 * alpha).roundToInt()
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        windowReady.complete(Unit)
        finished.complete(Unit)
        remove?.invoke()
        remove = null
        drawing = null
        restoreBars?.invoke()
        restoreBars = null
    }
}

internal data class LaunchFrame(val left: Int, val top: Int, val side: Int)

/**
 * 600 × 600 的矢量场景。主体在原图 (33, 27) 到 (178, 192)，画布两端另有山脊、星点。
 * 以主体等比取景，超出屏幕的只有远景。竖屏留出上方星空，横屏让地平线向两边展开。
 */
internal fun launchFrame(width: Int, height: Int): LaunchFrame? {
    if (width <= 0 || height <= 0) return null
    val scale = minOf(width / 184f, height / 202f)
    val side = (600 * scale).roundToInt()
    val extraHeight = (height - 202 * scale).coerceAtLeast(0f)
    return LaunchFrame((width - side) / 2, ((height - side) / 2f + 0.18f * extraHeight).roundToInt(), side)
}
