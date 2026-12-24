package com.beichen.guider.guide

import kotlin.math.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PHD2AssistantTest {
    private val star = Star(320.0, 240.0, 25.0, 125, 3.0, 500.0)

    private fun runSeries(seconds: Int = 120, dt: Double = 1.0, scale: Double = 1.2, noise: Double = 0.17,
                          setup: AssistantSetup = AssistantSetup()): AssistantReport {
        val points = (0..(seconds / dt).toInt()).map { i ->
            val t = i * dt
            val ra = t / 60 + if (noise > 0) 1.8 * sin(t * .023) + noise * sin(1.8 * i) else 0.0
            val dec = -t / 30 + noise * sin(2.17 * i) * if (t < 90) 1.7 else 1.0
            DriftPoint(t, ra, dec, star)
        }
        return analyzeDrift(points, scale, (dt * 1000).toInt(), true, setup = setup)
    }

    @Test fun matchesUpstreamCppForBothSamplingModesAndMountTypes() {
        // Regenerate with tools/phd2_ga_reference.py, using the pinned C++ sources.
        val rows = requireNotNull(javaClass.getResourceAsStream("/phd2-assistant.csv"))
            .bufferedReader().use { it.readLines() }.drop(1)
        assertEquals(21, rows.size)
        for (line in rows) {
            val v = line.split(',').map { it.toDouble() }
            val setup = AssistantSetup(multiStar = v[4] == 1.0, encoders = v[5] == 1.0)
            val r = runSeries(v[0].toInt(), v[1], v[2], v[3], setup)
            assertEquals(line, v[6], r.raRmsPx, 1e-10)
            assertEquals(line, v[7], r.decRmsPx, 1e-10)
            assertEquals(line, v[8], r.filteredRange, 1e-10)
            assertEquals(line, v[9], r.raMaxRate, 1e-10)
            // Android displays, stores and applies two decimal places.
            assertEquals(line, v[10], r.raMinMove, 0.00500001)
            assertEquals(line, v[11], r.decMinMove, 0.00500001)
            assertEquals(line, v[12]..v[13], r.exposureRange())
        }
    }

    @Test fun longRunUsesQuietWindowAndDiscardsSparseTail() {
        val points = (0..360).map { i ->
            DriftPoint(i.toDouble(), 0.0, i / 120.0 + (if (i in 120..240) .05 else .4) * sin(i * 2.0), star)
        }
        fun analyze(p: List<DriftPoint>) = analyzeDrift(p, 2.0, 1000, true)
        assertTrue(analyze(points).decMinMove < analyze(points.take(121)).decMinMove)
        val tail = listOf(245.0, 290.0, 350.0, 360.0).map { DriftPoint(it, 0.0, it / 120, star) }
        val sparse = analyze(points.take(121) + tail)
        assertTrue(sparse.seeingPx > .10)
        assertTrue(runSeries(scale = 3.8, noise = .56).smartDefault)
    }

    @Test fun recommendsOnlyAvailableBinsAndDistinguishesUvcCadence() {
        val sdk = AssistantSetup(bin = 2, supportedBins = listOf(4, 1, 2, 4))
        val r = runSeries(scale = .27, setup = sdk)
        assertEquals(4, r.recommendedBin())
        assertTrue(r.recommendations().any { "硬件 Bin 4" in it })
        assertEquals(4, r.copy(pixelScale = .1).recommendedBin())
        assertNull(r.copy(pixelScale = .5).recommendedBin())
        assertNull(r.copy(setup = sdk.copy(supportedBins = listOf(1,2))).recommendedBin())
        val uvc = r.copy(setup = sdk.copy(hardwareExposure = false), pixelScale = .20)
        assertEquals(3, uvc.recommendedBin())
        assertTrue(uvc.recommendations().any { "3×3 检星合并" in it })
        assertTrue(uvc.recommendations().any { "采样间隔" in it })
        assertFalse(uvc.recommendations().any { "硬件 Bin" in it })
        assertNull(uvc.copy(setup = uvc.setup!!.copy(detectBin = 3)).recommendedBin())
    }

    @Test fun encoderAndCameraLimitsOverrideStandardAdvice() {
        val cfg = AssistantSetup(encoders = true, maxSeconds = 6.0)
        val r = runSeries(setup = cfg)
        assertEquals(4.0..6.0, r.exposureRange())
        assertNull(r.copy(setup = cfg.copy(maxSeconds = .8)).exposureRange())
        assertEquals(r.decMinMove, r.raMinMove, 0.0)
        assertTrue(r.suggestLowpass2)
        val contradiction = r.copy(backlashState = "valid", backlashMs = 450)
        assertFalse(contradiction.canApplyBacklash)
        assertFalse(contradiction.suggestLowpass2)
        assertTrue(contradiction.recommendations().any { "核对赤纬轴" in it })
        assertFalse(r.copy(setup = cfg.copy(decAlgo = 2)).suggestLowpass2)
        assertFalse(r.copy(setup = cfg.copy(decMode = 3)).suggestLowpass2)
        assertFalse(r.copy(backlashState = "failed").suggestLowpass2)
    }

    @Test fun preciseSmallBacklashCanSwitchAndModerateCanCompensate() {
        val r = runSeries().copy(backlashState = "valid", backlashMs = 69, backlashErrorMs = 25)
        assertTrue(r.suggestLowpass2)
        assertFalse(r.copy(backlashMs = 90).suggestLowpass2)
        assertFalse(r.copy(backlashNote = "回位失败").suggestLowpass2)
        assertFalse(r.copy(durationSec = 119).suggestLowpass2)
        val normal = r.copy(backlashMs = 719)
        assertFalse(normal.suggestLowpass2)
        assertTrue(normal.canApplyBacklash)
        assertEquals(710, normal.compensationMs)
        assertFalse(normal.copy(backlashMs = 2001).canApplyBacklash)
        assertFalse(normal.copy(setup = AssistantSetup(decAlgo = 0)).canApplyBacklash)
        assertFalse(normal.copy(setup = AssistantSetup(decMode = 1)).canApplyBacklash)
    }

    @Test fun largeBacklashRequiresReliableDirectionAndReversesWithDrift() {
        val r = runSeries().copy(backlashState = "valid", backlashMs = 3100, decSlopeError = 0.1)
        assertEquals(DecGuideMode.NORTH, r.suggestDirection)
        assertTrue(r.recommendations().any { "仅北" in it })
        assertEquals(DecGuideMode.SOUTH, r.copy(decDriftPxPerMin = 0.6).suggestDirection)
        assertNull(r.copy(decDriftPxPerMin = 0.11).suggestDirection)
        assertNull(r.copy(decDriftPxPerMin = 0.0, decSlopeError = 0.0).suggestDirection)
        assertNull(r.copy(backlashNote = "回位异常").suggestDirection)
        assertNull(r.copy(backlashErrorMs = 1800).suggestDirection)
        assertNull(r.copy(calibrationWarning = "翻转").suggestDirection)
    }

    @Test fun historicReportsKeepTheirOriginalContextAndOldSchemaIsReadOnly() {
        val cfg = AssistantSetup(true, true, camera = "scope", supportedBins = listOf(1, 2))
        val r = runSeries(setup = cfg)
        val restored = parseAssistantReport(r.toJson())!!
        assertEquals(r, restored)
        assertTrue(restored.matches(cfg))
        assertFalse(restored.matches(cfg.copy(camera = "another camera")))
        assertFalse(restored.matches(cfg.copy(encoders = false)))
        assertFalse(restored.matches(cfg.copy(multiStar = false)))
        assertFalse(restored.matches(cfg.copy(detectBin = 2)))
        val old = parseAssistantReport(JSONObject(r.toJson()).apply { remove("setup") }.toString())!!
        assertEquals(r.decMinMove, old.decMinMove, 0.0)
        assertTrue(old.sufficientData)
        assertFalse(old.usable)
        assertFalse(old.suggestLowpass2)
        assertFalse(old.matches(cfg))
    }
}
