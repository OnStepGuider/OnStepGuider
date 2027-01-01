package com.beichen.guider.onstep

internal data class MountPointing(val ra: String, val dec: String, val ageSeconds: Long)

/** 被动记录已有的指向查询，不向命令队列插入请求，也不跨连接、跨时间拼接坐标。 */
internal class ObservedPointing(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Reading(val link: Any, val demo: Boolean, val time: Long, val text: String)
    private var ra: Reading? = null
    private var dec: Reading? = null
    private var pair: Pair<Reading, Reading>? = null

    @Synchronized
    fun record(link: Any, demo: Boolean, command: String, reply: String) {
        val reading = Reading(link, demo, clockMs(), reply.trim().removeSuffix("#"))
        when (command) {
            OnStepCmd.RA -> {
                val hour = MountCmd.parseRa(reading.text) ?: return
                if (hour !in 0.0..24.0 || !RA.matches(reading.text)) return
                ra = reading
            }
            OnStepCmd.DEC -> {
                val degree = MountCmd.parseDec(reading.text) ?: return
                if (degree !in -90.0..90.0 || !DEC.matches(reading.text)) return
                dec = reading
            }
            else -> return
        }
        val r = ra ?: return
        val d = dec ?: return
        if (r.link === d.link && r.demo == d.demo && kotlin.math.abs(r.time - d.time) <= 4_000) {
            pair = r to d
            ra = null
            dec = null
        }
    }

    @Synchronized
    fun read(link: Any, demo: Boolean): MountPointing? {
        val (r, d) = pair ?: return null
        if (r.link !== link || r.demo != demo) return null
        val age = ((clockMs() - minOf(r.time, d.time)) / 1000).coerceAtLeast(0)
        return MountPointing(r.text, d.text.replace('*', '°'), age)
    }

    private companion object {
        val RA = Regex("""\d{1,2}:[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
        val DEC = Regex("""[+-]?\d{1,2}\*[0-5]\d(?::[0-5]\d)?(?:\.\d+)?""")
    }
}
