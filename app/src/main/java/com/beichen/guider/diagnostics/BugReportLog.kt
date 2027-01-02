package com.beichen.guider.diagnostics

import com.beichen.guider.onstep.GotoMotion

/**
 * 手动故障报告使用独立的内存环，和开发者工具共享结构化事件，不装抓帧器。
 * 只在预览线程筛选字段和排序。禁止接入 logcat、原始指令、异常消息和 UI 日志。
 */
internal class BugReportLog(clock: () -> Long = { System.nanoTime() / 1_000_000L }) {
    companion object {
        @Volatile var current: BugReportLog? = null
        @Synchronized fun start() {
            if (current == null) current = BugReportLog()
        }

        const val CAPACITY = 4096
        const val WINDOW_MS = 15 * 60_000L
        const val MAX_LINES = 160
        const val MAX_BYTES = 32 * 1024
        const val HEADER = "【诊断日志 · 距预览时间】"

        private val camera = setOf("camera2", "usb", "uvc_link", "uvc_session", "uvc_sampling", "uvc_interrupted",
            "ptp_link", "astro_link", "astro_settings", "astro_frame", "toup_stream", "toup_brightness")
        private val mount = setOf("mount_io", "mount_status", "mount_link")
        private val guide = setOf("selection", "candidate", "guide", "tap", "guide_state", "guide_service",
            "calibration", "cal_step", "assistant", "frame_gap", "correction", "pulse", "auto_exposure")
        private val common = setOf("activity", "settings", "health", "device")
        private val events = common + camera + mount + guide + setOf("polar_point", "goto_center", "goto_motion")
        private val faults = listOf("FAILED", "TIMEOUT", "REJECTED", "LOST", "UNCONFIRMED", "DENIED",
            "UNPLUGGED", "DISCONNECTED", "INVALID_FRAME", "IO_ERROR", "PULL_ERROR", "NO_SOLUTION",
            "NO_MATCH", "TOO_FEW_STARS", "OFF_TARGET", "CONFLICT", "UNVERIFIED", "status=lost",
            "status=failed", "status=clipped", "status=mass_rejected", "accepted=false",
            "ok=false", "shift=true", "selected=false", "rejected=true", "granted=false",
            "result=write_failed", "result=link_down")

        // 明确允许的测量列。新加的诊断字段默认不随故障报告发送。
        private val columns = """
            seq id frame afterSeq previousSeq latestSeq monitorSeq status state from to event action visible open
            role driver vendor phase stage code failures granted same transport group result ms timeout_ms timeoutMs rc op lastTransfer
            tx rx timeouts simulated tracking slewing parked home guide pulse rate pulse_rate guide_rate error_code
            attempt exposure_ms tolerance_arcsec focal_mm pixel_um raw w h scale_factor bin solver database
            custom_catalog catalog_stars blind references outcome difference_arcsec detected matched confidence
            error_arcsec command_offset_arcsec rejected point manual target_deg mount_delta_deg solved_ra_delta_deg sky_sep_deg
            dec_spread_arcsec dec_resolution_arcsec dec_warning
            mode exposure_us gain accepted width height format output bits estimate alignment hw_bin warning guide_bits
            shift mean median p99 max min16 max16 source main depth align hwBin exposureMs astroGain dark hot cold average hotPixels
            whitePoint focalMm pixelUm detectBin minSnr minHfd maxHfd limitPercent preferredPercent flatTop multi maxStars
            regionPx massCheck massPct ra raParams dec decParams decMode maxRaMs maxDecMs rateX outputEnabled calibrated
            wideBits scale samples ageMs streamFresh publishedFresh paused remoteStopped recovering received fps avgGapMs
            maxGapMs expectedMs mean8 processed8 mount rttMs rms arcsecPerPx groupSearchPx uvcAnchored heapMiB nativeMiB cpuPct
            x y snr hfd mass correctedPeak clip peak fullScale percent reason psf eligible selected edge hfdScale minHfdPx
            threshold rawThreshold peaks merged crowded nearEdge lowSnr badHfd lowContrast saturated pass tapX tapY detectUs
            nearestPx nearestReject rejectPx rejectHfd used total secondaryLost refined wide previousLosses searchPx groupVerified
            refX refY medianMass massThreshold dx dy trigger ratio inliers residualPx anchored stepMs targetPx maxSteps pxPerSec
            wSteps nSteps wDx wDy nDx nDy wPx nPx angleDeg rateArcsecPerMs fromMs toMs dir count found
            errorArcsec rmsArcsec raCorrPx decCorrPx raOutPx decOutPx decInverted decFactor raRequestMs decRequestMs raMs decMs ok
            raAlgo decAlgo raMin decMin raGain decGain raHysteresis decHysteresis raFast decFast raSlope decSlope
            raFactor decFactor raPrediction decPrediction raPeriodSec decPeriodSec
        """.trim().split(Regex("\\s+")).toSet()
        private val labels = """
            true false MAIN GUIDE MOUNT CAMERA2 UVC PTP FRELIT TCP USB SPP BLE NONE OTHER ZWO PLAYER_ONE TOUPTEK QHY
            Camera2 Astro FReLIT OPEN FAILED LOST CAPTURED CAPTURE_FAILED CANCELLED TIMEOUT REPLY WRITTEN OFFLINE
            ack unconfirmed write_failed link_alive link_down n s e w matched unmatched capturing defect defect_missing
            request handoff attached detached guide main cancel permission foreground background interrupted ready
            pulse goto_motion status position goto sync motion stop track focus home_park read set other
            SIDEREAL LUNAR SOLAR KING BOTH NORTH SOUTH OFF N S E W EAST WEST
            SETUP FRAME ASTAP CATALOG D05 D20 D50 D80 SOLVED NO_SOLUTION CHECK MEASURED DETECTION_FAILED
            TOO_FEW_STARS NO_MATCH LOCAL BLIND VERIFIED CONFLICT UNVERIFIED WEAK CENTERED OFF_TARGET
            GOTO_REJECTED SLEW_TIMEOUT STOP_UNCONFIRMED SOLVE_FAILED
            AUTO LOW HIGH RAW8 RAW16 Grey8 Grey16 MONO8 UNKNOWN MJPEG YUYV YUY2 LEFT RIGHT
            NIKON CANON FUJI SONY PTP_RESPONSE LOCAL_IO CAPTURE BULB FOCUS HALF_PRESS FULL_PRESS RELEASE
            OPEN INIT FORMAT EXPOSURE GAIN START FRAME STOP SDK_ERROR
            IDLE ACQUIRING CALIBRATING GUIDING STAR_LOST ASSISTANT ERROR
            start started start_failed failed stopped locked tracked lost recovered reselected measured backlash
            mass_rejected clipped missing_reference clipped_core rebase saturated unverified_target field_mismatch
            no_stars outside_window source_changed uvc_restart short_axis none flat threshold selected psf manual auto
            other_target edge low_snr eligible bright low_mass small_hfd large_hfd low_contrast cached no_signal tap reselect
            LOW_MASS LOW_SNR SMALL_HFD LARGE_HFD LOW_CONTRAST hysteresis resist_switch lowpass lowpass2 zfilter pec off
        """.trim().split(Regex("\\s+")).toSet() +
            ConnectionDiagnostics.CameraState.entries.map { it.name } +
            ConnectionDiagnostics.StreamPhase.entries.map { it.name } +
            ConnectionDiagnostics.CenterStage.entries.map { it.name } +
            ConnectionDiagnostics.PolarStage.entries.map { it.name } +
            ConnectionDiagnostics.MountState.entries.map { it.name } + GotoMotion.Sample.entries.map { it.name }
        private val number = Regex("-?[0-9]{1,20}(?:\\.[0-9]{1,20})?(?:[eE][+-]?[0-9]{1,3})?")
        private val size = Regex("[0-9]{1,5}x[0-9]{1,5}")
        private val hex = Regex("0x[0-9A-F]{4}")
        private val defect = Regex("缺陷图 · 热 ([0-9]+) · 冷 ([0-9]+)")

        private fun sanitized(row: DiagnosticEvent): Map<String, String> {
            val values = row.values().toMutableMap()
            if (row.event == "settings") {
                for (key in listOf("source", "main")) if (values[key] == "未连接") values[key] = "NONE"
                values["dark"] = when (val setting = values["dark"].orEmpty()) {
                    "采集中" -> "capturing"
                    "关闭" -> "off"
                    "匹配" -> "matched"
                    "未匹配" -> "unmatched"
                    "缺陷图未匹配" -> "defect_missing"
                    else -> defect.matchEntire(setting)?.let {
                        values["hot"] = it.groupValues[1]
                        values["cold"] = it.groupValues[2]
                        "defect"
                    }.orEmpty()
                }
            }
            return values.filter { (key, value) -> allowed(key, value) }
        }

        private fun allowed(key: String, value: String): Boolean {
            if (key !in columns || value.length !in 1..96) return false
            if (key == "rc" || key == "op") return hex.matches(value)
            if (value in labels || number.matches(value)) return true
            if (key == "from" || key == "to") return size.matches(value)
            return (key == "raParams" || key == "decParams") && value.split(',').all(number::matches)
        }
    }

