package com.beichen.guider.guide

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 移植校验：用 PHD2 源码里的公式手工推一遍预期值，确认 Kotlin 版逐帧输出一致。
 * 对应源码：guide_algorithm_hysteresis.cpp:75-91 / resistswitch.cpp:93-177 / lowpass2.cpp:72-123。
 */
class PHD2AlgorithmsTest {

    private fun assertClose(expected: Double, actual: Double) =
        assertEquals(expected, actual, 1e-6)

    @Test
    fun identityReturnsInput() {
        val a = IdentityAlgorithm()
        assertClose(1.23, a.result(1.23))
        assertClose(-4.0, a.result(-4.0))
    }

    @Test
    fun hysteresisMatchesPHD2Formula() {
        val a = HysteresisAlgorithm(minMove = 0.2, hysteresis = 0.1, aggression = 0.7)
        // 第 1 帧: (0.9*1 + 0.1*0)*0.7 = 0.63
        assertClose(0.63, a.result(1.0))
        // 第 2 帧: (0.9*1 + 0.1*0.63)*0.7 = 0.6741
        assertClose(0.6741, a.result(1.0))
        // 小于 minMove 直接 0（并把 lastMove 清零）
        assertClose(0.0, a.result(0.15))
    }

    @Test
    fun resistSwitchNeedsThreeSameDirectionMoves() {
        // 关掉 fastSwitch，才看得到"要攒 3 条同向历史"这套判定
        val a = ResistSwitchAlgorithm(minMove = 0.2, aggression = 1.0, fastSwitchEnabled = false)
        assertClose(0.0, a.result(1.0))
        assertClose(0.0, a.result(1.0))
        // 第 3 帧：decHistory=3，且 newest(3) > oldest(0) → 认下这一侧
        assertClose(1.0, a.result(1.0))
        assertClose(1.0, a.result(1.0))
        // 反向：历史里只有 1 条反的，不够 3 → 否决
        assertClose(0.0, a.result(-1.0))
    }

    @Test
    fun resistSwitchFastSwitchOnLargeExcursion() {
        // fastSwitch 打开时，> 3*minMove 的反向偏差会立刻强制换向（源码 :107-122）
        val a = ResistSwitchAlgorithm(minMove = 0.2, aggression = 1.0, fastSwitchEnabled = true)
        assertClose(1.0, a.result(1.0))     // 第一帧就因 fastSwitch 认下方向
        assertClose(1.0, a.result(1.0))
        assertClose(-1.0, a.result(-1.0))   // 大幅反向 → 立刻换向
    }

    @Test
    fun lowpass2ColdStartThenFlatHistory() {
        val a = Lowpass2Algorithm(minMove = 0.2, aggressiveness = 80.0)
        // 少于 4 个样本：input * 0.8（0.5 没超过 4*minMove=0.8，不算离群）
        assertClose(0.4, a.result(0.5))
        assertClose(0.4, a.result(0.5))
        assertClose(0.4, a.result(0.5))
        // 第 4 帧起用线性斜率：全是 0.5，斜率 0 → 0
        assertClose(0.0, a.result(0.5))
    }

    @Test
    fun lowpass2OutlierClearsHistory() {
        val a = Lowpass2Algorithm(minMove = 0.2, aggressiveness = 80.0)
        a.result(1.0); a.result(1.0); a.result(1.0)
        // 5px 远大于 4*minMove → 直接按 input*0.8 并清历史
        assertClose(4.0, a.result(5.0))
        // 清完后又是冷启动
        assertClose(0.8, a.result(1.0))
    }
}
