package com.beichen.guider.sky

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkySiteLocationTest {
    @Test
    fun onlyFreshMonotonicTimestampsAreAccepted() {
        val fix = SkySiteFix(31.2304, 121.4737, 60_000L)
        assertTrue(fix.usableAt(60_000L))
        assertTrue(fix.usableAt(90_000L))
        assertFalse(fix.usableAt(90_001L))
        assertFalse(fix.usableAt(59_999L))
        assertFalse(fix.copy(elapsedMs = 0L).usableAt(500L))
    }

    @Test
    fun supportsBothHemispheresAndRejectsInvalidPositions() {
        val fix = SkySiteFix(-33.8688, 151.2093, 55_000L)
        assertTrue(fix.usableAt(56_000L))
        assertTrue(fix.copy(longitude = -118.2437).usableAt(56_000L))
        assertTrue(fix.copy(latitude = 0.0, longitude = 0.0).usableAt(56_000L))
        assertFalse(fix.copy(latitude = Double.NaN).usableAt(56_000L))
        assertFalse(fix.copy(latitude = 91.0).usableAt(56_000L))
        assertFalse(fix.copy(longitude = -181.0).usableAt(56_000L))
    }
}
