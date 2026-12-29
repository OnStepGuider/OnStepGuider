package com.beichen.guider.onstep

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 直接回放串口字节，覆盖上层模拟 Boolean? 时跳过的拆包和应答分发。 */
class GotoWireReplyTest {
    private val client = OnStepClient()

    // JVM 上跳过依赖 Android SystemClock 的发送过程，使用真实命令分类和接收器。
    private fun waitFor(command: String): CompletableDeferred<String> {
        val type = OnStepClient::class.java
        val pending = type.getDeclaredField("pending").apply { isAccessible = true }
        val constructor = pending.type.declaredConstructors.single().apply { isAccessible = true }
        val bare = type.getDeclaredMethod("expectsBareNumeric", String::class.java)
            .apply { isAccessible = true }.invoke(client, command)
        val reply = CompletableDeferred<String>()
        pending.set(client, constructor.newInstance(reply, bare, command))
        return reply
    }

    private fun receive(bytes: String) {
        OnStepClient::class.java.getDeclaredMethod("handleBytes", ByteArray::class.java)
            .apply { isAccessible = true }.invoke(client, bytes.toByteArray(Charsets.US_ASCII))
    }

    private fun CompletableDeferred<String>.assertReply(expected: String) {
        assertTrue("未收到预期回包 $expected", isCompleted)
        assertEquals(expected, runBlocking { await() })
    }

    @Test fun distanceBarsStopIsARealReply() {
        val reply = waitFor(":D")
        receive("#")
        reply.assertReply("#")
    }

    @Test fun silenceLineBreaksAndCommandEchoCannotConfirmStop() {
        val reply = waitFor(":D")
        receive("")
        receive("\r\n")
        receive("  #")
        receive(":D#\r\n")
        assertFalse(reply.isCompleted)
        receive("#\r\n")
        reply.assertReply("#")
    }

    @Test fun splitMovingFrameNeedsTerminatorEvenAfterEcho() {
        val reply = waitFor(":D")
        receive(":")
        receive("D#\u007f")
        assertFalse(reply.isCompleted)
        receive("#")
        reply.assertReply("\u007f")
    }

    @Test fun distanceBarsPreserveCompatibilityReplies() {
        for (value in listOf("0", "1", "N", "n")) {
            val reply = waitFor(":D")
            receive("$value#")
            reply.assertReply(value)
        }
    }

    @Test fun trailingSeparatorBeforeMovingInOneReadCannotHideMotion() {
        val reply = waitFor(":D")
        receive("#\u007f#")
        reply.assertReply("\u007f")
    }

    @Test fun statusAndCoordinatesIgnoreEmptyFrames() {
        for ((command, value) in listOf(":GU" to "NpEW180", ":GR" to "03:38:17", ":GD" to "+00*29:00")) {
            val reply = waitFor(command)
            receive("#\r\n#")
            assertFalse(reply.isCompleted)
            receive("$value#")
            reply.assertReply(value)
        }
    }

    @Test fun optionalTerminatorAfterBareGotoReplyDoesNotBecomeAnotherReply() {
        val started = waitFor(":MS")
        receive("0#")
        started.assertReply("0")
        val moving = waitFor(":D")
        assertFalse(moving.isCompleted)
        receive("\u007f#")
        moving.assertReply("\u007f")
    }

    @Test fun delayedBareTerminatorCannotSatisfyStatusCrossCheck() {
        val started = waitFor(":MS")
        receive("0")
        started.assertReply("0")
        val status = waitFor(":GU")
        receive("#")
        assertFalse(status.isCompleted)
        receive("pEW180#")
        status.assertReply("pEW180")
    }

    @Test fun echoAndBareAcknowledgementWorkAtEveryPacketBoundary() {
        for ((command, value) in listOf(":MS" to "0", ":MS" to "4", ":Sr03:38:17" to "1", ":Sd+00*29:00" to "1")) {
            for (frame in listOf("$command#$value", "#$command#\r\n$value", "$command#$value#")) {
                for (split in 0..frame.length) {
                    val reply = waitFor(command)
                    receive(frame.take(split))
                    receive(frame.drop(split))
                    reply.assertReply(value)
                }
            }
        }
    }

    @Test fun echoAloneAndEmptyFramesDoNotAcknowledgeGoto() {
        val reply = waitFor(":MS")
        receive("#:MS#\r\n##")
        assertFalse(reply.isCompleted)
        receive("0")
        reply.assertReply("0")
    }

    @Test fun coordinateAfterEchoMustNotTurnIntoBareGotoSuccess() {
        val reply = waitFor(":MS")
        receive(":MS#03:38:17#")
        reply.assertReply("03:38:17")
        assertEquals(null, MountCmd.gotoResult(runBlocking { reply.await() }))
    }

    @Test fun queryAfterEchoStillRequiresItsDelimiter() {
        val reply = waitFor(":GR")
        receive(":GR#0")
        assertFalse(reply.isCompleted)
        receive("3:38:17#")
        reply.assertReply("03:38:17")
    }
}
