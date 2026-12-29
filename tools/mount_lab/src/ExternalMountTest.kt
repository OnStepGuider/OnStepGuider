package com.beichen.guider.onstep

import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.link.TcpLink
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// Built only with external.init.gradle. Never use the configured mount or the demo harness.
private fun lab(mode: String, block: suspend OnStepClient.(TcpLink) -> Unit) = runBlocking {
    check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "Emulator required" }
    val link = TcpLink("127.0.0.1", 19762)
    val client = OnStepClient()
    try {
        client.attach(link)
        link.open()
        withTimeout(4000) { while (!client.isReady()) delay(20) }
        assertEquals("VirtualOnStepX", client.cmd(":GXLAB-$mode", 4000))
        assertEquals("10.24c", client.cmd(OnStepCmd.VERSION))
        for (cmd in listOf(":St+35*00", ":Sg000*00", ":SG+00", ":SC01/01/25", ":SL09:00:00",
                           ":A1", ":A+", OnStepCmd.TRACK_ON)) {
            assertEquals(cmd, "1", client.cmd(cmd))
        }
        client.block(link)
    } finally {
        client.detach()
    }
}

// Same target as the field report. The fixture site's clock places it above the horizon.
private const val RA = (3 * 3600 + 38 * 60 + 17) / 240.0
private const val DEC = 29.0 / 60

private fun record(text: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("mountLab", text) })
}

private suspend fun OnStepClient.target(ra: Double = RA, dec: Double = DEC) {
    assertEquals("1", cmd(MountCmd.setTargetRa(ra / 15)))
    assertEquals("1", cmd(MountCmd.setTargetDec(dec)))
}

@RunWith(AndroidJUnit4::class)
class ExternalMountTest {
    private fun center(mode: String, defaultTiming: Boolean = false, bias: Double = 0.0) = lab(mode) {
        val session = CommandSession()
        val motion = GotoMotion { command ->
            try {
                session.cmd(command, if (defaultTiming) 1000 else 350).takeIf { session.ready() }
            } catch (_: java.io.IOException) {
                null
            }
        }
        val samples = mutableListOf<GotoMotion.Sample>()
        var captures = 0
        var commands = 0
        // Match StelSkyFragment's 40" field tolerance, not the generic engine's 30".
        val engine = if (defaultTiming) GotoCenter(toleranceArcsec = 40.0, maxSlewMs = 20_000) else GotoCenter(
            toleranceArcsec = 40.0,
            maxSlewMs = if (mode in setOf("stuck", "conflict")) 2500 else 10_000,
            noReplyTimeoutMs = 1500, startGraceMs = 600, pollMs = 100, settleMs = 300,
        )
        val result = engine.run(RA, DEC, goto = { ra, dec ->
            commands++
            motion.reset()
            target(ra, dec)
            val reply = cmd(MountCmd.GOTO)
            if (mode == "short") delay(1200) // Movement completes before polling begins.
            if (MountCmd.gotoResult(reply) == MountCmd.GotoResult.STARTED)
                GotoCenter.StartResult.Started
            else GotoCenter.StartResult.Rejected(reply)
        }, moving = {
            motion.poll().also { samples.add(checkNotNull(motion.last)) }
        }, capture = { _, _ ->
            captures++
            assertEquals(List(3) { GotoMotion.Sample.IDLE }, samples.takeLast(3))
            assertEquals("#", cmd(MountCmd.IS_MOVING))
            assertTrue('N' in cmd(OnStepCmd.STATUS))
            // Substitute an optical solution based on the *measured* position, not the requested target.
            val ra = checkNotNull(MountCmd.parseRa(cmd(OnStepCmd.RA))) * 15.0
            val dec = checkNotNull(MountCmd.parseDec(cmd(OnStepCmd.DEC)))
            GotoCenter.Solved.Ok(ra, dec + bias / 3600.0)
        })
        val stats = samples.groupingBy { it }.eachCount()
        record("$mode $result commands=$commands captures=$captures samples=$stats")
        when (mode) {
            "stock" -> assertEquals(GotoCenter.Result.GotoRejected(1, "9"), result)
            "conflict", "stuck" -> {
                assertTrue("$result $stats", result is GotoCenter.Result.SlewTimeout)
                val expected = if (mode == "conflict") GotoMotion.Sample.ACTIVE else GotoMotion.Sample.SLEWING
                assertEquals(expected, samples.last())
            }
            "offline", "quiet", "invalid", "badpos" -> {
                assertTrue("$result $stats", result is GotoCenter.Result.StopUnconfirmed)
                assertEquals(when (mode) {
                    "invalid" -> GotoMotion.Sample.NO_STATUS
                    "badpos" -> GotoMotion.Sample.NO_POSITION
                    else -> GotoMotion.Sample.NO_DISTANCE
                }, samples.last())
            }
            else -> {
                assertTrue("$result $stats", result is GotoCenter.Result.Centered)
                assertEquals(if (bias == 0.0) 1 else 2, commands)
                assertEquals(commands, captures)
                when (mode) {
                    "early" -> assertEquals(GotoMotion.Sample.ACTIVE, samples.first())
                    "short" -> assertTrue(samples.all { it == GotoMotion.Sample.IDLE })
                    "drop" -> assertEquals(1, stats[GotoMotion.Sample.NO_DISTANCE])
                    "settle_drop" -> {
                        assertEquals(1, stats[GotoMotion.Sample.NO_DISTANCE])
                        assertEquals(5, stats[GotoMotion.Sample.IDLE])
                    }
                    else -> assertTrue(GotoMotion.Sample.SLEWING in samples)
                }
                return@lab
            }
        }
        assertEquals(0, captures)
        assertEquals(1, commands)
        if (isReady() && mode != "stock") assertTrue(fire(OnStepCmd.STOP_ALL))
    }

