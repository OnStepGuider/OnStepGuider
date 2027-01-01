package com.beichen.guider.focus

import com.beichen.guider.onstep.FocusUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

/** 电机只接收写指令。模拟相机看到的实际焦点是测试夹具的私有状态。 */
class FocusRunTest {
    private class Rig(val unit: FocusUnit = FocusUnit.STEPS) {
        var online = true
        var blocked = false
        var reject = ""
        var actual = 1000
        val writes = mutableListOf<String>()
        val photos = mutableListOf<Int>()
        var last = FocusProgress()
        var afterWrite: suspend (String) -> Unit = {}
        fun run(wait: Long = 0) = FocusRun(
            write = {
                check(online)
                writes += it
                if (it != ":FQ") {
                    assertTrue("意外命令 $it", it.startsWith(if (unit == FocusUnit.STEPS) ":Fr" else ":FR"))
                    if (!blocked && it != reject) actual += it.drop(3).toInt()
                }
                afterWrite(it)
                it != reject
            },
            connected = { online },
            update = { last = it },
            stepWaitMs = wait,
            settleMs = 0,
            unit = unit,
        )
        fun stars() = FocusReading(hypot(1.5, (actual - 1025) / 55.0), 18)
        fun scene() = FocusReading(60 / hypot(1.0, (actual - 973) / 80.0), 0, FocusSubject.OBJECT)
        suspend fun scan(
            step: Int = 50, probe: Boolean = false, subject: FocusSubject = FocusSubject.STARS,
            measure: suspend () -> FocusReading = { if (subject == FocusSubject.STARS) stars() else scene() },
        ) {
            run().scan(step, probe, subject) {
                if (writes.isNotEmpty()) assertEquals(":FQ", writes.last())
                photos += actual
                measure()
            }
        }
    }

    @Test fun fineCommandsAreRelativeEvenWhenAbsoluteCoordinatesAreUnavailable() = runBlocking {
        for (delta in listOf(-100, -1, 1, 100)) {
            val rig = Rig()
            rig.run().adjust(delta)
            assertFalse(rig.last.message, rig.last.failure)
            assertEquals(listOf(":Fr$delta"), rig.writes)
            assertEquals(1000 + delta, rig.actual)
        }
    }

    @Test fun explicitMicronsUsesUppercaseForFineScanAndBacklashApproach() = runBlocking {
        val rig = Rig(FocusUnit.MICRONS)
        rig.run().adjust(5)
        assertEquals("已发细调 +5 μm", rig.last.message)
        rig.run().adjust(-5)
        assertEquals(listOf(":FR5", ":FR-5"), rig.writes)
        rig.writes.clear()
        rig.scan()
        assertFalse(rig.last.message, rig.last.failure)
        val deltas = listOf(-150, 50, 50, 50, 50, 50, 50, -175, 50)
        assertEquals(deltas.flatMap { listOf(":FR$it", ":FQ") }, rig.writes)
        assertEquals(1025, rig.actual)
    }

    @Test fun failedRelativeWriteNeverRetriesInTheOtherUnit() = runBlocking {
        for ((unit, command) in listOf(FocusUnit.STEPS to ":Fr1", FocusUnit.MICRONS to ":FR1")) {
            val rig = Rig(unit)
            rig.reject = command
            rig.run().adjust(1)
            assertTrue(rig.last.failure)
            assertEquals(listOf(command, ":FQ"), rig.writes)
        }
    }

    @Test fun probeOnlyWorksEvenWithoutAMountAndNeverMoves() = runBlocking {
        val rig = Rig()
        rig.online = false
        rig.scan(probe = true)
        assertTrue(rig.last.message.startsWith("试拍成功"))
        assertTrue(rig.writes.isEmpty())
        assertEquals(listOf(1000), rig.photos)
        rig.scan()
        assertTrue(rig.last.failure)
        assertEquals(1, rig.photos.size)
        assertTrue(rig.writes.isEmpty())
    }

