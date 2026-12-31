package com.beichen.guider.diagnostics

/** 保留每个子系统最近一次故障。预览时只复制引用，采集线程不等待后续帧或做序列化。 */
internal class FaultTimeline(private val clock: () -> Long) {
    companion object {
        const val BEFORE_MS = 30_000L
        const val AFTER_MS = 10_000L
        // 即使预览或驱动在一秒内刷出数千条重复事件，也不能挤掉此前的整段时间线。
        private const val PER_SECOND = 24
    }

    data class View(val events: List<DiagnosticEvent>, val now: Long, val focus: DiagnosticEvent?)

    private class Incident(val fault: DiagnosticEvent, val rows: MutableList<DiagnosticEvent>)
    private val started = clock()
    private val recent = ArrayDeque<DiagnosticEvent>()
    private val before = ArrayDeque<DiagnosticEvent>()
    private val incidents = mutableMapOf<BugCategory, Incident>()
    private var settings: DiagnosticEvent? = null
    private var second = -1L
    private var count = 0

    fun elapsedMs() = clock() - started

    @Synchronized
    fun record(event: String, fields: String, trigger: BugCategory?) {
        val now = elapsedMs()
        val row = DiagnosticEvent(now, 0, "report", event, fields.take(2048))
        if (recent.size == BugReportLog.CAPACITY) recent.removeFirst()
        recent.addLast(row)
        if (event == "settings") settings = row
        while (before.isNotEmpty() && now - before.first().elapsedMs > BEFORE_MS) before.removeFirst()
        if (now / 1000 != second) {
            second = now / 1000
            count = 0
        }
        val sample = count++ < PER_SECOND
        if (sample) {
            for (incident in incidents.values) {
                if (now - incident.fault.elapsedMs <= AFTER_MS) incident.rows.add(row)
            }
        }
        if (trigger != null) {
            val last = incidents[trigger]
            // 同一次掉线会产生多个失败回调，保持第一条触发事件的时间基准。
            if (last == null || now - last.fault.elapsedMs > AFTER_MS) {
                val rows = ArrayList<DiagnosticEvent>(before.size + 2)
                settings?.takeIf { now - it.elapsedMs > BEFORE_MS }?.let(rows::add)
                rows.addAll(before)
                rows.add(row)
                incidents[trigger] = Incident(row, rows)
            }
        }
        if (sample) before.addLast(row)
    }

    @Synchronized
    fun view(category: BugCategory, includes: (String) -> Boolean): View {
        val now = elapsedMs()
        fun eligible(incident: Incident) = now - incident.fault.elapsedMs in 0..BugReportLog.WINDOW_MS &&
            includes(incident.fault.event)
        val selected = incidents[category]?.takeIf(::eligible) ?:
            incidents.values.filter(::eligible).maxByOrNull { it.fault.elapsedMs }
        val rows = ArrayList<DiagnosticEvent>()
        // 重合的部分已在环形日志中，同一毫秒的正常多次记录也要保留。
        val oldest = recent.firstOrNull()
        if (selected != null && oldest != null) {
            for (row in selected.rows) {
                if (row.elapsedMs > oldest.elapsedMs || row === oldest) break
                if (row.elapsedMs == oldest.elapsedMs && recent.any { it === row }) break
                rows.add(row)
            }
        }
        rows.addAll(recent)
        return View(rows, now, selected?.fault)
    }

    /** 崩溃处理只取当前末尾一段，避免遍历整个日志或取到其他故障的旧快照。 */
    @Synchronized
    fun tail(): View {
        val now = elapsedMs()
        val rows = recent.takeLast(128).filter { now - it.elapsedMs in 0..BEFORE_MS }
        return View(rows, now, null)
    }
}
