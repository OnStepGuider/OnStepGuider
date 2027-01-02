package com.beichen.guider.diagnostics

import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcStream
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.camera.astro.DepthMode
import com.beichen.guider.camera.astro.FrameBrightness
import com.beichen.guider.link.BleUartLink
import com.beichen.guider.link.BluetoothMountLink
import com.beichen.guider.link.BtSppLink
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.link.TcpLink
import com.beichen.guider.link.UsbSerialLink
import com.beichen.guider.onstep.GotoCenter
import com.beichen.guider.onstep.GotoMotion
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.polar.GotoFieldCheck
import com.beichen.guider.polar.NinaPolarMath
import com.beichen.guider.polar.astap.AstapDatabase

/**
 * The only text originating outside this file is classified before use. Never subscribe
 * to onIo/onLog: they may contain locations, endpoints, paths and full device responses.
 * The sink must enqueue only. Its failures must not interrupt camera or mount I/O.
 */
internal object ConnectionDiagnostics {
    private val lastSample = mutableMapOf<String, Long>()

    @Volatile
    var sink: ((event: String, fields: String) -> Unit)? = null
        set(value) = synchronized(lastSample) {
            lastSample.clear()
            field = value
        }

    val active get() = sink != null || BugReportLog.current != null

    // Keys come only from finite enums and fixed categories. No per-device identifiers.
    private inline fun emit(event: String, key: String? = null, fields: () -> String) {
        val target = sink
        val report = BugReportLog.current
        if (target == null && report == null) return
        try {
            if (key != null) synchronized(lastSample) {
                if (target !== sink) return
                val now = System.nanoTime()
                val prev = lastSample[key]
                if (prev != null && now - prev < 1_000_000_000L) return
                lastSample[key] = now
            }
            val data = fields()
            report?.record(event, data)
            target?.invoke(event, data)
        } catch (_: Exception) {
            // Even a failed recording must leave the connection untouched.
        }
    }

    fun transport(link: OnStepLink?) = when (link) {
        is TcpLink -> "TCP"
        is UsbSerialLink -> "USB"
        is BluetoothMountLink -> link.protocol.name
        is BleUartLink -> "BLE"
        is BtSppLink -> "SPP"
        null -> "NONE"
        else -> "OTHER"
    }

    enum class MountState { ATTACH, CONNECTED, DISCONNECTED, DETACH, OPEN_FAILED }
    enum class IoResult { REPLY, WRITTEN, TIMEOUT, FAILED, CANCELLED, OFFLINE }

    fun mountLink(link: OnStepLink, state: MountState, since: Long? = null, error: Throwable? = null) = emit("mount_link") {
        "transport=${transport(link)}\tstate=$state" + exception(error) +
            if (since == null) "" else "\tms=${(System.nanoTime() - since) / 1_000_000}"
    }

    inline fun opening(link: OnStepLink, open: () -> Unit) {
        if (!active) return open()
        val started = System.nanoTime()
        try {
            open()
        } catch (e: Exception) {
            mountLink(link, MountState.OPEN_FAILED, started, e)
            throw e
        }
    }

    private fun group(command: String) = when (command.take(3)) {
        ":MG", ":Mg" -> "pulse"
        ":D" -> "goto_motion"
        ":GU", ":GX", ":GW" -> "status"
        ":GR", ":GD", ":GA", ":GZ" -> "position"
        ":Sr", ":Sd", ":MS", ":MA", ":MN", ":MP" -> "goto"
        ":CM", ":CS" -> "sync"
        ":Me", ":Mw", ":Mn", ":Ms" -> "motion"
        else -> when (command.take(2)) {
            ":Q" -> "stop"
            ":T" -> "track"
            ":F" -> "focus"
            ":h" -> "home_park"
            ":G" -> "read"
            ":S" -> "set"
            else -> "other"
        }
    }

    fun mountIo(
        client: OnStepClient, link: OnStepLink?, command: String, result: IoResult,
        ms: Long = 0, timeoutMs: Long = 0, error: Throwable? = null, simulated: Boolean = false,
    ) {
        if (!active) return
        val type = if (simulated) "DEMO" else transport(link)
        val group = group(command)
        emit("mount_io", "io:$type:$group:$result") {
            "transport=$type\tgroup=$group\tresult=$result\tms=$ms\ttimeout_ms=$timeoutMs" +
                "\ttx=${client.txCount}\trx=${client.rxCount}\ttimeouts=${client.timeoutCount}" + exception(error)
        }
    }

    fun gotoMotion(sample: GotoMotion.Sample) = emit("goto_motion", "goto:$sample") {
        "state=$sample"
    }

