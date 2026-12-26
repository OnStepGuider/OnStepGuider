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
        var ns = 0L
        val a = PredictivePecAlgorithm(
            minMove = 0.2, controlGain = 0.6, predictionGain = 0.5,
            periodSec = 200.0, computePeriod = false, exposureSec = 2.0, clockNs = { ns }
        )
        var maxAbs = 0.0
        for (i in 0 until 300) {
            ns = i * 2_000_000_000L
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

    @Test fun pecDoesNotLearnItsOwnCorrectionAsGearDrift() {
        var ns = 0L
        val a = PredictivePecAlgorithm(minMove = 0.0, controlGain = 1.0, predictionGain = 0.0,
            computePeriod = false, clockNs = { ns })
        assertClose(1.0, a.result(1.0))
        // A single correction exactly cancels the original offset. Gear position is constant.
        repeat(20) {
            ns += 2_000_000_000L
            assertClose(0.0, a.result(0.0))
            assertClose(0.0, a.lastPredictedGearError())
        }
    }

    @Test fun pecUsesAcknowledgedPulseAfterClampingAndCancellation() {
        var ns = 0L
        val a = PredictivePecAlgorithm(minMove = 0.0, controlGain = 1.0,
            computePeriod = false, clockNs = { ns })
        assertClose(1.0, a.result(1.0))
        a.appliedControl(0.4)
        repeat(30) {
            ns += 2_000_000_000L
            a.result(0.6)
            a.appliedControl(0.0)
            assertClose(0.0, a.lastPredictedGearError())
        }
    }

    @Test fun pecDoesNotInventAPeriodInLinearDriftOrAcrossDisconnection() {
        var ns = 0L
        val a = PredictivePecAlgorithm(controlGain = 0.0, predictionGain = 0.0,
            periodSec = 160.0, clockNs = { ns })
        repeat(400) { i ->
            ns = i * 2_000_000_000L
            a.result(0.01 * i, 40.0)
        }
        assertClose(160.0, a.periodSec)
        ns += 120_000_000_000L
        a.result(0.5)
        assertClose(0.0, a.lastPredictedGearError())
    }

    @Test fun pecLearnsOnlyFromCyclesCoveredByActualSamples() {
        var ns = 0L
        val a = PredictivePecAlgorithm(controlGain = 0.0, predictionGain = 0.0,
            periodSec = 200.0, computePeriod = true, exposureSec = 1.0, clockNs = { ns })
        // A 100-point GP budget must not truncate the raw 180-second waveform.
        repeat(900) { t ->
            ns = t * 1_000_000_000L
            a.result(3 * kotlin.math.sin(2 * Math.PI * t / 180) + 0.02 * t, 40.0)
            if (t < 400) assertClose(200.0, a.periodSec)
        }
        println("PEC learned period=" + a.periodSec)
        assertEquals("period after 5 cycles", 180.0, a.periodSec, 4.0)
    }

    @Test fun pecAutoDoesNotChaseNoiseOnAnIrregularCadence() {
        fun rms(gain: Double, amplitude: Double): Double {
            val rng = java.util.Random(534L)
            var t = 0.0
            val pec = PredictivePecAlgorithm(periodSec = 200.0, minMove = 0.12, controlGain = 0.6,
                predictionGain = gain, exposureSec = 2.0, clockNs = { (t * 1e9).toLong() })
            var applied = 0.0
            var sum = 0.0
            repeat(1500) { i ->
                val angle = 2 * Math.PI * t / 180.0
                val residual = amplitude * (kotlin.math.sin(angle) + 0.2 * kotlin.math.cos(3 * angle)) +
                    0.001 * t - applied
                if (i >= 500) sum += residual * residual
                val u = pec.result(residual + 0.25 * rng.nextGaussian(), 18.0)
                applied += u
                t += 2.0 + 0.35 * rng.nextDouble() + kotlin.math.abs(u) * 0.25
            }
            return kotlin.math.sqrt(sum / 1000)
        }
        for (amplitude in listOf(0.0, 0.4, 3.0)) {
            val reactive = rms(0.0, amplitude)
            val predictive = rms(0.5, amplitude)
            println("PEC jitter amplitude=$amplitude reactive=$reactive predictive=$predictive")
            val bound = if (amplitude >= 3.0) 0.85 else 1.01
            assertTrue("amplitude=$amplitude RMS $predictive vs $reactive", predictive <= reactive * bound)
        }
    }

    @Test fun pecClosedLoopBeatsProportionalOnlyOnRepeatableError() {
        fun rms(prediction: Double): Double {
            var ns = 0L
            val a = PredictivePecAlgorithm(minMove = 0.0, controlGain = 0.6, predictionGain = prediction,
                periodSec = 200.0, computePeriod = false, exposureSec = 2.0, clockNs = { ns })
            var applied = 0.0
            var sum = 0.0
            repeat(500) { i ->
                ns = i * 2_000_000_000L
                val angle = 2 * Math.PI * i / 100
                val residual = 3 * kotlin.math.sin(angle) + 0.6 * kotlin.math.cos(3 * angle) - applied
                applied += a.result(residual, 40.0)
                if (i >= 300) sum += residual * residual
            }
            return kotlin.math.sqrt(sum / 200)
        }
        val baseline = rms(0.0)
        val predictive = rms(0.5)
        println("PEC RMS reactive=$baseline predictive=$predictive")
        assertTrue("RMS $predictive vs $baseline", predictive < 0.85 * baseline)
    }
}
