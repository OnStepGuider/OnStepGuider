package com.beichen.guider.onstep

import org.junit.Assert.*
import org.junit.Test

class ObservedPointingTest {
    private var now = 0L
    private val cache = ObservedPointing { now }
    private val connection = Any()

    @Test fun requiresAValidPairOnTheSameConnection() {
        cache.record(connection, false, OnStepCmd.RA, "01:22:11#")
        cache.record(Any(), false, OnStepCmd.DEC, "+00*30:22")
        assertNull(cache.read(connection, false))
        cache.record(connection, true, OnStepCmd.DEC, "+00*30:22")
        assertNull(cache.read(connection, false))
        cache.record(connection, false, OnStepCmd.DEC, "+91*30:22")
        assertNull(cache.read(connection, false))
        cache.record(connection, false, OnStepCmd.DEC, "-23*00:48#")
        now += 25_100
        assertEquals(MountPointing("01:22:11", "-23°00:48", 25L), cache.read(connection, false))
        assertNull(cache.read(connection, true))
        assertNull(cache.read(Any(), false))
    }

    @Test fun neverMixesUnrelatedResponsesOrOldSamples() {
        cache.record(connection, false, OnStepCmd.RA, "22:00:00")
        now += 5_000
        cache.record(connection, false, OnStepCmd.DEC, "+23*12")
        cache.record(connection, false, OnStepCmd.RA, "22:99:00")
        cache.record(connection, false, OnStepCmd.STATUS, "22:00:00")
        assertNull(cache.read(connection, false))
        cache.record(connection, false, OnStepCmd.RA, "23:00.1")
        assertEquals(MountPointing("23:00.1", "+23°12", 0L), cache.read(connection, false))
    }
}
