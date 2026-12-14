package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

/**
 * 验证 altAz() 与其逆变换 raDecFromAltAz() 严格互逆，以及限位 GOTO 返回码解析。
 */
class SkyAltAzRoundTripTest {

    private fun sep(a: Double, b: Double): Double = abs(SkyMath.norm180(a - b))

    @Test
    fun altAz_roundTrip_northHemisphere() {
        val cases = listOf(
            doubleArrayOf(120.0, 55.0, 6.0, 30.0),
            doubleArrayOf(45.0, 10.0, 18.0, 0.0),
            doubleArrayOf(250.0, 70.0, 3.0, 45.0),
        )
        for (c in cases) {
            val ra = c[0]; val dec = c[1]; val lst = c[2]; val lat = c[3]
            val (alt, az) = SkyMath.altAz(ra, dec, lst, lat)
            val (ra2, dec2) = SkyMath.raDecFromAltAz(alt, az, lst, lat)
            assertEquals("RA roundtrip ra=$ra", 0.0, sep(ra2, ra), 1e-6)
            assertEquals("Dec roundtrip dec=$dec", dec, dec2, 1e-6)
        }
    }

    @Test
    fun altAz_roundTrip_southHemisphere() {
        val ra = 90.0; val dec = -30.0; val lst = 20.0; val lat = -35.0
        val (alt, az) = SkyMath.altAz(ra, dec, lst, lat)
        val (ra2, dec2) = SkyMath.raDecFromAltAz(alt, az, lst, lat)
        assertEquals(0.0, sep(ra2, ra), 1e-6)
        assertEquals(dec, dec2, 1e-6)
    }

    @Test
    fun gotoResult_limitCodes() {
        assertEquals(true, com.beichen.guider.onstep.MountCmd.gotoResult("1")!!.isLimit)
        assertEquals(true, com.beichen.guider.onstep.MountCmd.gotoResult("2")!!.isLimit)
        assertEquals(true, com.beichen.guider.onstep.MountCmd.gotoResult("6")!!.isLimit)
        assertEquals(false, com.beichen.guider.onstep.MountCmd.gotoResult("0")!!.isLimit)
        assertEquals(null, com.beichen.guider.onstep.MountCmd.gotoResult(""))
        // 带 # 或空白的固件回包也要能解析
        assertEquals(true, com.beichen.guider.onstep.MountCmd.gotoResult(" 1# ")!!.isLimit)
    }
}
