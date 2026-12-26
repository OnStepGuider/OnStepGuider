package com.beichen.guider.guide

import com.beichen.guider.camera.FrameGate
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Drive the production loop with a synthetic star. Verify the actual simulated mount commands. */
class GuidePulseTest {
    private val prefs = Prefs(GuideTestSettings()).apply {
        guideOutput = true
        settleMs = 0
        maxRaPulseMs = 90
        maxDecPulseMs = 90
        calibrationRecord = calibrationFingerprint() + ",0.01,0,0,0.01,750,25,25,25,0,10,10,0,0,1"
    }
    private val pulses = CopyOnWriteArrayList<String>()
    private val samples = CopyOnWriteArrayList<GuideSample>()
    private val messages = CopyOnWriteArrayList<String>()
    private val waits = CopyOnWriteArrayList<Pair<String, Long>>()
    private val command = Regex(":MG[ewns][0-9]+")
    private lateinit var engine: GuideEngine

    private var peak = 170

    private fun push(dx: Int, dy: Int) {
        val data = ByteArray(480 * 320) { 15 }
        for (y in -10..10) for (x in -10..10) {
            val signal = peak * exp(-(x*x + y*y) / 5.0)
            data[(160 + dy + y) * 480 + 240 + dx + x] = (15 + signal.roundToInt()).toByte()
        }
        FrameHub.resetPushThrottleForTest()
        FrameHub.push(data, 480, 320)
    }

    private suspend fun measure(dx: Int, dy: Int, count: Int) {
        val limit = samples.size + count
        while (samples.size < limit) {
            assertEquals(messages.toString(), GuideState.GUIDING, engine.state)
            push(dx, dy)
            delay(25)
        }
    }

    private var canRestart = true
    private fun runGuide(expected: GuideState = GuideState.GUIDING, test: suspend () -> Unit) = runBlocking {
        val job = Job()
        var sentNs = 0L
        val client = OnStepClient().apply {
            demoMode = true
            onIo = { msg ->
                command.find(msg)?.let {
                    sentNs = System.nanoTime()
                    pulses.add(it.value)
                }
            }
        }
        FrameHub.resetGateStateForTest()
        FrameHub.setFrameGate(object : FrameGate {
            override val label = "test"
            override fun stopCapture() = true
            override fun startCapture(): Boolean {
                if (pulses.isNotEmpty()) waits.add(pulses.last() to (System.nanoTime() - sentNs) / 1_000_000L)
                return canRestart
            }
        })
        engine = GuideEngine(client, CoroutineScope(job + Dispatchers.Default), prefs,
            onSample = { samples.add(it) }, onStars = { _, _ -> }, onMessage = { messages.add(it) }, onState = {})
        try {
            assertTrue(engine.restoreCalibration())
            engine.startGuiding()
            withTimeout(10_000) {
                while (engine.state != GuideState.GUIDING) {
                    assertNotEquals(messages.toString(), GuideState.ERROR, engine.state)
                    push(0, 0)
                    delay(25)
                }
                test()
                assertEquals(messages.toString(), expected, engine.state)
            }
        } finally {
            engine.stop()
            job.cancelAndJoin()
            FrameHub.resetGateStateForTest()
        }
    }

    @Test fun axisSwitchesBlockOnlyTheDisabledAxisAndKeepMeasuring() = runGuide {
        prefs.raAlgo = 0
        measure(3, 3, 3)
        assertTrue(pulses.isNotEmpty() && pulses.all { it[3] in "ns" })
        assertTrue(samples.last().raCorrPx < -2.9)
        assertEquals(0, samples.last().pulseRaMs)
        pulses.clear()
        prefs.decAlgo = 0
        prefs.raAlgo = 1
        measure(3, 3, 3)
        assertTrue(pulses.isNotEmpty() && pulses.all { it[3] in "ew" })
        assertTrue(samples.last().decCorrPx < -2.9)
        assertEquals(0, samples.last().pulseDecMs)
        pulses.clear()
        prefs.guideOutput = false
        measure(3, 3, 3)
        assertTrue(pulses.isEmpty())
        assertEquals(0, samples.last().pulseRaMs)
        assertEquals(0, samples.last().pulseDecMs)
    }

    @Test fun exposureChangeRebuildsTheMassBaseline() {
        prefs.massChangeDetect = true
        prefs.massChangePct = 25.0
        runGuide {
            measure(0, 0, 6)
            peak = 60
            prefs.exposureMs = 100
            measure(0, 0, 2)
            assertFalse(messages.toString(), messages.any { "星点质量突变" in it })
        }
    }

    @Test fun repeatedClippingWarnsWithoutStoppingEitherAxis() = runGuide {
        measure(3, 3, 7)
        for (axis in listOf("赤经", "赤纬")) {
            assertTrue(messages.toString(), Msg.maxPulseTooSmall(axis, 90) in messages)
            assertTrue(Msg.cantCorrectAtMax(axis, 8000).contains("8000"))
        }
        assertTrue(pulses.size >= 12)
        assertTrue(pulses.all { it.substring(4).toInt() <= 90 })
    }

