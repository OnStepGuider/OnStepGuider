package com.beichen.guider.polar

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.polar.astap.AstapSolver
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.sky.SkyMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal class PolarCaptureFailure(message: String) : Exception(message)

/** 三点极轴测量、同点重拍与实时校正。运行期间只允许一个采样任务。 */
class PolarAlignController(
    private val client: OnStepClient,
    private val plateSolver: PlateSolver,
    private val scope: CoroutineScope,
    private val onState: (State) -> Unit,
    private val onLog: (String) -> Unit,
    /** 限位被触发时的全局告警回调（让 MainActivity 弹出全屏锁定窗） */
    private val onLimitTriggered: (String) -> Unit = {},
) {
    enum class Phase { IDLE, MEASURING, RESULT, CORRECTING, ERROR }

    data class State(
        val phase: Phase = Phase.IDLE,
        val step: Int = 0,
        val totalSteps: Int = 3,
        val message: String = "",
        val result: PolarAlignSolver.Result? = null,
        val liveError: PolarAlignSolver.Result? = null,
        val measuredPoints: List<PolarAlignSolver.SkyPoint> = emptyList(),
        /** IndigoObservatory移植：误差瞄准镜（1-2-5-10 阶梯） */
        val reticle: NinaCorrection.Reticle? = null,
        /** 修正视场靠近正东/正西（方位螺丝几乎不动，残差不可靠） */
        val nearEastWest: Boolean = false,
        /** 连续两次 ≤ 容差，自动完成 */
        val autoCompleted: Boolean = false,
        /** 连续估计不稳定（病态/无解） */
        val unstable: Boolean = false,
        /** IndigoObservatory校正几何：参考星 / 方位目标 / 总目标 / 高度目标 在画面上的投影 */
        val geometry: PolarCorrectionGeometry? = null,
        /** 暂停并等待用户确认移动或在当前点重拍。 */
        val action: Action? = null,
        val frameSeq: Long? = null,
    )

    /** IndigoObservatory采样会话：3 个测量槽 + 1 个实时预览槽，保留每点解析结果与失败原因 */
    val sampleSession = PolarSampleSession()

    var latitudeDeg: Double = 30.0
    var longitudeDeg: Double = 118.7
    var focalMm: Double = 400.0
    var pixelUm: Double = 3.75
    var bin: Int = 1
    var pointSpacingDeg: Double = 15.0
    var exposureMs: Int = 1000
    var gotoTimeoutMs: Long = 45_000
    /**
     * 外部帧提供器（主相机 PTP）：返回当前天区的一帧灰度图。
     * null 时退回默认 FrameHub（导星相机/演示模式）。由界面在选用主相机时注入。
     */
    var frameProvider: (suspend () -> com.beichen.guider.camera.FrameHub.Frame?)? = null
    /** 外部帧提供器的显示名（UI 展示用） */
    var frameProviderName: String = ""
    var cameraReady: (() -> Boolean)? = null
    var prepareGuideCamera: (suspend (Int) -> Unit)? = null
    var cameraFailureHint: String = "请检查相机连接和拍摄状态"

    // ---- IndigoObservatory / NINA TPPA 移植参数 ----
    /** 真极(true)/折射极(false)：true 以几何天极为参考，false 以折射抬升后的天极为参考 */
    var correctForRefraction: Boolean = true
    /** 大气折射参数（气压/温度/湿度/波长），默认标准大气 */
    var refractionParams: NinaAstro.RefractionParams = NinaAstro.RefractionParams.STANDARD
    /** 修正阶段容差（角分）；>0 时连续两次误差 ≤ 容差自动完成，0 = 手动一直刷新 */
    var toleranceArcMin: Double = 1.0

    /** 最近一次三点测定（供连续修正阶段作为前向模型种子） */
    private var ninaDetermination: NinaPolarMath.Determination? = null
    /** 连续误差估计的种子（跨帧沿用上一次结果） */
    private var seedAzDeg: Double = 0.0
    private var seedAltDeg: Double = 0.0
    /** 瞄准镜刻度跨帧保持，误差变小时不跳变 */
    private var reticleStepArcMin: Double = 0.0

    enum class Action { NEXT_POINT, RETRY }
    var manual = false
    var direction = SweepDirection.EAST
    var gear = 8
    var manualSite = false
    @Volatile var previewFrame: FrameHub.Frame? = null
        private set
    private val demo get() = plateSolver is DemoPlateSolver
    private val sweep = PolarSweep({ client.safeCmd(it, 1000) }, client::fire, log = onLog)
    private var job: Job? = null
    @Volatile private var permission: CompletableDeferred<Unit>? = null
    private val points = ArrayList<PolarAlignSolver.SkyPoint>()
    private val timedPoints = ArrayList<NinaPolarMath.SolvePoint>()
    private var lastFrameSeq: Long? = null
    private var lastEpoch = 0L
    private var lastResult: State? = null

    private fun runTask(block: suspend () -> Unit) {
        if (job?.isCompleted == false) return
        job = scope.launch(Dispatchers.Default) {
            try {
                block()
            } catch (e: CancellationException) {
                sampleSession.samples.value.forEachIndexed { index, slot ->
                    if (slot.phase in listOf(PolarSamplePhase.CAPTURING, PolarSamplePhase.SOLVING))
                        sampleSession.cancel(index)
                }
                emit(lastResult?.copy(phase = Phase.RESULT, message = "已停止刷新", geometry = null)
                    ?: State(message = "已停止测量"))
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "操作失败，请检查设备连接"
                onLog(message)
                emit(lastResult?.copy(phase = Phase.RESULT, geometry = null,
                    message = "校正暂停，显示上一次结果。$message") ?: State(Phase.ERROR, message = message))
            } finally {
                permission = null
            }
        }
    }

    fun advance() { permission?.complete(Unit) }

    private suspend fun prompt(i: Int, action: Action, message: String) {
        val pending = CompletableDeferred<Unit>()
        permission = pending
        emit(State(Phase.MEASURING, i, message = message, action = action))
        pending.await()
        permission = null
    }

    private suspend fun readSite() {
        if (manualSite || demo) return
        val lat = client.safeCmd(MountCmd.GET_LAT)?.let { MountCmd.parseDec(it.trimEnd('#')) }
        val west = client.safeCmd(MountCmd.GET_LON)?.let { MountCmd.parseDec(it.trimEnd('#')) }
        check(lat != null && lat in -90.0..90.0 && west != null && west in -360.0..360.0) {
            "未能读取站点，请检查赤道仪连接，或在手动采点中填写经纬度"
        }
        latitudeDeg = lat
        longitudeDeg = NinaAstro.normSignedDeg(-west)
    }

    private suspend fun enableTracking() {
        if (manual || demo) return
        check(client.isReady()) { "赤道仪未连接" }
        val raw = client.safeCmd(OnStepCmd.STATUS)
        val status = raw?.let { OnStepCmd.parseStatus(it) }
        check(status != null && status.mountType in listOf('E', 'K') && status.errorCode == 0 &&
            !status.parked && !status.slewing && !status.guideActive && 'p' in status.raw && 'h' !in status.raw) {
            "请检查架台状态，解除停泊并停止导星和回转"
        }
        client.safeCmd(MountCmd.RATE_SIDEREAL)
        client.safeCmd(MountCmd.TRACK_ENABLE)
        currentCoroutineContext().ensureActive()
        val updated = client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
        check(updated?.tracking == true && updated.trackingRate == OnStepCmd.TrackingRate.SIDEREAL) {
            "无法确认恒星速跟踪，请检查赤道仪"
        }
    }

    private var astap: AstapSolver? = null

    fun start(raDeg: Double, decDeg: Double, engine: AstapSolver? = null) = runTask {
        astap = engine.takeUnless { demo }
        lastResult = null
        ninaDetermination = null
        lastFrameSeq = null
        previewFrame = null
        points.clear()
        timedPoints.clear()
        sampleSession.clear()
        require(pointSpacingDeg in 5.0..40.0) { "间距无效，请设置 5° 至 40° 间距" }
        // 起点坐标只用于给解析器一个搜索初值：赤道仪未校准/归位时 :GR/:GD 会回报 +90° 占位值，
        // 不能当成真实指向。起点未知时（NaN 或贴近天极）首点走全天盲解，后续点用上一解+转轴角预测，
        // 和 NINA TPPA 一样由画面星图解析决定真实坐标。
        val startKnown = raDeg.isFinite() && decDeg.isFinite() && abs(decDeg) < 89.0
        val blindAll = !demo && (!startKnown || astap?.blindFirst == true)
        val startRa = if (startKnown) raDeg else 0.0
        val startDec = if (startKnown) decDeg else 0.0
        emit(State(Phase.MEASURING, message = "正在核对站点和跟踪状态…"))
        readSite()
        if (!demo && frameProvider == null) prepareGuideCamera?.invoke(exposureMs)
        currentCoroutineContext().ensureActive()
        if (!demo && frameProvider != null) {
            check(cameraReady?.invoke() != false) { "$frameProviderName 未就绪，$cameraFailureHint" }
        }
        enableTracking()
        val site = NinaAstro.Site(latitudeDeg, longitudeDeg)
        if (plateSolver is DemoPlateSolver) {
            plateSolver.latitudeDeg = latitudeDeg
            plateSolver.longitudeDeg = longitudeDeg
            plateSolver.startRaDeg = startRa
            plateSolver.startDecDeg = startDec
            plateSolver.epochMillis = System.currentTimeMillis()
            plateSolver.mode = DemoPlateSolver.Mode.MEASURE
        }
        onLog(astap?.label ?: plateSolver.displayName)
        if (blindAll) onLog("起点指向未知或不支持，首点将全天盲解（不依赖赤道仪当前读数）")
        onLog("站点 %.4f° / %.4f°，${direction.label}，间距 $pointSpacingDeg°".format(latitudeDeg, longitudeDeg))
        for (i in 0..2) {
            currentCoroutineContext().ensureActive()
            if (i > 0 && manual) {
                prompt(i, Action.NEXT_POINT,
                    "请锁定赤纬，沿赤经轴${direction.label}转 $pointSpacingDeg°，停稳后采集第 ${i + 1} 点。")
            } else if (i > 0 && !demo) {
                check(cameraReady?.invoke() ?: (frameProvider != null || FrameHub.isCameraFresh())) { "相机已停止出帧，取消转轴" }
                emit(State(Phase.MEASURING, i, message = "准备沿赤经轴${direction.label}移动…"))
                sweep.move(direction, pointSpacingDeg, gear, onStopping = {
                    emit(State(Phase.MEASURING, i, message = "正在确认赤经轴停止，停稳后采集第 ${i + 1} 点…"))
                }) { moved ->
                    emit(State(Phase.MEASURING, i, message = "赤经轴${direction.label} %.1f° / %.1f°".format(moved, pointSpacingDeg)))
                }
            }
            val hint = if (i > 0 && blindAll && !demo) {
                val previous = points.last()
                PolarAlignSolver.SkyPoint(direction.target(previous.raDeg, pointSpacingDeg), previous.decDeg)
            } else PolarAlignSolver.SkyPoint(direction.target(startRa, i * pointSpacingDeg), startDec)
            val blindNow = blindAll && i == 0
            val solved = measurePoint(i, hint, blindNow, blindAll)
            points.add(solved.center)
            timedPoints.add(NinaPolarMath.SolvePoint(solved.center.raDeg, solved.center.decDeg, lastEpoch))
            sampleSession.complete(i, solved, lastEpoch)
            emit(State(Phase.MEASURING, i + 1, message = "第 ${i + 1} 点解析成功"))
            // 解析器的置信度包含百分号，不能把诊断文本拼入格式串。
            onLog("第 %d 点  RA %.3f° Dec %.3f°  %s".format(i + 1, solved.center.raDeg, solved.center.decDeg, solved.note))
        }

        val refraction = if (demo) NinaAstro.RefractionParams.GEOMETRIC else refractionParams
        val det = checkNotNull(NinaPolarMath.determine(timedPoints, site, refraction, correctForRefraction)) {
            "三点过近或共线，请增大间距并重新测量"
        }
        ninaDetermination = det
        seedAzDeg = det.initial.azimuthErrorDeg
        seedAltDeg = det.initial.altitudeErrorDeg
        val reticle = NinaCorrection.Reticle.from(det.initial, latitudeDeg)
        reticleStepArcMin = reticle.stepArcMin
        val result = toLegacyResult(det.initial)
        val field = det.correctionFieldInfo(det.referenceFrame, site)
        val warning = when {
            det.initialErrorHuge -> "初始误差超过 10°，请先粗调极轴再重测"
            field.nearEastWest || field.altitudeDeg >= 89 -> "末点接近正东、正西或天顶，建议换天区重测"
            det.initialErrorLarge -> "初始误差超过 2°，建议先粗调再重测"
            else -> null
        }
        val state = State(Phase.RESULT, 3, message = warning ?: "三点测量完成",
            result = result, measuredPoints = points.toList(), reticle = reticle,
            nearEastWest = field.nearEastWest, unstable = field.altitudeDeg >= 89 || det.initialErrorHuge)
        lastResult = state
        emit(state)
        onLog("极轴总误差 %.2f′".format(result.totalErrorArcmin))
        warning?.let(onLog)
        if (!det.initialErrorHuge && !field.nearEastWest && field.altitudeDeg < 89) correct(det)
    }

    private suspend fun measurePoint(
        index: Int,
        hint: PolarAlignSolver.SkyPoint,
        blindNow: Boolean,
        blindFlow: Boolean,
    ): SolveResult {
        var attempts = 0
        while (true) {
            emit(State(Phase.MEASURING, index, message = "第 ${index + 1} 点，等待视场稳定…"))
            val position = when {
                demo -> hint
                manual -> {
                    delay(3000)
                    hint
                }
                else -> {
                    val position = sweep.settled()
                    // 盲解后架台坐标可能仍有较大偏差（未校准/回报 +90° 占位），后续从上一解和转轴角预测。
                    if (blindFlow) hint else position
                }
            }
            emit(State(Phase.MEASURING, index, message = "第 ${index+1} 点，曝光并解析（第 ${attempts + 1} 次）"))
            val result = solveFrame(position.raDeg, position.decDeg, index, blindNow)
            val previous = points.lastOrNull()
            val distance = if (previous != null && result != null)
                direction.distance(previous.raDeg, result.center.raDeg) else null
            val wrongDistance = distance != null && distance !in pointSpacingDeg * 0.65..pointSpacingDeg * 1.5
            if (result != null && !wrongDistance) {
                check(abs(result.center.decDeg) < 89.0) { "解析位置过于接近天极，请换天区" }
                return result
            }
            val slot = sampleSession.samples.value[index]
            val why = if (wrongDistance) "实测赤经位移 %.1f°，请核对方向和目标距离".format(distance)
                else slot.failure ?: "解析失败"
            if (wrongDistance) sampleSession.fail(index, PolarSamplePhase.SOLVING, why)
            onLog("第 ${index + 1} 点 · $why")
            attempts++
            if (attempts < 3 && !wrongDistance && slot.failedPhase == PolarSamplePhase.SOLVING) continue
            val advice = when {
                wrongDistance -> "保持赤纬不变，核对位置后再采点。"
                slot.failedPhase == PolarSamplePhase.CAPTURING -> ""
                else -> sampleSession.adviceFor(index).orEmpty()
            }
            val retry = if (index == 0) "重拍时请保持当前指向。" else "已保留前面的采点，重拍不会再次转轴。"
            prompt(index, Action.RETRY, "第 ${index + 1} 点 · $why\n$advice$retry")
            attempts = 0
        }
    }

    fun startCorrection() = runTask {
        correct(checkNotNull(ninaDetermination) { "请先完成三点测量" })
    }

    private suspend fun correct(det: NinaPolarMath.Determination) {
        if (plateSolver is DemoPlateSolver) {
            plateSolver.mode = DemoPlateSolver.Mode.CORRECT
            plateSolver.referenceFrame = det.referenceFrame
            plateSolver.initialAzErrDeg = det.initial.azimuthErrorDeg
            plateSolver.initialAltErrDeg = det.initial.altitudeErrorDeg
        }
        val gate = NinaCorrection.ToleranceGate(toleranceArcMin)
        val site = NinaAstro.Site(latitudeDeg, longitudeDeg)
        val preview = PolarSampleSession.PREVIEW_INDEX
        var hint = sampleSession.samples.value[preview].result?.center?.let {
            NinaPolarMath.SolvePoint(it.raDeg, it.decDeg, lastEpoch)
        } ?: det.referenceFrame
        var reference = sampleSession.samples.value[2].result?.referenceStar(null)
        val initial = checkNotNull(lastResult).copy(geometry = null)
        check(!initial.unstable && !det.initialErrorHuge && !initial.nearEastWest) { "请先换天区或粗调极轴并重测" }
        emit(initial.copy(phase = Phase.CORRECTING, message = "持续跟踪，只调整高度和方位螺丝"))
        while (currentCoroutineContext().isActive) {
            if (!manual && !demo) {
                val status = client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
                check(status?.tracking == true && !status.slewing && !status.parked && !status.guideActive &&
                    status.trackingRate == OnStepCmd.TrackingRate.SIDEREAL && status.errorCode == 0) {
                    "架台已停止跟踪或正在回转，实时校正中止"
                }
            }
            val solved = solveFrame(hint.raDeg, hint.decDeg, preview, blind = false)
            if (solved == null) {
                gate.reset()
                val slot = sampleSession.samples.value[preview]
                check(slot.failedPhase != PolarSamplePhase.CAPTURING) { slot.failure ?: "没有新曝光" }
                emit(checkNotNull(lastResult).copy(phase = Phase.CORRECTING, unstable = true, geometry = null,
                    message = "${slot.failure}，等待下一帧"))
                delay(1200)
                continue
            }
            sampleSession.complete(preview, solved, lastEpoch)
            val frame = NinaPolarMath.SolvePoint(solved.center.raDeg, solved.center.decDeg, lastEpoch)
            val estimate = NinaContinuousEstimator.estimate(det, frame, seedAzDeg, seedAltDeg, site)
            val field = det.correctionFieldInfo(frame, site)
            if (!estimate.success || field.nearEastWest || field.altitudeDeg >= 89.0) {
                gate.reset()
                emit(checkNotNull(lastResult).copy(phase = Phase.CORRECTING, unstable = true, geometry = null,
                    nearEastWest = field.nearEastWest, message = "当前视场估计不稳定，请远离正东、正西和天顶"))
                delay(1200)
                continue
            }
            hint = frame
            seedAzDeg = estimate.azimuthErrorDeg
            seedAltDeg = estimate.altitudeErrorDeg
            val residual = det.resultForResidual(seedAzDeg, seedAltDeg)
            val reticle = NinaCorrection.Reticle.from(residual, latitudeDeg, reticleStepArcMin)
            val live = toLegacyResult(residual)
            val done = gate.accept(residual.totalErrorArcMin)
            reference = solved.referenceStar(reference)
            val anchor = reference?.let { NinaAstro.Equatorial(it.raDeg, it.decDeg) }
            val geometry = solved.wcs?.let { correctionGeometry(det, residual, it, lastEpoch, site, anchor) }
            val state = State(if (done) Phase.RESULT else Phase.CORRECTING, 3,
                message = if (done) "连续两帧达标，已停止刷新" else "保持跟踪，只调高度和方位螺丝",
                result = initial.result, liveError = live, reticle = reticle, measuredPoints = points.toList(),
                autoCompleted = done, geometry = geometry, frameSeq = lastFrameSeq)
            lastResult = state.copy(autoCompleted = false)
            emit(state)
            if (done) break
            delay(800)
        }
    }

    /** 采样时只用选定的相机。完成时刻回推半个曝光周期，解析耗时不计入历元。 */
    private suspend fun solveFrame(ra: Double, dec: Double, index: Int, blind: Boolean = false): SolveResult? {
        sampleSession.beginCapturing(index)
        val provider = frameProvider
        val start = System.currentTimeMillis()
        val frame = when {
            demo -> FrameHub.Frame(ByteArray(0), 640, 480, start, start)
            provider != null -> try {
                provider()
            } catch (e: PolarCaptureFailure) {
                currentCoroutineContext().ensureActive()
                sampleSession.fail(index, PolarSamplePhase.CAPTURING, "$frameProviderName · ${e.message}")
                return null
            }
            else -> withTimeoutOrNull(2L * exposureMs + 6000) {
                var fresh: FrameHub.Frame?
                do {
                    delay(80)
                    fresh = FrameHub.latest
                } while (fresh == null || !PolarCapture.fresh(fresh, lastFrameSeq, start, exposureMs))
                fresh
            }
        }
        currentCoroutineContext().ensureActive()
        if (frame == null || !demo && (!PolarCapture.fresh(frame, lastFrameSeq, start, exposureMs) ||
                frame.width <= 0 || frame.height <= 0 || frame.data.size < frame.width.toLong() * frame.height)) {
            val cause = if (provider == null) "请检查连接与曝光设置" else cameraFailureHint
            sampleSession.fail(index, PolarSamplePhase.CAPTURING, "$frameProviderName 无新帧，$cause")
            return null
        }
        lastFrameSeq = frame.seq
        if (!demo) previewFrame = frame
        lastEpoch = (plateSolver as? DemoPlateSolver)?.epochMillis ?: (frame.timestampMs - exposureMs / 2L)
        sampleSession.beginSolving(index, lastEpoch)
        val native = astap
        val result = if (native != null) {
            if (index < 3) {
                val mode = if (index == 0 && native.blindFirst) "全天盲解" else "附近解析"
                emit(State(Phase.MEASURING, index, message = "第 ${index + 1} 点 · ${native.label} $mode…"))
            }
            native.solve(frame, focalMm, pixelUm, bin, ra, dec, index == 0, forceBlind = blind)
        } else withContext(Dispatchers.Default) {
            plateSolver.solve(frame.data, frame.width, frame.height, focalMm,
                pixelUm * frame.pixelScaleFactor, bin, ra, dec, blind)
        }
        currentCoroutineContext().ensureActive()
        if (result == null) {
            sampleSession.fail(index, PolarSamplePhase.SOLVING, native?.lastNote ?: (plateSolver as? CatalogPlateSolver)?.lastNote ?: "解析失败")
        }
        return result
    }

    /** 仅在用户单独选择天区时使用 Goto。三点采样从不走此路径。 */
    fun gotoAltAz(azDeg: Double, altDeg: Double) = runTask {
        require(!manual && azDeg.isFinite() && altDeg in 0.0..90.0) { "请检查天区坐标和移动模式" }
        lastResult = null
        ninaDetermination = null
        emit(State(Phase.MEASURING, message = "正在检查目标天区…"))
        readSite()
        enableTracking()
        val lst = SkyMath.localSiderealHours(System.currentTimeMillis(), longitudeDeg)
        val (ra, dec) = SkyMath.raDecFromAltAz(altDeg, azDeg, lst, latitudeDeg)
        check(ra.isFinite() && dec in -90.0..90.0) { "目标天区无效" }
        check(client.safeCmd(MountCmd.setTargetRa(ra / 15.0)) == "1" &&
            client.safeCmd(MountCmd.setTargetDec(dec)) == "1") { "赤道仪未接受目标坐标" }
        currentCoroutineContext().ensureActive()
        var moving = true
        try {
            val result = MountCmd.gotoResult(client.safeCmd(MountCmd.GOTO).orEmpty())
            if (result?.isLimit == true) onLimitTriggered("目标天区超出架台限位（$result）")
            check(result == MountCmd.GotoResult.STARTED) { "赤道仪拒绝 Goto 或未应答（$result），请检查限位" }
            emit(State(Phase.MEASURING, message = "正在前往所选天区…"))
            if (!demo) {
                val arrived = withTimeoutOrNull(gotoTimeoutMs) {
                    delay(500)
                    while (true) {
                        val status = client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
                        if (status != null && !status.slewing) break
                        delay(300)
                    }
                    sweep.settled()
                }
                check(arrived != null && PlateSolveMath.separationDeg(ra, dec, arrived.raDeg, arrived.decDeg) < 1.0) {
                    "未确认到达目标，已停止 Goto"
                }
            }
            moving = false
            emit(State(message = "已到达所选天区"))
        } finally {
            if (moving) withContext(NonCancellable) { client.fire(OnStepCmd.STOP_ALL) }
        }
    }

    /** 把IndigoObservatory/NINA 误差结果转换成 UI 既有的 PolarAlignSolver.Result 形态 */
    private fun toLegacyResult(r: NinaPolarMath.AlignmentResult): PolarAlignSolver.Result {
        // 拟合出的极轴：由「天极 + (高度误差, 方位误差)」得到观测地平位置，再转回赤道坐标
        val axisAlt = r.axisAltitudeDeg
        val axisAz = r.axisAzimuthDeg
        val site = NinaAstro.Site(latitudeDeg, longitudeDeg, 0.0)
        val eq = NinaAstro.topocentricToJ2000(
            axisAlt, NinaAstro.normDeg(axisAz), System.currentTimeMillis(), site, null,
        )
        val quality = (sampleSession.samples.value.take(3).mapNotNull { it.result?.confidence }.minOrNull() ?: 0.0)
            .coerceIn(0.0, 1.0)
        return PolarAlignSolver.Result(
            poleRaDeg = eq.raDeg, poleDecDeg = eq.decDeg,
            totalErrorArcmin = r.totalErrorArcMin,
            altitudeErrorArcmin = r.altitudeErrorArcMin,
            azimuthErrorArcmin = r.azimuthErrorArcMin,
            quality = quality,
            solverLabel = astap?.label ?: (plateSolver as? CatalogPlateSolver)?.catalogName,
        )
    }

    fun demoSetError(altArcmin: Double, azArcmin: Double) {
        if (plateSolver is DemoPlateSolver) {
            plateSolver.altErrorArcmin = altArcmin
            plateSolver.azErrorArcmin = azArcmin
        }
    }

    fun stop() {
        job?.cancel()
    }

    // onState 只写入线程安全的 StateFlow，同一任务不排队残留过期 UI 状态。
    private fun emit(state: State) = onState(state)
}

internal object PolarCapture {
    fun fresh(frame: FrameHub.Frame, previousSeq: Long?, settledAt: Long, exposureMs: Int) =
        frame.seq != previousSeq && frame.timestampMs - exposureMs >= settledAt
}
