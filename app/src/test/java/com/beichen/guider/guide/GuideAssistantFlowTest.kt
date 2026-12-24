package com.beichen.guider.guide

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class GuideAssistantFlowTest {
    private class MemorySettings : ContextWrapper(null) {
        val values = mutableMapOf<String, Any>("pulse_rate_x" to 0.25f, "expo_ms" to 150,
            "guide_output" to false)
        private val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) {
                proxy, method, args ->
            if (method.name.startsWith("put")) values[args[0] as String] = args[1]
            if (method.name == "apply") null else proxy
        } as SharedPreferences.Editor
        private val storage = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) {
                _, method, args ->
            when (method.name) {
                "edit" -> editor
                "contains" -> values.containsKey(args[0])
                else -> values[args[0]] ?: args[1]
            }
        } as SharedPreferences
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int) = storage
    }

    private val messages = CopyOnWriteArrayList<String>()
    private val commands = CopyOnWriteArrayList<String>()
    private val settings = MemorySettings()
    private val prefs = Prefs(settings)
    private lateinit var engine: GuideEngine
    private var starX = 240

    private fun flow(test: suspend () -> Unit) = runBlocking {
        val client = OnStepClient().apply { demoMode = true; onLog = { commands.add(it) } }
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        engine = GuideEngine(client, scope, prefs, onSample = {}, onStars = { _, _ -> },
            onMessage = { messages.add(it) }, onState = {})
        FrameHub.resetGateStateForTest()
        prefs.calibrationRecord = prefs.calibrationFingerprint() + ",0,0.002,-0.002,0,750,25,25,25,0,10,10,0,0,1"
        assertTrue(engine.restoreCalibration())
        val camera = launch {
            while (isActive) {
                val data = ByteArray(480 * 320) { 15 }
                for (dy in -10..10) for (dx in -10..10) {
                    val signal = 170 * exp(-(dx * dx + dy * dy) / 5.0)
                    data[(160 + dy) * 480 + starX + dx] = (15 + signal.roundToInt()).toByte()
                }
                FrameHub.resetPushThrottleForTest()
                FrameHub.push(data, 480, 320)
                delay(35)
            }
        }
        try {
            withTimeout(7500) { test() }
            assertFalse(commands.any { it.contains(":MG", ignoreCase = true) })
        } finally {
            engine.stop()
            camera.cancelAndJoin()
            scope.coroutineContext[Job]!!.cancelAndJoin()
            FrameHub.resetGateStateForTest()
        }
    }

    private suspend fun awaitState(state: GuideState) {
        while (engine.state != state) {
            assertNotEquals(messages.toString(), GuideState.ERROR, engine.state)
            delay(10)
        }
    }

    @Test fun earlyFinishResumesOnVerifiedStarWithoutBlindMotion() = flow {
        engine.startGuiding()
        awaitState(GuideState.GUIDING)
        val done = CompletableDeferred<AssistantReport?>()
        engine.startAssistant(120) { done.complete(it) }
        awaitState(GuideState.ASSISTANT)
        while ((engine.assistantLive?.samples ?: 0) < 8) {
            assertEquals(messages.toString(), GuideState.ASSISTANT, engine.state)
            delay(20)
        }
        engine.finishAssistantSampling()
        val r = done.await()!!
        assertTrue(r.samples >= 8)
        assertFalse(r.usable)
        assertEquals("off", r.backlashState)
        awaitState(GuideState.GUIDING)
        assertEquals(240.0, engine.lockPosition()!![0], 0.1)
    }

    @Test fun abortDoesNotResumeOrDeliverAPartialReport() = flow {
        engine.startGuiding()
        awaitState(GuideState.GUIDING)
        val done = CompletableDeferred<AssistantReport?>()
        engine.startAssistant(120, true) { done.complete(it) }
        awaitState(GuideState.ASSISTANT)
        delay(450)
        engine.stop()
        delay(350)
        assertFalse(done.isCompleted)
        assertNull(engine.assistantLive)
        assertEquals(GuideState.IDLE, engine.state)
    }

    @Test fun assistantNeverResumesOnOtherStar() = flow {
        engine.startGuiding()
        awaitState(GuideState.GUIDING)
        val done = CompletableDeferred<AssistantReport?>()
        engine.startAssistant(120) { done.complete(it) }
        while (engine.assistantLive == null && !done.isCompleted) delay(25)
        starX = 305
        assertNull(done.await())
        assertEquals(GuideState.ERROR, engine.state)
    }

    @Test fun perAxisWritesOnlyTheSelectedAlgorithmParameter() {
        for (algo in 1..6) {
            val before = AlgoSpecs.of(algo).indices.map { AlgoSpecs.read(prefs, "RA", algo, it) }
            val index = AlgoSpecs.minMoveIndex(algo)!!
            AlgoSpecs.write(prefs, "RA", algo, index, 0.47)
            assertEquals(0.47, AlgoSpecs.minMove(prefs, "RA", algo), 0.0001)
            assertEquals(before[index], AlgoSpecs.minMove(prefs, "DEC", algo), 0.0001)
            for (i in before.indices) if (i != index) assertEquals(before[i], AlgoSpecs.read(prefs, "RA", algo, i), 0.0001)
        }
    }

    @Test fun monitorAndHistoryAreIsolatedFromGuidingAndOtherProfiles() {
        assertFalse(prefs.assistantEncodersFor("real_rig"))
        prefs.setAssistantEncoders("real_rig", true)
        assertTrue(prefs.assistantEncodersFor("real_rig"))
        assertFalse(prefs.assistantEncodersFor("demo_rig"))
        assertFalse(prefs.assistantEncodersFor("real_other"))
        assertTrue(prefs.polarMonitorEnabled)
        prefs.polarMonitorEnabled = false
        assertFalse(prefs.polarMonitorEnabled)
        assertFalse(prefs.guideOutput)
        prefs.saveAssistantHistory("demo_rig", "sample")
        prefs.saveAssistantHistory("real_rig", "real")
        assertEquals("real", prefs.assistantHistoryFor("real_rig"))
        assertEquals("sample", prefs.assistantHistoryFor("demo_rig"))
        assertEquals("", prefs.assistantHistoryFor("real_other"))
    }

    @Test fun lowpassSwitchOnlyChangesTheSelectedDecAlgorithm() {
        val star = Star(200.0, 140.0, 35.0, 160, 2.8, 400.0)
        val points = (0..120).map { DriftPoint(it.toDouble(), 0.0, it * 0.001, star) }
        val report = analyzeDrift(points, prefs.pixelScale, 1000, true, prefs.calibrationFingerprint(),
            setup = AssistantSetup(encoders = true, multiStar = prefs.useMultiStar))
        prefs.setAlgoParams("DEC", 4, "91.0|0.42")
        prefs.setAlgoParams("RA", 3, "77.0|0.34")
        prefs.decBacklashMs = 320
        prefs.demoMode = true
        assertFalse(AlgoSpecs.applyAssistantLowpass2(prefs, report))
        prefs.demoMode = false
        assertFalse(AlgoSpecs.applyAssistantLowpass2(prefs, report.copy(fingerprint = "stale")))
        prefs.decGuideMode = 2
        assertFalse(AlgoSpecs.applyAssistantLowpass2(prefs, report))
        prefs.decGuideMode = 0
        assertTrue(AlgoSpecs.applyAssistantLowpass2(prefs, report))
        assertEquals(3, prefs.decAlgo)
        assertEquals(80.0, AlgoSpecs.read(prefs, "DEC", 3, 0), 0.0)
        assertEquals(report.decMinMove, AlgoSpecs.minMove(prefs, "DEC", 3), 0.0)
        assertEquals("91.0|0.42", prefs.algoParams("DEC", 4))
        assertEquals("77.0|0.34", prefs.algoParams("RA", 3))
        assertEquals(320, prefs.decBacklashMs)
        assertFalse(AlgoSpecs.applyAssistantLowpass2(prefs, report))
    }

    @Test fun earlyFinishCannotStartPrematureBacklashPulses() = flow {
        val done = CompletableDeferred<AssistantReport?>()
        engine.startAssistant(120, true) { done.complete(it) }
        while ((engine.assistantLive?.samples ?: 0) < 8) delay(20)
        assertTrue(engine.assistantBacklashPending)
        engine.finishAssistantSampling()
        delay(400)
        assertEquals(GuideState.ASSISTANT, engine.state)
        assertFalse(done.isCompleted)
        engine.stop()
        assertFalse(engine.assistantBacklashPending)
    }
}
