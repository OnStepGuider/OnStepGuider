package com.beichen.guider.onstep

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beichen.guider.focus.FocusProgress
import com.beichen.guider.focus.FocusRun
import com.beichen.guider.link.OnStepLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 仅替代串口设备，实际运行 OnStepClient 的收发、断帧与连接检查。 */
@RunWith(AndroidJUnit4::class)
class FocusProtocolDeviceTest {
    private class FocusLink(val rejectTarget: Boolean = false) : OnStepLink {
        override val displayName = "模拟调焦串口"
        override var callback: OnStepLink.Callback? = null
        override fun open() { callback?.onState(true, null) }
        override fun close() = Unit

        val sent = mutableListOf<String>()
        var position = 10_000
        var afterReply: (String) -> Unit = {}

        override fun write(data: ByteArray) {
            val command = String(data, Charsets.US_ASCII)
            sent += command
            val reply = when {
                command == ":FT#" -> "S3#"
                command == ":Fp#" || command == ":Fc#" -> "0"
                command == ":FI#" -> "0#"
                command == ":FM#" -> "20000#"
                command == ":FG#" -> "$position#"
                command.startsWith(":FS") && command.endsWith("#") -> {
                    val target = command.substring(3, command.lastIndex).toInt()
                    if (rejectTarget) "0" else {
                        position = target
                        "1"
                    }
                }
                command == ":FQ#" -> return
                else -> throw AssertionError("意外调焦指令 $command")
            }
            // 数字查询可以分包到第一位单独到达。定位应答和模式位则没有结束符。
            val reader = checkNotNull(callback)
            if (command == ":FG#" || command == ":FM#") {
                reader.onData(reply.take(1).toByteArray(Charsets.US_ASCII))
                reader.onData(reply.drop(1).toByteArray(Charsets.US_ASCII))
            } else {
                reader.onData(reply.toByteArray(Charsets.US_ASCII))
            }
            afterReply(command)
        }
    }

    private suspend fun OnStepClient.adjust(delta: Int): FocusProgress {
        assertFalse(demoMode)
        val session = this.CommandSession()
        var result = FocusProgress()
        FocusRun(
            query = { session.cmd(it, 1_000) },
            stop = { session.stopFocus() },
            update = { result = it },
            pollMs = 1, timeoutMs = 3_000,
        ).adjust(delta)
        return result
    }

    @Test fun fineMovesParseBareAcksAndFragmentedPositions() = runBlocking {
        val link = FocusLink()
        val client = OnStepClient()
        client.attach(link)
        try {
            link.open()
            for ((delta, goal) in listOf(5 to 10_005, -5 to 10_000)) {
                val result = client.adjust(delta)
                assertFalse(result.message, result.failure)
                assertEquals(0..20_000, result.range)
                assertEquals(goal, result.position)
                assertEquals(goal, link.position)
                val target = ":FS$goal#"
                val before = link.sent.takeWhile { it != target }
                assertTrue(before.containsAll(listOf(":FT#", ":Fp#", ":Fc#", ":FI#", ":FM#", ":FG#")))
                assertEquals(listOf(target), link.sent.filter { it.startsWith(":FS") })
                val after = link.sent.drop(before.size + 1)
                assertTrue(after.count { it == ":FT#" } >= 2 && after.count { it == ":FG#" } >= 2)
                assertFalse(":FQ#" in link.sent)
                link.sent.clear()
            }
            assertEquals(0L, client.timeoutCount)
        } finally {
            client.detach()
        }
    }

    @Test fun bareRejectionStopsAndChecksTheOriginalDevice() = runBlocking {
        val link = FocusLink(rejectTarget = true)
        val client = OnStepClient()
        client.attach(link)
        try {
            link.open()
            val result = client.adjust(5)
            assertTrue(result.failure)
            assertEquals(10_000, result.position)
            assertEquals(listOf(":FS10005#", ":FQ#"), link.sent.filter { it.startsWith(":FS") || it == ":FQ#" })
            assertTrue(link.sent.lastIndexOf(":FG#") > link.sent.indexOf(":FQ#"))
            assertEquals(0L, client.timeoutCount)
        } finally {
            client.detach()
        }
    }

    @Test fun reconnectingTheSameSerialPortAlsoInvalidatesTheScan() = runBlocking {
        val port = FocusLink()
        val client = OnStepClient()
        client.attach(port)
        try {
            port.open()
            val session = client.CommandSession()
            port.callback?.onState(false, null)
            port.open()
            assertTrue(client.isReady())
            assertFalse(session.ready())
            assertFalse(session.stopFocus())
            assertTrue(runCatching { session.cmd(":FS10020", 500) }.isFailure)
            assertTrue(port.sent.isEmpty())
        } finally {
            client.detach()
        }
    }

    @Test fun reconnectBeforeOrAfterMotionNeverSendsOldCommandsToNewLink() = runBlocking {
        for (disconnectAfter in listOf(":FG#", ":FS10005#")) {
            val first = FocusLink()
            val replacement = FocusLink()
            val client = OnStepClient()
            client.attach(first)
            try {
                first.open()
                first.afterReply = { command ->
                    if (command == disconnectAfter) {
                        first.callback?.onState(false, null)
                        client.attach(replacement)
                        replacement.open()
                    }
                }
                val result = client.adjust(5)
                assertTrue(result.failure)
                assertEquals(disconnectAfter, first.sent.last())
                assertNull(first.callback)
                assertTrue(client.isReady())
                assertTrue("旧会话向新串口发送了 ${replacement.sent}", replacement.sent.isEmpty())
                if (disconnectAfter == ":FS10005#") assertNull(result.position)
                assertEquals(0L, client.timeoutCount)
            } finally {
                client.detach()
            }
        }
    }
}
