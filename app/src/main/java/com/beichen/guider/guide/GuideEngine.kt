package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class GuideState { IDLE, ACQUIRING, CALIBRATING, GUIDING, STAR_LOST, ASSISTANT, ERROR }

/** 一次校准留下的完整记录，给「查看校准数据」用 */
data class CalibrationInfo(
    val wDx: Double,          // 西向：px/ms
    val wDy: Double,
    val nDx: Double,          // 北向：px/ms
    val nDy: Double,
    val pulseMs: Int,         // 单步脉冲宽度
    val lenWpx: Double,
    val lenNpx: Double,
    val theoryPx: Double,
    val atMs: Long,
    val wSteps: Int = 1,      // 西向打了几步（PHD2 也是累计多步再算速率）
    val nSteps: Int = 1,
    /** 校准时用的导星速率（″/ms），用来查「速率改了但没重新校准」（mount.cpp:1280） */
    val rateArcsecPerMs: Double = 0.0,
    /**
     * 校准时赤道仪的赤纬（度）。
     * PHD2 的赤纬补偿不是「绝对 1/cos(dec)」，而是把校准时测到的 RA 速率按
     * `xRate = xRate_cal / cos(dec_cal) * cos(dec_now)` 换到当前赤纬（mount.cpp:1398），
     * 所以必须记住校准时赤纬，否则在高赤纬做的校准会被重复补偿一次。
     */
    val calDecDeg: Double = 0.0,
    /** 未读到校准赤纬时，calDecDeg 只是存储占位值，不能用于补偿。 */
    val calDecKnown: Boolean = false,
    /** 校准时的像元比例（″/px）：PHD2 SanityCheck「与上次校准比较」要求两次 image scale 差 < 0.1″/px */
    val imageScaleAtCal: Double = 0.0,
) {
    val wTotalMs: Int get() = pulseMs * wSteps
    val nTotalMs: Int get() = pulseMs * nSteps
    val raAngleDeg: Double get() = Math.toDegrees(kotlin.math.atan2(wDy, wDx))
    val decAngleDeg: Double get() = Math.toDegrees(kotlin.math.atan2(nDy, nDx))
    /** 两个轴之间的夹角，正常应该接近 90°（相机 X/Y 正交） */
    val axisAngleDeg: Double
        get() {
            val a = Math.toDegrees(kotlin.math.atan2(wDy, wDx))
            val b = Math.toDegrees(kotlin.math.atan2(nDy, nDx))
            var d = abs(a - b)
            if (d > 180) d = 360 - d
            return d
        }
    val raPxPerMs: Double get() = hypot(wDx, wDy)
    // DEC OFF stores a perpendicular vector for coordinate projection only, without a measured rate.
    val decPxPerMs: Double get() = if (nSteps > 0) hypot(nDx, nDy) else 0.0
}

/** 校准过程中 PHD2 风格的提示（失败 / advisory / 完成后的 SanityCheck 提醒），界面用弹窗如实告知 */
enum class CalibAlertLevel { FAILURE, ADVISORY, SANITY }

data class CalibAlert(
    val level: CalibAlertLevel,
    val title: String,
    val message: String,
    /** 次级说明（PHD2 的 GuideLog 细节：步数、距离、角度、费率比等） */
    val detail: String = "",
    /** PHD2 SanityCheck 的提醒框带「Details...」按钮，这里对应「校准详情…」 */
    val showCalibDetailsButton: Boolean = false,
)

data class GuideSample(
    val timestampMs: Long,
    val errX: Double,
    val errY: Double,
    val pulseRaMs: Int,
    val pulseDecMs: Int,
    val snr: Double,
    val errArcsec: Double = 0.0,
    val rmsArcsec: Double = 0.0,
    val raCorrPx: Double = 0.0,
    val decCorrPx: Double = 0.0,
    val arcsecPerPixel: Double = 0.0,
    val uvc: Boolean = false,
    val estimatedScale: Boolean = false,
) {
    // 校准得到的是纠偏量。面板和远程事件显示相反方向的实测偏差。
    val raErrorPx get() = -raCorrPx
    val decErrorPx get() = -decCorrPx
    val plotRa get() = if (uvc) raErrorPx * arcsecPerPixel else raErrorPx
    val plotDec get() = if (uvc) decErrorPx * arcsecPerPixel else decErrorPx
}

/**
 * 导星引擎（v2.0）：校准 + PHD2 算法闭环。
 *
 * 与 v1.x 的 PID 相比，这里换成了 PHD2 的做法（src/mount.cpp:978-1050）：
 *   1. 相机像素误差先变换到「RA 轴 / Dec 轴」的像素误差（PHD2 的
 *      TransformCameraCoordinatesToMountCoordinates）。用校准得到的两个单位
 *      向量就把相机转角和镜像一起解掉了。
 *   2. 两个轴各自过一遍导星算法（RA 默认 Hysteresis，Dec 默认 ResistSwitch），
 *      算法输出仍是像素。
 *   3. 像素 → 毫秒：ms = 像素 ÷ 该轴实测「像素/毫秒」（没校准时按物理值
 *      导星速率 ÷ 像元比例）。PHD2 在 Mount::MoveAxis 里做同一件事。
 *
 * 校准：往西、往北各打一个固定脉冲，量出星点位移向量（像素/毫秒），
 * 两条向量既给出方向（相机转角/镜像），也给出实测速度。
 */
