package com.beichen.guider.ui

import com.beichen.guider.guide.GuideState
import com.beichen.guider.ui.UsbGuideSession.Source
import org.junit.Assert.*
import org.junit.Test

class UsbGuideSessionTest {
    private val session = UsbGuideSession()
    private val requests = mutableListOf<UsbGuideSession.Request>()
    private var stops = 0
    private var failures = 0

    private fun sync(
        state: GuideState = GuideState.GUIDING,
        source: Source? = Source.UVC,
        visible: Boolean = true,
        accepted: Boolean = true,
    ) = session.sync(source, state, visible,
        start = { requests.add(it) && accepted },
        stop = { stops++ },
        unavailable = { failures++ },
    )

    @Test fun onlyStartForSelectedUsbGuideWhileVisible() {
        sync(GuideState.IDLE)
        sync(GuideState.ERROR)
        sync(source = null)
        sync(visible = false)
        assertTrue(requests.isEmpty())
        sync(GuideState.CALIBRATING)
        for (state in listOf(GuideState.ACQUIRING, GuideState.GUIDING, GuideState.STAR_LOST, GuideState.ASSISTANT)) {
            sync(state, visible = false)
            assertSame(requests.single(), session.current)
        }
        sync(GuideState.IDLE, visible = false)
        assertNull(session.current)
        assertEquals(1, stops)
    }

    @Test fun immediateFailureWaitsForReturnOrRestartInsteadOfLooping() {
        sync(accepted = false)
        repeat(5) { sync() }
        assertEquals(1, requests.size)
        assertEquals(1, failures)
        assertNull(session.current)
        session.foreground()
        sync()
        assertSame(requests[1], session.current)
    }

    @Test fun acceptedStartCanStillFailDuringForegroundPromotion() {
        sync()
        val first = requests.single()
        first.onLost()
        first.onLost()
        sync(visible = false)
        assertNull(session.current)
        assertEquals(1, failures)
        sync(GuideState.IDLE)
        sync()
        first.onLost()
        assertSame(requests[1], session.current)
        assertEquals(1, failures)
    }

    @Test fun cameraRemovalOrGuideErrorReleasesProtectionForEitherSource() {
        for (source in Source.entries) {
            sync(source = source)
            assertEquals(source, session.current?.source)
            sync(source = null, visible = false)
            assertNull(session.current)
            sync(source = source)
            sync(GuideState.ERROR, source)
            assertNull(session.current)
        }
        assertEquals(4, stops)
    }

    @Test fun switchingCameraWhileLockedCannotOpenAnotherSession() {
        sync()
        sync(source = Source.ASTRO, visible = false)
        assertNull(session.current)
        assertEquals(1, stops)
        assertEquals(1, requests.size)
        sync(source = Source.ASTRO)
        requests.first().onLost()
        assertEquals(Source.ASTRO, session.current?.source)
        assertEquals(0, failures)
    }
}
