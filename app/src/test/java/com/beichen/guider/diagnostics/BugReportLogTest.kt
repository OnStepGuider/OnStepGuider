package com.beichen.guider.diagnostics

import android.app.ApplicationExitInfo
import com.beichen.guider.camera.UvcConfig
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcStream
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import com.beichen.guider.diagnostics.ConnectionDiagnostics.PolarStage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import com.beichen.guider.guide.GuideDiagnostics
import com.beichen.guider.polar.NinaPolarMath
import org.junit.Assert.*
import org.junit.Test

class BugReportLogTest {
    private var now = 0L
    private val log = BugReportLog { now }

    @Test fun polarWarningKeepsTheRelativeSpreadWithoutAbsolutePointing() {
        val previous = BugReportLog.current
        try {
            BugReportLog.current = log
            ConnectionDiagnostics.polarPoint(3, PolarStage.COMPLETE, true, 15.0)
            assertFalse(log.snapshot(BugCategory.POLAR).contains("dec_"))
            ConnectionDiagnostics.polarPoint(3, PolarStage.COMPLETE, false, 15.0,
                declination = NinaPolarMath.MountDeclination(19.0, 60.0))
            assertTrue(log.snapshot(BugCategory.POLAR).contains("dec_resolution_arcsec=60.0 dec_warning=false"))
            now += FaultTimeline.BEFORE_MS + 1
            ConnectionDiagnostics.polarPoint(3, PolarStage.COMPLETE, false, 15.0,
                declination = NinaPolarMath.MountDeclination(18.99999999998, 1.0))
            repeat(BugReportLog.CAPACITY + 10) {
                now += 50
                log.record("mount_status", "tracking=true\terror_code=0")
            }
            val complete = log.snapshot(BugCategory.POLAR).lines().single { "stage=COMPLETE" in it }
            assertTrue(complete, complete.endsWith("dec_spread_arcsec=19.000 dec_resolution_arcsec=1.0 dec_warning=true anchor=true"))
            assertFalse(complete.contains("ra=") || complete.contains("dec="))
        } finally {
            BugReportLog.current = previous
        }
    }

    @Test fun polarMovementAndNonzeroMountStatusSurviveTheReportLineLimit() {
        val previous = BugReportLog.current
        try {
            BugReportLog.current = log
            ConnectionDiagnostics.polarPoint(1, PolarStage.SOLVE_FAILED, false, 15.0)
            now += 12_000
            ConnectionDiagnostics.polarMotion(2, PolarStage.MOVE_START, 15.0, 0.0, 7, 0)
            now += 10_000
            log.record("mount_status", "tracking=true\terror_code=3")
            ConnectionDiagnostics.polarMotion(2, PolarStage.MOVE_STOP, 15.0, 2.0, 7, 10000)
            ConnectionDiagnostics.polarMotion(2, PolarStage.MOVE_FAILED, 15.0, 2.0, 7, 10400)
            repeat(250) { now += 1100; log.record("mount_status", "tracking=true\terror_code=0") }
            for (category in listOf(BugCategory.POLAR, BugCategory.OTHER)) {
                val trace = log.snapshot(category)
                assertTrue(trace.contains("stage=MOVE_START"))
                assertTrue(trace.contains("stage=MOVE_STOP"))
                assertTrue(trace.contains("stage=MOVE_FAILED"))
                assertTrue(trace.contains("mount_delta_deg=2.0 guide_rate=7 ms=10400"))
                assertTrue(trace.contains("error_code=3"))
                assertEquals(BugReportLog.MAX_LINES, trace.lines().size)
            }
        } finally {
            BugReportLog.current = previous
        }
    }