    private val journal = FaultTimeline(clock)
    private var lastConfig = ""
    private var lastConfigMs = 0L

    fun record(event: String, fields: String) {
        if (event !in events) return
        // 设备型号编号只走用户另行勾选的设备记录。开发者日志中的异常类也不自动附带。
        val data = if (event == "ptp_link" || event == "astro_link") {
            fields.split('\t').filterNot { it.startsWith("vid=") || it.startsWith("pid=") }.joinToString("\t")
        } else fields
        journal.record(event, data, trigger(event, data))
    }

    fun device(key: EquipmentKey, stage: EquipmentUsage.Stage) {
        if (key.valid() && key.accepts(stage)) {
            record("device", "role=${key.role}\tdriver=${key.driver}\tstage=$stage")
        }
    }

    fun sample(config: String, health: String) {
        val now = journal.elapsedMs()
        if (config != lastConfig || now - lastConfigMs >= 30_000) {
            record("settings", config)
            lastConfig = config
            lastConfigMs = now
        }
        record("health", health)
    }

    private fun BugCategory.includes(event: String) = event in common || when (this) {
        BugCategory.CAPTURE, BugCategory.CAMERA -> event in camera
        BugCategory.GUIDING -> event in guide || event in camera || event in mount
        BugCategory.GOTO -> event.startsWith("goto_") || event in mount || event in camera
        BugCategory.POLAR -> event == "polar_point" || event in mount || event in camera
        BugCategory.MOUNT -> event in mount || event.startsWith("goto_") || event == "pulse"
        BugCategory.CRASH, BugCategory.OTHER -> true
    }

