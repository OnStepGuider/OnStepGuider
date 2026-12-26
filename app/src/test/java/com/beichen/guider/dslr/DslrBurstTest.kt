package com.beichen.guider.dslr

import com.beichen.guider.dslr.DslrBurst.Step
import com.beichen.guider.guide.CaptureDither
import com.beichen.guider.guide.DitherOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DslrBurstTest {
    private fun DslrBurst.received(shot: DslrShot) = record(shot, active = true, connected = true)

    @Test fun lastShotFailureDoesNotCompleteBurst() {
        val burst = DslrBurst(2)
        assertEquals(Step.NEXT, burst.received(DslrShot.SUCCESS))
        assertEquals(Step.FAILED, burst.received(DslrShot.from(ok = false)))
        assertEquals(1, burst.taken)
    }

    @Test fun firstFailureStopsUnlimitedBurst() {
        val burst = DslrBurst(0)
        assertEquals(Step.FAILED, burst.received(DslrShot.FAILED))
        assertEquals(0, burst.taken)
    }

    @Test fun failedPhoneWriteDoesNotCountShutterSuccess() {
        val burst = DslrBurst(1)
        assertEquals(Step.FAILED, burst.received(DslrShot.phone(currentFrame = true, saved = false)))
        assertEquals(0, burst.taken)
    }

    @Test fun fallbackDownloadCannotProveNewFrame() {
        val burst = DslrBurst(1)
        assertEquals(Step.FAILED, burst.received(DslrShot.phone(currentFrame = false, saved = true)))
        assertEquals(0, burst.taken)
    }

    @Test fun onlyRequestedNumberOfSuccessfulShotsCompletes() {
        val burst = DslrBurst(2)
        assertEquals(Step.NEXT, burst.received(DslrShot.from(ok = true)))
        assertEquals(Step.COMPLETE, burst.received(DslrShot.phone(currentFrame = true, saved = true)))
        assertEquals(2, burst.taken)
    }

    @Test fun unlimitedNeverCompletesOnSuccess() {
        val burst = DslrBurst(0)
        repeat(100) { assertEquals(Step.NEXT, burst.received(DslrShot.SUCCESS)) }
        assertEquals(100, burst.taken)
    }

    @Test fun stopOrDisconnectWinsEvenIfLastShutterReturnsOk() {
        for (shot in DslrShot.entries) {
            val cancelled = DslrBurst(1)
            assertEquals(Step.STOPPED, cancelled.record(shot, active = false, connected = true))
            assertEquals(0, cancelled.taken)
            val disconnected = DslrBurst(1)
            assertEquals(Step.STOPPED, disconnected.record(shot, active = true, connected = false))
            assertEquals(0, disconnected.taken)
        }
    }

    @Test fun ditherStartsOnlyAfterSuccessfulExposureAndIntervalAndNeverAfterLastShot() = runBlocking {
        val log = mutableListOf<String>()
        val burst = DslrBurst(4)
        val plan = CaptureDither(DitherOptions(enabled = true, every = 2), 4, {}, { log += "dither" })
        val result = burst.run(connected = { true }, beforeNext = {
            log += "check$it"
            plan.beforeNext(it)
        }, shoot = {
            assertEquals(it == 2, plan.due(it))
            log += "shot$it"
            DslrShot.SUCCESS
        }, interval = { log += "gap" })
        assertEquals(DslrShot.SUCCESS, result)
        assertEquals(listOf("check0", "shot1", "gap", "check1", "shot2", "gap", "check2",
            "dither", "shot3", "gap", "check3", "shot4"), log)
    }

    @Test fun unlimitedBurstStopsOnUnconfirmedFrameBeforeDither() = runBlocking {
        val checked = mutableListOf<Int>()
        val burst = DslrBurst(0)
        val result = burst.run({ true }, { checked += it }, { n ->
            if (n == 1) DslrShot.SUCCESS else DslrShot.SHUTTER_UNCONFIRMED
        }, {})
        assertEquals(DslrShot.SHUTTER_UNCONFIRMED, result)
        assertEquals(1, burst.taken)
        assertEquals(listOf(0, 1), checked)
    }

    @Test fun disconnectOrSettleFailureCannotTriggerTheNextShutter() = runBlocking {
        for (timeout in listOf(false, true)) {
            var connected = true
            var triggers = 0
            val burst = DslrBurst(2)
            val failure = runCatching {
                burst.run({ connected }, { count ->
                    if (count == 1) {
                        if (timeout) error("settle timeout")
                        connected = false
                    }
                }, { triggers++; DslrShot.SUCCESS }, {})
            }
            assertEquals(timeout, failure.isFailure)
            assertEquals(1, triggers)
            assertEquals(1, burst.taken)
        }
    }

    @Test fun cancellingWhileAwaitingStableGuideCannotReopenShutter() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        var triggers = 0
        val burst = DslrBurst(0)
        val job = launch {
            burst.run({ true }, { count ->
                if (count == 1) {
                    waiting.complete(Unit)
                    // Also cover a suspended driver that swallowed cancellation.
                    try { CompletableDeferred<Unit>().await() } catch (_: CancellationException) {}
                }
            }, { triggers++; DslrShot.SUCCESS }, {})
        }
        withTimeout(2_000) { waiting.await() }
        job.cancelAndJoin()
        assertEquals(1, triggers)
        assertEquals(1, burst.taken)
    }

    @Test fun cardDitherNeedsANewNonEmptyImageNotAFolderOrStaleHandle() {
        fun meta(format: Int, size: Int) = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(4, format.toShort()).putInt(8, size).array()
        val before = setOf(1, 2)
        val jpeg = meta(0x3801, 2048)
        assertFalse(DslrBurst.hasNewImage(before, null) { jpeg })
        assertFalse(DslrBurst.hasNewImage(before, listOf(1, 2)) { jpeg })
        for (bad in listOf(null, byteArrayOf(1), meta(0x3001, 1024), meta(0x3801, 0), meta(0x3801, -1))) {
            assertFalse(DslrBurst.hasNewImage(before, listOf(1, 2, 3)) { bad })
        }
        assertTrue(DslrBurst.hasNewImage(before, listOf(1, 2, 3, 4)) {
            if (it == 4) meta(0x3001, 1024) else jpeg
        })
        assertTrue(DslrBurst.hasNewImage(emptySet(), listOf(3)) { jpeg })
    }

    @Test fun cardRawMayHaveVendorFormatButMustHaveAValidStillImageName() {
        fun detected(name: String, format: Int = 0xb101, characters: Int = name.length + 1): Boolean {
            val info = ByteBuffer.allocate(53 + 2 * (name.length + 1)).order(ByteOrder.LITTLE_ENDIAN)
            info.putShort(4, format.toShort()).putInt(8, 4096).put(52, characters.toByte())
            info.position(53)
            info.put((name + "\u0000").toByteArray(Charsets.UTF_16LE))
            return DslrBurst.hasNewImage(emptySet(), listOf(4)) { info.array() }
        }
        assertTrue(detected("DSC_0123.CR3"))
        assertTrue(detected("IMG_1049.raf", 0x3000))
        assertFalse(detected("DSC_0123.MOV"))
        assertFalse(detected("IMG_1049.raf", 0x3001))
        assertFalse(detected("IMG_1049.raf", characters = 255))
    }
}