    @Test fun sharedEventsAreAvailableWithoutDeveloperModeAndStaySeparateFromTheManualRecorder() {
        val developer = DiagnosticJournal({ now })
        val previous = BugReportLog.current
        val link = ConnectionDiagnostics.sink
        val guide = GuideDiagnostics.sink
        try {
            BugReportLog.current = log
            ConnectionDiagnostics.sink = null
            GuideDiagnostics.sink = null
            ConnectionDiagnostics.uvc(CameraState.TIMEOUT, UvcStream(640, 480, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO))
            assertNotNull(GuideDiagnostics.selectionId())
            GuideDiagnostics.emit("guide") { "seq=12\tstatus=lost\treason=no_stars\tsnr=2.1\thfd=1.8" }
            now += 3000
            ConnectionDiagnostics.sink = developer.link
            GuideDiagnostics.sink = developer.guide
            ConnectionDiagnostics.ptp(CameraState.SESSION_LOST, 1200, 1065, IllegalStateException("private-input"), 3)
            GuideDiagnostics.emit("correction") { "seq=13\traMs=100\tdecMs=0\tok=true" }
            GuideDiagnostics.emit("pulse") { "seq=13\tdir=e\tms=100\tresult=unconfirmed" }
            val trace = log.snapshot(BugCategory.GUIDING)
            assertTrue(trace.contains("-3000ms uvc_link state=TIMEOUT width=640 height=480 format=MJPEG"))
            assertTrue(trace.contains("guide seq=12 status=lost reason=no_stars snr=2.1 hfd=1.8"))
            assertTrue(trace.contains("-0ms ptp_link state=SESSION_LOST failures=3"))
            assertTrue(trace.contains("correction seq=13 raMs=100 decMs=0 ok=true"))
            assertTrue(trace.contains("pulse seq=13 dir=e ms=100 result=unconfirmed"))
            for (id in listOf("vid=", "pid=", "private-input", "Exception")) assertFalse(trace.contains(id))
            assertEquals(3, developer.size())
            assertTrue(developer.snapshot().events.first().fields.contains("vid=1200"))
            ConnectionDiagnostics.centerMeasurement(1, 21.0, 22.0, false)
            ConnectionDiagnostics.polarPoint(2, PolarStage.GEOMETRY_REJECTED, false, 15.0, 14.5)
            assertTrue(log.snapshot(BugCategory.GOTO).contains("error_arcsec=21.0"))
            assertTrue(log.snapshot(BugCategory.POLAR).contains("mount_delta_deg=14.5"))
            assertFalse(log.snapshot(BugCategory.POLAR).contains("goto_center"))
        } finally {
            BugReportLog.current = previous
            ConnectionDiagnostics.sink = link
            GuideDiagnostics.sink = guide
        }
    }

    @Test fun onlyAllowlistedFieldsAndValuesReachThePreview() {
        log.device(EquipmentKey("PTP", "MAIN", 0x04b0, 0x0429), Stage.CAPTURE_FAILED)
        log.device(EquipmentKey("private-camera", "MAIN", 1, 2), Stage.FAILED)
        log.record("mount_io", "group=:Sr12:34:56#\tresult=TIMEOUT\tms=3002\tserial=123\tlat=23.4\tport=1234")
        log.record("guide", "status=secret\terror=private-message\tsnr=12.4\tfilename=private-file")
        log.record("raw", "state=OPEN")
        log.sample("source=UVC\tmain=未连接\tdark=缺陷图 · 热 3 · 冷 2", "fps=9.9\tmean8=12.6")
        val snapshot = log.snapshot(BugCategory.OTHER)
        assertTrue(snapshot.contains("device role=MAIN driver=PTP stage=CAPTURE_FAILED"))
        assertTrue(snapshot.contains("mount_io result=TIMEOUT ms=3002"))
        assertTrue(snapshot.contains("settings source=UVC main=NONE dark=defect hot=3 cold=2"))
        assertTrue(snapshot.contains("health fps=9.9 mean8=12.6"))
        for (secret in listOf("private", "secret", "12:34", "serial", "lat=", "port=", "raw ", "04B0", "0429")) {
            assertFalse(snapshot.contains(secret))
        }
        assertFalse(log.snapshot(BugCategory.CAPTURE).contains("mount_io"))
    }

