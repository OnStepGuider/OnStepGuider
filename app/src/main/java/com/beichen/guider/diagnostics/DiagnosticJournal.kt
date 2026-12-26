package com.beichen.guider.diagnostics

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 单击保留应用更新入口，连续点击按两次之间的时长重新计数。 */
internal class VersionTaps {
    private var lastMs = 0L
    private var count = 0

    fun tap(nowMs: Long): Int {
        if (nowMs - lastMs !in 0L..GAP_MS) reset()
        lastMs = nowMs
        val taps = ++count
        if (taps == REQUIRED) reset()
        return taps
    }

    fun reset() { count = 0 }

    companion object {
        const val GAP_MS = 500L
        const val REQUIRED = 10
    }
}

internal data class DiagnosticEvent(
    val elapsedMs: Long, val epochMs: Long, val source: String, val event: String, val fields: String,
) {
    fun values() = fields.split('\t').associate { it.substringBefore('=') to it.substringAfter('=', "") }
}

/**
 * 只接收调用点构造的结构化字段。禁用接入 logcat、原始报文、异常正文或完整偏好文件。
 * 采集线程只在入队时持锁，序列化、压缩和写文件都在快照之后。
 */
internal class DiagnosticJournal(
    private val elapsed: () -> Long,
    private val wallTime: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 4096,
) {
    private val start = elapsed()
    private val entries = ArrayDeque<DiagnosticEvent>()
    private var dropped = 0L
    private var closed = false
    val guide: (String, String) -> Unit = { type, data -> record("guide", type, data) }
    val link: (String, String) -> Unit = { type, data -> record("link", type, data) }

    @Synchronized
    fun record(source: String, event: String, fields: String = "") {
        if (closed) return
        if (entries.size >= capacity) {
            entries.removeFirst()
            dropped++
        }
        entries.addLast(DiagnosticEvent(elapsed() - start, wallTime(), source, event, fields.take(2048)))
    }

    @Synchronized
    fun close() { closed = true }

    @Synchronized
    fun resume() { closed = false }

    @Synchronized
    fun size() = entries.size

    @Synchronized
    fun snapshot() = JournalSnapshot(entries.toList(), dropped)
}

internal data class JournalSnapshot(val events: List<DiagnosticEvent>, val dropped: Long) {
    fun writeZip(
        output: OutputStream,
        summary: String,
        writeFrames: (ZipOutputStream) -> Unit = {},
    ) {
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("summary.txt", "schema=1\nevents=" + events.size + "\ndropped=" + dropped + "\n" + summary)
            zip.putNextEntry(ZipEntry("timeline.tsv"))
            val writer = zip.bufferedWriter(Charsets.UTF_8)
            writer.appendLine("elapsed_ms\tutc_ms\tsource\tevent\tfields")
            for (row in events) {
                writer.append(row.elapsedMs.toString()).append('\t').append(row.epochMs.toString())
                    .append('\t').append(row.source).append('\t').append(row.event).append('\t')
                    .appendLine(row.fields.replace('\t', ' ').replace('\r', ' ').replace('\n', ' '))
            }
            writer.flush()
            zip.closeEntry()
            writeFrames(zip)
        }
    }
}