    // 同一秒内可能连续完成取帧、附近解、盲解和偏差判定。逐步记录，不采样，不透传目标、坐标或错误原文。
    enum class CenterStage {
        DISABLED, SUN, NO_CAMERA, BUSY, GOTO, SETTLED, MOUNT_CHANGED, CATALOG_FAILED,
        CAPTURE, CAPTURE_FAILED, OPTICS_MISSING, CAMERA_CHANGED, POSITION_UNCONFIRMED, CANCELLED, EXCEPTION,
    }

    fun centerStage(attempt: Int, stage: CenterStage) = emit("goto_center") {
        "attempt=$attempt\tstage=$stage"
    }

    fun centerSetup(
        exposureMs: Int, toleranceArcsec: Double, focalMm: Double, pixelUm: Double,
    ) = emit("goto_center") {
        "attempt=0\tstage=SETUP\texposure_ms=$exposureMs\ttolerance_arcsec=$toleranceArcsec" +
            "\tfocal_mm=$focalMm\tpixel_um=$pixelUm"
    }

    fun centerFrame(
        attempt: Int, raw: Boolean, width: Int, height: Int, scaleFactor: Double, bin: Int,
        customCatalog: Boolean, catalogStars: Int, database: AstapDatabase? = null,
    ) = emit("goto_center") {
        "attempt=$attempt\tstage=FRAME\traw=$raw\tw=$width\th=$height\tscale_factor=$scaleFactor\tbin=$bin" +
            if (database != null) "\tsolver=ASTAP\tdatabase=$database"
            else "\tsolver=CATALOG\tcustom_catalog=$customCatalog\tcatalog_stars=$catalogStars"
    }

    fun centerAstap(attempt: Int, blind: Boolean, success: Boolean, references: Int?) = emit("goto_center") {
        val stage = if (success) "SOLVED" else "NO_SOLUTION"
        "attempt=$attempt\tstage=$stage\tsolver=ASTAP\tblind=$blind\treferences=${references ?: -1}"
    }

    fun centerCheck(attempt: Int, outcome: GotoFieldCheck.Outcome, delta: Double?) = emit("goto_center") {
        "attempt=$attempt\tstage=CHECK\toutcome=$outcome" +
            if (delta == null) "" else "\tdifference_arcsec=$delta"
    }

    fun centerSolve(
        attempt: Int, blind: Boolean, detected: Int?, matched: Int?, confidence: Double?,
    ) = emit("goto_center") {
        val stage = when {
            matched != null -> "SOLVED"
            detected == null -> "DETECTION_FAILED"
            detected < 4 -> "TOO_FEW_STARS"
            else -> "NO_MATCH"
        }
        "attempt=$attempt\tstage=$stage\tblind=$blind\tdetected=${detected ?: -1}" +
            if (matched == null) "" else "\tmatched=$matched\tconfidence=$confidence"
    }

    fun centerMeasurement(attempt: Int, error: Double, offset: Double, rejected: Boolean) = emit("goto_center") {
        "attempt=$attempt\tstage=MEASURED\terror_arcsec=$error\tcommand_offset_arcsec=$offset\trejected=$rejected"
    }

    fun centerFinish(result: GotoCenter.Result) = emit("goto_center") {
        when (result) {
            is GotoCenter.Result.Centered -> "attempt=${result.iterations}\tstage=CENTERED"
            is GotoCenter.Result.OffTarget -> "attempt=${result.iterations}\tstage=OFF_TARGET"
            is GotoCenter.Result.GotoRejected -> "attempt=${result.iteration}\tstage=GOTO_REJECTED"
            is GotoCenter.Result.SlewTimeout -> "attempt=${result.iteration}\tstage=SLEW_TIMEOUT"
            is GotoCenter.Result.StopUnconfirmed -> "attempt=${result.iteration}\tstage=STOP_UNCONFIRMED"
            is GotoCenter.Result.SolveFailed -> "attempt=${result.iteration}\tstage=SOLVE_FAILED"
        }
    }

    // Reuse only existing :GU observations. Never poll the mount on behalf of recording.
    inline fun mountStatus(simulated: Boolean, read: () -> OnStepCmd.Status) {
        emit("mount_status", if (simulated) "status:demo" else "status:real") {
            val s = read()
            "simulated=$simulated\ttracking=${s.tracking}\tslewing=${s.slewing}\tparked=${s.parked}" +
                "\thome=${s.atHome}\tguide=${s.guideActive}\tpulse=${s.pulseGuideActive}\trate=${s.trackingRate.name}" +
                "\tpulse_rate=${s.pulseRateSelect ?: -1}\tguide_rate=${s.guideRateSelect ?: -1}\terror_code=${s.errorCode ?: -1}"
        }
    }

