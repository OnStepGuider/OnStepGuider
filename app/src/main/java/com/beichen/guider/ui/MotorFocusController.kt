package com.beichen.guider.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.focus.FocusProgress
import com.beichen.guider.focus.FocusRun
import com.beichen.guider.focus.FocusSample
import com.beichen.guider.focus.FocusSubject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

/** 主相机与赤道仪页共用一个电机操作，直到清理和停机回读结束才允许下一次。 */
internal class MotorFocusController(private val host: MainActivity) {
    private var task: Job? = null
    var busy by mutableStateOf(false)
        private set
    var progress by mutableStateOf(FocusProgress())
        private set
    var fine by mutableIntStateOf(5)
    var step by mutableIntStateOf(50)
    var subject by mutableStateOf(FocusSubject.STARS)
        private set
    var exposureMs by mutableIntStateOf(1000)
        private set

    fun selectSubject(value: FocusSubject) {
        if (busy || value == subject) return
        subject = value
        setExposure(if (value == FocusSubject.OBJECT) 4 else 1000)
    }

    fun setExposure(ms: Int) {
        if (busy) return
        exposureMs = ms
        clear()
    }

    fun clear() {
        if (!busy) progress = FocusProgress()
    }

    fun cancel() {
        if (busy) task?.cancel()
    }

    fun adjust(delta: Int) = start { run, _ -> run.adjust(delta) }

    fun scan(probe: Boolean) = start { run, demo ->
        if (demo) {
            // 固定模拟焦点。演示模式绝不触碰实际主相机或导星流。
            run.scan(step, probe, subject) { at ->
                delay(80)
                when (subject) {
                    FocusSubject.STARS -> FocusSample(at, hypot(1.5, (at - 10025) / 55.0), 18)
                    FocusSubject.OBJECT -> FocusSample(at, 60 / hypot(1.0, (at - 9980) / 80.0), 0, subject)
                }
            }
        } else {
            val camera = FocusSampler(host, subject, exposureMs)
            camera.use { capture ->
                run.scan(step, probe, subject) { at ->
                    val frame = capture()
                    FocusSample(at, frame.value, frame.stars, frame.subject)
                }
            }
        }
    }

    private fun start(block: suspend (FocusRun, Boolean) -> Unit) {
        if (busy || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        host.focusConflict()?.let {
            progress = FocusProgress(it, failure = true)
            return
        }
        val client = Core.client
        val demo = client.demoMode
        val session = client.CommandSession()
        val run = FocusRun(
            query = { session.cmd(it, 2000) },
            stop = { session.stopFocus() },
            update = { progress = it },
            settleMs = if (demo) 40 else 500,
            pollMs = if (demo) 25 else 160,
        )
        progress = FocusProgress("准备调焦…")
        busy = true
        task = host.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                block(run, demo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progress = progress.copy(message = e.message ?: "无法启动调焦", failure = true)
            } finally {
                busy = false
            }
        }.also { it.start() }
    }
}
