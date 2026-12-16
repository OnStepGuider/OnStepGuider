package com.beichen.guider.onstep

import com.beichen.guider.link.OnStepLink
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
