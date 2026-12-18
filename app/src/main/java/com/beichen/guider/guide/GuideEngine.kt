package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.json.JSONObject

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
    /** 校准那会儿有没有读到真实赤纬（没读到就只能当 0° 近似，并在日志里说明） */
    val calDecKnown: Boolean = false,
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
    val decPxPerMs: Double get() = hypot(nDx, nDy)
}

/** 导星助手跑完一份测量报告 */
data class AssistantReport(
    val durationSec: Int,
    val samples: Int,
    val raDriftPxPerMin: Double,
    val decDriftPxPerMin: Double,
    val raRmsPx: Double,
    val decRmsPx: Double,
    val meanSnr: Double,
    val backlashMs: Int,
    val backlashPx: Double,
    val raMinMove: Double,
    val decMinMove: Double,
    val raAggr: Double,
    val decAggr: Double,
    val pixelScale: Double,
) {
    val raDriftArcMin: Double get() = raDriftPxPerMin * pixelScale
    val decDriftArcMin: Double get() = decDriftPxPerMin * pixelScale
    val totalRmsPx: Double get() = sqrt(raRmsPx * raRmsPx + decRmsPx * decRmsPx)
}

/** 导星助手报告 JSON 编解码：用于保存/回看「上一次导星助手数据」。 */
fun AssistantReport.toJson(): String = JSONObject().apply {
    put("durationSec", durationSec)
    put("samples", samples)
    put("raDriftPxPerMin", raDriftPxPerMin)
    put("decDriftPxPerMin", decDriftPxPerMin)
    put("raRmsPx", raRmsPx)
    put("decRmsPx", decRmsPx)
    put("meanSnr", meanSnr)
    put("backlashMs", backlashMs)
    put("backlashPx", backlashPx)
    put("raMinMove", raMinMove)
    put("decMinMove", decMinMove)
    put("raAggr", raAggr)
    put("decAggr", decAggr)
    put("pixelScale", pixelScale)
}.toString()

