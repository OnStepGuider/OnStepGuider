package com.beichen.guider.guide

import com.beichen.guider.guide.DarkFrameManager.MasterDark
import java.util.concurrent.CancellationException
import kotlin.math.pow
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class DefectMapBuilderTest {
    private fun dark(w: Int, h: Int, bits: Int, pixel: (Int) -> Int): MasterDark {
        val bytes = ByteArray(w * h * if (bits == 0) 1 else 2)
        for (i in 0 until w * h) {
            val value = pixel(i)
            if (bits == 0) bytes[i] = value.toByte() else {
                bytes[2 * i] = value.toByte()
                bytes[2 * i + 1] = (value ushr 8).toByte()
            }
        }
        return MasterDark(w, h, 1250, 90, 1, 10, bytes, 1234L, bits, "sensor", "guide")
    }

    @Test fun repeatedOffsetsAtEdgesAndAdjacentPixelsSurviveAcrossBitDepths() {
        for (bits in listOf(0, 8, 10, 12, 14, 16)) {
            val quantum = if (bits == 0) 1 else 1 shl (16 - bits)
            val pedestal = if (bits == 0) 128 else 32768
            val hot = intArrayOf(0, 1, 63, 4095)
            val cold = intArrayOf(2020, 4032)
            val master = dark(64, 64, bits) { i ->
                pedestal + quantum * when (i) {
                    in hot -> 5
                    in cold -> -5
                    47 -> 1
                    48 -> -1
                    else -> 0
                }
            }
            val before = master.data.clone()
            val map = DefectMapBuilder.build(master)
            assertEquals(master.key, map.key)
            assertArrayEquals("hot $bits", hot, map.hot)
            assertArrayEquals("cold $bits", cold, map.cold)
            assertArrayEquals(before, master.data)
        }
    }

    @Test fun coldAndHotSensitivityAreIndependent() {
        val master = dark(64, 64, 0) {
            when (it) {
                500 -> 135
                700 -> 105
                else -> if (it % 2 == 0) 116 else 124
            }
        }
        val hot = DefectMapBuilder.build(master, hotAggression = 30)
        assertArrayEquals(intArrayOf(500), hot.hot)
        assertTrue(hot.cold.isEmpty())
        val cold = DefectMapBuilder.build(master, coldAggression = 30)
        assertTrue(cold.hot.isEmpty())
        assertArrayEquals(intArrayOf(700), cold.cold)
    }

    @Test fun slidingMedianMatchesSortedClippedWindowsOnGradientAndSmallSensors() {
        for ((w, h) in listOf(7 to 5, 16 to 31, 47 to 40, 64 to 51)) {
            val values = IntArray(w * h) { 32000 + it % w * 10 + it / w * 3 }
            for (i in values.indices step 359) values[i] += if (i % 2 == 0) 970 else -650
            val mean = values.average()
            val sigma = sqrt(values.sumOf { (it - mean).pow(2) } / values.size)
            val limit = (sigma * 2.0.pow(2.4)).toInt()
            val hot = mutableListOf<Int>()
            val cold = mutableListOf<Int>()
            for (i in values.indices) {
                val x = i % w
                val y = i / w
                val window = IntArray(31 * 31)
                var n = 0
                for (j in maxOf(0, y - 15)..minOf(h - 1, y + 15))
                    for (k in maxOf(0, x - 15)..minOf(w - 1, x + 15)) window[n++] = values[j * w + k]
                window.sort(0, n)
                val delta = values[i] - window[n / 2]
                if (delta >= limit) hot.add(i)
                if (delta <= -limit) cold.add(i)
            }
            val map = DefectMapBuilder.build(dark(w, h, 16) { values[it] })
            assertArrayEquals(hot.toIntArray(), map.hot)
            assertArrayEquals(cold.toIntArray(), map.cold)
        }
    }

    @Test fun uniformFieldIsEmptyButDenseMapsAndInvalidInputsAreRejected() {
        val master = dark(2, 2, 0) { 15 }
        val map = DefectMapBuilder.build(master)
        assertTrue(map.hot.isEmpty() && map.cold.isEmpty())
        val dense = dark(64, 64, 0) { if (it % 3 == 0) 200 else 40 }
        assertThrows(IllegalArgumentException::class.java) { DefectMapBuilder.build(dense, 100, 100) }
        assertThrows(IllegalArgumentException::class.java) { DefectMapBuilder.build(master, -1, 10) }
        assertThrows(IllegalArgumentException::class.java) { DefectMapBuilder.build(master, 10, 101) }
        for (invalid in listOf(master.copy(data = ByteArray(3)), master.copy(wideBits = 7),
            master.copy(frameCount = 0), master.copy(width = 1, height = 4))) {
            assertThrows(IllegalArgumentException::class.java) { DefectMapBuilder.build(invalid) }
        }
    }

    @Test fun cancellationDoesNotReturnAPartialMap() {
        var checks = 0
        val master = dark(128, 128, 16) { 4000 + it % 5 }
        assertThrows(CancellationException::class.java) {
            DefectMapBuilder.build(master) {
                if (++checks == 5) throw CancellationException()
            }
        }
    }
}