    @Test fun timeWindowCapacityAndBoundedChronologicalSelectionPreferFaults() {
        log.record("ptp_link", "state=CAPTURE_FAILED")
        now += BugReportLog.WINDOW_MS + 1
        assertEquals("", log.snapshot(BugCategory.OTHER))
        log.record("ptp_link", "state=SESSION_LOST")
        repeat(BugReportLog.CAPACITY) { log.record("activity", "visible=true") }
        assertTrue(log.snapshot(BugCategory.OTHER).contains("SESSION_LOST anchor=true"))
        log.record("guide", "seq=1\tstatus=lost")
        repeat(200) {
            now += 1000
            log.record("guide", "seq=${it + 2}\tstatus=tracked")
        }
        val snapshot = log.snapshot(BugCategory.GUIDING)
        assertEquals(BugReportLog.MAX_LINES, snapshot.lines().size)
        assertTrue(snapshot.contains("-200000ms guide seq=1 status=lost"))
        assertTrue(snapshot.endsWith("-0ms guide seq=201 status=tracked"))
        val ages = snapshot.lines().map { it.substringAfter('-').substringBefore("ms").toLong() }
        assertEquals(ages.sortedDescending(), ages)
    }

    @Test fun preserveBothSidesOfTheFailureEvenWhenTheNormalRingHasWrapped() {
        log.sample("source=UVC\texposureMs=750", "fps=15")
        for (seq in 0..55) {
            now = 1000L * seq
            if (seq == 40) log.record("guide", "seq=40\tstatus=lost\treason=no_stars")
            else if (seq == 43) log.record("guide", "seq=43\tstatus=recovered")
            else log.record("guide", "seq=$seq\tstatus=tracked")
        }
        now += 1000
        repeat(5000) { log.record("mount_status", "tracking=true") }
        val report = log.snapshot(BugCategory.GUIDING)
        assertTrue(report.contains("exposureMs=750"))
        assertTrue(report.contains("seq=10 status=tracked"))
        assertFalse(report.contains("seq=9 status=tracked"))
        assertTrue(report.contains("seq=40 status=lost reason=no_stars anchor=true"))
        assertTrue(report.contains("seq=43 status=recovered"))
        assertTrue(report.contains("seq=50 status=tracked"))
        assertFalse(report.contains("seq=51 status=tracked"))
        now += BugReportLog.WINDOW_MS
        assertFalse(log.snapshot(BugCategory.GUIDING).contains("status=lost"))
    }

    @Test fun pendingWindowDoesNotWaitOrAlterFrozenPacketAndCanBeSuperseded() {
        log.record("mount_io", "group=goto\tresult=TIMEOUT")
        val nowReport = FeedbackPacket.report("0.2.4", 36, emptyMap(), BugCategory.MOUNT, "异常", log)
        now += 5_000L
        log.record("mount_io", "group=stop\tresult=FAILED")
        assertFalse(nowReport.log.contains("group=stop"))
        assertTrue(log.snapshot(BugCategory.MOUNT).contains("group=goto result=TIMEOUT anchor=true"))
        now += 12_000L
        log.record("mount_io", "group=read\tresult=TIMEOUT")
        assertTrue(log.snapshot(BugCategory.MOUNT).contains("group=read result=TIMEOUT anchor=true"))
        assertEquals(1, log.snapshot(BugCategory.MOUNT).lines().count { it.endsWith("anchor=true") })
    }

    @Test fun ptpAndSdkCodesAreNumericAndProbesAreNotCaptureFailures() {
        val previous = BugReportLog.current
        try {
            BugReportLog.current = log
            ConnectionDiagnostics.ptpResponse(ConnectionDiagnostics.PtpBrand.FUJI, 0x100e, 0x2002)
            assertFalse(log.snapshot(BugCategory.CAMERA).contains("anchor=true"))
            ConnectionDiagnostics.ptpFailure(ConnectionDiagnostics.PtpBrand.FUJI,
                ConnectionDiagnostics.CameraPhase.HALF_PRESS, 0x2002)
            ConnectionDiagnostics.sdkFailure(com.beichen.guider.camera.astro.AstroVendor.ZWO, true,
                ConnectionDiagnostics.CameraPhase.FRAME, 11)
            val report = log.snapshot(BugCategory.CAPTURE)
            assertTrue(report.contains("phase=PTP_RESPONSE op=0x100E rc=0x2002"))
            assertTrue(report.contains("phase=HALF_PRESS state=CAPTURE_FAILED rc=0x2002 anchor=true"))
            assertTrue(report.contains("vendor=ZWO role=MAIN phase=FRAME state=SDK_ERROR code=11"))
        } finally {
            BugReportLog.current = previous
        }
    }

