package com.beichen.guider.ui

import com.beichen.guider.ui.components.BeichenTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSwipePolicyTest {
    @Test fun horizontalDragsAreDistinctFromDiagonalAndVerticalGestures() {
        assertFalse(HomeSwipePolicy.horizontal(50f, -40f))
        assertFalse(HomeSwipePolicy.horizontal(-36f, 36f))
        assertTrue(HomeSwipePolicy.horizontal(-51f, 40f))
        assertTrue(HomeSwipePolicy.horizontal(120f, -6f))
    }

    @Test fun onlyThreeModulesParticipateAndEachGestureMovesOneStep() {
        val guide = BeichenTab.GUIDER
        val mount = BeichenTab.MOUNT
        val camera = BeichenTab.DSLR
        fun drag(start: BeichenTab, x: Float, speed: Float = 0f, rtl: Boolean = false) =
            HomeSwipePolicy.neighbor(start, x, speed, rtl)
        assertEquals(guide, drag(guide, 200f))
        assertEquals(mount, drag(guide, -500f))
        assertEquals(camera, drag(mount, -50f))
        assertEquals(camera, drag(camera, -100f))
        assertEquals(mount, drag(camera, 80f))
        assertEquals(guide, drag(mount, 50f))
        assertEquals(mount, drag(guide, 90f, rtl = true))
        assertEquals(mount, drag(mount, -20f, -1400f))
        assertEquals(mount, drag(mount, 35f, 100f))
        assertEquals(camera, drag(mount, -34f, -1200f))
        assertEquals(mount, drag(mount, 170f, -900f))
    }

    @Test fun directionLocksOutHorizontalDiagonalAndUpwardDrags() {
        assertFalse(HomeSwipePolicy.downward(-85f, 30f))
        assertFalse(HomeSwipePolicy.downward(40f, 40f))
        assertFalse(HomeSwipePolicy.downward(0f, -120f))
        assertTrue(HomeSwipePolicy.downward(0f, 120f))
        assertTrue(HomeSwipePolicy.downward(-8f, 27f))
    }

    @Test fun downwardAngleThresholdIsSymmetric() {
        for (dx in listOf(-40f, 40f)) {
            assertFalse(HomeSwipePolicy.downward(dx, 50f))
            assertTrue(HomeSwipePolicy.downward(dx, 51f))
        }
    }

    @Test fun dragDistanceAdaptsToShortAndTallScreens() {
        assertTrue(HomeSwipePolicy.commit(78f, 330f, 0f))
        assertFalse(HomeSwipePolicy.commit(70f, 400f, 0f))
        assertTrue(HomeSwipePolicy.commit(110f, 920f, 0f))
    }

    @Test fun flickNeedsEnoughTravelAndReversingCanCancel() {
        assertFalse(HomeSwipePolicy.commit(19f, 380f, 2200f))
        assertFalse(HomeSwipePolicy.commit(52f, 380f, -930f))
        assertTrue(HomeSwipePolicy.commit(52f, 380f, 930f))
        assertFalse(HomeSwipePolicy.commit(135f, 380f, -900f))
    }
}
