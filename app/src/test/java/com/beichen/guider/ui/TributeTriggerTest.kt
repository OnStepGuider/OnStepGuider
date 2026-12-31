package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TributeTriggerTest {
    @Test fun fiveOfEveryHundredRollsHitEvenOnFirstInstall() {
        for (misses in 0..19) {
            val outcomes = (0 until 100).map { roll ->
                TributeTrigger { roll }.nextMissCount(eligible = true, misses = misses)
            }
            assertEquals(5, outcomes.count { it == 0 })
            assertEquals(95, outcomes.count { it == misses + 1 })
        }
    }

    @Test fun twentyConsecutiveMissesGuaranteeTheNextColdStartAndResetTheCounter() {
        var saved = 0
        repeat(20) {
            saved = requireNotNull(TributeTrigger { 99 }.nextMissCount(true, saved))
            assertEquals(it + 1, saved)
        }
        val guaranteed = TributeTrigger { error("保底不需要抽取") }
        saved = requireNotNull(guaranteed.nextMissCount(true, saved))
        assertEquals(0, saved)
        assertEquals(1, TributeTrigger { 99 }.nextMissCount(true, saved))
    }

    @Test fun earlyHitResetsTheStreakWithoutCooldown() {
        val saved = requireNotNull(TributeTrigger { 4 }.nextMissCount(true, 19))
        assertEquals(0, saved)
        assertEquals(0, TributeTrigger { 0 }.nextMissCount(true, saved))
        assertEquals(1, TributeTrigger { 5 }.nextMissCount(true, saved))
    }

    @Test fun ineligibleLaunchAndWarmReopenPreserveEvenAGuaranteedHit() {
        val trigger = TributeTrigger { error("恢复和设备直达不抽取") }
        assertNull(trigger.nextMissCount(false, 20))
        assertNull(trigger.nextMissCount(true, 20))
        assertEquals(0, TributeTrigger().nextMissCount(true, 20))
    }

    @Test fun activityRecreationDoesNotRollAgain() {
        val trigger = TributeTrigger { 99 }
        assertEquals(20, trigger.nextMissCount(true, 19))
        assertNull(trigger.nextMissCount(true, 20))
    }
}
