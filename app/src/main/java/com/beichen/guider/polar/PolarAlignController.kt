package com.beichen.guider.polar

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.PolarStage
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

/** 三点极轴与链路自检统一等待单条指令回包，转轴、停轴和 GOTO 另有总时限。 */
internal suspend fun OnStepClient.polarCommand(command: String): String? =
    safeCmd(command, timeoutMs = 3_000L)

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
        val canJog: Boolean = false,
        val jogging: SweepDirection? = null,
        val frameSeq: Long? = null,
        val resumePlan: PolarResumePlan? = null,
        val declinationWarning: String? = null,
    )

    /** IndigoObservatory采样会话：3 个测量槽 + 1 个实时预览槽，保留每点解析结果与失败原因 */
    val sampleSession = PolarSampleSession()

    var latitudeDeg: Double = 30.0
    var longitudeDeg: Double = 118.7
    var focalMm: Double = 400.0
    var pixelUm: Double = 3.75
    var bin: Int = 1
    var pointSpacingDeg: Double = 15.0
    /** 对 UVC 表示停稳后等待下一次采样的时长，不是传感器的曝光时间。 */
    var exposureMs: Int = 1000
    var uvcGuide: Boolean = false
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
    var automaticRefresh = true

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
    private val sweep = PolarSweep(client::polarCommand, client::fire, log = onLog)
    private var measurement: PolarMeasurement? = null
    private var job: Job? = null
    private class Press(val direction: SweepDirection, val released: CompletableDeferred<Unit> = CompletableDeferred())
    private class Prompt(val canJog: Boolean, val input: CompletableDeferred<Press?> = CompletableDeferred())
    @Volatile private var permission: Prompt? = null
    @Volatile private var press: Press? = null
    private var manualAxis: PolarSweep? = null
    private val points = ArrayList<PolarAlignSolver.SkyPoint>()
    private val timedPoints = ArrayList<NinaPolarMath.SolvePoint>()
    private var lastFrameSeq: Long? = null
    private var lastEpoch = 0L
    private var lastResult: State? = null
    private var referenceStar: PlateSolveMath.RaDec? = null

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
                emit(lastResult?.copy(phase = Phase.RESULT, message = "已停止刷新")
                    ?: State(message = "已停止测量", resumePlan = measurement?.resumePlan(sampleSession.samples.value)))
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "操作失败，请检查设备连接"
                onLog(message)
                emit(lastResult?.copy(phase = Phase.RESULT, geometry = null,
                    message = "校正暂停，显示上一次结果。$message") ?: State(Phase.ERROR, message = message,
                    resumePlan = measurement?.resumePlan(sampleSession.samples.value)))
            } finally {
                permission = null
                manualAxis = null
                press = null
            }
        }
    }

    fun advance() { permission?.input?.complete(null) }

    fun beginJog(toward: SweepDirection) {
        val prompt = permission?.takeIf { it.canJog } ?: return
        if (press != null) return
        val request = Press(toward)
        press = request
        if (!prompt.input.complete(request)) press = null
    }

    fun endJog(toward: SweepDirection? = null) {
        press?.takeIf { toward == null || it.direction == toward }?.released?.complete(Unit)
    }

    private suspend fun prompt(i: Int, action: Action, message: String) {
        val run = measurement
        val axis = manualAxis?.takeIf { manual && action == Action.NEXT_POINT && i in 1..2 && run?.mountName != null }
        var text = message
        while (true) {
            val pending = Prompt(axis != null)
            permission = pending
            val state = State(Phase.MEASURING, i, message = text, action = action, canJog = axis != null)
            emit(state)
            val request = pending.input.await()
            permission = null
            if (request == null) return
            val moving = state.copy(jogging = request.direction)
            emit(moving)
            checkNotNull(axis).jog(request.direction, pointSpacingDeg, request.released, atBoundary = { ra ->
                val delta = checkNotNull(run).travelTo(i, ra, direction)
                text = "赤经轴${direction.label} %.2f° / %.1f°".format(delta, pointSpacingDeg)
                emit(moving.copy(message = text))
                if (request.direction == direction) delta >= pointSpacingDeg else delta <= 0.0
            }, onStopping = { emit(moving.copy(message = "正在确认赤经轴停稳…")) })
            press = null
        }
    }

    private suspend fun readSite() {
        if (manualSite || demo) return
        val lat = client.polarCommand(MountCmd.GET_LAT)?.let { MountCmd.parseDec(it.trimEnd('#')) }
        val west = client.polarCommand(MountCmd.GET_LON)?.let { MountCmd.parseDec(it.trimEnd('#')) }
        check(lat != null && lat in -90.0..90.0 && west != null && west in -360.0..360.0) {
            "未能读取站点，请检查赤道仪连接，或在手动采点中填写经纬度"
        }
        latitudeDeg = lat
        longitudeDeg = NinaAstro.normSignedDeg(-west)
    }

    private suspend fun enableTracking() {
        if (manual || demo) return
        check(client.isReady()) { "赤道仪未连接" }
        sweep.ensureTracking()
    }

    private var astap: AstapSolver? = null

    fun start(raDeg: Double, decDeg: Double, engine: AstapSolver? = null) = runTask {
        measurement = null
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
        if (!demo && frameProvider == null) {
            if (uvcGuide) {
                onLog("UVC · 停稳后等待 ${PolarExposure.secondsText(exposureMs * 1000f)} 秒取新帧，硬件快门不变")
            } else {
                prepareGuideCamera?.invoke(exposureMs)
            }
        }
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
        val mount = client.linkName.takeIf { !demo && (!manual || client.isReady()) }
        if (manual && !demo) onLog(if (mount != null) "手动采点 · 可按住方向键转动赤经轴，松手停轴" else "手动采点 · 未连接架台，用照片解算估计行程")
        val run = PolarMeasurement(PolarAlignSolver.SkyPoint(startRa, startDec), blindAll, site, mount)
        measurement = run
        measure(run, startIndex = 0, moveFirst = false)
    }

    fun discardMeasurement() {
        if (job?.isCompleted == false || measurement == null) return
        measurement = null
        sampleSession.clear()
        previewFrame = null
        emit(State())
    }

    fun resumeMeasurement() = runTask {
        val run = checkNotNull(measurement) { "请重新开始三点测量" }
        val plan = checkNotNull(run.resumePlan(sampleSession.samples.value)) { "位置未确认，请重新测量" }
        emit(State(Phase.MEASURING, plan.startIndex, message = "正在核对暂停时的设备、站点和指向…"))
        if (!demo) check(cameraReady?.invoke() ?: (frameProvider != null || FrameHub.isCameraFresh())) { "请先恢复原相机出帧" }
        if (run.mountName != null) {
            run.invalidatePosition()
            check(client.isReady() && client.linkName == run.mountName) { "架台连接已变化，请重新测量" }
            readSite()
            check(run.site == NinaAstro.Site(latitudeDeg, longitudeDeg)) { "站点已变化，请重新测量" }
            // 再次转动前先核对原位置。原位重拍时则复用该点曝光前的停稳检查。
            if (plan.moveFirst) run.verifyPosition(sweep.settled())
        }
        onLog("保留前 ${plan.startIndex} 点，继续第 ${plan.startIndex + 1} 点")
        measure(run, plan.startIndex, plan.moveFirst)
    }

    private suspend fun measure(run: PolarMeasurement, startIndex: Int, moveFirst: Boolean) {
        val site = run.site
        // 一轮转轴绑定同一条连接。即使同名设备重连，排队的继续移动也不能发给它。
        val mount = client.CommandSession()
        val axis = PolarSweep(
            read = { command ->
                try { mount.cmd(command, 3000L) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            },
            send = { command ->
                if (command.startsWith(":M")) {
                    check(cameraReady?.invoke() ?: (frameProvider != null || FrameHub.isCameraFresh())) {
                        "相机已停止出帧，取消转轴"
                    }
                }
                mount.write(command)
            },
            log = onLog,
        )
        manualAxis = axis.takeIf { manual && !demo && run.mountName != null }
        for (i in startIndex..2) {
            currentCoroutineContext().ensureActive()
            val moveNeeded = i > startIndex || moveFirst
            var move: PolarSweep.Move? = null
            if (moveNeeded && manual) {
                run.invalidatePosition()
                prompt(i, Action.NEXT_POINT,
                    "请锁定赤纬，沿赤经轴${direction.label}转 $pointSpacingDeg°，停稳后采集第 ${i + 1} 点。")
            } else if (moveNeeded && !demo) {
                check(cameraReady?.invoke() ?: (frameProvider != null || FrameHub.isCameraFresh())) { "相机已停止出帧，取消转轴" }
                run.invalidatePosition()
                check(client.isReady() && client.linkName == run.mountName) { "架台连接已变化，请重新测量" }
                emit(State(Phase.MEASURING, i, message = "准备沿赤经轴${direction.label}移动…"))
                var travel = 0.0
                val began = System.nanoTime()
                fun note(stage: PolarStage) = ConnectionDiagnostics.polarMotion(
                    i + 1, stage, pointSpacingDeg, travel, gear, (System.nanoTime() - began) / 1_000_000L)
                note(PolarStage.MOVE_START)
                try {
                    move = axis.move(direction, pointSpacingDeg, gear, onStopping = {
                        note(PolarStage.MOVE_STOP)
                        emit(State(Phase.MEASURING, i, message = "正在确认赤经轴停转和恒星跟踪…"))
                    }) { moved ->
                        travel = moved
                        emit(State(Phase.MEASURING, i, message = "赤经轴${direction.label} %.1f° / %.1f°".format(moved, pointSpacingDeg)))
                    }
                } catch (e: Exception) {
                    note(if (e is CancellationException) PolarStage.MOVE_CANCELLED else PolarStage.MOVE_FAILED)
                    throw e
                }
            }
            val hint = if (i > 0 && run.useSolvedHint && !demo) {
                val previous = points.last()
                PolarAlignSolver.SkyPoint(direction.target(previous.raDeg, pointSpacingDeg), previous.decDeg)
            } else PolarAlignSolver.SkyPoint(direction.target(run.start.raDeg, i * pointSpacingDeg), run.start.decDeg)
            val solved = measurePoint(i, hint, run, move, verifyResume = i > 0 && !moveNeeded)
            points.add(solved.center)
            timedPoints.add(NinaPolarMath.SolvePoint(solved.center.raDeg, solved.center.decDeg, lastEpoch))
            sampleSession.complete(i, solved, lastEpoch)
            emit(State(Phase.MEASURING, i + 1, message = "第 ${i + 1} 点解析成功"))
            // 解析器的置信度包含百分号，不能把诊断文本拼入格式串。
            onLog("第 %d 点  RA %.3f° Dec %.3f°  %s".format(i + 1, solved.center.raDeg, solved.center.decDeg, solved.note))
        }

        measurement = null
        val refraction = if (demo) NinaAstro.RefractionParams.GEOMETRIC else refractionParams
        run.inconsistentPoint(timedPoints)?.let { i ->
            recordPoint(i, PolarStage.GEOMETRY_REJECTED)
            error("第 $i、${i + 1} 点的星场角距超过架台行程，无法确定极轴。请核对赤纬锁紧情况和星场匹配后重测。")
        }
        val det = checkNotNull(NinaPolarMath.determine(
            timedPoints, site, refraction, correctForRefraction, mountDeclination = run.mountDeclination(),
        )) {
            recordPoint(2, PolarStage.GEOMETRY_REJECTED)
            "三点已解析，但视场重复、过近或接近共线，无法确定极轴。请检查相机是否返回新图，并换离转轴更远的天区重测。"
        }
        recordPoint(2, PolarStage.COMPLETE, declination = det.mountDeclination)
        ninaDetermination = det
        val third = checkNotNull(sampleSession.samples.value[2].result)
        referenceStar = third.referenceStar(null)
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
        val decWarning = det.mountDeclination?.warningText()
        decWarning?.let(onLog)
        val canCorrect = !det.initialErrorHuge && !field.nearEastWest && field.altitudeDeg < 89
        val geometry = if (canCorrect) overlay(third, det, det.initial, site) else null
        val state = State(Phase.RESULT, 3, message = warning ?: if (automaticRefresh) "三点测量完成" else "三点测量完成，调节后按「刷新一次」",
            declinationWarning = decWarning, frameSeq = lastFrameSeq, geometry = geometry,
            result = result, measuredPoints = points.toList(), reticle = reticle,
            nearEastWest = field.nearEastWest, unstable = field.altitudeDeg >= 89 || det.initialErrorHuge)
        lastResult = state
        emit(state)
        onLog("极轴总误差 %.2f′".format(result.totalErrorArcmin))
        warning?.let(onLog)
        if (automaticRefresh && canCorrect) correct(det)
    }

    private fun recordPoint(
        index: Int, stage: PolarStage, mountTravel: Double? = null, center: PolarAlignSolver.SkyPoint? = null,
        declination: NinaPolarMath.MountDeclination? = null,
    ) {
        if (demo || !ConnectionDiagnostics.active) return
        val previous = points.getOrNull(index - 1)
        val pair = previous != null && center != null
        ConnectionDiagnostics.polarPoint(index + 1, stage, manual, pointSpacingDeg, mountTravel,
            if (pair) direction.distance(previous.raDeg, center.raDeg) else null,
            if (pair) PlateSolveMath.separationDeg(previous.raDeg, previous.decDeg, center.raDeg, center.decDeg) else null,
            declination)
    }

    private suspend fun requestReposition(
        index: Int, run: PolarMeasurement, mountTravel: Double?, solved: PolarAlignSolver.SkyPoint? = null,
    ) {
        run.invalidatePosition()
        sampleSession.awaitPosition(index)
        recordPoint(index, PolarStage.REPOSITION, mountTravel, solved)
        val reading = if (mountTravel != null) "架台行程 %.1f°".format(mountTravel)
            else "照片已解析，解算赤经变化 %.1f°".format(direction.distance(points.last().raDeg, checkNotNull(solved).raDeg))
        val message = "第 ${index + 1} 点 · $reading，目标为从上一点${direction.label} $pointSpacingDeg°。" +
            "请锁定赤纬，核对方向和位置，停稳后再采集。"
        onLog(message)
        prompt(index, Action.NEXT_POINT, message)
    }

    private suspend fun measurePoint(
        index: Int,
        hint: PolarAlignSolver.SkyPoint,
        run: PolarMeasurement,
        move: PolarSweep.Move?,
        verifyResume: Boolean,
    ): SolveResult {
        var attempts = 0
        while (true) {
            emit(State(Phase.MEASURING, index, message = "第 ${index + 1} 点，等待视场稳定…"))
            val mountPosition = when {
                demo -> null
                run.mountName == null -> {
                    delay(3000)
                    null
                }
                else -> {
                    run.invalidatePosition()
                    check(client.isReady() && client.linkName == run.mountName) { "架台连接已变化，请重新测量" }
                    val position = sweep.settled(move = move)
                    if (verifyResume) run.verifyPosition(position)
                    position
                }
            }
            val mountTravel = if (index > 0 && mountPosition != null)
                run.travelTo(index, mountPosition, direction) else null
            // 手动采点仍按上一点的实际位置核对总行程，不自动补转或开跟踪。
            if (manual && mountTravel != null && !PolarSweep.Move.withinTarget(mountTravel, pointSpacingDeg)) {
                requestReposition(index, run, mountTravel)
                continue
            }
            run.confirm(index, mountPosition, sweep.decResolutionArcsec)
            recordPoint(index, PolarStage.SETTLED, mountTravel)
            val position = if (manual || run.useSolvedHint || mountPosition == null) hint else mountPosition
            emit(State(Phase.MEASURING, index, message = "第 ${index+1} 点，采样并解析（第 ${attempts + 1} 次）"))
            val result = solveFrame(position.raDeg, position.decDeg, index, run.blindFirst && index == 0, mountTravel)
            if (result != null) {
                val center = result.center
                check(center.raDeg.isFinite() && center.decDeg in -90.0..90.0) { "解析坐标无效，请重新测量" }
                // TPPA: 极轴有偏差时，近天极的解算 ΔRA 与赤经轴转角可能相差很大，甚至反向。
                val delta = points.lastOrNull()?.let { direction.distance(it.raDeg, center.raDeg) }
                if (delta != null && delta !in pointSpacingDeg * 0.65..pointSpacingDeg * 1.5) {
                    if (manual && mountTravel == null) {
                        requestReposition(index, run, null, center)
                        continue
                    }
                    if (mountTravel != null) onLog("第 %d 点 · 架台行程 %.2f°，解算赤经变化 %.2f°，差异较大，保留采点并在三点后核验。"
                        .format(index + 1, mountTravel, delta))
                }
                recordPoint(index, PolarStage.ACCEPTED, mountTravel, center)
                return result
            }
            val slot = sampleSession.samples.value[index]
            val captureFailed = slot.failedPhase == PolarSamplePhase.CAPTURING
            recordPoint(index, if (captureFailed) PolarStage.CAPTURE_FAILED else PolarStage.SOLVE_FAILED, mountTravel)
            val why = slot.failure ?: "解析失败"
            onLog("第 ${index + 1} 点 · $why")
            attempts++
            if (attempts < 3 && slot.failedPhase == PolarSamplePhase.SOLVING &&
                diagnosePolarFailure(why).reason !in listOf(PolarFailureReason.DATABASE, PolarFailureReason.EXECUTION,
                    PolarFailureReason.MEMORY, PolarFailureReason.TIMEOUT)) continue
            val advice = if (captureFailed) "" else sampleSession.adviceFor(index).orEmpty()
            val retry = if (index == 0) "重拍时请保持当前指向。" else "已保留前面的采点，重拍不会再次转轴。"
            prompt(index, Action.RETRY, "第 ${index + 1} 点 · $why\n$advice$retry")
            attempts = 0
        }
    }

    fun startCorrection(single: Boolean = false) = runTask {
        correct(checkNotNull(ninaDetermination) { "请先完成三点测量" }, single)
    }

    private suspend fun correct(det: NinaPolarMath.Determination, single: Boolean = false) {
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
        val initial = checkNotNull(lastResult)
        check(!initial.unstable && !det.initialErrorHuge && !initial.nearEastWest) { "请先换天区或粗调极轴并重测" }
        if (demo) emit(initial.copy(phase = Phase.CORRECTING, message = "正在模拟微调…"))
        while (currentCoroutineContext().isActive) {
            if (!demo) {
                emit(checkNotNull(lastResult).copy(phase = Phase.CORRECTING, message = "微调中，等待视场稳定 3 秒…"))
                if (manual) delay(3000) else sweep.settled()
                emit(checkNotNull(lastResult).copy(phase = Phase.CORRECTING,
                    message = if (single) "正在拍摄并更新一次误差…" else "正在更新误差，只调整高度和方位螺丝"))
            }
            val solved = solveFrame(hint.raDeg, hint.decDeg, preview, blind = false)
            if (solved == null) {
                gate.reset()
                val slot = sampleSession.samples.value[preview]
                check(!single && slot.failedPhase != PolarSamplePhase.CAPTURING) { slot.failure ?: "没有新曝光" }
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
                check(!single) { "本帧估计不稳定，请检查视场后重新刷新" }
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
            val done = !single && gate.accept(residual.totalErrorArcMin)
            referenceStar = solved.referenceStar(referenceStar)
            val geometry = overlay(solved, det, residual, site)
            val state = State(if (done || single) Phase.RESULT else Phase.CORRECTING, 3,
                message = when {
                    done -> "连续两帧达标，已停止刷新"
                    single -> "已更新误差，调节后可再次刷新"
                    else -> "保持跟踪，只调高度和方位螺丝"
                },
                declinationWarning = initial.declinationWarning,
                result = initial.result, liveError = live, reticle = reticle, measuredPoints = points.toList(),
                autoCompleted = done, geometry = geometry, frameSeq = lastFrameSeq)
            lastResult = state.copy(autoCompleted = false)
            emit(state)
            if (done || single) break
            delay(800)
        }
    }

    private fun overlay(
        solved: SolveResult, det: NinaPolarMath.Determination, residual: NinaPolarMath.AlignmentResult,
        site: NinaAstro.Site,
    ): PolarCorrectionGeometry? = solved.wcs?.let { wcs ->
        val anchor = referenceStar?.let { NinaAstro.Equatorial(it.raDeg, it.decDeg) }
        correctionGeometry(det, residual, wcs, lastEpoch, site, anchor)
    }

    /** 采样时只用选定的相机，解析耗时不计入历元。 */
    private suspend fun solveFrame(
        ra: Double, dec: Double, index: Int, blind: Boolean = false, mountTravel: Double? = null,
    ): SolveResult? {
        currentCoroutineContext().ensureActive()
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
                    check(fresh == null || (fresh.uvcSamples > 0) == uvcGuide) {
                        "导星相机类型已改变，请重新确认采样设置"
                    }
                } while (fresh == null || !PolarCapture.fresh(fresh, lastFrameSeq, start, exposureMs))
                fresh
            }
        }
        currentCoroutineContext().ensureActive()
        if (frame == null || !demo && (!PolarCapture.fresh(frame, lastFrameSeq, start, exposureMs) ||
                frame.width <= 0 || frame.height <= 0 || frame.data.size < frame.width.toLong() * frame.height)) {
            val cause = when {
                uvcGuide -> "请检查 UVC 连接及导星页是否持续出图"
                provider == null -> "请检查连接与曝光设置"
                else -> cameraFailureHint
            }
            sampleSession.fail(index, PolarSamplePhase.CAPTURING, "$frameProviderName 无新帧，$cause")
            return null
        }
        lastFrameSeq = frame.seq
        if (!demo) previewFrame = frame
        lastEpoch = (plateSolver as? DemoPlateSolver)?.epochMillis ?: PolarCapture.epochMs(frame, exposureMs)
        sampleSession.beginSolving(index, lastEpoch)
        val native = astap
        suspend fun solveImage(allSky: Boolean): SolveResult? {
            currentCoroutineContext().ensureActive()
            return if (native != null) {
                native.solve(frame, focalMm, pixelUm, bin, ra, dec, index == 0, forceBlind = allSky)
            } else withContext(Dispatchers.Default) {
                plateSolver.solve(frame.data, frame.width, frame.height, focalMm,
                    pixelUm * frame.pixelScaleFactor, bin, ra, dec, allSky)
            }
        }
        if (index < 3 && !demo) {
            val mode = if (blind) "全天盲解" else "附近解析"
            emit(State(Phase.MEASURING, index, message = "第 ${index + 1} 点 · ${native?.label ?: plateSolver.displayName} $mode…"))
        }
        var result = solveImage(blind)
        currentCoroutineContext().ensureActive()
        // 三个测量点才做全天回退。复用同一帧及其采样时刻，校正刷新不额外等待全天搜索。
        if (result != null && !blind && mountTravel != null && needsFieldCheck(result, mountTravel)) {
            // 单纯 ΔRA 偏小不触发耗时的全天搜索。只有重复视场或球面角距异常才复核一次。
            val message = "第 ${index + 1} 点 · 视场疑似重复或跳变，用原图全天盲解复核…"
            onLog(message)
            recordPoint(index, PolarStage.VERIFY_BLIND, mountTravel, result.center)
            emit(State(Phase.MEASURING, index, message = message))
            val checked = solveImage(true)
            if (checked != null) {
                result = checked
                measurement?.useSolvedHint = true
            } else onLog("盲解复核未匹配，保留原解供三点几何检查")
        } else if (result == null && !blind && !demo && index < 3 &&
            (native?.canRetryBlind ?: (plateSolver as? CatalogPlateSolver)?.canRetryBlind ?: true)) {
            val message = "第 ${index + 1} 点 · 附近未匹配，正在用原图全天盲解…"
            onLog(message)
            emit(State(Phase.MEASURING, index, message = message))
            result = solveImage(true)
            if (result != null) measurement?.useSolvedHint = true
        }
        currentCoroutineContext().ensureActive()
        if (result == null) {
            sampleSession.fail(index, PolarSamplePhase.SOLVING, native?.lastNote ?: (plateSolver as? CatalogPlateSolver)?.lastNote ?: "解析失败")
        }
        return result
    }

    private fun needsFieldCheck(result: SolveResult, mountTravel: Double): Boolean {
        val center = result.center
        val field = NinaPolarMath.SolvePoint(center.raDeg, center.decDeg, lastEpoch)
        return timedPoints.any { NinaPolarMath.sameField(it, center.raDeg, center.decDeg) } ||
            NinaPolarMath.exceedsTravel(timedPoints.last(), field, mountTravel)
    }

    /** 仅在用户单独选择天区时使用 Goto。三点采样从不走此路径。 */
    fun gotoAltAz(azDeg: Double, altDeg: Double) = runTask {
        measurement = null
        require(!manual && azDeg.isFinite() && altDeg in 0.0..90.0) { "请检查天区坐标和移动模式" }
        lastResult = null
        ninaDetermination = null
        emit(State(Phase.MEASURING, message = "正在检查目标天区…"))
        readSite()
        enableTracking()
        val lst = SkyMath.localSiderealHours(System.currentTimeMillis(), longitudeDeg)
        val (ra, dec) = SkyMath.raDecFromAltAz(altDeg, azDeg, lst, latitudeDeg)
        check(ra.isFinite() && dec in -90.0..90.0) { "目标天区无效" }
        check(client.polarCommand(MountCmd.setTargetRa(ra / 15.0)) == "1" &&
            client.polarCommand(MountCmd.setTargetDec(dec)) == "1") { "赤道仪未接受目标坐标" }
        currentCoroutineContext().ensureActive()
        var moving = true
        try {
            val result = MountCmd.gotoResult(client.polarCommand(MountCmd.GOTO).orEmpty())
            if (result?.isLimit == true) onLimitTriggered("目标天区超出架台限位（$result）")
            check(result == MountCmd.GotoResult.STARTED) { "赤道仪拒绝 Goto 或未应答（$result），请检查限位" }
            emit(State(Phase.MEASURING, message = "正在前往所选天区…"))
            if (!demo) {
                val arrived = withTimeoutOrNull(gotoTimeoutMs) {
                    delay(500)
                    while (true) {
                        val status = client.polarCommand(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it) }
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
    /** UVC 时间戳是最后一帧到达时间，采样间隔不能拿来推算曝光中点。 */
    fun epochMs(frame: FrameHub.Frame, exposureMs: Int): Long =
        if (frame.uvcSamples > 0) frame.timestampMs else frame.timestampMs - exposureMs / 2L

    fun fresh(frame: FrameHub.Frame, previousSeq: Long?, settledAt: Long, exposureMs: Int) =
        frame.seq != previousSeq && frame.timestampMs - exposureMs >= settledAt
}