    @Test fun fujiViewBusyOnlyAnchorsAfterRecoveryFailsAndDoesNotImplyCaptureFailure() {
        val previous = BugReportLog.current
        BugReportLog.current = log
        try {
            ConnectionDiagnostics.ptpResponse(ConnectionDiagnostics.PtpBrand.FUJI, 0x101c, 0x2019)
            assertFalse(log.snapshot(BugCategory.CAMERA).contains("anchor=true"))
            ConnectionDiagnostics.ptpLiveResumeFailure(ConnectionDiagnostics.PtpBrand.FUJI, 0x101c, 0x2019, 16)
            val report = log.snapshot(BugCategory.CAMERA)
            assertTrue(report, report.contains("vendor=FUJI phase=START state=RESUME_FAILED op=0x101C rc=0x2019 attempt=16 anchor=true"))
            assertFalse(report.contains("CAPTURE_FAILED"))
        } finally {
            BugReportLog.current = previous
        }
    }

    @Test fun fullLengthDescriptionAndDetailedLogsFitOneRequestWithoutPartialEvents() {
        val fields = (1..15).joinToString(",") { "0.123" }
        repeat(500) { log.record("correction", "seq=$it\traParams=$fields\tdecParams=$fields\tok=true") }
        val message = "拍".repeat(FeedbackPacket.MAX_DESCRIPTION)
        val devices = (1..FeedbackPacket.MAX_DEVICES).associate {
            EquipmentKey("UVC", "GUIDE", 1, it) to Stage.entries.toSet()
        }
        val packet = FeedbackPacket.report("0.2.4", 36, devices, BugCategory.GUIDING, message, log)
        assertEquals(message, packet.json().getString("description"))
        assertEquals(2, packet.json().getInt("schema"))
        assertTrue(packet.log.length in 30000..BugReportLog.MAX_BYTES)
        assertTrue(packet.log.lines().all { it.endsWith("ok=true") })
        assertTrue(packet.json().toString().toByteArray().size < 65536)
        assertThrows(IllegalArgumentException::class.java) {
            FeedbackPacket.report("0.2.4", 36, devices, BugCategory.GUIDING, " ", log)
        }
    }

    @Test fun previousExitOnlyForOptedInCrashReportsAndNoLogsMeansV1() {
        val exit = PreviousExit.classify(ApplicationExitInfo.REASON_CRASH_NATIVE, 100)
        assertEquals(PreviousExit.NATIVE, exit)
        assertNull(PreviousExit.classify(ApplicationExitInfo.REASON_CRASH, 86_400_001))
        assertNull(PreviousExit.classify(ApplicationExitInfo.REASON_ANR, -1))
        assertNull(PreviousExit.classify(ApplicationExitInfo.REASON_USER_REQUESTED, 10))
        assertEquals("previous_exit reason=NATIVE", log.snapshot(BugCategory.CRASH, exit))
        assertEquals("", log.snapshot(BugCategory.CAMERA, exit))
        log.record("activity", "visible=true")
        val manual = FeedbackPacket.report("0.2.4", 36, emptyMap(), BugCategory.CRASH, "闪退了", null, exit)
        assertEquals(1, manual.json().getInt("schema"))
        assertFalse(manual.json().has("diagnostics"))
    }

    @Test fun reportsAndUsageQueueCannotMix() {
        val devices = mapOf(EquipmentKey("TCP", "MOUNT") to setOf(Stage.CONNECTED))
        log.record("activity", "visible=true")
        val packet = FeedbackPacket.report("0.2.4", 36, devices, BugCategory.GOTO, "没停稳", log)
        assertEquals(8, packet.json().length())
        assertThrows(IllegalArgumentException::class.java) { FeedbackPacket.readUsage(packet.json()) }
        assertThrows(IllegalArgumentException::class.java) { FeedbackPacket("0.2.4", 36, devices, log = packet.log) }
        assertEquals(5, FeedbackPacket("0.2.4", 36, devices).json().length())
    }
}
