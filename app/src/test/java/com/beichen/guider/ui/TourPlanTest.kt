package com.beichen.guider.ui

import org.junit.Assert.*
import org.junit.Test

class TourPlanTest {
    @Test fun stableProgressEvenWhenCameraChanges() {
        val normal = TourPlan(false)
        val astro = TourPlan(true)
        val uvc = TourPlan(false, uvc = true)
        val ids = normal.stops.map { it.target }
        assertEquals(ids.distinct(), ids)
        assertEquals(ids, astro.stops.map { it.target })
        assertEquals(ids, uvc.stops.map { it.target })
        assertNotEquals(cameraTour, astroCameraTour)
        for (plan in listOf(normal, astro, uvc)) {
            for ((i, step) in plan.stops.withIndex()) {
                assertEquals(i, plan.resume(step.target))
                assertTrue(step.title.isNotBlank() && step.body.isNotBlank())
                assertTrue(step in plan.chapterOf(step).stops)
            }
            listOf(null, "", "done", "removed").forEach { assertEquals(0, plan.resume(it)) }
        }
    }

    @Test fun guideFromSetupToCaptureCoversAllPagesAndSettings() {
        val plan = TourPlan(false)
        assertTrue(plan.stops.any { it.target == "tool.问题反馈" })
        assertFalse(plan.stops.any { it.target == "tool.观测仿真" })
        assertEquals(TourPage.entries.toSet(), plan.chapters.map { it.page }.toSet())
        assertEquals((0..4).toList(), plan.stops.mapNotNull { it.settingsTab })
        assertTrue(plan.chapters.all { it.stops.isNotEmpty() })
        val workflow = listOf("link", "mount.location", "tool.三点极轴", "sky.search", "pick", "start", "camera.capture")
        assertEquals(workflow, plan.stops.map { it.target }.filter { it in workflow })
    }
}
