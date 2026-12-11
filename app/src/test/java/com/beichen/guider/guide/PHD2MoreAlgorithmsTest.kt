package com.beichen.guider.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 低通 / ZFilter / 预测PEC 的移植校验。
 * 对应源码：guide_algorithm_lowpass.cpp:77-103、guide_algorithm_zfilter.cpp:71-114、
 * guide_algorithm_gaussian_process.cpp + contributions/MPI_IS_gaussian_process。
 */
class PHD2MoreAlgorithmsTest {

    private fun assertClose(expected: Double, actual: Double) =
        assertEquals(expected, actual, 1e-6)

    @Test
    fun lowpassColdStartUsesMedianAndSlope() {
        val a = LowpassAlgorithm(minMove = 0.2, slopeWeight = 5.0)
        // 窗口里 10 个 0 + 本帧 1.0：中位数仍是 0，斜率 = 45/825，输出 = 5*0.0545
        val out = a.result(1.0)
        assertClose(5.0 * (45.0 / 825.0), out)
        assertTrue("修正量不能大于输入", kotlin.math.abs(out) <= kotlin.math.abs(1.0))
    }

    @Test
    fun lowpassBelowMinMoveIsZero() {
        val a = LowpassAlgorithm(minMove = 0.2, slopeWeight = 5.0)
        repeat(30) { a.result(1.0) }
        assertClose(0.0, a.result(0.1))
    }

    @Test
    fun lowpassNeverOvershootsInput() {
        val a = LowpassAlgorithm(minMove = 0.2, slopeWeight = 5.0)
        for (i in 0 until 40) {
            val input = if (i % 2 == 0) 2.0 else -2.0
            val out = a.result(input)
            assertTrue("输出 $out 超过输入 $input", kotlin.math.abs(out) <= kotlin.math.abs(input))
        }
    }

    @Test
    fun zfilterConstantDriftGivesSteadyCorrection() {
        // ZFilter 把「齿轮误差波形」滤出来，稳态下对恒定漂移应当给一个稳定的修正量
        //（不是 0：恒定漂移本来就要一直修，源码 :93-99 的 sumCorr 会一直累计）
        val a = ZFilterAlgorithm(minMove = 0.0, expFactor = 2.0)
        var last = 0.0
        var prev = 0.0
        for (i in 0 until 4000) {
            prev = last
            last = a.result(1.0)
        }
        println("ZFilter steady=$last prev=$prev")
        assertTrue("应稳定收敛，末帧变化 ${last - prev}", kotlin.math.abs(last - prev) < 1e-3)
        assertTrue("稳态修正应在 0..1 之间，实际 $last", last in 0.0..1.0001)
    }

    @Test
    fun zfilterHasDesignCoefficients() {
        val a = ZFilterAlgorithm(minMove = 0.1, expFactor = 2.0)
        // 4 阶 → 5 个 x 系数、5 个 y 系数；不出现 NaN/极大值
        val out = a.result(1.0)
        assertTrue("ZFilter 输出异常: $out", out.isFinite() && kotlin.math.abs(out) < 10.0)
    }

    @Test
    fun zfilterSmallInputRespectsMinMove() {
        val a = ZFilterAlgorithm(minMove = 0.5, expFactor = 2.0)
        repeat(50) { a.result(1.0) }
        assertClose(0.0, a.result(0.05))
    }

    @Test
    fun pecStartsWithProportionalControl() {
        val a = PredictivePecAlgorithm(minMove = 0.0, controlGain = 0.6, predictionGain = 0.5)
        // 前 10 帧只做比例控制（数据不够，GP 不出手）
        assertClose(0.6 * 1.0, a.result(1.0, 40.0))
        assertClose(0.6 * 2.0, a.result(2.0, 40.0))
    }

    @Test
    fun pecRespectsMinMove() {
        val a = PredictivePecAlgorithm(minMove = 0.2)
        assertClose(0.0, a.result(0.1, 40.0))
    }

    @Test
    fun pecRunsStableOnPeriodicError() {
        // 200 秒周期的正弦误差，跑 300 帧（每帧 2 秒），不应该发散或出 NaN
        val a = PredictivePecAlgorithm(
            minMove = 0.2, controlGain = 0.6, predictionGain = 0.5,
            periodSec = 200.0, computePeriod = false, exposureSec = 2.0
        )
        var maxAbs = 0.0
        for (i in 0 until 300) {
            val t = i * 2.0
            val input = 3.0 * kotlin.math.sin(2.0 * kotlin.math.PI * t / 200.0)
            val out = a.result(input, 40.0)
            assertTrue("输出 NaN 或发散: $out", out.isFinite())
            maxAbs = maxOf(maxAbs, kotlin.math.abs(out))
        }
        assertTrue("控制量发散了: $maxAbs", maxAbs < 10.0)
    }

    @Test
    fun pecResetClearsState() {
        val a = PredictivePecAlgorithm(minMove = 0.0)
        repeat(20) { a.result(1.0, 40.0) }
        a.reset()
        assertClose(0.6 * 1.0, a.result(1.0, 40.0))
    }
}
