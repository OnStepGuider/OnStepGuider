package com.beichen.guider.observing

import com.beichen.guider.guide.GuideSample
import com.beichen.guider.guide.GuideState
import org.junit.Assert.*
import org.junit.Test

class ObservationTest {
    private val history = GuideHistory()
    private fun sample(ra: Double = 1.0, dec: Double = -3.0, estimated: Boolean = false) =
        GuideSample(0L, 0.0, 0.0, 0, 0, 32.55, rmsArcsec = .672, raCorrPx = ra, decCorrPx = dec, estimatedScale = estimated)
    private fun read(now: Long = 1000, fresh: Boolean = true, lost: Int = 0) =
        history.read(now, 2000, fresh, lost, "东移 2/8", false)

    @Test fun signedArcsecondsUseTheSameScaleForUvcAndSdk() {
        history.transition(GuideState.GUIDING, 0)
        history.add(sample(estimated = true), 2.5)
        val data = read()
        assertEquals(GuidePoint(-2.5f, 7.5f, true), data.points.single())
        assertEquals("≈0.67″", data.rmsText)
        assertEquals("32.6", data.snrText)
        history.add(sample().copy(uvc = true, arcsecPerPixel = 2.5), 2.5)
        assertEquals(GuidePoint(-2.5f, 7.5f, false), read().points.last())
        assertEquals(1, data.points.size)
    }

    @Test fun lossRemovesLiveNumbersAndBreaksTheLineButRetainsHistory() {
        history.transition(GuideState.GUIDING, 0)
        history.add(sample(), .8)
        history.transition(GuideState.STAR_LOST, 1_000)
        history.transition(GuideState.STAR_LOST, 3_000)
        val lost = read(13_000, lost = 8)
        assertTrue(lost.warning)
        assertEquals(8, lost.lostFrames)
        assertEquals(12L, lost.elapsedSec)
        assertNull(lost.rms)
        assertNull(lost.snr)
        assertTrue(ObservationReading(lost, null, ThermalBudget(), false).notice("UVC", 0).title.contains("12 秒"))
        history.transition(GuideState.GUIDING, 14_000)
        assertNull(read().rms)
        history.add(sample(), .9)
        assertEquals(0, read(lost = 8).lostFrames)
        assertTrue(read().points.last().breakBefore)
        history.transition(GuideState.IDLE, 15_000)
        history.add(sample(), .9)
        assertTrue(read().points.isEmpty())
    }

    @Test fun staleStreamDoesNotResurrectLastMeasurement() {
        history.transition(GuideState.GUIDING, 0)
        history.add(sample(), 3.0)
        val stale = read(1_500, false)
        assertTrue(stale.waitingForFrame)
        assertNull(stale.rms)
        assertEquals(4L, read(5_500, false).elapsedSec)
        assertNull(read(5_501).snr)
        history.add(sample(), 3.0)
        assertTrue(read().points.last().breakBefore)
        assertFalse(read().warning)
    }

    @Test fun uvcRecordingDoesNotExposeTheBurstShutterAction() {
        history.transition(GuideState.GUIDING, 0)
        history.add(sample(), 2.5)
        val notice = ObservationReading(read(), null, ThermalBudget(), false, "UVC 录像 03:12").notice("UVC", 0)
        assertTrue(notice.body.contains("UVC 录像 03:12"))
        assertNull(notice.action)
    }

    @Test fun historyHasBoundedMemoryAndRejectsInvalidCoordinates() {
        history.transition(GuideState.GUIDING, 0)
        repeat(402) { history.add(sample(ra = it.toDouble()), 1.0) }
        history.add(sample(Double.NaN), 2.0)
        history.add(sample(), 0.0)
        val points = read().points
        assertEquals(90, points.size)
        assertEquals(-401f, points.last().ra)
        history.transition(GuideState.CALIBRATING, 2000)
        val calibration = ObservationReading(read(), null, ThermalBudget(), false).notice("UVC", 0)
        assertEquals("东移 2/8", calibration.summary)
        assertTrue(read().points.isEmpty())
    }