    enum class PolarStage {
        MOVE_START, MOVE_STOP, MOVE_CANCELLED, MOVE_FAILED,
        SETTLED, REPOSITION, CAPTURE_FAILED, SOLVE_FAILED, VERIFY_BLIND, ACCEPTED, GEOMETRY_REJECTED, COMPLETE,
    }

    fun polarMotion(point: Int, stage: PolarStage, target: Double, travel: Double, gear: Int, ms: Long) =
        emit("polar_point") {
            "point=$point\tstage=$stage\ttarget_deg=$target\tmount_delta_deg=$travel\tguide_rate=$gear\tms=$ms"
        }

    // 只存本轮的相对角度。不要透传极轴页的日志，其中有站点和绝对指向。
    fun polarPoint(
        point: Int, stage: PolarStage, manual: Boolean, targetDeg: Double,
        mountDeg: Double? = null, solvedRaDeg: Double? = null, separationDeg: Double? = null,
        declination: NinaPolarMath.MountDeclination? = null,
    ) = emit("polar_point") {
        buildString {
            append("point=$point\tstage=$stage\tmanual=$manual\ttarget_deg=$targetDeg")
            mountDeg?.let { append("\tmount_delta_deg=$it") }
            solvedRaDeg?.let { append("\tsolved_ra_delta_deg=$it") }
            separationDeg?.let { append("\tsky_sep_deg=$it") }
            if (stage == PolarStage.COMPLETE && declination != null) {
                append("\tdec_spread_arcsec=%.3f".format(java.util.Locale.ROOT, declination.spreadArcsec))
                append("\tdec_resolution_arcsec=${declination.resolutionArcsec}")
                append("\tdec_warning=${declination.exceedsThreshold}")
            }
        }
    }

    enum class CameraState {
        OPENING, PERMISSION_DENIED, USB_FAILED, INTERFACE_FAILED, SESSION_FAILED, OPEN_FAILED,
        CONNECTED, STARTED, START_FAILED, CAPTURE_FAILED, INVALID_FRAME, TIMEOUT, IO_ERROR,
        STREAM_REJECTED, FALLBACK, SESSION_LOST, UNPLUGGED, CLOSED, CANCELLED,
        PAUSED, SOFT_PAUSE, RESUMED, RESUME_FAILED,
    }

    enum class CameraPhase { OPEN, INIT, FORMAT, EXPOSURE, GAIN, START, FRAME, STOP, CAPTURE, BULB, FOCUS, HALF_PRESS, FULL_PRESS, RELEASE }
    enum class PtpBrand { FUJI, CANON, SONY, NIKON, PTP }

    private fun hex16(code: Int) = "0x" + (code and 0xffff).toString(16).uppercase().padStart(4, '0')

    // 事务层只有操作码和返回码，绝不记录参数、对象句柄、原始数据及文件名。
    // 探测可选属性时会收到不支持/忙，单条拒绝不等价于最终拍照失败。
    fun ptpResponse(brand: PtpBrand, operation: Int, code: Int) {
        if (code == 0x2001 || code == 0x2019 || code == 0x201f) return
        val phase = if (code == 0xffff) "LOCAL_IO" else "PTP_RESPONSE"
        emit("ptp_link", "ptp:$brand:$phase:$operation") {
            "vendor=$brand\tphase=$phase\top=${hex16(operation)}\trc=${hex16(code)}"
        }
    }

    // 单次繁忙无需记录，只有拍后恢复耗尽重试才标记取景失败，避免误报为曝光失败。
    fun ptpLiveResumeFailure(brand: PtpBrand, operation: Int, code: Int, attempts: Int) {
        emit("ptp_link") {
            "vendor=$brand\tphase=START\tstate=RESUME_FAILED\top=${hex16(operation)}\trc=${hex16(code)}\tattempt=$attempts"
        }
    }

    // 上层也会生成通用错误（如自动对焦失败）。和机身实际回包分开标记。
    fun ptpFailure(brand: PtpBrand, phase: CameraPhase, code: Int) {
        if (code == 0x2001 || code == 0x201f) return
        emit("ptp_link") { "vendor=$brand\tphase=$phase\tstate=CAPTURE_FAILED\trc=${hex16(code)}" }
    }

    fun sdkFailure(vendor: AstroVendor, main: Boolean, phase: CameraPhase, code: Int) =
        emit("astro_link", "sdk:$vendor:$main:$phase") {
            "vendor=$vendor\trole=${role(main)}\tphase=$phase\tstate=SDK_ERROR\tcode=$code"
        }

    fun qhyTimeout(main: Boolean, lastTransfer: Int) = emit("astro_link") {
        "vendor=QHY\trole=${role(main)}\tphase=FRAME\tstate=TIMEOUT\tlastTransfer=$lastTransfer"
    }

