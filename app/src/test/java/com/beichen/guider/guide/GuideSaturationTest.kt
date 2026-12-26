package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcDenoise
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.WordAlignment
import com.beichen.guider.camera.astro.qhyLuma
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.math.exp
import kotlin.math.roundToInt

/** 用同一星场走原始样本转换、检星和真实导星引擎。null 格式代表普通 8 位亮度帧。 */
class GuideSaturationTest {
    private val w = 640
    private val h = 240
    private val normal = 250 to 0.70
    private val near = 320 to 0.94
    private val clipped = 320 to 1.6
    private val raw8 = AstroFormat("RAW8", false)
    private val formats = listOf(null, raw8) + listOf(10, 12, 14, 16).flatMap { bits ->
        listOf(WordAlignment.RIGHT, WordAlignment.LEFT).map { AstroFormat("RAW16", true, bits, it) }
    }

    private fun scene(format: AstroFormat?, vararg stars: Pair<Int, Double>, color: Boolean = false): FrameHub.Frame {
        val bits = format?.bits ?: 8
        val max = (1 shl bits) - 1
        val values = IntArray(w * h) { (max * 0.05).roundToInt() }
        for ((cx, peak) in stars) for (dy in -12..12) for (dx in -12..12) {
            val fraction = 0.05 + (peak - 0.05) * exp(-(dx * dx + dy * dy) / 6.48)
            values[(h / 2 + dy) * w + cx + dx] = (fraction * max).roundToInt().coerceAtMost(max)
        }
        val stride = if (bits == 8) 1 else 2
        val bytes = ByteArray(values.size * stride)
        for ((i, v) in values.withIndex()) {
            val word = if (format?.alignment == WordAlignment.LEFT) v shl (16 - bits) else v
            bytes[i * stride] = word.toByte()
            if (stride == 2) bytes[i * stride + 1] = (word ushr 8).toByte()
        }
        if (format == null) return FrameHub.Frame(bytes, w, h, 0, 0)
        val out = AstroFrameConverter.guideLuma(bytes, w, h, color, format)
        return FrameHub.Frame(out.luma, out.width, out.height, 0, 0, wide = out.wide, wideBits = out.wideBits,
            sourceWide = out.sourceWide)
    }

    private val messages = CopyOnWriteArrayList<String>()
    private val commands = CopyOnWriteArrayList<String>()
    private lateinit var engine: GuideEngine
    private lateinit var prefs: Prefs

    private fun exercise(calibrated: Boolean = false, test: suspend () -> Unit) = runBlocking {
        val client = OnStepClient().apply { demoMode = true; onIo = { commands.add(it) } }
        prefs = Prefs(GuideTestSettings())
        val job = Job()
        engine = GuideEngine(client, CoroutineScope(job + Dispatchers.Default), prefs, onSample = {},
            onStars = { _, _ -> }, onMessage = { messages.add(it) }, onState = {})
        FrameHub.resetGateStateForTest()
        try {
            if (calibrated) {
                prefs.calibrationRecord = prefs.calibrationFingerprint() + ",0.002,0,0,0.002,750,25,25,25,0,10,10,0,0,1"
                assertTrue(engine.restoreCalibration())
            }
            test()
        } finally {
            engine.stop()
            job.cancelAndJoin()
            FrameHub.resetGateStateForTest()
        }
    }

    private suspend fun feedUntil(f: FrameHub.Frame, done: () -> Boolean) = withTimeout(4000) {
        while (!done()) {
            FrameHub.resetPushThrottleForTest()
            FrameHub.push(f.data, f.width, f.height, f.lsbScale, f.wide, f.wideBits, sourceWide = f.sourceWide)
            delay(25)
        }
    }

    private suspend fun select(f: FrameHub.Frame) {
        engine.clearStars()
        messages.clear()
        engine.autoSelectStar()
        feedUntil(f) { messages.any { it.startsWith("自动选星") } }
    }

    private fun trace(calibrated: Boolean = false, test: suspend (List<String>) -> Unit) {
        val events = CopyOnWriteArrayList<String>()
        val previous = GuideDiagnostics.sink
        try {
            GuideDiagnostics.sink = { type, data -> events.add("$type\t$data") }
            exercise(calibrated) { test(events) }
        } finally {
            GuideDiagnostics.sink = previous
        }
    }