class GuideEngine(
    private val client: OnStepClient,
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val onSample: (GuideSample) -> Unit,
    private val onStars: (List<Star>, Star?) -> Unit,
    private val onMessage: (String) -> Unit,
    private val onState: (GuideState) -> Unit,
    /** 校准存盘之后的通知：界面拿它把新校准回写进「当前设备」（设备配置功能） */
    private val onCalibrationSaved: (() -> Unit)? = null,
    /** 校准失败 / advisory / SanityCheck 提醒：界面弹 PHD2 风格 AlertDialog */
    private val onCalibrationAlert: ((CalibAlert) -> Unit)? = null,
) {

    companion object {
        private const val SEARCH_RADIUS_PX = 45.0
        private const val CAL_PULSE_MS = 750
        private const val RMS_WINDOW = 40

        /** 校准目标累计位移（px）＝ PHD2 CalstepDialog::DEFAULT_DISTANCE（calstep_dialog.h:77） */
        private const val CAL_DISTANCE = 25.0

        /** 校准步数基准＝ PHD2 CalstepDialog::DEFAULT_STEPS（calstep_dialog.h:76），用来反算步长 */
        private const val CAL_STEPS = 12

        /** 手机端步数硬上限（PHD2 是 60，scope.cpp:56；我们限 20 免得校准拖太久） */
        /** 校准步数上限：PHD2 的 MAX_CALIBRATION_STEPS = 60（scope.cpp:56） */
        private const val CAL_MAX_STEPS = 60

        /** 显式指定的锁定点最多认多久（10 分钟），过期就当没设过，改以星点自身位置为参考 */
        private const val LOCK_TTL_MS = 10 * 60 * 1000L

        /**
         * 点击选星的「吸附半径」（相机像素）：落点这么近已经有检出的星，就直接锁在它身上（质心更准）。
         * 超出这个半径也不再拒绝 —— 锁定点就放在你点的位置，再去实测（见 selectStarAt）。
         */
        private const val TAP_SNAP_PX = 14.0

        /** PHD2 默认最大脉冲 + 硬上限（scope.cpp:45-50 DefaultMaxRaDuration / MAX_DURATION_MAX） */
        private const val DEFAULT_MAX_PULSE_MS = 2500.0
        private const val MAX_DURATION_MAX = 8000.0

        /** 星点离画面边的余量：PHD2 用 searchRegion + extraEdgeAllowance（star.cpp:931，extra=15） */
        private const val EDGE_EXTRA_PX = 15

        /** 星点质量突变容差：PHD2 DefaultMassChangeThreshold = 0.5（guider_multistar.cpp:182）；
         *  默认值放 Prefs（可关、可调），这里只留说明 */
        @Suppress("unused")
        private const val MASS_CHANGE_PCT_DEFAULT = 50

        /** 星点质量下限（star.cpp 的 min mass 门槛，我们取 StarDetector 同一个值） */
        private const val STAR_MIN_MASS = 10.0

        /** PHD2 限制校准赤纬在 ±60° 内。本应用还对当前赤纬沿用相同的保守限制。 */
        private const val DEC_COMP_LIMIT_DEG = 60.0

        /** PHD2 scope.h:133-135：清回差要连续 3 次同向有效、最多清 60s、最少走 3px 才算清开 */
        private const val BL_MIN_CLEARING_DISTANCE = 3.0
        private const val BL_MAX_CLEARING_TIME_MS = 60_000

        /** PHD2 scope.cpp:58 CAL_ALERT_ORTHOGONALITY_TOLERANCE：RA/DEC 轴偏离 90° 超过 12.5° 就提示 */
        private const val CAL_ALERT_ORTHOGONALITY_TOLERANCE_DEG = 12.5

        /** PHD2 scope.cpp:57-59 SanityCheckCalibration 的其余阈值 */
        private const val CAL_ALERT_MINSTEPS = 4
        private const val CAL_ALERT_AXISRATES_TOLERANCE = 0.20
        private const val CAL_ALERT_DECRATE_DIFFERENCE = 0.20

        /** PHD2 scope.cpp:64-65 / BL_BACKLASH_MIN_COUNT：南向微调与清回差阈值 */
        private const val MAX_NUDGES = 3
        private const val NUDGE_TOLERANCE_PX = 2.0
        private const val NUDGE_ANGLE_TOLERANCE_DEG = 40.0
        private const val SOUTH_ANGLE_TOLERANCE_DEG = 30.0
        private const val BL_BACKLASH_MIN_COUNT = 3

        /** 轴变换判退化下限（与靛空台 projectError 一致：|sinθ| < 0.2 视为无法可靠分离两轴） */
        private const val AXIS_ORTHO_MIN = 0.2
    }

    private val detector = StarDetector()
    @Volatile private var job: Job? = null
    internal val settling = GuideSettling()
    @Volatile internal var exposureCamera: GuideExposureCamera? = null

    internal suspend fun stopAndJoin() {
        val previous = job
        stop()
        previous?.join()
    }

    @Synchronized
    internal fun dither(amount: Double, raOnly: Boolean, request: SettleRequest,
                        owner: CompletableDeferred<SettleEvent.Done>? = null) {
        check(state == GuideState.GUIDING && prefs.guideOutput && prefs.raAlgo != 0) {
            "Dither requires guiding with RA output enabled"
        }
        require(amount.isFinite() && amount > 0 && amount <= prefs.searchRegionPx) {
            "Dither amount must be positive and within the search region"
        }
        val frame = checkNotNull(FrameHub.latest) { "No camera frame" }
        val move = DitherMove.choose(amount, raOnly || !hasDecCalibration || prefs.decAlgo == 0 || decMode() != DecGuideMode.BOTH,
            checkNotNull(wVec), checkNotNull(nVec), checkNotNull(lockPx), frame.width, frame.height)
        settling.request(request, frame.seq, checkNotNull(move) { "没有安全的抖动位置" }, owner = owner)
    }

    internal fun capturePlan(options: DitherOptions, total: Int,
                             status: suspend (String) -> Unit = {}): CaptureDither {
        val session = job
        fun ready() {
            check(session != null && job === session && session.isActive && state == GuideState.GUIDING &&
                client.isReady() && lockPx != null && pendingReselect == null && !FrameHub.remoteStopped &&
                (FrameHub.isCameraFresh() || FrameHub.changingExposure())) { "请先锁定导星并保持连接，或关闭连拍抖动" }
            check(prefs.guideOutput && prefs.raAlgo != 0) { "连拍抖动需要启用赤经导星输出" }
            check(!settling.active) { "已有导星稳定任务，请稍后重试" }
            check(options.amount <= prefs.searchRegionPx) { "抖动幅度超过导星搜索半径" }
        }
        return CaptureDither(options, total, ::ready, { cfg ->
            val owner = CompletableDeferred<SettleEvent.Done>()
            try {
                synchronized(this) {
                    ready()
                    dither(cfg.amount, cfg.raOnly, cfg.settle, owner)
                }
                val result = withTimeoutOrNull(cfg.timeout * 1000L) { owner.await() }
                check(result != null && result.error != "Settling timed out") { "等待导星稳定超时" }
                check(result.error == null) { "导星稳定中断，已停止连拍（${result.error}）" }
            } finally {
                settling.cancel(owner, "Capture cancelled or timed out")
            }
        }, status, awaitFrame = {
            // 已开始的一组可继续收片。新组和抖动必须等到相机完成换档，不能用上一档的帧。
            while (FrameHub.changingExposure()) {
                ready()
                delay(40)
            }
        })
    }

    /** 空闲时的单帧侦测任务（同一时刻只跑一个） */
    private var detectJob: Job? = null

    /** 自动选星的一次性任务（和空闲检星互不干扰） */
    private var selectJob: Job? = null

    /**
     * 选星/实测的「代次」：手动点星实测、自动选星、清空星点每改一次锁定状态就递增。
     * 后台实测协程只在自己那一代仍然有效、且仍处于空闲/错误状态时才允许回写锁定点，
     * 避免点星后马上开始导星/校准 / 断线清空时，迟到的实测结果把正在用的锁定点改掉。
     */
    private val selectSeq = java.util.concurrent.atomic.AtomicLong(0L)

    private fun selectionStillValid(token: Long): Boolean =
        selectSeq.get() == token && (state == GuideState.IDLE || state == GuideState.ERROR)

    // 丢星时导星协程仍在运行。UI 只提交请求，导星循环用请求之后的新帧完成换星。
    private sealed class Reselect {
        val afterSeq = FrameHub.latest?.seq ?: 0L
        class Tap(val x: Double, val y: Double, val width: Int, val height: Int) : Reselect()
        class Auto : Reselect()
    }

    @Volatile
    private var pendingReselect: Reselect? = null

    @Synchronized
    private fun requestReselect(request: Reselect): Boolean {
        if (state != GuideState.STAR_LOST) return false
        pendingReselect = request
        onMessage("正在等待下一帧确认选星")
        return true
    }

    /**
     * 校准进度文字，照 PHD2 状态栏的口径（`Calibrating: West step 6 of 12`）：
     * 界面在校准中直接显示这一行，不用等日志。
     */
    @Volatile
    var calibStatus: String = ""
        private set

    /** 校准失败原因（Msg 文案），calibAxis 失败时写，调用方直接播 */
    private var calibFail: String = ""

    /** 最近一帧检出的星（点击选星用；按帧尺寸变化自动失效） */
    @Volatile
    private var lastStars: List<Star>? = null
    @Volatile
    private var lastStarsW: Int = 0
    @Volatile
    private var lastStarsH: Int = 0

    /** 多星跟踪器（PHD2 GuiderMultiStar 的移植，见 guide/MultiStarTracker.kt） */
    private val tracker = MultiStarTracker()
    internal val uvcSampling = UvcSampling(scope, prefs, onMessage)

    internal fun onUvcModeReady(attachment: String, source: String, width: Int, height: Int) {
        val previous = uvcSampling.current
        val mode = UvcMode(source, width, height)
        uvcSampling.ready(attachment, source, width, height)
        // The preference still contains the requested/previous mode until UVC confirmation completes.
        val record = prefs.calibrationRecord
        if ((previous != null && previous != mode && calibrated) ||
            (record.isNotEmpty() && !mode.acceptsCalibration(record))) {
            clearCalibration()
            onMessage("UVC 实际画幅或相机改变，下次导星需要重新校准")
        } else if (previous == null && record.endsWith(",${mode.calibrationKey}") && !calibrated) {
            restoreCalibration()
        }
    }

    internal fun detachUvc() {
        if (uvcSampling.current != null) {
            wVec = null
            nVec = null
            calibInfo = null
        }
        uvcSampling.clear()
    }

    internal fun verifiedSearchLimit(): Int {
        val base = prefs.searchRegionPx
        if (!prefs.useMultiStar || prefs.maxStars < 3) return base
        return uvcSampling.scale()?.searchLimit(base) ?: base
    }

    // 每次真实断流都是独立的边界（即使两次断流之间没有新帧）。跟踪器只在导星协程中恢复。
    private class UvcInterruption(val afterSeq: Long)
    @Volatile private var uvcInterruption: UvcInterruption? = null

    /** UVC 流确已关闭时通知。正常等帧、切换预览和曝光间隙不调用。 */
    @Synchronized
    internal fun onUvcStreamInterrupted() {
        if (state != GuideState.GUIDING && state != GuideState.STAR_LOST) return
        val afterSeq = FrameHub.latest?.seq ?: 0L
        uvcInterruption = UvcInterruption(afterSeq)
        pendingReselect = null
        GuideDiagnostics.emit("uvc_interrupted") { "afterSeq=$afterSeq\tstate=${state.name}" }
    }

    /** 最近一帧的星点监测快照，界面每 2 秒取一次 */
    @Volatile
    var monitor: StarMonitor? = null
        private set

    /** 只读副本。等待相机回帧不计为一次丢星。 */
    @Volatile
    var consecutiveLostFrames: Int = 0
        private set

    /** 星点历史（HFD / SNR 曲线用），只保留最近 150 帧 */
    private val starHistory = ArrayList<StarPoint>(160)

    fun historySnapshot(): List<StarPoint> = synchronized(starHistory) { starHistory.toList() }

    /** 主星是否处于丢失状态（界面据此画红框、响提示音） */
    @Volatile
    var starLost: Boolean = false
        private set

    @Volatile
    var state: GuideState = GuideState.IDLE
        private set

    /** 漂移采样剩余秒数。助手运行中为 0 表示已转入空程测量。 */
    @Volatile
    var assistantRemainingSec: Int = 0
        private set

    @Volatile var assistantLive: AssistantReport? = null
        private set
    @Volatile var assistantStage = ""
        private set
    @Volatile var assistantBacklashPending = false
        private set
    @Volatile private var finishSampling = false
    @Volatile var polarEstimate = PolarEstimate()
        private set
    @Volatile private var guideDecInverted = false

    fun finishAssistantSampling() {
        if (assistantBacklashPending && (assistantLive?.durationSec ?: 0) < 120) return
        if (state == GuideState.ASSISTANT && assistantRemainingSec > 0 &&
            (assistantLive?.samples ?: 0) >= 8) finishSampling = true
    }

    private fun calibrationWarning(): String {
        val ci = calibInfo ?: return "请先校准导星两轴。"
        return when {
            !hasDecCalibration -> "仅完成赤经校准，请开启赤纬导星并重新校准两轴。"
            !soundAxes(wVec, nVec) || abs(ci.axisAngleDeg - 90) > 12 -> "两轴夹角异常，建议重新校准。"
            ci.rateArcsecPerMs > 0 && abs(prefs.guideArcsecPerMs / ci.rateArcsecPerMs - 1) > 0.1 ->
                "导星速率已变化，请重新校准。"
            ci.imageScaleAtCal > 0 && abs(ci.imageScaleAtCal - prefs.pixelScale) > 0.1 ->
                "像元比例已变化，请重新校准。"
            else -> ""
        }
    }

    /** 校准结果：每毫秒推进的像素向量（西向 / 北向） */
    private var wVec: DoubleArray? = null
    private var nVec: DoubleArray? = null

    /** 连续撞限长计数（PHD2 的 m_raLimitReachedCount，scope.cpp:63/765-768：满 5 次提示一次） */
    private var raLimitCount = 0
    private var decLimitCount = 0

    /**
     * 把算法输出的脉冲毫秒夹到该轴的限长里；连续撞 5 次给一句提示。
     *
     * PHD2 的同一处：scope.cpp:765-768 连续 5 次才弹一次（避免刷屏），
     * 提示文案分三档（scope.cpp:661-722 BringUpLimitAlert）：
     *   1. 用户把限长调低于默认 2500 → "Your %s is preventing PHD from making adequate corrections..."
     *   2. 限长 ≥ 默认 2500 → "PHD2 is not able to make sufficient corrections in ..."
     *   3. 已经顶到最大值 8000（MAX_DURATION_MAX）→ "Even using the maximum moves, PHD2 can't properly correct..."
     */
    private fun clampPulse(v: Double, maxMs: Double, isRa: Boolean): Double {
        if (abs(v) <= maxMs) {
            if (isRa) raLimitCount = 0 else decLimitCount = 0
            return v
        }
        val axisName = if (isRa) "赤经" else "赤纬"
        val n = if (isRa) ++raLimitCount else ++decLimitCount
        if (n == 5) {
            val msg = when {
                maxMs >= MAX_DURATION_MAX -> Msg.cantCorrectAtMax(axisName, maxMs.toInt())
                maxMs >= DEFAULT_MAX_PULSE_MS -> Msg.cantCorrect(axisName)
                else -> Msg.maxPulseTooSmall(axisName, maxMs.toInt())
            }
            onMessage(msg)
            if (isRa) raLimitCount = 0 else decLimitCount = 0
        }
        return if (v > 0) maxMs else -maxMs
    }

    /**
     * 丢星原因分类（PHD2 guider_multistar.cpp:403-419 StarStatusStr 那套）。
     * PHD2 是 Star::Find 返回错误码，我们这边是「搜索区域里没找到」，
     * 所以退一步：看看搜索区域外一圈有没有可疑目标，据此报原因。
     */
    private fun lossReason(stars: List<Star>, w: Int, h: Int): String {
        val p = tracker.primary
        if (p == null) return Msg.STAR_NOT_SELECTED
        if (stars.isEmpty()) return Msg.STAR_NO_STAR
        val near = stars.minByOrNull { hypot(it.x - p.x, it.y - p.y) } ?: return Msg.STAR_NO_STAR
        val d = hypot(near.x - p.x, near.y - p.y)
        val wD = w.toDouble()
        val hD = h.toDouble()
        val edge = minOf(near.x, near.y, wD - near.x, hD - near.y)
        val edgeLimit = prefs.searchRegionPx + EDGE_EXTRA_PX
        val oldMass = p.mass
        return when {
            d > prefs.searchRegionPx * 3.0 -> Msg.STAR_NO_STAR
            edge < edgeLimit -> Msg.STAR_NEAR_EDGE
            near.snr < prefs.minStarSnr -> Msg.starLowSnr(near.snr, prefs.minStarSnr)
            near.hfd < prefs.minStarHfd || near.hfd > prefs.maxStarHfd ->
                Msg.starBadHfd(near.hfd, prefs.minStarHfd, prefs.maxStarHfd)
            oldMass > 1.0 && prefs.massChangeDetect &&
                abs(near.mass - oldMass) / oldMass > prefs.massChangePct / 100.0 ->
                Msg.starMassChanged(oldMass, near.mass, prefs.massChangePct.toInt())
            near.mass < STAR_MIN_MASS -> Msg.starLowMass(near.mass)
            else -> Msg.starLost(prefs.searchRegionPx, stars.size)
        }
    }

    /** 上一次校准的完整记录（角度、位移、理论值…），供「查看校准数据」展示 */
    @Volatile
    var calibInfo: CalibrationInfo? = null
        private set

    private val rmsWindow = ArrayDeque<Double>()

    @Volatile
    var lastErrArcsec: Double = 0.0
        private set

    @Volatile
    var lastRmsArcsec: Double = 0.0
        private set

    /** 锁定位置（相机像素坐标）。自动选星会写它，服务器模式的 set_lock_position 也能改 */
    @Volatile
    var lockPx: DoubleArray? = null
        private set

    /** 只有用户点选或服务器明确指定的目标可以覆盖自动选星的饱和限制。 */
    private data class Selection(
        val position: DoubleArray, val explicit: Boolean, val measured: Star? = null,
        val at: Long = System.currentTimeMillis(),
    )

    @Volatile
    private var selection: Selection? = null

    private fun activeSelection() = selection?.takeIf { System.currentTimeMillis() - it.at < LOCK_TTL_MS }

    fun lockPosition(): DoubleArray? = lockPx

    /**
     * 锁定点是「用户随手点的位置」而不是检出的星点（画面上用虚线圈标出来）。
     * PHD2 里手点也是允许的：它把锁定点放上去，再由后面的测量决定这颗星够不够亮。
     */
    @Volatile
    var lockIsManual: Boolean = false
        private set

    /** 导星中不允许改锁定点：参考点一动，误差基准就乱了 */
    fun setLockPosition(x: Double, y: Double): Boolean {
        if (state != GuideState.IDLE && state != GuideState.ERROR) return false
        selection = Selection(doubleArrayOf(x, y), explicit = true)
        lockPx = doubleArrayOf(x, y)
        return true
    }

    internal val hasDecCalibration: Boolean get() = (calibInfo?.decPxPerMs ?: 0.0) > 0.0
    val calibrated: Boolean get() = wVec != null && nVec != null &&
        (hasDecCalibration || decMode() == DecGuideMode.OFF)

    /**
     * 校准结果和当前设置是否还匹配。对应 PHD2 Mount::SanityCheckCalibration
     * （mount.cpp:1280-1306）里我们能判的两条：
     *  - 导星速率变了（mount.cpp:1280 "Mount guide speeds are different from those used in last calibration"）
     *  - 像元比例变了（mount.cpp:1306 "Profile pixel size doesn't match camera-reported pixel size"）
     * PHD2 是弹 Alert，我们这里直接写日志（日志只有 4 行，所以只发一次、不重复刷）。
     */
    private fun checkCalibrationFreshness() {
        val ci = calibInfo ?: return
        if (ci.rateArcsecPerMs > 0) {
            val oldRatio = ci.rateArcsecPerMs * 1000.0 / 15.041
            val nowRatio = prefs.pulseRateX
            if (abs(nowRatio - oldRatio) > 0.1 * max(0.1, oldRatio)) {
                onMessage(Msg.guideRateChanged(oldRatio, nowRatio))
            }
        }
    }

    val calibrationText: String
        get() {
            val w = wVec ?: return "未校准（按物理值换算）"
            val n = nVec ?: return "未校准（按物理值换算）"
            if (!hasDecCalibration) return "W %+.3f,%+.3f px/ms  DEC 未校准".format(w[0], w[1])
            return String.format("W %+.3f,%+.3f px/ms  N %+.3f,%+.3f px/ms", w[0], w[1], n[0], n[1])
        }

    /** 当前算法组合，给界面显示用 */
    fun algorithmText(): String {
        val (ra, dec) = buildAlgorithms()
        return "RA ${ra.summary()}   DEC ${dec.summary()}（${decMode().label}）"
    }

    /**
     * PHD2 的 6 款算法落地成实例。参数一律从 AlgoSpecs 取该轴、该算法自己的那一套
     * （PHD2 也是每个算法单独一份 profile 参数，切算法就换成那个算法自己的默认值）。
     */
    private fun makeAlgorithm(index: Int, axis: String): GuideAlgorithm {
        // 预测 PEC（PHD2 Predictive PEC）只用于 RA；DEC 选到 5 一律回退抵抗切换
        val idx = if (axis == "DEC" && index == 5) 4 else index
        val mm = AlgoSpecs.minMove(prefs, axis, idx)
        return when (idx) {
            0 -> IdentityAlgorithm()
            1 -> HysteresisAlgorithm(
                mm,
                AlgoSpecs.read(prefs, axis, 1, 1) / 100.0,
                AlgoSpecs.read(prefs, axis, 1, 0) / 100.0,
            )
            2 -> LowpassAlgorithm(mm, AlgoSpecs.read(prefs, axis, 2, 0))
            3 -> Lowpass2Algorithm(mm, AlgoSpecs.read(prefs, axis, 3, 0))
            5 -> PredictivePecAlgorithm(
                minMove = mm,
                controlGain = AlgoSpecs.read(prefs, axis, 5, 1) / 100.0,
                predictionGain = AlgoSpecs.read(prefs, axis, 5, 0) / 100.0,
                periodSec = prefs.pecPeriodSec,
                computePeriod = prefs.pecComputePeriod,
                exposureSec = prefs.exposureMs / 1000.0,
            )
            6 -> ZFilterAlgorithm(mm, AlgoSpecs.read(prefs, axis, 6, 0))
            else -> ResistSwitchAlgorithm(mm, AlgoSpecs.read(prefs, axis, 4, 0) / 100.0, prefs.decFastSwitch)
        }
    }

    private fun buildAlgorithms(): List<GuideAlgorithm> = listOf(
        makeAlgorithm(prefs.raAlgo, "RA"),
        makeAlgorithm(prefs.decAlgo, "DEC"),
    )

    /**
     * 主界面算法条改完值，导星跑着也要立刻生效（PHD2 也是运行中可调）。
     * 算法实例是启动时建的（要保留内部状态），所以这里只改参数，不重建；
     * 算法本身被换掉时才重建（见 handleAlgorithmSwitch）。
     */
    private fun syncAlgorithmParams(algRa: GuideAlgorithm, algDec: GuideAlgorithm) {
        syncOne(algRa, "RA")
        syncOne(algDec, "DEC")
    }

    private fun syncOne(alg: GuideAlgorithm, axis: String) {
        val algo = if (axis == "RA") prefs.raAlgo else prefs.decAlgo.let { if (it == 5) 4 else it }
        val mm = AlgoSpecs.minMove(prefs, axis, algo)
        when (alg) {
            is HysteresisAlgorithm -> {
                alg.minMove = mm
                alg.hysteresis = AlgoSpecs.read(prefs, axis, 1, 1) / 100.0
                alg.aggression = AlgoSpecs.read(prefs, axis, 1, 0) / 100.0
            }
            is LowpassAlgorithm -> {
                alg.minMove = mm
                alg.slopeWeight = AlgoSpecs.read(prefs, axis, 2, 0)
            }
            is Lowpass2Algorithm -> {
                alg.minMove = mm
                alg.aggressiveness = AlgoSpecs.read(prefs, axis, 3, 0)
            }
            is ResistSwitchAlgorithm -> {
                alg.minMove = mm
                alg.aggression = AlgoSpecs.read(prefs, axis, 4, 0) / 100.0
                alg.fastSwitchEnabled = prefs.decFastSwitch
            }
            is PredictivePecAlgorithm -> {
                alg.minMove = mm
                alg.predictionGain = AlgoSpecs.read(prefs, axis, 5, 0) / 100.0
                alg.controlGain = AlgoSpecs.read(prefs, axis, 5, 1) / 100.0
                alg.computePeriod = prefs.pecComputePeriod
                if (!alg.computePeriod) alg.periodSec = prefs.pecPeriodSec
                alg.exposureSec = prefs.exposureMs / 1000.0
            }
            is ZFilterAlgorithm -> {
                alg.minMove = mm
                // PHD2：expFactor 变了必须重建滤波器系数（buildFilter），只改字段等于参数没生效；
                // updateExpFactor 在值没变时不会重建/复位，避免每帧清掉滤波器历史
                alg.updateExpFactor(AlgoSpecs.read(prefs, axis, 6, 0))
            }
        }
    }

    fun stop() = resetSession(GuideState.IDLE)

    // 助手和导星之间直接交接。瞬时 IDLE 会让锁屏中的工作台释放 USB 和前台服务。
    @Synchronized
    private fun resetSession(next: GuideState) {
        polarEstimate = PolarEstimate()
        assistantRemainingSec = 0
        assistantLive = null
        assistantStage = ""
        assistantBacklashPending = false
        selectSeq.incrementAndGet()
        selectJob?.cancel()
        detectJob?.cancel()
        job?.cancel()
        job = null
        uvcInterruption = null
        FrameHub.consumerActive = false
        // 停止/取消可能落在脉冲暂停/硬停采窗口里：一定要把相机源重启采集 + 帧发布恢复回来，
        // 否则画面/检星全被冻死（forceResume 会处理硬停采后的重启）
        FrameHub.forceResume()
        starLost = false
        calibStatus = ""
        // 回执能力探测结果只在「本次连接/这台赤道仪」内有效，不能跨会话残留：
        // 否则某台赤道仪被判为静默执行(mode=2)后，换一台会回执的赤道仪仍走 mode==2 分支
        // 死等 ms+2500ms、不再按回执校正，链路判断和脉冲节奏全按上一台设备的结论走。
        // stop() 是所有导星/校准会话的统一出口（startGuiding/startCalibration/手动停止/
        // onDestroy 都会调），在这里清零即可覆盖断线重连与换赤道仪场景。
        pulseAckMode = 0
        pulseGateNoted = false
        if (next != GuideState.IDLE) settling.finish("Guide mode changed")
        setState(next)
    }

    /**
     * 把参数页里的星点侦测设置搬进检测器/跟踪器。
     * 对应 PHD2 参数页「星点跟踪」那几项：Search region / Max stars / Use multi-star /
     * Min HFD / Max HFD / Min SNR（guider_multistar.h 的配置字段）。
     */
    private fun syncDetectorParams() {
        detector.saturation = prefs.starSaturation
        detector.minSnr = prefs.minStarSnr
        detector.minHfd = prefs.minStarHfd
        detector.maxHfd = prefs.maxStarHfd
        tracker.searchRegion = prefs.searchRegionPx
        tracker.verifiedSearchRegion = 0
        tracker.maxStars = prefs.maxStars
        tracker.multiStar = prefs.useMultiStar
        tracker.massCheckEnabled = prefs.massChangeDetect
        tracker.massThreshold = (prefs.massChangePct / 100.0).coerceIn(0.05, 2.0)
        tracker.exposureMs = prefs.exposureMs
    }

    /** 组装一帧的监测快照给界面（PHD2 星点表 + 星点图那条读数） */
    private fun publishMonitor(stars: List<Star>, seq: Long, res: TrackResult?) {
        val p = tracker.primary
        val rows = ArrayList<StarRow>(tracker.stars.size)
        for ((i, s) in tracker.stars.withIndex()) {
            rows.add(
                StarRow(
                    index = i,
                    primary = s.primary,
                    x = s.x,
                    y = s.y,
                    snr = s.snr,
                    hfd = s.hfd,
                    mass = s.mass,
                    status = s.statusText(),
                )
            )
        }
        val measured = if (res?.clippingRejected == true) res.rejectedStar else tracker.primaryMeasurement
        val m = StarMonitor(
            timeMs = System.currentTimeMillis(),
            frameSeq = seq,
            detected = stars.size,
            primarySnr = p?.snr ?: 0.0,
            primaryHfd = p?.hfd ?: 0.0,
            primaryMass = p?.mass ?: 0.0,
            starsUsed = tracker.starsUsed,
            starsTotal = tracker.stars.size,
            secondariesLost = tracker.stars.count { !it.primary && it.wasLost },
            lost = res?.primaryFound == false,
            refined = res?.refined ?: false,
            rows = rows,
            primarySaturated = measured?.saturated == true,
            primaryPeak = measured?.sourcePeak,
        )
        monitor = m
        starLost = m.lost

        synchronized(starHistory) {
            starHistory.add(
                StarPoint(
                    tMs = m.timeMs,
                    snr = m.primarySnr,
                    hfd = m.primaryHfd,
                    mass = m.primaryMass,
                    used = m.starsUsed,
                    total = m.starsTotal,
                    lost = m.lost,
                )
            )
            if (starHistory.size > 150) starHistory.removeAt(0)
        }
    }

    fun clearCalibration() {
        wVec = null
        nVec = null
        calibInfo = null
        // 存盘的那份一起清掉，否则下次启动又把它读回来了（相当于「清除赤道仪校准数据」）
        prefs.calibrationRecord = ""
    }

    /** 校准得到的两轴 px/ms，未校准返回 0 */
    fun axisRates(): DoubleArray = doubleArrayOf(
        calibInfo?.raPxPerMs ?: 0.0,
        calibInfo?.decPxPerMs ?: 0.0,
    )

    /** 校准后一像素需要多少毫秒（未校准时按物理值） */
    fun msPerPxText(): String = if (calibInfo != null && !hasDecCalibration)
        "RA %.1f ms/px   DEC 未校准".format(msPerPxRa())
    else "RA %.1f ms/px   DEC %.1f ms/px".format(msPerPxRa(), msPerPxDec())

    @Synchronized
    private fun setState(s: GuideState) {
        if (s != GuideState.STAR_LOST) consecutiveLostFrames = 0
        pendingReselect = null
        val previous = state
        state = s
        GuideDiagnostics.emit("guide_state") { "from=${previous.name}\tto=${s.name}\tlatestSeq=${FrameHub.latest?.seq ?: 0L}" }
        when (s) {
            GuideState.IDLE, GuideState.ERROR -> settling.finish("Guiding stopped")
            GuideState.GUIDING -> settling.begin()
            else -> Unit
        }
        onState(s)
    }

    // ------------------------------------------------------------------ 校准

    /** 校准上一张实际测量的帧。脉冲回执到达时，相机可能已经产生更新的画面。 */
    private var calibrationSeq = 0L

    /**
     * 「校准」这个独立入口。界面上已经没有校准按钮了（和 PHD2 一样，第一次导星时自动校准），
     * 这里保留给「工具 → 重新校准」和服务器模式用。
     */
    fun startCalibration() {
        stop()
        job = scope.launch(Dispatchers.Default) {
            FrameHub.consumerActive = true
            val ok = calibrateNow()
            FrameHub.consumerActive = false
            setState(if (ok) GuideState.IDLE else GuideState.ERROR)
        }
    }

    /**
     * 真正的校准流程（不负责起停 consumerActive / 最终状态，由调用方决定）。
     * 成功返回 true，失败返回 false 且已经 [setState] 过错误信息。
     */
    private suspend fun calibrateNow(roi: IntArray? = null): Boolean {
        return try {
            calibrationSeq = 0L
            setState(GuideState.CALIBRATING)
            uvcSampling.awaitMeasurement()
            refreshGuideRate()
            syncDetectorParams()
            calibStatus = "校准：准备，先量一颗星"
            val prevCal = calibInfo
            val requestedStepMs = calStepMs()
            val distCrit = calibrationDistancePx()
            val pxPerSec = prefs.guideArcsecPerMs * 1000.0 / prefs.pixelScale
            if (!pxPerSec.isFinite() || pxPerSec <= 0.0) {
                return calibFailAlert("rate", "校准速率无效，请检查导星速率和像元比例")
            }
            val stepMs = min(requestedStepMs, calibrationPulseLimitMs(pxPerSec / 1000.0))
            if (stepMs < requestedStepMs) {
                onMessage("为避免原星移出搜索范围，本次校准步长由 ${requestedStepMs}ms 缩短至 ${stepMs}ms")
            }
            GuideDiagnostics.emit("calibration") {
                "status=start\tstepMs=$stepMs\ttargetPx=$distCrit\tmaxSteps=$CAL_MAX_STEPS\tpxPerSec=$pxPerSec"
            }
            onMessage(
                ("校准开始（PHD2 状态机：西→东回位→清 Dec 回差→北→南回位→南微调）：" +
                    "固定步长 %d ms，目标累计 %.0f px，每段最多 %d 步；当前速率 %.2f px/s").format(
                    stepMs, distCrit, CAL_MAX_STEPS, pxPerSec
                )
            )

            val selectionId = GuideDiagnostics.selectionId()
            val first = grabFrame(max(3000L, prefs.exposureMs + 1500L))
                ?: return calibFailAlert("no_frame", Msg.CAL_CANNOT_START + "，未收到相机画面")
            calibrationSeq = first.seq
            val target = activeSelection()?.takeIf { roi == null }
            val choice = chooseStartingStar(first, target, selectionId, roi, calibrating = true)
            val p0 = choice.star ?: return calibFailAlert("selection", choice.message)
            lockPx = doubleArrayOf(p0.x, p0.y)
            rememberStars(choice.stars, first.width, first.height)
            onStars(choice.stars, p0)

            // 校准时的赤纬：SanityCheckCalibration 的速率比校验（xRate/yRate≈cos(dec)）与赤纬补偿都要用
            val calDec = runCatching { readDecDeg() }.getOrNull()
            onMessage(
                if (calDec != null) "校准赤纬 %.1f°（速率比校验与赤纬补偿按 cos(校准)/cos(当前) 换算）".format(calDec)
                else "读不到校准赤纬，跳过赤纬补偿和两轴速率比校验"
            )
            if (prefs.moveGearSelect >= 3) {
                onMessage(
                    "提醒：手动档位现在是 ${prefs.moveGearText()}。OnStepX 的 :MG 用哪个速率取决于固件编译项 " +
                        "GUIDE_SEPARATE_PULSE_RATE：为 OFF 时脉冲会按这个档走，750ms 就能走几百角秒、星点直接飞出视野。" +
                        "校准前建议把「档位」调到 0.25× 或 1×"
                )
            }

            // 校准的初始位置（PHD2 BeginCalibration 的 m_calibrationInitialLocation，南微调的目标点）
            val initialLoc = p0

            // ================= GO_WEST（scope.cpp:1271-1336）=================
            // 固定步长反复打，直到累计位移 ≥ 25px；步数用满 60 判 RA 校准失败
            val westStart = p0
            var cur = p0
            var westSteps = 0
            var westDist = 0.0
            while (true) {
                if (westDist >= distCrit) break
                // PHD2 scope.cpp:1274 是 `if (m_calibrationSteps++ > MAX_CALIBRATION_STEPS)`（后置自增）：
                // 当前步数 > 60 才失败，也就是最多能发出第 61 针；照抄这个边界
                if (westSteps > CAL_MAX_STEPS) {
                    return calibFailAlert(
                        "ra_distance",
                        Msg.calRaFailed(westDist, distCrit, westSteps, CAL_MAX_STEPS),
                        "PHD2: RA Calibration Failed: star did not move enough（West step %d, dist=%.1f px）"
                            .format(westSteps, westDist)
                    )
                }
                westSteps++
                calibStepStatus("西校准 第 %3d 步 · 距离 %4.1f px".format(westSteps, westDist))
                cur = calibPulseMeasure('w', stepMs, "西校准", cur) ?: return false
                westDist = starDistance(cur, westStart)
            }
            val westTotalMs = westSteps * stepMs
            val xRate = westDist / westTotalMs.toDouble()
            val wdx = (cur.x - westStart.x) / westTotalMs.toDouble()
            val wdy = (cur.y - westStart.y) / westTotalMs.toDouble()
            val xAngleMotion = atan2(wdy, wdx) // 西向脉冲造成的星点移动方向
            onMessage("西向完成：%d 步 × %dms，距离 %.2fpx，速率 %.4f px/ms".format(westSteps, stepMs, westDist, xRate))

            // ================= GO_EAST（scope.cpp:1341-1390）=================
            // 按西段总时长反向打回。实测速率可能比预计快，回位分针不强制使用原步长作下限。
            val eastStart = cur
            var eastRemain = westTotalMs
            val eastStepMs = min(calibrationPulseLimitMs(xRate), prefs.maxRaPulseMs)
            var eastStepsLeft = (eastRemain + eastStepMs - 1) / eastStepMs
            while (eastRemain > 0) {
                val duration = min(eastStepMs, eastRemain)
                calibStepStatus("东回位 第 %3d 步 · 距离 %4.1f px".format(eastStepsLeft, starDistance(cur, westStart)))
                eastRemain -= duration
                eastStepsLeft--
                cur = calibPulseMeasure('e', duration, "东回位", cur) ?: return false
            }
            val eastDist = starDistance(cur, eastStart)
            onMessage("东回位完成：星点从西端退回 %.1fpx（距起点 %.1fpx）".format(eastDist, starDistance(cur, westStart)))
            // PHD2 scope.cpp:1367-1384 的「东回位几乎没动」advisory 只在 !CanPulseGuide()（ST-4 相机口脉冲）
            // 时检查；本机发的是赤道仪本身的脉冲导星命令（:MG），等价于 CanPulseGuide()==true，按 PHD2 不弹。

            // ================= DEC_NONE：跳过 Dec 校准（scope.cpp:1391-1400）=================
            if (decMode() == DecGuideMode.OFF) {
                onMessage("Dec 导星模式为 OFF（PHD2 DEC_NONE）：跳过清回差与 Dec 校准，yAngle 取与 RA 轴垂直 90°")
                // PHD2: yAngle = norm_angle(xAngle + π/2)；xAngle 指向东（= 西向移动方向 + π）
                val yAngleDummy = normAngle(xAngleMotion - Math.PI / 2.0)
                val ndx = cos(yAngleDummy) * xRate
                val ndy = sin(yAngleDummy) * xRate
                val theoryW = prefs.guideArcsecPerMs * westTotalMs / max(0.1, prefs.pixelScale)
                wVec = doubleArrayOf(wdx, wdy)
                nVec = doubleArrayOf(ndx, ndy)
                val ci = CalibrationInfo(
                    wDx = wdx, wDy = wdy, nDx = ndx, nDy = ndy,
                    pulseMs = stepMs, lenWpx = westDist, lenNpx = 0.0,
                    theoryPx = theoryW, atMs = System.currentTimeMillis(),
                    wSteps = westSteps, nSteps = 0,
                    rateArcsecPerMs = prefs.guideArcsecPerMs,
                    calDecDeg = calDec ?: 0.0, calDecKnown = calDec != null,
                    imageScaleAtCal = prefs.pixelScale,
                )
                calibInfo = ci
                persistCalibration(ci)
                sanityCheckCalibration(
                    prev = prevCal, wAngleMotion = xAngleMotion, nAngleMotion = yAngleDummy,
                    xSteps = westSteps, ySteps = 0, xRate = xRate, yRate = 0.0,
                    calDec = calDec ?: 0.0, calDecKnown = calDec != null,
                    newImageScale = prefs.pixelScale,
                )
                onMessage(
                    Msg.CAL_COMPLETE + "（Dec 已跳过）：W 轴 %.1fpx/%dms（%d 步）"
                        .format(westDist, westTotalMs, westSteps)
                )
                if (target == null && roi == null) rememberSelection(cur)
                tracker.clear()
                return true
            }

            // ================= CLEAR_BACKLASH（scope.cpp:1403-1535）=================
            // 先往北短打把回差吃掉：连续 3 次同向、每次 ≥ 0.6×校准步长预期位移；
            // 上限 max(8, 60s/步长) 针或累计 25px；用满时累计 ≥3px 照 PHD2 继续，否则判回差清除失败
            val speedRatio = guideSpeedRatioDecOverRa()
            val blExpectedStep = xRate * stepMs * 0.6 * speedRatio
            val blMaxClearingPulses = max(8, BL_MAX_CLEARING_TIME_MS / stepMs)
            val blStart = cur
            var blMarker = cur
            var blSteps = 0
            var blLastCum = 0.0
            var blAccepted = 0
            var northStart: Star = cur
            var northSteps = 0
            var northDist = 0.0
            var blDistanceMoved: Double
            onMessage(
                ("清 Dec 回差：期望每步 ≥%.2f px（0.6×步长 %.0fms×速率 %.4f px/ms×速率比 %.2f），" +
                    "连续 %d 次同向有效；上限 %d 针 / 60s，或累计 %.0fpx")
                    .format(blExpectedStep, stepMs.toDouble(), xRate, speedRatio, BL_BACKLASH_MIN_COUNT, blMaxClearingPulses, distCrit)
            )
            while (true) {
                if (blSteps == 0) {
                    // scope.cpp:1433-1442：第一针把空程先吃掉
                    blSteps = 1
                    calibStepStatus("清回差 第 %3d 步（第一针，先吃掉空程）".format(blSteps))
                    cur = calibPulseMeasure('n', stepMs, "清回差", cur) ?: return false
                    continue
                }
                val blDelta = starDistance(cur, blMarker)
                val blCum = starDistance(cur, blStart)
                if (blDelta >= blExpectedStep) {
                    if (blAccepted == 0 || blCum > blLastCum) {
                        blAccepted++
                    } else {
                        blAccepted = 0
                    }
                } else if (blCum < blLastCum) {
                    blAccepted = 0
                }
                if (blAccepted >= BL_BACKLASH_MIN_COUNT) {
                    // scope.cpp:1508-1525：最后一针已经有效，把它并入北校准第 1 步
                    blDistanceMoved = starDistance(blMarker, initialLoc)
                    northStart = blMarker
                    northSteps = 1
                    northDist = starDistance(cur, blMarker)
                    onMessage("清回差完成：%d 针后连续 %d 次同向有效；最后一针 %.2f px 直接作为北校准第 1 步"
                        .format(blSteps, blAccepted, northDist))
                    break
                }
                if (blSteps < blMaxClearingPulses && blCum < distCrit) {
                    blMarker = cur
                    blLastCum = blCum
                    blSteps++
                    calibStepStatus(
                        ("清回差 第 %3d 步 · 本步 %.2f px（期望 ≥%.2f）· 累计 %.2f px · 有效 %d/%d")
                            .format(blSteps, blDelta, blExpectedStep, blCum, blAccepted, BL_BACKLASH_MIN_COUNT)
                    )
                    cur = calibPulseMeasure('n', stepMs, "清回差", cur) ?: return false
                    continue
                }
                blDistanceMoved = starDistance(blMarker, initialLoc)
                if (blCum >= BL_MIN_CLEARING_DISTANCE) {
                    // scope.cpp:1485-1495：用满上限但累计 ≥3px，重置起点、照 PHD2 开始北校准
                    onMessage("清回差用满 %d 针 / 累计 %.1f px（≥%.1f px）：按 PHD2 从当前位置重新开始北校准"
                        .format(blSteps, blCum, BL_MIN_CLEARING_DISTANCE))
                    northStart = cur
                    northSteps = 0
                    northDist = 0.0
                    break
                }
                return calibFailAlert(
                    "backlash",
                    "清除回差失败：星点移动不足（累计 %.1f px < %.1f px）".format(blCum, BL_MIN_CLEARING_DISTANCE),
                    "PHD2: Backlash Clearing Failed: star did not move enough（%d 针，累计 %.1fpx）".format(blSteps, blCum)
                )
            }

            // ================= GO_NORTH（scope.cpp:1537-1636）=================
            while (true) {
                if (northDist >= distCrit) break
                // 同西向：scope.cpp:1548 的 `m_calibrationSteps++ > MAX_CALIBRATION_STEPS` 后置自增
                if (northSteps > CAL_MAX_STEPS) {
                    return calibFailAlert(
                        "dec_distance",
                        Msg.calDecFailed(northDist, distCrit, northSteps, CAL_MAX_STEPS),
                        "PHD2: DEC Calibration Failed: star did not move enough（North step %d, dist=%.1f px）"
                            .format(northSteps, northDist)
                    )
                }
                northSteps++
                calibStepStatus("北校准 第 %3d 步 · 距离 %4.1f px".format(northSteps, northDist))
                cur = calibPulseMeasure('n', stepMs, "北校准", cur) ?: return false
                northDist = starDistance(cur, northStart)
            }
            val northTotalMs = northSteps * stepMs
            val yRate = northDist / northTotalMs.toDouble()
            val ndx = (cur.x - northStart.x) / northTotalMs.toDouble()
            val ndy = (cur.y - northStart.y) / northTotalMs.toDouble()
            val nAngleMotion = atan2(ndy, ndx)
            onMessage("北向完成：第 1 步起共 %d 步 × %dms，距离 %.2fpx，速率 %.4f px/ms"
                .format(northSteps, stepMs, northDist, yRate))

            // ================= GO_SOUTH（scope.cpp:1610-1708）=================
            // 南向回位按实测北向速率限制单针距离，按北段总时长分针打回去。
            val southStart = cur
            var southRemain = northTotalMs
            val southStepMs = min(calibrationPulseLimitMs(yRate), prefs.maxDecPulseMs)
            var southStepsLeft = (southRemain + southStepMs - 1) / southStepMs
            while (southRemain > 0) {
                val duration = min(southStepMs, southRemain)
                calibStepStatus("南回位 第 %3d 步 · 距离 %4.1f px".format(southStepsLeft, starDistance(cur, northStart)))
                southRemain -= duration
                southStepsLeft--
                cur = calibPulseMeasure('s', duration, "南回位", cur) ?: return false
            }
            val southDistMoved = starDistance(cur, southStart)
            val northDistMoved = starDistance(northStart, southStart)
            val southAngleMotion = atan2(cur.y - southStart.y, cur.x - southStart.x)
            val southAngleDev = abs(Math.toDegrees(normAngle(southAngleMotion - (nAngleMotion + Math.PI))))
            if (southDistMoved < 0.25 * northDistMoved || southAngleDev > SOUTH_ANGLE_TOLERANCE_DEG) {
                // scope.cpp:1661-1700：脉冲导星分支的南向 advisory
                raiseCalibAlert(
                    CalibAlert(
                        level = CalibAlertLevel.ADVISORY,
                        title = "校准提醒",
                        message = Msg.CAL_SOUTH_LITTLE_MOVE,
                        detail = ("PHD2: Advisory: Calibration successful but little south movement was measured, so guiding may " +
                            "be impaired. This is usually caused by very large Dec backlash or other problems with the " +
                            "mount mechanics.\n（南向回位移动 %.1fpx / 北向 %.1fpx，方向偏差 %.1f°）")
                            .format(southDistMoved, northDistMoved, southAngleDev)
                    )
                )
            } else {
                onMessage("南回位完成：星点向南回走 %.1fpx（北向 %.1fpx）".format(southDistMoved, northDistMoved))
            }

            // ================= NUDGE_SOUTH（scope.cpp:1715-1790）=================
            // 只向南微调：目标是初始位置；方向要与「北向反方向」差 180°±40° 内；
            // 距离在 (2px, 25px + 清回差前北移距离) 窗口内；按 Dec 轴投影算还差多少并用 yRate 换算脉冲，
            // 单针不超过校准步长。判定条件照源码 m_calibrationSteps <= MAX_NUDGES（字面，最多可发 4 针）。
            val nUnit = doubleArrayOf(ndx / max(1e-12, hypot(ndx, ndy)), ndy / max(1e-12, hypot(ndx, ndy)))
            val totalSouthAmt = (southStart.x - cur.x) * nUnit[0] + (southStart.y - cur.y) * nUnit[1]
            val refX = initialLoc.x - southStart.x
            val refY = initialLoc.y - southStart.y
            val refLen = hypot(refX, refY)
            var nudgeSteps = 0
            while (true) {
                val dx = cur.x - initialLoc.x
                val dy = cur.y - initialLoc.y
                val nudgeAmt = hypot(dx, dy)
                // PHD2 MountCoords(cur - initial, xAngle, yAngle).Y：在 Dec 轴上的投影
                val decAmt = dx * nUnit[0] + dy * nUnit[1]
                var allowDir = false
                if (nudgeAmt > 1e-9 && refLen > 1e-9) {
                    val cosTheta = ((dx * refX + dy * refY) / (nudgeAmt * refLen)).coerceIn(-1.0, 1.0)
                    val thetaDeg = Math.toDegrees(acos(cosTheta))
                    allowDir = abs(thetaDeg - 180.0) < NUDGE_ANGLE_TOLERANCE_DEG
                }
                if (allowDir && nudgeSteps <= MAX_NUDGES &&
                    nudgeAmt > NUDGE_TOLERANCE_PX && nudgeAmt < distCrit + blDistanceMoved &&
                    decAmt * totalSouthAmt > 0.0
                ) {
                    var decToGo = abs(decAmt)
                    decToGo = min(decToGo, 0.8 * maxMovePixels())
                    var pulseAmt = kotlin.math.floor(decToGo / yRate).toInt()
                    if (pulseAmt > stepMs) pulseAmt = stepMs
                    if (pulseAmt <= 0) break
                    nudgeSteps++
                    calibStepStatus(
                        "南微调 第 %3d 步 · 离初始点 %.1f px · 还差 %.1f px → 补打 %d ms"
                            .format(nudgeSteps, nudgeAmt, decToGo, pulseAmt)
                    )
                    cur = calibPulseMeasure('s', pulseAmt, "南微调", cur) ?: return false
                    continue
                }
                break
            }
            if (nudgeSteps > 0) {
                onMessage("南微调结束：%d 针，星点离初始点 %.1fpx".format(nudgeSteps, starDistance(cur, initialLoc)))
            }

            // ================= COMPLETE（scope.cpp:1797-1825）=================
            val theoryW = prefs.guideArcsecPerMs * westTotalMs / max(0.1, prefs.pixelScale)
            val theoryN = prefs.guideArcsecPerMs * northTotalMs / max(0.1, prefs.pixelScale)
            val theoryPx = (theoryW + theoryN) / 2.0
            val ratio = ((westDist / max(0.1, theoryW)) + (northDist / max(0.1, theoryN))) / 2.0
            if (ratio < 0.7 || ratio > 1.4) {
                onMessage("实测/理论 = %.2f，偏差偏大：核对导星档位、焦距和像元尺寸是否填对".format(ratio))
            }
            if (westDist < 2.0 || northDist < 2.0) {
                GuideDiagnostics.emit("calibration") { "seq=$calibrationSeq\tstatus=failed\treason=short_axis" }
                onMessage(
                    if (westDist < 2.0) Msg.calRaFailed(westDist, distCrit, westSteps, CAL_MAX_STEPS)
                    else Msg.calDecFailed(northDist, distCrit, northSteps, CAL_MAX_STEPS)
                )
                return false
            }
            wVec = doubleArrayOf(wdx, wdy)
            nVec = doubleArrayOf(ndx, ndy)
            val ci = CalibrationInfo(
                wDx = wdx, wDy = wdy, nDx = ndx, nDy = ndy,
                pulseMs = stepMs,
                lenWpx = westDist, lenNpx = northDist,
                theoryPx = theoryPx,
                atMs = System.currentTimeMillis(),
                wSteps = westSteps, nSteps = northSteps,
                rateArcsecPerMs = prefs.guideArcsecPerMs,
                calDecDeg = calDec ?: 0.0, calDecKnown = calDec != null,
                imageScaleAtCal = prefs.pixelScale,
            )
            calibInfo = ci
            persistCalibration(ci)
            // PHD2 SetCalibration 之后立刻 SanityCheckCalibration（scope.cpp:1806-1807）
            sanityCheckCalibration(
                prev = prevCal, wAngleMotion = xAngleMotion, nAngleMotion = nAngleMotion,
                xSteps = westSteps, ySteps = northSteps, xRate = xRate, yRate = yRate,
                calDec = calDec ?: 0.0, calDecKnown = calDec != null,
                newImageScale = prefs.pixelScale,
            )
            onMessage(
                Msg.CAL_COMPLETE + "：W 轴 %.1fpx/%dms（%d 步），N 轴 %.1fpx/%dms（%d 步）"
                    .format(westDist, westTotalMs, westSteps, northDist, northTotalMs, northSteps)
            )
            onMessage("校准已存盘：设备/导星速率不变的话，下次开机直接接着导星，不用再校")
            // 自动起导也要确认校准原星，不能在校准完成后无条件重新选星。保留已有锁定点。
            if (target == null && roi == null) rememberSelection(cur)
            tracker.clear()
            true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) {
                GuideDiagnostics.emit("calibration") { "seq=$calibrationSeq\tstatus=cancelled" }
                throw e
            }
            GuideDiagnostics.emit("calibration") { "seq=$calibrationSeq\tstatus=failed\treason=exception" }
            calibFail = "校准中断：${e.message}"
            calibStatus = calibFail
            setState(GuideState.ERROR)
            raiseCalibAlert(
                CalibAlert(
                    level = CalibAlertLevel.FAILURE,
                    title = "校准失败",
                    message = "校准中断：${e.message}",
                )
            )
            false
        } finally {
            calibStatus = ""
        }
    }

    private fun calibStepStatus(text: String) {
        calibStatus = text
        onMessage(text)
    }

    /** 每个导星/校准/助手会话只提示一次本次脉冲走的停采方式（硬停采 / 软闸门） */
    private var pulseGateNoted = false

    private fun notePulseGate() {
        if (pulseGateNoted) return
        pulseGateNoted = true
        onMessage("脉冲期间取帧：${FrameHub.lastGateNote}")
    }

    /**
     * 按 PHD2 时序发一针校准脉冲：硬停采（停流/停曝光并确认）→ 发脉冲 → 等脉冲走完 + 机械稳定 → 重启采集。
     * 随后 measureStar 拿到的是重启后才开始曝光的新帧：既没有「在曝光进行中打脉冲」的拖影，
     * 也不会量到停采前就卡在 SDK 缓冲里的旧帧。相机源不支持硬停采时由软件闸门（暂停发布）兜底。
     */
    private suspend fun pulsePaused(
        dir: Char, ms: Int, seq: Long, tag: String = "", settleMs: Int = prefs.settleMs
    ): Boolean {
        if (ms <= 0) return true
        FrameHub.stopCaptureForPulse()
        notePulseGate()
        return try {
            val t0 = System.currentTimeMillis()
            val ok = pulseCmd(dir, ms, seq, tag)
            val remain = ms.toLong() - (System.currentTimeMillis() - t0)
            if (remain > 0) delay(remain)
            if (ok && settleMs > 0) delay(settleMs.coerceIn(0, 2000).toLong())
            ok
        } finally {
            FrameHub.restartCaptureAfterPulse()
        }
    }

    private fun starDistance(a: Star, b: Star): Double = hypot(a.x - b.x, a.y - b.y)

    /** 角度归一到 [-π, π]（PHD2 norm_angle） */
    private fun normAngle(a: Double): Double = atan2(sin(a), cos(a))

    /** PHD2 GuiderMultiStar::GetMaxMovePixels() = m_searchRegion（搜索区，默认 15px） */
    private fun maxMovePixels(): Double = prefs.searchRegionPx.toDouble().coerceAtLeast(1.0)

    /** 参照 PHD2 南向回位预留 20% 视宁度和速率误差余量，不扩大原星的搜索范围。 */
    private fun calibrationPulseLimitMs(pxPerMs: Double): Int =
        (0.8 * maxMovePixels() / pxPerMs).toInt().coerceAtLeast(1)

    /**
     * Dec/RA 导星速率比（PHD2 scope.cpp:1408-1412 用瞄准镜 GetGuideRates 返回的 RASpeed/DecSpeed）。
     * OnStep 的 :MG 脉冲两轴同速率，这里就是 1.0；保留入口让以后接入不同速率时不用改状态机。
     */
    private fun guideSpeedRatioDecOverRa(): Double = 1.0

    private fun raiseCalibAlert(alert: CalibAlert) {
        onMessage(alert.message)
        onCalibrationAlert?.invoke(alert)
    }

    /** 校准失败：按 PHD2 pFrame->Alert() 的做法，写日志/状态栏 → 切 ERROR → 弹失败弹窗；恒返回 false */
    private fun calibFailAlert(reason: String, message: String, detail: String = ""): Boolean {
        GuideDiagnostics.emit("calibration") { "seq=$calibrationSeq\tstatus=failed\treason=$reason" }
        calibFail = message
        calibStatus = message
        setState(GuideState.ERROR)
        raiseCalibAlert(CalibAlert(CalibAlertLevel.FAILURE, "校准失败", message, detail))
        return false
    }

    /** 发一针校准脉冲，然后按 PHD2 行为等星点重新量到（校准中丢星只等待，不中止） */
    private suspend fun calibPulseMeasure(dir: Char, ms: Int, name: String, cur: Star): Star? {
        if (!pulsePaused(dir, ms, calibrationSeq, "（$name）")) {
            calibFailAlert(
                "pulse",
                "校准失败：赤道仪对脉冲没有应答（$name），检查串口/USB 线",
                "PHD2: PulseGuide command to mount has failed（$name 段，%d ms）".format(ms)
            )
            return null
        }
        return calibAwaitStar(cur, name)
    }

    /**
     * 校准中量星：PHD2 在校准状态机里等 Guider 给星点位置，星点丢了只是日志
     * "Star lost during calibration... blundering on"，不会判校准失败；这里同样一直等星点回来，
     * 用户可按「停止校准」取消协程。每 10 帧报一次状态，避免界面看起来卡死。
     */
    private suspend fun calibAwaitStar(near: Star, name: String): Star {
        var lost = 0
        while (true) {
            val s = measureStarRobust(near, 1)
            if (s != null) {
                if (lost > 0) onMessage("$name：星点重新锁定，继续校准")
                return s
            }
            lost++
            if (lost == 1) {
                calibStatus = "$name：star lost（丢星）——按 PHD2 继续等待重新锁定，不中止校准"
                onMessage(calibStatus)
            } else if (lost % 10 == 0) {
                calibStepStatus("$name：仍在等星点回来（已丢 %d 帧）".format(lost))
            }
            delay(max(300, prefs.exposureMs.toLong()))
        }
    }

    /**
     * PHD2 Scope::SanityCheckCalibration（scope.cpp:890-1040）逐条移植，顺序也一样：
     *   1. 步数太少（<4 步）→ CI_Steps
     *   2. 轴不正交（偏离 90° > 12.5°）→ CI_Angle
     *   3. 赤纬补偿开启且 |dec|≤60° 时 xRate/yRate 应接近 cos(dec)（容差 0.20）→ CI_Rates
     *   4. 与上一次校准差异过大（image scale 差 <0.1、xAngle 差 <5°，但 Dec 速率比偏离 >20%）→ CI_Different
     * 只报优先级最高的一条；弹窗带「校准详情…」按钮（PHD2 的 Details... 按钮）。
     */
    private fun sanityCheckCalibration(
        prev: CalibrationInfo?,
        wAngleMotion: Double,
        nAngleMotion: Double,
        xSteps: Int,
        ySteps: Int,
        xRate: Double,
        yRate: Double,
        calDec: Double,
        calDecKnown: Boolean,
        newImageScale: Double,
    ) {
        var issue: String? = null
        var detail = ""
        var diag = ""
        val nonOrtho = abs(abs(Math.toDegrees(normAngle(wAngleMotion - nAngleMotion))) - 90.0)
        if (xSteps < CAL_ALERT_MINSTEPS || (ySteps < CAL_ALERT_MINSTEPS && ySteps > 0)) {
            issue = "steps"
            detail = "实际校准步数：RA = %d，Dec = %d（PHD2 要求每个参与轴 ≥ %d 步）"
                .format(xSteps, ySteps, CAL_ALERT_MINSTEPS)
        } else if (nonOrtho > CAL_ALERT_ORTHOGONALITY_TOLERANCE_DEG) {
            issue = "angle"
            detail = "RA/DEC 轴不正交：偏离 90° %.2f°（容差 %.1f°）"
                .format(nonOrtho, CAL_ALERT_ORTHOGONALITY_TOLERANCE_DEG)
        } else if (calDecKnown && abs(calDec) <= DEC_COMP_LIMIT_DEG && prefs.decCompensation && ySteps > 0 && yRate > 0) {
            val speedRatio = guideSpeedRatioDecOverRa()
            val expectedRatio = cos(Math.toRadians(calDec))
            val actualRatio = xRate * speedRatio / yRate
            if (abs(expectedRatio - actualRatio) > CAL_ALERT_AXISRATES_TOLERANCE) {
                issue = "rates"
                detail = ("赤纬 %.1f° 时预期 xRate·速率比/yRate = cos(dec) = %.3f，实测 %.3f（容差 ±%.2f）；" +
                    "常见于 Dec 回差很大或两轴导星速率不一致").format(
                    calDec, expectedRatio, actualRatio, CAL_ALERT_AXISRATES_TOLERANCE
                )
            } else {
                diag = "速率比 %.3f（预期 %.3f）"
            }
        }
        if (issue == null && prev != null && prev.imageScaleAtCal > 0.0 &&
            abs(prev.imageScaleAtCal - newImageScale) < 0.1
        ) {
            // PHD2: |degrees(oldCal.xAngle - newCal.xAngle)| < 5.0；xAngle 是「东向 = 西向运动 + π」，
            // 两者都加 π 不改变夹角，所以直接用西向运动方向比较
            val oldWMotion = atan2(prev.wDy, prev.wDx)
            val angleDiff = abs(Math.toDegrees(normAngle(oldWMotion - wAngleMotion)))
            if (angleDiff < 5.0 && ySteps > 0 && yRate > 0.0 && prev.nSteps > 0 && prev.decPxPerMs > 0.0) {
                val oldYRate = prev.decPxPerMs
                if (abs(1.0 - oldYRate / yRate) > CAL_ALERT_DECRATE_DIFFERENCE) {
                    issue = "different"
                    detail = "与上次校准相比 Dec 速率变化 %.1f%%（上次 %.4f / 本次 %.4f px/ms，容差 %.0f%%）"
                        .format(abs(1.0 - oldYRate / yRate) * 100, oldYRate, yRate, CAL_ALERT_DECRATE_DIFFERENCE * 100)
                }
            }
        }
        if (issue != null) {
            val message = when (issue) {
                "steps" -> "提醒：校准已完成，但用到的校准步数太少，精度存疑"
                "angle" -> "提醒：校准已完成，但 RA/DEC 轴夹角可疑，导星精度可能受损"
                "different" -> "提醒：本次校准与上一次差异很大——是否改过设备配置？"
                else -> "提醒：校准已完成，但 RA 和 Dec 速率差异超出预期（常见于 Dec 回差很大）"
            }
            raiseCalibAlert(
                CalibAlert(
                    level = CalibAlertLevel.SANITY,
                    title = "校准提醒",
                    message = message,
                    detail = detail,
                    showCalibDetailsButton = true,
                )
            )
        } else {
            onMessage(
                ("校准通过 PHD2 SanityCheck：步数 %d/%d，正交偏差 %.1f°，%s")
                    .format(
                        xSteps, ySteps, nonOrtho,
                        if (diag.isNotEmpty()) diag.format(xRate * guideSpeedRatioDecOverRa() / max(1e-9, yRate), cos(Math.toRadians(calDec)))
                        else "速率检查跳过（赤纬未知/赤纬补偿关/Dec 未校）"
                    )
            )
        }
    }

    /**
     * 这台固件到底回不回 `:MG` 的回执；探明一次就记住，避免每次都多发一条 :GU。
     * 0=未知 1=会回 2=不回（静默执行）。
     * 该值只对应「当前这台赤道仪/本次连接」：stop() 会把它清零，
     * 所以重新导星（含断线重连、换赤道仪）时一定重新探测，不会沿用上一台设备的结论。
     */
    private var pulseAckMode: Int = 0

    /**
     * 发一个导星脉冲。
     *
     * OnStepX 的命令表里写得很清楚（`src/telescope/mount/guide/Guide.command.cpp`）：
     *   `:Mgd[n]#`  小写 g —— **Returns: Nothing**（静默）
     *   `:MGd[n]#`  大写 G —— 回 0/1
     * 我们发的是大写 G（`:MGw750`），理论上该回 "1"；但不同固件版本 / 蓝牙命令通道可能
     * 不给你这个回执，**而脉冲其实是执行了的**（用户的真机实测里星点确实动了）。
     *
     * 所以这里不再把「没回包」直接当成失败：超时后立刻发一条 `:GU#` 探活，
     * 链路还活着就按「已发出、无回执」处理，真有位移由画面像素来证明；
     * 只有 `:GU#` 也不回（链路真断了）才返回 false。
     *
     * 返回 true = 这一针按下去了（有回执或链路探活成功）；false = 链路/赤道仪没应答。
     */
    private suspend fun pulseCmd(dir: Char, ms: Int, seq: Long, tag: String = ""): Boolean {
        if (ms <= 0) return true
        fun report(result: String) {
            GuideDiagnostics.emit("pulse") { "seq=$seq\tdir=$dir\tms=$ms\tresult=$result" }
        }
        val command = OnStepCmd.pulseGuide(dir, ms)
        if (pulseAckMode == 2) {
            // 已知这台不回 :MG：只写出命令、不等回执（fire 不期待应答），
            // 脉冲时长由 pulsePaused 按 ms 等待，不再白等 ms+2500ms 超时再加一次 :GU 探活
            val wrote = client.fire(command)
            report(if (wrote) "unconfirmed" else "write_failed")
            if (!wrote) onMessage("脉冲 $command${tag} 写不出去：链路可能断了（查蓝牙/串口线）")
            return wrote
        }
        // 导星脉冲绝不能重发：:MG 即使回执丢了，脉冲通常也已经执行。
        // 重发会让星点朝同一方向多走一针（校准时直接让 px/ms 翻倍 → 全程过冲）。
        // 超时后只做「链路探活」来判断是固件静默还是真断链。
        try {
            client.cmd(command, ms.toLong() + 2500L)
            pulseAckMode = 1
            report("ack")
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // 回执没等到：不重发脉冲，改用状态查询判断链路
        }
        return if (linkAlive()) {
            pulseAckMode = 2
            report("link_alive")
            onMessage(
                "赤道仪不回 $command 的回执（这一步固件是静默执行，Guide.command.cpp 里小写 :Mg 就写 Returns: Nothing）：" +
                    "按已发出处理，是否真的走了看画面位移"
            )
            true
        } else {
            report("link_down")
            onMessage("脉冲 $command${tag} 没有回执，且状态查询也不回：链路断了（查蓝牙/串口线）")
            false
        }
    }

    /** 发一条 :GU# 探活：回得来就说明链路和赤道仪都还在 */
    private suspend fun linkAlive(): Boolean =
        runCatching { client.cmd(OnStepCmd.STATUS, 1500) }.isSuccess

    /**
     * 校准步长毫秒。
     *
     * PHD2 的做法是「用户给一个固定时长，反复打直到走够距离」
     * （scope.cpp:44 DefaultCalibrationDuration = 750，:1272-1291 循环直到 dist ≥ 距离）。
     * 这里优先用「参数 → 校准步长」里填的值；填 0 才退回 PHD2 的自动反算
     * （CalstepDialog::GetCalibrationStepSize：总时长 = 距离×像元比例÷导星速率，
     *   每步 = 总时长/12，上限 总时长/6，向上取整到 50ms）。
     */
    private fun calStepMs(): Int {
        val manual = prefs.calDurationMs
        if (manual in 100..4000) return manual
        val scale = prefs.pixelScale
        if (scale <= 0.0 || prefs.guideArcsecPerMs <= 0.0) return CAL_PULSE_MS
        val totalMs = calibrationDistancePx() * scale / prefs.guideArcsecPerMs
        // 对应 PHD2 GetCalibrationStepSize：Pulse = total/DesiredSteps，MaxPulse = total/MIN_STEPS(6)
        val pulse = min(totalMs / CAL_STEPS, totalMs / 6.0)
        return (ceil(pulse / 50.0) * 50.0).toInt().coerceIn(100, 4000)
    }

    /** PHD2 CalstepDialog::GetCalibrationDistance：max(25px, 20″/像元比例)，向上取整；像元比例≤0.8″ 时距离会大于 25px */
    private fun calibrationDistancePx(): Double {
        val scale = prefs.pixelScale
        return ceil(max(CAL_DISTANCE, 20.0 / scale.coerceAtLeast(0.01)))
    }

    // ---------------------------------------------------------- 校准存盘 / 读回

    /**
     * 把这次的校准写进 App 数据（PHD2 是写 profile，设备没变就自动加载：
     * guider.cpp:1194-1208、myframe.cpp:864-865）。
     * 指纹里带了焦距/像元/binning/导星速率/相机分辨率，任何一项变了旧校准就作废。
     */
    private fun persistCalibration(ci: CalibrationInfo) {
        // 注意：指纹自己就带 '|'，所以字段之间用 ',' 分隔，否则一 split 指纹就被切碎了
        val rec = listOf(
            prefs.calibrationFingerprint(),
            ci.wDx, ci.wDy, ci.nDx, ci.nDy, ci.pulseMs,             ci.lenWpx, ci.lenNpx,
            ci.theoryPx, ci.atMs, ci.wSteps, ci.nSteps, ci.rateArcsecPerMs,
            ci.calDecDeg, if (ci.calDecKnown) 1 else 0, ci.imageScaleAtCal
        ).joinToString(",")
        prefs.calibrationRecord = uvcSampling.current?.let { "$rec,${it.calibrationKey}" } ?: rec
        GuideDiagnostics.calibration(calibrationSeq, "saved", ci)
        onCalibrationSaved?.invoke()
    }

    /**
     * 启动时把上一次的校准读回来，省掉每次开机重校。
     * 指纹不一致就作废并提示（对应 PHD2 换了相机/导星镜/旋转器后校准失效的行为）。
     */
    fun restoreCalibration(): Boolean {
        if (!prefs.autoLoadCalibration) return false
        val rec = prefs.calibrationRecord
        if (rec.isEmpty()) return false
        val f = rec.split(",")
        val actual = uvcSampling.current
        // Defer restoring a tagged UVC matrix until the stream has proved its identity.
        if (actual == null && f.last().startsWith("uvc:")) return false
        if (actual != null && !actual.acceptsCalibration(rec)) {
            clearCalibration()
            return false
        }
        // 13 字段 = v4.9 之前的老记录（没有校准赤纬）；14/15 字段 = 现在这份
        if (f.size < 13) {
            prefs.calibrationRecord = ""
            return false
        }
        if (f[0] != prefs.calibrationFingerprint()) {
            prefs.calibrationRecord = ""
            onMessage("上次的校准与现在的设备/光学不匹配（焦距/像元/导星速率/分辨率变过），已作废：下次导星会重新校准")
            return false
        }
        return runCatching {
            val d = f.drop(1).take(15).map { it.toDouble() }
            wVec = doubleArrayOf(d[0], d[1])
            nVec = doubleArrayOf(d[2], d[3])
            val calDec = d.getOrNull(12) ?: 0.0
            val calDecKnown = (d.getOrNull(13) ?: 0.0) > 0.5 && abs(calDec) <= 90.0
            // 第 16 字段（2026-12 起）：校准时像元比例；老记录没有就记 0（SanityCheck 跳过与上次比较）
            val imgScale = d.getOrNull(14) ?: 0.0
            if (!calDecKnown) {
                onMessage("这份记录缺少校准赤纬，跳过赤纬补偿。建议在天赤道附近重新校准。")
            }
            calibInfo = CalibrationInfo(
                wDx = d[0], wDy = d[1], nDx = d[2], nDy = d[3],
                pulseMs = d[4].toInt(), lenWpx = d[5], lenNpx = d[6], theoryPx = d[7],
                atMs = d[8].toLong(), wSteps = d[9].toInt(), nSteps = d[10].toInt(),
                rateArcsecPerMs = d[11],
                calDecDeg = calDec, calDecKnown = calDecKnown,
                imageScaleAtCal = imgScale,
            )
            calibrated
        }.getOrElse {
            prefs.calibrationRecord = ""
            false
        }
    }

    // ---------------------------------------------------------- 赤道仪状态读取

    /**
     * 读当前赤纬（度）。OnStep 的 `:GD#` 回 `+22*00:00`（度*分:秒），
     * PHD2 用它算赤纬补偿与 SanityCheck（mount.cpp:1385-1390）。
     */
    private suspend fun readDecDeg(): Double? {
        val raw = runCatching { client.safeCmd(OnStepCmd.DEC) }.getOrNull() ?: return null
        return parseDecDeg(raw)
    }

    /** `+22*00:00` / `-05*12:34` → 22.0 / -5.209 */
    private fun parseDecDeg(raw: String): Double? {
        val s = raw.trim().removeSuffix("#").replace('*', ':')
        val sign = if (s.startsWith("-")) -1.0 else 1.0
        val parts = s.removePrefix("+").removePrefix("-").split(':')
        if (parts.size !in 2..3) return null
        val d = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toDoubleOrNull() ?: return null
        val sec = if (parts.size == 3) parts[2].toDoubleOrNull() ?: return null else 0.0
        if (d !in 0..90 || !(m >= 0 && m < 60) || !(sec >= 0 && sec < 60)) return null
        return (sign * (d + m / 60.0 + sec / 3600.0)).takeIf { abs(it) <= 90.0 }
    }

    /** PHD2 mount.cpp 的相对速率换算。只有实测的两次赤纬都有效才改变 RA 脉冲。 */
    private fun declinationPulseFactor(current: Double?): Double {
        val cal = calibInfo?.takeIf { it.calDecKnown }?.calDecDeg ?: return 1.0
        if (!prefs.decCompensation || current == null || abs(current) > DEC_COMP_LIMIT_DEG ||
            abs(cal) > DEC_COMP_LIMIT_DEG) return 1.0
        return cos(Math.toRadians(cal)) / cos(Math.toRadians(current))
    }

    /** 子午线侧（OnStep `:Gm#`：'T'/'W'），用来发现中天翻转 */
    private suspend fun readPierSide(): Char? {
        val raw = runCatching { client.safeCmd(OnStepCmd.PIER_SIDE) }.getOrNull() ?: return null
        return raw.trim().firstOrNull()
    }

    // ------------------------------------------------------------------ 导星

    fun startGuiding() = launchGuiding(null, false)

    /** 复用主页的 :GU 回报。结束会话也要结束远程稳定等待，不能把停轴当成已稳定。 */
    @Synchronized
    internal fun observeMountStatus(status: OnStepCmd.Status): Boolean {
        if (!prefs.stopOnGoto || (state != GuideState.ACQUIRING && state != GuideState.GUIDING &&
                state != GuideState.STAR_LOST)) return false
        // 旧固件可能不支持 :GU，空回包或单个确认码没有跟踪状态。
        if (status.raw.none { it.isLetter() }) return false
        val reason = when {
            status.parked -> "已停泊"
            status.slewing -> "正在 GOTO/回转"
            !status.tracking -> "已停止跟踪"
            else -> return false
        }
        stop()
        onMessage("赤道仪$reason，已停止导星")
        return true
    }

    private suspend fun mountReportedStop(): Boolean {
        if (!prefs.stopOnGoto) return false
        val raw = client.safeCmd(OnStepCmd.STATUS, 1500)
        currentCoroutineContext().ensureActive()
        return raw != null && observeMountStatus(OnStepCmd.parseStatus(raw))
    }

    internal fun guideRemote(request: SettleRequest, recalibrate: Boolean, roi: IntArray?) {
        check(!settling.active) { "Already settling" }
        when (state) {
            GuideState.GUIDING, GuideState.STAR_LOST ->
                settling.request(request, FrameHub.latest?.seq ?: 0L)
            GuideState.IDLE, GuideState.ERROR ->
                launchGuiding(null, false, request, recalibrate, roi)
            else -> error("Guider is busy")
        }
    }

    private fun launchGuiding(resumeNear: Star?, inverted: Boolean, settle: SettleRequest? = null,
                              recalibrate: Boolean = false, roi: IntArray? = null) {
        if (resumeNear != null) resetSession(GuideState.ACQUIRING) else stop()
        if (settle != null) settling.request(settle, FrameHub.latest?.seq ?: 0L, waitForGuide = true)
        guideDecInverted = inverted
        job = scope.launch(Dispatchers.Default) {
            try {
                FrameHub.consumerActive = true
                if (resumeNear == null) setState(GuideState.ACQUIRING)
                uvcSampling.awaitMeasurement()
                if (mountReportedStop()) return@launch

                // PHD2 的做法（guider.cpp Guider::StartGuiding → if (!IsCalibrated()) Calibrate()）：
                // 没校准就先自动校准，校完不停，直接接着导星。界面上不再有单独的校准按钮。
                if (!calibrated || recalibrate) {
                    onMessage("先自动校准（西→北各走 %.0fpx），校完接着导星，不用再点一次".format(calibrationDistancePx()))
                    if (!calibrateNow(roi)) return@launch
                    onMessage("自动校准完成，接着导星")
                } else {
                    // PHD2 每次开始导星都会核对「这次用的设置和上次校准时是否一致」（mount.cpp:1280-1306），
                    // 不一致就报警告让用户重新校准 —— 否则校准结果按老速率换算，越导越偏。
                    checkCalibrationFreshness()
                }

                var builtRa = prefs.raAlgo
                var builtDec = prefs.decAlgo
                var algRa = makeAlgorithm(builtRa, "RA")
                var algDec = makeAlgorithm(builtDec, "DEC")
                algRa.reset()
                algDec.reset()
                rmsWindow.clear()

                onMessage("导星启动：RA ${algRa.summary()}，Dec ${algDec.summary()}，Dec 方向 ${decMode().label}")
                refreshGuideRate()
                syncDetectorParams()
                onMessage(
                    "比例 %.2f″/px（焦距 %.0fmm，像元 %.2fµm，bin%d）；导星速率 %s = %.4f″/ms"
                        .format(
                            arcsecPerPixel(), prefs.focalMm, prefs.pixelUm, prefs.binning,
                            prefs.pulseRateText(), prefs.guideArcsecPerMs
                        )
                )

                val selectionId = GuideDiagnostics.selectionId()
                val frame0 = grabFrame(max(3000L, prefs.exposureMs + 1500L)) ?: run {
                    onMessage(Msg.GUIDE_CANNOT_START)
                    setState(GuideState.ERROR); return@launch
                }
                // 选主星 + 登记副星（PHD2 AutoSelect / AutoFind）
                // 参考点（refX/refY）必须是「星点自己的位置」：PHD2 选星后锁定点就落在星上。
                // 之前拿画面中心当参考点，导星第一帧就把星点朝画面中心拽，偏几十像素时会被限长夹满，
                // 表现为「一点开始导星，画面猛跳一下」。
                val target = if (resumeNear != null) {
                    Selection(doubleArrayOf(resumeNear.x, resumeNear.y), explicit = false, measured = resumeNear)
                } else activeSelection()?.takeIf { roi == null }
                val choice = chooseStartingStar(frame0, target, selectionId, roi)
                if (resumeNear != null && (choice.star == null || !client.isReady())) {
                    onMessage("未确认原导星星点或连接，尚未恢复导星，请重新选星")
                    setState(GuideState.ERROR)
                    return@launch
                }
                val picked = choice.star ?: run {
                    onMessage(choice.message)
                    setState(GuideState.ERROR); return@launch
                }
                // Freeze scale for this lock. A late mode callback must not mix two scales in one RMS.
                val measured = if (uvcSampling.current?.accepts(frame0) == true) uvcSampling.scale() else null
                val guideScale = measured?.arcsecPerPixel ?: prefs.pixelScale
                if (measured != null) tracker.verifiedSearchRegion = verifiedSearchLimit()
                val stars0 = choice.stars
                rememberStars(stars0, frame0.width, frame0.height)
                if (resumeNear != null) rememberSelection(picked)
                registerChoice(frame0, choice)
                val reference = if (resumeNear == null) target?.position else null
                reference?.let { point ->
                    tracker.stars.first().apply { refX = point[0]; refY = point[1] }
                }
                lockPx = reference ?: doubleArrayOf(picked.x, picked.y)
                calibInfo?.let { GuideDiagnostics.calibration(frame0.seq, "active", it) }
                GuideDiagnostics.emit("guide") {
                    "seq=${frame0.seq}\tstatus=locked\tdetected=${stars0.size}\ttotal=${tracker.stars.size}" +
                        "\tarcsecPerPx=$guideScale\tgroupSearchPx=${tracker.verifiedSearchRegion}\t${GuideDiagnostics.star(picked)}"
                }
                publishMonitor(stars0, frame0.seq, null)
                onStars(stars0, picked)
                onMessage(
                    "锁定主星 SNR %.1f HFD %.1f Mass %.0f，登记副星 %d 颗（用星上限 %d）"
                        .format(picked.snr, picked.hfd, picked.mass, tracker.stars.size - 1, prefs.maxStars)
                )
                onMessage(
                    "星点侦测：搜索区域 ±%dpx，多星 %s，星点门槛 SNR≥%.0f / HFD %.1f–%.1f"
                        .format(
                            prefs.searchRegionPx,
                            if (prefs.useMultiStar) "开" else "关",
                            prefs.minStarSnr, prefs.minStarHfd, prefs.maxStarHfd
                        )
                )

                var lastDirDec = 0
                raLimitCount = 0
                decLimitCount = 0
                var lostFrames = 0
                var noFrameCount = 0
                var camCheckMs = 0L
                var camWarnMs = 0L

                // ---- 赤纬补偿 / 中天翻转 / Goto 监视的初值 ----
                var decDeg = readDecDeg()
                val polar = PolarDriftMonitor()
                var monitorWarning = calibrationWarning()
                var monitoring = prefs.polarMonitorEnabled
                var decInverted = inverted
                var pierSide = runCatching { readPierSide() }.getOrNull()
                var slowCheckMs = System.currentTimeMillis()
                var lastMountCheck = System.nanoTime()
                var outputWarned = !prefs.guideOutput
                var warnedMissingDec = false
                var massWarnMs = 0L
                var clippingHold = false
                val exposureControl = GuideExposureController()
                var exposureFailed = false
                var discardTransition = false
                var transitionWaitMs = 0L
                fun resetForNewLock() {
                    exposureControl.reset()
                    lostFrames = 0
                    algRa.reset()
                    algDec.reset()
                    rmsWindow.clear()
                    lastErrArcsec = 0.0
                    lastRmsArcsec = 0.0
                    raLimitCount = 0
                    decLimitCount = 0
                    massWarnMs = 0L
                    clippingHold = false
                }
                val calDec = calibInfo?.takeIf { it.calDecKnown }?.calDecDeg
                val compensation = when {
                    !prefs.decCompensation -> "关闭"
                    calDec == null || decDeg == null -> "跳过（赤纬未知）"
                    abs(calDec) > DEC_COMP_LIMIT_DEG || abs(decDeg) > DEC_COMP_LIMIT_DEG -> "跳过（超过 60°）"
                    else -> "开启"
                }
                onMessage("当前赤纬 %s，校准赤纬 %s，补偿%s，RA 脉冲系数 ×%.2f，子午线侧 %s".format(
                    decDeg?.let { "%.1f°".format(it) } ?: "未知", calDec?.let { "%.1f°".format(it) } ?: "未知",
                    compensation, declinationPulseFactor(decDeg), pierSide?.toString() ?: "未知"
                ))

                val uvc = frame0.uvcSamples > 0
                var interruption: UvcInterruption? = null
                var recoveringUvc = false
                fun streamChanged() = uvc && interruption !== uvcInterruption
                setState(GuideState.GUIDING)
                var lastSeq = frame0.seq
                // 等帧的超时按曝光时长走：曝光 3～5s 时固定 2.5s 会每帧都误报「相机没有新帧」
                var pulseFail = 0

                suspend fun adjustExposure(measured: FrameHub.Frame, star: Star, measuredMs: Int, clipped: Boolean = false) {
                    val seq = measured.seq
                    val camera = exposureCamera
                    if (!tracker.autoExposure || camera == null || !camera.ready() || state != GuideState.GUIDING ||
                        settling.active || !prefs.guideOutput ||
                        !prefs.guideAutoExposure || prefs.exposureMs != measuredMs) {
                        exposureControl.reset()
                        return
                    }
                    val levels = if (prefs.darkEnabled) camera.darkLevels(measured) else null
                    val next = exposureControl.next(prefs.guideExposureOptions, camera.limits,
                        measuredMs, star.snr, clipped || star.saturated, levels) ?: return
                    currentCoroutineContext().ensureActive()
                    val ok = try {
                        camera.apply(measuredMs, next) ?: return
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    GuideDiagnostics.emit("auto_exposure") {
                        "seq=$seq\tsnr=${star.snr}\tfromMs=$measuredMs\ttoMs=$next\taccepted=$ok"
                    }
                    if (!ok) {
                        // 驱动已关闭自动模式时，用户在下一帧前重新开启也要生效。
                        exposureFailed = prefs.guideAutoExposure
                        onMessage("自动曝光未获相机确认，已暂停调节。请检查相机后重新开启自动曝光")
                        return
                    }
                    // SDK 可能已在曝光。丢弃队列和第一张过渡帧，不让旧曝光进入新通量基准。
                    lastSeq = FrameHub.latest?.seq ?: seq
                    discardTransition = !camera.filtersTransition
                    transitionWaitMs = measuredMs + (if (camera.filtersTransition) 3L else 1L) * next + 1500L
                    settling.frameGap()
                    polarEstimate = polar.reset("曝光已改变，重新采集")
                }

                while (isActive) {
                    val frame = awaitFrame(lastSeq, maxOf(2500L, prefs.exposureMs + 1200L, transitionWaitMs))
                    transitionWaitMs = 0L
                    if (streamChanged()) {
                        interruption = uvcInterruption
                        recoveringUvc = true
                        settling.finish("UVC 导星相机断流")
                        polarEstimate = polar.reset("相机断流，等待重新锁定")
                        resetForNewLock()
                        lastDirDec = 0
                        if (state != GuideState.STAR_LOST) setState(GuideState.STAR_LOST)
                        starLost = true
                        onMessage("UVC 画面中断，暂停修正，等待核对原导星目标")
                    }
                    // 后台无主页轮询，丢星、过曝和无帧的提前返回也不能跳过状态检查。
                    if (System.nanoTime() - lastMountCheck >= 20_000_000_000L) {
                        lastMountCheck = System.nanoTime()
                        if (mountReportedStop()) return@launch
                    }
                    if (frame == null) {
                        exposureControl.reset()
                        settling.frameGap()
                        polarEstimate = polar.reset("相机帧中断，重新采集")
                        noFrameCount++
                        GuideDiagnostics.emit("frame_gap") {
                            "afterSeq=$lastSeq\tstate=${state.name}\tcount=$noFrameCount\texposureMs=${prefs.exposureMs}"
                        }
                        onMessage(
                            if ((FrameHub.frameGate?.continuousExposureMs ?: 0L) > 0L)
                                "等待完整曝光，暂停导星修正（已等 $noFrameCount 次）"
                            else if (noFrameCount <= 1) Msg.CAMERA_NO_FRAMES
                            else "相机仍然没有新帧（已等 %d 次）：检查 USB 线/相机是否被系统收走".format(noFrameCount)
                        )
                        delay(500)
                        continue
                    }
                    lastSeq = frame.seq
                    if (recoveringUvc) {
                        if (frame.seq <= (interruption?.afterSeq ?: 0L) || FrameHub.latest == null) continue
                        if (frame.uvcSamples == 0 || frame.darkSource != frame0.darkSource ||
                            frame.width != frame0.width || frame.height != frame0.height) {
                            GuideDiagnostics.emit("guide") { "seq=${frame.seq}\tstatus=stopped\treason=source_changed" }
                            clearStars()
                            setState(GuideState.IDLE)
                            onStars(emptyList(), null)
                            onMessage("导星相机或画面规格已改变，已停止导星，请重新选星并确认校准")
                            return@launch
                        }
                    }
                    noFrameCount = 0
                    if (discardTransition) {
                        discardTransition = false
                        continue
                    }

                    // 丢星后即使窄窗内有同亮候选，也要用全图副星核实。每第三帧才扩大主星搜索范围。
                    val request = pendingReselect
                    if (request != null) polarEstimate = polar.reset("重新选星，重新采集")
                    if (request != null && frame.seq <= request.afterSeq) continue
                    val wideSearch = (lostFrames + 1) % 3 == 0 &&
                        (!recoveringUvc || (tracker.multiStar && tracker.stars.size >= 3))
                    val reselectId = if (request != null) GuideDiagnostics.selectionId() else null
                    detector.saturation = prefs.starSaturation
                    val detection = if (!GuideDiagnostics.active) null else GuideDiagnostics.Detection(frame, tracker.primary)
                    // 计算量大的全图找峰在锁外执行。失败时同帧仍允许正常回捕原星。
                    val auto = if (request is Reselect.Auto) chooseAutoStar(frame, reselectId) else null
                    val stars = when {
                        auto?.star != null -> auto.stars
                        auto != null -> initialStars(frame, null, detection = detection)
                        // 由检测器的 MAX_EVAL 限制候选数，避免点选和回捕只能用最亮的 12 颗。
                        request != null -> initialStars(frame, null, reselectId)
                        recoveringUvc || lostFrames > 0 -> initialStars(frame, null, detection = detection)
                        else -> detectGuide(frame, detection)
                    }
                    detection?.finish(stars)
                    if (!isActive) return@launch
                    if (streamChanged()) continue
                    if (request != null && reselectOnFrame(request, frame, stars, reselectId, auto)) {
                        settling.finish("Guide star changed")
                        recoveringUvc = false
                        resetForNewLock()
                        // 新星的质心就是新参考点。跳过登记帧，绝不按新旧星之间的距离打脉冲。
                        continue
                    }
                    // 检星期间又点了一次，留给下一帧处理，避免原星自动回捕抢走这次点选。
                    if (pendingReselect != null) continue
                    // 自动曝光按单位时间通量比较。仅允许有真实曝光接口的导星相机参与。
                    val exposureMs = prefs.exposureMs
                    if (exposureFailed && !prefs.guideAutoExposure) exposureFailed = false
                    tracker.autoExposure = exposureCamera != null && !exposureFailed &&
                        prefs.guideAutoExposure && prefs.guideOutput
                    val settlingFrame = settling.active
                    if (!tracker.autoExposure || settlingFrame) exposureControl.reset()
                    if (tracker.exposureMs != exposureMs) {
                        tracker.exposureMs = exposureMs
                        settling.frameGap()
                    }
                    if (!prefs.guideOutput && settling.active) settling.finish("Guide output disabled")
                    if (!recoveringUvc && tracker.primary != null && settling.active && settling.applyMove(frame.seq) { move ->
                            tracker.shiftReferences(move).also { lockPx = it }
                        }) {
                        algRa.reset()
                        algDec.reset()
                        polarEstimate = polar.reset("抖动后重新采集")
                    }
                    val res = if (recoveringUvc) tracker.recoverAfterInterruption(stars, wideSearch) else tracker.track(stars)
                    GuideDiagnostics.tracking(frame.seq, stars.size, res, tracker, lostFrames, wideSearch, recoveringUvc, detection)
                    if (streamChanged()) continue
                    if (res.starsTotal == 0) {
                        // 原参考已被清空时没有可验证的身份，继续扩大窗口也不可能回捕。
                        clearStars()
                        setState(GuideState.IDLE)
                        onStars(stars, null)
                        onMessage("原导星参考已清空，已停止导星，请重新选星后启动")
                        return@launch
                    }
                    if (recoveringUvc && res.primaryFound) {
                        val recovered = tracker.primaryMeasurement ?: continue
                        rememberSelection(recovered, explicit = selection?.explicit == true)
                        recoveringUvc = false
                        resetForNewLock()
                        setState(GuideState.GUIDING)
                        publishMonitor(stars, frame.seq, null)
                        onStars(stars, recovered)
                        onMessage(Msg.reacquired(recovered.snr, recovered.hfd))
                        continue // 断流期间的整场平移不能作为本帧修正量。
                    }
                    if (settling.active && (!res.primaryFound || res.massRejected || res.clippingRejected))
                        settling.measure(frame.seq, null)

                    if (res.clippingRejected) {
                        if (!clippingHold) {
                            clippingHold = true
                            algRa.reset()
                            algDec.reset()
                            polarEstimate = polar.reset("主星过曝，等待恢复")
                            onMessage("主星过曝，已保留锁定并暂停修正。请缩短曝光或降低增益")
                        }
                        publishMonitor(stars, frame.seq, res)
                        onStars(stars, res.rejectedStar)
                        res.rejectedStar?.let { adjustExposure(frame, it, exposureMs, clipped = true) }
                        delay(max(150, prefs.exposureMs.toLong()))
                        continue
                    }

                    // ---- 丢星处理（PHD2 guider.cpp:1340-1359 的 STATE_GUIDING 丢星分支）----
                    if (!res.primaryFound) {
                        exposureControl.reset()
                        polarEstimate = polar.reset("等待主星回捕")
                        lostFrames++
                        consecutiveLostFrames = lostFrames
                        if (lostFrames == 1) {
                            if (state != GuideState.STAR_LOST) setState(GuideState.STAR_LOST)
                            onMessage(if (recoveringUvc) "画面已恢复，尚未确认原主星。继续等待或手动重新选星"
                                else lossReason(stars, frame.width, frame.height))
                        }
                        // 每 3 帧用更宽的窗口回捕一次（手机端补的，PHD2 只等不追）
                        if (wideSearch && !recoveringUvc) {
                            if (lostFrames == 3) onMessage(Msg.RECOVERING)
                            val re = tracker.reacquire(stars, 120.0)
                            if (re != null) {
                                GuideDiagnostics.emit("guide") {
                                    "seq=${frame.seq}\tstatus=recovered\twide=true\tsearchPx=120\t${GuideDiagnostics.star(re)}"
                                }
                                settling.finish("Lock position changed during recovery")
                                rememberSelection(re, explicit = selection?.explicit == true)
                                resetForNewLock()
                                setState(GuideState.GUIDING)
                                onMessage(Msg.reacquired(re.snr, re.hfd))
                                publishMonitor(stars, frame.seq, null)
                                onStars(stars, re)
                                continue
                            }
                        }
                        // lostStopFrames = 0 → 一直等（PHD2 就是只提示不停，scope.cpp 的 Star::LOST 分支）
                        val stopAt = prefs.lostStopFrames
                        if (stopAt > 0 && lostFrames >= stopAt) {
                            onMessage(
                                "连续 %d 帧找不到主星（约 %d 秒），已停止导星：检查云量、露水、赤道仪是否被撞"
                                    .format(lostFrames, lostFrames * prefs.exposureMs / 1000)
                            )
                            clearStars()
                            setState(GuideState.IDLE)
                            onStars(stars, null)
                            return@launch
                        }
                        publishMonitor(stars, frame.seq, res)
                        onStars(stars, null)
                        delay(max(150, prefs.exposureMs.toLong()))
                        continue
                    }

                    // PHD2 MassChecker：云/露水/遮挡导致星点质量突变时，这一帧直接丢弃
                    // （等同 PHD2 的 STAR_MASSCHANGE 丢帧：不动参考点、不出修正，下一帧继续量）
                    if (res.massRejected) {
                        exposureControl.reset()
                        polarEstimate = polar.reset("星点质量突变，重新采集")
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - massWarnMs > 15_000) {
                            massWarnMs = nowMs
                            onMessage(
                                "星点质量突变（%.0f，窗口质量中位 %.0f，容差 ±%.0f%%）：按 PHD2 MassChecker 丢弃本帧、不出脉冲"
                                    .format(res.rejectedMass, res.medianMass, prefs.massChangePct)
                            )
                        }
                        publishMonitor(stars, frame.seq, res)
                        onStars(
                            stars,
                            tracker.primary?.let { Star(it.x, it.y, it.snr, 0, it.hfd, it.mass) }
                        )
                        delay(max(150, prefs.exposureMs.toLong()))
                        continue
                    }

                    val matched = tracker.primaryMeasurement ?: continue
                    if (lostFrames > 0) {
                        lostFrames = 0
                        setState(GuideState.GUIDING)
                        onMessage("已重新锁定主星，继续导星")
                    }
                    if (clippingHold) {
                        clippingHold = false
                        onMessage("主星亮度恢复，继续导星")
                    }
                    publishMonitor(stars, frame.seq, res)
                    onStars(stars, matched)
                    // An outer-window jump can be shake or a transient. Preserve the lock and require
                    // another measurement in the normal window before issuing a correction.
                    if (res.verifiedSearch) {
                        algRa.reset()
                        algDec.reset()
                        exposureControl.reset()
                        settling.frameGap()
                        polarEstimate = polar.reset("星群大幅移动，等待下一帧确认")
                        delay(max(150, prefs.exposureMs.toLong()))
                        continue
                    }

                    // 多星合并后的相机偏移（相对锁定点）
                    val ex = res.offsetX
                    val ey = res.offsetY
                    val errArc = hypot(ex, ey) * guideScale

                    // 相机误差 → RA/Dec 轴上的像素修正量
                    val corr = toAxisCorrection(ex, ey)
                    // 主界面算法条上的改动，跑着也立刻生效
                    // 换了算法就重建该轴实例（PHD2 换算法也是重置状态读新参数）
                    if (prefs.raAlgo != builtRa) {
                        builtRa = prefs.raAlgo
                        algRa = makeAlgorithm(builtRa, "RA")
                        algRa.reset()
                        onMessage("RA 算法切换为 ${algRa.summary()}")
                    }
                    if (prefs.decAlgo != builtDec) {
                        builtDec = prefs.decAlgo
                        algDec = makeAlgorithm(builtDec, "DEC")
                        algDec.reset()
                        onMessage("DEC 算法切换为 ${algDec.summary()}")
                    }
                    syncAlgorithmParams(algRa, algDec)
                    // 0 档仅监测。IdentityAlgorithm 透传输入，不能把它当作关闭脉冲的开关。
                    currentCoroutineContext().ensureActive()
                    val output = prefs.guideOutput
                    val raOut = if (output && builtRa != 0) algRa.result(corr[0], matched.snr) else 0.0
                    // 运行中打开 DEC 不能把仅供投影的垂直向量当成实测北向。保留 RA，下次启动再校准。
                    val requestedMode = decMode()
                    val mode = if (hasDecCalibration) requestedMode else DecGuideMode.OFF
                    if (mode != requestedMode && !warnedMissingDec) {
                        onMessage("赤纬轴尚未校准，继续仅导赤经。请停止后重新开始导星以校准两轴。")
                    }
                    warnedMissingDec = mode != requestedMode
                    var decOut = if (output && builtDec != 0 && mode != DecGuideMode.OFF)
                        algDec.result(corr[1], matched.snr) else 0.0

                    // Dec 导星方向过滤（PHD2 DEC_NORTH / DEC_SOUTH 只允许一个方向）
                    decOut = when (mode) {
                        DecGuideMode.OFF -> 0.0
                        DecGuideMode.NORTH -> if (decOut > 0) decOut else 0.0
                        DecGuideMode.SOUTH -> if (decOut < 0) decOut else 0.0
                        DecGuideMode.BOTH -> decOut
                    }

                    // 限长只夹算法输出（同 PHD2 scope.cpp:748-796），RA/DEC 各用各的。
                    // 赤纬补偿只对 RA 有效：赤道仪的 RA 导星速率是固定角速度，赤纬越高
                    // 同样的毫秒在画面上走得越少（cos(dec) 效应），所以 RA 脉冲要放大。
                    // PHD2 的换算是 **相对** 的：xRate = xRate_cal / cos(dec_cal) * cos(dec_now)
                    // （mount.cpp:1398；calreview_dialog.cpp:383 也是按 cos 比校验），
                    // 也就是说校准在高赤纬做的时候不能再把 1/cos 整份乘一遍——老代码就是
                    // 无条件乘 1/cos(当前)，高赤纬校准时会多补一次，RA 越导越冲。
                    val decFactor = declinationPulseFactor(decDeg)
                    val raMsPerPixel = msPerPxRa() * decFactor
                    val raMs = clampPulse(
                        raOut * raMsPerPixel,
                        prefs.maxRaPulseMs.toDouble(), true
                    )
                    var decMs = clampPulse(decOut * msPerPxDec(), prefs.maxDecPulseMs.toDouble(), false)
                    // 中天翻转后赤纬方向反着走（PHD2「中天自动翻转后反向输出赤纬」）
                    if (decInverted) decMs = -decMs

                    val raMsInt = raMs.toInt()
                    val decMsInt = decMs.toInt()
                    var pulseRaMs = 0
                    var pulseDecMs = 0
                    var sentDecMs = 0
                    var pulseOk = true

                    if (streamChanged()) continue
                    if (!output) {
                        // 「启用导星输出」关掉：只算误差、不出脉冲（台架测/纯监控）
                        if (!outputWarned) {
                            outputWarned = true
                            onMessage("导星输出已关闭：只计算误差，不向赤道仪发脉冲（参数页可打开）")
                        }
                    } else if (raMsInt == 0 && decMsInt == 0) {
                        pulseFail = 0
                    } else {
                        // PHD2 的曝光/脉冲时序：一帧量完 → 停采 → 发脉冲 → 重启采集 → 下一帧曝光。
                        // 支持硬停采的相机源在脉冲期间真正停流/停曝光（传感器不再曝光），脉冲走完并等机械
                        // 稳定后才重启采集，重启前就曝光/缓冲的旧帧在驱动层丢弃；不支持硬停采的相机源退回
                        // 软件闸门（暂停发布），恢复后重新取基准序号，下一帧必须是恢复之后的新帧。
                        var ackOk = true
                        val settleMs = prefs.settleMs.coerceIn(0, 1000).toLong()
                        val resumed: Boolean
                        FrameHub.stopCaptureForPulse()
                        notePulseGate()
                        try {
                            // 两轴按顺序下发，DEC 可能要等 RA 的回执。分别从每条指令开始计时。
                            var motionEndNs = System.nanoTime()
                            if (raMsInt != 0 && prefs.guideOutput && !streamChanged()) {
                                val dir = if (raMsInt > 0) 'w' else 'e'
                                motionEndNs = System.nanoTime() + abs(raMsInt) * 1_000_000L
                                if (pulseCmd(dir, abs(raMsInt), frame.seq)) pulseRaMs = raMsInt else ackOk = false
                            }
                            if (decMsInt != 0 && prefs.guideOutput && hasDecCalibration && decMode() == mode && !streamChanged()) {
                                val dirNow = if (decMsInt > 0) 1 else -1
                                val extra = if (lastDirDec != 0 && dirNow != lastDirDec)
                                    prefs.decBacklashMs.coerceAtLeast(0) else 0
                                val duration = abs(decMsInt) + extra
                                val dir = if (decMsInt > 0) 'n' else 's'
                                motionEndNs = max(motionEndNs, System.nanoTime() + duration * 1_000_000L)
                                val ok = pulseCmd(dir, duration, frame.seq)
                                if (ok) {
                                    pulseDecMs = dirNow * duration
                                    // 换向补偿用于消除空程，不计入预期星位移。
                                    sentDecMs = if (decInverted) -decMsInt else decMsInt
                                    // PHD2 GuideBacklashCompensation：只有赤道仪确认接受的脉冲才更新「上次方向」，
                                    // 脉冲失败/链路断了不能把方向记成已换向（否则下次反向会漏补回差）
                                    lastDirDec = dirNow
                                } else {
                                    ackOk = false
                                }
                            }
                            // 等两轴完整脉冲（含消隙）结束再静置。没有回执也不能假定轴没动。
                            val remainNs = motionEndNs - System.nanoTime()
                            if (remainNs > 0) delay((remainNs + 999_999L) / 1_000_000L)
                            if (settleMs > 0) delay(settleMs)
                        } finally {
                            resumed = FrameHub.restartCaptureAfterPulse()
                        }
                        if (!resumed) {
                            settling.finish("导星相机恢复采集失败")
                            onMessage(FrameHub.lastError ?: "导星相机恢复采集失败，已停止导星")
                            setState(GuideState.ERROR)
                            return@launch
                        }
                        // 丢弃暂停/停采期间可能过时的帧序号：下一帧必须是重启采集之后的新帧
                        lastSeq = FrameHub.latest?.seq ?: frame.seq
                        // 赤道仪连续不回脉冲 = 链路断了（USB 掉了/赤道仪断电）：继续空转只会越导越偏，
                        // PHD2 在这种情况下状态栏也会报 "PulseGuide command to mount has failed"
                        if (ackOk) {
                            pulseFail = 0
                        } else {
                            pulseOk = false
                            pulseFail++
                            if (pulseFail >= 4) {
                                onMessage(
                                    "连续 4 次脉冲导星都没有应答：链路可能断了（USB/串口线、赤道仪断电）。已停止导星"
                                )
                                setState(GuideState.ERROR)
                                return@launch
                            }
                        }
                    }

                    // 最后一帧的修正、机械静置和恢复采集完成后才能通知主相机开下一次快门。
                    if (streamChanged()) continue
                    if (settling.active) {
                        if (!pulseOk || !prefs.guideOutput) settling.finish("Guide output failed")
                        else settling.measure(frame.seq, hypot(ex, ey))
                    }

                    // 反馈实际确认的 RA 脉冲，防止 PEC 把限幅、取整或中途取消当成蜗轮误差。
                    val pec = algRa as? PredictivePecAlgorithm
                    if (output && pec != null) {
                        if (pulseOk && raMsPerPixel > 0.0) pec.appliedControl(pulseRaMs / raMsPerPixel)
                        else pec.reset()
                    }

                    // Observer only. It never controls exposure, output or timing.
                    val enabled = prefs.polarMonitorEnabled
                    if (monitoring != enabled) {
                        polarEstimate = polar.reset()
                        monitoring = enabled
                    }
                    if (enabled) {
                        val scale = guideScale
                        polarEstimate = when {
                            !pulseOk -> polar.reset("脉冲状态不明，重新采集")
                            frame.width != frame0.width || frame.height != frame0.height ->
                                polar.reset("画面尺寸变更，请重新校准")
                            monitorWarning.isNotEmpty() -> polar.reset(monitorWarning)
                            decDeg != null && abs(decDeg) > 80 -> polar.reset("靠近天极，换到较低赤纬复核")
                            else -> polar.observe(frame.timestampMs, -corr[1] * scale,
                                sentDecMs * scale / msPerPxDec(), confirmed = pulseAckMode != 2,
                                maxGapMs = max(15000L, prefs.exposureMs * 3L),
                                jumpArcsec = max(12.0, scale * 5), knownDeclination = decDeg != null)
                        }
                    }
                    lastErrArcsec = errArc
                    updateRms(errArc)

                    GuideDiagnostics.emit("correction") {
                        "seq=${frame.seq}\terrorArcsec=$errArc\trmsArcsec=$lastRmsArcsec" +
                            "\traCorrPx=${corr[0]}\tdecCorrPx=${corr[1]}\traOutPx=$raOut\tdecOutPx=$decOut" +
                            "\toutput=$output\tdecMode=${mode.name}\tdecInverted=$decInverted\tdecFactor=$decFactor" +
                            "\traRequestMs=$raMsInt\tdecRequestMs=$decMsInt\traMs=$pulseRaMs\tdecMs=$pulseDecMs\tok=$pulseOk" +
                            "\t${GuideDiagnostics.algorithm("ra", algRa)}\t${GuideDiagnostics.algorithm("dec", algDec)}"
                    }

                    onSample(
                        GuideSample(
                            System.currentTimeMillis(),
                            ex, ey, pulseRaMs, pulseDecMs, matched.snr,
                            errArc, lastRmsArcsec, corr[0], corr[1], guideScale,
                            uvc = uvc, estimatedScale = uvc && measured?.anchored != true,
                        )
                    )

                    if (pulseOk && !settlingFrame) adjustExposure(frame, matched, exposureMs) else exposureControl.reset()
                    // PHD2 周期：脉冲（含稳定期）之后才开始下一帧曝光，所以恢复出帧后整整等 exposureMs
                    delay(max(150, prefs.exposureMs.toLong()))

                    // 相机体检：到帧率跟不跟得上导星节奏（每 10 秒看一次，报警 30 秒最多一次）
                    val nowCheck = System.currentTimeMillis()
                    // The demo deliberately stops rendering while pulses settle. Its longest
                    // gap after calibration or a GA run says nothing about USB bandwidth.
                    if (!client.demoMode && nowCheck - camCheckMs > 10_000) {
                        camCheckMs = nowCheck
                        val st = FrameHub.stats()
                        // 判定基准是「导星节奏」本身：间隔 2s 时 1fps 都够，别拿固定 4fps 去吓人；
                        // 真正要报的是「一帧等得比间隔还久」，那才是带宽/解码跟不上。
                        val needFps = (1000.0 / prefs.exposureMs.coerceAtLeast(100)).coerceAtLeast(0.5)
                        val stallMs = max(800, prefs.exposureMs + 600)
                        if (st.frames > 0 && (st.fps < needFps * 1.4 || st.maxMs > stallMs) &&
                            nowCheck - camWarnMs > 30_000
                        ) {
                            camWarnMs = nowCheck
                            onMessage(
                                "相机只到 %.1f fps（最长间隔 %d ms，当前 %d×%d），比 %d ms 一帧的导星节奏还慢：把分辨率降到 640×480 或更小"
                                    .format(st.fps, st.maxMs, st.width, st.height, prefs.exposureMs)
                            )
                        }
                    }

                    // ---- 每 20s 看一次赤纬和子午线侧 ----
                    val nowSlow = System.currentTimeMillis()
                    if (nowSlow - slowCheckMs > 20_000) {
                        slowCheckMs = nowSlow
                        monitorWarning = calibrationWarning()
                        // 读取失败即失效，避免上次坐标继续用于补偿或极轴可信度判断。
                        decDeg = if (prefs.decCompensation || monitoring) readDecDeg() else null
                        val side = runCatching { readPierSide() }.getOrNull()
                        if (side != null) {
                            if (pierSide != null && side != pierSide) polarEstimate = polar.reset("中天翻转，重新采集")
                            if (pierSide != null && side != pierSide && prefs.reverseDecAfterFlip) {
                                decInverted = !decInverted
                                guideDecInverted = decInverted
                                onMessage(
                                    "检测到中天翻转（子午线侧 %s → %s）：赤纬输出已反过来，继续导星"
                                        .format(pierSide, side)
                                )
                            } else if (pierSide != null && side != pierSide) {
                                onMessage(
                                    "检测到中天翻转（%s → %s）：「翻转后反向输出赤纬」是关的，赤纬方向没动"
                                        .format(pierSide, side)
                                )
                            }
                            pierSide = side
                        }
                    }
                }
            } catch (e: Exception) {
                // 用户点「停止」= 取消协程，这不是错误：不能报「出错」，也不能把状态盖成 ERROR
                if (e is kotlinx.coroutines.CancellationException) throw e
                onMessage("导星停止：${e.message}")
                setState(GuideState.ERROR)
            } finally {
                FrameHub.forceResume()
                FrameHub.consumerActive = false
            }
        }
    }

    // ------------------------------------------------------------------ 导星助手

    /** 校准、助手和起导均需确认原星；邻星光度、星形不符或距离难以区分时，不继续发脉冲。 */
    private fun matchReferenceStar(stars: List<Star>, previous: Star, radius: Double): Star? {
        val s = nearest(stars, previous, radius) ?: return null
        if (!s.consistentWith(previous)) return null
        // A close double must not silently change the star used for the next pulse.
        if (stars.any { it !== s && starDistance(it, previous) < starDistance(s, previous) + 1.0 }) return null
        return s
    }

    private suspend fun assistantMountReady(): Boolean {
        if (!client.isReady()) return false
        val raw = client.safeCmd(OnStepCmd.STATUS, 1500) ?: return false
        val status = OnStepCmd.parseStatus(raw)
        return status.tracking && !status.slewing && !status.parked
    }

    @Synchronized
    fun startAssistant(
        durationSec: Int, backlash: Boolean = false,
        setup: AssistantSetup = AssistantSetup(multiStar = prefs.useMultiStar, bin = prefs.binning,
            detectBin = prefs.detectBin, decAlgo = prefs.decAlgo, decMode = prefs.decGuideMode),
        onFinish: (AssistantReport?) -> Unit,
    ) {
        if (state !in listOf(GuideState.GUIDING, GuideState.IDLE, GuideState.ERROR)) return
        if (backlash && !hasDecCalibration) {
            onMessage("测量赤纬空程需要先完成两轴校准。")
            onFinish(null)
            return
        }
        val resume = state == GuideState.GUIDING
        val inverted = resume && guideDecInverted
        val old = job
        val prior = if (resume) tracker.primary?.let { Star(it.x, it.y, it.snr, 0, it.hfd, it.mass) }
            else activeSelection()?.let { it.measured ?: Star(it.position[0], it.position[1], 0.0, 0) }
        if (resume && prior == null) return
        val seconds = durationSec.coerceIn(if (backlash) 120 else 15, 600)
        resetSession(GuideState.ASSISTANT)
        finishSampling = false
        assistantBacklashPending = backlash
        assistantRemainingSec = seconds
        assistantStage = "正在锁星"
        job = scope.launch(Dispatchers.Default) {
            var report: AssistantReport? = null
            var restore: Star? = null
            try {
                old?.join()
                currentCoroutineContext().ensureActive()
                uvcSampling.awaitMeasurement()
                FrameHub.consumerActive = true
                refreshGuideRate()
                syncDetectorParams()
                val fingerprint = prefs.calibrationFingerprint()
                val scale = arcsecPerPixel()
                val exposure = prefs.exposureMs
                val wait = max(3000L, exposure + 1500L)
                val w = wVec?.copyOf()
                val n = nVec?.takeIf { hasDecCalibration }?.copyOf()
                val axes = soundAxes(w, n)
                val observedDec = if (axes) readDecDeg() else null
                val warning = when {
                    observedDec != null && abs(observedDec) > 80 -> "过于靠近天极，请在天赤道附近复测。"
                    inverted -> "已翻转赤纬输出，建议重新校准后再测量空程。"
                    calibInfo != null -> calibrationWarning()
                    else -> ""
                }
                val side = if (resume || backlash) readPierSide() else null
                if (resume) {
                    // Cancelling the coroutine cannot recall a previous physical pulse.
                    val tail = if (prefs.guideOutput) max(prefs.maxRaPulseMs,
                        prefs.maxDecPulseMs + prefs.decBacklashMs) else 0
                    delay(tail + max(150L, prefs.settleMs.toLong()))
                }
                val selectionId = if (prior == null) GuideDiagnostics.selectionId() else null
                val first = grabFrame(wait) ?: error("等待相机图像超时")
                val auto = if (prior == null) chooseAutoStar(first, selectionId) else null
                val stars = auto?.stars ?: initialStars(first, null)
                val ref = if (prior != null) {
                    matchReferenceStar(stars, prior, maxMovePixels()) ?: error("没有找到原星，请重新选星")
                } else {
                    checkNotNull(auto).star ?: error(auto.message)
                }
                rememberStars(stars, first.width, first.height)
                onStars(stars, ref)
                var current = StarFrame(ref, first.timestampMs, first.width, first.height)
                var seq = first.seq
                val points = arrayListOf(DriftPoint(0.0, 0.0, 0.0, ref))
                var nextMountCheck = first.timestampMs + 20000
                var lastAnalysis = -1
                var missing = 0
                assistantStage = "漂移采样"
                onMessage("导星助手开始采样，暂停导星修正 ${seconds} 秒")
                while (!finishSampling && points.last().sec < seconds) {
                    delay(max(150L, exposure.toLong()))
                    val f = awaitFrame(seq, wait) ?: error("相机没有新帧")
                    seq = f.seq
                    if (f.timestampMs >= nextMountCheck) {
                        val st = client.safeCmd(OnStepCmd.STATUS, 1500)?.let { OnStepCmd.parseStatus(it) }
                        check(client.isReady() && (st == null || st.tracking && !st.slewing && !st.parked)) {
                            "赤道仪连接或跟踪状态发生变化"
                        }
                        nextMountCheck = f.timestampMs + 20000
                    }
                    check(f.width == first.width && f.height == first.height && exposure == prefs.exposureMs &&
                        fingerprint == prefs.calibrationFingerprint() && setup.detectBin == prefs.detectBin &&
                        setup.multiStar == prefs.useMultiStar && setup.decMode == prefs.decGuideMode &&
                        setup.decAlgo == prefs.decAlgo) { "设备、算法或曝光已变更，请重新测量" }
                    check(f.timestampMs > current.timeMs && f.timestampMs - current.timeMs <= wait * 4) {
                        "帧时间不连续，请重试"
                    }
                    val all = detector.detect(f, 24, 0, 0, -1, -1, prefs.detectBin)
                    val star = matchReferenceStar(all, current.star, min(maxMovePixels(), 10.0))
                    onStars(all, star)
                    if (star == null) {
                        GuideDiagnostics.emit("assistant") { "seq=$seq\tstatus=lost\tdetected=${all.size}" }
                        check(++missing < 3) { "无法确认同一颗星，测量已停止" }
                        continue
                    }
                    missing = 0
                    current = StarFrame(star, f.timestampMs, f.width, f.height)
                    val dx = star.x - ref.x
                    val dy = star.y - ref.y
                    val axis = if (axes) projectErrorToAxes(w, n, dx, dy) else doubleArrayOf(-dx, -dy)
                    val t = (f.timestampMs - first.timestampMs) / 1000.0
                    GuideDiagnostics.emit("assistant") {
                        "seq=$seq\tstatus=drift\tsec=$t\tdx=$dx\tdy=$dy\tcalibrated=$axes\t${GuideDiagnostics.star(star)}"
                    }
                    points.add(DriftPoint(t, -axis[0], -axis[1], star))
                    assistantRemainingSec = (seconds - t.toInt()).coerceAtLeast(1)
                    if (t.toInt() != lastAnalysis) {
                        assistantLive = analyzeDrift(points, scale, exposure, axes, fingerprint, warning, setup)
                        lastAnalysis = t.toInt()
                    }
                }
                check(points.size >= 8 && missing == 0) { "有效采样太少，检查曝光和星点" }
                val drift = analyzeDrift(points, scale, exposure, axes, fingerprint, warning, setup)
                assistantLive = drift
                assistantRemainingSec = 0
                assistantBacklashPending = false
                report = drift
                suspend fun mountSafe(): Boolean = assistantMountReady() &&
                    (side == null || side == readPierSide()) && fingerprint == prefs.calibrationFingerprint()
                var end: StarFrame? = current
                if (backlash) {
                    assistantStage = "检查空程测量条件"
                    if (w == null || n == null || !prefs.guideOutput || !mountSafe()) {
                        end = null
                        report = drift.copy(backlashState = "failed", backlashNote = "请检查校准、导星输出和赤道仪跟踪状态")
                    } else {
                        val run = runAssistantBacklash(drift, current, w, n, prefs.maxDecPulseMs, calStepMs(),
                            stage = { assistantStage = it }) { dir, ms, prev, px ->
                            if (!prefs.guideOutput || !mountSafe()) return@runAssistantBacklash null
                            currentCoroutineContext().ensureActive()
                            if (!pulsePaused(dir, ms, seq, "（导星助手）")) return@runAssistantBacklash null
                            val (f, all) = grabStars(wait) ?: return@runAssistantBacklash null
                            seq = f.seq
                            val star = matchReferenceStar(all, prev.star, px * 1.5 + 3)
                            GuideDiagnostics.emit("assistant") {
                                "seq=$seq\tstatus=backlash\tfound=${star != null}" +
                                    if (star == null) "" else "\t${GuideDiagnostics.star(star)}"
                            }
                            onStars(all, star)
                            star?.let { StarFrame(it, f.timestampMs, f.width, f.height) }
                        }
                        report = run.report
                        end = run.finalFrame
                    }
                }
                if (end != null) {
                    rememberSelection(end.star)
                    if (resume && calibrated && mountSafe()) restore = end.star
                }
                onMessage("导星助手完成，采集 ${drift.samples} 帧")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("导星助手停止，${e.message}")
                if (backlash) report = report?.copy(backlashState = "failed", backlashNote = "测量中断，请检查星位")
            } finally {
                if (isActive) {
                    FrameHub.forceResume()
                    FrameHub.consumerActive = false
                }
            }
            // A later stop or another job always wins over automatic resumption.
            synchronized(this@GuideEngine) {
                if (!isActive || job !== coroutineContext[Job]) return@launch
                assistantRemainingSec = 0
                assistantLive = null
                assistantStage = ""
                assistantBacklashPending = false
                if (resume && restore == null) onMessage("未确认原星或跟踪状态，请检查后手动恢复导星")
                if (restore != null) launchGuiding(restore, inverted)
                else setState(if (report == null) GuideState.ERROR else GuideState.IDLE)
                onFinish(report)
            }
        }
    }

    private fun updateRms(err: Double) {
        if (rmsWindow.size >= RMS_WINDOW) rmsWindow.removeFirst()
        rmsWindow.addLast(err)
        var sum = 0.0
        for (v in rmsWindow) sum += v * v
        lastRmsArcsec = sqrt(sum / rmsWindow.size)
    }

    private fun decMode(): DecGuideMode = when (prefs.decGuideMode) {
        1 -> DecGuideMode.NORTH
        2 -> DecGuideMode.SOUTH
        3 -> DecGuideMode.OFF
        else -> DecGuideMode.BOTH
    }

    /**
     * 相机像素误差 → (RA 轴修正像素, Dec 轴修正像素)。
     * 正值 = 该轴需要往「西 / 北」推。
     *
     * 校准后：把相机误差投影到两条校准得到的单位向量上（PHD2 的轴变换）。
     * 没校准：假设相机 X=RA、Y=Dec 且方向一致。
     */
    /**
     * 相机像素误差 → (RA 轴修正量, Dec 轴修正量)，下游乘以 1/轴长 得到脉冲毫秒。
     * 解 2×2 线性方程（见 [projectErrorToAxes]），两轴不正交时也不会串轴。
     */
    private fun toAxisCorrection(ex: Double, ey: Double): DoubleArray =
        projectErrorToAxes(wVec, nVec, ex, ey, AXIS_ORTHO_MIN)

    /**
     * RA 轴：一像素该打多少毫秒。
     * 与 PHD2 `Calibration::xRate` / 靛空台一样直接用校准实测值，不再夹到「理论值 ×0.5–2.0」：
     * 以前校准/物理参数明显不对时会被硬掰回半对，掩盖故障；实测偏差校准结束已对比理论值告警
     * （calibrateNow 里 ratio <0.7 或 >1.4 的提醒）。
     */
    private fun msPerPxRa(): Double {
        val w = wVec ?: return nominalMsPerPx()
        return 1.0 / max(1e-9, hypot(w[0], w[1]))
    }

    /** Dec 轴：一像素该打多少毫秒（同 [msPerPxRa]，用校准实测值不夹取） */
    private fun msPerPxDec(): Double {
        if (!hasDecCalibration) return nominalMsPerPx()
        val n = nVec ?: return nominalMsPerPx()
        return 1.0 / max(1e-9, hypot(n[0], n[1]))
    }

    /** 没校准时的物理换算：1px 对应的角秒 ÷ 每毫秒角秒 */
    private fun nominalMsPerPx(): Double =
        max(0.1, prefs.pixelScale) / max(1e-6, prefs.guideArcsecPerMs)

    /**
     * 每次校准 / 导星 / 助手前重读一次赤道仪的真实脉冲速率（:GX90#），
     * 免得中途在手柄上改过速率，我们还按旧值把 px 换算成 ms。
     */
    private suspend fun refreshGuideRate() {
        val x = client.queryPulseRateX() ?: return
        if (abs(x - prefs.pulseRateX) > 0.01) {
            prefs.pulseRateX = x
            onMessage("导星速率已刷新：${prefs.pulseRateText()}")
        } else {
            prefs.pulseRateX = x
        }
        if (!prefs.pulseRateInRange) {
            onMessage("注意：导星速率 ${prefs.pulseRateText()} ${prefs.pulseRateVerdict()}，脉冲导星常规范围是 0.25×–1.00×")
        }
    }

    fun arcsecPerPixel(): Double = uvcSampling.scale()?.arcsecPerPixel ?: prefs.pixelScale

    // ------------------------------------------------------------------ 工具

    private suspend fun awaitFrame(afterSeq: Long, timeoutMs: Long): FrameHub.Frame? {
        val deadline = System.currentTimeMillis() + FrameHub.frameWaitMs(timeoutMs)
        while (System.currentTimeMillis() < deadline) {
            val f = FrameHub.latest
            if (f != null && f.seq > afterSeq) return f
            delay(60)
        }
        return null
    }

    // 先取全候选再筛选，避免最亮的 12 颗恰好全饱和时漏掉可用的暗星。
    private fun initialStars(
        frame: FrameHub.Frame, roi: IntArray?, selectionId: Long? = null,
        detection: GuideDiagnostics.Detection? = null,
    ): List<Star> {
        val rejected = if (detection != null) detection::rejected else GuideDiagnostics.rejections(frame.seq, selectionId)
        if (roi == null) return detector.detect(frame, maxStars = Int.MAX_VALUE, bin = prefs.detectBin,
            onRejected = rejected)
        val x = max(0, roi[0])
        val y = max(0, roi[1])
        val right = minOf(frame.width.toLong(), roi[0].toLong() + roi[2]).toInt()
        val bottom = minOf(frame.height.toLong(), roi[1].toLong() + roi[3]).toInt()
        if (right <= x || bottom <= y) return emptyList()
        return detector.detect(frame, Int.MAX_VALUE, x, y, right - x, bottom - y, prefs.detectBin, rejected)
            .filter { it.x >= x && it.x < right && it.y >= y && it.y < bottom }
    }

    private suspend fun grabFrame(timeoutMs: Long = 3000): FrameHub.Frame? {
        FrameHub.consumerActive = true
        // 自动选星等路径不经过导星启动，必须先把参数页里的 SNR / HFD 门槛同步给检测器，
        // 否则会拿检测器旧门槛过滤（先把候选星砍掉，再按新门槛挑也挑不回来）。
        syncDetectorParams()
        val baseSeq = FrameHub.latest?.seq ?: 0L
        return awaitFrame(baseSeq, timeoutMs) ?: run {
            GuideDiagnostics.emit("frame_gap") { "afterSeq=$baseSeq\tstate=${state.name}\ttimeoutMs=$timeoutMs" }
            null
        }
    }

    /** 已有目标的连续测量不重跑全图 AutoFind。 */
    private suspend fun grabStars(timeoutMs: Long): Pair<FrameHub.Frame, List<Star>>? {
        val frame = grabFrame(timeoutMs) ?: return null
        val stars = initialStars(frame, null)
        rememberStars(stars, frame.width, frame.height)
        return frame to stars
    }

    /** 记下这一帧检出的星，供「点击画面选星」用 */
    private fun rememberStars(stars: List<Star>, w: Int, h: Int) {
        lastStars = stars
        lastStarsW = w
        lastStarsH = h
    }

    /**
     * 不在导星时也能做一次「星点侦测」（PHD2 在只是循环曝光时也一直检星、出星点表）。
     * 界面打开星点侦测面板时按秒调一次；跑在后台线程，单次只跑一个。
     */
    fun detectOnce(onDone: ((StarMonitor?) -> Unit)? = null) {
        if (state != GuideState.IDLE && state != GuideState.ERROR) return
        if (detectJob?.isActive == true || (onDone == null && selectJob?.isActive == true)) return
        detectJob = scope.launch(Dispatchers.Default) {
            val frame = FrameHub.latest
            if (frame == null) {
                onDone?.invoke(null)
                return@launch
            }
            syncDetectorParams()
            // 星点表保留全部检出，便于手动点选。空场/全饱和时无需每秒重跑全图 PSF。
            val token = selectSeq.get()
            val stars = initialStars(frame, null)
            val target = activeSelection()
            val first = if (tracker.stars.isEmpty() && (target != null || stars.any { !it.saturated })) {
                chooseStartingStar(frame, target, null, detected = stars)
            } else null
            if (!isActive || (state != GuideState.IDLE && state != GuideState.ERROR)) return@launch
            if (token != selectSeq.get()) return@launch
            rememberStars(stars, frame.width, frame.height)
            if (first != null) {
                registerChoice(frame, first)
            } else if (tracker.stars.isNotEmpty()) {
                tracker.track(stars)
            }
            publishMonitor(stars, frame.seq, null)
            onStars(stars, tracker.primaryMeasurement)
            onDone?.invoke(monitor)
        }
    }

    /**
     * 点击选星：画面任意位置都能点，不再要求「必须点在 App 认出的星点上」。
     *
     * 规则（比旧版宽容，和 PHD2 点星的手感一致）：
     *  1. 落点附近 [TAP_SNAP_PX] 内有检出的星点 → 吸附到它（质心更准）；
     *  2. 没有也不拒绝：锁定点就放在你点的位置，并立刻在画面里实测一次，
     *     测到明显信号就把锁定点挪到实测质心（点歪几像素也不怕），测不到就提示 SNR 太低；
     *  3. 落点会被夹在画面内至少 2px（点到边上不至于一直丢星）。
     */
    fun selectStarAt(frameX: Double, frameY: Double): Boolean {
        val current = state
        if (current != GuideState.IDLE && current != GuideState.ERROR && current != GuideState.STAR_LOST) {
            onMessage("导星/校准中不能换星，先按「停止」")
            return false
        }
        val frame = FrameHub.latest
        if (frame == null || !FrameHub.isCameraFresh()) {
            onMessage("取不到画面：先确认相机在出图，再点画面选星")
            return false
        }
        val w = frame.width.toDouble()
        val h = frame.height.toDouble()
        val cx = frameX.coerceIn(2.0, max(2.0, w - 3.0))
        val cy = frameY.coerceIn(2.0, max(2.0, h - 3.0))
        if (current == GuideState.STAR_LOST) {
            return requestReselect(Reselect.Tap(cx, cy, frame.width, frame.height))
        }

        // 这次点星开始新一代；之前还没跑完的点星实测从此作废
        val token = selectSeq.incrementAndGet()
        val cur = lastStars ?: emptyList()
        val near = cur.minByOrNull { hypot(it.x - cx, it.y - cy) }
            ?.takeIf { hypot(it.x - cx, it.y - cy) <= TAP_SNAP_PX }
        val snapD = near?.let { hypot(it.x - cx, it.y - cy) } ?: 0.0
        if (near != null) {
            GuideDiagnostics.tap(frame.seq, cx, cy, "cached", near)
            rememberSelection(near, explicit = true)
            tracker.clear()
            onStars(cur, near)
            onMessage(Msg.selected(near.x, near.y) + " 点中偏差 %.1fpx".format(snapD) + saturationWarning(near))
            return true
        }

        // 附近没有检出的星：也接受，锁定点就放在用户点的位置
        selection = Selection(doubleArrayOf(cx, cy), explicit = true)
        lockPx = doubleArrayOf(cx, cy)
        lockIsManual = true
        tracker.clear()
        onStars(cur, Star(cx, cy, 0.0, 0))
        onMessage("锁定点已放到 (%.1f, %.1f)：这一带没有检出星点，正在实测…".format(cx, cy))

        scope.launch(Dispatchers.Default) {
            detector.saturation = prefs.starSaturation
            val st = detector.measureAt(frame, cx, cy, prefs.detectBin)
            // 实测期间可能已开始导星/校准、又点了别处或相机断开清了星点：这时代次失效，不能回写锁定点
            if (!selectionStillValid(token)) return@launch
            if (st == null) {
                GuideDiagnostics.tap(frame.seq, cx, cy, "no_signal", null)
                onMessage("这一带几乎只有背景噪声：锁定点保留，但起导后大概会报丢星，换颗亮一点的星更稳")
                return@launch
            }
            // SNR 现在是原始 ADU 口径（和 PHD2 一致），2.0 这个门槛太松了；用 star.cpp:368 的 LOW_SNR=3.0
            if (st.snr < 3.0) {
                GuideDiagnostics.tap(frame.seq, cx, cy, "low_snr", st)
                onMessage("这一带信号很弱（SNR %.1f，HFD %.1f）：锁定点保留，建议换一颗更亮的星".format(st.snr, st.hfd))
                return@launch
            }
            if (!selectionStillValid(token)) return@launch
            GuideDiagnostics.tap(frame.seq, cx, cy, "measured", st)
            // 点歪了几像素：把锁定点挪到实测质心上
            if (hypot(st.x - cx, st.y - cy) <= TAP_SNAP_PX * 1.5) {
                selection = Selection(doubleArrayOf(st.x, st.y), explicit = true, measured = st)
                lockPx = doubleArrayOf(st.x, st.y)
            }
            lockIsManual = false
            onStars(lastStars ?: emptyList(), st)
            onMessage(
                Msg.selected(st.x, st.y) + saturationWarning(st) + "（%s）".format(st.brief())
            )
        }
        return true
    }

    /** 清掉已登记的星（换目标星时用） */
    @Synchronized
    fun clearStars() {
        pendingReselect = null
        selectSeq.incrementAndGet()
        tracker.clear()
        monitor = null
        starLost = false
        lastStars = null
        // 相机断开/重连时也走这里：旧的显式锁定点一并作废，免得下次导星把星往老位置拽
        lockPx = null
        selection = null
        lockIsManual = false
    }

    private fun saturationWarning(star: Star) =
        if (star.saturated) "，星点已饱和，建议缩短曝光或降低增益" else ""

    private fun rememberSelection(star: Star, explicit: Boolean = false) {
        selection = Selection(doubleArrayOf(star.x, star.y), explicit, star)
        lockPx = doubleArrayOf(star.x, star.y)
        lockIsManual = false
    }

    /** 只在导星协程中执行。失败时保留原主星和参考点，仍可正常回捕。 */
    @Synchronized
    private fun reselectOnFrame(
        request: Reselect, frame: FrameHub.Frame, stars: List<Star>, selectionId: Long?, auto: StarChoice?,
    ): Boolean {
        if (state != GuideState.STAR_LOST || request !== pendingReselect) return false
        pendingReselect = null
        val choice = when (request) {
            is Reselect.Auto -> checkNotNull(auto)
            is Reselect.Tap -> {
                val near = if (frame.width == request.width && frame.height == request.height) {
                    stars.minByOrNull { hypot(it.x - request.x, it.y - request.y) }
                        ?.takeIf { hypot(it.x - request.x, it.y - request.y) <= TAP_SNAP_PX }
                } else null
                GuideDiagnostics.tap(frame.seq, request.x, request.y, if (near == null) "miss" else "reselect", near)
                GuideDiagnostics.selection(selectionId, frame, stars, detector, "tap", near)
                if (near == null) {
                    onMessage("没点中星点，继续搜索原主星")
                    return false
                }
                StarChoice(near, Msg.selected(near.x, near.y) + saturationWarning(near), stars)
            }
        }
        val chosen = choice.star
        if (chosen == null) {
            onMessage(choice.message)
            return false
        }

        val primary = registerChoice(frame, choice) ?: return false
        GuideDiagnostics.emit("guide") { "seq=${frame.seq}\tstatus=reselected\t${GuideDiagnostics.star(primary)}" }
        selectSeq.incrementAndGet()
        rememberSelection(primary, explicit = request is Reselect.Tap)
        rememberStars(stars, frame.width, frame.height)
        publishMonitor(stars, frame.seq, null)
        setState(GuideState.GUIDING)
        onStars(stars, primary)
        onMessage(choice.message + "，已恢复导星")
        return true
    }

    /** 重新取一帧做 AutoFind。没有未饱和候选星时保留原锁定。 */
    fun autoSelectStar() {
        when (state) {
            GuideState.STAR_LOST -> {
                requestReselect(Reselect.Auto())
                return
            }
            GuideState.IDLE, GuideState.ERROR -> Unit
            else -> {
                onMessage("导星/校准中不能重新选星，先按「停止」")
                return
            }
        }
        if (selectJob?.isActive == true) return
        val token = selectSeq.incrementAndGet()
        selectJob = scope.launch(Dispatchers.Default) {
            val selectionId = GuideDiagnostics.selectionId()
            val frame = grabFrame() ?: run {
                if (selectionStillValid(token)) {
                    onMessage("取不到画面，无法自动选星（先确认相机出图）")
                }
                return@launch
            }
            if (!selectionStillValid(token)) return@launch
            val choice = chooseAutoStar(frame, selectionId)
            if (!selectionStillValid(token)) return@launch
            rememberStars(choice.stars, frame.width, frame.height)
            choice.star?.let { chosen ->
                rememberSelection(chosen)
                tracker.clear()
                onStars(choice.stars, chosen)
            }
            onMessage(choice.message)
        }
    }

    private data class StarChoice(
        val star: Star?, val message: String, val stars: List<Star>, val auto: Phd2AutoFind.Result? = null,
    )

    private fun registerChoice(frame: FrameHub.Frame, choice: StarChoice): Star? {
        val star = choice.star ?: return null
        val auto = choice.auto ?: return tracker.register(choice.stars, star.x, star.y, frame.width, frame.height)
        return tracker.registerAuto(auto.groupFor(star, tracker.maxStars), frame.width, frame.height)
    }

    /** 保持指定目标的身份。自动选中的星在开始校准/导星前变饱和时，不能用另一颗星追旧锁定点。 */
    private suspend fun chooseStartingStar(
        frame: FrameHub.Frame, target: Selection?, selectionId: Long?, roi: IntArray? = null,
        calibrating: Boolean = false, detected: List<Star>? = null,
    ): StarChoice {
        if (target == null) return chooseAutoStar(frame, selectionId, roi, calibrating)
        val stars = detected ?: initialStars(frame, roi, selectionId)
        val point = target.position
        val previous = target.measured ?: Star(point[0], point[1], 0.0, 0)
        val star = matchReferenceStar(stars, previous, maxMovePixels())
        val mode = if (target.explicit) "manual_lock" else "auto_lock"
        if (star == null) {
            GuideDiagnostics.selection(selectionId, frame, stars, detector, mode, null)
            return StarChoice(null, "搜索范围内无法确认原星，请重新选星", stars)
        }
        if ((star.saturated || star.clippedCore) && !target.explicit) {
            GuideDiagnostics.selection(selectionId, frame, stars, detector, mode, null, blocked = star)
            return StarChoice(null, "自动选星后目标已饱和，请重新选星、缩短曝光或降低增益", stars)
        }
        // 已校准时选中的边缘星可能不够再次校准的行程。不能换一颗星去追原来的参考坐标。
        if (calibrating && !target.explicit) {
            val edge = Phd2AutoFind.edgeDistance(frame, detector, prefs.searchRegionPx,
                calibrationDistancePx().toInt(), prefs.detectBin)
            if (!Phd2AutoFind.clearOfEdge(frame, star.x, star.y, edge)) {
                GuideDiagnostics.selection(selectionId, frame, stars, detector, mode, null, edge = edge.toDouble(),
                    blocked = star, blockedReason = "edge")
                return StarChoice(null, "原星离边缘太近，请点选距边缘超过 ${edge}px 的星后再校准", stars)
            }
        }
        // 已有自动锁定时，只在当前帧重新确定副星，原主星不参与换星排名。
        val auto = if (!target.explicit && !calibrating && tracker.multiStar && tracker.maxStars > 1)
            autoFind(frame, roi, false, null) else null
        GuideDiagnostics.selection(selectionId, frame, stars, detector, mode, star)
        return StarChoice(star, "", stars, auto)
    }

    private suspend fun autoFind(
        frame: FrameHub.Frame, roi: IntArray?, calibrating: Boolean, selectionId: Long?,
    ): Phd2AutoFind.Result {
        val context = currentCoroutineContext()
        val extra = if (calibrating || !calibrated) calibrationDistancePx().toInt() else 0
        val scale = if (uvcSampling.current?.accepts(frame) == true) arcsecPerPixel() else prefs.pixelScale
        // 选星协程和空闲监测可能重叠，各用独立的测量缓冲。
        val photometry = StarDetector().also {
            it.saturation = detector.saturation
            it.minSnr = detector.minSnr
            it.minHfd = detector.minHfd
            it.maxHfd = detector.maxHfd
        }
        val result = Phd2AutoFind.find(frame, photometry, prefs.searchRegionPx, extra, scale,
            prefs.detectBin, roi, GuideDiagnostics.rejections(frame.seq, selectionId)) { context.ensureActive() }
        context.ensureActive()
        GuideDiagnostics.selection(selectionId, frame, result.stars, photometry, "psf", result.primary,
            result.eligible, result.edge.toDouble(), auto = result)
        return result
    }

    private suspend fun chooseAutoStar(
        frame: FrameHub.Frame, selectionId: Long?, roi: IntArray? = null, calibrating: Boolean = false,
    ): StarChoice {
        val result = autoFind(frame, roi, calibrating, selectionId)
        val chosen = result.primary
        val message = when {
            chosen != null -> Msg.autoSelected(chosen.x, chosen.y) +
                "（%s，候选 %d 颗，排除饱和星 %d 颗）".format(chosen.brief(), result.stars.size, result.saturated)
            result.saturated > 0 -> Msg.AUTOSEL_SATURATED
            result.lowContrast > 0 -> "自动选星失败，星点太弱，跟踪器无法稳定识别，请增加曝光或调整增益"
            result.badHfd > 0 -> Msg.autoselBadHfd(result.badHfd, detector.minHfdFor(frame),
                detector.maxHfd * detector.hfdRefOf(frame.width, frame.height))
            result.lowSnr > 0 -> Msg.autoselLowSnr(result.lowSnr, detector.minSnr)
            result.crowded > 0 -> "自动选星失败，近邻星过密，请换到有孤立星的天区或手动选星"
            result.nearEdge > 0 -> Msg.autoselNearEdge(result.nearEdge)
            else -> Msg.AUTOSEL_NO_STAR
        }
        return StarChoice(chosen, message, result.stars, result)
    }

    /**
     * 导星/校准时的检星窗口：只圈住「现在在用的这几颗星」再外扩一圈。
     *
     * PHD2 导星阶段只在该星的 searchRegion 里跑 `Star::Find`，不做全帧 AutoFind；
     * 我们之前每帧都全帧检星，3×3 平滑 + 候选扫描是纯浪费——省下的 CPU 直接变成
     * 更低的机身温度和更少的 GC 抖动。窗口不到整帧 60% 才启用，否则老老实实扫全帧。
     */
    private fun guideRoi(w: Int, h: Int): IntArray? {
        val ps = tracker.stars
        val anchors = if (ps.isNotEmpty()) ps.map { it.x to it.y }
        else lockPx?.let { listOf(it[0] to it[1]) } ?: return null

        var x0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE
        var y0 = Double.MAX_VALUE
        var y1 = -Double.MAX_VALUE
        for ((x, y) in anchors) {
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
        // 外扩：搜索区域 + 25px（副星每个搜索窗 15px，再加质心抖动和顶点判定的余量）
        val m = max(40.0, max(prefs.searchRegionPx, tracker.verifiedSearchRegion) + 25.0)
        val rx0 = (x0 - m).coerceAtLeast(0.0)
        val ry0 = (y0 - m).coerceAtLeast(0.0)
        val rx1 = (x1 + m).coerceAtMost((w - 1).toDouble())
        val ry1 = (y1 + m).coerceAtMost((h - 1).toDouble())
        val rw = (rx1 - rx0).toInt()
        val rh = (ry1 - ry0).toInt()
        if (rw < 64 || rh < 64) return null
        if (rw.toLong() * rh >= w.toLong() * h * 6 / 10) return null
        return intArrayOf(rx0.toInt(), ry0.toInt(), rw, rh)
    }

    /**
     * 导星/校准用的检星：优先在 [guideRoi] 窗口里检，窗口里一颗都没检出就退回全帧
     * （防止副星飘出窗口或锁定点估偏时把「真的还有星」误判成丢星）。
     */
    private fun detectGuide(frame: FrameHub.Frame, detection: GuideDiagnostics.Detection?): List<Star> {
        val roi = guideRoi(frame.width, frame.height)
        val stars = initialStars(frame, roi, detection = detection)
        return if (roi != null && stars.isEmpty()) initialStars(frame, null, detection = detection) else stars
    }

    /** 校准中只追踪原星，不能因亮度变化改选另一颗星。 */
    private suspend fun measureStar(near: Star): Star? {
        val (frame, stars) = grabStars(max(3000L, prefs.exposureMs + 1500L)) ?: return null
        val measured = matchReferenceStar(stars, near, maxMovePixels())
            ?.takeUnless { it.saturated && !near.saturated }
        GuideDiagnostics.emit("cal_step") {
            "seq=${frame.seq}\tpreviousSeq=$calibrationSeq\tdetected=${stars.size}" +
                if (measured == null) "\tstatus=lost" else
                    "\tstatus=measured\tdx=${measured.x - near.x}\tdy=${measured.y - near.y}\t${GuideDiagnostics.star(measured)}"
        }
        if (measured != null) calibrationSeq = frame.seq
        onStars(stars, measured)
        return measured
    }

    /**
     * 连着试 [tries] 帧去量同一颗星。校准里用：单帧没量到不等于星没了
     * （可能是这一窗曝光碰上云/抖动/拼帧），PHD2 校准阶段也是继续等而不是判失败。
     */
    private suspend fun measureStarRobust(near: Star, tries: Int): Star? {
        repeat(tries) { i ->
            val s = measureStar(near)
            if (s != null) return s
            if (i < tries - 1) delay(max(250, prefs.exposureMs.toLong()))
        }
        return null
    }

    private fun nearest(stars: List<Star>, target: Star, radius: Double): Star? {
        var best: Star? = null
        var bestD = radius
        for (s in stars) {
            val d = hypot(s.x - target.x, s.y - target.y)
            if (d <= bestD) {
                bestD = d
                best = s
            }
        }
        return best
    }
}

