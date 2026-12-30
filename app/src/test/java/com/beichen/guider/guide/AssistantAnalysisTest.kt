package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.demo.DemoHarness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AssistantAnalysisTest {
    private val star = Star(320.0, 240.0, 25.0, 125, 3.0, 500.0)
    private val ref = StarFrame(star, 1000, 640, 480)
    private val w = doubleArrayOf(0.0, 0.01)
    private val n = doubleArrayOf(-0.01, 0.0)
    private fun report() = analyzeDrift((0..120).map {
        DriftPoint(it.toDouble(), it / 60.0, -it / 30.0, star)
    }, 2.0, 1000, true, "profile")

    @Test fun rotatedSensorAndDriftOnly() {
        val points = (0..120).map {
            val corr = projectErrorToAxes(w, n, it / 30.0, it / 60.0)
            DriftPoint(it.toDouble(), -corr[0], -corr[1], star)
        }
        val r = analyzeDrift(points, 2.0, 1000, true)
        assertTrue(soundAxes(w,n))
        assertFalse(soundAxes(n,n))
        assertFalse(soundAxes(null,n))
        assertEquals(1.0, r.raDriftPxPerMin, 1e-9)
        assertEquals(-2.0, r.decDriftPxPerMin, 1e-9)
        assertEquals(4.0 / POLAR_RATE, r.projectedArcMin!!, 1e-9)
        // The PHD2 high-pass filter has a startup transient even on a perfect ramp.
        assertEquals(hypot(0.001734905458315, 0.003469810916630), r.totalRmsPx, 1e-10)
        assertEquals(0.0, r.decResidualRms, 1e-8)
        assertEquals(2.0, r.raPeakPx, 1e-8)
        assertEquals(4.0, r.decPeakPx, 1e-8)
        assertEquals(2.0, r.raRangePx, 1e-8)
        val filteredRate = (1.0 - (6.0 / 7.0).pow(120)) / 60.0
        assertEquals(filteredRate, r.raMaxRate, 1e-12)
        assertEquals(0.10 / filteredRate, r.driftExposureSec!!, 1e-9)
        assertTrue(r.usable)
    }

    @Test fun jitterAndQualityGates() {
        val r = analyzeDrift((0..300).map {
            DriftPoint(it * 0.8, 0.1 * sin(it * 3.0), 0.5 * cos(it * 2.0), star)
        }, 1.5, 800, true)
        assertTrue(r.decRmsPx > r.raRmsPx)
        assertTrue(r.decMinMove > r.raMinMove)
        assertFalse(r.copy(calibrated = false).usable)
        assertNull(r.copy(calibrated = false).projectedArcMin)
        assertFalse(r.copy(saturated = true).usable)
        assertFalse(r.copy(durationSec = 60).usable)
        assertFalse(r.copy(meanSnr = 2.0).usable)
        assertFalse(r.copy(calibrationWarning = "stale").usable)
        assertFalse(r.canApplyBacklash)
    }

    @Test fun twoMinutesOfRenderedDemoStarsProduceAdvice() {
        DemoHarness.reset()
        val detector = StarDetector()
        val random = kotlin.random.Random(42)
        val stars = (0..60).map { i ->
            val t = i * 2000L
            val f = FrameHub.Frame(DemoHarness.renderFrame(t, random), DemoHarness.W, DemoHarness.H, t, i.toLong())
            detector.detect(f).minBy { hypot(it.x - 320, it.y - 240) }
        }
        val series = stars.mapIndexed { i, star ->
            DriftPoint(i * 2.0, star.x - stars.first().x, stars.first().y - star.y, star)
        }
        val r = analyzeDrift(series, 3.87, 2000, true)
        assertTrue(r.toString(), r.usable)
        assertTrue(r.raRangePx > 0.1)
        assertNotNull(r.projectedArcMin)
    }

    @Test fun isolatedFlatTopDoesNotSpoilTwoMinuteMeasurement() {
        fun session(count: Int) = analyzeDrift((0..60).map {
            if (it in 20 until (20 + count)) DriftPoint(it * 2.0, 10.0, 20.0, star.copy(saturated = true))
            else DriftPoint(it * 2.0, it / 30.0, 0.0, star)
        }, 2.0, 2000, true)
        val one = session(1)
        assertTrue(one.usable)
        assertEquals(1, one.saturatedFrames)
        assertEquals(1.0, one.raDriftPxPerMin, 1e-9)
        assertEquals(0.0, one.decRmsPx, 1e-9)
        val many = session(10)
        assertFalse(many.usable)
        assertNull(many.projectedArcMin)
    }

    @Test fun localizedAssistantHistoryRetainsTheOriginalSetup() {
        val r = report().copy(fingerprint = "219,0|3,75|1|0,500|640|480")
        assertEquals(r.copy(fingerprint = "219.0|3.75|1|0.500|640|480"), parseAssistantReport(r.toJson()))
    }

    @Test fun oldJsonIsReadOnlyAndNewReportRoundTrips() {
        val r = report().copy(backlashState = "valid", backlashMs = 800, trace = listOf(0.0, 2.0, 1.0))
        assertEquals(r, parseAssistantReport(r.toJson()))
        val old = org.json.JSONObject(r.toJson())
        listOf("createdAt", "calibrated", "backlashState", "trace", "meanHfd").forEach { old.remove(it) }
        val legacy = parseAssistantReport(old.toString())!!
        assertFalse(legacy.usable)
        assertFalse(legacy.canApplyBacklash)
        assertTrue(legacy.trace.isEmpty())
        assertNull(parseAssistantReport("not json"))
        assertEquals(emptyList<AssistantReport>(), assistantHistory("broken"))
    }

    @Test fun threeReportsPreserveMostRecentSuccessfulBacklash() {
        var all = listOf(report().copy(createdAt = 1, backlashState = "valid", backlashMs = 800))
        for (i in 2L..5L) all = addAssistantReport(all, report().copy(createdAt = i))
        assertEquals(listOf(5L,4L,1L), all.map { it.createdAt })
        assertEquals(all, assistantHistory(encodeAssistantHistory(all)))
        all = addAssistantReport(all, report().copy(createdAt = 6, backlashState = "valid"))
        assertEquals(listOf(6L,5L,4L), all.map { it.createdAt })
    }

    @Test fun delaysDriftPartialBacklashAndReturnToOrigin() = runBlocking {
        var slack = 750
        var travel = 0.0
        var north = 0
        val r = report()
        val run = runAssistantBacklash(r, ref, w, n, 2000, 500, {}) { dir, ms, prev, _ ->
            val tm = prev.timeMs + ms + 1234
            if (dir == 'n') {
                travel += ms * 0.01
                north += ms
            } else {
                travel -= max(0, ms - slack) * 0.01
                slack = max(0, slack - ms)
            }
            val x = star.x - travel - r.decDriftPxPerMin * (tm - ref.timeMs) / 60000
            prev.copy(star = star.copy(x = x), timeMs = tm)
        }
        assertEquals("valid", run.report.backlashState)
        assertTrue(north >= 16000)
        assertEquals(750, run.report.backlashMs)
        assertTrue(run.report.canApplyBacklash)
        assertEquals(0.0, travel, 0.1)
        assertNotNull(run.finalFrame)
        assertEquals(2 * run.report.northSteps + 1, run.report.trace.size)
    }

    @Test fun noBlindReturnAfterLossAndNoMotionNearEdgeOrWithBadData() = runBlocking {
        var count = 0
        suspend fun trial(r: AssistantReport, f: StarFrame = ref) =
            runAssistantBacklash(r, f, w, n, 2000, 500, {}) { _, _, _, _ -> count++; null }
        val r = report()
        assertFalse(trial(r.copy(durationSec = 119)).report.canApplyBacklash)
        assertFalse(trial(r.copy(calibrated = false)).report.canApplyBacklash)
        assertFalse(trial(r, ref.copy(star = star.copy(x = 20.0))).report.canApplyBacklash)
        assertEquals(0, count)
        val fail = trial(r)
        assertNull(fail.finalFrame)
        assertEquals("failed", fail.report.backlashState)
        assertEquals(1, count)
    }

    @Test fun largeBacklashIsNotClampedOrRecommended() {
        val res = computeBacklashFromTraces(List(32) { 5.0 },
            List(33) { 160.0 - max(0, it - 8) * 5.0 }, 500, 0.0)
        assertTrue(res.valid)
        assertEquals(4000, res.backlashMs)
        val r = report().copy(backlashState = "valid", backlashMs = res.backlashMs)
        assertFalse(r.canApplyBacklash)
        assertTrue(r.recommendations().any { "单向" in it })
    }

    @Test fun failedSouthTravelKeepsTraceAndDoesNotSendReturnPulses() = runBlocking {
        var southCount = 0
        val r = report().copy(decDriftPxPerMin = 0.0)
        val run = runAssistantBacklash(r, ref, w, n, 2000, 1000, {}) { dir, ms, prev, _ ->
            if (dir == 's') southCount++
            val x = if (dir == 'n') prev.star.x - ms * 0.01 else prev.star.x
            prev.copy(star = prev.star.copy(x = x), timeMs = prev.timeMs + ms + 100)
        }
        assertEquals(16, southCount)
        assertNull(run.finalFrame)
        assertEquals("failed", run.report.backlashState)
        assertTrue(run.report.backlashNote.contains("南向"))
        assertEquals(33, run.report.trace.size)
        assertFalse(run.report.canApplyBacklash)
        assertEquals(run.report, parseAssistantReport(run.report.toJson()))
    }

    @Test fun oneSpuriousSouthStepDoesNotConfirmEngagement() {
        val south = listOf(30.0, 25.0, 25.0, 20.0, 20.0, 15.0, 15.0)
        val r = computeBacklashFromTraces(List(6) { 5.0 }, south, 500, 0.0)
        assertFalse(r.valid)
    }

    @Test fun minimumMoveIndexMapsToActualAlgorithmParameter() {
        for (algo in 1..6) {
            val idx = AlgoSpecs.minMoveIndex(algo)!!
            assertEquals("最小移动", AlgoSpecs.of(algo)[idx].label)
        }
        assertNull(AlgoSpecs.minMoveIndex(0))
    }
}