    @Test fun noticeShowsOnlyMeaningfulChangesAndSeparatesCameras() {
        history.transition(GuideState.GUIDING, 0)
        history.add(sample(), 2.0)
        val capture = CaptureProgress("run", 60, 23, 120_000L, frameStartMs = 50_000)
        val data = ObservationReading(read(), capture, ThermalBudget(0), false)
        val notice = data.notice("UVC", 50_000)
        assertTrue(notice.summary.contains("导星间隔 2 s"))
        assertTrue(notice.body.contains("曝光 120 s"))
        assertTrue(notice.body.contains("23 / 60 张"))
        assertTrue(notice.body.contains("预计剩余 1 时 14 分"))
        assertEquals("暂停连拍", notice.action?.label)
        assertEquals(23, notice.completed)
        assertEquals(60, notice.total)
        assertTrue(data.copy(hardwareExposure = true).notice("天文相机", 50_000).body.contains("导星曝光 2 s"))
        history.add(sample(), 1.0)
        assertEquals(notice, data.copy(guide = read(80_000)).notice("UVC", 50_000))
        val hot = data.copy(thermal = ThermalBudget(4)).notice("UVC", 50_000)
        assertTrue(hot.alert)
        assertTrue(hot.body.contains("过热"))
        assertTrue(hot.body.contains("RMS"))
        assertFalse(data.copy(capture = capture.copy(total = 0)).notice("UVC", 70_000).body.contains("预计"))
        assertNull(data.copy(capture = null).notice("UVC", 0).action)
    }

    @Test fun adaptiveBoardUsesAvailableWindowAndHonorsExplicitSelection() {
        assertTrue(WorkspaceMode.AUTO.showBoard(1000, 600, false))
        assertTrue(WorkspaceMode.AUTO.showBoard(612, 930, false))
        assertFalse(WorkspaceMode.AUTO.showBoard(1000, 420, false))
        assertFalse(WorkspaceMode.AUTO.showBoard(421, 1000, false))
        assertTrue(WorkspaceMode.OVERVIEW.showBoard(780, 360, false))
        assertFalse(WorkspaceMode.GUIDE.showBoard(1250, 800, false))
        WorkspaceMode.entries.forEach { assertFalse(it.showBoard(1250, 800, true)) }
    }

    @Test fun settingsKeepExistingDefaultsAndDoNotBypassOverheatingProtection() {
        val defaults = ObservingOptions()
        assertTrue(defaults.liveUpdates)
        assertFalse(defaults.autoPip)
        assertEquals(WorkspaceMode.AUTO, defaults.workspace)
        assertEquals(ThermalMode.AUTO, defaults.thermal)
        val performance = ThermalBudget(2, mode = ThermalMode.PERFORMANCE)
        assertEquals(30, performance.skyFps)
        assertEquals(0L, performance.previewGapMs)
        val saver = ThermalBudget(0, mode = ThermalMode.SAVER)
        assertEquals(15, saver.skyFps)
        assertEquals(200L, saver.previewGapMs)
        assertFalse(saver.elevated)
        assertEquals("正常", saver.label)
        for (status in 3..6) for (mode in ThermalMode.entries) {
            val actual = ThermalBudget(status, mode = mode)
            assertTrue(actual.severe)
            assertEquals(ThermalBudget(status).skyFps, actual.skyFps)
            assertEquals(ThermalBudget(status).previewGapMs, actual.previewGapMs)
        }
    }

    @Test fun thermalThresholdsOnlyAlterDisplayBudgets() {
        assertFalse(ThermalBudget().elevated)
        assertNull(ThermalBudget(null, Float.NaN).loadText)
        assertEquals("125%", ThermalBudget(2, 1.25f).loadText)
        assertEquals(listOf(0, 30, 15, 8, 4, 4, 4), (0..6).map { ThermalBudget(it).skyFps })
        assertEquals(listOf(0L, 0L, 200L, 500L, 1000L, 1000L, 1000L), (0..6).map { ThermalBudget(it).previewGapMs })
        for (level in 0..6) {
            val budget = ThermalBudget(level)
            assertEquals(level >= 2, budget.limitEffects)
            assertEquals(level >= 3, budget.severe)
            assertEquals(level >= 4, budget.critical)
            assertTrue(budget.allowPreview(0, 80))
            assertFalse(budget.allowPreview(1, 2_000, 2_000))
            assertTrue(budget.allowPreview(1, 2_001, 2_000))
        }
        assertFalse(ThermalBudget(4).allowPreview(10, 1009))
        assertTrue(ThermalBudget(0).allowPreview(10, 11))
    }
}
