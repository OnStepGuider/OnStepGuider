package com.beichen.guider.camera.astro

import org.junit.Assert.*
import org.junit.Test

class ToupTekStreamTest {
    private class Rig(var exposure: Long = 800) {
        var now = 0L
        var active = true
        var restarts = 0
        var frames = 0
        var restartOk = true
        val messages = mutableListOf<String>()
        val stream = ToupTekStream({ now }) { now += it }

        fun run(read: Rig.() -> Int): String? = stream.run(
            active = { active },
            exposureMs = { exposure },
            pull = {
                check(now < 100_000L)
                read()
            },
            restart = { restarts++; restartOk },
            publish = { frames++ },
            notice = { messages.add(it) },
        )
    }

    @Test fun normalLongExposuresAndShortTimeoutsNeverRestart() {
        val rig = Rig(5000)
        assertNull(rig.run {
            now += 250
            if (frames == 2) active = false
            if (now >= (frames + 1) * exposure) 32 else 0
        })
        assertEquals(2, rig.frames)
        assertEquals(0, rig.restarts)
        assertTrue(rig.messages.isEmpty())
    }

    @Test fun stallRecoversOnceAndRejectsBufferedImage() {
        val rig = Rig()
        var readsAfterRestart = 0
        assertNull(rig.run {
            if (restarts == 0) {
                now += 250
                0
            } else {
                if (frames > 0) active = false
                now += if (readsAfterRestart++ == 0) 20L else 800L
                32
            }
        })
        assertEquals(1, rig.restarts)
        assertEquals(1, rig.frames)
        assertEquals(3, readsAfterRestart)
        assertEquals(2, rig.messages.size)
        assertTrue(rig.messages.last().contains("已恢复出帧"))
        assertFalse(rig.stream.recovering)
    }

    @Test fun persistentStallStopsAfterTwoAttempts() {
        val rig = Rig()
        val reason = rig.run { now += 250; 0 }
        assertTrue(reason!!.contains("重新连接"))
        assertEquals(2, rig.restarts)
        assertEquals(0, rig.frames)
        assertTrue(rig.now in 12_000..13_000)
    }

    @Test fun disconnectAndCloseNeverInitiateRecovery() {
        val rig = Rig()
        assertTrue(rig.run { ToupTekStream.DISCONNECTED }!!.contains("已断开"))
        assertEquals(0, rig.restarts)
        assertNull(rig.run { active = false; 32 })
        assertEquals(0, rig.frames)
    }

    @Test fun errorsIncludeSdkCodeAndFailedRestartIsTerminal() {
        val rig = Rig().apply { restartOk = false }
        assertTrue(rig.run { 0x80004005.toInt() }!!.contains("无法恢复采集"))
        assertTrue(rig.messages.single().contains("0x80004005"))
        assertEquals(1, rig.restarts)
    }

    @Test fun darkFrameAfterRestartIsRejectedOnceThenNextFramePublishes() {
        val rig = Rig()
        var acceptCalls = 0
        assertNull(rig.stream.run(
            active = { rig.active },
            exposureMs = { rig.exposure },
            pull = {
                if (rig.restarts == 0) {
                    rig.now += 250
                    0
                } else {
                    if (rig.frames > 0) rig.active = false
                    rig.now += 800
                    32
                }
            },
            restart = { rig.restarts++; true },
            publish = { rig.frames++ },
            notice = { rig.messages.add(it) },
            // 重启后第一帧判为发黑残帧，第二帧才收
            accept = { acceptCalls++; acceptCalls > 1 },
        ))
        assertEquals(1, rig.restarts)
        assertEquals(1, rig.frames)
        assertEquals(2, acceptCalls)
        assertTrue(rig.messages.any { it.contains("已恢复出帧") })
    }
}