    @Test fun diagnosticsKeepTheChosenStarAndBoundSelectionDetails() = trace { events ->
        val stars = List(18) { 50 + it * 27 to 1.6 } + (565 to 0.6)
        select(scene(raw8, *stars.toTypedArray()))
        val summary = events.single { it.startsWith("selection\t") }
        assertTrue(summary.contains("\teligible=1\tselected=true"))
        val seq = summary.split('\t')[1]
        val rows = events.filter { it.startsWith("candidate\t$seq\t") }
        assertEquals(16, rows.size)
        val chosen = rows.single { it.contains("reason=selected") }
        assertTrue(chosen.contains("clip=none"))
        assertTrue(chosen.contains("fullScale=255"))
        assertTrue(rows.any { it.contains("reason=saturated") && it.contains("clip=threshold") })
        assertEquals(565.0, engine.lockPosition()!![0], 0.1)
    }

    @Test fun idleDetectionDoesNotOverwriteTheLastSelection() = trace { events ->
        select(scene(raw8, normal, clipped))
        val before = events.toList()
        val completed = CompletableDeferred<StarMonitor?>()
        engine.detectOnce { completed.complete(it) }
        val monitor = withTimeout(3000) { completed.await() }
        assertNotNull(monitor)
        assertEquals(before, events.toList())
    }

    @Test fun repeatedSelectionsOnOneFrameKeepTheirOwnRejectionsAndDecisions() = trace { events ->
        val frame = scene(raw8, normal)
        val detector = StarDetector()
        val star = detector.detect(frame).single()
        val first = checkNotNull(GuideDiagnostics.selectionId())
        val second = checkNotNull(GuideDiagnostics.selectionId())
        assertNotEquals(first, second)
        GuideDiagnostics.rejections(frame.seq, first)!!.invoke(star, StarDetector.Rejection.LOW_SNR)
        GuideDiagnostics.selection(second, frame, listOf(star), detector, "peak", star, listOf(star))
        GuideDiagnostics.selection(first, frame, emptyList(), detector, "peak", null, emptyList())
        val byId = events.groupBy { it.split('\t')[2] }
        assertEquals(listOf("candidate", "selection"), byId["id=$first"]?.map { it.substringBefore('\t') })
        assertEquals(listOf("selection", "candidate"), byId["id=$second"]?.map { it.substringBefore('\t') })
    }

    @Test fun diagnosticsRecordWhyCalibrationCannotStartBeforeAnyPulse() = trace { events ->
        prefs.minStarSnr = 1e6
        val stars = List(12) { 60 + it * 40 to 0.6 }
        engine.startGuiding()
        feedUntil(scene(raw8, *stars.toTypedArray())) { engine.state == GuideState.ERROR }
        val id = events.single { it.startsWith("selection\t") }.split('\t')[2]
        assertEquals(8, events.count { it.startsWith("candidate\t") && it.contains("\t$id\treason=low_snr") })
        assertTrue(events.any { it.startsWith("calibration\t") && it.contains("status=failed\treason=selection") })
        assertFalse(events.any { it.startsWith("pulse\t") })
    }

    @Test fun calibrationPulseAndMeasuredStarAreLinkedToTheStartingFrame() = trace { events ->
        prefs.calDurationMs = 100
        engine.startCalibration()
        feedUntil(scene(raw8, normal)) { events.any { it.startsWith("cal_step\t") } }
        val start = events.first { it.startsWith("selection\t") }.split('\t')[1].substringAfter('=')
        assertTrue(events.any { it.startsWith("pulse\tseq=$start\tdir=w\tms=100\tresult=ack") })
        val step = events.first { it.startsWith("cal_step\t") }
        assertTrue(step.contains("previousSeq=$start\t") && step.contains("status=measured"))
        assertNotEquals(start, step.split('\t')[1].substringAfter('='))
        assertFalse(events.any { it.contains(":MG") })
    }

    @Test fun traceConnectsCorrectionToTheMeasuredFrameAndShowsLossAndRecovery() = trace(true) { events ->
        prefs.exposureMs = 150
        prefs.guideOutput = false
        engine.startGuiding()
        val field = scene(raw8, normal)
        feedUntil(field) { events.any { it.startsWith("correction\t") } }
        val correction = events.first { it.startsWith("correction\t") }
        val seq = correction.split('\t')[1]
        assertTrue(correction.contains("output=false"))
        assertTrue(events.any { it.startsWith("guide\t$seq\tstatus=tracked") && it.contains("fullScale=255") })
        feedUntil(scene(raw8)) { events.any { it.startsWith("guide\t") && it.contains("status=lost") } }
        feedUntil(field) { events.any { it.startsWith("guide\t") && it.contains("status=recovered") } }
        assertFalse(events.any { it.startsWith("pulse\t") })
    }

