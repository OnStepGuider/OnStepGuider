package com.beichen.guider.onstep

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GotoMotionTest {
    private class Rig {
        var d: String? = "#"
        var gu: String? = "NpEW180"
        var ra: String? = "03:38:17"
        var dec: String? = "+00*29:00"
        val queries = mutableListOf<String>()
        val probe = GotoMotion { cmd ->
            queries += cmd
            when (cmd) {
                ":D" -> d
                ":GU" -> gu
                ":GR" -> ra
                ":GD" -> dec
                else -> error(cmd)
            }
        }
    }

    @Test fun oldPhotoCannotDriveCorrectionsAfterRepointingOrLostStatus() = runBlocking {
        val rig = Rig()
        assertFalse(rig.probe.stillAtCapturePosition())
        assertEquals(false, rig.probe.poll())
        assertTrue(rig.probe.stillAtCapturePosition())
        rig.ra = "03:39:17"
        assertFalse(rig.probe.stillAtCapturePosition())
        assertEquals(GotoMotion.Sample.DRIFT, rig.probe.last)
        assertFalse(rig.probe.stillAtCapturePosition())
        assertEquals(false, rig.probe.poll())
        rig.d = null
        assertFalse(rig.probe.stillAtCapturePosition())
        rig.d = "#"
        assertFalse(rig.probe.stillAtCapturePosition())
        assertEquals(false, rig.probe.poll())
        rig.gu = "pEW180"
        assertFalse(rig.probe.stillAtCapturePosition())
    }

    @Test fun stopRequiresDistanceAndACompleteIndependentStatus() = runBlocking {
        val rig = Rig()
        for (d in listOf("#", "0", "N", "n")) {
            rig.d = d
            for (status in listOf("NpEW180", "NpET090#", "NpKo180", "Np(uz~ET090", "nNpAo000")) {
                rig.gu = status
                assertEquals(status, false, rig.probe.poll())
            }
            for (status in listOf("pEW180", "NpgEW180", "NpGEW180", "npKo180")) {
                rig.gu = status
                assertEquals(status, true, rig.probe.poll())
            }
            for (status in listOf(null, "", "#", "N", "1", "00:00:00", "NpEW18", "NpEW181",
                "NpEW18:", "NPEW180", "NIET180", "NFET180", "NphEW180", "NpwEW180", "NpEW180#NpEW180")) {
                rig.gu = status
                assertNull(status, rig.probe.poll())
            }
        }
    }

    @Test fun customGuideRateIsValidOnlyInTheGuideRateField() = runBlocking {
        val rig = Rig()
        rig.gu = "NpEW1:0#"
        val status = checkNotNull(GotoMotion.parseStatus(rig.gu))
        assertEquals(1, status.pulseRateSelect)
        assertEquals(10, status.guideRateSelect)
        assertEquals(0, status.errorCode)
        assertEquals(false, rig.probe.poll())
        assertEquals(listOf(":D", ":GU", ":GR", ":GD"), rig.queries)

        for (raw in listOf("pEW1:0", "NpGEW1:0")) {
            rig.gu = raw
            assertEquals(raw, true, rig.probe.poll())
            assertEquals(GotoMotion.Sample.ACTIVE, rig.probe.last)
        }
        for (raw in listOf("NpEW18:", "NpEW1::", "NpEW1:?", "NPEW1:0")) {
            rig.gu = raw
            assertNull(raw, rig.probe.poll())
            assertEquals(GotoMotion.Sample.BLOCKED, rig.probe.last)
        }
        for (raw in listOf("NpEW:10", "NpEW1;0", "NpEW1:", "NpEW1:00", "NpEW1:@")) {
            rig.gu = raw
            assertNull(raw, rig.probe.poll())
            assertEquals(GotoMotion.Sample.NO_STATUS, rig.probe.last)
        }
    }

    @Test fun missingOrMalformedDistanceNeverBecomesAnIdleReading() = runBlocking {
        val rig = Rig()
        for (d in listOf(null, "", " ", ":D", "?", "03:38:17", "NpEW180", "##", "00")) {
            rig.d = d
            assertNull(d, rig.probe.poll())
        }
        for (d in listOf("\u007f", "1")) {
            rig.d = d
            assertEquals(true, rig.probe.poll())
        }
        assertTrue(rig.queries.all { it == ":D" })
    }

    @Test fun rejectPartialStaleOrOutOfRangeCoordinates() = runBlocking {
        val rig = Rig()
        for (ra in listOf(null, "", "1", "10:60", "10:20:", "24:01:00", "NpEW180", "+03*38:17")) {
            rig.ra = ra
            assertNull(ra, rig.probe.poll())
        }
        rig.ra = "03:38.3"
        for (dec in listOf(null, "", "1", "00*60", "+00*29:", "-90*00:01", "03:38:17", "NpEW180")) {
            rig.dec = dec
            assertNull(dec, rig.probe.poll())
        }
        rig.dec = "+00*29"
        assertEquals(false, rig.probe.poll())
    }

    @Test fun comparesBothAxesAndTheWholeStableWindowAcrossRaMidnight() = runBlocking {
        val rig = Rig()
        rig.ra = "23:59:59.9"
        rig.dec = "+89*59:59"
        assertEquals(false, rig.probe.poll())
        rig.ra = "00:00:00.1"
        assertEquals(false, rig.probe.poll())
        rig.ra = "00:01:00"
        assertEquals(true, rig.probe.poll())
        assertEquals(GotoMotion.Sample.DRIFT, rig.probe.last)
        assertEquals(false, rig.probe.poll())
        rig.dec = "+89*59:34"
        assertEquals(false, rig.probe.poll())
        rig.dec = "+89*59:15"
        assertEquals(true, rig.probe.poll())
        rig.probe.reset()
        assertNull(rig.probe.last)
        rig.ra = "12:00:00"
        assertEquals(false, rig.probe.poll())
    }

    @Test fun lateHashAndUnstableCoordinatesCannotTriggerACapture() = runBlocking {
        val rig = Rig()
        var now = 0L
        var calls = 0
        var captures = 0
        val center = GotoCenter(nowMs = { now }, pause = { now += it })
        val result = center.run(54.57, 0.48,
            goto = { _, _ -> GotoCenter.StartResult.Started },
            moving = {
                calls++
                rig.gu = if (calls == 1) "pEW180" else "NpEW180"
                // 先有迟到的 #，再断一次状态，首次消振结束时赤经仍在变化。
                if (calls == 3) rig.gu = null
                if (calls >= 6) rig.ra = "03:38:30"
                rig.probe.poll()
            },
            capture = { ra, dec ->
                captures++
                assertEquals(9, calls)
                GotoCenter.Solved.Ok(ra, dec)
            },
        )
        assertTrue(result is GotoCenter.Result.Centered)
        assertEquals(1, captures)
    }

    @Test fun shortSlewStillRequiresTwoConsecutiveSamplesAfterTheGracePeriod() = runBlocking {
        var time = 0L
        val samples = listOf(null, null, null, false, null, false, false)
        var polls = 0
        val center = GotoCenter(nowMs = { time }, pause = { time += it }, pollMs = 1000)
        assertTrue(center.awaitSlewDone { samples[polls++] })
        assertEquals(samples.size, polls)
    }

    @Test fun lossDuringSettlingNeverStartsAnExposureOrCorrection() = runBlocking {
        for (lost in listOf(":D", ":GU", ":GR", ":GD")) {
            var time = 0L
            var attempts = 0
            val rig = Rig()
            val center = GotoCenter(nowMs = { time }, pause = { time += it })
            val result = center.run(54.57, 0.48,
                goto = { _, _ -> attempts++; GotoCenter.StartResult.Started },
                moving = {
                    rig.d = if (time == 0L) "\u007f" else "#"
                    if (time >= 2000) when (lost) {
                        ":D" -> rig.d = null
                        ":GU" -> rig.gu = null
                        ":GR" -> rig.ra = null
                        ":GD" -> rig.dec = null
                    }
                    rig.probe.poll()
                },
                capture = { _, _ -> error("复查 $lost 失败仍触发拍照") },
            )
            assertTrue(lost, result is GotoCenter.Result.StopUnconfirmed)
            assertEquals(1, attempts)
        }
    }
}
