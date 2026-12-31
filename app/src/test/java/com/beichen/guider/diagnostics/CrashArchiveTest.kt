package com.beichen.guider.diagnostics

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashArchiveTest {
    @get:Rule val files = TemporaryFolder()
    private var now = 10_000L
    private val archive get() = CrashArchive(files.root) { now }
    private val journal = BugReportLog { now }
    private val failure = IllegalStateException("serial=SENSITIVE, location, /sdcard/DCIM/IMG.jpg").apply {
        stackTrace = arrayOf(
            StackTraceElement("com.beichen.guider.link.PtpCameraLink", "transaction", "secret-file.kt", 1550),
            StackTraceElement("org.example.Private", "hidden", "test", 5),
        )
    }

    @Test fun processRestartRestoresOnlySanitizedPreviousCrashForExplicitCrashReports() {
        journal.record("activity", "visible=true")
        now += 35_000L
        journal.record("ptp_link", "state=CAPTURE_FAILED\tpid=33\trc=0x2002")
        now += 1000
        archive.capture(failure, "0.2.4", journal)
        val saved = checkNotNull(archive.read())
        assertTrue(saved.log.contains("-1000ms ptp_link state=CAPTURE_FAILED rc=0x2002"))
        assertTrue(saved.log.contains("type=IllegalStateException version=0.2.4"))
        assertTrue(saved.log.contains("owner=link.PtpCameraLink method=transaction line=1550"))
        for (privateText in listOf("visible=true", "pid=", "SENSITIVE", "secret-file", "Private", "IMG.jpg")) {
            assertFalse(files.root.listFiles()!!.single().readText().contains(privateText))
        }
        val next = BugReportLog { now }
        next.record("guide", "status=tracked")
        fun report(category: BugCategory, log: BugReportLog?) =
            FeedbackPacket.report("0.2.5", 36, emptyMap(), category, "异常", log, PreviousExit.ANR, saved)
        val packet = report(BugCategory.CRASH, next)
        assertEquals(saved.log, packet.json().getString("diagnostics"))
        assertFalse(packet.json().toString().contains(saved.id))
        assertFalse(packet.log.contains("status=tracked"))
        assertFalse(report(BugCategory.GUIDING, next).log.contains("previous_exit"))
        assertFalse(report(BugCategory.CRASH, null).json().has("diagnostics"))
        assertTrue(archive.discard(checkNotNull(packet.crashId)))
        assertNull(archive.read())
    }

    @Test fun staleOrCorruptAndIncompleteFilesAreRemovedAndAnOldReceiptCannotDeleteANewCrash() {
        archive.capture(failure, "1.0", journal)
        val first = checkNotNull(archive.read())
        archive.capture(failure, "1.1", journal)
        assertFalse(archive.discard(first.id))
        assertTrue(archive.read()!!.log.contains("version=1.1"))
        now += CrashArchive.TTL_MS + 1
        assertNull(archive.read())
        assertTrue(files.root.listFiles()!!.isEmpty())
        archive.capture(failure, "1.1", journal)
        files.root.listFiles()!!.single().appendText("truncated")
        assertNull(archive.read())
        assertTrue(files.root.listFiles()!!.isEmpty())
    }

    @Test fun failedWritesAlwaysDelegateAndDoNotInvokeTheRecorderAgain() {
        var saved = 0
        val calls = mutableListOf<Throwable>()
        val handler = CrashHandler({ _, thrown -> calls.add(thrown) }) {
            saved++
            error("write failed")
        }
        handler.uncaughtException(Thread.currentThread(), failure)
        handler.uncaughtException(Thread.currentThread(), failure)
        assertEquals(1, saved)
        assertEquals(listOf(failure, failure), calls)
    }

    @Test fun boundedTailKeepsTheApplicationStackWhenTheLogIsFull() {
        repeat(200) {
            val params = (1..15).joinToString(",") { "0.123" }
            journal.record("correction", "seq=$it\traParams=$params\tdecParams=$params\tok=true")
        }
        archive.capture(failure, "0.2.4", journal)
        val trace = archive.read()!!.log
        assertTrue(trace.length <= BugReportLog.MAX_BYTES && trace.lines().size <= BugReportLog.MAX_LINES)
        assertTrue(trace.contains("seq=199"))
        assertTrue(trace.contains("method=transaction"))
    }
}
