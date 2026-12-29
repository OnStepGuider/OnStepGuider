package com.beichen.guider.onstep

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beichen.guider.link.OnStepLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 只替代设备和时钟，串口拆包、超时、停稳复核与居中流程都使用实际代码。 */
@RunWith(AndroidJUnit4::class)
class GotoMotionDeviceTest {
    private class Mount(val silent: Boolean) : OnStepLink {
        override val displayName = "GOTO test"
        override var callback: OnStepLink.Callback? = null
        override fun open() { callback?.onState(true, null) }
        override fun close() = Unit

        var starts = 0
        var polls = 0
        var checkedLateHash = false
        var raReads = 0
        var decReads = 0

        override fun write(data: ByteArray) {
            val cmd = String(data, Charsets.US_ASCII)
            val reply = when {
                cmd.startsWith(":Sr") || cmd.startsWith(":Sd") -> "1"
                cmd == ":MS#" -> { starts++; "0" }
                silent -> return
                cmd == ":D#" -> {
                    polls++
                    // 首轮 7F 与结束符分包。第二轮只收到迟到的 #，此时架台还在转。
                    if (polls == 1) callback?.onData(byteArrayOf(0x7f))
                    "#"
                }
                cmd == ":GU#" -> {
                    if (polls == 2) checkedLateHash = true
                    if (polls <= 2) "pEW180#" else "NpEW180#"
                }
                cmd == ":GR#" -> { raReads++; "03:38:17#" }
                cmd == ":GD#" -> { decReads++; "+00*29:00#" }
                else -> error("Unexpected command: $cmd")
            }
            callback?.onData(reply.toByteArray(Charsets.US_ASCII))
        }
    }

    private suspend fun exercise(mount: Mount) {
        val client = OnStepClient().apply { attach(mount); mount.open() }
        val motion = GotoMotion { cmd -> client.safeCmd(cmd, 80) }
        var clock = 0L
        var captures = 0
        val center = GotoCenter(
            nowMs = { clock }, pause = { clock += it },
            pollMs = 200, settleMs = 200, noReplyTimeoutMs = 1000, maxSlewMs = 10_000,
        )
        try {
            val result = center.run(
                targetRaDeg = (3 + 38 / 60.0 + 17 / 3600.0) * 15, targetDecDeg = 29 / 60.0,
                goto = { ra, dec ->
                    motion.reset()
                    assertEquals("1", client.cmd(MountCmd.setTargetRa(ra / 15)))
                    assertEquals("1", client.cmd(MountCmd.setTargetDec(dec)))
                    assertEquals("0", client.cmd(MountCmd.GOTO))
                    GotoCenter.StartResult.Started
                },
                moving = {
                    val moving = motion.poll()
                    if (mount.polls == 2) assertTrue("迟到的 # 不能当作停稳", moving != false)
                    moving
                },
                capture = { ra, dec ->
                    captures++
                    assertTrue("停稳前不能曝光", mount.polls > 2 && mount.checkedLateHash)
                    assertTrue("需要连续复核坐标", mount.raReads >= 2 && mount.decReads >= 2)
                    GotoCenter.Solved.Ok(ra, dec)
                },
            )
            assertEquals(1, mount.starts)
            if (mount.silent) {
                assertTrue(result.toString(), result is GotoCenter.Result.StopUnconfirmed)
                assertEquals(0, captures)
                assertTrue(client.timeoutCount > 0)
            } else {
                assertTrue(result.toString(), result is GotoCenter.Result.Centered)
                assertEquals(1, captures)
                assertEquals(0L, client.timeoutCount)
            }
        } finally {
            client.detach()
        }
    }

    @Test fun lateTerminatorCannotOverrideMotionThenRealStopAllowsCapture() = runBlocking {
        exercise(Mount(silent = false))
    }

    @Test fun oneUsbReadCanContainEchoAndAckForEachGotoCommand() = runBlocking {
        val link = object : OnStepLink {
            override val displayName = "Echo"
            override var callback: OnStepLink.Callback? = null
            override fun open() { callback?.onState(true, null) }
            override fun close() = Unit
            override fun write(data: ByteArray) {
                val ack = when (String(data, Charsets.US_ASCII)) {
                    ":Sr03:38:17#", ":Sd+00*29:00#" -> "1"
                    ":MS#" -> "0"
                    ":D#" -> "#"
                    else -> error("Unexpected command")
                }
                callback?.onData(data + ack.toByteArray(Charsets.US_ASCII))
            }
        }
        val client = OnStepClient()
        client.attach(link)
        try {
            link.open()
            assertEquals("1", client.cmd(":Sr03:38:17", 500))
            assertEquals("1", client.cmd(":Sd+00*29:00", 500))
            assertEquals("0", client.cmd(MountCmd.GOTO, 500))
            assertEquals("#", client.cmd(MountCmd.IS_MOVING, 500))
            assertEquals(0L, client.timeoutCount)
        } finally {
            client.detach()
        }
    }

    @Test fun silentLinkNeverAllowsCaptureOrCorrection() = runBlocking {
        exercise(Mount(silent = true))
    }
}
