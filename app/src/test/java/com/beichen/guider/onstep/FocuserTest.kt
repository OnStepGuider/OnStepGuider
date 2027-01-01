package com.beichen.guider.onstep

import com.beichen.guider.link.OnStepLink
import com.beichen.guider.focus.FocusRun
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FocuserTest {
    private class Link : OnStepLink {
        override val displayName = "模拟电调焦"
        override var callback: OnStepLink.Callback? = null
        val sent = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        override fun open() { callback?.onState(true, null) }
        override fun close() = Unit
        override fun write(data: ByteArray) {
            sent.add(String(data))
            started.complete(Unit)
        }
    }

    private suspend fun OnStepClient.holdFocuser(positive: Boolean) {
        val session = CommandSession()
        FocusRun(session::write, session::ready, {}).hold(positive)
    }

    @Test fun fineStepUsesLowercaseROnTheWireWithoutReadingPosition() = runBlocking {
        val client = OnStepClient()
        val device = Link()
        client.attach(device)
        device.open()
        try {
            val session = client.CommandSession()
            for (amount in listOf(1, -1, 5, -50)) {
                FocusRun(session::write, session::ready, {}, settleMs = 0).adjust(amount)
            }
            assertEquals(listOf(":Fr1#", ":Fr-1#", ":Fr5#", ":Fr-50#"), device.sent)
            assertEquals(0L, client.rxCount)
        } finally {
            client.detach()
        }
    }

    @Test fun relativeCommandsValidateBothUnitsWithoutConversionOrTerminator() {
        assertEquals(":Fr1", MountCmd.focusRelative(1))
        for ((unit, prefix) in listOf(FocusUnit.STEPS to ":Fr", FocusUnit.MICRONS to ":FR")) {
            for (delta in listOf(-1200, -50, -1, 1, 5, 1200)) {
                assertEquals("$prefix$delta", MountCmd.focusRelative(delta, unit))
            }
            for (delta in listOf(-1201, 0, 1201)) {
                assertThrows(IllegalArgumentException::class.java) { MountCmd.focusRelative(delta, unit) }
            }
        }
    }

    @Test fun noThreeSecondCutoffOrCommandRepeat() = runBlocking {
        val client = OnStepClient()
        val device = Link()
        client.attach(device)
        device.open()
        val hold = launch { client.holdFocuser(true) }
        try {
            withTimeout(1500) { device.started.await() }
            delay(3250)
            assertTrue(hold.isActive)
            assertEquals(listOf(":F+#"), device.sent)
        } finally {
            hold.cancelAndJoin()
        }
        assertEquals(listOf(":F+#", ":FQ#"), device.sent)
    }

    @Test fun releaseStopsBothDirections() = runBlocking {
        for (positive in listOf(false, true)) {
            val client = OnStepClient()
            val device = Link()
            client.attach(device)
            device.open()
            val hold = launch { client.holdFocuser(positive) }
            withTimeout(1500) { device.started.await() }
            hold.cancelAndJoin()
            assertEquals(listOf(if (positive) ":F+#" else ":F-#", ":FQ#"), device.sent)
        }
    }

    @Test fun oldReleaseDoesNotSendToReplacementDevice() = runBlocking {
        val client = OnStepClient()
        val first = Link()
        client.attach(first)
        first.open()
        val hold = launch { client.holdFocuser(true) }
        withTimeout(1500) { first.started.await() }
        val second = Link()
        client.attach(second)
        second.open()
        hold.cancelAndJoin()
        assertTrue(second.sent.isEmpty())
    }
}