    @Test fun stockStartupRefusesGoto() = center("stock")
    @Test fun rawDoneStatusContradictionPreventsCapture() = center("conflict")
    @Test fun fieldTargetWithNormalTimeouts() = center("normal", defaultTiming = true)
    @Test fun basicGemProfile() = center("basic")
    @Test fun correctsSeventyFiveArcseconds() = center("normal", bias = 75.0)
    @Test fun splitDelimiterAndPositionFrames() = center("split")
    @Test fun firstDistanceReplyLost() = center("drop")
    @Test fun spuriousIdleWhileStatusStillMoving() = center("early")
    @Test fun lostFinalConfirmationRequiresThreeFreshSamples() = center("settle_drop")
    @Test fun movementFinishedBeforeFirstPoll() = center("short")
    @Test fun noDistanceRepliesWithNormalTimeouts() = center("quiet", defaultTiming = true)
    @Test fun malformedStatus() = center("invalid")
    @Test fun malformedCoordinates() = center("badpos")
    @Test fun tcpDisconnect() = center("offline")
    @Test fun persistentMotion() = center("stuck")

    @Test fun abortParkRejectUnpark() = lab("normal") {
        target()
        assertEquals("0", cmd(MountCmd.GOTO))
        assertEquals("\u007f", cmd(MountCmd.IS_MOVING))
        assertTrue(fire(OnStepCmd.STOP_ALL))
        assertEquals("#", cmd(MountCmd.IS_MOVING))
        assertEquals("1", cmd(":hQ"))
        assertEquals("1", cmd(":hP"))
        withTimeout(4000) { while ('P' !in cmd(OnStepCmd.STATUS)) delay(100) }
        val motion = GotoMotion { safeCmd(it) }
        assertNull(motion.poll())
        assertEquals(GotoMotion.Sample.BLOCKED, motion.last)
        target()
        assertEquals(MountCmd.GotoResult.PARKED, MountCmd.gotoResult(cmd(MountCmd.GOTO)))
        assertEquals("1", cmd(":hR"))
        assertEquals(false, motion.poll())
    }

    @Test fun pulseGuideTemporarilyBlocksCapture() = lab("normal") {
        val motion = GotoMotion { safeCmd(it) }
        for (axis in "wens") {
            assertEquals("1", cmd(OnStepCmd.pulseGuide(axis, 500)))
            assertEquals(true, motion.poll())
            assertEquals(GotoMotion.Sample.ACTIVE, motion.last)
            withTimeout(2500) { while (motion.poll() != false) delay(100) }
        }
    }

    private fun limits(mode: String) = lab(mode) {
        val target = mapOf(MountLimits.Field.OVERHEAD to 85, MountLimits.Field.HORIZON to 5,
            MountLimits.Field.EAST to 60, MountLimits.Field.WEST to 40)
        val result = MountLimits.run(target, ::isReady, {}) { cmd(it, 500) }
        assertEquals(result.details, target, result.values)
        // Readback without an ACK is deliberately shown as partial success.
        val verified = if (mode == "limitack") target.keys - MountLimits.Field.OVERHEAD else target.keys
        assertEquals(result.details, verified, result.verified)
        assertEquals(result.details, verified.size, result.confirmed)
        assertEquals(if (mode == "limitack") 1L else 0L, timeoutCount)
    }

    @Test fun writeAndVerifyAllFourLimits() = limits("normal")
    @Test fun lostLimitAckStillReadBack() = limits("limitack")