    private fun trigger(event: String, fields: String): BugCategory? {
        // 忽略常规轮询、能力探测及未应答但写入成功的导星脉冲。
        when (event) {
            "guide_state" -> return if ("to=STAR_LOST" in fields || "to=ERROR" in fields) BugCategory.GUIDING else null
            "frame_gap" -> return BugCategory.GUIDING
            "uvc_interrupted" -> return BugCategory.CAMERA
            "polar_point" -> if ("dec_warning=true" in fields) return BugCategory.POLAR
            "mount_status" -> return if (fields.split('\t').any {
                it.removePrefix("error_code=").toIntOrNull()?.let { code -> code > 0 } == true
            }) BugCategory.MOUNT else null
            "health", "settings", "activity", "candidate", "astro_frame" -> return null
            "ptp_link" -> if ("phase=PTP_RESPONSE" in fields) return null
        }
        if (faults.none { fields.contains(it) } && "SDK_ERROR" !in fields) return null
        return when {
            event == "polar_point" -> BugCategory.POLAR
            event.startsWith("goto_") -> BugCategory.GOTO
            event in guide -> BugCategory.GUIDING
            event in mount || "role=MOUNT" in fields -> BugCategory.MOUNT
            "CAPTURE_FAILED" in fields -> BugCategory.CAPTURE
            else -> BugCategory.CAMERA
        }
    }

    private fun line(row: DiagnosticEvent, time: Long, anchor: Boolean = false): String? {
        val fields = sanitized(row)
        if (fields.isEmpty()) return null
        return "-${time - row.elapsedMs}ms ${row.event} " +
            fields.entries.joinToString(" ") { (key, value) -> "$key=$value" } +
            if (anchor) " anchor=true" else ""
    }

    fun crashTail(): List<String> {
        val view = journal.tail()
        return view.events.mapNotNull { line(it, view.now) }
    }

    /** 优先保留故障、同期帧和关键配置，选好后恢复时间顺序。只保留完整的事件行。 */
    fun snapshot(category: BugCategory, exit: PreviousExit? = null): String {
        val (events, time, focus) = journal.view(category) { category.includes(it) }
        val priorities = List(6) { mutableListOf<Int>() }
        val seen = mutableSetOf<String>()
        val seconds = mutableSetOf<Long>()
        var config = false
        for (i in events.indices.reversed()) {
            val row = events[i]
            if (time - row.elapsedMs !in 0..WINDOW_MS || !category.includes(row.event)) continue
            val offset = if (focus == null) Long.MAX_VALUE else row.elapsedMs - focus.elapsedMs
            val nearby = offset in -FaultTimeline.BEFORE_MS..FaultTimeline.AFTER_MS
            val fault = trigger(row.event, row.fields) != null
            val priority = when {
                row === focus -> 0
                row.event == "polar_point" && ("stage=MOVE_" in row.fields || "stage=COMPLETE" in row.fields) -> 1
                row.event == "mount_status" && fault -> 1
                !config && offset <= 0 && row.event == "settings" -> { config = true; 0 }
                nearby && seconds.add(row.elapsedMs / 1000) -> 1
                seen.add(row.event) -> 1
                nearby && (fault || offset in -2000..2000 || "status=recovered" in row.fields) -> 2
                nearby || fault -> 3
                row.event in common || row.event == "candidate" || row.event == "mount_io" -> 5
                else -> 4
            }
            priorities[priority].add(i)
        }
        val selected = sortedMapOf<Int, String>()
        var remaining = MAX_BYTES
        if (category == BugCategory.CRASH && exit != null) {
            selected[-1] = "previous_exit reason=${exit.name}"
            remaining -= selected.getValue(-1).length + 1
        }
        for (index in priorities.flatten()) {
            if (selected.size >= MAX_LINES || remaining < 10) break
            val row = events[index]
            val line = line(row, time, row === focus) ?: continue
            // 仅允许上面列举的 ASCII 标记，长度等于 UTF-8 字节数。
            if (line.length > remaining) continue
            selected[index] = line
            remaining -= line.length + 1
        }
        return selected.values.joinToString("\n")
    }
}
