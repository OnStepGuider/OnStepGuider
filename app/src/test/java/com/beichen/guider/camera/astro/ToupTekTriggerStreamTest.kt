package com.beichen.guider.camera.astro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToupTekTriggerStreamTest {
    private class Rig(var exposure: Long = 800) {
        var now = 0L
        var active = true
        var triggerAt = 0L
        var triggers = 0
        var cancels = 0
        var restarts = 0
        var restartOk = true
        var triggerOk = true
        var frames = 0
        val messages = mutableListOf<String>()
        val stream = ToupTekTriggerStream({ now }) { now += it }

        fun execute(accept: () -> Boolean = { true }, read: Rig.(Int) -> Int): String? {
            var pulls = 0
            return stream.run(
                active = { active },
                exposureMs = { exposure },
                trigger = {
                    triggers++
                    triggerAt = now
                    triggerOk
                },
                cancelTrigger = { cancels++ },
                pull = {
                    pulls++
                    check(now < 500_000L)
                    read(pulls)
                },
                restartStream = { restarts++; restartOk },
                publish = { frames++ },
                notice = { messages.add(it) },
                accept = accept,
            )
        }
    }

    @Test fun eachTriggerPublishesOneFrameAfterFullExposure() {
        val rig = Rig(800)
        assertNull(rig.execute {
            if (frames >= 3) { active = false; return@execute 0 }
            now += 200
            if (now - triggerAt >= exposure) 32 else 0
        })
        assertEquals(3, rig.frames)
        // 发布第 3 帧后循环会先发起下一次触发，再在 pull 里发现 active=false
        assertEquals(4, rig.triggers)
        assertEquals(0, rig.restarts)
        assertTrue(rig.messages.isEmpty())
        assertFalse(rig.stream.recovering)
    }

    @Test fun staleFrameReturnedRightAfterTriggerIsDiscarded() {
        val rig = Rig(800)
        assertNull(rig.execute { pulls ->
            if (frames >= 1) { active = false; return@execute 0 }
            now += 10
            // 触发后立刻冒出来的上一轮残留帧不能当成本次曝光发布
            if (pulls == 1) 32
            else if (now - triggerAt >= exposure) 32
            else 0
        })
        assertEquals(1, rig.frames)
        assertEquals(2, rig.triggers)
        assertTrue(rig.now >= 800)
    }

    @Test fun missedFrameRetriesTriggerAndRecoversWithoutRestartingStream() {
        val rig = Rig(800)
        assertNull(rig.execute {
            if (frames >= 1) { active = false; return@execute 0 }
            now += 300
            if (triggers == 1) 0
            else if (now - triggerAt >= exposure) 32 else 0
        })
        assertEquals(1, rig.frames)
        assertEquals(3, rig.triggers) // 1 次漏帧 + 1 次重试成功 + 1 次收尾触发
        assertEquals(0, rig.restarts)
        assertEquals(1, rig.cancels) // 重触发前先取消在途触发
        assertTrue(rig.messages.any { it.contains("重试触发") })
        assertTrue(rig.messages.any { it.contains("已恢复") })
        assertFalse(rig.stream.recovering)
    }

    @Test fun persistentTimeoutRestartsStreamOnceThenGivesUpForFallback() {
        val rig = Rig(800)
        val reason = rig.execute { now += 300; 0 }
        assertNotNull(reason)
        assertTrue(reason!!.contains("未出帧"))
        assertEquals(1, rig.restarts)
        assertEquals(0, rig.frames)
        assertTrue(rig.messages.any { it.contains("正在重启触发采集") })
        assertTrue(rig.stream.recovering)
    }

    @Test fun failedRestartIsTerminal() {
        val rig = Rig(800).apply { restartOk = false }
        val reason = rig.execute { now += 300; 0 }
        assertNotNull(reason)
        assertTrue(reason!!.contains("重启采集失败"))
        assertEquals(1, rig.restarts)
    }

    @Test fun rejectedTriggerRetriesThenAsksForVideoFallback() {
        val rig = Rig(800).apply { triggerOk = false }
        val reason = rig.execute { now += 10; 32 }
        assertNotNull(reason)
        assertTrue(reason!!.contains("触发失败"))
        assertEquals(0, rig.frames)
        assertEquals(1, rig.restarts)
        assertTrue(rig.cancels >= 2)
        assertTrue(rig.messages.any { it.contains("触发失败") })
    }

    @Test fun disconnectIsTerminalWithoutTriggerRetry() {
        val rig = Rig(800)
        val reason = rig.execute { ToupTekStream.DISCONNECTED }
        assertNotNull(reason)
        assertTrue(reason!!.contains("已断开"))
        assertEquals(0, rig.restarts)
        assertEquals(0, rig.frames)
    }

    @Test fun abortDuringTriggerReturnsNullAndDoesNotPublish() {
        val rig = Rig(800)
        assertNull(rig.execute { 
            active = false
            0
        })
        assertEquals(0, rig.frames)
        assertEquals(0, rig.restarts)
    }

    @Test fun darkFrameAfterRecoveryIsRejectedOnceThenNextFrameIsPublished() {
        val rig = Rig(800)
        var acceptCalls = 0
        assertNull(rig.execute(
            accept = { acceptCalls++; acceptCalls > 1 },
        ) {
            if (frames >= 1) { active = false; return@execute 0 }
            now += 300
            // 第一轮触发一直不出帧（进入 recovering），之后正常出帧
            if (triggers == 1) 0
            else if (now - triggerAt >= exposure) 32 else 0
        })
        assertEquals(2, acceptCalls)
        assertEquals(1, rig.frames)
        assertEquals(1, rig.restarts)
        assertTrue(rig.messages.any { it.contains("已恢复") })
    }
}