    @Test fun samplesWithTheMotorStoppedAndApproachesFromTheSameSide() = runBlocking {
        val rig = Rig()
        rig.scan()
        assertFalse(rig.last.message, rig.last.failure)
        assertEquals(listOf(1000, 850, 900, 950, 1000, 1050, 1100, 1150, 1025), rig.photos)
        assertEquals((-150..150 step 50).toList(), rig.last.samples.map { it.position })
        assertEquals(25, rig.last.fit?.target)
        val deltas = listOf(-150, 50, 50, 50, 50, 50, 50, -175, 50)
        assertEquals(deltas.flatMap { listOf(":Fr$it", ":FQ") }, rig.writes)
        assertEquals(1025, rig.actual)
    }

    @Test fun lostCameraBetweenPreloadAndFinalApproachPreventsFurtherMoves() = runBlocking {
        val rig = Rig()
        var cameraReady = true
        rig.afterWrite = { if (it == ":Fr-175") cameraReady = false }
        rig.run().scan(50, false, checkCamera = { check(cameraReady) { "相机断开" } }) {
            rig.photos += rig.actual
            rig.stars()
        }
        assertTrue(rig.last.failure)
        assertTrue(rig.last.message.contains("相机断开"))
        assertEquals(8, rig.photos.size)
        assertEquals(":Fr-175", rig.writes.last { it.startsWith(":Fr") })
        assertEquals(":FQ", rig.writes.last())
    }

    @Test fun arbitraryOriginAndFocuserScaleDoNotAffectImageFeedback() = runBlocking {
        val rig = Rig()
        rig.actual = 15260
        rig.afterWrite = { if (it.startsWith(":Fr")) rig.actual += it.drop(3).toInt() }
        rig.scan { FocusReading(hypot(1.5, (rig.actual - 15180) / 100.0), 10) }
        assertFalse(rig.last.message, rig.last.failure)
        assertEquals(-40, rig.last.fit?.target)
        assertEquals(15180, rig.actual)
    }

    @Test fun objectFocusFindsThePeakAndRejectsWeakerVerificationOrMixedFrames() = runBlocking {
        for (mode in listOf("ok", "worse", "mixed", "blank")) {
            val rig = Rig()
            rig.scan(subject = FocusSubject.OBJECT) {
                when {
                    mode == "worse" && rig.photos.size == 9 -> rig.scene().copy(value = 30.0)
                    mode == "mixed" && rig.photos.size == 4 -> rig.stars()
                    mode == "blank" -> error("目标缺少纹理")
                    else -> rig.scene()
                }
            }
            assertEquals(mode != "ok", rig.last.failure)
            when (mode) {
                "ok" -> {
                    assertTrue(rig.last.message.contains("清晰度"))
                    assertTrue(rig.actual in 968..978)
                    assertEquals(9, rig.photos.size)
                }
                "blank" -> assertTrue(rig.writes.isEmpty())
                else -> assertEquals(":FQ", rig.writes.last())
            }
        }
    }

    @Test fun invalidStepAndFineInputCannotMove() = runBlocking {
        val rig = Rig()
        for (step in listOf(-1, 0, 4, 201, Int.MAX_VALUE)) {
            rig.scan(step)
            assertTrue(rig.last.failure)
        }
        for (delta in listOf(0, 101, Int.MIN_VALUE)) {
            rig.run().adjust(delta)
            assertTrue(rig.last.failure)
        }
        assertTrue(rig.writes.isEmpty())
        assertTrue(rig.photos.isEmpty())
    }

    @Test fun insufficientStarsAtProbeDoNotTriggerTravel() = runBlocking {
        val rig = Rig()
        rig.scan { rig.stars().copy(stars = 2) }
        assertTrue(rig.last.failure)
        assertEquals(listOf(1000), rig.photos)
        assertTrue(rig.writes.isEmpty())
    }

    @Test fun unresponsiveFocuserCannotProduceFalseSuccess() = runBlocking {
        val rig = Rig()
        rig.blocked = true
        rig.scan()
        assertTrue(rig.last.failure)
        assertNull(rig.last.fit)
        assertEquals(1000, rig.actual)
        assertEquals(8, rig.photos.size)
        assertEquals(":FQ", rig.writes.last())
    }

    @Test fun oneSidedCurveStopsWithoutBlindReturn() = runBlocking {
        val rig = Rig()
        rig.scan { FocusReading(rig.actual / 500.0, 5) }
        assertTrue(rig.last.failure)
        assertNull(rig.last.fit)
        assertEquals(1150, rig.actual)
        assertEquals(7, rig.writes.count { it.startsWith(":Fr") })
    }

