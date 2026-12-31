package com.beichen.guider.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSwipePolicyTest {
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