    @Test fun detectorDiagnosticsReportHfdInOriginalPixelsAndDoNotChangeTheSelection() {
        val detector = StarDetector().apply { minHfd = 20.0 }
        for (format in listOf(null, raw8)) {
            val frame = scene(format, normal)
            val failures = mutableListOf<Star>()
            val filtered = detector.detect(frame, bin = 2) { star, reason ->
                assertEquals(StarDetector.Rejection.SMALL_HFD, reason)
                failures.add(star)
            }
            assertEquals(detector.detect(frame, bin = 2), filtered)
            assertEquals(250.0, failures.single().x, 0.5)
        }
    }

    @Test fun traceFailureCannotInterruptSelectionAndDisabledTracingBuildsNothing() = exercise {
        val previous = GuideDiagnostics.sink
        try {
            GuideDiagnostics.sink = null
            var built = false
            GuideDiagnostics.emit("test") { built = true; "" }
            assertFalse(built)
            GuideDiagnostics.sink = { _, _ -> error("diagnostics unavailable") }
            select(scene(raw8, normal, clipped))
            assertEquals(250.0, engine.lockPosition()!![0], 0.1)
        } finally {
            GuideDiagnostics.sink = previous
        }
    }

    @Test fun sameAutomaticChoiceFromEightThroughSixteenBits() = exercise {
        for (format in formats) {
            for (bright in listOf(near, clipped)) {
                select(scene(format, normal, bright))
                assertEquals("$format $bright $messages", 250.0, engine.lockPosition()!![0], 0.1)
            }
            select(scene(format, near))
            assertEquals("$format $messages", 320.0, engine.lockPosition()!![0], 0.1)
            select(scene(format, clipped))
            assertNull("$format $messages", engine.lockPosition())
            assertTrue(messages.contains(Msg.AUTOSEL_SATURATED))
        }
    }

    @Test fun defaultsAndManualLimitsUseTheActualSampleRange() {
        for (format in formats) {
            val frame = scene(format, near)
            val bits = format?.bits ?: 8
            val max = (1 shl bits) - 1
            val step = if (format == null) 1 else 1 shl (16 - bits)
            val expected = (max * 0.94).roundToInt()
            assertEquals(if (format == null) 250 else 64000, StarSaturation().threshold(frame))
            for (percent in listOf(80, 93, 95, 98, 100)) {
                val limits = StarSaturation(percent, 70, false)
                assertEquals((max * percent + 99) / 100 * step, limits.threshold(frame))
                val detector = StarDetector().apply { saturation = limits }
                val star = detector.detect(frame).single()
                assertEquals("$format $percent", expected * 100 >= max * percent, star.saturated)
                assertEquals(StarPeak(expected, max), star.sourcePeak)
                assertEquals(94.0, star.sourcePeak!!.percent, 0.2)
                assertEquals(star.saturated, detector.measureAt(frame, 320.0, 120.0)!!.saturated)
            }
        }
    }

    @Test fun preferencesRejectInvertedLimitsAndSurviveReload() {
        val context = GuideTestSettings()
        assertEquals(StarSaturation(), Prefs(context).starSaturation)
        for ((limit, preferred) in listOf(0 to 98, 0 to 0, 92 to 92, 80 to 90, 101 to 70, -1 to 1)) {
            assertNull(StarSaturation.validated(limit, preferred, false))
        }
        assertNotNull(StarSaturation.validated(100, 99, true))
        val custom = StarSaturation(93, 81, false)
        Prefs(context).starSaturation = custom
        assertEquals(custom, Prefs(context).starSaturation)
        context.values["star_preferred_pct"] = 95
        assertEquals(StarSaturation(), Prefs(context).starSaturation)
    }

    @Test fun engineChangesPreferenceWithoutEverFallingBackToClippedStars() = exercise {
        prefs.starSaturation = StarSaturation(97, 95, false)
        select(scene(raw8, normal, near))
        assertEquals(320.0, engine.lockPosition()!![0], 0.1)
        prefs.starSaturation = StarSaturation(97, 90, false)
        select(scene(raw8, normal, near))
        assertEquals(250.0, engine.lockPosition()!![0], 0.1)
        select(scene(raw8, near))
        assertEquals(320.0, engine.lockPosition()!![0], 0.1)
        prefs.starSaturation = StarSaturation(93, 90, false)
        select(scene(raw8, near))
        assertNull(engine.lockPosition())
        assertTrue(messages.contains(Msg.AUTOSEL_SATURATED))
    }

