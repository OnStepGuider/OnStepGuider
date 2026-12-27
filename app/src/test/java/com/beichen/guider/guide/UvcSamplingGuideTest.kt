package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** 合成 UVC 原始帧，走真实倍率测量、校准恢复、跟踪、导星算法和模拟赤道仪命令。 */
class UvcSamplingGuideTest {
    private val low = UvcMode("usb-A", 320, 240)
    private val high = UvcMode("usb-A", 640, 480)
    private val prefs = Prefs(GuideTestSettings()).apply {
        guideOutput = true
        raAlgo = 1
        decAlgo = 0
        settleMs = 0
        maxRaPulseMs = 90
    }
    private val samples = CopyOnWriteArrayList<GuideSample>()
    private val pulses = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<String>()
    private val messages = CopyOnWriteArrayList<String>()
    private lateinit var engine: GuideEngine

    private fun calibration(mode: UvcMode) = prefs.calibrationFingerprint() +
        ",0.01,0,0,0.01,750,25,25,25,0,10,10,0,0,1,3.0,${mode.calibrationKey}"

    private fun ready(mode: UvcMode) = engine.onUvcModeReady("port-1", mode.source, mode.width, mode.height)

    private fun push(mode: UvcMode, shift: Int = 0): Long {
        val scale = if (mode == low) 1 else 2
        val data = ByteArray(mode.width * mode.height) { 15 }
        for ((x, y) in listOf(0 to 0, -64 to 31, -49 to -39, 54 to 46, 68 to -22)) {
            val cx = mode.width / 2 + x * scale + shift
            val cy = mode.height / 2 + y * scale
            val radius = 7 * scale
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val signal = 149 * exp(-(dx * dx + dy * dy) / (3.5 * scale * scale))
                data[(cy + dy) * mode.width + cx + dx] = (15 + signal.roundToInt()).toByte()
            }
        }
        // 每次用新输入的首帧，绕开实际视频帧率限流，保留预处理、发布和帧序号。
        val previous = FrameHub.latest?.seq ?: 0L
        FrameHub.UvcInput(Executor { it.run() }, mode.source).push(data, mode.width, mode.height) { true }
        return checkNotNull(FrameHub.latest).seq.also { assertTrue("未发布新的 UVC 帧", it > previous) }
    }

    private fun exercise(test: suspend () -> Unit) = runBlocking {
        val job = Job()
        val client = OnStepClient().apply {
            demoMode = true
            val pulse = Regex(":MG[ewns][0-9]+")
            onIo = { line -> pulse.find(line)?.let { pulses.add(it.value) } }
        }
        engine = GuideEngine(client, CoroutineScope(job + Dispatchers.Default), prefs,
            onSample = { samples.add(it) }, onStars = { _, _ -> }, onMessage = { messages.add(it) }, onState = {})
        val previous = GuideDiagnostics.sink
        GuideDiagnostics.sink = { event, fields -> events.add("$event\t$fields") }
        FrameHub.resetGateStateForTest()
        try {
            withTimeout(10_000) { test() }
        } finally {
            engine.stop()
            engine.detachUvc()
            job.cancelAndJoin()
            GuideDiagnostics.sink = previous
            FrameHub.resetGateStateForTest()
        }
    }

    @Test fun taggedCalibrationWaitsForActualSourceAndMode() = exercise {
        for (other in listOf(low, high.copy(source = "usb-B"))) {
            prefs.calibrationRecord = calibration(high)
            assertFalse(engine.restoreCalibration())
            ready(other)
            assertFalse(engine.calibrated)
            assertFalse(engine.restoreCalibration())
            assertTrue(prefs.calibrationRecord.isEmpty())
            engine.detachUvc()
        }
        prefs.calibrationRecord = calibration(high)
        assertFalse(engine.restoreCalibration())
        ready(high)
        assertTrue(engine.calibrated)
        assertArrayEquals(doubleArrayOf(0.01, 0.01), engine.axisRates(), 1e-9)
    }

    @Test fun measuredDoubleSamplingScalesErrorsAndDefersTheLargeCorrectionUntilConfirmed() = exercise {
        prefs.calibrationRecord = calibration(low)
        ready(low)
        assertTrue(engine.calibrated)
        assertTrue(engine.uvcSampling.setAnchor(low, 6.0))
        push(low)
        engine.uvcSampling.beforeChange(FrameHub.latestUvcForSampling(), "port-1")
        ready(high)
        assertFalse("原画幅的校准不能沿用", engine.calibrated)
        assertTrue(prefs.calibrationRecord.isEmpty())
        while (engine.uvcSampling.scale()?.matched != true) {
            push(high)
            delay(70)
        }
        engine.uvcSampling.awaitMeasurement()
        assertEquals(30, engine.verifiedSearchLimit())
        assertEquals(15, prefs.searchRegionPx)
        prefs.calibrationRecord = calibration(high)
        assertTrue(engine.restoreCalibration())
        engine.startGuiding()
        while (engine.state != GuideState.GUIDING) {
            assertNotEquals(messages.toString(), GuideState.ERROR, engine.state)
            push(high)
            delay(30)
        }
        val lock = checkNotNull(engine.lockPosition()).copyOf()
        assertEquals(320.0, lock[0], 0.1)
        assertTrue(engine.monitor!!.starsTotal >= 3)

        push(high, 1)
        while (samples.none { it.errX > 0.9 }) delay(5)
        val onePixel = samples.last()
        assertEquals(1.0, onePixel.errX, 0.05)
        assertEquals(3.0, onePixel.arcsecPerPixel, 0.01)
        assertEquals(3.0, onePixel.errArcsec, 0.1)
        assertTrue(onePixel.uvc)
        assertFalse(onePixel.estimatedScale)
        assertEquals(onePixel.raErrorPx * 3, onePixel.plotRa, 0.02)
        assertEquals(onePixel.decErrorPx * 3, onePixel.plotDec, 0.02)
        assertTrue("开启输出后应有真实的模拟导星指令", pulses.isNotEmpty())

        val before = pulses.size
        val count = samples.size
        val jump = push(high, 21) // 相对上一帧平移 20 px，超出常规 15 px 窄窗。
        while (engine.monitor?.frameSeq != jump) delay(5)
        assertEquals(messages.toString(), GuideState.GUIDING, engine.state)
        assertTrue(events.any { it.startsWith("guide\tseq=$jump\t") && "groupVerified=true" in it })
        assertEquals(341.0, engine.monitor!!.rows.single { it.primary }.x, 0.1)
        assertArrayEquals(lock, engine.lockPosition()!!, 0.01)

        val confirm = push(high, 21)
        while (samples.size <= count) delay(5)
        assertFalse(events.any { it.startsWith("pulse\tseq=$jump\t") || it.startsWith("correction\tseq=$jump\t") })
        assertTrue(events.any { it.startsWith("pulse\tseq=$confirm\t") })
        assertEquals(before + 1, pulses.size)
        assertEquals(21.0, samples.last().errX, 0.05)
        assertEquals(63.0, samples.last().errArcsec, 0.2)
        assertArrayEquals(lock, engine.lockPosition()!!, 0.01)
    }
}
