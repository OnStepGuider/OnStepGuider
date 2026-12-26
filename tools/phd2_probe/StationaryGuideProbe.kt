package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.*
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.exp
import kotlin.math.roundToInt

/** Opt-in replay, not a pass/fail safety check. See docs/STAR_COMPARISON.md. */
class StationaryGuideProbe {
    @Test fun defaults() = probe(0)
    @Test fun control() = probe(100)

    private fun probe(limit: Int) = runBlocking {
        val commands = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<String>()
        val pulse = Regex(":MG[ewns][0-9]+")
        val client = OnStepClient().apply {
            demoMode = true
            onIo = { message -> pulse.find(message)?.let { commands.add(it.value) } }
        }
        val prefs = Prefs(GuideTestSettings()).apply {
            guideOutput = true
            starSaturation = StarSaturation(limit)
            decCompensation = false
            // Orthogonal axes, 0.002 pixels per millisecond on both.
            calibrationRecord = calibrationFingerprint() + ",0.002,0,0,0.002,750,25,25,25,0,10,10,0,0,1"
        }
        val job = Job()
        val engine = GuideEngine(client, CoroutineScope(job + Dispatchers.Default), prefs, onSample = {},
            onStars = { _, _ -> }, onMessage = {}, onState = {})
        FrameHub.resetGateStateForTest()
        val old = GuideDiagnostics.sink
        try {
            GuideDiagnostics.sink = { type, data -> events.add("$type\t$data") }
            check(engine.restoreCalibration())
            val w = 640
            val h = 480
            fun frame(a: Int): AstroFrameConverter.LumaResult {
                val bytes = ByteArray(w*h) { i ->
                    val x = i%w - 320.25
                    val y = i/w - 240.0
                    (10 + a * exp(-(x*x+y*y)/(2*3.25*3.25))).roundToInt().toByte()
                }
                return AstroFrameConverter.guideLuma(bytes, w, h, false, AstroFormat("RAW8",false))
            }
            val dim = frame(240)
            val bright = frame(241)
            suspend fun feed(f: AstroFrameConverter.LumaResult, done: () -> Boolean) = withTimeout(15000) {
                while (!done()) {
                    FrameHub.resetPushThrottleForTest()
                    FrameHub.push(f.luma, w, h, f.lsbScale, f.wide, f.wideBits)
                    delay(25)
                }
            }
            engine.startGuiding()
            feed(dim) { events.count { it.startsWith("correction\t") } >= 6 }
            check(commands.isEmpty()) { "Unexpected correction before brightness change" }
            // Keep the input stationary even if the simulated client gets a pulse.
            feed(bright) {
                val samples = events.filter { it.startsWith("guide\t") && it.contains("\tpeak=250\t") }
                samples.size >= 12 && (samples.last().contains("status=mass_rejected") ||
                    events.any { it.startsWith("correction\t" + samples.last().split('\t')[1] + "\t") })
            }
            engine.stopAndJoin()
            println("stationary limit=$limit baselineCommands=0 simulatedCommands=$commands")
            for (line in events) if (line.substringBefore('\t') in listOf("guide","correction","pulse","selection")) println(line)
            if (limit == 100) check(commands.isEmpty()) { "Non-stationary control group" }
        } finally {
            engine.stop()
            job.cancelAndJoin()
            GuideDiagnostics.sink = old
            FrameHub.resetGateStateForTest()
        }
    }
}
