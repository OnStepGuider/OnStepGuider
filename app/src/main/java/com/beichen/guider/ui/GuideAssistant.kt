package com.beichen.guider.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.guide.*
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.theme.Beichen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

internal class AssistantUiState {
    var tab by mutableIntStateOf(1)
    var profile by mutableStateOf("")
    var fingerprint by mutableStateOf("")
    var setup by mutableStateOf(AssistantSetup())
    var backlashPending by mutableStateOf(false)
    var history by mutableStateOf(emptyList<AssistantReport>())
    var monitorEnabled by mutableStateOf(true)
    var polar by mutableStateOf(PolarEstimate())
    var remaining by mutableIntStateOf(0)
    var stage by mutableStateOf("")
    var live by mutableStateOf<AssistantReport?>(null)
    var output by mutableStateOf(false)
    var hasDecCalibration by mutableStateOf(false)
    var raMin by mutableStateOf<Double?>(null)
    var decMin by mutableStateOf<Double?>(null)
    var backlash by mutableIntStateOf(0)
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = Beichen.colors
    Column(Modifier.fillMaxWidth().background(c.surfaceElevated, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        content()
    }
}

@Composable
private fun Hint(text: String, important: Boolean = false) {
    val c = Beichen.colors
    Text(text, color = if (important) c.accent else c.textSecondary, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable
private fun Metric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Beichen.colors.textSecondary, modifier = Modifier.weight(1f), fontSize = 13.sp)
        Text(value, color = Beichen.colors.textPrimary, fontSize = 13.sp)
    }
}

