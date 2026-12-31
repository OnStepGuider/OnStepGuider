package com.beichen.guider.diagnostics

import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32

/** 只在未捕获异常发生时持久化一次。既不写异常正文、线程名、文件路径，也不读取系统日志。 */
internal class CrashArchive(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    data class Saved(val id: String, val time: Long, val log: String)

    companion object {
        const val TTL_MS = 24 * 60 * 60_000L
        private const val HEADER = "previous_exit reason=CRASH"
        private const val PREFIX = "com.beichen.guider."
        private val identifier = Regex("[A-Za-z0-9_.-]{1,96}")
        private val versionName = Regex("[A-Za-z0-9._+-]{1,64}")

        private fun token(text: String) = text.replace('$', '_').takeLast(96).takeIf(identifier::matches)

        private fun stack(error: Throwable, version: String): List<String> {
            val rows = mutableListOf<String>()
            val build = version.takeIf(versionName::matches) ?: "unknown"
            var cause: Throwable? = error
            repeat(4) { depth ->
                val failure = cause ?: return rows
                val type = token(failure.javaClass.simpleName) ?: "Throwable"
                rows.add("-0ms activity state=CRASH cause=$depth type=$type version=$build")
                failure.stackTrace.asSequence().filter { it.className.startsWith(PREFIX) }.take(6).forEach {
                    val owner = token(it.className.removePrefix(PREFIX)) ?: return@forEach
                    val method = token(it.methodName) ?: return@forEach
                    rows.add("-0ms activity cause=$depth owner=$owner method=$method line=${it.lineNumber}")
                }
                cause = failure.cause
            }
            return rows
        }

        private fun checksum(body: String) = CRC32().apply { update(body.toByteArray()) }.value
    }

    private val saved = File(directory, "last-crash-v1")
    private val pending = File(directory, "last-crash-v1.tmp")
    private val previous = File(directory, "last-crash-v1.previous")

    private fun recover() {
        if (previous.isFile) {
            if (saved.isFile) previous.delete() else previous.renameTo(saved)
        }
        pending.delete()
    }

    @Synchronized
    fun capture(error: Throwable, version: String, log: BugReportLog?) {
        recover()
        val rows = stack(error, version)
        var remaining = BugReportLog.MAX_BYTES - HEADER.length - rows.sumOf { it.length + 1 }
        val tail = mutableListOf<String>()
        for (line in log?.crashTail().orEmpty().asReversed()) {
            if (line.length + 1 > remaining || rows.size + tail.size + 1 >= BugReportLog.MAX_LINES) break
            tail.add(line)
            remaining -= line.length + 1
        }
        val trace = (listOf(HEADER) + tail.asReversed() + rows).joinToString("\n")
        val body = "${UUID.randomUUID()}\n${now()}\n$trace"
        try {
            pending.outputStream().use {
                it.write("${checksum(body)}\n$body".toByteArray())
                it.fd.sync()
            }
            if (!pending.renameTo(saved)) {
                // 部分文件系统不支持以 rename 覆盖现有文件。保留上一份直到新文件就位。
                check(saved.isFile && saved.renameTo(previous))
                check(pending.renameTo(saved))
            }
        } finally {
            recover()
        }
    }

    @Synchronized
    fun read(): Saved? {
        recover()
        if (!saved.isFile) return null
        return runCatching {
            require(saved.length() in 1..(BugReportLog.MAX_BYTES + 128L))
            val parts = saved.readText().split('\n', limit = 4)
            require(parts.size == 4 && parts[0].toLong() == checksum(parts.drop(1).joinToString("\n")))
            val item = Saved(UUID.fromString(parts[1]).toString(), parts[2].toLong(), parts[3])
            require(now() - item.time in 0..TTL_MS && item.log.startsWith("$HEADER\n"))
            require(item.log.length <= BugReportLog.MAX_BYTES && item.log.all { it == '\n' || it in ' '..'~' })
            item
        }.getOrElse {
            saved.delete()
            null
        }
    }

    /** 确认成功或用户主动清除时也只能删掉已预览的那一次。 */
    @Synchronized
    fun discard(id: String): Boolean = read()?.id == id && saved.delete()
}

internal class CrashHandler(
    private val previous: Thread.UncaughtExceptionHandler,
    private val save: (Throwable) -> Unit,
) : Thread.UncaughtExceptionHandler {
    private val handling = AtomicBoolean()
    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            if (handling.compareAndSet(false, true)) runCatching { save(error) }
        } finally {
            // 必须让 Android 正常终止进程并上报系统异常状态。
            previous.uncaughtException(thread, error)
        }
    }
}
