package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkySearchTest {

    @Test
    fun 搜索太阳返回太阳并标记为危险目标() {
        val now = 1765344000000L   // 2026-12-10 12:00 UTC
        val res = SkySearch.search("太阳", 5, now)
        assertTrue("搜索结果不应为空", res.isNotEmpty())
        assertEquals("太阳", res.first().name)
        assertTrue("太阳必须标记为 dangerous", res.first().dangerous)

        val sun = SkySolar.sun(SkySolar.jdFromUnix(now))
        assertEquals(sun.raDeg, res.first().ra, 1e-9)
        assertEquals(sun.decDeg, res.first().dec, 1e-9)
    }

    @Test
    fun 月亮和英文太阳别名也能搜到() {
        val now = 1765344000000L
        assertTrue(SkySearch.search("月亮", 5, now).any { it.name == "月亮" })
        assertTrue(SkySearch.search("moon", 5, now).any { it.name == "月亮" })
        assertTrue(SkySearch.search("sun", 5, now).any { it.name == "太阳" })
    }

    @Test
    fun 七大行星支持中文英文和拼音搜索() {
        val now = 1765344000000L
        val queries = listOf(
            "木星", "Jupiter", "muxing", "金星", "venus", "jinxing",
            "火星", "Mars", "土星", "Saturn", "水星", "Mercury",
            "天王星", "Uranus", "海王星", "Neptune", "荧惑", "岁星"
        )
        for (q in queries) {
            assertTrue("应能搜到「$q」", SkySearch.search(q, 8, now).any { it.sub.contains("行星") })
        }

        // 搜索结果和星图绘制用同一套轨道计算
        val jupiter = SkySearch.search("木星", 5, now).first { it.name == "木星" }
        val body = SkySolar.planets(SkySolar.jdFromUnix(now))[3]
        assertEquals(body.raDeg, jupiter.ra, 1e-9)
        assertEquals(body.decDeg, jupiter.dec, 1e-9)
    }
}
