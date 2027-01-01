package com.beichen.guider.ui

import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.beichen.guider.observing.CaptureRun
import com.beichen.guider.observing.ObservationReading
import com.beichen.guider.ui.components.BeichenButton
import java.lang.ref.WeakReference

/**
 * 小窗和 USB 前台服务只读主页已有的结果。进程重建时没有数据源，不会自行连设备。
 * 必须在主线程使用，避免服务跨线程访问相机 UI 或保留已销毁的主页。
 */
internal class ObservationFeed(
    val read: () -> ObservationReading,
    private val currentRun: () -> CaptureRun?,
) {
    companion object {
        private var owner: WeakReference<ObservationFeed>? = null
        val active get() = owner?.get()
    }

    @MainThread fun attach() { owner = WeakReference(this) }
    @MainThread fun detach() { if (active === this) owner = null }
    @MainThread fun toggle(id: String, revision: Long) = currentRun()?.toggle(id, revision) == true
}

@Composable
internal fun SequencePauseButton(run: CaptureRun, modifier: Modifier = Modifier) {
    val state by run.state.collectAsState()
    if (state.canPause) {
        val displayed = state
        BeichenButton(displayed.actionLabel, { run.toggle(displayed.id, displayed.revision) },
            modifier, height = 44.dp, horizontalPadding = 8.dp)
    }
}