    @Test fun changingLimitOnTheSameFrameSurvivesBayerDarkAndSoftwareBin() {
        val f = scene(AstroFormat("RAW16", true, 12, WordAlignment.RIGHT), near, color = true)
        val dark = DarkFrameManager.MasterDark(f.width, f.height, 1000, 10, 1, 5,
            ByteArray(f.width * f.height * 2) { if (it % 2 == 1) 10 else 0 }, 0L, wideBits = 12)
        DarkFrameManager.setCurrent(dark)
        try {
            val corrected = DarkFrameManager.apply(f, dark.key)
            val detector = StarDetector().apply { minHfd = 0.0 }
            for (percent in listOf(93, 95)) {
                detector.saturation = StarSaturation(percent, 80, false)
                for (bin in 1..2) {
                    val star = detector.measureAt(corrected, 160.0, 60.0, bin)!!
                    assertEquals(StarPeak(3849, 4095), star.sourcePeak)
                    assertEquals(percent == 93, star.saturated)
                }
            }
        } finally {
            DarkFrameManager.clearCurrent()
        }
    }

    @Test fun liveMonitorKeepsTheLockAndReportsCurrentRawPeakAfterLimitChange() = exercise(calibrated = true) {
        val frame = scene(raw8, near)
        engine.startGuiding()
        feedUntil(frame) { engine.state == GuideState.GUIDING && engine.monitor?.primaryPeak != null }
        assertFalse(engine.monitor!!.primarySaturated)
        assertEquals(StarPeak(240, 255), engine.monitor!!.primaryPeak)
        prefs.starSaturation = StarSaturation(93, 80, false)
        feedUntil(frame) { engine.monitor?.primarySaturated == true }
        assertEquals(GuideState.GUIDING, engine.state)
        assertEquals(StarPeak(240, 255), engine.monitor!!.primaryPeak)
    }

    @Test fun smallFlatTopIsExcludedEvenBelowThePeakLimit() {
        val f = scene(raw8, normal)
        val flat = Star(320.0, 120.0, 100.0, 24000, saturated = true)
        assertTrue(f.autoGuideCandidates(listOf(flat)).isEmpty())
    }

    @Test fun raw8WithOneCountOfNoiseOnAFlatTopMatchesOrdinaryEightBit() {
        val f = scene(null, normal)
        val i = h / 2 * w + normal.first
        f.data[i] = 235.toByte()
        f.data[i + 1] = 235.toByte()
        f.data[i + w] = 234.toByte()
        val raw = AstroFrameConverter.guideLuma(f.data, w, h, false, raw8)
        val detector = StarDetector()
        for (frame in listOf(f, f.copy(wide = raw.wide, wideBits = 8))) {
            val clippedStar = detector.detect(frame).single()
            assertTrue(clippedStar.saturated)
            assertTrue(GuideDiagnostics.star(clippedStar).contains("clip=flat"))
            assertTrue(detector.measureAt(frame, 250.0, 120.0)!!.saturated)
            detector.saturation = StarSaturation(detectFlatTop = false)
            assertFalse(detector.detect(frame).single().saturated)
            assertFalse(detector.measureAt(frame, 250.0, 120.0)!!.saturated)
            assertTrue(detector.detect(scene(raw8, clipped)).single().saturated)
            detector.saturation = StarSaturation()
        }
    }

    @Test fun raw8FullValueRemainsClippedAfterSoftwareBin() {
        val f = scene(raw8, 320 to 1.03)
        assertEquals(65280, f.wide!![120 * w + 320].toInt() and 65535)
        val detector = StarDetector()
        assertTrue(detector.detect(f).single().saturated)
        assertTrue(detector.detect(f, bin = 2).single().saturated)
        assertTrue(detector.measureAt(f, 320.0, 120.0, bin = 2)!!.saturated)
    }

    @Test fun raw8FullValueRemainsClippedAfterBayerMerge() = exercise {
        val f = scene(raw8, 320 to 1.03, color = true)
        select(f)
        assertTrue(StarDetector().detect(FrameHub.latest!!).single().saturated)
        assertNull(engine.lockPosition())
        assertTrue(messages.contains(Msg.AUTOSEL_SATURATED))
    }

    @Test fun qhyRaw8PreservesClippingThroughBayerAndBin() {
        val raw = scene(null, 320 to 1.03).data
        for (bin in 1..2) {
            val out = qhyLuma(raw, w, h, true, bin)
            val frame = FrameHub.Frame(out.luma, out.width, out.height, 0, 1, wide = out.wide,
                wideBits = out.wideBits, sourceWide = out.sourceWide)
            assertTrue(StarDetector().detect(frame).single().saturated)
        }
    }

