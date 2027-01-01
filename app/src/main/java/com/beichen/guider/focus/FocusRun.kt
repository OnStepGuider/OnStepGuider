package com.beichen.guider.focus

import com.beichen.guider.onstep.FocusUnit
import com.beichen.guider.onstep.MountCmd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class FocusReading(val value: Double, val stars: Int, val subject: FocusSubject = FocusSubject.STARS)

internal data class FocusProgress(
    val message: String = "",
    val samples: List<FocusSample> = emptyList(),
    val fit: FocusFit? = null,
    val failure: Boolean = false,
)

/**
 * 调焦器只接收写指令。横坐标是本轮相对指令的累计量，绝不当作真实位置。
 * 电机是否改善焦点只能由主相机的下一次测量判断。
 */
internal class FocusRun(
    private val write: suspend (String) -> Boolean,
    private val connected: () -> Boolean,
    private val update: (FocusProgress) -> Unit,
    private val stepWaitMs: Long = 1_000,
    private val settleMs: Long = 300,
    // 创建任务时固定单位，七点采样、反向预移和最终接近都使用同一单位。
    private val unit: FocusUnit = FocusUnit.STEPS,
) {
    private var state = FocusProgress()
    private var issued = false

    private fun show(text: String, failure: Boolean = false) {
        state = state.copy(message = text, failure = failure)
        update(state)
    }

    private suspend fun checkConnection() {
        currentCoroutineContext().ensureActive()
        check(connected()) { "调焦连接已断开或更换" }
    }

    private suspend fun send(command: String) {
        checkConnection()
        issued = true
        val written = write(command)
        checkConnection()
        check(written) { "调焦指令写入失败" }
    }

    // 取消或失败时只给原连接发停机。不能依据累计指令量盲目回位。
    private suspend fun requestStop() = coroutineScope {
        // 半双工链路可能正在处理其他请求。提示写入延迟，但不让计时器丢弃排队中的停机指令。
        val warning = launch {
            delay(1_000)
            show("停止指令仍在发送，请检查调焦器", true)
        }
        try {
            connected() && write(MountCmd.FOCUS_STOP)
        } catch (_: Exception) {
            false
        } finally {
            warning.cancel()
        }
    }

    private suspend fun guarded(holding: Boolean = false, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            val cancelled = e is CancellationException
            // 停机与状态回报在同一清理区完成，避免协程取消吞掉最终提示。
            withContext(NonCancellable) {
                val reason = when {
                    !cancelled -> e.message ?: "调焦失败"
                    holding && issued -> ""
                    else -> "已取消调焦"
                }
                if (!issued) {
                    show(reason, !cancelled)
                } else {
                    val sent = requestStop()
                    val note = if (sent) "已发停止指令" else "停止指令未送达，请检查调焦器"
                    show(if (reason.isEmpty()) note else "$reason · $note", !cancelled || !sent)
                }
            }
            if (cancelled) throw e
        }
    }

    /** 由松手、手势取消、退出界面或急停结束。只检查本地连接代次，不向设备轮询。 */
    suspend fun hold(positive: Boolean) = guarded(holding = true) {
        send(if (positive) MountCmd.FOCUS_IN else MountCmd.FOCUS_OUT)
        show("粗调中 · 松手停止")
        while (true) {
            delay(200)
            checkConnection()
        }
    }

    suspend fun adjust(delta: Int) = guarded {
        require(delta in -100..100 && delta != 0) { "细调量无效" }
        send(MountCmd.focusRelative(delta, unit))
        show("已发细调 ${signed(delta)} ${unit.symbol}")
        delay(settleMs)
        checkConnection()
    }

    suspend fun scan(
        step: Int, probeOnly: Boolean, subject: FocusSubject = FocusSubject.STARS,
        checkCamera: () -> Unit = {},
        capture: suspend () -> FocusReading,
    ) = guarded {
        require(step in 5..200) { "扫描步长须在 5–200 之间" }
        var offset = 0
        suspend fun sample(): FocusSample {
            currentCoroutineContext().ensureActive()
            if (!probeOnly) checkConnection()
            val frame = capture()
            currentCoroutineContext().ensureActive()
            if (!probeOnly) checkConnection()
            val point = FocusSample(offset, frame.value, frame.stars, frame.subject)
            check(point.usableFor(subject)) {
                if (subject == FocusSubject.STARS) "有效星点不足，请检查粗调和曝光"
                else "测不到有效纹理，请固定曝光并对准有细节的目标"
            }
            return point
        }

        suspend fun moveTo(target: Int, label: String) {
            check(target in -3 * step..3 * step)
            val delta = target - offset
            if (delta == 0) return
            checkCamera()
            show("$label · 相对移动 ${signed(delta)} ${unit.symbol}")
            send(MountCmd.focusRelative(delta, unit))
            // :Fr 和 :FR 自带有限目标。按指令量留出移动时间，拍摄前再发停并等振动衰减。
            delay(stepWaitMs * maxOf(step, abs(delta)) / step)
            send(MountCmd.FOCUS_STOP)
            delay(settleMs)
            offset = target
        }

        show(if (subject == FocusSubject.STARS) "原位试拍 · 检查主相机星点" else "原位试拍 · 检查中央纹理")
        val before = sample()
        if (probeOnly) {
            show("试拍成功 · ${before.summary()}")
            return@guarded
        }
        for (i in -3..3) {
            val label = "第 ${i + 4} / 7 点"
            moveTo(i * step, label)
            show("$label · 正在测焦")
            val point = sample()
            state = state.copy(samples = state.samples + point)
            show("$label · ${point.summary()}")
        }

        val fit = FocusCurve.fit(state.samples)
        state = state.copy(fit = fit)
        // 与扫描同向接近焦点，减少齿隙对最后一次移动的影响。
        moveTo(fit.target - step, "反向预移")
        moveTo(fit.target, "同向接近焦点")
        show("复拍验证焦点…")
        val result = sample()
        val stars = subject == FocusSubject.STARS
        val worse = if (stars) result.value > before.value * 1.10 else result.value < before.value * .95
        check(!worse && FocusCurve.verify(state.samples, fit, result)) {
            "复拍未通过 · ${result.summary()}，请检查回差或延长每步等待"
        }
        show(if (stars) "调焦完成 · HFR %.2f → %.2f px · %d 星".format(before.value, result.value, result.stars)
            else "调焦完成 · 清晰度 %.2f → %.2f".format(before.value, result.value))
    }
}

private fun signed(delta: Int) = if (delta > 0) "+$delta" else delta.toString()
