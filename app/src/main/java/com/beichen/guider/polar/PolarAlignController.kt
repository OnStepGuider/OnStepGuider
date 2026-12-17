package com.beichen.guider.polar

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.sky.SkyMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 三点极轴对准流程控制器。
 *
 * 流程（对标 N.I.N.A. TPPA）：
 *  1. 读站点经纬度 → 关跟踪（避免转动污染解析）→ 开恒星时跟踪 → Goto 起点；
 *  2. **Goto 前先等相机当前曝光拍完**（避免拖影）；Goto 后轮询 :D 等到位 + 位置稳定，再解析第 1 点；
 *     沿 RA 轴转 [pointSpacingDeg]（默认 15°）Goto 第 2 点并解析；再来一次得第 3 点；
 *  3. 三点喂给 [PolarAlignSolver] 拟合极轴误差；
 *  4. 修正阶段：持续解析当前视场（赤道仪跟踪中），每帧刷新高度/方位误差，用户拧螺丝直到达标。
 *
 * 演示模式（client.demoMode = true 且注入 DemoPlateSolver）：不接硬件也能完整跑通。
 */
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
        /** 靛空台移植：误差瞄准镜（1-2-5-10 阶梯） */
        val reticle: NinaCorrection.Reticle? = null,
        /** 修正视场靠近正东/正西（方位螺丝几乎不动，残差不可靠） */
        val nearEastWest: Boolean = false,
        /** 连续两次 ≤ 容差，自动完成 */
        val autoCompleted: Boolean = false,
        /** 连续估计不稳定（病态/无解） */
        val unstable: Boolean = false,
        /** 靛空台校正几何：参考星 / 方位目标 / 总目标 / 高度目标 在画面上的投影 */
        val geometry: PolarCorrectionGeometry? = null,
        /** 解析失败时的中文诊断建议（来自 PolarSampleFailure 归类） */
        val failureAdvice: String? = null,
    )

    /** 靛空台采样会话：3 个测量槽 + 1 个实时预览槽，保留每点解析结果与失败原因 */
    val sampleSession = PolarSampleSession()

    var latitudeDeg: Double = 30.0
    var longitudeDeg: Double = 118.7
    var focalMm: Double = 400.0
    var pixelUm: Double = 3.75
    var bin: Int = 1
    var pointSpacingDeg: Double = 15.0
    /** 单次曝光毫秒：Goto 前用来判断「相机是否还在曝光」，0 = 不等待 */
    var exposureMs: Int = 1000
    /** Goto 到位后的稳定等待（毫秒），在曝光完成后再叠加 */
    var settleMs: Long = 400
    /** Goto 最长等待时间，超时按已到位处理（防止个别固件 :D 不响应把流程卡死） */
    var gotoTimeoutMs: Long = 45_000
    /** 进入测量时自动关闭跟踪（避免跟踪中的转动污染解析）；NINA TPPA 也是停跟踪拍三点 */
    var trackOffOnStart: Boolean = true
    /**
     * 外部帧提供器（主相机 PTP）：返回当前天区的一帧灰度图。
     * null 时退回默认 FrameHub（导星相机/演示模式）。由界面在选用主相机时注入。
     */
    var frameProvider: (suspend () -> com.beichen.guider.camera.FrameHub.Frame?)? = null
    /** 外部帧提供器的显示名（UI 展示用） */
    var frameProviderName: String = ""

    // ---- 靛空台 / NINA TPPA 移植参数 ----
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

    private var job: Job? = null
    private val points = ArrayList<PolarAlignSolver.SkyPoint>()
    /** 带观测时刻的解析点（靛空台算法需要 J2000 + 历元做视位置归算） */
    private val timedPoints = ArrayList<NinaPolarMath.SolvePoint>()
    private var startRaDeg = 0.0
    private var startDecDeg = 0.0

    fun start(raDeg: Double, decDeg: Double) {
        stop()
        if (!client.isReady()) {
            emit(State(Phase.ERROR, message = "赤道仪未连接，请先到「连接」页连上（或开启演示模式）"))
            return
        }
        startRaDeg = raDeg
        startDecDeg = decDeg
        points.clear()
        timedPoints.clear()
        sampleSession.clear()
        val site = NinaAstro.Site(latitudeDeg, longitudeDeg, 0.0)
        val measureEpoch = System.currentTimeMillis()
        job = scope.launch(Dispatchers.Default) {
            try {
                // 从赤道仪读取站点经纬度（:Gt/:Gg），读不到就用默认值
                client.safeCmd(MountCmd.GET_LAT)?.let { parseDdMm(it) }?.let { if (abs(it) <= 90) latitudeDeg = it }
                // :Gg 西经为正/东经为负 → localSiderealHours 要东经为正，取反（与星图页一致）
                client.safeCmd(MountCmd.GET_LON)?.let { parseDdMm(it) }?.let { v ->
                    val eastDeg = -v
                    if (abs(eastDeg) <= 180) longitudeDeg = eastDeg
                }
                if (plateSolver is DemoPlateSolver) {
                    (plateSolver as DemoPlateSolver).apply {
                        this.latitudeDeg = this@PolarAlignController.latitudeDeg
                        this.longitudeDeg = this@PolarAlignController.longitudeDeg
                        this.startRaDeg = raDeg
                        this.startDecDeg = decDeg
                        this.epochMillis = measureEpoch
                        this.mode = DemoPlateSolver.Mode.MEASURE
                    }
                }

                // 测量三点期间关闭跟踪：赤道仪保持静止，解析的指向才对应名义天区
                if (trackOffOnStart) {
                    emit(State(Phase.MEASURING, 0, message = "关闭赤道仪跟踪…"))
                    val off = client.safeCmd(MountCmd.TRACK_DISABLE)
                    withContext(Dispatchers.Main) {
                        onLog("已发送关闭跟踪 :Td（应答 ${off ?: "无"}）；三点期间赤道仪保持静止")
                    }
                } else {
                    emit(State(Phase.MEASURING, 0, message = "开启恒星时跟踪…"))
                    client.cmd(MountCmd.TRACK_ENABLE)
                    client.cmd(MountCmd.RATE_SIDEREAL)
                }
                delay(200)

                for (i in 0 until 3) {
                    val targetRa = (startRaDeg + i * pointSpacingDeg + 360.0) % 360.0
                    val targetDec = startDecDeg
                    withContext(Dispatchers.Main) { onLog("第 ${i + 1}/3 点：Goto RA %.2f° Dec %.2f°".format(targetRa, targetDec)) }
                    emit(State(Phase.MEASURING, i, message = "等待相机曝光结束…（第 ${i + 1} 点）"))
                    val exposed = awaitExposureDone()
                    if (!exposed) {
                        emit(State(Phase.ERROR, i, message = "相机长时间无新帧，无法确认曝光结束：请先在导星页让相机正常出帧"))
                        return@launch
                    }
                    emit(State(Phase.MEASURING, i, message = "正在 Goto 第 ${i + 1} 点…"))
                    val gotoOk = goto(targetRa, targetDec)
                    if (!gotoOk) return@launch   // goto 内部已 emit ERROR / 触发限位告警

                    emit(State(Phase.MEASURING, i, message = "第 ${i + 1} 点：等待赤道仪到位并稳定…"))
                    val settled = awaitSettled()
                    withContext(Dispatchers.Main) {
                        onLog(if (settled) "赤道仪已到位并稳定，开始解析第 ${i + 1} 点" else "等待到位超时，按当前位置解析第 ${i + 1} 点")
                    }

                    val p = solveFrame(targetRa, targetDec)
                    if (p == null) {
                        val why = (plateSolver as? CatalogPlateSolver)?.lastNote?.let { "（$it）" } ?: ""
                        val raw = "第 ${i + 1} 点解析失败：请检查对焦/曝光，或换更亮的天区$why"
                        sampleSession.fail(i, PolarSamplePhase.SOLVING, raw)
                        val advice = adviceText(adviceFor(diagnosePolarFailure(raw, PolarSamplePhase.SOLVING).reason))
                        emit(State(Phase.ERROR, i, message = "$raw\n$advice", failureAdvice = advice))
                        return@launch
                    }
                    points.add(p.center)
                    // 真实模式：三点间隔数分钟，地球自转改变地平指向，每点必须用【自己的观测历元】。
                    // 若统一用 measureEpoch，等于假设三点同一瞬间拍摄，会引入约 0.8′ 的系统偏差。
                    // 演示模式：合成模型按固定历元生成，必须继续用 measureEpoch 才能精确回收注入误差。
                    val pointEpoch = if (plateSolver is DemoPlateSolver) measureEpoch else System.currentTimeMillis()
                    timedPoints.add(NinaPolarMath.SolvePoint(p.center.raDeg, p.center.decDeg, pointEpoch))
                    sampleSession.complete(i, p, pointEpoch)
                    emit(State(Phase.MEASURING, i + 1, message = "第 ${i + 1} 点解析成功"))
                    withContext(Dispatchers.Main) { onLog("解析成功：RA %.3f° Dec %.3f°".format(p.center.raDeg, p.center.decDeg)) }
                    delay(150)
                }

                // 靛空台 / NINA TPPA 求解（视位置归算 + 折射极/真极 + 退化告警）
                // 演示模式：合成走纯几何，determine 也必须用 GEOMETRIC，否则低空时
                // 「加折射→旋转→去折射」链不可逆，误差被放大到几千角分。
                // 真实模式：仍用真实折射参数（NINA TPPA 的物理设计）。
                val localSite = NinaAstro.Site(latitudeDeg, longitudeDeg, 0.0)
                val effectiveRefraction = if (plateSolver is DemoPlateSolver)
                    NinaAstro.RefractionParams.GEOMETRIC else refractionParams
                val determination = NinaPolarMath.determine(
                    timedPoints, localSite, effectiveRefraction, correctForRefraction, timedPoints.last(),
                )
                if (determination == null) {
                    emit(State(Phase.ERROR, 3, message = "三点拟合失败：测量点太接近或共线，请增大 RA 间隔"))
                    return@launch
                }
                ninaDetermination = determination
                // 连续修正的种子 = 初始误差
                seedAzDeg = determination.initial.azimuthErrorDeg
                seedAltDeg = determination.initial.altitudeErrorDeg
                reticleStepArcMin = NinaCorrection.Reticle.from(determination.initial, latitudeDeg).stepArcMin
                val result = toLegacyResult(determination.initial)

                // 退化告警：赤纬跨度、初始误差过大
                val warn = when {
                    determination.initialErrorHuge -> "初始误差 >10°，拟合可能不可靠：请先把极轴粗调接近天极，再重测"
                    determination.initialErrorLarge -> "初始误差 >2°：建议先粗调极轴，精度会更好"
                    determination.declinationSpreadLarge -> "三点赤纬跨度 >2″：确认沿赤经轴取点、赤纬锁定"
                    else -> null
                }
                if (warn != null) withContext(Dispatchers.Main) { onLog("⚠ $warn") }

                // 解析完成后恢复恒星时跟踪（修正阶段要跟踪着拧螺丝）
                client.cmd(MountCmd.RATE_SIDEREAL)
                client.cmd(MountCmd.TRACK_ENABLE)
                emit(State(
                    Phase.RESULT, 3,
                    message = warn ?: "三点测量完成",
                    result = result, measuredPoints = points.toList(),
                    reticle = NinaCorrection.Reticle.from(determination.initial, latitudeDeg, reticleStepArcMin),
                    nearEastWest = false,
                ))
                withContext(Dispatchers.Main) {
                    onLog("拟合完成：总误差 %.1f′，高度 %.1f′，方位 %.1f′（已恢复跟踪）".format(
                        result.totalErrorArcmin, result.altitudeErrorArcmin, result.azimuthErrorArcmin))
                }
            } catch (e: Exception) {
                emit(State(Phase.ERROR, message = "出错：${e.message}"))
            }
        }
    }

    /**
     * 结束极轴对齐工作：中止正在进行的测量/实时刷新，恢复恒星时跟踪。
     * 无论当前处于哪个阶段都可调用（包括尚未开始测量）。
     * @param onDone 回到主线程回调，UI 用它提示用户并返回主页面
     */
    fun finishAndRestoreTracking(onDone: (String) -> Unit = {}) {
        stop()
        job = scope.launch(Dispatchers.Default) {
            val rate = client.safeCmd(MountCmd.RATE_SIDEREAL)
            val track = client.safeCmd(MountCmd.TRACK_ENABLE)
            val trackingNow = client.safeCmd(OnStepCmd.STATUS)?.let { OnStepCmd.parseStatus(it).tracking }
            val msg = if (trackingNow == true) {
                "已恢复恒星时跟踪（:Te 应答 ${track ?: "无"}）"
            } else {
                "已下发 :TQ/$rate 与 :Te/$track，未能确认跟踪状态，请检查赤道仪"
            }
            withContext(Dispatchers.Main) {
                onLog(msg)
                emit(State(Phase.IDLE, message = msg))
                onDone(msg)
            }
        }
    }

    /**
     * 自由选天区：输入方位角/高度角，换算成 RA/Dec 后 Goto。
     * 赤道仪（GEM）只认赤道坐标，所以统一走 :Sr/:Sd/:MS。
     * @return 成功 true；失败会 emit ERROR 并可能触发限位告警
     */
    fun gotoAltAz(azDeg: Double, altDeg: Double) {
        // 输入防御：真机上曾出现「写入非法/极端地点后点 Goto 闪退」。这里集中做有限性校验，
        // 任何 NaN/Inf 都在进协程之前拦掉，避免下游 String.format / 三角函数产生非法值。
        if (!azDeg.isFinite() || !altDeg.isFinite()) {
            emit(State(Phase.ERROR, message = "Goto 坐标无效：请输入有效数字"))
            return
        }
        if (!client.isReady()) {
            emit(State(Phase.ERROR, message = "赤道仪未连接，无法 Goto"))
            return
        }
        stop()
        job = scope.launch(Dispatchers.Default) {
            try {
                client.safeCmd(MountCmd.GET_LAT)?.let { parseDdMm(it) }?.let { if (abs(it) <= 90) latitudeDeg = it }
                // 关键修复：OnStep 的 :Gg 约定「西经为正、东经为负」（固件 Site.command.cpp）。
                // localSiderealHours 要求「东经为正」，必须取反；否则 LST 差约 2×经度，
                // 换算出的 RA 完全错误——表现就是「输入的方位/高度角与望远镜实际转向不符」。
                // 星图页 (SkyChartFragment) 早已用 `-it` 做同样换算，这里之前漏了。
                client.safeCmd(MountCmd.GET_LON)?.let { parseDdMm(it) }?.let { v ->
                    val eastDeg = -v
                    if (abs(eastDeg) <= 180) longitudeDeg = eastDeg
                }
                val lst = SkyMath.localSiderealHours(System.currentTimeMillis(), longitudeDeg)
                val (ra, dec) = SkyMath.raDecFromAltAz(altDeg, azDeg, lst, latitudeDeg)
                if (!ra.isFinite() || !dec.isFinite()) {
                    emit(State(Phase.ERROR, message = "该方位/高度角无法换算为有效赤道坐标，请换个目标"))
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    onLog("自由选天区：Az %.1f° Alt %.1f° → RA %.2f° Dec %.2f°（LST %.2f h，东经 %.2f°）".format(
                        azDeg, altDeg, ra, dec, lst, longitudeDeg))
                }
                emit(State(Phase.MEASURING, 0, message = "等待相机曝光结束…"))
                if (!awaitExposureDone()) {
                    emit(State(Phase.ERROR, message = "相机长时间无新帧，无法确认曝光结束"))
                    return@launch
                }
                if (!goto(ra, dec)) return@launch
                val settled = awaitSettled()
                emit(State(
                    Phase.RESULT, 3,
                    message = if (settled) "已 Goto 到 Az %.1f° Alt %.1f° 并到位".format(azDeg, altDeg)
                              else "已发出 Goto，到位确认超时（Az %.1f° Alt %.1f°）".format(azDeg, altDeg),
                ))
                withContext(Dispatchers.Main) { onLog("自由选天区 Goto 完成（settled=$settled）") }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 用 Throwable 兜底：真机上偶发的格式化/协议异常此前会穿透scope.launch导致进程崩溃（闪退）。
                emit(State(Phase.ERROR, message = "自由选天区出错：${e.javaClass.simpleName}: ${e.message}"))
            }
        }
    }

    /**
     * 修正阶段 —— 靛空台/NINA TPPA 连续误差估计：
     * 赤道仪跟踪着参考视场，用户拧高度/方位螺丝，每来一帧解析就用阻尼 Gauss-Newton 反解
     * 「当前还剩多少方位/高度误差」，种子沿用上一帧。连续两次 ≤ 容差自动完成。
     * 参考视场靠近正东/正西时方位螺丝几乎不动，给出告警。
     */
    fun startCorrection() {
        val det = ninaDetermination
        if (det == null) {
            emit(State(Phase.ERROR, message = "请先完成三点测量，再进入调整模式"))
            return
        }
        stop()
        // 演示模式：让解析器按「参考视场 + 当前注入误差」合成当前帧
        if (plateSolver is DemoPlateSolver) {
            (plateSolver as DemoPlateSolver).apply {
                this.mode = DemoPlateSolver.Mode.CORRECT
                this.referenceFrame = det.referenceFrame
                this.initialAzErrDeg = det.initial.azimuthErrorDeg
                this.initialAltErrDeg = det.initial.altitudeErrorDeg
            }
        }
        val gate = NinaCorrection.ToleranceGate(toleranceArcMin)
        job = scope.launch(Dispatchers.Default) {
            try {
                // 用 safeCmd：cmd 在链路断开时会抛 IOException，未捕获会直接崩进程。
                client.safeCmd(MountCmd.RATE_SIDEREAL)
                client.safeCmd(MountCmd.TRACK_ENABLE)
                val localSite = NinaAstro.Site(latitudeDeg, longitudeDeg, 0.0)
                val refRa = det.referenceFrame.raDeg
                val refDec = det.referenceFrame.decDeg
                var stableStep = if (reticleStepArcMin > 0) reticleStepArcMin
                                 else NinaCorrection.Reticle.from(det.initial, latitudeDeg).stepArcMin
                while (isActive) {
                    sampleSession.beginCapturing(PolarSampleSession.PREVIEW_INDEX)
                    val solved = solveFrame(refRa, refDec)
                    if (solved == null) {
                        sampleSession.fail(PolarSampleSession.PREVIEW_INDEX, PolarSamplePhase.SOLVING, "解析失败")
                        emit(State(Phase.CORRECTING, 3, message = "解析失败，稍后重试", unstable = true))
                        delay(1200)
                        continue
                    }
                    val p = solved.center
                    // 演示模式下解析器按固定历元合成，frame 必须用同一历元；真实模式用当前时刻
                    val frameEpoch = if (plateSolver is DemoPlateSolver) (plateSolver as DemoPlateSolver).epochMillis
                                     else System.currentTimeMillis()
                    sampleSession.complete(PolarSampleSession.PREVIEW_INDEX, solved, frameEpoch)
                    val frame = NinaPolarMath.SolvePoint(p.raDeg, p.decDeg, frameEpoch)
                    val est = NinaContinuousEstimator.estimate(det, frame, seedAzDeg, seedAltDeg, localSite)
                    if (!est.success) {
                        gate.reset()
                        emit(State(Phase.CORRECTING, 3, message = "估计不稳定（视场接近正东/正西或收敛病态），稍后重试", unstable = true))
                        delay(1200)
                        continue
                    }
                    seedAzDeg = est.azimuthErrorDeg
                    seedAltDeg = est.altitudeErrorDeg
                    val residual = det.resultForResidual(seedAzDeg, seedAltDeg)
                    val fieldInfo = det.correctionFieldInfo(frame, localSite)
                    val reticle = NinaCorrection.Reticle.from(residual, latitudeDeg, stableStep)
                    stableStep = reticle.stepArcMin
                    reticleStepArcMin = stableStep
                    val live = toLegacyResult(residual)
                    val done = gate.accept(residual.totalErrorArcMin)
                    // 靛空台校正几何：把参考星与「拧螺丝后的目标位置」投影回当前帧
                    val geometry = solved.wcs?.let { wcs ->
                        correctionGeometry(det, residual, wcs, frameEpoch, localSite)
                    }
                    val msg = when {
                        done -> "✓ 已达标（连续两次 ≤ ${toleranceArcMin}′），极轴调整完成"
                        fieldInfo.nearEastWest -> "⚠ 视场距正东/正西仅 %.1f°，方位螺丝几乎不动，请换天区".format(fieldInfo.distanceToEastWestDeg)
                        else -> "实时误差刷新中（残余 %.2f′）".format(residual.totalErrorArcMin)
                    }
                    emit(State(
                        Phase.CORRECTING, 3, message = msg,
                        result = live, liveError = live,
                        reticle = reticle, nearEastWest = fieldInfo.nearEastWest, autoCompleted = done,
                        geometry = geometry,
                    ))
                    if (done) break
                    delay(1200)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                emit(State(Phase.ERROR, message = "调整模式出错：${e.javaClass.simpleName}: ${e.message}"))
            }
        }
    }

    /** 把靛空台/NINA 误差结果转换成 UI 既有的 PolarAlignSolver.Result 形态 */
    private fun toLegacyResult(r: NinaPolarMath.AlignmentResult): PolarAlignSolver.Result {
        // 拟合出的极轴：由「天极 + (高度误差, 方位误差)」得到观测地平位置，再转回赤道坐标
        val northern = latitudeDeg >= 0
        val poleAlt = kotlin.math.abs(latitudeDeg)
        val axisAlt = if (northern) poleAlt + r.altitudeErrorDeg else poleAlt - r.altitudeErrorDeg
        val axisAz = if (northern) r.azimuthErrorDeg else r.azimuthErrorDeg - 180.0
        val site = NinaAstro.Site(latitudeDeg, longitudeDeg, 0.0)
        val eq = NinaAstro.topocentricToJ2000(
            axisAlt, NinaAstro.normDeg(axisAz), System.currentTimeMillis(), site, null,
        )
        val quality = (1.0 - (r.totalErrorDeg / 10.0).coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        return PolarAlignSolver.Result(
            poleRaDeg = eq.raDeg, poleDecDeg = eq.decDeg,
            totalErrorArcmin = r.totalErrorArcMin,
            altitudeErrorArcmin = r.altitudeErrorArcMin,
            azimuthErrorArcmin = r.azimuthErrorArcMin,
            quality = quality,
        )
    }

    fun demoSetError(altArcmin: Double, azArcmin: Double) {
        if (plateSolver is DemoPlateSolver) {
            (plateSolver as DemoPlateSolver).altErrorArcmin = altArcmin
            (plateSolver as DemoPlateSolver).azErrorArcmin = azArcmin
        }
    }

    /**
     * 等待相机把当前这一帧曝光拍完：记录当前帧序号，等到出现「更新的帧」（seq 增加），
     * 说明上一帧已读出、曝光周期翻转，此时再发 GOTO 不会踩在曝光中途。
     * 相机没在出帧（无 FrameHub.latest）时，等待一个曝光周期的超时后返回 false。
     */
    private suspend fun awaitExposureDone(): Boolean {
        if (exposureMs <= 0) return true
        // 主相机模式：拍照本身是「触发→等曝光完成→回传」的同步过程，无需等 FrameHub 帧滚动。
        if (frameProvider != null) return true
        val startSeq = FrameHub.latest?.seq
        if (startSeq == null) {
            // 演示模式 / 相机未启动：FrameHub 无帧。演示模式直接放行（合成帧不需要等）。
            if (client.demoMode) return true
            withContext(Dispatchers.Main) { onLog("FrameHub 暂无帧，等待相机出帧（最多 ${exposureMs}ms）…") }
            val deadline = System.currentTimeMillis() + exposureMs.toLong()
            while (System.currentTimeMillis() < deadline && currentCoroutineContext().isActive) {
                if (FrameHub.latest != null) return true
                delay(100)
            }
            return false
        }
        val timeout = exposureMs.toLong() + 6000L
        val deadline = System.currentTimeMillis() + timeout
        withContext(Dispatchers.Main) {
            onLog("等待当前曝光结束（曝光 ${exposureMs}ms，当前帧 seq=$startSeq）…")
        }
        while (System.currentTimeMillis() < deadline && currentCoroutineContext().isActive) {
            val cur = FrameHub.latest
            if (cur != null && cur.seq > startSeq) {
                withContext(Dispatchers.Main) { onLog("上一帧曝光已完成（新帧 seq=${cur.seq}），可以 Goto") }
                return true
            }
            delay(80)
        }
        // 超时：可能是长曝光还没到，按「已等够一个曝光周期」放行，避免流程死锁
        withContext(Dispatchers.Main) { onLog("等待曝光超时（${timeout}ms），按已结束处理") }
        return true
    }

    /** 发 Goto 命令，检查返回码（限位码触发全局告警）；返回 false 表示流程应中止 */
    private suspend fun goto(raDeg: Double, decDeg: Double): Boolean {
        val sr = client.safeCmd(MountCmd.setTargetRa(raDeg / 15.0))
        val sd = client.safeCmd(MountCmd.setTargetDec(decDeg))
        val ms = client.safeCmd(MountCmd.GOTO)
        val res = MountCmd.gotoResult(ms ?: "")
        if (res != null && res.isLimit) {
            val reason = when (res) {
                MountCmd.GotoResult.BELOW_HORIZON -> "目标低于地平限位（最低高度角）"
                MountCmd.GotoResult.OVERHEAD -> "目标超过天顶限位（最高高度角）"
                MountCmd.GotoResult.LIMIT_ERROR -> "目标超出限位范围"
                else -> "目标不可达"
            }
            // GOTO 被固件拒绝 = 赤道仪没有执行任何运动，不存在撞机/越界危险。
            // 高度角软限位（如最高 80°、最低 −10°）只是「目标不可达」，按用户要求
            // 不再拉起全屏限位锁屏页，只在页内记录日志与错误状态。
            withContext(Dispatchers.Main) {
                onLog("Goto 被拒绝：$reason（:MS 返回 ${ms}）——赤道仪未运动，不触发全屏限位告警")
            }
            emit(State(Phase.ERROR, message = "Goto 被赤道仪拒绝：$reason，请换一个高度角更合适的目标"))
            return false
        }
        if (res == MountCmd.GotoResult.HARDWARE_FAULT) {
            emit(State(Phase.ERROR, message = "赤道仪报硬件故障（:MS 返回 ${ms}），请立即检查"))
            return false
        }
        withContext(Dispatchers.Main) {
            onLog("Goto 已发出：:Sr=$sr :Sd=$sd :MS=$ms")
        }
        return true
    }

    /**
     * 等到位：轮询 :D（IS_MOVING），返回 0（或 N/n 表示未回转）即停止；再确认 :GR/:GD 连续两次一致。
     * 超时按已到位处理，避免个别固件 :D 无响应卡死。
     */
    private suspend fun awaitSettled(): Boolean {
        if (client.demoMode) return true  // 模拟赤道仪瞬间到位
        var lastRa: String? = null
        var lastDec: String? = null
        var stableCount = 0
        val deadline = System.currentTimeMillis() + gotoTimeoutMs
        while (System.currentTimeMillis() < deadline && currentCoroutineContext().isActive) {
            val d = client.safeCmd(MountCmd.IS_MOVING, timeoutMs = 1200)?.trim()?.trimEnd('#')
            val moving = d != null && d != "0" && d != "N" && d != "n" && d.isNotEmpty()
            val ra = client.safeCmd(MountCmd.GET_RA, timeoutMs = 1200)?.trim()
            val dec = client.safeCmd(MountCmd.GET_DEC, timeoutMs = 1200)?.trim()
            if (!moving && ra != null && dec != null) {
                if (ra == lastRa && dec == lastDec) stableCount++ else stableCount = 0
                lastRa = ra; lastDec = dec
                if (stableCount >= 2) {
                    withContext(Dispatchers.Main) { onLog("Goto 到位：:D=$d RA=$ra Dec=$dec（连续稳定）") }
                    delay(settleMs)
                    return true
                }
            } else {
                stableCount = 0
            }
            delay(250)
        }
        return false
    }

    private suspend fun solveFrame(approxRa: Double, approxDec: Double): SolveResult? {
        // 主相机（PTP）已注入提供器时，拍一张新帧；否则用导星相机/演示模式的 FrameHub 帧。
        val frame = frameProvider?.invoke() ?: FrameHub.latest
        val luma = frame?.data ?: ByteArray(640 * 480)
        return withContext(Dispatchers.IO) {
            plateSolver.solve(
                luma = luma,
                width = frame?.width ?: 640,
                height = frame?.height ?: 480,
                focalMm = focalMm,
                pixelUm = pixelUm,
                bin = bin,
                approxRaDeg = approxRa,
                approxDecDeg = approxDec,
            )
        }
    }

    /** 解析 OnStep 经纬度回包：±DD*MM[.m] → 度 */
    private fun parseDdMm(text: String): Double? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val neg = t.startsWith("-")
        val body = t.removePrefix("+").removePrefix("-")
        val parts = body.split("*")
        if (parts.isEmpty()) return null
        val deg = parts[0].toDoubleOrNull() ?: return null
        val min = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val v = deg + min / 60.0
        return if (neg) -v else v
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun emit(s: State) {
        scope.launch(Dispatchers.Main) { onState(s) }
    }
}
