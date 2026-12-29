package com.beichen.guider.ui

import com.beichen.guider.polar.PolarCaptureFailure
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PtpSampleGateTest {
    @Test fun concurrentSampleCannotStealCameraAndCancellationReleasesIt() = runBlocking {
        val gate = PtpSampleGate { false }
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.capture<Unit> { awaitCancellation() }
        }
        assertTrue(gate.reading)
        assertTrue(gate.occupied)
        assertFalse(gate.cameraBusy)
        val rejected = runCatching { gate.capture<Unit> { error("重复触发快门") } }
        assertTrue(rejected.exceptionOrNull() is PolarCaptureFailure)
        assertTrue(gate.occupied)
        first.cancelAndJoin()
        assertFalse(gate.occupied)
        assertEquals("新照片", gate.capture { "新照片" })
        assertFalse(gate.reading)
    }

    @Test fun cameraBusyAndFailedTransferBothReleaseTheSampleLock() = runBlocking {
        var busy = true
        val gate = PtpSampleGate { busy }
        assertTrue(runCatching { gate.capture<Unit> { error("忙时触发快门") } }.exceptionOrNull() is PolarCaptureFailure)
        assertFalse(gate.reading)
        assertTrue(gate.occupied)
        busy = false
        assertTrue(runCatching { gate.capture<Unit> { error("USB 断开") } }.exceptionOrNull() is IllegalStateException)
        assertFalse(gate.occupied)
    }
}
