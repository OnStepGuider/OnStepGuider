package com.beichen.guider.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.demo.DemoHarness
import com.beichen.guider.focus.FocusProgress
import com.beichen.guider.focus.FocusRun
import com.beichen.guider.focus.FocusSubject
import com.beichen.guider.onstep.FocusUnit
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 所有页面共用一个电机操作。停机指令写出之前不接受下一次移动。 */
internal class MotorFocusController(private val host: MainActivity) {
    private var task: Job? = null
    var busy by mutableStateOf(false)
        private set
    var holding by mutableStateOf<Boolean?>(null)
        private set
    var progress by mutableStateOf(FocusProgress())
        private set
    // 两种单位的行程和等待时间分别保留，切换时不把大步长套到另一种单位。
    class Settings {
        var fine by mutableIntStateOf(5)
        var step by mutableIntStateOf(50)
        var waitMs by mutableIntStateOf(1_000)
    }
    private val prefs = Prefs(host)
    private val settings = FocusUnit.entries.associateWith { Settings() }
    var unit by mutableStateOf(prefs.focusUnit)
        private set
    val amounts get() = settings.getValue(unit)

    var subject by mutableStateOf(FocusSubject.STARS)
        private set
    var exposureMs by mutableIntStateOf(1000)
        private set

    fun selectUnit(value: FocusUnit) {
        if (busy || value == unit) return
        unit = value
        prefs.focusUnit = value
        clear()
    }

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
        task?.cancel()
    }

    fun stop() {
        if (busy) return cancel()
        val session = Core.client.CommandSession()
        host.lifecycleScope.launch {
            val sent = session.write(MountCmd.FOCUS_STOP)
            if (!busy) progress = FocusProgress(if (sent) "已发停止指令" else "未能发送停止指令，请检查连接", failure = !sent)
        }
    }

    fun hold(positive: Boolean) = start(manual = true, direction = positive) { run, _ -> run.hold(positive) }

    fun release(positive: Boolean) {
        if (holding == positive) cancel()
    }

    fun adjust(delta: Int) = start(manual = true) { run, _ -> run.adjust(delta) }

    fun scan(probe: Boolean) = start(probe = probe) { run, demo ->
        val step = amounts.step
        if (demo) {
            run.scan(step, probe, subject) {
                delay(80)
                DemoHarness.focusReading(subject)
            }
        } else {
            val sampler = FocusSampler(host, subject, exposureMs)
            sampler.use { capture -> run.scan(step, probe, subject, sampler::checkActive, capture) }
        }
    }

    private fun start(
        manual: Boolean = false, direction: Boolean? = null, probe: Boolean = false,
        block: suspend (FocusRun, Boolean) -> Unit,
    ) {
        if (busy || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        host.focusConflict(manual, probe)?.let {
            progress = FocusProgress(it, failure = true)
            return
        }
        val client = Core.client
        val demo = client.demoMode
        val session = client.CommandSession()
        val run = FocusRun(
            write = session::write,
            connected = session::ready,
            update = { progress = it },
            stepWaitMs = if (demo) 25L else amounts.waitMs.toLong(),
            unit = unit,
            settleMs = if (demo) 40 else 300,
        )
        progress = FocusProgress("准备调焦…")
        holding = direction
        busy = true
        task = host.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                block(run, demo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progress = progress.copy(message = e.message ?: "无法启动调焦", failure = true)
            } finally {
                holding = null
                busy = false
            }
        }
        task?.start()
    }
}
