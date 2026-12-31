package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.diagnostics.BugReportLog
import java.util.concurrent.atomic.AtomicLong

/** 只观察引擎实际作出的决定。接收端负责限量存储，不能在测量线程做文件 I/O。 */
internal object GuideDiagnostics {
    @Volatile var sink: ((event: String, fields: String) -> Unit)? = null

    val active get() = sink != null || BugReportLog.current != null

    inline fun emit(event: String, fields: () -> String) {
        val target = sink
        val report = BugReportLog.current
        if (target == null && report == null) return
        try {
            val data = fields()
            report?.record(event, data)
            target?.invoke(event, data)
        } catch (_: Exception) {
            // 诊断不可中断校准、出脉冲或导星。
        }
    }

    fun star(star: Star): String {
        val clip = when {
            !star.saturated -> "none"
            star.flatTopSaturation -> "flat"
            else -> "threshold"
        }
        val raw = star.sourcePeak
        return "x=${star.x}\ty=${star.y}\tsnr=${star.snr}\thfd=${star.hfd}\tmass=${star.mass}" +
            "\tcorrectedPeak=${star.peak}\tclip=$clip" +
            if (raw == null) "" else "\tpeak=${raw.value}\tfullScale=${raw.fullScale}\tpercent=${raw.percent}"
    }

    // 同一相机帧可能被多次使用，seq 只关联帧。一次筛选的检星拒绝和最终决策共用独立 id。
    private val nextId = AtomicLong()
    fun selectionId(): Long? = if (!active) null else nextId.incrementAndGet()

    private fun candidate(seq: Long, id: Long, s: Star, reason: String, score: Double? = null) {
        emit("candidate") { "seq=$seq\tid=$id\treason=$reason\t${star(s)}" + (score?.let { "\tpsf=$it" } ?: "") }
    }

    /** 每次选择单独计数。即使没有一颗星通过检星，也能查到为什么。 */
    fun rejections(seq: Long, id: Long?): ((Star, StarDetector.Rejection) -> Unit)? {
        if (id == null || !active) return null
        var remaining = 8
        return { s, reason ->
            if (remaining-- > 0) candidate(seq, id, s, reason.name.lowercase())
        }
    }

    /** pool 为引擎筛选后的实际候选。null 表示按指定目标锁定，不作亮度排序。 */
    fun selection(
        id: Long?, frame: FrameHub.Frame, stars: List<Star>, detector: StarDetector,
        mode: String, selected: Star?, pool: List<Star>? = null, edge: Double = 0.0,
        minSnr: Double = detector.minSnr, blocked: Star? = null,
        auto: Phd2AutoFind.Result? = null, blockedReason: String = "saturated",
    ) {
        if (id == null || !active) return
        val sat = detector.saturation
        emit("selection") {
            val eligible = pool?.size ?: if (selected == null) 0 else 1
            val threshold = sat.threshold(frame)
            val rawThreshold = (threshold + frame.sourceStep - 1) / frame.sourceStep
            val detail = if (auto == null) "" else {
                val pass = when {
                    selected == null -> 0
                    frame.preferredPeak(selected, sat.preferredPercent) -> 1
                    else -> 2
                }
                "\tbin=${auto.bin}\tpeaks=${auto.peakCount}\tmerged=${auto.merged}\tcrowded=${auto.crowded}" +
                    "\tnearEdge=${auto.nearEdge}\tlowSnr=${auto.lowSnr}\tbadHfd=${auto.badHfd}" +
                    "\tlowContrast=${auto.lowContrast}\tsaturated=${auto.saturated}\tpass=$pass"
            }
            "seq=${frame.seq}\tid=$id\tmode=$mode\tdetected=${stars.size}\teligible=$eligible\tselected=${selected != null}" +
                "\tminSnr=$minSnr\tminHfd=${detector.minHfd}\tmaxHfd=${detector.maxHfd}\tedge=$edge" +
                "\thfdScale=${detector.hfdRefOf(frame.width, frame.height)}" +
                "\tminHfdPx=${detector.minHfdFor(frame)}" +
                "\tlimitPercent=${sat.limitPercent}\tthreshold=$threshold\trawThreshold=$rawThreshold" +
                "\tpreferredPercent=${sat.preferredPercent}\tflatTop=${sat.detectFlatTop}$detail"
        }
        // 即使自动选中的是第 160 颗暗星，也在首条明细保留它。
        val priority = selected ?: blocked
        if (priority != null) candidate(frame.seq, id, priority, if (selected != null) "selected" else blockedReason,
            auto?.scores?.get(priority))
        var remaining = if (priority == null) 16 else 15
        for (s in stars) {
            if (s === priority) continue
            if (remaining-- == 0) break
            val reason = when {
                pool == null -> "other_target"
                s.x < edge || s.y < edge || s.x > frame.width - edge || s.y > frame.height - edge -> "edge"
                s.snr < minSnr -> "low_snr"
                s.saturated -> "saturated"
                pool.any { it === s } -> "eligible"
                else -> "bright"
            }
            candidate(frame.seq, id, s, reason, auto?.scores?.get(s))
        }
    }

    fun tap(seq: Long, x: Double, y: Double, status: String, measured: Star?) {
        emit("tap") {
            "seq=$seq\ttapX=$x\ttapY=$y\tstatus=$status" +
                if (measured == null) "" else "\t${star(measured)}"
        }
    }

    /** 失败帧保留离上次主星最近的拒绝原因，无需再次扫图。 */
    class Detection(private val frame: FrameHub.Frame, primary: GuideStarRef?) {
        private val start = System.nanoTime()
        private val x = primary?.x
        private val y = primary?.y
        private var costUs = 0L
        private var nearestPx: Double? = null
        private var rejectedPx = Double.POSITIVE_INFINITY
        private var rejectedHfd = 0.0
        private var rejection: StarDetector.Rejection? = null