@Composable
internal fun GuideAssistantBody(status: GuideIntro, ui: AssistantUiState, cb: MainOverlayCallbacks) {
    val guiding = status.state == GuideState.GUIDING
    val active = status.state == GuideState.ASSISTANT
    val ready = status.canMeasure || (guiding && status.camera && status.mount)
    val times = listOf(60, 120, 300, 600)
    var selected by remember { mutableIntStateOf(1) }
    val allowBacklash = status.calibrated && ui.hasDecCalibration && ui.output && selected > 0
    var backlash by remember(allowBacklash, ui.profile) { mutableStateOf(false) }
    var index by remember(ui.history) { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BeichenSegmentedControl(listOf("极轴监测", "主动测量", "测量报告"), ui.tab, { ui.tab = it }, height = 42.dp,
            selectedModifier = Modifier.tourTarget(listOf("assistant.monitor", "assistant.measure", "assistant.report")[ui.tab]))
        key(ui.tab, index, active) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (status.demo) Hint("演示星场 · 数据单独保存，仅供熟悉操作", true)
                when (ui.tab) {
                    0 -> {
                        BeichenSwitchRow("导星时估算极轴误差", ui.monitorEnabled, cb.onMonitorEnabled,
                            subtitle = "利用已有星位和赤纬修正量，不增加脉冲，不暂停拍摄。")
                        if (ui.monitorEnabled) {
                            if (guiding || status.state == GuideState.STAR_LOST) PolarPanel(ui.polar)
                            else Panel("等待导星") {
                                Hint("开始正常导星后自动采集。至少 2 分钟可看投影，建议稳定导星 5–10 分钟。")
                            }
                            Hint("风、折射、空程与导星速度误差都会影响推算。需调节赤道仪时，请用三点对极轴复核。")
                        }
                    }
                    1 -> if (active) {
                        Panel(if (ui.remaining > 0) "${ui.stage} · 剩余 ${ui.remaining} 秒" else ui.stage) {
                            if (ui.backlashPending && (ui.live?.durationSec ?: 0) < 120)
                                Hint("空程测试需要先连续采样 2 分钟。")
                            Hint("关闭面板后继续测量。中止会停止测试，不自动恢复导星。")
                        }
                        ui.live?.let { Measurement(it) }
                    } else if (ready) {
                        Panel("漂移采样时长") {
                            BeichenSegmentedControl(times.map { "${it / 60} 分钟" }, selected, { selected = it }, height = 44.dp)
                            Hint(if (guiding) "主动测量会暂停导星修正，请避开正式拍摄。只想估算极轴误差可使用极轴监测。"
                                else "优先使用已选星，未选星时自动选星。测量期间不做导星修正。")
                            if (selected == 0) Hint("1 分钟仅供快速检查，不生成可应用建议。", true)
                            if (!status.calibrated || !ui.hasDecCalibration)
                                Hint("两轴校准未完成，仅测画面 X/Y。开启赤纬导星并完成校准后可测赤经、赤纬和空程。", true)
                        }
                        BeichenSwitchRow("双轴高精度编码器", ui.setup.encoders, cb.onAssistantEncoders,
                            subtitle = "仅在赤经和赤纬轴均有高精度位置反馈时开启。按设备档案保存，只影响助手建议。")
                        if (allowBacklash) BeichenSwitchRow("追加赤纬空程测试", backlash, { backlash = it },
                            subtitle = "采样完成后主动移动赤纬轴，测试时长另计。先关闭赤道仪端的空程补偿。")
                        else if (!ui.output) Hint("导星输出已关闭，空程测试不可用。")
                    } else Panel("暂时无法测量") {
                        Hint(if (status.step == GuideStep.ACTIVE) "等待当前任务结束或导星重新锁定。"
                            else "需要先连接导星相机和赤道仪。")
                    }
                    else -> {
                        val r = ui.history.getOrNull(index)
                        if (r == null) Panel("还没有测量报告") { Hint("主动测量后，这里会保留本设备最近的三份记录。") }
                        else {
                            if (ui.history.size > 1) BeichenSegmentedControl(
                                ui.history.indices.map { if (it == 0) "最新" else "记录 ${it+1}" },
                                index, { index = it }, height = 40.dp)
                            Hint(if (r.createdAt > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(r.createdAt)) +
                                " · " + ui.profile.substringAfter('_').ifBlank { "默认设备" }
                                else "旧版记录 · 坐标轴和空程有效性未验证，仅供回看")
                            Advice(r, status, ui, cb)
                            Measurement(r)
                            BacklashPanel(r)
                        }
                    }
                }
            }
        }
        if (active) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BeichenButton("中止测量", cb.onAbortAssistant, Modifier.weight(1f), BeichenButtonVariant.DangerGhost, height = 44.dp)
            if (ui.remaining > 0) BeichenButton("结束采样", cb.onFinishSampling, Modifier.weight(1f),
                enabled = (ui.live?.samples ?: 0) >= 8 && (!ui.backlashPending || (ui.live?.durationSec ?: 0) >= 120),
                height = 44.dp)
        } else if (ui.tab == 1 && (ready || status.step != GuideStep.ACTIVE)) BeichenButton(
            if (!ready) status.action else if (guiding) "暂停导星并测量" else "开始测量",
            { if (ready) cb.onMeasure(times[selected], allowBacklash && backlash) else cb.onIntroAction(false) },
            Modifier.fillMaxWidth(), BeichenButtonVariant.Primary, height = 46.dp)
    }
}

@Composable
private fun PolarPanel(p: PolarEstimate) {
    var selected by rememberSaveable { mutableIntStateOf(2) }
    val targets = listOf(1, 3, 5, 10)
    Panel("已观测 ${p.seconds} 秒 · ${p.samples} 帧") {
        if (p.projectedArcMin != null) {
            Hint(p.assessment(targets[selected]), true)
            Metric("赤纬自然漂移", "%+.2f″/分".format(p.driftPerMin))
            Metric("当前方向投影", "%.1f′ ± %.1f′".format(p.projectedArcMin, p.uncertaintyArcMin))
            Metric("投影可信度", p.confidence)
            Metric("有效时角跨度", "%.1f°".format(p.spanDeg))
            Metric("极轴总偏差", if (p.totalArcMin == null) "数据不足"
                else "%.1f′ ± %.1f′".format(p.totalArcMin, p.totalUncertaintyArcMin))
            Hint("本次对准目标")
            BeichenSegmentedControl(targets.map { "$it′" }, selected, { selected = it }, height = 40.dp)
        }
        Hint(p.detail, true)
    }
}

