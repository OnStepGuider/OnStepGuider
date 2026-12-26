package com.beichen.guider.guide

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred

internal data class SettleRequest(val pixels: Double, val time: Double, val timeout: Double) {
    init {
        require(pixels.isFinite() && pixels > 0 && time.isFinite() && time >= 0 &&
            timeout.isFinite() && timeout > 0 && time <= timeout) { "Invalid settle limits" }
    }
}

internal data class DitherMove(val dx: Double, val dy: Double) {
    companion object {
        /** amount 是每根赤道仪轴的像素上限，先沿校准方向取样再转到相机平面。 */
        fun choose(amount: Double, raOnly: Boolean, w: DoubleArray, n: DoubleArray,
                   lock: DoubleArray, width: Int, height: Int, random: Random = Random.Default): DitherMove? {
            val raLen = hypot(w[0], w[1])
            val decLen = hypot(n[0], n[1])
            if (raLen <= 1e-9 || decLen <= 1e-9 ||
                abs(w[0]*n[1] - w[1]*n[0]) < 0.2 * raLen * decLen) return null
            repeat(24) {
                val ra = random.nextDouble(-1.0, 1.0) * amount / raLen
                val dec = if (raOnly) 0.0 else random.nextDouble(-1.0, 1.0) * amount / decLen
                val dx = ra * w[0] + dec * n[0]
                val dy = ra * w[1] + dec * n[1]
                if (hypot(dx, dy) >= minOf(0.1, amount * 0.1) &&
                    lock[0] + dx in 5.0..(width - 6.0) && lock[1] + dy in 5.0..(height - 6.0))
                    return DitherMove(dx, dy)
            }
            return null
        }
    }
}

internal sealed interface SettleEvent {
    data object Begin : SettleEvent
    data class Moved(val move: DitherMove, val x: Double, val y: Double) : SettleEvent
    data class Progress(val distance: Double?, val time: Double, val required: Double) : SettleEvent
    data class Done(val frames: Int, val dropped: Int, val error: String?) : SettleEvent
}

/** 连拍和远程控制共用一个稳定窗口。连拍的完成信号独立于服务器事件订阅。 */
internal class GuideSettling(private val now: () -> Long = { System.nanoTime() }) {
    @Volatile var listener: ((SettleEvent) -> Unit)? = null
    private class Run(val request: SettleRequest, var lastSeq: Long, var move: DitherMove?,
                      val owner: CompletableDeferred<SettleEvent.Done>?) {
        var started: Long? = null
        var inRange: Long? = null
        var frames = 0
        var dropped = 0
    }
    @Volatile private var run: Run? = null
    val active get() = run != null

    @Synchronized fun request(req: SettleRequest, after: Long, move: DitherMove? = null,
                              waitForGuide: Boolean = false, owner: CompletableDeferred<SettleEvent.Done>? = null) {
        check(run == null) { "Already settling" }
        run = Run(req, after, move, owner)
        if (!waitForGuide) begin()
    }

    @Synchronized fun begin() {
        val current = run ?: return
        if (current.started == null) {
            current.started = now()
            listener?.invoke(SettleEvent.Begin)
        }
    }

    /** 仅在导星线程、下一次匹配之前移动所有参考点，保留上一帧星位供搜索。 */
    @Synchronized fun applyMove(seq: Long, shift: (DitherMove) -> DoubleArray): Boolean {
        val current = run ?: return false
        val move = current.move ?: return false
        if (expire() || seq <= current.lastSeq) return false
        val lock = shift(move)
        // 当前帧将基于新锁定点测量，之前的帧即使迟到也不能参加稳定判断。
        current.lastSeq = seq - 1
        current.move = null
        listener?.invoke(SettleEvent.Moved(move, lock[0], lock[1]))
        return true
    }

    @Synchronized fun measure(seq: Long, distance: Double?) {
        val current = run ?: return
        if (current.started == null || expire() || current.move != null || seq <= current.lastSeq) return
        current.lastSeq = seq
        val valid = distance?.takeIf { it.isFinite() && it >= 0.0 }
        val t = now()
        current.frames++
        if (valid == null) current.dropped++
        if (valid == null || valid > current.request.pixels) current.inRange = null
        else if (current.inRange == null) current.inRange = t
        val elapsed = current.inRange?.let { (t - it) / 1e9 } ?: 0.0
        listener?.invoke(SettleEvent.Progress(valid, elapsed, current.request.time))
        if (current.inRange != null && elapsed >= current.request.time) finish(null)
    }

    /** 没有相机帧时不能把停顿算作持续稳定，也不虚构一张丢星帧。 */
    @Synchronized fun frameGap() {
        run?.inRange = null
    }

    @Synchronized fun expire(): Boolean {
        val current = run ?: return false
        val start = current.started ?: return false
        if ((now() - start) / 1e9 < current.request.timeout) return false
        finish("Settling timed out")
        return true
    }

    @Synchronized fun finish(error: String?) {
        val current = run ?: return
        run = null
        val result = SettleEvent.Done(current.frames, current.dropped, error)
        current.owner?.complete(result)
        listener?.invoke(result)
    }

    @Synchronized fun cancel(owner: CompletableDeferred<SettleEvent.Done>?, error: String) {
        if (run?.owner === owner) finish(error)
    }
}