        fun rejected(star: Star, reason: StarDetector.Rejection) {
            if (x == null || y == null) return
            val d = kotlin.math.hypot(star.x - x, star.y - y)
            if (d < rejectedPx) {
                rejectedPx = d
                rejectedHfd = star.hfd
                rejection = reason
            }
        }

        fun finish(stars: List<Star>) {
            costUs = (System.nanoTime() - start) / 1000
            if (x != null && y != null) nearestPx = stars.minOfOrNull { kotlin.math.hypot(it.x - x, it.y - y) }
        }

        fun fields(lost: Boolean) = buildString {
            append("\twidth=${frame.width}\theight=${frame.height}\tdetectUs=$costUs")
            if (lost) {
                append("\tnearestPx=$nearestPx")
                if (rejection != null) append("\tnearestReject=$rejection\trejectPx=$rejectedPx\trejectHfd=$rejectedHfd")
            }
        }
    }

    fun tracking(
        seq: Long, detected: Int, result: TrackResult, tracker: MultiStarTracker, lostFrames: Int, wide: Boolean,
        recoveringUvc: Boolean = false, detection: Detection? = null,
    ) {
        emit("guide") {
            val status = when {
                !result.primaryFound -> "lost"
                result.clippingRejected -> "clipped"
                result.massRejected -> "mass_rejected"
                recoveringUvc || lostFrames > 0 -> "recovered"
                else -> "tracked"
            }
            val primary = tracker.primary
            val measurement = tracker.primaryMeasurement ?: result.rejectedStar
            val reason = when {
                result.starsTotal == 0 -> "reason=missing_reference"
                result.clippingRejected -> "reason=clipped_core"
                result.massRejected -> "medianMass=${result.medianMass}\tmassThreshold=${tracker.massThreshold}"
                recoveringUvc && result.primaryFound -> "action=rebase"
                result.primaryFound -> "dx=${result.offsetX}\tdy=${result.offsetY}"
                result.rejectedStar != null -> if (result.rejectedStar.saturated || result.rejectedStar.clippedCore)
                    "reason=saturated" else if (recoveringUvc) "reason=unverified_target" else "reason=field_mismatch"
                detected == 0 -> "reason=no_stars"
                else -> "reason=outside_window"
            }
            "seq=$seq\tstatus=$status\tdetected=$detected\tused=${result.starsUsed}\ttotal=${result.starsTotal}" +
                "\tsecondaryLost=${result.secondariesLost}\trefined=${result.refined}\twide=$wide" +
                "\tpreviousLosses=$lostFrames\tsearchPx=${if (recoveringUvc && wide) 120 else tracker.searchRegion}\texposureMs=${tracker.exposureMs}" +
                (if (tracker.verifiedSearchRegion > tracker.searchRegion) "\tgroupSearchPx=${tracker.verifiedSearchRegion}\tgroupVerified=${result.verifiedSearch}" else "") +
                "\trefX=${primary?.refX}\trefY=${primary?.refY}\t$reason" +
                detection?.fields(!result.primaryFound).orEmpty() +
                (if (recoveringUvc) "\ttrigger=uvc_restart" else "") +
                if (measurement == null) "" else "\t${star(measurement)}"
        }
    }

    /** 读正在运行的轴实例，含 DEC 误选 PEC 时实际使用的回退算法。 */
    fun algorithm(axis: String, algo: GuideAlgorithm): String = when (algo) {
        is HysteresisAlgorithm -> "${axis}Algo=hysteresis\t${axis}Min=${algo.minMove}" +
            "\t${axis}Gain=${algo.aggression}\t${axis}Hysteresis=${algo.hysteresis}"
        is ResistSwitchAlgorithm -> "${axis}Algo=resist_switch\t${axis}Min=${algo.minMove}" +
            "\t${axis}Gain=${algo.aggression}\t${axis}Fast=${algo.fastSwitchEnabled}"
        is LowpassAlgorithm -> "${axis}Algo=lowpass\t${axis}Min=${algo.minMove}\t${axis}Slope=${algo.slopeWeight}"
        is Lowpass2Algorithm -> "${axis}Algo=lowpass2\t${axis}Min=${algo.minMove}\t${axis}Gain=${algo.aggressiveness}"
        is ZFilterAlgorithm -> "${axis}Algo=zfilter\t${axis}Min=${algo.minMove}\t${axis}Factor=${algo.expFactor}"
        is PredictivePecAlgorithm -> "${axis}Algo=pec\t${axis}Min=${algo.minMove}\t${axis}Gain=${algo.controlGain}" +
            "\t${axis}Prediction=${algo.predictionGain}\t${axis}PeriodSec=${algo.periodSec}"
        else -> "${axis}Algo=off"
    }

    fun calibration(seq: Long, status: String, ci: CalibrationInfo) {
        emit("calibration") {
            "seq=$seq\tstatus=$status\tstepMs=${ci.pulseMs}\twSteps=${ci.wSteps}\tnSteps=${ci.nSteps}" +
                "\twDx=${ci.wDx}\twDy=${ci.wDy}\tnDx=${ci.nDx}\tnDy=${ci.nDy}" +
                "\twPx=${ci.lenWpx}\tnPx=${ci.lenNpx}\tangleDeg=${ci.axisAngleDeg}" +
                "\trateArcsecPerMs=${ci.rateArcsecPerMs}\tscale=${ci.imageScaleAtCal}"
        }
    }
}
