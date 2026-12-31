package com.beichen.guider.focus

import com.beichen.guider.onstep.MountCmd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

internal data class FocusProgress(
    val message: String = "",
    val position: Int? = null,
    val range: IntRange? = null,
    val samples: List<FocusSample> = emptyList(),
    val fit: FocusFit? = null,
    val failure: Boolean = false,
)

/** OnStep 的大写 F 命令使用微米。仅对已确认可定位、已停止且温补关闭的调焦器发绝对目标。 */
internal class FocusRun(
    private val query: suspend (String) -> String,
    private val stop: suspend () -> Boolean,
    private val update: (FocusProgress) -> Unit,
    private val settleMs: Long = 450,
    private val pollMs: Long = 160,
    private val timeoutMs: Long = 15_000,
) {
    private var state = FocusProgress()
    private var issued = false

    private fun show(text: String, failure: Boolean = false) {
        state = state.copy(message = text, failure = failure)
        update(state)
    }

    private suspend fun read(command: String): String {
        currentCoroutineContext().ensureActive()
        return query(command).trim().removeSuffix("#").trim()
    }

    private suspend fun position(command: String = MountCmd.GET_FOCUS_POS): Int =
        read(command).toIntOrNull() ?: error("调焦位置无效，请检查固件支持和连接")

    private suspend fun stopped(): Boolean {
        val status = read(":FT")
        check(status.matches(Regex("[SM][1-5]?"))) { "无法确认调焦器状态" }
        return status.first() == 'S'
    }

    private suspend fun stableAt(expected: Int) {
        check(stopped() && position() == expected) { "调焦位置发生变化，请检查调焦器" }
    }

    private suspend fun checkDrive() {
        check(read(":Fp") == "0") { "仅支持绝对定位调焦器，请使用按住调焦" }
        check(read(":Fc") == "0") { "请先在 OnStep 关闭调焦温度补偿" }
    }

    private suspend fun inspect(moving: Boolean): Int {
        show("正在核对调焦器…")
        check(stopped()) { "调焦器仍在移动，请先停稳" }
        val lower = position(":FI")
        val upper = position(":FM")
        val start = position()
        check(lower < upper && start in lower..upper) { "行程或位置异常，请检查 OnStep 限位" }
        state = state.copy(position = start, range = lower..upper)
        if (moving) {
            checkDrive()
            stableAt(start)
        }
        return start
    }

    private fun target(origin: Int, delta: Int): Int {
        val value = origin.toLong() + delta
        val bounds = checkNotNull(state.range)
        require(value in bounds.first.toLong()..bounds.last.toLong()) { "超出调焦行程，请减小步长或先粗调" }
        return value.toInt()
    }

    private suspend fun move(goal: Int, text: String, scanning: Boolean = false): Int {
        val limits = checkNotNull(state.range)
        require(goal in limits)
        val previous = checkNotNull(state.position)
        if (scanning || issued) checkDrive() // 曝光期间温补或控制模式可能被另一端修改。
        stableAt(previous)
        show(text)
        if (goal == previous) return previous
        issued = true
        check(read(MountCmd.focusGoto(goal)) == "1") { "调焦目标未获确认" }
        val actual = withTimeoutOrNull(timeoutMs) {
            var last: Int? = null
            var confirmed: Int? = null
            while (confirmed == null) {
                delay(pollMs)
                if (!stopped()) {
                    last = null
                    continue
                }
                val current = position()
                check(current in limits) { "调焦位置超出行程" }
                // 步数与微米换算会取整。仅扫描时容许 1 µm 偏差，并只把稳定的实际位置传给拟合器。
                val arrived = current != previous && (current == goal || scanning && abs(current.toLong() - goal) == 1L)
                if (arrived && last == current) confirmed = current
                last = current
            }
            confirmed
        } ?: error("未确认到达 $goal µm，请检查行程或增大步长")
        state = state.copy(position = actual)
        update(state)
        return actual
    }

    private suspend fun emergencyStop(): String = withContext(NonCancellable) {
        val confirmed = runCatching {
            withTimeoutOrNull(4000) {
                if (!stop()) return@withTimeoutOrNull false
                delay(pollMs)
                if (!stopped()) return@withTimeoutOrNull false
                val actual = position()
                delay(pollMs)
                stableAt(actual)
                state = state.copy(position = actual)
                true
            }
        }.getOrNull()
        if (confirmed == true) "已确认停稳" else {
            state = state.copy(position = null)
            "停机未确认，请检查调焦器"
        }
    }

    private suspend fun runGuarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            val note = if (issued) " · " + emergencyStop() else ""
            show("已取消调焦$note")
            throw e
        } catch (e: Exception) {
            val note = if (issued) " · " + emergencyStop() else ""
            show((e.message ?: "调焦失败") + note, true)
        }
    }

    suspend fun adjust(delta: Int) = runGuarded {
        require(delta in -100..100)
        val start = inspect(delta != 0)
        if (delta != 0) move(target(start, delta), "正在细调…")
        show(if (delta == 0) "已读取位置与行程" else "细调完成")
    }

    suspend fun scan(
        step: Int, probeOnly: Boolean, subject: FocusSubject = FocusSubject.STARS,
        capture: suspend (Int) -> FocusSample,
    ) = runGuarded {
        require(step in 5..200) { "扫描步长须在 5–200 µm 之间" }
        val start = inspect(!probeOnly)
        val positions = if (probeOnly) emptyList() else (-3..3).map { target(start, it * step) }

        suspend fun sample(at: Int): FocusSample {
            delay(settleMs)
            stableAt(at)
            val frame = try {
                capture(at)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw BadSample(e.message ?: "取图失败")
            }
            stableAt(at)
            if (frame.position != at || !frame.usableFor(subject)) {
                throw BadSample(if (subject == FocusSubject.STARS) "有效星点不足，请先粗调并检查曝光"
                    else "测不到有效纹理，请检查曝光并对准有细节的目标")
            }
            return frame
        }

        show(if (subject == FocusSubject.STARS) "起点试拍 · 检查主相机星点" else "起点试拍 · 检查中央纹理")
        val before = sample(start)
        if (probeOnly) {
            show("试拍成功 · ${before.summary()}")
            return@runGuarded
        }
        try {
            positions.forEachIndexed { i, p ->
                val actual = move(p, "第 ${i + 1} / 7 点 · 移动至 $p µm", scanning = true)
                show("第 ${i + 1} / 7 点 · 停稳后测焦")
                val point = sample(actual)
                state = state.copy(samples = state.samples + point)
                update(state)
            }
            val fit = try {
                FocusCurve.fit(state.samples)
            } catch (e: IllegalArgumentException) {
                throw BadSample(e.message ?: "曲线不可靠，请调整步长")
            }
            check(fit.target in positions.first()..positions.last())
            state = state.copy(fit = fit)
            // 和扫描相同，从较小位置接近焦点，避免反向间隙偏置。
            move(maxOf(positions.first(), fit.target - step), "反向预移 · 准备从同侧接近焦点", scanning = true)
            val actual = move(fit.target, "前往拟合焦点 ${fit.target} µm", scanning = true)
            show("复拍验证焦点…")
            val result = sample(actual)
            val stars = subject == FocusSubject.STARS
            val worse = if (stars) result.value > before.value * 1.10 else result.value < before.value * .95
            if (!FocusCurve.verify(state.samples, fit, result) || worse) {
                throw BadSample(if (stars) "复拍未通过，星点变大或数量不足" else "复拍未通过，清晰度下降")
            }
            show(if (stars) "调焦完成 · HFR %.2f → %.2f px · %d 星".format(before.value, result.value, result.stars)
                else "调焦完成 · 清晰度 %.2f → %.2f".format(before.value, result.value))
        } catch (e: BadSample) {
            // 只有图像/拟合失败且同一连接仍然可控时回位。断线、运动异常或用户取消均不追加移动。
            currentCoroutineContext().ensureActive()
            move(start, "测焦未通过，正在回到起点")
            show("${e.message} · 已回到起点 $start µm", true)
        }
    }

    private class BadSample(message: String) : Exception(message)
}