@Composable
private fun Measurement(r: AssistantReport) {
    val x = if (r.calibrated) "RA" else "X"
    val y = if (r.calibrated) "Dec" else "Y"
    val legacy = r.createdAt == 0L
    fun px(v: Double) = "%.2f px  ·  %.2f″".format(v, v * r.pixelScale)
    Panel("${r.durationSec} 秒 · ${r.samples} 帧") {
        r.setup?.let {
            Hint(listOf(if (it.encoders) "高精度编码器" else "常规赤道仪",
                if (it.multiStar) "多星导星" else "单星导星",
                if (it.hardwareExposure) "硬件 Bin ${it.bin}" else "检星合并 ${it.detectBin}×${it.detectBin}").joinToString(" · "))
        }
        if (!legacy) Metric(if (r.setup?.hardwareExposure == false) "采样间隔" else "曝光间隔", "%.2f 秒".format(r.exposureMs / 1000.0))
        Metric("信噪比均值", "%.1f".format(r.meanSnr))
        if (!legacy) Metric("星点质量 / HFD", "%.0f  /  %.2f px".format(r.meanMass, r.meanHfd))
        Metric("像元比例", "%.2f″/px".format(r.pixelScale))
    }
    Panel(if (legacy) "残差 RMS" else "高频抖动 RMS") {
        Metric(x, px(r.raRmsPx))
        Metric(y, px(r.decRmsPx))
        Metric("合计", px(r.totalRmsPx))
    }
    Panel("漂移与峰值") {
        Metric("$x 每分钟", px(r.raDriftPxPerMin))
        Metric("$y 每分钟", px(r.decDriftPxPerMin))
        if (!legacy) {
            Metric("$x 最大偏移", px(r.raPeakPx))
            Metric("$y 最大偏移", px(r.decPeakPx))
            Metric("$x 峰峰值", px(r.raRangePx))
            if (r.setup != null) {
                Metric("$x 低通峰峰值", px(r.filteredRange))
                Metric("$x 最大帧间位移", px(r.raStep))
                Metric("$y 最大帧间位移", px(r.decStep))
            }
            Metric("$x 最大速度/秒", px(r.raMaxRate))
            Metric("$y 去漂移 RMS", px(r.decResidualRms))
            if (r.calibrated) {
                if (r.setup != null) Metric("赤纬短时散布", px(r.seeingPx))
                Metric("漂移限制曝光", r.driftExposureSec?.let { "%.1f 秒".format(it) } ?: "未检出漂移")
                r.projectedArcMin?.let {
                    Metric("极轴误差投影", "%.1f′".format(it))
                    Metric("漂移拟合标准误", "%.2f″/分".format(r.decSlopeError * r.pixelScale))
                    Hint("单方向估计，不能据此判断极轴已对准。")
                }
            }
        }
    }
}

