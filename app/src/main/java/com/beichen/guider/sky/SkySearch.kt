package com.beichen.guider.sky

/**
 * 星图里的「搜索天体」。
 *
 * 索引是懒加载的：第一次搜索时把 227 亮星 + 110 梅西耶 + 2921 NGC 的可用关键词摊平成小写串，
 * 匹配规则依次是「完全相同 → 前缀 → 包含」，同档按星等排序（亮的先出来），
 * 这样输入「M」会先列 M1~M13，输入「织女」直接命中织女一。
 */
object SkySearch {

    private class Entry(val obj: SkyObj, val keys: List<String>)

    private var entries: List<Entry> = emptyList()
    private var built = false

    private fun norm(s: String): String = s.trim().lowercase()
        .replace(" ", "").replace("　", "")

    private fun build() {
        if (built) return
        val out = ArrayList<Entry>(3400)

        for (s in SkyCatalog.stars) {
            val keys = ArrayList<String>(5)
            keys.add(norm(s.name))
            if (s.sub.isNotEmpty()) {
                keys.add(norm(s.sub))              // 天琴座
                keys.add(norm(s.sub + s.name))     // 天琴座织女一（不太会有人这么打，聊胜于无）
            }
            SkyCatalog.enOf[s.name]?.let { keys.add(norm(it)) }   // Vega / Sirius
            out.add(Entry(s, keys))
        }
        for (m in SkyCatalog.messier) {
            val num = m.name.removePrefix("M")
            val keys = arrayListOf(norm(m.name), norm("梅西耶$num"), norm("M$num"))
            if (m.sub.isNotEmpty()) keys.add(norm(m.sub))         // 仙女座大星系
            out.add(Entry(m, keys))
        }
        for (n in SkyCatalog.ngc) {
            val num = n.name.removePrefix("NGC")
            out.add(Entry(n, arrayListOf(norm(n.name), norm("ngc$num"))))
        }
        entries = out
        built = true
    }

    fun search(query: String, limit: Int = 16, nowMs: Long = System.currentTimeMillis()): List<SkyObj> {
        build()
        val q = norm(query)
        if (q.isEmpty()) return emptyList()

        // 太阳/月亮/行星位置每天都不一样，不能烘进静态星表；按当前时刻现算，
        // 并且和星图绘制用同一套 SkySolar 公式。别名（中文/英文/拼音）由 SkyObj 自带。
        val all = ArrayList<Entry>(entries.size + 9)
        all.addAll(entries)
        val solar = SkySolar.searchObjects(SkySolar.jdFromUnix(nowMs))
        for (o in solar) {
            val keys = ArrayList<String>(o.aliases.size + 1)
            keys.add(norm(o.name))
            for (alias in o.aliases) keys.add(norm(alias))
            all.add(Entry(o, keys))
        }

        val scored = ArrayList<Pair<Int, SkyObj>>()
        for (e in all) {
            var rank = 3
            for (k in e.keys) {
                if (k == q) { rank = 0; break }
                if (k.startsWith(q) && rank > 1) rank = 1
                else if (k.contains(q) && rank > 2) rank = 2
            }
            if (rank < 3) scored.add(rank to e.obj)
        }
        return scored.sortedWith(compareBy({ it.first }, { it.second.mag }))
            .take(limit).map { it.second }
    }
}
