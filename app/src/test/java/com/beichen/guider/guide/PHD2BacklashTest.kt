package com.beichen.guider.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PHD2 BacklashTool 计算移植（PHD2Backlash.kt）的单元测试 */
class PHD2BacklashTest {

    private fun constantNorthMoves(count: Int, step: Double) = List(count) { step }

    @Test
    fun noBacklashReportsZero() {
        // 北向每步 5px（500ms → 0.01px/ms）；南向每步立刻 -5px，无空程
        val north = constantNorthMoves(10, 5.0)
        val south = ArrayList<Double>()
        var p = 50.0
        south.add(p)
        repeat(10) { p -= 5.0; south.add(p) }
        val r = computeBacklashFromTraces(north, south, 500, 0.0)
        assertTrue(r.valid)
        assertEquals(0.0, r.backlashPx, 0.25)
        assertEquals(0, r.backlashMs)
        assertEquals(0.01, r.northRatePxPerMs, 1e-6)
    }

    @Test
    fun twoPulseBacklashIsDetected() {
        // 北向每步 5px；往南前两针都在吃空程（0px），之后每步 -5px → 10px 空程
        val north = constantNorthMoves(10, 5.0)
        val south = ArrayList<Double>()
        var p = 50.0
        south.add(p)
        repeat(2) { south.add(p) }
        repeat(8) { p -= 5.0; south.add(p) }
        val r = computeBacklashFromTraces(north, south, 500, 0.0)
        assertTrue(r.valid)
        // PHD2 公式（expected=0.9×中位数）输出 4×4.5 - 10 = 8px，对应 800ms
        assertEquals(8.0, r.backlashPx, 1e-6)
        assertEquals(800, r.backlashMs)
        assertEquals(0.01, r.northRatePxPerMs, 1e-6)
    }

    @Test
    fun insufficientSamplesInvalid() {
        val r = computeBacklashFromTraces(listOf(5.0, 5.0), listOf(0.0, 0.0), 500, 0.0)
        assertFalse(r.valid)
        assertEquals(0.0, r.backlashPx, 1e-9)
    }

    @Test
    fun neverMovesSouthInvalid() {
        val north = constantNorthMoves(5, 5.0)
        val south = List(6) { 50.0 } // 一直不动
        val r = computeBacklashFromTraces(north, south, 500, 0.0)
        assertFalse(r.valid)
        assertTrue(r.note.contains("南向"))
    }

    @Test
    fun medianOfEvenAndOdd() {
        assertEquals(3.0, medianOf(listOf(1.0, 2.0, 3.0, 4.0, 5.0)), 1e-9)
        assertEquals(2.5, medianOf(listOf(4.0, 1.0, 2.0, 3.0)), 1e-9)
        assertEquals(0.0, medianOf(emptyList()), 1e-9)
    }
}