    private fun exception(error: Throwable?) =
        if (error == null) "" else "\terror=${error.javaClass.simpleName}"

    private fun ids(vid: Int?, pid: Int?) =
        if (vid == null || pid == null) "" else "\tvid=$vid\tpid=$pid"

    private fun role(main: Boolean) = if (main) "MAIN" else "GUIDE"

    fun astroLink(
        vendor: AstroVendor, state: CameraState, main: Boolean = false,
        vid: Int? = null, pid: Int? = null, error: Throwable? = null,
    ) {
        if (!active) return
        val key = when (state) {
            CameraState.PAUSED, CameraState.SOFT_PAUSE, CameraState.RESUMED, CameraState.RESUME_FAILED,
            CameraState.INVALID_FRAME, CameraState.CAPTURE_FAILED -> "astro:$main:$vendor:$state"
            else -> null
        }
        emit("astro_link", key) {
            "role=${role(main)}\tvendor=$vendor\tstate=$state" + ids(vid, pid) + exception(error)
        }
    }

    fun astroSettings(
        vendor: AstroVendor, main: Boolean, mode: DepthMode, exposureUs: Long? = null,
        gain: Int? = null, bin: Int? = null, accepted: Boolean? = null,
    ) = emit("astro_settings") {
        buildString {
            append("role=${role(main)}\tvendor=$vendor\tmode=$mode")
            exposureUs?.let { append("\texposure_us=$it") }
            gain?.let { append("\tgain=$it") }
            bin?.let { append("\tbin=$it") }
            accepted?.let { append("\taccepted=$it") }
        }
    }

    fun output(format: AstroFormat) = when (format.output) {
        "RAW8", "RAW16", "Grey8", "Grey16", "MONO8" -> format.output
        else -> "UNKNOWN"
    }

    fun astroFrame(
        vendor: AstroVendor, main: Boolean, width: Int, height: Int, format: AstroFormat,
        guideBits: Int? = null,
    ) {
        if (!active) return
        emit("astro_frame", "frame:$main:$vendor") {
            "role=${role(main)}\tvendor=$vendor\twidth=$width\theight=$height\toutput=${output(format)}" +
                "\tbits=${format.bits ?: 0}\testimate=${format.estimate ?: 0}\talignment=${format.alignment.name}" +
                "\thw_bin=${format.hardwareBin}\twarning=${format.warning != null}" +
                if (guideBits == null) "" else "\tguide_bits=$guideBits"
        }
    }

    enum class StreamPhase {
        START_TRIGGER, START_VIDEO, PULL_ERROR, DARK_REJECTED, RECOVERED,
        RESTART_TRIGGER, RESTART_VIDEO, FALLBACK_VIDEO, RESTART_FAILED,
    }

    fun toupStream(main: Boolean, phase: StreamPhase, code: Int? = null) {
        if (!active) return
        val key = if (phase == StreamPhase.PULL_ERROR) "pull:$main" else null
        emit("toup_stream", key) {
            "role=${role(main)}\tphase=$phase" + if (code == null) "" else "\tcode=$code"
        }
    }

    fun toupBrightness(index: Int, stats: FrameBrightness.Stats, shift: Boolean, range: IntRange? = null) {
        if (!active) return
        emit("toup_brightness", if (shift) "toup:shift" else "toup:sample") {
            "frame=$index\tshift=$shift\tmean=${stats.mean}\tmedian=${stats.median}\tp99=${stats.p99}\tmax=${stats.max}" +
                (range?.let { "\tmin16=${it.first}\tmax16=${it.last}" } ?: "")
        }
    }

    fun uvc(state: CameraState, stream: UvcStream? = null, error: Throwable? = null) = emit(
        "uvc_link", if (state == CameraState.INVALID_FRAME) "uvc:frame" else null,
    ) {
        val fields = if (stream == null) "" else {
            val format = when (stream.format) {
                UvcFormats.FRAME_MJPEG -> "MJPEG"
                UvcFormats.FRAME_YUYV -> "YUYV"
                else -> "UNKNOWN"
            }
            "\twidth=${stream.width}\theight=${stream.height}\tformat=$format"
        }
        "state=$state" + fields + exception(error)
    }

    fun ptp(
        state: CameraState, vid: Int? = null, pid: Int? = null, error: Throwable? = null, failures: Int? = null,
    ) = emit("ptp_link", if (state == CameraState.IO_ERROR) "ptp:io" else null) {
        "state=$state" + ids(vid, pid) + exception(error) + if (failures == null) "" else "\tfailures=$failures"
    }
}
