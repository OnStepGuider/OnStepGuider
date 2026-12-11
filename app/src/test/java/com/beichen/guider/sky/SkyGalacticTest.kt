package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 银河贴图的坐标换算：贴图按银道坐标排布，必须先用 IAU 的银极/银心点位旋转过去，
 * 否则整条银河带会歪到别的天区（用户一眼就能看出来）。
 */
class SkyGalacticTest {

    private fun d(a: Double, b: Double) = abs(SkyMath.norm180(a - b))

    @Test
    fun 银心落在银经零度零纬() {
        val (l, b) = SkyMath.equatorialToGalactic(SkyMath.GAL_CENTER_RA, SkyMath.GAL_CENTER_DEC)
        assertEquals(0.0, d(l, 0.0), 0.2)
        assertEquals(0.0, b, 0.2)
    }

    @Test
    fun 银河北极给出银纬九十度() {
        val (_, b) = SkyMath.equatorialToGalactic(SkyMath.GAL_POLE_RA, SkyMath.GAL_POLE_DEC)
        assertEquals(90.0, b, 0.2)
    }

    @Test
    fun 大麦哲伦云在银经280度银纬负33度() {
        // 公开星表：LMC = RA 5h23.6m、Dec −69°45′
        val ra = (5 + 23.6 / 60.0) * 15.0
        val dec = -(69 + 45 / 60.0)
        val (l, b) = SkyMath.equatorialToGalactic(ra, dec)
        assertEquals(280.5, l, 1.5)
        assertEquals(-32.9, b, 1.5)
    }

    @Test
    fun 银经90度对应天鹅座方向() {
        // 银经 90° / 银纬 0° ≈ RA 318°、Dec +48.3°（天鹅座），正向换算回去应还原
        val (l, b) = SkyMath.equatorialToGalactic(318.0, 48.3)
        assertTrue("l=${l} 应接近 90", abs(SkyMath.norm180(l - 90.0)) < 3.0)
        assertTrue("b=$b 应接近 0", abs(b) < 3.0)
    }

    @Test
    fun 贴图uv把银心放在中央() {
        val (u, v) = SkyMath.galacticUv(0.0, 0.0)
        assertEquals(0.5, u, 0.001)
        assertEquals(0.5, v, 0.001)
    }
}
