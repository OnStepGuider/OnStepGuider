package com.beichen.guider.guide

import org.junit.Assert.*
import org.junit.Test

class GuideAutoExposureTest {
    private val cfg = GuideExposureOptions(500, 5000, 12.0)
    private val camera = 10..30_000

    @Test fun reopeningSettingsPreservesEveryMillisecondOfAnAutomaticExposure() {
        for (ms in camera) {
            val seconds = GuideExposureOptions.secondsText(ms).toDouble()
            assertEquals(ms, GuideExposureOptions.milliseconds(seconds))
        }
    }

    @Test fun followsPhd2SquareLawAndDifferentRiseAndFallGains() {
        // 1000 * (1 + .20 * ((12/8)^2 - 1)), 1000 * (1 + .15 * ((12/24)^2 - 1))
        assertEquals(1250, cfg.request(1000, 8.0, false, camera))
        assertEquals(888, cfg.request(1000, 24.0, false, camera))
        assertEquals(1000, cfg.request(1000, 12.0, false, camera))
    }

    @Test fun protectsAgainstClippingLowSnrAndInvalidMeasurements() {
        assertEquals(1000, cfg.request(2000, 4.0, true, camera))
        assertEquals(500, cfg.request(500, 22.0, true, camera))
        assertEquals(200, cfg.request(200, 22.0, true, camera))
        assertEquals(5000, cfg.request(3000, 0.5, false, camera))
        assertEquals(2000, cfg.request(2000, Double.NaN, false, camera))
        assertEquals(2000, cfg.request(2000, Double.POSITIVE_INFINITY, false, camera))
        assertEquals(2000, cfg.request(2000, -1.0, false, camera))
    }

    @Test fun honorsHardwareAndUserBoundsAndRejectsImpossibleLimits() {
        assertEquals(1400, cfg.request(1300, 5.0, false, 800..1400))
        assertEquals(800, cfg.request(900, 30.0, true, 800..1400))
        assertEquals(5000, cfg.request(6000, 12.0, false, camera))
        assertEquals(600, cfg.request(600, 10.0, false, 20..300))
        assertNull(GuideExposureOptions.parse("2", "1", "12"))
        assertNull(GuideExposureOptions.parse("0", "1", "12"))
        assertNull(GuideExposureOptions.parse("1", "12", "NaN"))
        assertEquals(cfg, GuideExposureOptions.parse("0.5", "5", "12"))
    }

    @Test fun suppressesFlickerAndRequiresTwoConsistentMeasurements() {
        val controller = GuideExposureController()
        fun sample(snr: Double, sat: Boolean = false) =
            controller.next(cfg, camera, 1000, snr, sat)
        repeat(8) { assertNull(sample(if (it % 2 == 0) 8.0 else 25.0)) }
        controller.reset()
        repeat(5) { assertNull(sample(12.4)) }
        assertNull(sample(8.0))
        assertEquals(1250, sample(8.0))
        assertNull(sample(8.0))
        assertEquals(500, sample(20.0, true))
        assertNull(sample(8.0))
        controller.reset()
        assertNull(sample(8.0))
    }

    @Test fun noisyClosedLoopConvergesWithoutLivingOnTheLimits() {
        val controller = GuideExposureController()
        var ms = 500
        val changes = mutableListOf<Int>()
        repeat(60) { i ->
            val snr = 12.0 * kotlin.math.sqrt(ms / 2000.0) + if (i % 2 == 0) 0.05 else -0.05
            controller.next(cfg, camera, ms, snr, false)?.let { ms = it; changes.add(ms) }
            assertTrue(ms in 500..5000)
        }
        assertTrue("final exposure $ms, changes $changes", ms in 1700..2100)
        assertTrue(changes.size in 1..22)
    }

    @Test fun stableStarConvergesWithoutReversalsWithinTheSharedExposureRange() {
        // 恒定星光，假设 SNR 与曝光时长的平方根成正比。模拟用户范围和 SDK 范围交错。
        val random = java.util.Random(2614)
        repeat(10_000) { case ->
            val options = GuideExposureOptions(500 + random.nextInt(500), 3000 + random.nextInt(4001),
                8 + random.nextDouble() * 22)
            val caps = (500 + random.nextInt(501))..(3500 + random.nextInt(2501))
            val low = maxOf(caps.first, options.minMs)
            val high = minOf(caps.last, options.maxMs)
            val goal = low + random.nextInt(high - low + 1)
            var ms = low + random.nextInt(high - low + 1)
            val controller = GuideExposureController()
            for (frame in 1..160) {
                val measured = options.target * kotlin.math.sqrt(ms.toDouble() / goal)
                val next = controller.next(options, caps, ms, measured, false) ?: continue
                assertTrue("case=$case, ms=$ms, next=$next, goal=$goal", next in low..high &&
                    next in minOf(ms, goal)..maxOf(ms, goal))
                ms = next
            }
            // 变短系数 0.15 与 3% 死区允许的上界约为 sqrt(1 / 0.8)；另留毫秒取整余量。
            assertEquals("case=$case", 1.0, kotlin.math.sqrt(ms.toDouble() / goal), 0.125)
            assertTrue(options.request(ms, options.target, true, caps) in low..ms)
        }
    }
}
