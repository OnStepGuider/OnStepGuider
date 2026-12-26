package com.beichen.guider.guide

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class DarkExposureTest {
    private val controller = DarkExposureController()
    private val options = GuideExposureOptions(500, 5000, 10.0)
    private val camera = 10..30_000
    private val levels = listOf(500, 1000, 2000, 3000, 5000)
    private fun next(ms: Int, snr: Double, saturated: Boolean = false,
                     available: List<Int> = levels, limits: IntRange = camera) =
        controller.next(options, limits, ms, snr, saturated, available)

    @Test fun acceptsPresetsAndCustomMillisecondsInAscendingOrderOnlyWhenUnambiguous() {
        assertEquals(levels, DarkExposurePlan.parseSeconds(" 3，5; 1  0.5、2 ", camera))
        assertEquals(listOf(10, 1234, 30000), DarkExposurePlan.parseSeconds("30 1.234 0.01", camera))
        for (value in listOf("", "0", "-1", "0.004", "30.1", "NaN", "Infinity", "1e8", "2,abc", "1.0001",
                "1.0,1", "1.001 1", "1,1.001 2", "1,2,,3")) {
            assertThrows(value, IllegalArgumentException::class.java) { DarkExposurePlan.parseSeconds(value, camera) }
        }
        assertThrows(IllegalArgumentException::class.java) { DarkExposurePlan.validate(listOf(500, 600), 501..2000) }
        assertThrows(IllegalArgumentException::class.java) { DarkExposurePlan.validate((1..13).map { it * 10 }, camera) }
    }

    @Test fun invalidMeasurementsAndNoSharedExposureNeverRequestAChange() {
        repeat(3) {
            assertNull(next(1000, Double.NaN))
            assertNull(next(1000, Double.POSITIVE_INFINITY))
            assertNull(next(1000, -1.0))
            assertNull(next(1000, 1.0, available = emptyList()))
            assertNull(next(1000, 12.0, limits = 10..300))
            assertNull(next(1000, 1.0, available = listOf(1000)))
            assertNull(next(2001, 10.0))
        }
    }

    @Test fun missingCurrentExposureSnapsToAValidDarkEvenAtTargetSnr() {
        assertNull(next(1600, 10.0))
        assertEquals(2000, next(1600, 10.0))
        assertNull(next(500, 0.5, limits = 750..2000))
        assertEquals(2000, next(500, 0.5, limits = 750..2000))
        assertNull(next(1000, 20.0, available = listOf(250, 500, 1000)))
        assertEquals(500, next(1000, 20.0, available = listOf(250, 500, 1000)))
    }

    @Test fun missingLevelNearTheMidpointCanStillReachAMatchedDark() {
        // 同一缺档值下，连续帧分别落在临界点两侧，不能永远停在没有暗场的档位。
        val available = listOf(1000, 2000)
        assertNull(next(1414, 10.05, available = available))
        assertTrue(next(1414, 9.95, available = available) in available)
    }

    @Test fun repeatedSaturationAtTheNextLevelDoesNotProduceACycle() {
        // 增长到 2s 就过曝，降到 1s 后虽然 SNR 不够高，仍不应反复试同一个过曝档。
        var ms = 2000
        repeat(40) { step ->
            val result = next(ms, 6.5, saturated = ms == 2000, available = listOf(1000, 2000))
            if (step > 0) assertNull(result)
            ms = result ?: ms
        }
        assertEquals(1000, ms)
        // 天光或透过率明显变化时，原来的过曝限制不再适用。
        assertNull(next(ms, 4.0, available = listOf(1000, 2000)))
        assertEquals(2000, next(ms, 4.0, available = listOf(1000, 2000)))
    }

    @Test fun closelySpacedDarksDoNotCauseRepeatedClippingOnAConstantStar() {
        // 高档之间只差几十毫秒，逐档试探会在同一颗星上反复削顶。
        val available = listOf(500, 1000, 1950, 1970, 1990, 2000)
        var ms = 2000
        val changes = mutableListOf<Int>()
        repeat(40) {
            val result = next(ms, 6.0 * sqrt(ms / 1000.0), ms >= 1900, available)
            if (result != null) { ms = result; changes.add(ms) }
        }
        assertEquals(listOf(1000), changes)
        // 恢复后变亮时仍可缩短，变暗后才允许尝试更高档。
        assertNull(next(ms, 16.0, available = available))
        assertEquals(500, next(ms, 16.0, available = available))
        assertNull(next(500, 2.0, available = available))
        assertEquals(2000, next(500, 2.0, available = available))
    }

    @Test fun saturationMovesDownAtOnceNeverUpAndAvoidsImmediateRebound() {
        assertEquals(1000, next(2000, Double.NaN, saturated = true))
        repeat(2) { assertNull(next(1000, 6.0)) }
        assertNull(next(500, 1.0, saturated = true))
        assertNull(next(400, 1.0, saturated = true))
        assertEquals(3000, next(5000, 4.0, saturated = true, available = listOf(3000, 5000)))
    }

    @Test fun hysteresisBetweenSparseLevelsDoesNotBounceOrFreeze() {
        // 理想曝光在 1.414s 附近摆动，方向不能来回反转。
        repeat(40) { i ->
            val ideal = if (i % 4 < 2) 1460.0 else 1370.0
            assertNull(next(1000, 10 * sqrt(1000 / ideal)))
        }
        // 直接把 PHD2 平滑后的请求四舍五入至最近档，会一直困在 1000 或 2000ms。
        val up = 10 * sqrt(0.5)
        assertNull(next(1000, up))
        controller.reset()
        assertNull(next(1000, up))
        assertEquals(2000, next(1000, up))
        val down = 10 * sqrt(2.0)
        assertNull(next(2000, down))
        assertEquals(1000, next(2000, down))
    }

    @Test fun simulatedStableStarFindsEveryAvailableExposureWithoutOscillation() {
        for (goal in levels) for (start in levels) {
            controller.reset()
            var ms = start
            repeat(20) {
                val result = next(ms, 10 * sqrt(ms.toDouble() / goal)) ?: return@repeat
                assertTrue(result in levels && result in minOf(ms, goal)..maxOf(ms, goal))
                ms = result
            }
            assertEquals(goal, ms)
        }
    }

    @Test fun randomizedDarkLibrariesStayInRangeAndSettleOnConstantLight() {
        val random = java.util.Random(2614)
        repeat(50_000) { trial ->
            controller.reset()
            var ms = 10 + random.nextInt(29991)
            val low = 10 + random.nextInt(11500)
            val opts = GuideExposureOptions(low, low + random.nextInt(30001 - low), 10.0)
            val hardware = (10 + random.nextInt(500))..(500 + random.nextInt(29501))
            val available = List(random.nextInt(13)) { 10 + random.nextInt(29991) }.sorted()
            val ideal = 10.0 + random.nextInt(29991)
            val clip = if (random.nextBoolean()) 30001 else 10 + random.nextInt(29991)
            repeat(40) sample@{ n ->
                val next = controller.next(opts, hardware, ms, 10 * sqrt(ms / ideal), ms >= clip, available)
                    ?: return@sample
                val detail = "trial=$trial sample=$n $ms -> $next, clip=$clip, darks=$available"
                assertTrue(detail, next in available && next in hardware && next in opts.minMs..opts.maxMs)
                assertTrue(detail, ms < clip || next < ms)
                assertTrue(detail, n < 20)
                ms = next
            }
        }
    }
}
