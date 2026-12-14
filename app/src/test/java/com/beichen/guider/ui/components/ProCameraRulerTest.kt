package com.beichen.guider.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ProCameraRulerTest {

    private val shutterOpts = listOf(
        CameraDialOption("0.004", "1/250"),
        CameraDialOption("0.0167", "1/60"),
        CameraDialOption("1", "1"),
        CameraDialOption("5", "5"),
        CameraDialOption("15", "15"),
        CameraDialOption("30", "30"),
        CameraDialOption("60", "60"),
        CameraDialOption("120", "120"),
        CameraDialOption("300", "300"),
    )

    @Test
    fun findNearestDialIndex_matchesExactAndLogNearest() {
        assertEquals(6, findNearestDialIndex(shutterOpts, "60"))
        assertEquals(0, findNearestDialIndex(shutterOpts, "0.004"))
        // 45s is closer logarithmically to 30s or 60s (ln(45)-ln(30)=0.405, ln(60)-ln(45)=0.288 -> 60s)
        assertEquals(6, findNearestDialIndex(shutterOpts, "45"))
        // 2s is closer logarithmically to 1s (0.693) vs 5s (0.916) -> 1s
        assertEquals(2, findNearestDialIndex(shutterOpts, "2"))
        // Out of range clamps gracefully to ends
        assertEquals(8, findNearestDialIndex(shutterOpts, "900"))
        assertEquals(0, findNearestDialIndex(shutterOpts, "0.0001"))
    }

    @Test
    fun findNearestDialIndex_handlesEmptyAndNonNumeric() {
        assertEquals(0, findNearestDialIndex(emptyList(), "60"))
        assertEquals(0, findNearestDialIndex(shutterOpts, "invalid"))
    }
}