fun parseAssistantReport(raw: String?): AssistantReport? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = JSONObject(raw)
        AssistantReport(
            durationSec = o.getInt("durationSec"),
            samples = o.getInt("samples"),
            raDriftPxPerMin = o.getDouble("raDriftPxPerMin"),
            decDriftPxPerMin = o.getDouble("decDriftPxPerMin"),
            raRmsPx = o.getDouble("raRmsPx"),
            decRmsPx = o.getDouble("decRmsPx"),
            meanSnr = o.getDouble("meanSnr"),
            backlashMs = o.getInt("backlashMs"),
            backlashPx = o.getDouble("backlashPx"),
            raMinMove = o.getDouble("raMinMove"),
            decMinMove = o.getDouble("decMinMove"),
            raAggr = o.getDouble("raAggr"),
            decAggr = o.getDouble("decAggr"),
            pixelScale = o.getDouble("pixelScale"),
        )
    }.getOrNull()
}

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
)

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
) {

    companion object {
        private const val SEARCH_RADIUS_PX = 45.0
        private const val CAL_PULSE_MS = 600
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

        /** 峰值到这个值就按「接近饱和」处理：auto-select 第一遍会跳过（star.cpp:1078 的 90% 饱和线） */
        private const val NEAR_SAT_PEAK = 230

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

        /** 赤纬补偿的上限：超过 60° 不做补偿（scope.cpp:68 DEC_COMP_LIMIT = 60°） */
        private const val DEC_COMP_LIMIT_DEG = 60.0

        /** PHD2 scope.h:133-135：清回差要连续 3 次同向有效、最多清 60s、最少走 3px 才算清开 */
        private const val BL_MIN_CLEARING_DISTANCE = 3.0
        private const val BL_MAX_CLEARING_TIME_MS = 60_000

        /** PHD2 scope.cpp:58 CAL_ALERT_ORTHOGONALITY_TOLERANCE：RA/DEC 轴偏离 90° 超过 12.5° 就提示 */
        private const val CAL_ALERT_ORTHOGONALITY_TOLERANCE_DEG = 12.5

        /** 轴变换判退化下限（与靛空台 projectError 一致：|sinθ| < 0.2 视为无法可靠分离两轴） */
        private const val AXIS_ORTHO_MIN = 0.2
    }

    private val detector = StarDetector()
    private var job: Job? = null

    /** 空闲时的单帧侦测任务（同一时刻只跑一个） */
    private var detectJob: Job? = null

    /** 自动选星的一次性任务（和空闲检星互不干扰） */
    private var selectJob: Job? = null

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

    /** 最近一帧的星点监测快照，界面每 2 秒取一次 */
    @Volatile
    var monitor: StarMonitor? = null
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

    /** 导星助手剩余秒数（供顶栏状态实时显示倒计时） */
    @Volatile
    var assistantRemainingSec: Int = 0
        private set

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

    /**
     * 用户 / 服务器显式指定的锁定点（PHD2 的 SetLockPosition）。
     * 只有它存在时，导星才会把星点往这个点带；自动选星时参考点就是星点自己，
     * 不会出现「开始导星先把星点拽到画面中心」。
     */
    @Volatile
    private var userLockPx: DoubleArray? = null

    /** 指定锁定点的时间戳：太老的锁定点不再采信（换过视场/重开过相机，老点会把星硬拽过去） */
    @Volatile
    private var userLockAt: Long = 0L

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
        if (state == GuideState.GUIDING || state == GuideState.ACQUIRING ||
            state == GuideState.ASSISTANT || state == GuideState.CALIBRATING
        ) return false
        userLockPx = doubleArrayOf(x, y)
        userLockAt = System.currentTimeMillis()
        lockPx = doubleArrayOf(x, y)
        return true
    }

    val calibrated: Boolean get() = wVec != null && nVec != null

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
        val algo = if (axis == "RA") prefs.raAlgo else prefs.decAlgo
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
                alg.periodSec = if (!prefs.pecComputePeriod) prefs.pecPeriodSec else alg.periodSec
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

    fun stop() {
        job?.cancel()
        job = null
        FrameHub.consumerActive = false
        // 停止/取消可能落在脉冲暂停窗口里：一定要把帧发布恢复回来，否则相机画面/检星全被冻住
        FrameHub.resumePublishing()
        starLost = false
        calibStatus = ""
        // 回执能力探测结果只在「本次连接/这台赤道仪」内有效，不能跨会话残留：
        // 否则某台赤道仪被判为静默执行(mode=2)后，换一台会回执的赤道仪仍走 mode==2 分支
        // 死等 ms+2500ms、不再按回执校正，链路判断和脉冲节奏全按上一台设备的结论走。
        // stop() 是所有导星/校准会话的统一出口（startGuiding/startCalibration/手动停止/
        // onDestroy 都会调），在这里清零即可覆盖断线重连与换赤道仪场景。
        pulseAckMode = 0
        setState(GuideState.IDLE)
    }

    /**
     * 把参数页里的星点侦测设置搬进检测器/跟踪器。
     * 对应 PHD2 参数页「星点跟踪」那几项：Search region / Max stars / Use multi-star /
     * Min HFD / Max HFD / Min SNR（guider_multistar.h 的配置字段）。
     */
    private fun syncDetectorParams() {
        detector.minSnr = prefs.minStarSnr
        detector.minHfd = prefs.minStarHfd
        detector.maxHfd = prefs.maxStarHfd
        tracker.searchRegion = prefs.searchRegionPx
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
            // 主星在 tracker 里只存 snr/hfd/mass，饱和标记还在这一帧的检出结果里，
            // 取离主星位置最近的那颗读 saturated
            primarySaturated = if (p == null) false
            else stars.minByOrNull { hypot(it.x - p.x, it.y - p.y) }?.saturated ?: false,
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
    fun msPerPxText(): String = "RA %.1f ms/px   DEC %.1f ms/px".format(msPerPxRa(), msPerPxDec())

    private fun setState(s: GuideState) {
        state = s
        onState(s)
    }

    // ------------------------------------------------------------------ 校准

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
    private suspend fun calibrateNow(): Boolean {
        return try {
            setState(GuideState.CALIBRATING)
            refreshGuideRate()
            syncDetectorParams()
            calibStatus = "准备：先量一颗星"

                // PHD2 的校准模型（不是一次脉冲量一下，是反复打同一步长直到走够距离）：
                //   scope.cpp:1272-1291：dist < GetCalibrationDistance() 就继续打，最后 rate = dist /(步数×步长)
                //   calstep_dialog.h:76-77：DEFAULT_STEPS = 12、DEFAULT_DISTANCE = 25px
                //   scope.cpp:56：MAX_CALIBRATION_STEPS = 60（我们手机端限 20 步，超了就判失败，省时间）
                val pxPerSec = prefs.guideArcsecPerMs * 1000.0 / max(0.1, prefs.pixelScale)
                val stepMs = calStepMs()
                onMessage(
                    "校准开始：步长 %dms，目标累计 %.0fpx（约 %d 步）；当前速率 %.2fpx/s%s\n" +
                        "整段校准要反复量星，预计 1～2 分钟，别碰镜筒。"
                        .format(
                            stepMs, CAL_DISTANCE, CAL_STEPS, pxPerSec,
                            if (stepMs >= 2000) "（已顶到 2000ms 上限，步数会多）" else ""
                        )
                )

                val p0 = measureStar(null) ?: run {
                    onMessage(Msg.CAL_CANNOT_START + "（画面里没找到可用星点：调焦/曝光后再试）")
                    return false
                }

                // 校准时的赤纬：后面算赤纬补偿要用（mount.cpp:1398 的 cos(calDec)/cos(nowDec)）
                val calDec = runCatching { readDecDeg() }.getOrNull()
                onMessage(
                    if (calDec != null) "校准赤纬 %.1f°（补偿按 cos(校准时)/cos(当前) 换算）".format(calDec)
                    else "读不到当前赤纬（:GD 无应答）：赤纬补偿只能按 0° 近似，高赤纬会偏"
                )
                if (prefs.moveGearSelect >= 3) {
                    onMessage(
                        "提醒：手动档位现在是 ${prefs.moveGearText()}。OnStepX 的 :MG 用哪个速率取决于固件编译项 " +
                            "GUIDE_SEPARATE_PULSE_RATE：为 OFF 时脉冲会按这个档走，750ms 就能走几百角秒、星点直接飞出视野。" +
                            "校准前建议把「档位」调到 0.25× 或 1×"
                    )
                }

                // ---- 第 1 段：向西（scope.cpp:1274 「West step」）----
                val west = calibLeg('w', "西", p0, stepMs) ?: run {
                    onMessage(calibFail.ifEmpty { Msg.CAL_CANNOT_START })
                    return false
                }
                val p1 = west.end
                val vw = doubleArrayOf((p1.x - p0.x) / west.ms, (p1.y - p0.y) / west.ms)

                // ---- 第 2 段：向东打回起点（scope.cpp:1341 「East step」）----
                // PHD2 西段走完立刻进 GO_EAST，把西段的总时长原样反向打回去，回到校准起点；
                // 回来得不对（几乎没动或方向跟西的相反）就只给一条 advisory（scope.cpp:1370-1385）。
                val east = calibRecenter('e', "东（回位）", p1, west.ms, prefs.maxRaPulseMs) ?: run {
                    onMessage(calibFail.ifEmpty { Msg.CAL_CANNOT_START })
                    return false
                }
                val eastDist = hypot(east.x - p1.x, east.y - p1.y)
                if (eastDist < 0.25 * west.dist) {
                    onMessage(
                        "提醒：东向几乎没动（%.1fpx，西走了 %.1fpx）。照 PHD2 的说法，导星线/档位有问题时常常这样，"
                            .format(eastDist, west.dist) + "单轴（RA 只往一个方向推）会让导星精度变差"
                    )
                } else {
                    onMessage("东回位：星点从西端退回 %.1fpx（起点还差 %.1fpx）"
                        .format(eastDist, hypot(east.x - p0.x, east.y - p0.y)))
                }

                // ---- 第 2.5 段：清 Dec 回差（scope.cpp:1424-1536 的 CLEAR_BACKLASH）----
                // PHD2 在正式往北测速率之前，先往北短打几步把回差吃掉，等连续 3 次同向有效移动才开测；
                // 否则高回差赤道仪头几步都在「空走」，量出的北向速率偏小、DEC 导星永远欠补。
                val cleared = clearDecBacklash(east, stepMs, west.dist / max(1.0, west.ms)) ?: run {
                    onMessage(calibFail.ifEmpty { Msg.CAL_CANNOT_START })
                    return false
                }

                // ---- 第 3 段：向北（scope.cpp:1539 「North step」）----
                val north = calibLeg('n', "北", cleared, stepMs) ?: run {
                    onMessage(calibFail.ifEmpty { Msg.CAL_CANNOT_START })
                    return false
                }
                val p2 = north.end
                val vn = doubleArrayOf((p2.x - cleared.x) / north.ms, (p2.y - cleared.y) / north.ms)

                // ---- 第 4 段：向南打回起点（scope.cpp:1642 的 GO_SOUTH）----
                val south = calibRecenter('s', "南（回位）", p2, north.ms, prefs.maxDecPulseMs)
                val endStar: Star = if (south == null) {
                    onMessage("提醒：南向回位时星点跟丢了，不影响校准结果，导星会自己重新找星")
                    p2
                } else {
                    onMessage("南回位：星点离最初起点 %.1fpx"
                        .format(hypot(south.x - p0.x, south.y - p0.y)))
                    south
                }

                val wSteps = west.steps
                val nSteps = north.steps
                val wTotalMs = west.ms
                val nTotalMs = north.ms
                val lenW = west.dist
                val lenN = north.dist
                val theoryW = prefs.guideArcsecPerMs * wTotalMs / max(0.1, prefs.pixelScale)
                val theoryN = prefs.guideArcsecPerMs * nTotalMs / max(0.1, prefs.pixelScale)
                val theoryPx = (theoryW + theoryN) / 2.0
                onMessage(
                    "理论：西 %.1fpx / 北 %.1fpx（%.3f″/ms ÷ %.2f″/px），实测：西 %.1fpx（%d 步 / %dms）/ 北 %.1fpx（%d 步 / %dms）"
                        .format(
                            theoryW, theoryN, prefs.guideArcsecPerMs, prefs.pixelScale,
                            lenW, wSteps, wTotalMs.toInt(), lenN, nSteps, nTotalMs.toInt()
                        )
                )
                val ratio = ((lenW / max(0.1, theoryW)) + (lenN / max(0.1, theoryN))) / 2.0
                if (ratio < 0.7 || ratio > 1.4) {
                    onMessage("实测/理论 = %.2f，偏差偏大：核对导星档位、焦距和像元尺寸是否填对".format(ratio))
                }
                if (lenW < 2.0 || lenN < 2.0) {
                    onMessage(
                        if (lenW < 2.0) Msg.calRaFailed(lenW, CAL_DISTANCE, wSteps, CAL_MAX_STEPS)
                        else Msg.calDecFailed(lenN, CAL_DISTANCE, nSteps, CAL_MAX_STEPS)
                    )
                    return false
                }
                val lwCal = hypot(vw[0], vw[1])
                val lnCal = hypot(vn[0], vn[1])
                val sinAxis = abs(vw[0] * vn[1] - vw[1] * vn[0]) / max(1e-9, lwCal * lnCal)
                if (sinAxis < AXIS_ORTHO_MIN) {
                    onMessage(
                        "两条轴向量几乎共线（夹角 %.1f°）：校准失败，无法分离 RA/DEC。检查导星速率档位和是否两个方向都真的动了"
                            .format(Math.toDegrees(kotlin.math.asin(sinAxis.coerceIn(0.0, 1.0))))
                    )
                    return false
                }
                // PHD2 scope.cpp:912-921 SanityCheckCalibration：RA/Dec 轴偏离 90° 超过 12.5° 要给用户提示
                val axisAngleDeg = Math.toDegrees(kotlin.math.asin(sinAxis.coerceIn(0.0, 1.0)))
                if (abs(axisAngleDeg - 90.0) > CAL_ALERT_ORTHOGONALITY_TOLERANCE_DEG) {
                    onMessage(
                        "提醒（PHD2 SanityCheckCalibration）：RA/DEC 轴不正交——夹角 %.1f°，偏离 90° 达 %.1f°（容差 %.1f°）。" +
                            "导星轴角可疑、精度可能受影响：检查回差/导星档位/星点是否被拉偏"
                            .format(
                                axisAngleDeg, abs(axisAngleDeg - 90.0),
                                CAL_ALERT_ORTHOGONALITY_TOLERANCE_DEG
                            )
                    )
                }

                wVec = vw
                nVec = vn
                val ci = CalibrationInfo(
                    wDx = vw[0], wDy = vw[1],
                    nDx = vn[0], nDy = vn[1],
                    pulseMs = (wTotalMs / max(1, wSteps)).toInt(),
                    lenWpx = lenW,
                    lenNpx = lenN,
                    theoryPx = theoryPx,
                    atMs = System.currentTimeMillis(),
                    wSteps = wSteps,
                    nSteps = nSteps,
                    rateArcsecPerMs = prefs.guideArcsecPerMs,
                    calDecDeg = calDec ?: 0.0,
                    calDecKnown = calDec != null,
                )
                calibInfo = ci
                persistCalibration(ci)
                onMessage("校准已存盘：设备/导星速率不变的话，下次开机直接接着导星，不用再校")
                onMessage(
                    Msg.CAL_COMPLETE + "：W 轴 %.1fpx/%dms（%d 步），N 轴 %.1fpx/%dms（%d 步）"
                        .format(lenW, wTotalMs.toInt(), wSteps, lenN, nTotalMs.toInt(), nSteps)
                )
                // 四段走完星点基本已经回到起点，这里只收尾最后几像素的残差
                val back = recenterAfterCalib(p0, endStar, vw, vn)
                if (back != null) {
                    onMessage("回中完成：星点离锁定点 %.1fpx".format(hypot(back.x - p0.x, back.y - p0.y)))
                } else {
                    onMessage("回中失败：星点跟丢了，导星会自己重新找星")
                }
                // 校准时星点被推走了 25px，旧的登记（参考点 + 副星）已经失效，清掉让空闲检星重新选一次
                tracker.clear()
            true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            onMessage("校准中断：${e.message}")
            false
        } finally {
            calibStatus = ""
        }
    }

    /**
     * 单轴校准：反复打 [stepMs] 的脉冲，直到累计位移到 [targetPx] 或步数用满。
     * 返回 (最后一次量到的星、用了几步、累计位移 px)；失败返回 null，原因写在 [calibFail]。
     *
     * 丢星的行为照 PHD2 `guider.cpp:1333-1339`：**STATE_CALIBRATING 阶段星点丢了不算失败**，
     * PHD2 的 Debug 日志原话是 "Star lost during calibration... blundering on"，只把状态栏
     * 打一句 `star lost`，然后继续发脉冲，等星点回来接着量。之前这里一丢星就 `return null`
     * 直接中止整段校准，和 PHD2 不一致 —— 演示模式里星点刚被推开一点点就跳「校准中丢星」，
     * 就是这么来的。现在改成：连续丢几帧先等着继续量，只有一直找不回来才判失败
     * （失败文案用 scope.cpp:1276/1550 那两条 "star did not move enough"）。
     */
    private data class CalibLeg(val end: Star, val steps: Int, val ms: Double, val dist: Double)

    /**
     * 清 Dec 回差（PHD2 scope.cpp:1424-1536 的 CLEAR_BACKLASH）。
     * 正式往北测速率之前先往北短打：每步位移 ≥ 0.6×校准步长预期位移算「有效」，
     * 连续 3 次有效且累计距离没倒退，说明回差已吃掉、齿轮真正咬合。
     * 上限 max(8, 60000/步长) 次（PHD2 BL_MAX_CLEARING_TIME = 60s）或累计 25px 先到；
     * 用满上限但累计已走 ≥3px（BL_MIN_CLEARING_DISTANCE）照 PHD2 继续，否则判失败。
     */
    private suspend fun clearDecBacklash(start: Star, stepMs: Int, raRatePxPerMs: Double): Star? {
        calibFail = ""
        val expected = (raRatePxPerMs * stepMs * 0.6).coerceAtLeast(0.3)
        val maxPulses = max(8, BL_MAX_CLEARING_TIME_MS / stepMs.coerceAtLeast(50))
        var cur = start
        var prev = start
        var cumDist = 0.0
        var lastCum = 0.0
        var accepted = 0
        var attempts = 0
        var lost = 0
        calibStatus = "清 Dec 回差：北向 %dms/步，连续 3 次同向 ≥%.1fpx 才算咬合（最多 %d 次）"
            .format(stepMs, expected, maxPulses)
        onMessage(calibStatus)
        while (accepted < 3) {
            if (attempts >= maxPulses || cumDist >= CAL_DISTANCE) {
                if (cumDist >= BL_MIN_CLEARING_DISTANCE) {
                    onMessage(
                        "清回差用满 %d 步但累计已走 %.1fpx（≥%.1fpx）：照 PHD2 用当前位置继续往北校准"
                            .format(attempts, cumDist, BL_MIN_CLEARING_DISTANCE)
                    )
                    return cur
                }
                calibFail = "清 Dec 回差失败：星点几乎没动（累计 %.1fpx < %.1fpx），检查回差/齿轮啮合/导星档位"
                    .format(cumDist, BL_MIN_CLEARING_DISTANCE)
                calibStatus = calibFail
                return null
            }
            if (!pulsePaused('n', stepMs, "（清回差）")) {
                calibFail = "清 Dec 回差失败：赤道仪对脉冲没有应答（北向），检查串口/USB 线"
                calibStatus = calibFail
                return null
            }
            attempts++
            val next = measureStarRobust(cur, 3)
            if (next == null) {
                lost++
                calibStatus = "清回差中丢星（第 %d 次），继续发脉冲重新搜索…".format(lost)
                onMessage(calibStatus)
                if (lost >= 4) {
                    calibFail = Msg.starLostInCalib("北(清回差)")
                    calibStatus = calibFail
                    return null
                }
                delay(max(300, prefs.exposureMs.toLong()))
                continue
            }
            lost = 0
            val stepDist = hypot(next.x - prev.x, next.y - prev.y)
            cumDist = hypot(next.x - start.x, next.y - start.y)
            // PHD2：本步走够预期且（刚开始 或 累计距离还在增加）才计一次有效；方向反了重置
            if (stepDist >= expected) {
                if (accepted == 0 || cumDist > lastCum) accepted++ else accepted = 0
            } else if (cumDist < lastCum) {
                accepted = 0
            }
            lastCum = cumDist
            prev = next
            cur = next
            calibStatus = "清回差：第 %d 步走 %.1fpx（预期 ≥%.1fpx），有效 %d/3，累计 %.1fpx"
                .format(attempts, stepDist, expected, accepted, cumDist)
            onMessage(calibStatus)
        }
        onMessage("清回差完成：%d 步后连续 3 次同向有效（累计 %.1fpx）".format(attempts, cumDist))
        return cur
    }

    /**
     * 按 PHD2 时序发一段脉冲：暂停出帧 → 发脉冲 → 等它走完 + 机械稳定 → 恢复出帧。
     * 这样随后 [measureStar] 拿到的一定是「脉冲结束后才开始曝光」的新帧，不会量到脉冲拖影。
     */
    private suspend fun pulsePaused(
        dir: Char, ms: Int, tag: String = "", settleMs: Int = prefs.settleMs
    ): Boolean {
        if (ms <= 0) return true
        FrameHub.pausePublishing()
        return try {
            val t0 = System.currentTimeMillis()
            val ok = pulseCmd(dir, ms, tag)
            val remain = ms.toLong() - (System.currentTimeMillis() - t0)
            if (remain > 0) delay(remain)
            if (ok && settleMs > 0) delay(settleMs.coerceIn(0, 2000).toLong())
            ok
        } finally {
            FrameHub.resumePublishing()
        }
    }

    private suspend fun calibLeg(
        dir: Char, name: String, start: Star, stepMs0: Int = calStepMs(),
        targetPx: Double = CAL_DISTANCE
    ): CalibLeg? {
        calibFail = ""
        var cur = start
        var last = start
        var steps = 0
        var stepMs = stepMs0
        var totalMs = 0.0
        var dist = 0.0
        var lostStreak = 0
        calibStatus = "%s校准：第 1 步，施加 %dms 脉冲，等待星点移动".format(name, stepMs)
        onMessage(calibStatus)
        while (steps < CAL_MAX_STEPS) {
            if (dist >= targetPx) break
            // 自适应步长：量了几步之后按「实测 px/ms」反算剩下的步数还差多少步长。
            // PHD2 是固定步长硬打（scope.cpp:1274 最多 60 步就报 "star did not move enough"）；
            // 手机端要是一路 750ms 打满 60 步就是 45 秒以上的空转，所以这里按实测速率放大步长，
            // 上限还是 2000ms（脉冲超时也跟着放大，见 pulseCmd）。
            if (steps >= 3 && dist > 0.5 && totalMs > 0.0) {
                val pxPerMs = dist / totalMs
                val remain = CAL_MAX_STEPS - steps
                if (pxPerMs > 1e-7 && remain > 0) {
                    val need = ((targetPx - dist) / remain / pxPerMs).toInt()
                    if (need > stepMs) {
                        stepMs = need.coerceIn(stepMs, 2000)
                        calibStatus = "%s校准：实测 %.3fpx/ms，步长加到 %dms 好走完剩下的 %.1fpx"
                            .format(name, pxPerMs, stepMs, targetPx - dist)
                        onMessage(calibStatus)
                    }
                }
            }
            val acked = pulsePaused(dir, stepMs, "（$name 校准）")
            if (!acked) {
                calibFail = "校准失败：赤道仪对脉冲没有应答（%s 轴），检查串口/USB 线".format(name)
                calibStatus = calibFail
                return null
            }
            totalMs += stepMs
            calibStatus = "%s校准：第 %d 步打完（%dms），等星点稳定，正在量…".format(name, steps + 1, stepMs)
            val next = measureStarRobust(cur, 3)
            if (next == null) {
                // 和 PHD2 一样：校准中丢一帧不是失败，继续发脉冲重新搜索（status 只打一句 star lost）
                lostStreak++
                steps++                       // 也吃掉一步，避免永远循环
                // totalMs 已在上面 pulseCmd 之后累加过（第 787 行）：这一针的时间已经计进去了。
                // 这里若再加一次，累计时长会翻倍，px/ms 被算小、后续导星脉冲被算大 → 过冲。
                calibStatus = "校准中丢星（%s）：第 %d 次，继续发脉冲重新搜索".format(name, lostStreak)
                onMessage(calibStatus)
                if (lostStreak >= 4) {
                    calibFail = Msg.starLostInCalib(name)
                    calibStatus = calibFail
                    return null
                }
                delay(max(300, prefs.exposureMs.toLong()))
                continue
            }
            lostStreak = 0
            last = next
            dist = hypot(next.x - start.x, next.y - start.y)
            steps++
            cur = next
            // 和 PHD2 状态栏同一口径（scope.cpp:1283/1557 的 "West step %3d, dist=%4.1f"）：
            // 位移还不到 1px 说明脉冲还在吃回差 —— 就是 PHD2 的「清除回差」阶段
            calibStatus = when {
                dist >= targetPx -> "%s校准：第 %d 步走够 %.1fpx，转下一段".format(name, steps, dist)
                dist < 1.0 && steps <= 4 -> "%s校准：第 %d 步——可能还在吃回差（星点几乎没动，累计 %.1fpx）"
                    .format(name, steps, dist)
                else -> "%s校准：第 %d 步 · 累计 %.1fpx / %.0fpx".format(name, steps, dist, targetPx)
            }
            onMessage(calibStatus)
        }
        if (dist < targetPx) {
            // 步数用满仍未达标：PHD2 也是判失败（scope.cpp:1276 / 1558 的 "star did not move enough"）
            calibFail = if (dir == 'w') Msg.calRaFailed(dist, targetPx, steps, CAL_MAX_STEPS)
            else Msg.calDecFailed(dist, targetPx, steps, CAL_MAX_STEPS)
            calibStatus = calibFail
            return null
        }
        return CalibLeg(last, steps, totalMs, dist)
    }

    /**
     * 反向回位（PHD2 的 GO_EAST / GO_SOUTH 段）：按上一段的**总时长**原样反向打回去，
     * 每一针不超过「限长」，分批发完，最后量一次星点位置。
     * 回不来（星点丢了）返回 null，调用方按 PHD2 的做法只提示、不中止校准。
     */
    private suspend fun calibRecenter(
        dir: Char, name: String, from: Star, totalMs: Double, axisMaxPulseMs: Int = prefs.maxRaPulseMs
    ): Star? {
        var cur = from
        var remain = totalMs
        var guard = 0
        // 回位脉冲同样受该轴限长约束（PHD2：recenterDuration ≤ 该轴 maxDuration）
        val chunkMax = axisMaxPulseMs.coerceAtLeast(50).toDouble()
        calibStatus = "%s：反向打 %.0fms 回去".format(name, totalMs)
        onMessage(calibStatus)
        while (remain >= 20.0 && guard < 64) {
            val chunk = min(remain, chunkMax).toInt()
            if (!pulsePaused(dir, chunk, "（$name）")) return null
            remain -= chunk
            guard++
            cur = measureStarRobust(cur, 2) ?: return null
            calibStatus = "%s：已回 %.0f / %.0fms".format(name, totalMs - remain, totalMs)
            onMessage(calibStatus)
        }
        return cur
    }

    /**
     * 校准回中：用刚量出来的两轴向量（px/ms）反解出把星点从 [start] 拉回 [target] 需要的
     * 西/北脉冲毫秒数，打出去再量一次，最多 3 轮。对应 PHD2 的 fast recenter。
     */
    private suspend fun recenterAfterCalib(
        target: Star, start: Star, vw: DoubleArray, vn: DoubleArray
    ): Star? {
        var cur = start
        repeat(3) {
            val dx = target.x - cur.x
            val dy = target.y - cur.y
            val dist = hypot(dx, dy)
            if (dist < 3.0) return cur
            calibStatus = "回中：星点偏离锁定点 %.1fpx，正在打反向脉冲拉回去…".format(dist)
            onMessage(calibStatus)
            val det = vw[0] * vn[1] - vn[0] * vw[1]
            if (abs(det) < 1e-9) return cur
            val wMs = (dx * vn[1] - dy * vn[0]) / det      // >0 表示要往西打
            val nMs = (vw[0] * dy - vw[1] * dx) / det      // >0 表示要往北打
            // 两轴各用各的限长（之前共用一个 max，maxDec 比 maxRa 小时 DEC 会被打超）
            val maxW = prefs.maxRaPulseMs.coerceAtLeast(50).toDouble()
            val maxN = prefs.maxDecPulseMs.coerceAtLeast(50).toDouble()
            val wClamped = wMs.coerceIn(-maxW, maxW)
            val nClamped = nMs.coerceIn(-maxN, maxN)
            if (abs(wClamped) >= 20.0) {
                pulsePaused(if (wClamped > 0) 'w' else 'e', abs(wClamped).toInt(), "(回中)")
            }
            if (abs(nClamped) >= 20.0) {
                pulsePaused(if (nClamped > 0) 'n' else 's', abs(nClamped).toInt(), "(回中)")
            }
            cur = measureStarRobust(cur, 2) ?: return null
        }
        return cur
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
    private suspend fun pulseCmd(dir: Char, ms: Int, tag: String = ""): Boolean {
        if (ms <= 0) return true
        val command = OnStepCmd.pulseGuide(dir, ms)
        if (pulseAckMode == 2) {
            // 已知这台不回 :MG：只写出命令、不等回执（fire 不期待应答），
            // 脉冲时长由 pulsePaused 按 ms 等待，不再白等 ms+2500ms 超时再加一次 :GU 探活
            val wrote = client.fire(command)
            if (!wrote) onMessage("脉冲 $command${tag} 写不出去：链路可能断了（查蓝牙/串口线）")
            return wrote
        }
        // 导星脉冲绝不能重发：:MG 即使回执丢了，脉冲通常也已经执行。
        // 重发会让星点朝同一方向多走一针（校准时直接让 px/ms 翻倍 → 全程过冲）。
        // 超时后只做「链路探活」来判断是固件静默还是真断链。
        try {
            client.cmd(command, ms.toLong() + 2500L)
            pulseAckMode = 1
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // 回执没等到：不重发脉冲，改用状态查询判断链路
        }
        return if (linkAlive()) {
            pulseAckMode = 2
            onMessage(
                "赤道仪不回 $command 的回执（这一步固件是静默执行，Guide.command.cpp 里小写 :Mg 就写 Returns: Nothing）：" +
                    "按已发出处理，是否真的走了看画面位移"
            )
            true
        } else {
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
     * 所以这里优先用「参数 → 校准步长」里填的值；填 0 才退回按导星速率自动反算，
     * 保持 12 步刚好凑够 25px（CheckCalibrationDuration 的思路）。
     */
    private fun calStepMs(): Int {
        val manual = prefs.calDurationMs
        if (manual in 100..4000) return manual
        val pxPerSec = prefs.guideArcsecPerMs * 1000.0 / max(0.1, prefs.pixelScale)
        return if (pxPerSec > 0.05) {
            (CAL_DISTANCE / (CAL_STEPS * pxPerSec) * 1000.0).toInt().coerceIn(150, 2000)
        } else CAL_PULSE_MS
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
            ci.wDx, ci.wDy, ci.nDx, ci.nDy, ci.pulseMs, ci.lenWpx, ci.lenNpx,
            ci.theoryPx, ci.atMs, ci.wSteps, ci.nSteps, ci.rateArcsecPerMs,
            ci.calDecDeg, if (ci.calDecKnown) 1 else 0
        ).joinToString(",")
        prefs.calibrationRecord = rec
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
            val d = f.drop(1).map { it.toDouble() }
            wVec = doubleArrayOf(d[0], d[1])
            nVec = doubleArrayOf(d[2], d[3])
            val calDec = d.getOrNull(12) ?: 0.0
            val calDecKnown = (d.getOrNull(13) ?: 0.0) > 0.5
            if (!calDecKnown) {
                onMessage("这份校准是老版本存的，没记校准时赤纬：赤纬补偿按 0° 近似（高赤纬建议重校一次）")
            }
            calibInfo = CalibrationInfo(
                wDx = d[0], wDy = d[1], nDx = d[2], nDy = d[3],
                pulseMs = d[4].toInt(), lenWpx = d[5], lenNpx = d[6], theoryPx = d[7],
                atMs = d[8].toLong(), wSteps = d[9].toInt(), nSteps = d[10].toInt(),
                rateArcsecPerMs = d[11],
                calDecDeg = calDec, calDecKnown = calDecKnown,
            )
            true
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
        val s = raw.trim().replace('*', ':')
        if (s.isEmpty()) return null
        val sign = if (s.startsWith("-")) -1.0 else 1.0
        val parts = s.removePrefix("+").removePrefix("-").split(':')
        val d = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val m = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val sec = parts.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        return sign * (d + m / 60.0 + sec / 3600.0)
    }

    /** 子午线侧（OnStep `:Gm#`：'T'/'W'），用来发现中天翻转 */
    private suspend fun readPierSide(): Char? {
        val raw = runCatching { client.safeCmd(OnStepCmd.PIER_SIDE) }.getOrNull() ?: return null
        return raw.trim().firstOrNull()
    }

    // ------------------------------------------------------------------ 导星

    fun startGuiding() {
        stop()
        job = scope.launch(Dispatchers.Default) {
            try {
                FrameHub.consumerActive = true
                setState(GuideState.ACQUIRING)

                // PHD2 的做法（guider.cpp Guider::StartGuiding → if (!IsCalibrated()) Calibrate()）：
                // 没校准就先自动校准，校完不停，直接接着导星。界面上不再有单独的校准按钮。
                if (!calibrated) {
                    onMessage("还没有校准数据：先自动校准（西→北各走 %.0fpx），校完接着导星，不用再点一次".format(CAL_DISTANCE))
                    if (!calibrateNow()) return@launch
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
                            prefs.pixelScale, prefs.focalMm, prefs.pixelUm, prefs.binning,
                            prefs.pulseRateText(), prefs.guideArcsecPerMs
                        )
                )

                val (frame0, stars0) = grabStars() ?: run {
                    onMessage(Msg.GUIDE_CANNOT_START)
                    setState(GuideState.ERROR); return@launch
                }
                if (stars0.isEmpty()) {
                    onMessage(
                        Msg.CAL_CANNOT_START + "（本帧一颗星都没检出：门槛 SNR≥%.0f、HFD %.1f–%.1f，先调焦/加曝光）"
                            .format(prefs.minStarSnr, prefs.minStarHfd, prefs.maxStarHfd)
                    )
                    setState(GuideState.ERROR); return@launch
                }

                // 选主星 + 登记副星（PHD2 AutoSelect / AutoFind）
                // 参考点（refX/refY）必须是「星点自己的位置」：PHD2 选星后锁定点就落在星上。
                // 之前拿画面中心当参考点，导星第一帧就把星点朝画面中心拽，偏几十像素时会被限长夹满，
                // 表现为「一点开始导星，画面猛跳一下」。
                val userLock = userLockPx?.takeIf {
                    System.currentTimeMillis() - userLockAt < LOCK_TTL_MS
                }
                val lockStart = userLock ?: doubleArrayOf(frame0.width / 2.0, frame0.height / 2.0)
                val picked = tracker.register(stars0, lockStart[0], lockStart[1], frame0.width, frame0.height) ?: run {
                    onMessage(Msg.AUTOSELECT_FAILED)
                    setState(GuideState.ERROR); return@launch
                }
                if (userLock != null) {
                    // 用户/服务器显式指定过锁定点：保持这个点，把星点往那儿带
                    tracker.stars.first().apply { refX = userLock[0]; refY = userLock[1] }
                } else {
                    tracker.stars.first().apply { refX = picked.x; refY = picked.y }
                }
                lockPx = doubleArrayOf(picked.x, picked.y)
                onStars(stars0, picked)
                publishMonitor(stars0, frame0.seq, null)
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
                var lostFrames = 0
                var noFrameCount = 0
                var camCheckMs = 0L
                var camWarnMs = 0L

                // ---- 赤纬补偿 / 中天翻转 / Goto 监视的初值 ----
                var decDeg = runCatching { readDecDeg() }.getOrNull() ?: 0.0
                var decFactor = 1.0
                var decInverted = false
                var pierSide = runCatching { readPierSide() }.getOrNull()
                var slowCheckMs = System.currentTimeMillis()
                var outputWarned = !prefs.guideOutput
                var massWarnMs = 0L
                if (decDeg != 0.0) {
                    val calDec0 = calibInfo?.calDecDeg ?: 0.0
                    val ratio0 = runCatching {
                        kotlin.math.cos(Math.toRadians(calDec0)) / kotlin.math.cos(Math.toRadians(decDeg))
                    }.getOrNull() ?: 1.0
                    onMessage(
                        "赤纬 %.1f°（校准 %.1f°）：赤纬补偿 %s%s；RA 脉冲系数 ×%.2f；子午线侧 %s"
                            .format(
                                decDeg, calDec0,
                                if (prefs.decCompensation) "开" else "关",
                                if (abs(decDeg) > DEC_COMP_LIMIT_DEG)
                                    "（超过 %.0f° 不做补偿，scope.cpp:68）".format(DEC_COMP_LIMIT_DEG)
                                else "",
                                if (prefs.decCompensation && abs(decDeg) <= DEC_COMP_LIMIT_DEG) ratio0 else 1.0,
                                pierSide?.toString() ?: "未知"
                            )
                    )
                }

                setState(GuideState.GUIDING)
                var lastSeq = frame0.seq
                // 等帧的超时按曝光时长走：曝光 3～5s 时固定 2.5s 会每帧都误报「相机没有新帧」
                val frameWaitMs = max(2500L, prefs.exposureMs.toLong() + 1200L)
                var pulseFail = 0

                while (isActive) {
                    val frame = awaitFrame(lastSeq, frameWaitMs)
                    if (frame == null) {
                        noFrameCount++
                        onMessage(
                            if (noFrameCount <= 1) Msg.CAMERA_NO_FRAMES
                            else "相机仍然没有新帧（已等 %d 次）：检查 USB 线/相机是否被系统收走".format(noFrameCount)
                        )
                        delay(500)
                        continue
                    }
                    lastSeq = frame.seq
                    noFrameCount = 0

                    val stars = detectGuide(frame)
                    val res = tracker.track(stars)

                    // ---- 丢星处理（PHD2 guider.cpp:1340-1359 的 STATE_GUIDING 丢星分支）----
                    if (!res.primaryFound) {
                        lostFrames++
                        if (lostFrames == 1) {
                            setState(GuideState.STAR_LOST)
                            onMessage(lossReason(stars, frame.width, frame.height))
                        }
                        // 每 3 帧用更宽的窗口回捕一次（手机端补的，PHD2 只等不追）
                        if (lostFrames % 3 == 0) {
                            if (lostFrames == 3) onMessage(Msg.RECOVERING)
                            val re = tracker.reacquire(stars, 120.0)
                            if (re != null) {
                                lockPx = doubleArrayOf(re.x, re.y)
                                tracker.primary?.let {
                                    it.refX = re.x
                                    it.refY = re.y
                                }
                                lostFrames = 0
                                setState(GuideState.GUIDING)
                                onMessage(Msg.reacquired(re.snr, re.hfd))
                                publishMonitor(stars, frame.seq, null)
                                onStars(stars, re)
                                continue
                            }
                        }
                        publishMonitor(stars, frame.seq, res)
                        onStars(stars, null)
                        // lostStopFrames = 0 → 一直等（PHD2 就是只提示不停，scope.cpp 的 Star::LOST 分支）
                        val stopAt = prefs.lostStopFrames
                        if (stopAt > 0 && lostFrames >= stopAt) {
                            onMessage(
                                "连续 %d 帧找不到主星（约 %d 秒），已停止导星：检查云量、露水、赤道仪是否被撞"
                                    .format(lostFrames, lostFrames * prefs.exposureMs / 1000)
                            )
                            setState(GuideState.STAR_LOST)
                            return@launch
                        }
                        delay(max(150, prefs.exposureMs.toLong()))
                        continue
                    }

                    if (lostFrames > 0) {
                        lostFrames = 0
                        setState(GuideState.GUIDING)
                        onMessage("已重新锁定主星，继续导星")
                    }

                    // PHD2 MassChecker：云/露水/遮挡导致星点质量突变时，这一帧直接丢弃
                    // （等同 PHD2 的 STAR_MASSCHANGE 丢帧：不动参考点、不出修正，下一帧继续量）
                    if (res.massRejected) {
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

                    val p = tracker.primary
                    val matched = Star(
                        p?.x ?: 0.0, p?.y ?: 0.0, p?.snr ?: 0.0, 0,
                        p?.hfd ?: 0.0, p?.mass ?: 0.0,
                    )
                    onStars(stars, matched)
                    publishMonitor(stars, frame.seq, res)

                    // 多星合并后的相机偏移（相对锁定点）
                    val ex = res.offsetX
                    val ey = res.offsetY
                    val errArc = hypot(ex, ey) * prefs.pixelScale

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
                    var raOut = algRa.result(corr[0], matched.snr)
                    var decOut = algDec.result(corr[1], matched.snr)

                    // Dec 导星方向过滤（PHD2 DEC_NORTH / DEC_SOUTH 只允许一个方向）
                    val mode = decMode()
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
                    if (prefs.decCompensation && abs(decDeg) <= DEC_COMP_LIMIT_DEG) {
                        val calDec = calibInfo?.calDecDeg ?: 0.0
                        val cosNow = kotlin.math.cos(Math.toRadians(decDeg))
                        val cosCal = kotlin.math.cos(Math.toRadians(calDec))
                        decFactor = if (cosNow > 0.2 && cosCal > 0.2)
                            (cosCal / cosNow).coerceIn(0.4, 2.5) else 1.0
                    } else decFactor = 1.0
                    val raMs = clampPulse(
                        raOut * msPerPxRa() * decFactor,
                        prefs.maxRaPulseMs.toDouble(), true
                    )
                    var decMs = clampPulse(decOut * msPerPxDec(), prefs.maxDecPulseMs.toDouble(), false)
                    // 中天翻转后赤纬方向反着走（PHD2「中天自动翻转后反向输出赤纬」）
                    if (decInverted) decMs = -decMs

                    val raMsInt = raMs.toInt()
                    val decMsInt = decMs.toInt()

                    if (!prefs.guideOutput) {
                        // 「启用导星输出」关掉：只算误差、不出脉冲（台架测/纯监控）
                        if (!outputWarned) {
                            outputWarned = true
                            onMessage("导星输出已关闭：只计算误差，不向赤道仪发脉冲（参数页可打开）")
                        }
                    } else if (raMsInt == 0 && decMsInt == 0) {
                        pulseFail = 0
                    } else {
                        // PHD2 的曝光/脉冲时序：一帧量完 → 出脉冲 → 下一帧曝光，脉冲绝不在曝光进行中打。
                        // 先暂停发布新帧（相机照常收帧，但不更新 latest/seq），脉冲走完并等机械稳定后再恢复；
                        // 恢复后重新取基准序号，下一帧一定是在脉冲结束后才开始曝光的新帧。
                        var ackOk = true
                        val settling = prefs.settleMs.coerceIn(0, 1000).toLong()
                        FrameHub.pausePublishing()
                        try {
                            val tPulse = System.currentTimeMillis()
                            if (raMsInt != 0) {
                                val dir = if (raMsInt > 0) 'w' else 'e'
                                if (!pulseCmd(dir, abs(raMsInt))) ackOk = false
                            }
                            if (decMsInt != 0) {
                                val dirNow = if (decMsInt > 0) 1 else -1
                                var extra = 0
                                if (lastDirDec != 0 && dirNow != lastDirDec && prefs.decBacklashMs > 0) {
                                    extra = prefs.decBacklashMs
                                }
                                val dir = if (decMsInt > 0) 'n' else 's'
                                val ok = pulseCmd(dir, abs(decMsInt) + extra)
                                if (ok) {
                                    // PHD2 GuideBacklashCompensation：只有赤道仪确认接受的脉冲才更新「上次方向」，
                                    // 脉冲失败/链路断了不能把方向记成已换向（否则下次反向会漏补回差）
                                    lastDirDec = dirNow
                                } else {
                                    ackOk = false
                                }
                            }
                            // RA/DEC 脉冲是并发执行的：等最长的那个走完，再等机械稳定，才恢复出帧
                            val pulseRun = max(abs(raMsInt), abs(decMsInt)).toLong()
                            val remain = pulseRun - (System.currentTimeMillis() - tPulse)
                            if (remain > 0) delay(remain)
                            if (ackOk && settling > 0) delay(settling)
                        } finally {
                            FrameHub.resumePublishing()
                        }
                        // 丢弃暂停期间可能过时的帧序号：下一帧必须是恢复发布之后的新帧
                        lastSeq = FrameHub.latest?.seq ?: frame.seq
                        // 赤道仪连续不回脉冲 = 链路断了（USB 掉了/赤道仪断电）：继续空转只会越导越偏，
                        // PHD2 在这种情况下状态栏也会报 "PulseGuide command to mount has failed"
                        if (ackOk) {
                            pulseFail = 0
                        } else {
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

                    lastErrArcsec = errArc
                    updateRms(errArc)

                    onSample(
                        GuideSample(
                            System.currentTimeMillis(),
                            ex, ey, raMsInt, decMsInt, matched.snr,
                            errArc, lastRmsArcsec, corr[0], corr[1],
                        )
                    )

                    // PHD2 周期：脉冲（含稳定期）之后才开始下一帧曝光，所以恢复出帧后整整等 exposureMs
                    delay(max(150, prefs.exposureMs.toLong()))

                    // 相机体检：到帧率跟不跟得上导星节奏（每 10 秒看一次，报警 30 秒最多一次）
                    val nowCheck = System.currentTimeMillis()
                    if (nowCheck - camCheckMs > 10_000) {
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

                    // ---- 每 20s 看一次赤纬、子午线侧和 Goto 状态（PHD2 的翻转反向 + Goto 自动停）----
                    val nowSlow = System.currentTimeMillis()
                    if (nowSlow - slowCheckMs > 20_000) {
                        slowCheckMs = nowSlow
                        if (prefs.decCompensation) {
                            runCatching { readDecDeg() }.getOrNull()?.let { decDeg = it }
                        }
                        val side = runCatching { readPierSide() }.getOrNull()
                        if (side != null) {
                            if (pierSide != null && side != pierSide && prefs.reverseDecAfterFlip) {
                                decInverted = !decInverted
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
                        if (prefs.stopOnGoto && !client.demoMode) {
                            val status = runCatching { client.safeCmd(OnStepCmd.STATUS) }.getOrNull()
                            val st = status?.let { OnStepCmd.parseStatus(it) }
                            if (st != null && st.slewing) {
                                onMessage("赤道仪在 Goto/回转（:GU 报 slewing）：按 PHD2 的同名选项自动停止导星")
                                setState(GuideState.IDLE)
                                return@launch
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // 用户点「停止」= 取消协程，这不是错误：不能报「出错」，也不能把状态盖成 ERROR
                if (e is kotlinx.coroutines.CancellationException) throw e
                onMessage("导星停止：${e.message}")
                setState(GuideState.ERROR)
            } finally {
                FrameHub.resumePublishing()
                FrameHub.consumerActive = false
            }
        }
    }

    // ------------------------------------------------------------------ 导星助手

    /**
     * 导星助手：照 PHD2 Guide Assistant 的思路做三件事——
     *   1. 不打扰地盯住同一颗星，记录若干帧的漂移（线性拟合出 RA/DEC 每分钟漂移量）；
     *   2. 去掉漂移后的残差就是「抖动 RMS」，它是 minMove 该设多大的依据；
     *   3. 往北打一次、再往南打两次，比较第一次往南动了多少，差出来的量就是 Dec 空程。
     * 最后给一套建议参数，用户确认后可以直接写进 Prefs。
     */
    fun startAssistant(durationSec: Int, onFinish: (AssistantReport?) -> Unit) {
        stop()
        val seconds = durationSec.coerceIn(15, 600)
        job = scope.launch(Dispatchers.Default) {
            try {
                FrameHub.consumerActive = true
                assistantRemainingSec = seconds
                setState(GuideState.ASSISTANT)
                refreshGuideRate()
                syncDetectorParams()
                onMessage("导星助手：锁定星点，接下来 ${seconds}s 不导星，只记录漂移")

                val p0 = measureStar(null) ?: run {
                    onMessage("没有找到星点，助手无法测量")
                    setState(GuideState.ERROR); onFinish(null); return@launch
                }
                onMessage("锁定星点 SNR %.1f，开始计时".format(p0.snr))

                var expected: Star = p0
                var lastSeq = FrameHub.latest?.seq ?: 0L
                val t0 = System.currentTimeMillis()
                val ts = ArrayList<Double>()
                val dxs = ArrayList<Double>()
                val dys = ArrayList<Double>()
                var snrSum = 0.0
                var snrN = 0

                // 等帧超时按曝光时长走（和 startGuiding 一致）：曝光 3～5s 时固定 2500ms
                // 会每帧都误报「相机没有新帧」，导致采样数远低于实际。
                val assistantFrameWaitMs = max(2500L, prefs.exposureMs.toLong() + 1200L)
                while (System.currentTimeMillis() - t0 < seconds * 1000L && isActive) {
                    assistantRemainingSec = ((seconds * 1000L - (System.currentTimeMillis() - t0)) / 1000L)
                        .toInt().coerceIn(0, seconds)
                    val frame = awaitFrame(lastSeq, assistantFrameWaitMs)
                    if (frame == null) { delay(300); continue }
                    lastSeq = frame.seq
                    val stars = detector.detect(frame, 12, 0, 0, -1, -1, prefs.detectBin)
                    if (stars.isEmpty()) { delay(max(150, prefs.exposureMs.toLong())); continue }
                    val matched = nearest(stars, expected, 60.0)
                        ?: nearest(stars, expected, 150.0)
                    if (matched == null) {
                        delay(200)
                        continue
                    }
                    expected = matched
                    onStars(stars, matched)

                    ts.add((System.currentTimeMillis() - t0) / 1000.0)
                    dxs.add(matched.x - p0.x)
                    dys.add(matched.y - p0.y)
                    snrSum += matched.snr
                    snrN++

                    val elapsed = (System.currentTimeMillis() - t0) / 1000
                    if (ts.size % 10 == 0) onMessage("测量中 ${elapsed}s / ${seconds}s，已采 ${ts.size} 帧")
                    delay(max(120, prefs.exposureMs.toLong()))
                }

                if (ts.size < 8) {
                    onMessage("采样太少（${ts.size} 帧），检查曝光/对焦后重试")
                    setState(GuideState.ERROR); onFinish(null); return@launch
                }

                // 线性拟合：dx = a*t + b
                val (slopeX, intX) = fitSlope(ts, dxs)
                val (slopeY, intY) = fitSlope(ts, dys)
                val raDriftPxPerMin = slopeX * 60.0
                val decDriftPxPerMin = slopeY * 60.0

                var rr = 0.0
                var rd = 0.0
                for (i in ts.indices) {
                    val ex = dxs[i] - (slopeX * ts[i] + intX)
                    val ey = dys[i] - (slopeY * ts[i] + intY)
                    rr += ex * ex
                    rd += ey * ey
                }
                val raRms = sqrt(rr / ts.size)
                val decRms = sqrt(rd / ts.size)
                val meanSnr = if (snrN > 0) snrSum / snrN else 0.0

                // Dec 空程：照 PHD2 BacklashTool 流程（清回差 → 北向固定脉冲列 → 南向同数量脉冲）
                onMessage("开始测 Dec 空程（PHD2 BacklashTool：先清回差，再北/南等量脉冲对比）")
                val back = measureBacklash(expected, slopeX, slopeY)
                val backlashPx = back?.first ?: 0.0
                val backlashMs = back?.second ?: 0

                val raMinMove = round2((raRms * 2.0).coerceIn(0.1, 1.0))
                val decMinMove = round2((decRms * 2.0).coerceIn(0.1, 1.0))
                val raAggr = if (abs(raDriftPxPerMin) > 1.0) 0.85 else 0.70
                val decAggr = if (backlashMs > 800) 0.80 else 1.00

                val rep = AssistantReport(
                    durationSec = seconds,
                    samples = ts.size,
                    raDriftPxPerMin = raDriftPxPerMin,
                    decDriftPxPerMin = decDriftPxPerMin,
                    raRmsPx = raRms,
                    decRmsPx = decRms,
                    meanSnr = meanSnr,
                    backlashMs = backlashMs,
                    backlashPx = backlashPx,
                    raMinMove = raMinMove,
                    decMinMove = decMinMove,
                    raAggr = raAggr,
                    decAggr = decAggr,
                    pixelScale = prefs.pixelScale,
                )

                onMessage(
                    "助手完成：RA 漂移 %+.2f″/min，DEC %+.2f″/min，抖动 RMS %.2fpx，Dec 空程 %dms"
                        .format(rep.raDriftArcMin, rep.decDriftArcMin, rep.totalRmsPx, backlashMs)
                )
                // 助手最后测空程也把星点挪走了，旧登记同样作废
                tracker.clear()
                setState(GuideState.IDLE)
                onFinish(rep)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onMessage("助手中断：${e.message}")
                setState(GuideState.ERROR)
                onFinish(null)
            } finally {
                assistantRemainingSec = 0
                FrameHub.resumePublishing()
                FrameHub.consumerActive = false
            }
        }
    }

    /**
     * PHD2 BacklashTool（backlash_comp.cpp）流程测 Dec 空程，返回 (空程 px, 空程 ms)；失败返回 null。
     *
     * 旧实现北/南①/南②三段都朝「相对本段起点 ≥8px」走，北和南①位移都≈8px，差值恒为 0，
     * 属于实锤 bug。现在照 PHD2：
     *   1. 清回差：往北打固定短脉冲，直到连续 3 次同向移动 ≥4px（或累计 >40px 也放行）；
     *   2. 往北连打固定脉冲（≥500ms、累计至少 8s），记录每步位移求中位数与实测北向速率；
     *   3. 往南打同样数量脉冲，找连续 2 步有效南移，按「到位步数×期望位移 − 实际南移」算空程；
     *   4. 把星点按实测速率推回起始位置附近。
     *
     * [driftXPxPerSec]/[driftYPxPerSec] 是助手漂移拟合的相机 X/Y 漂移速度，会投影到北向扣漂移。
     */
    private suspend fun measureBacklash(
        start: Star,
        driftXPxPerSec: Double,
        driftYPxPerSec: Double,
    ): Pair<Double, Int>? {
        // 北向单位向量：有校准用 nVec（北向脉冲在相机里的像素位移方向）；
        // 没校准时在清回差过程中用第一次足够大的位移方向反推（助手仍不强制先校准）。
        var unit: DoubleArray? = nVec?.let {
            val len = hypot(it[0], it[1])
            if (len > 1e-9) doubleArrayOf(it[0] / len, it[1] / len) else null
        }
        fun project(s: Star): Double {
            val u = unit ?: return 0.0
            return (s.x - start.x) * u[0] + (s.y - start.y) * u[1]
        }

        var cur = start
        var lastPulseFailed = false
        suspend fun pulseMeasure(dir: Char, ms: Int, tag: String): Star? {
            if (!pulsePaused(dir, ms, tag)) {
                lastPulseFailed = true
                return null
            }
            lastPulseFailed = false
            val s = measureStarRobust(cur, 3)
            if (s != null) cur = s
            return s
        }
        fun failMsg(where: String): Pair<Double, Int>? {
            onMessage(
                if (lastPulseFailed)
                    "测空程：$where 时赤道仪对脉冲没有应答（链路/供电？），空程按 0 处理"
                else
                    "测空程：$where 时星点跟丢了，空程按 0 处理（把星点放画面中心、检查对焦后重试）"
            )
            return null
        }

        // 清回差脉冲：目标单步约 5px（PHD2 4px×1.25），未校准用名义 ms/px 换算；
        // 低档位/粗像元时 5px 可能要 2s+，上限放到 2400ms（仍低于默认 maxDecPulseMs 2500）
        val msPerPx = msPerPxDec()
        val clearMs = (5.0 * msPerPx).toInt().coerceIn(100, 2400)
        // 单步预期位移不足 5px（被上限截断或速率极慢）时，阈值跟着按 0.8 缩放，避免永远达不到 4px
        val clearExpectedPx = clearMs / max(1e-9, msPerPx)
        val clearThreshold = min(
            BacklashConst.EXPECTED_DISTANCE_PX,
            max(0.5, clearExpectedPx * 0.8)
        )
        onMessage("测 Dec 空程：清回差（北向每步 %dms，预期单步 %.1fpx，阈值 %.1fpx）"
            .format(clearMs, clearExpectedPx, clearThreshold))

        val measured = ArrayList<Star>()
        measured.add(start)
        var clearAttempts = 0
        var cleared = false
        val clearStart = System.currentTimeMillis()
        while (clearAttempts < BacklashConst.MAX_CLEARING_STEPS) {
            if (System.currentTimeMillis() - clearStart > BacklashConst.CLEAR_TIMEOUT_MS) break
            val next = pulseMeasure('n', clearMs, "（清回差）") ?: return failMsg("清回差")
            clearAttempts++
            measured.add(next)
            if (unit == null) {
                val prev = measured[measured.size - 2]
                val dx = next.x - prev.x
                val dy = next.y - prev.y
                val len = hypot(dx, dy)
                if (len >= 0.8) unit = doubleArrayOf(dx / len, dy / len)
            }
            if (unit != null) {
                // PHD2 CLEAR_NORTH：按每步投影位移数连续同向有效步（≥4px），反向清零
                val proj = measured.map { project(it) }
                var acc = 0
                var lastDelta = 0.0
                for (i in 1 until proj.size) {
                    val d = proj[i] - proj[i - 1]
                    if (abs(d) >= clearThreshold) {
                        if (acc == 0 || lastDelta * d > 0) {
                            acc++
                            lastDelta = d
                        } else {
                            acc = 0
                        }
                    }
                }
                val cum = abs(proj.last())
                if (acc >= BacklashConst.MIN_COUNT || cum > BacklashConst.EXEMPTION_DISTANCE_PX) {
                    cleared = true
                    onMessage("清回差完成：%d 步，累计 %.1fpx，北向已咬合".format(clearAttempts, cum))
                    break
                }
            }
            if (clearAttempts % 10 == 0) {
                onMessage("清回差中：已打 %d 步（北向累计位移还不足以确认咬合）".format(clearAttempts))
            }
        }
        if (!cleared) {
            onMessage(
                "清回差未完成（打了 %d 步还没连续 %d 次 ≥%.1fpx 的同向移动）：空程按 0 处理，检查回差/导星档位"
                    .format(clearAttempts, BacklashConst.MIN_COUNT, clearThreshold)
            )
            return null
        }
        val u = unit ?: return null
        val driftN = driftXPxPerSec * u[0] + driftYPxPerSec * u[1]

        // 北/南测试脉冲宽度：PHD2 max(NORTH_PULSE_SIZE=500, 校准步长)
        val testMs = max(BacklashConst.NORTH_PULSE_MS, calStepMs()).coerceIn(200, 2000)
        val clearedMs = clearAttempts * clearMs.toDouble()
        val northCount = max(
            ceil(BacklashConst.MAX_NORTH_MS.toDouble() / testMs).toInt(),
            ceil(clearedMs * 1.5 / testMs).toInt(),
        ).coerceAtLeast(3)
        onMessage("测空程：往北 $northCount 步 × ${testMs}ms，再往南同样 $northCount 步")

        val northMoves = ArrayList<Double>()
        var prevPos = project(cur)
        var i = 0
        while (i < northCount) {
            val next = pulseMeasure('n', testMs, "（北向测试）") ?: return failMsg("北向测试")
            val p = project(next)
            northMoves.add(p - prevPos)
            prevPos = p
            i++
            if (i % 5 == 0) onMessage("北向测试 $i/$northCount（每步中位数 %.2fpx）".format(medianOf(northMoves)))
        }

        val southPositions = ArrayList<Double>()
        southPositions.add(prevPos)
        i = 0
        while (i < northCount) {
            val next = pulseMeasure('s', testMs, "（南向测试）") ?: return failMsg("南向测试")
            southPositions.add(project(next))
            i++
            if (i % 5 == 0) onMessage("南向测试 $i/$northCount")
        }

        val res = computeBacklashFromTraces(northMoves, southPositions, testMs, driftN)
        onMessage(
            "空程结果：%.2fpx ≈ %dms（北向每步中位数 %.2fpx，%s）".format(
                res.backlashPx, res.backlashMs, medianOf(northMoves),
                if (res.valid) "测量有效" else res.note
            )
        )
        if (res.note.isNotEmpty() && res.valid) onMessage("空程提醒：${res.note}")

        // 回位：测试结束时星点在起点北侧约「空程」处，按实测北向速率往南推回去
        if (res.northRatePxPerMs > 1e-5) {
            try {
                var guard = 0
                while (guard < 8) {
                    val off = project(cur)
                    if (abs(off) <= 2.0) break
                    val ms = (abs(off) / res.northRatePxPerMs).toInt()
                        .coerceIn(20, min(prefs.maxDecPulseMs, 1500))
                    val dir = if (off > 0) 's' else 'n'
                    if (!pulsePaused(dir, ms, "(回位)")) break
                    val next = measureStarRobust(cur, 2) ?: break
                    cur = next
                    guard++
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        if (!res.valid) return null
        return res.backlashPx to res.backlashMs
    }

    /** 最小二乘拟合 y = a*x + b */
    private fun fitSlope(xs: List<Double>, ys: List<Double>): Pair<Double, Double> {
        val n = xs.size
        if (n < 2) return 0.0 to 0.0
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (i in 0 until n) {
            sx += xs[i]; sy += ys[i]
            sxx += xs[i] * xs[i]
            sxy += xs[i] * ys[i]
        }
        val den = n * sxx - sx * sx
        if (abs(den) < 1e-9) return 0.0 to (sy / n)
        val a = (n * sxy - sx * sy) / den
        val b = (sy - a * sx) / n
        return a to b
    }

    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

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

    fun arcsecPerPixel(): Double = prefs.pixelScale

    // ------------------------------------------------------------------ 工具

    private suspend fun awaitFrame(afterSeq: Long, timeoutMs: Long): FrameHub.Frame? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = FrameHub.latest
            if (f != null && f.seq > afterSeq) return f
            delay(60)
        }
        return null
    }

    /** 取一帧 + 检出星点列表（自动选星、登记副星要用完整列表） */
    private suspend fun grabStars(timeoutMs: Long = 3000): Pair<FrameHub.Frame, List<Star>>? {
        FrameHub.consumerActive = true
        val baseSeq = FrameHub.latest?.seq ?: 0L
        val frame = awaitFrame(baseSeq, timeoutMs) ?: return null
        val stars = detector.detect(frame, 12, 0, 0, -1, -1, prefs.detectBin)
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
        if (detectJob?.isActive == true) return
        detectJob = scope.launch(Dispatchers.Default) {
            val frame = FrameHub.latest
            if (frame == null) {
                onDone?.invoke(null)
                return@launch
            }
            syncDetectorParams()
            val stars = detector.detect(frame, 12, 0, 0, -1, -1, prefs.detectBin)
            rememberStars(stars, frame.width, frame.height)
            if (tracker.stars.isEmpty() && stars.isNotEmpty()) {
                val lock = lockPx ?: doubleArrayOf(frame.width / 2.0, frame.height / 2.0)
                tracker.register(stars, lock[0], lock[1], frame.width, frame.height)
            } else if (tracker.stars.isNotEmpty()) {
                tracker.track(stars)
            }
            publishMonitor(stars, frame.seq, null)
            onStars(stars, tracker.primary?.let { Star(it.x, it.y, it.snr, 0, it.hfd, it.mass) })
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
        if (state == GuideState.GUIDING || state == GuideState.ACQUIRING ||
            state == GuideState.CALIBRATING || state == GuideState.ASSISTANT
        ) {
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

        val cur = lastStars ?: emptyList()
        val near = cur.minByOrNull { hypot(it.x - cx, it.y - cy) }
            ?.takeIf { hypot(it.x - cx, it.y - cy) <= TAP_SNAP_PX }
        val snapD = near?.let { hypot(it.x - cx, it.y - cy) } ?: 0.0
        if (near != null) {
            userLockPx = doubleArrayOf(near.x, near.y)
            userLockAt = System.currentTimeMillis()
            lockPx = doubleArrayOf(near.x, near.y)
            lockIsManual = false
            tracker.clear()
            onStars(cur, near)
            onMessage(Msg.selected(near.x, near.y) + " 点中偏差 %.1fpx".format(snapD))
            return true
        }

        // 附近没有检出的星：也接受，锁定点就放在用户点的位置
        userLockPx = doubleArrayOf(cx, cy)
        userLockAt = System.currentTimeMillis()
        lockPx = doubleArrayOf(cx, cy)
        lockIsManual = true
        tracker.clear()
        onStars(cur, Star(cx, cy, 0.0, 0))
        onMessage("锁定点已放到 (%.1f, %.1f)：这一带没有检出星点，正在实测…".format(cx, cy))

        scope.launch(Dispatchers.Default) {
            val st = detector.measureAt(frame, cx, cy, prefs.detectBin)
            if (st == null) {
                onMessage("这一带几乎只有背景噪声：锁定点保留，但起导后大概会报丢星，换颗亮一点的星更稳")
                return@launch
            }
            // SNR 现在是原始 ADU 口径（和 PHD2 一致），2.0 这个门槛太松了；用 star.cpp:368 的 LOW_SNR=3.0
            if (st.snr < 3.0) {
                onMessage("这一带信号很弱（SNR %.1f，HFD %.1f）：锁定点保留，建议换一颗更亮的星".format(st.snr, st.hfd))
                return@launch
            }
            // 点歪了几像素：把锁定点挪到实测质心上
            if (hypot(st.x - cx, st.y - cy) <= TAP_SNAP_PX * 1.5) {
                userLockPx = doubleArrayOf(st.x, st.y)
                lockPx = doubleArrayOf(st.x, st.y)
            }
            lockIsManual = false
            onStars(lastStars ?: emptyList(), st)
            onMessage(
                "点选星点：SNR %.1f  HFD %.1f  Mass %.0f%s".format(
                    st.snr, st.hfd, st.mass, if (st.saturated) "（接近饱和）" else ""
                )
            )
        }
        return true
    }

    /** 清掉已登记的星（换目标星时用） */
    fun clearStars() {
        tracker.clear()
        monitor = null
        starLost = false
        lastStars = null
        // 相机断开/重连时也走这里：旧的显式锁定点一并作废，免得下次导星把星往老位置拽
        userLockPx = null
        userLockAt = 0L
        lockIsManual = false
    }

    /**
     * PHD2 的「自动选星」（AutoSelect → AutoFind）：检一帧，按三遍筛法挑主星，然后把锁定点设到它身上。
     *
     * 判据全照源码：
     *  - guider_multistar.cpp:445-513 AutoSelect：`newStar.AutoFind(...)` 挑星 → `SetLockPosition(m_primaryStar)`
     *    → 状态栏 `"Auto-selected star at (%.1f, %.1f)"`（:512）
     *  - star.cpp:1059-1096 AutoFind 三遍：
     *      ① 峰值 < 90% 饱和 且 SNR ≥ MinSNR 里最亮的那颗
     *      ② 不饱和 且 SNR ≥ MinSNR 里最亮
     *      ③ 干脆取最亮的（饱和/偏暗也认）
     *  - guider_multistar.cpp:460-466：还没校准时 `edgeAllowance = CalibrationTotDistance`，
     *    离边缘要留出校准位移的余量，否则一校准星就跑出视场。
     */
    fun autoSelectStar() {
        if (state == GuideState.GUIDING || state == GuideState.ACQUIRING ||
            state == GuideState.CALIBRATING || state == GuideState.ASSISTANT
        ) {
            onMessage("导星/校准中不能重新选星，先按「停止」")
            return
        }
        if (selectJob?.isActive == true) return
        selectJob = scope.launch(Dispatchers.Default) {
            val got = grabStars() ?: run {
                onMessage("取不到画面，无法自动选星（先确认相机出图）")
                return@launch
            }
            val (frame, stars) = got
            if (stars.isEmpty()) {
                onMessage(Msg.AUTOSEL_NO_STAR)
                return@launch
            }

            // 未校准时留够校准位移的边距（PHD2 的 CalibrationTotDistance 量级就是 20–30px）
            val edge = if (calibrated) 15.0 else 40.0
            val inField = stars.filter {
                it.x >= edge && it.y >= edge && it.x <= frame.width - edge && it.y <= frame.height - edge
            }
            if (inField.isEmpty()) {
                onMessage(Msg.autoselNearEdge(stars.size))
                return@launch
            }
            val cands = inField
            val minSnr = prefs.minStarSnr
            if (cands.none { it.snr >= minSnr }) {
                onMessage(Msg.autoselLowSnr(cands.size, minSnr))
                return@launch
            }
            val badHfd = cands.count { it.hfd < prefs.minStarHfd || it.hfd > prefs.maxStarHfd }
            val lowSnr = cands.count { it.snr < minSnr }
            val pass1 = cands.filter { !it.saturated && it.peak < NEAR_SAT_PEAK && it.snr >= minSnr }
            val pass2 = cands.filter { !it.saturated && it.snr >= minSnr }
            val pass = when {
                pass1.isNotEmpty() -> 1
                pass2.isNotEmpty() -> 2
                else -> 3
            }
            val chosen = (when (pass) {
                1 -> pass1.maxByOrNull { it.peak }
                2 -> pass2.maxByOrNull { it.peak }
                else -> cands.maxByOrNull { it.peak }
            }) ?: return@launch

            userLockPx = doubleArrayOf(chosen.x, chosen.y)
            userLockAt = System.currentTimeMillis()
            lockPx = doubleArrayOf(chosen.x, chosen.y)
            lockIsManual = false
            tracker.clear()          // 旧登记作废，下次空闲检星以新锁定点重新登记
            onStars(stars, chosen)
            onMessage(
                Msg.autoSelected(chosen.x, chosen.y) +
                    "（第 %d 遍，%s；门槛 SNR≥%.0f，HFD %s，离边缘 ≥%.0fpx，候选 %d 颗，其中 SNR 不够 %d 颗 / HFD 不合格 %d 颗）"
                        .format(
                            pass, chosen.brief(), minSnr,
                            "%.1f–%.1f".format(prefs.minStarHfd, prefs.maxStarHfd),
                            edge, cands.size, lowSnr, badHfd
                        )
            )
        }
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
        val m = max(40.0, prefs.searchRegionPx + 25.0)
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
    private fun detectGuide(frame: FrameHub.Frame): List<Star> {
        val bin = prefs.detectBin
        val roi = guideRoi(frame.width, frame.height) ?: return detector.detect(frame, 12, 0, 0, -1, -1, bin)
        val stars = detector.detect(frame, 12, roi[0], roi[1], roi[2], roi[3], bin)
        if (stars.isNotEmpty()) return stars
        return detector.detect(frame, 12, 0, 0, -1, -1, prefs.detectBin)
    }

    /** 取一帧、检星、按锁定位置（没有就按画面中心）挑一颗 */
    private suspend fun measureStar(near: Star?): Star? {
        FrameHub.consumerActive = true
        val baseSeq = FrameHub.latest?.seq ?: 0L
        val frame = awaitFrame(baseSeq, 3000) ?: return null
        // 这里故意扫全帧：校准时星要横着走 25px、点星时落点也没规律，窗口收益不大，
        // 而且全帧结果能同时刷新「最近一帧检出星」列表，供后面点击吸附用。
        val stars = detector.detect(frame, 12, 0, 0, -1, -1, prefs.detectBin)
        rememberStars(stars, frame.width, frame.height)
        if (stars.isEmpty()) return null
        onStars(stars, near)
        if (near != null) {
            // 必须找「刚才那颗」：半径逐级放宽（120 → 200 → 320），实在找不到就返回 null，
            // 绝不能退回到 stars.first()——那会去量另一颗星，校准位移直接算错。
            for (r in doubleArrayOf(120.0, 200.0, 320.0)) {
                nearest(stars, near, r)?.let { return it }
            }
            return null
        }
        val lock = lockPx
        val pick = if (lock != null) {
            stars.minByOrNull { hypot(it.x - lock[0], it.y - lock[1]) }
        } else {
            val cx = frame.width / 2.0
            val cy = frame.height / 2.0
            stars.minByOrNull { hypot(it.x - cx, it.y - cy) }
        }
        pick?.let { lockPx = doubleArrayOf(it.x, it.y) }
        return pick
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

    private fun nearest(stars: List<Star>, target: Star, radius: Double): Star? {        var best: Star? = null
        var bestD = radius
        for (s in stars) {
            val d = hypot(s.x - target.x, s.y - target.y)
            if (d < bestD) {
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