@Composable
private fun BacklashPanel(r: AssistantReport) {
    val c = Beichen.colors
    Panel("赤纬空程") {
        when (r.backlashState) {
            "off" -> Hint("本次未启用")
            "failed" -> Hint("本次未测出有效空程", true)
            "valid" -> {
                Metric("换向延迟", "${r.backlashMs} ± ${r.backlashErrorMs} ms")
                Metric("对应位移", "%.2f px  ·  %.2f″".format(r.backlashPx, r.backlashPx * r.pixelScale))
            }
            else -> Hint("旧版记录 ${r.backlashMs} ms，有效性未知")
        }
        if (r.backlashNote.isNotBlank()) Hint(r.backlashNote)
        if (r.trace.size >= 2 && r.northSteps in 1 until r.trace.size) {
            val ideal = r.trace.indices.map { i ->
                r.trace[r.northSteps] * (r.northSteps - abs(i - r.northSteps)) / r.northSteps
            }
            val lo = minOf(ideal.min(), r.trace.min())
            val hi = maxOf(ideal.max(), r.trace.max())
            Canvas(Modifier.fillMaxWidth().height(110.dp).padding(4.dp)) {
                fun point(i: Int, v: Double) = Offset(size.width * i / r.trace.lastIndex,
                    size.height * (1 - ((v - lo) / (hi - lo).coerceAtLeast(0.1)).toFloat()))
                for (i in 1..r.trace.lastIndex) {
                    drawLine(c.textSecondary, point(i-1, ideal[i-1]), point(i, ideal[i]), 1.dp.toPx())
                    drawLine(c.accent, point(i-1, r.trace[i-1]), point(i, r.trace[i]), 2.dp.toPx())
                    drawCircle(c.accent, 2.dp.toPx(), point(i, r.trace[i]))
                }
            }
            Hint("亮线为实测，细线为无空程轨迹 · 每步 ${r.pulseMs} ms")
        }
    }
}

@Composable
private fun Advice(r: AssistantReport, status: GuideIntro, ui: AssistantUiState, cb: MainOverlayCallbacks) {
    if (r.createdAt == 0L) return
    Panel("参数建议") {
        if (r.backlashState == "failed") Hint("空程测试未完成，详见下方赤纬空程记录。", true)
        r.recommendations().forEach { Hint(it) }
        if (r.setup == null && r.sufficientData) {
            Metric("原报告 RA 最小移动", "%.2f px".format(r.raMinMove))
            Metric("原报告 DEC 最小移动", "%.2f px".format(r.decMinMove))
        }
        if (r.usable) {
            val enabled = !status.demo && status.calibrated && ui.hasDecCalibration &&
                r.fingerprint == ui.fingerprint && r.matches(ui.setup) &&
                status.state in listOf(GuideState.IDLE, GuideState.ERROR, GuideState.GUIDING)
            if (status.demo) Hint("演示报告仅供查看，不会修改实际导星参数。")
            else if (!enabled) Hint("当前为只读，请核对设备、校准、多星、编码器设置与任务状态。")
            if (r.suggestLowpass2 && ui.setup.decAlgo == 3) Hint("当前赤纬已使用低通2。")
            else if (r.suggestLowpass2) {
                Hint("可将赤纬从「抵抗切换」改为「低通2」，平滑短时抖动。")
                if (enabled && ui.setup.decAlgo == 4) BeichenButton(
                    "DEC 低通2 · 强度 80%% · %.2f px".format(r.decMinMove),
                    { cb.onApplyAssistant(r, "lowpass2") }, Modifier.fillMaxWidth(), height = 44.dp)
            }
            listOf("RA" to ui.raMin, "DEC" to ui.decMin).forEach { (axis, current) ->
                val target = if (axis == "RA") r.raMinMove else r.decMinMove
                Metric("$axis 最小移动", "%.2f px".format(target))
                if (enabled && current != null) BeichenButton(
                    if (current == target) "已应用" else "应用到 $axis · 当前 %.2f px".format(current),
                    { cb.onApplyAssistant(r, axis) }, Modifier.fillMaxWidth(), enabled = current != target, height = 42.dp)
                else if (current == null) Hint("当前 $axis 算法没有最小移动量参数。")
            }
            if (enabled && r.canApplyBacklash && ui.setup.decAlgo != 0) BeichenButton("应用空程补偿 · ${ui.backlash} → ${r.compensationMs} ms",
                { cb.onApplyAssistant(r, "backlash") }, Modifier.fillMaxWidth(),
                enabled = ui.backlash != r.compensationMs, height = 42.dp)
        }
    }
}
