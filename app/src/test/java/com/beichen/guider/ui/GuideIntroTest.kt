package com.beichen.guider.ui

import com.beichen.guider.guide.GuideState
import org.junit.Assert.*
import org.junit.Test

class GuideIntroTest {
    @Test fun noEquipmentProvidesGuideWithoutAutomaticallyConnecting() {
        val status = GuideIntro()
        assertEquals(GuideEntry.INTRO, status.entry)
        assertEquals(GuideStep.CAMERA, status.step)
        assertTrue(status.canTryDemo)
    }

    @Test fun supportsEitherConnectionOrderAndLostCamera() {
        val camera = GuideIntro(camera = true)
        assertEquals(GuideEntry.MOUNT, camera.entry)
        assertFalse(camera.canTryDemo)
        val mount = GuideIntro(mount = true, selected = true)
        assertEquals(GuideEntry.CAMERA, mount.entry)
        assertFalse(mount.canTryDemo)
        assertEquals(GuideStep.CAMERA, mount.step)
    }

    @Test fun noStarsDoesNotSuggestAutoSelectionButExistingGuideWorkflowRemainsAvailable() {
        val status = GuideIntro(camera = true, mount = true)
        assertEquals(GuideStep.STAR, status.step)
        assertEquals("查看画面", status.action)
        assertEquals(GuideEntry.START, status.entry)
        assertEquals("自动选星", status.copy(stars = 3).action)
        val locked = status.copy(stars = 3, selected = true)
        assertEquals(GuideStep.START, locked.step)
        assertTrue(locked.instruction.contains("自动校准"))
        assertTrue(locked.copy(calibrated = true).instruction.contains("已有校准"))
    }

    @Test fun activeSessionsAndStarLossKeepStopButtonEvenIfFrameGoesStale() {
        for (state in listOf(GuideState.GUIDING, GuideState.ACQUIRING, GuideState.CALIBRATING,
            GuideState.STAR_LOST, GuideState.ASSISTANT)) {
            val status = GuideIntro(state = state)
            assertEquals(GuideStep.ACTIVE, status.step)
            assertFalse(status.canTryDemo)
            assertNull(status.entry)
        }
    }

    @Test fun assistantRequiresLiveEquipmentButSelectsItsOwnStar() {
        val ready = GuideIntro(camera = true, mount = true)
        assertTrue(ready.canMeasure)
        assertTrue(ready.copy(selected = true).canMeasure)
        assertTrue(ready.copy(state = GuideState.ERROR).canMeasure)
        assertFalse(ready.copy(camera = false).canMeasure)
        assertFalse(ready.copy(mount = false).canMeasure)
        for (state in GuideState.entries - setOf(GuideState.IDLE, GuideState.ERROR)) {
            assertFalse(ready.copy(state = state).canMeasure)
        }
    }
}