    @Test fun badFrameOrCameraFailureStopsAtOnce() = runBlocking {
        for (mode in listOf("stars", "hfr", "camera")) {
            val rig = Rig()
            rig.scan {
                if (rig.actual != 900) rig.stars() else when (mode) {
                    "stars" -> rig.stars().copy(stars = 2)
                    "hfr" -> rig.stars().copy(value = Double.NaN)
                    else -> error("取图失败")
                }
            }
            assertTrue(rig.last.failure)
            assertEquals(listOf(1000, 850, 900), rig.photos)
            assertEquals(900, rig.actual)
            assertEquals(":FQ", rig.writes.last())
        }
    }

    @Test fun verificationMustPassBothStartingAndBestFrame() = runBlocking {
        for (sharperStart in listOf(false, true)) {
            val rig = Rig()
            rig.scan {
                when {
                    sharperStart && rig.photos.size == 1 -> rig.stars().copy(value = 1.2)
                    !sharperStart && rig.photos.size == 9 -> rig.stars().copy(value = 2.1)
                    else -> rig.stars()
                }
            }
            assertTrue(rig.last.failure)
            assertTrue(rig.last.message.contains("复拍未通过"))
            assertEquals(9, rig.photos.size)
            assertEquals(1025, rig.actual)
        }
    }

    @Test fun disconnectDuringExposureStopsBeforeAnyFurtherCommand() = runBlocking {
        val rig = Rig()
        rig.scan {
            if (rig.actual == 850) rig.online = false
            rig.stars()
        }
        assertTrue(rig.last.failure)
        assertEquals(listOf(":Fr-150", ":FQ"), rig.writes)
        assertTrue(rig.last.message.contains("未送达"))
    }

    @Test fun cancellingDuringExposureStopsWithoutCompensating() = runBlocking {
        val rig = Rig()
        val exposing = CompletableDeferred<Unit>()
        val job = launch {
            rig.scan {
                if (rig.actual == 850) {
                    exposing.complete(Unit)
                    awaitCancellation()
                }
                rig.stars()
            }
        }
        withTimeout(2000) { exposing.await() }
        job.cancelAndJoin()
        assertEquals(listOf(":Fr-150", ":FQ", ":FQ"), rig.writes)
        assertTrue(rig.last.message, rig.last.message.contains("取消"))
    }

    @Test fun cancellingDuringMotionStopsBeforeCapture() = runBlocking {
        val rig = Rig()
        val moving = CompletableDeferred<Unit>()
        rig.afterWrite = { moving.complete(Unit) }
        val job = launch {
            rig.run(1000).scan(50, false) { rig.photos += rig.actual; rig.stars() }
        }
        withTimeout(2000) { moving.await() }
        job.cancelAndJoin()
        assertEquals(listOf(":Fr-150", ":FQ"), rig.writes)
        assertEquals(listOf(1000), rig.photos)
    }

    @Test fun releaseDoesNotDropStopWhenTheSerialPortIsBusy() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val queue = CompletableDeferred<Unit>()
        val warning = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        var last = FocusProgress()
        val run = FocusRun(write = { cmd ->
            if (cmd == ":FQ") queue.await()
            sent += cmd
            started.complete(Unit)
            true
        }, connected = { true }, update = {
            last = it
            if (it.failure) warning.complete(Unit)
        })
        val hold = launch { run.hold(true) }
        try {
            withTimeout(2000) { started.await() }
            hold.cancel()
            withTimeout(3000) { warning.await() }
            assertEquals(listOf(":F+"), sent)
        } finally {
            queue.complete(Unit)
            hold.cancelAndJoin()
        }
        assertEquals(listOf(":F+", ":FQ"), sent)
        assertFalse(last.failure)
        assertEquals("已发停止指令", last.message)
    }

    @Test fun failedWriteOrStopCannotAdvanceToNextFrame() = runBlocking {
        for (command in listOf(":Fr-150", ":FQ")) {
            val rig = Rig()
            rig.reject = command
            rig.scan()
            assertTrue(rig.last.failure)
            assertEquals(listOf(1000), rig.photos)
            assertEquals(":FQ", rig.writes.last())
            if (command == ":FQ") assertTrue(rig.last.message.contains("未送达"))
        }
    }
}
