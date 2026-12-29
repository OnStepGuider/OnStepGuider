package com.beichen.guider.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonExposureUiTest {
    private val manual = TetherExposureUi(
        timedShutters = listOf(1.0 / 8000, 0.4, 0.8, 30.0),
        maxTimed = 30.0,
        supportsBulb = false,
        inBulb = false,
        bodySeconds = 0.8,
        bulbSeconds = null,
        allowUnknownShutter = true,
    )

    @Test fun usesReportedShutterStepsAndRejectsUnconfirmedDialChanges() {
        assertEquals(manual.timedShutters, manual.dialSeconds())
        assertTrue(manual.ready("0.8"))
        assertFalse(manual.ready("0.4"))
        assertFalse(manual.ready(""))
        assertFalse(manual.ready("60"))
    }

    @Test fun unknownShutterOnlyAllowsBodyControlledManualExposure() {
        val unknown = manual.copy(timedShutters = emptyList(), bodySeconds = null)
        assertTrue(unknown.dialSeconds().isEmpty())
        assertTrue(unknown.ready(""))
        assertFalse(unknown.ready("1"))
        assertFalse(unknown.copy(inBulb = true).ready(""))
        assertEquals(listOf(0.8), manual.copy(timedShutters = emptyList()).dialSeconds())
    }

    @Test fun physicalBulbOnConnectRequiresExplicitDuration() {
        val bulb = manual.copy(inBulb = true, supportsBulb = true, bodySeconds = null)
        assertNull(bulb.seconds)
        assertFalse(bulb.ready(""))
        assertFalse(bulb.ready("60"))
        assertTrue(60.0 in bulb.dialSeconds())
        for (invalid in listOf(0.0, 30.0, 3601.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(bulb.copy(bulbSeconds = invalid).seconds)
        }
    }

    @Test fun customBulbDurationRequiresMatchingModeAndCapability() {
        val bulb = manual.copy(inBulb = true, supportsBulb = true, bodySeconds = null, bulbSeconds = 45.5)
        assertTrue(bulb.ready("45.50"))
        assertFalse(bulb.ready("60"))
        assertTrue(45.5 in bulb.dialSeconds())
        assertFalse(bulb.copy(supportsBulb = false).ready("45.5"))
        assertFalse(manual.copy(bulbSeconds = 45.5).ready("45.5"))
    }

    @Test fun fujiTetherAlwaysReturnsJpegToPhoneAndEosRetainsItsStorageChoice() {
        for (saveToPhone in listOf(false, true)) {
            val fuji = TetherStorage.resolve(fuji = true, saveToPhone = saveToPhone)
            assertTrue(fuji.phone)
            assertEquals("手机 JPEG", fuji.label)
            assertEquals("手机", fuji.compact)
            val eos = TetherStorage.resolve(fuji = false, saveToPhone = saveToPhone)
            assertEquals(saveToPhone, eos.phone)
            assertEquals(if (saveToPhone) "卡+手机" else "存储卡", eos.label)
        }
    }

    @Test fun fujiOneHourTimedShutterDoesNotRequireBulbOrInheritItsDuration() {
        val timed = manual.copy(
            timedShutters = listOf(30.0, 60.0, 900.0, 3600.0), maxTimed = 3600.0,
            bodySeconds = 3600.0, bulbSeconds = 90.0, allowUnknownShutter = false,
        )
        assertEquals(timed.timedShutters, timed.dialSeconds())
        assertTrue(timed.ready("3600"))
        assertFalse(timed.ready("90"))
        assertFalse(timed.copy(bodySeconds = null).ready(""))
    }

    @Test fun fujiPhysicalBulbRequiresRemoteSupportAndDoesNotOfferTimedPositions() {
        val b = manual.copy(timedShutters = emptyList(), inBulb = true, bodySeconds = null, allowUnknownShutter = false)
        assertTrue(b.dialSeconds().isEmpty())
        assertFalse(b.ready(""))
        assertFalse(b.copy(bulbSeconds = 120.0).ready("120"))
        val available = b.copy(supportsBulb = true)
        assertTrue(available.dialSeconds().first() > available.maxTimed)
        assertFalse(available.ready("120"))
        assertTrue(available.copy(bulbSeconds = 120.0).ready("120"))
    }
}