    @Test fun localDitherWaitsForExposureTransitionBeforeMoving() = runGuide {
        val plan = engine.capturePlan(DitherOptions(enabled = true, every = 1), 2)
        plan.beforeNext(0)
        FrameHub.exposureChanged(FrameHub.frameGate!!, 40)
        coroutineScope {
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) { plan.beforeNext(1) }
            assertTrue(waiter.isActive)
            assertFalse(engine.settling.active)
            push(0, 0)
            delay(60)
            assertFalse(engine.settling.active)
            while (!engine.settling.active) { push(0, 0); delay(20) }
            waiter.cancelAndJoin()
        }
        assertFalse(engine.settling.active)
    }

    @Test fun cameraRestartFailureAbortsSettlingBeforeNextPhoto() = runGuide(GuideState.ERROR) {
        val plan = engine.capturePlan(DitherOptions(enabled = true, every = 1, amount = 1.0,
            pixels = 10.0, seconds = 1, timeout = 5), 2)
        canRestart = false
        coroutineScope {
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { runCatching { plan.beforeNext(1) } }
            while (!waiter.isCompleted) { push(4, 0); delay(25) }
            assertTrue(waiter.await().isFailure)
            assertTrue(pulses.isNotEmpty())
        }
        assertFalse(engine.settling.active)
    }

    @Test fun localDitherWaitsForRealGuideMeasurementsAndDoesNotStealTheServerListener() = runGuide {
        val events = CopyOnWriteArrayList<SettleEvent>()
        engine.settling.listener = { events.add(it) }
        val options = DitherOptions(enabled = true, every = 1, raOnly = true, amount = 1.0,
            pixels = 1.5, seconds = 1, timeout = 6)
        val plan = engine.capturePlan(options, 2)
        plan.beforeNext(0)
        coroutineScope {
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { plan.beforeNext(1) }
            assertTrue(engine.settling.active)
            assertFalse(waiter.isCompleted)
            assertThrows(IllegalStateException::class.java) { engine.dither(1.0, true, options.settle) }
            while (!waiter.isCompleted) { push(0, 0); delay(25) }
            waiter.await()
        }
        val moved = events.filterIsInstance<SettleEvent.Moved>().single()
        assertEquals(0.0, moved.move.dy, 1e-8)
        val done = events.filterIsInstance<SettleEvent.Done>().single()
        assertTrue(done.frames >= 2)
        assertNull(done.error)
    }

    @Test fun cancelledLocalWaitDoesNotShiftALaterFrameOrCancelARemoteRequest() = runGuide {
        val options = DitherOptions(enabled = true, every = 1)
        val plan = engine.capturePlan(options, 3)
        val old = engine.lockPosition()!!.clone()
        coroutineScope {
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) { plan.beforeNext(1) }
            assertTrue(engine.settling.active)
            waiter.cancelAndJoin()
        }
        assertFalse(engine.settling.active)
        measure(0, 0, 2)
        assertArrayEquals(old, engine.lockPosition(), 0.0)
        engine.dither(2.0, true, options.settle)
        assertTrue(runCatching { engine.capturePlan(options, 3).beforeNext(1) }.isFailure)
        assertTrue(engine.settling.active)
    }

    @Test fun ditherChangesTheActualLockAndSettlesOnNewFramesOnly() = runGuide {
        val events = CopyOnWriteArrayList<SettleEvent>()
        engine.settling.listener = { events.add(it) }
        val before = engine.lockPosition()!!.copyOf()
        val request = SettleRequest(9.0, 0.1, 5.0)
        engine.dither(8.0, true, request)
        assertThrows(IllegalStateException::class.java) { engine.dither(1.0, true, request) }
        measure(0, 0, 3)
        val move = events.filterIsInstance<SettleEvent.Moved>().single()
        val after = engine.lockPosition()!!
        assertEquals(before[0] + move.move.dx, after[0], 1e-6)
        assertNotEquals(before[0], after[0], 0.01)
        assertEquals(before[1], after[1], 1e-6)
        assertEquals(-move.move.dx, samples.last().raErrorPx, 0.01)
        assertTrue(pulses.all { it[3] in "ew" })
        assertNull(events.filterIsInstance<SettleEvent.Done>().single().error)
        prefs.guideOutput = false
        assertThrows(IllegalStateException::class.java) { engine.dither(1.0, true, request) }
    }

    @Test fun reversalWaitsForFullPulsePlusSettlingAndOnlyCompensatesOnce() = runGuide {
        prefs.decBacklashMs = 700
        prefs.settleMs = 45
        measure(0, 3, 3)
        measure(0, -3, 4)
        val reversal = waits.single { it.first == ":MGn790" }
        // Allow a few ms between the command call and the simulated onIo callback.
        assertTrue(waits.toString(), reversal.second >= 790 + 45 - 5)
        assertTrue(samples.any { it.pulseDecMs == 790 })
        assertEquals(":MGn90", pulses.last())
    }
}
