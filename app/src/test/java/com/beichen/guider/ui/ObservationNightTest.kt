package com.beichen.guider.ui

import com.beichen.guider.polar.NinaAstro
import com.beichen.guider.sky.SkySiteFix
import java.time.Instant
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class ObservationNightTest {
    private val utc = TimeZone.getTimeZone("UTC")

    @Test fun returningFromSkyKeepsThePhoneFixDuringRefreshAndTimeout() {
        val old = SkySiteFix(33.6, 118.1, 1_000)
        assertFalse(old.usableAt(32_000)) // 星图同步仍要求 30 秒内的新定位。
        val returning = homeSiteFix(old, null, 32_000, true)
        assertEquals(old, returning)
        assertEquals(old, homeSiteFix(returning, null, 47_000, true))
        val fresh = SkySiteFix(34.2, 118.2, 48_000)
        assertEquals(fresh, homeSiteFix(old, fresh, 48_000, true))
    }

    @Test fun coldStartKeepsARecentApproximatePhoneLocationWhileWaitingForUpdates() {
        val cached = SkySiteFix(33.6, 118.1, 1_000L)
        val now = 10 * 60_000L + 1_000
        assertFalse(cached.usableAt(now)) // 不能拿旧坐标给星图做即时同步
        assertEquals(cached, homeSiteFix(null, cached, now, true))
        assertEquals(cached, homeSiteFix(cached, null, now + 15_000L, true))
        assertNull(homeSiteFix(null, cached, now, false))
        assertNull(homeSiteFix(null, cached, 1_801_001L, true))
        val newer = cached.copy(latitude = 35.0, elapsedMs = now - 100)
        assertEquals(newer, homeSiteFix(newer, cached, now, true))
        assertEquals(newer, homeSiteFix(cached, newer, now, true))
        assertNull(homeSiteFix(null, cached.copy(longitude = 180.1), now, true))
        assertNull(homeSiteFix(null, cached.copy(elapsedMs = now + 1), now, true))
    }

    @Test fun homeFixCannotOutlivePermissionOrTheOriginalTimestamp() {
        val fix = SkySiteFix(33.6, 118.1, 1_000)
        assertNull(homeSiteFix(fix, fix, 1_000, false))
        assertNull(homeSiteFix(fix, null, 999, true))
        assertNull(homeSiteFix(fix.copy(latitude = Double.NaN), null, 1_000, true))
        assertEquals(fix, homeSiteFix(fix, null, 1_801_000, true))
        assertNull(homeSiteFix(fix, null, 1_801_001, true))
    }

    private val equator = NinaAstro.Site(0.0, 0.0)
    private fun at(time: String) = Instant.parse("${time}:00Z").toEpochMilli()

    @Test fun unavailableLocationKeepsMoonAndShowsPlaceholderRatherThanPolarConditions() {
        assertEquals("天文黑夜   --", darkWindowLabel(null))
        assertEquals("天文黑夜   19:10–04:32", darkWindowLabel("19:10–04:32"))
        assertEquals("暂无天文黑夜", darkWindowLabel("暂无天文黑夜"))
        assertEquals("持续天文黑夜", darkWindowLabel("持续天文黑夜"))
    }

    @Test fun noSiteShowsOnlyMoonAndDistinguishesWaxingFromWaning() {
        val eclipse = observationNight(at("2024-04-08T18:00"), null, utc)
        assertNull(eclipse.darkWindow)
        assertEquals("新月", eclipse.moonName)
        assertEquals(0, eclipse.illuminationPercent)
        val full = observationNight(at("2024-04-23T23:00"), null, utc)
        assertEquals("满月", full.moonName)
        assertEquals(100, full.illuminationPercent)
        assertEquals("上弦月", observationNight(at("2024-04-15T19:00"), null, utc).moonName)
        assertEquals("下弦月", observationNight(at("2024-05-01T11:00"), null, utc).moonName)
    }

    @Test fun equinoxShowsTheSameWindowBeforeDuskAndAfterMidnight() {
        val next = observationNight(at("2024-03-20T12:00"), equator, utc)
        val current = observationNight(at("2024-03-21T03:00"), equator, utc)
        assertEquals(next.darkWindow, current.darkWindow)
        // 春分赤道约为真太阳时 19:12 到 04:48，格林尼治平太阳时晚约 7 分钟。
        val (start, end) = next.darkWindow!!.split("–")
        assertTrue(start in "19:17".."19:21")
        assertTrue(end in "04:53".."04:57")
    }

    @Test fun eachEndpointUsesItsOwnDaylightSavingOffset() {
        val ny = TimeZone.getTimeZone("America/New_York")
        val time = at("2024-03-09T15:00")
        // 西经 60° 的天文黑夜跨越纽约切换夏令时的时刻（07:00 UTC）。
        val west = NinaAstro.Site(0.0, -60.0)
        val before = observationNight(time, west, utc).darkWindow!!
        val after = observationNight(time, west, ny).darkWindow!!
        assertEquals(before.substring(0, 2).toInt() - 5, after.substring(0, 2).toInt())
        assertEquals(before.substring(6, 8).toInt() - 4, after.substring(6, 8).toInt())
    }

    @Test fun polarSummerAndContinuousDarknessHaveNoInventedTimes() {
        val north = NinaAstro.Site(89.0, 0.0)
        assertEquals("暂无天文黑夜", observationNight(at("2024-06-21T00:00"), north, utc).darkWindow)
        assertEquals("持续天文黑夜", observationNight(at("2024-12-21T00:00"), north, utc).darkWindow)
    }
}
