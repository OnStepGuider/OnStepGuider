package com.beichen.guider.diagnostics

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class DiagnosticJournalTest {
    @Test fun tenTapsToggleOnceAndGapsAndCancelResetTheCounter() {
        val tap = VersionTaps()
        assertEquals((1..10).toList(), List(10) { tap.tap(it * 200L) })
        assertEquals(1, tap.tap(2000))
        assertEquals(2, tap.tap(2100))
        assertEquals(1, tap.tap(2601))
        tap.reset()
        assertEquals(1, tap.tap(2700))
    }

    @Test fun snapshotIsBoundedAndStableAcrossPauseAndResume() {
        var now = 10L
        val log = DiagnosticJournal({ now }, { 1234L - now }, capacity = 3)
        log.guide("selection", "seq=1")
        now += 12
        log.link("mount_io", "ms=42")
        log.close()
        log.guide("candidate", "ignored=true")
        val before = log.snapshot()
        log.resume()
        log.record("app", "marker")
        log.record("app", "stop")
        val after = log.snapshot()
        assertEquals(2, before.events.size)
        assertEquals(12L, before.events.last().elapsedMs)
        assertEquals(1L, after.dropped)
        assertEquals(listOf("mount_io", "marker", "stop"), after.events.map { it.event })
    }

    @Test fun concurrentProducersHaveOneTimebaseAndEnforcedCapacity() {
        var clock = 0L
        val log = DiagnosticJournal({ ++clock }, { 0 }, capacity = 30)
        List(4) { thread { repeat(250) { log.guide("pulse", "ms=1") } } }.forEach { it.join() }
        val data = log.snapshot()
        assertEquals(970L, data.dropped)
        assertEquals((971L..1000L).toList(), data.events.map { it.elapsedMs })
    }

    @Test fun zipWithoutCaptureContainsOnlySummaryAndFiveColumnTimeline() {
        val log = DiagnosticJournal({ 20L }, { 300L })
        log.guide("selection", "seq=2\tx=1.2\ty=4.0")
        log.record("app", "marker", "id=1\r\n")
        val out = ByteArrayOutputStream()
        log.snapshot().writeZip(out, "设置")
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            assertEquals("summary.txt", zip.nextEntry.name)
            assertTrue(zip.readBytes().decodeToString().contains("设置"))
            assertEquals("timeline.tsv", zip.nextEntry.name)
            val rows = zip.readBytes().decodeToString().trim().lines()
            assertEquals(3, rows.size)
            assertTrue(rows.all { it.split('\t').size == 5 })
            assertTrue("seq=2 x=1.2 y=4.0" in rows[1])
            assertNull(zip.nextEntry)
        }
    }
}