    @Test fun belowHorizonIsRejected() = lab("normal") {
        target(dec = -80.0)
        assertEquals(MountCmd.GotoResult.BELOW_HORIZON, MountCmd.gotoResult(cmd(MountCmd.GOTO)))
        assertEquals("#", cmd(MountCmd.IS_MOVING))
    }

    @Test fun echoSeparateFromBareAck() = lab("echo_split") {
        target()
        assertEquals("0", cmd(MountCmd.GOTO))
        assertEquals("\u007f", cmd(MountCmd.IS_MOVING))
        assertTrue(fire(OnStepCmd.STOP_ALL))
    }

    private fun checkStatus(mode: String, expected: GotoMotion.Sample) = lab(mode) {
        val motion = GotoMotion { safeCmd(it) }
        assertEquals(expected.moving, motion.poll())
        assertEquals(expected, motion.last)
    }

    @Test fun highestPresetGuideRate() = checkStatus("preset", GotoMotion.Sample.IDLE)
    @Test fun oldOnStepStatus() = checkStatus("legacy", GotoMotion.Sample.IDLE)
    @Test fun errorCodeTenBlocksCapture() = checkStatus("error", GotoMotion.Sample.BLOCKED)

    @Test fun concurrentPollingNeverStealsAnEmptyDistanceFrame() = lab("normal") {
        val before = rxCount
        coroutineScope {
            launch { repeat(100) { assertEquals("#", cmd(MountCmd.IS_MOVING)) } }
            launch { repeat(100) { assertTrue('N' in cmd(OnStepCmd.STATUS)) } }
            launch { repeat(100) { assertNotNull(MountCmd.parseRa(cmd(OnStepCmd.RA))) } }
            launch { repeat(100) { assertNotNull(MountCmd.parseDec(cmd(OnStepCmd.DEC))) } }
            launch { repeat(100) { assertEquals("10.24c", cmd(OnStepCmd.VERSION)) } }
        }
        record("concurrent replies=${rxCount - before} timeouts=$timeoutCount")
        assertEquals(500L, rxCount - before)
        assertEquals(0L, timeoutCount)
    }
}

// Diagnostic probes are run separately from the reference scenarios above.
@RunWith(AndroidJUnit4::class)
class MountCompatibilityProbe {
    @Test fun lostConnectionMustNotReportStopWritten() = lab("offline") { link ->
        assertNull(safeCmd(MountCmd.IS_MOVING, 400))
        withTimeout(1500) { while (isReady()) delay(20) }
        assertFalse("TCP already disconnected", fire(OnStepCmd.STOP_ALL))
        val failure = runCatching { link.write(":Q#".toByteArray()) }.exceptionOrNull()
        assertTrue("Disconnected transport must reject writes", failure is java.io.IOException)
    }

    @Test fun echoedGotoAndBareAckInOneRead() = lab("echo") {
        target()
        val reply = safeCmd(MountCmd.GOTO, 800)
        val moving = safeCmd(MountCmd.IS_MOVING)
        record("echo MS=$reply D=$moving")
        fire(OnStepCmd.STOP_ALL)
        assertEquals("0", reply)
        assertNotNull(MountCmd.parseGotoMoving(moving))
    }

    @Test fun onStepXCustomRateStatus() = lab("custom") {
        val motion = GotoMotion { safeCmd(it) }
        val state = motion.poll()
        assertEquals("custom rate, sample=${motion.last}", false, state)
    }

    @Test fun recoveryAfterSixSecondsOfSilence() = lab("burst") {
        val motion = GotoMotion { safeCmd(it, 1000) }
        var last = 0L
        var gap = 0L
        var captures = 0
        val result = GotoCenter(toleranceArcsec = 40.0, maxSlewMs = 20_000).run(RA, DEC,
            goto = { ra, dec ->
                target(ra, dec)
                assertEquals("0", cmd(MountCmd.GOTO))
                GotoCenter.StartResult.Started
            },
            moving = {
                motion.poll().also { state ->
                    val now = System.nanoTime() / 1_000_000
                    if (last != 0L) gap = maxOf(gap, now - last)
                    if (state != null) last = now
                }
            },
            capture = { _, _ ->
                captures++
                GotoCenter.Solved.Fail("Probe ends at first exposure request")
            })
        record("burst $result longestPollGapMs=$gap timeouts=$timeoutCount captures=$captures")
        // Four 1 s timeouts and five 400 ms polling intervals cross the 6 s deadline.
        assertEquals(4L, timeoutCount)
        assertTrue("gap=$gap result=$result", result is GotoCenter.Result.StopUnconfirmed)
        assertTrue((result as GotoCenter.Result.StopUnconfirmed).waitedMs >= 6000)
        assertEquals(0, captures)
    }
}
