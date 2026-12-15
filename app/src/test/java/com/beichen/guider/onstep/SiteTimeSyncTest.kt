package com.beichen.guider.onstep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连接后时间/坐标一致性检查的解析与对比回归测试。
 * 语义依据：MAXESP4 固件 Site.command.cpp（本地时间+偏移=UTC；经度东经为负）。
 */
class SiteTimeSyncTest {

    @Test
    fun parseUtcOffset_followsOnStepSign() {
        // 东八区在 OnStep 里是 -08（本地时间 + (-8) = UTC）
        assertEquals(-8.0, SiteTimeSync.parseUtcOffset("-08")!!, 1e-9)
        assertEquals(-8.0, SiteTimeSync.parseUtcOffset("-08#")!!, 1e-9)
        assertEquals(-5.5, SiteTimeSync.parseUtcOffset("-05:30")!!, 1e-9)
        assertEquals(+5.75, SiteTimeSync.parseUtcOffset("+05:45")!!, 1e-9)
        assertEquals(0.0, SiteTimeSync.parseUtcOffset("+00")!!, 1e-9)
        assertNull(SiteTimeSync.parseUtcOffset(null))
        assertNull(SiteTimeSync.parseUtcOffset("garbage"))
    }

    @Test
    fun parseHms_and_siteAngle() {
        assertEquals(9 * 3600 + 58 * 60 + 16, SiteTimeSync.parseHms("09:58:16"))
        assertEquals(9 * 3600 + 58 * 60, SiteTimeSync.parseHms("09:58"))
        assertEquals(33 + 42.0 / 60, SiteTimeSync.parseSiteAngle("+33*42")!!, 1e-9)
        assertEquals(-(118 + 16.0 / 60), SiteTimeSync.parseSiteAngle("-118*16")!!, 1e-9)
        assertNull(SiteTimeSync.parseSiteAngle("x"))
    }

    private fun mount(
        time: String? = "09:58:20", date: String? = "12/15/26",
        utc: String? = "-08", lat: String? = "+33*42", lon: String? = "-118*16",
    ) = SiteTimeSync.MountSnapshot(time, date, utc, lat, lon)

    private fun phone(
        timeSec: Int = 9 * 3600 + 58 * 60 + 10, date: String = "12/15/26", utc: Double = -8.0,
    ) = SiteTimeSync.PhoneSnapshot(timeSec, date, utc)

    @Test
    fun allConsistent_noMismatch() {
        // 手机坐标 (33.7N, 118.2667E) => OnStep 经度 -118.2667（东经为负）
        val lat = 33 + 42.0 / 60
        val lonEast = 118 + 16.0 / 60
        val r = SiteTimeSync.compare(mount(), phone(), lat to lonEast)
        assertFalse(r.timeMismatch)
        assertFalse(r.coordMismatch)
        assertFalse(r.anyMismatch)
        assertTrue(r.hasPhoneCoord)
    }

    @Test
    fun onlyTimeDiffers_reportsTimeOnly() {
        val lat = 33 + 42.0 / 60
        val lonEast = 118 + 16.0 / 60
        // 时间差 2 小时，坐标一致
        val r = SiteTimeSync.compare(mount(time = "11:58:20"), phone(), lat to lonEast)
        assertTrue(r.timeMismatch)
        assertFalse(r.coordMismatch)
    }

    @Test
    fun onlyCoordDiffers_reportsCoordOnly() {
        // 只有手机坐标不同（北京），时间一致
        val r = SiteTimeSync.compare(mount(), phone(), 39.9 to 116.4)
        assertFalse(r.timeMismatch)
        assertTrue(r.coordMismatch)
    }

    @Test
    fun utcOffsetDifference_aloneTriggersTimeMismatch() {
        // 时间/日期都一样，但 UTC 偏移不同（手机 -8，赤道仪 +8）→ 时间项告警
        val r = SiteTimeSync.compare(mount(utc = "+08"), phone())
        assertTrue(r.timeMismatch)
    }

    @Test
    fun noPhoneCoord_doesNotClaimCoordMismatch() {
        val r = SiteTimeSync.compare(mount(), phone(), null)
        assertFalse(r.hasPhoneCoord)
        assertFalse(r.coordMismatch)
    }

    @Test
    fun missingMountData_neverClaimsMismatch() {
        // 赤道仪没回报坐标就不该误报
        val r = SiteTimeSync.compare(mount(lat = null, lon = null), phone(), 33.7 to 118.26)
        assertFalse(r.coordMismatch)
    }

    @Test
    fun syncCommands_useCorrectSignsAndFormat() {
        val loc = SiteTimeSync.LocatedPhone(
            phone(timeSec = 9 * 3600 + 58 * 60 + 10, date = "12/15/26", utc = -8.0),
            latDeg = 33.7, lonDegEast = 118 + 16.0 / 60,
        )
        val cmds = SiteTimeSync.syncCommands(loc)
        assertEquals(5, cmds.size)
        assertEquals(":St+33*42", cmds[0])
        // 手机东经 118.2667° -> OnStep 西经 -118*16
        assertEquals(":Sg-118*16", cmds[1])
        assertEquals(":SG-08", cmds[2])
        assertEquals(":SC12/15/26", cmds[3])
        assertEquals(":SL09:58:10", cmds[4])
    }

    @Test
    fun halfHourTimezone_formatsWithMinutes() {
        assertEquals("-05:30", SiteTimeSync.formatUtcOffset(-5.5))
        assertEquals("+05:45", SiteTimeSync.formatUtcOffset(5.75))
    }
}