    @Test fun uvcDarkAndSpatialFilterKeepClippingAtTheStarCore() {
        val dark = DarkFrameManager.MasterDark(w, h, 1000, 10, 1, 5, ByteArray(w * h) { 12 }, 0L)
        FrameHub.resetGateStateForTest()
        FrameHub.configureUvc(UvcDenoise(frames = 1, median = true))
        DarkFrameManager.setCurrent(dark)
        try {
            val input = FrameHub.UvcInput(Executor { it.run() })
            for (useDark in listOf(false, true)) {
                FrameHub.framePreprocess = { if (useDark) DarkFrameManager.apply(it, dark.key) else it }
                FrameHub.configureUvc(UvcDenoise(frames = 1, median = true))
                input.push(scene(null, 320 to 1.03, normal).data, w, h) { true }
                val stars = StarDetector().detect(FrameHub.latest!!).sortedBy { it.x }
                assertEquals("useDark=$useDark", listOf(false, true), stars.map { it.saturated })
                assertEquals(StarPeak(255, 255), stars.last().sourcePeak)
            }
        } finally {
            FrameHub.framePreprocess = null
            FrameHub.configureUvc(UvcDenoise())
            FrameHub.resetGateStateForTest()
            DarkFrameManager.clearCurrent()
        }
    }

    @Test fun raw8FullValueRemainsClippedAfterSubtractingDark() {
        val f = scene(raw8, 320 to 1.03)
        val dark = DarkFrameManager.MasterDark(w, h, 1000, 10, 1, 5,
            ByteArray(w * h * 2) { if (it % 2 == 1) 12 else 0 }, 0L, wideBits = 8)
        DarkFrameManager.setCurrent(dark)
        try {
            val corrected = DarkFrameManager.apply(f, dark.key)
            assertEquals(243, corrected.data[120 * w + 320].toInt() and 255)
            assertTrue(StarDetector().detect(corrected).single().saturated)
        } finally {
            DarkFrameManager.clearCurrent()
        }
    }

    @Test fun brightestTwelveClippedStarsCannotHideAnUnsaturatedStar() = exercise {
        val stars = List(12) { 60 + it * 40 to 1.6 } + (550 to 0.6)
        select(scene(raw8, *stars.toTypedArray()))
        assertEquals(550.0, engine.lockPosition()!![0], 0.1)
    }

    @Test fun startingWithoutALockSkipsClippedPrimaryAndSecondaries() = exercise(calibrated = true) {
        engine.startGuiding()
        feedUntil(scene(raw8, normal, clipped)) { engine.state in listOf(GuideState.GUIDING, GuideState.ERROR) }
        assertEquals(messages.toString(), GuideState.GUIDING, engine.state)
        assertEquals(250.0, engine.lockPosition()!![0], 0.1)
        assertEquals(1, engine.monitor!!.starsTotal)
    }

    @Test fun calibrationWithOnlyClippedStarsStopsBeforeMotion() = exercise {
        engine.startGuiding()
        feedUntil(scene(raw8, clipped)) { engine.state == GuideState.ERROR && messages.contains(Msg.AUTOSEL_SATURATED) }
        assertFalse(commands.any { it.contains(":MG", ignoreCase = true) })
    }

    @Test fun autoLockThatClipsBeforeGuidingDoesNotPullAnotherStarToOldReference() = exercise(calibrated = true) {
        select(scene(raw8, near))
        engine.startGuiding()
        feedUntil(scene(raw8, normal, clipped)) { engine.state in listOf(GuideState.ERROR, GuideState.GUIDING) }
        assertEquals(GuideState.ERROR, engine.state)
        assertTrue(messages.any { it.contains("已饱和") })
    }

    @Test fun explicitTapRemainsPossibleAfterFailedAutoSelection() = exercise {
        select(scene(raw8, clipped))
        assertNull(engine.lockPosition())
        assertTrue(engine.selectStarAt(320.0, 120.0))
        assertEquals(320.0, engine.lockPosition()!![0], 0.1)
        assertTrue(messages.last().contains("饱和"))
    }

    @Test fun transientClippingDoesNotBreakAnExistingTrack() {
        val t = MultiStarTracker()
        val star = Star(100.0, 100.0, 50.0, 180, 3.0, 4000.0)
        t.register(listOf(star), star.x, star.y, w, h)
        assertTrue(t.track(listOf(star.copy(peak = 255, saturated = true))).primaryFound)
        assertTrue(t.track(listOf(star)).primaryFound)
    }
}