/**
 * 相机像素误差 (ex, ey) → 两轴修正量（算法输入，单位「像素·轴长」：下游除以轴长 |w|/|n| 得到毫秒）。
 *
 * 照 PHD2/靛空台 `projectError` 的做法解 2×2 线性方程 `e = a·w + b·n`：
 *   - w = 西向校准向量（px/ms），n = 北向校准向量（px/ms），e = 星点相对锁定点的像素偏移；
 *   - a、b 就是抵消 e 需要的西/北脉冲毫秒数（符号取反）；
 *   - 之前是把 e 点积到两条单位向量上（正交近似）：两轴不是严格 90° 时会串轴
 *     （RA 误差漏进 Dec、Dec 误差漏进 RA），线性解能把两轴分量干净分开。
 *
 * 退化保护：`|det| / (|w||n|) < minOrtho`（夹角 < 约 11.5°，与靛空台一致）时退回单位向量投影。
 */
internal fun projectErrorToAxes(
    w: DoubleArray?,
    n: DoubleArray?,
    ex: Double,
    ey: Double,
    minOrtho: Double = 0.2,
): DoubleArray {
    if (w != null && n != null) {
        val lw = hypot(w[0], w[1])
        val ln = hypot(n[0], n[1])
        if (lw > 1e-9 && ln > 1e-9) {
            val det = w[0] * n[1] - w[1] * n[0]
            if (abs(det) / (lw * ln) >= minOrtho) {
                val a = (ex * n[1] - ey * n[0]) / det
                val b = (w[0] * ey - w[1] * ex) / det
                return doubleArrayOf(-a * lw, -b * ln)
            }
            // 两轴接近共线：退回各自单位向量投影，至少不会因除以小 det 放大成巨脉冲
            return doubleArrayOf(-(ex * w[0] + ey * w[1]) / lw, -(ex * n[0] + ey * n[1]) / ln)
        }
    }
    // 没校准：假设相机 X=RA、Y=Dec 且方向一致
    return doubleArrayOf(-ex, -ey)
}
