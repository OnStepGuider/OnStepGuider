package com.beichen.guider.guide

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.math.exp
import kotlin.math.roundToInt

/** 用真实导星循环和合成相机帧复现丢星。两个目标相距 180px，超出原星的 120px 回捕范围。 */
class GuideReselectTest {
    private val a = 240
    private val b = 420
    private val samples = CopyOnWriteArrayList<GuideSample>()
    private lateinit var engine: GuideEngine
    private var uvcSource: String? = null

    // 只提供测试所需的 Android 偏好读取，使用已保存的正交校准，不连接硬件。
    private class Settings(stopAt: Int) : ContextWrapper(null) {
        var record = ""
        private val storage = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when {
                method.name == "contains" -> false
                args[0] == "calib_record" -> record
                args[0] == "guide_output" -> false
                args[0] == "expo_ms" -> 150
                args[0] == "lost_stop_frames" -> stopAt
                else -> args[1]
            }
        } as SharedPreferences
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int) = storage
    }

    private fun push(vararg centers: Int, saturated: Boolean = false, amplitude: Int = 170): Long {
        val data = ByteArray(480 * 320) { 15 }
        for (x in centers) for (dy in -10..10) for (dx in -10..10) {
            val signal = (if (saturated) 450 else amplitude) * exp(-(dx * dx + dy * dy) / 5.0)
            data[(160 + dy) * 480 + x + dx] = (15 + signal.roundToInt()).coerceAtMost(255).toByte()
        }
        FrameHub.resetPushThrottleForTest()
        val source = uvcSource
        if (source == null) FrameHub.push(data, 480, 320)
        else {
            // 每次取新流的首帧，绕开平均器的真实时间节流，保留 UVC 来源和预处理。
            FrameHub.UvcInput(Executor { it.run() }, source).push(data, 480, 320) { true }
        }
        return FrameHub.latest!!.seq
    }

    private suspend fun frame(vararg centers: Int, saturated: Boolean = false, amplitude: Int = 170) {
        val seq = push(*centers, saturated = saturated, amplitude = amplitude)
        while (engine.state != GuideState.IDLE && engine.monitor?.frameSeq != seq) delay(5)
    }

    private fun guiding(stopAt: Int = 0, secondary: Int = b, uvcField: IntArray? = null,
                        test: suspend () -> Unit) = runBlocking {
        val settings = Settings(stopAt)
        val prefs = Prefs(settings)
        settings.record = prefs.calibrationFingerprint() + ",0.002,0,0,0.002,750,25,25,25,0,10,10,0,0,1"
        val job = Job()
        engine = GuideEngine(
            OnStepClient(), CoroutineScope(job + Dispatchers.Default), prefs,
            onSample = { samples.add(it) }, onStars = { _, _ -> }, onMessage = {}, onState = {},
        )
        FrameHub.resetGateStateForTest()
        if (uvcField != null) uvcSource = "uvc-A"
        try {
            assertTrue(engine.restoreCalibration())
            engine.startGuiding()
            withTimeout(5000) {
                while (engine.state != GuideState.GUIDING) {
                    if (uvcField == null) push(a, secondary) else push(*uvcField)
                    delay(30)
                }
                if (uvcField == null) {
                    frame(secondary)
                    assertEquals(GuideState.STAR_LOST, engine.state)
                    assertTrue(engine.starLost)
                } else assertLocked(a)
                test()
            }
        } finally {
            engine.stop()
            job.cancelAndJoin()
            FrameHub.resetGateStateForTest()
        }
    }

    private fun assertLocked(x: Int) {
        assertEquals(GuideState.GUIDING, engine.state)
        assertFalse(engine.starLost)
        assertTrue(engine.calibrated)
        assertEquals(x.toDouble(), engine.lockPosition()!![0], 0.1)
        assertEquals(x.toDouble(), engine.monitor!!.rows.single { it.primary }.x, 0.1)
    }

    @Test fun tapReplacesLostPrimaryAndRebasesWithoutCorrectingTheJump() = guiding() {
        val before = samples.size
        assertTrue(engine.selectStarAt(b - 6.0, 160.0))
        assertEquals(GuideState.STAR_LOST, engine.state)
        frame(a, b, b - 50)
        assertLocked(b)
        assertEquals(2, engine.monitor!!.starsTotal)
        assertEquals(before, samples.size)
        assertFalse(engine.selectStarAt(a.toDouble(), 160.0))
        frame(a, b, b - 50)
        while (samples.size == before) delay(5)
        assertEquals(0, samples.last().pulseRaMs)
        assertEquals(0, samples.last().pulseDecMs)
        assertEquals(0.0, samples.last().errArcsec, 0.01)
    }

    @Test fun autoSelectUsesFreshFrameAndResumesOnNewStar() = guiding() {
        engine.autoSelectStar()
        frame(b)
        assertLocked(b)
        frame(b)
        assertLocked(b)
    }

    @Test fun saturatedReselectAndWideRecoveryWaitForUsableOriginal() = guiding() {
        engine.autoSelectStar()
        frame(b, saturated = true)
        assertTrue(engine.starLost)
        assertNull(engine.monitor!!.primaryPeak)
        assertFalse(engine.monitor!!.primarySaturated)
        frame(a, saturated = true) // 第三帧，常规窗口和扩大搜索均不能重新锁定饱和星
        assertTrue(engine.starLost)
        assertEquals(a.toDouble(), engine.lockPosition()!![0], 0.1)
        frame(a)
        assertLocked(a)
        assertEquals(StarPeak(185, 255), engine.monitor!!.primaryPeak)
    }

    @Test fun missingCandidateDoesNotDestroyOriginalOrDisableRecovery() = guiding() {
        assertTrue(engine.selectStarAt(b.toDouble(), 160.0))
        frame()
        assertTrue(engine.starLost)
        engine.autoSelectStar()
        frame()
        assertTrue(engine.starLost)
        frame(a, b)
        assertLocked(a)
    }

    @Test fun originalStillReacquiredInWideSearchWithoutUserInput() = guiding() {
        frame(a + 70)
        assertTrue(engine.starLost)
        frame(a + 70)
        assertLocked(a + 70)
    }

    @Test fun wideRecoveryRejectsAnUnrelatedFaintStar() = guiding() {
        repeat(2) { frame(a + 70, amplitude = 36) }
        assertTrue("a distant faint star must not replace the guide star", engine.starLost)
        frame(a)
        assertLocked(a)
    }

    @Test fun wideRecoveryDoesNotGuessBetweenEquallyLikelyStars() = guiding() {
        repeat(2) { frame(a - 70, a + 70) }
        assertTrue("ambiguous wide match must wait", engine.starLost)
        repeat(3) { frame(a + 70) }
        assertLocked(a + 70)
    }

    @Test fun wideRecoveryRebuildsReferencesWithoutCorrectingTheJump() = guiding() {
        val before = samples.size
        repeat(2) { frame(a + 70, a + 120) }
        assertLocked(a + 70)
        assertEquals(before, samples.size)
        assertEquals(2, engine.monitor!!.starsTotal)
        frame(a + 70, a + 120)
        while (samples.size == before) delay(5)
        assertEquals(0.0, samples.last().errArcsec, 0.01)
    }

    @Test fun visibleSecondaryCannotStealOrMaskTheReturningPrimary() = guiding(secondary = a + 55) {
        repeat(2) { frame(a + 55) }
        assertTrue(engine.starLost)
        repeat(3) { frame(a - 70, a + 55) }
        assertLocked(a - 70)
    }

    @Test fun lastTapWinsAndStopDiscardsPendingTap() = guiding() {
        engine.selectStarAt(b.toDouble(), 160.0)
        engine.selectStarAt(60.0, 160.0)
        frame(b, 60)
        assertLocked(60)
        frame(b)
        assertTrue(engine.selectStarAt(b.toDouble(), 160.0))
        engine.stop()
        push(b)
        assertEquals(GuideState.IDLE, engine.state)
        assertEquals(60.0, engine.lockPosition()!![0], 0.1)
    }

    @Test fun lossLimitReturnsToIdleInsteadOfWaitingForANonexistentLoop() = guiding(stopAt = 3) {
        frame()
        frame()
        while (engine.state == GuideState.STAR_LOST) delay(5)
        assertEquals(GuideState.IDLE, engine.state)
        assertFalse(engine.starLost)
    }

    @Test fun uvcRestartRebasesEvenWhenTheFieldIsStillInsideTheNarrowWindow() =
        guiding(uvcField = intArrayOf(a, a - 90, a + 120)) {
            val before = samples.size
            engine.onUvcStreamInterrupted()
            frame(a + 8, a - 82, a + 128)
            assertLocked(a + 8)
            assertEquals(before, samples.size)
            frame(a + 8, a - 82, a + 128)
            while (samples.size == before) delay(5)
            assertEquals(0.0, samples.last().errArcsec, 0.01)
        }

    @Test fun uvcRestartRejectsLookalikeUntilOriginalFieldIsVerifiedInWideSearch() =
        guiding(uvcField = intArrayOf(a, a - 90, a + 120)) {
            val before = samples.size
            engine.onUvcStreamInterrupted()
            repeat(2) {
                frame(a + 2, a + 45, a - 45, a + 165)
                assertTrue(engine.starLost)
                assertEquals(3, engine.monitor!!.starsTotal)
                assertEquals(0, engine.monitor!!.starsUsed)
                assertEquals(a.toDouble(), engine.lockPosition()!![0], 0.1)
            }
            frame(a + 2, a + 45, a - 45, a + 165)
            assertLocked(a + 45)
            assertEquals(before, samples.size)
        }

    @Test fun uvcRestartInSparseFieldDoesNotGuessAtADistantStarAndStillAcceptsTap() =
        guiding(uvcField = intArrayOf(a)) {
            engine.onUvcStreamInterrupted()
            repeat(3) { frame(a + 60) }
            assertTrue(engine.starLost)
            assertTrue(engine.selectStarAt(a + 60.0, 160.0))
            frame(a + 60)
            assertLocked(a + 60)
        }

    @Test fun unrelatedUvcSourceDoesNotInheritALockEvenWithIdenticalStars() =
        guiding(uvcField = intArrayOf(a, a - 90, a + 120)) {
            engine.onUvcStreamInterrupted()
            uvcSource = "uvc-B"
            frame(a, a - 90, a + 120)
            assertEquals(GuideState.IDLE, engine.state)
            assertNull(engine.lockPosition())
        }

    @Test fun missingReferenceStopsAndReportsTheCauseInsteadOfSearchingAnEmptyTable() = guiding() {
        val events = CopyOnWriteArrayList<String>()
        val previous = GuideDiagnostics.sink
        GuideDiagnostics.sink = { event, fields -> if (event == "guide") events.add(fields) }
        try {
            engine.clearStars()
            frame(a, a - 90, a + 120)
            assertEquals(GuideState.IDLE, engine.state)
            assertTrue(events.any { "reason=missing_reference" in it && "total=0" in it })
            assertFalse(events.any { "outside_window" in it })
        } finally {
            GuideDiagnostics.sink = previous
        }
    }

    @Test fun uvcNotificationDoesNotChangeOrdinarySparseRecoveryForOtherSources() = guiding() {
        engine.onUvcStreamInterrupted()
        repeat(2) { frame(a + 70) }
        assertLocked(a + 70)
    }
}
