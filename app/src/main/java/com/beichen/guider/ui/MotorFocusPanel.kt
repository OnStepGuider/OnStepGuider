package com.beichen.guider.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.focus.FocusProgress
import com.beichen.guider.focus.FocusSubject
import com.beichen.guider.onstep.FocusUnit
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.HoldActionButton
import com.beichen.guider.ui.components.MountStop
import com.beichen.guider.ui.components.console
import com.beichen.guider.ui.theme.Beichen

@Composable
private fun FocusUnitRow(
    motor: MotorFocusController, enabled: Boolean, controls: @Composable (Modifier) -> Unit,
) {
    @Composable fun picker(modifier: Modifier) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("位移单位", color = Beichen.colors.textSecondary, fontSize = 11.sp)
            for (unit in FocusUnit.entries) {
                BeichenButton(unit.label, { motor.selectUnit(unit) }, Modifier.weight(1f),
                    if (unit == motor.unit) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                    enabled = enabled, height = 34.dp, horizontalPadding = 2.dp)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 380.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                controls(Modifier.weight(1f))
                picker(Modifier.width(168.dp))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                controls(Modifier.fillMaxWidth())
                picker(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun MotorFocusActions(enabled: Boolean = true, autoEnabled: Boolean = enabled) {
    val host = LocalContext.current.console() ?: return
    val motor = host.motorFocus
    val amounts = motor.amounts
    val symbol = motor.unit.symbol
    val c = Beichen.colors
    var auto by remember { mutableStateOf(false) }
    val idle = enabled && !motor.busy
    val ranges = listOf(1, 5, 10, 25, 50)
    val gap = Arrangement.spacedBy(6.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = gap) {
        @Composable fun RowScope.coarse(positive: Boolean) {
            // 按下后保持本按钮可用。改变 pointerInput 的 enabled 会取消正在进行的手势。
            HoldActionButton(if (positive) "粗调 +" else "粗调 −",
                { motor.hold(positive) }, { motor.release(positive) }, Modifier.weight(1f),
                height = 42.dp, enabled = enabled && (!motor.busy || motor.holding == positive))
        }
        @Composable fun RowScope.fine(positive: Boolean) {
            val amount = amounts.fine
            BeichenButton(if (positive) "细调 +$amount $symbol" else "细调 −$amount $symbol",
                { motor.adjust(if (positive) amount else -amount) }, Modifier.weight(1f),
                enabled = idle, height = 42.dp, horizontalPadding = 2.dp)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 312.dp) {
                Row(horizontalArrangement = gap) { coarse(false); fine(false); fine(true); coarse(true) }
            } else {
                Column(verticalArrangement = gap) {
                    Row(horizontalArrangement = gap) { coarse(false); coarse(true) }
                    Row(horizontalArrangement = gap) { fine(false); fine(true) }
                }
            }
        }
        FocusUnitRow(motor, idle) { modifier ->
            Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                Text("细调量", color = c.textSecondary, fontSize = 11.sp)
                BeichenSegmentedControl(ranges.map(Int::toString), ranges.indexOf(amounts.fine),
                    { if (idle) { amounts.fine = ranges[it]; motor.clear() } }, Modifier.weight(1f), height = 36.dp)
            }
        }
        Row(horizontalArrangement = gap) {
            BeichenButton("自动调焦", { motor.clear(); auto = true }, Modifier.weight(1f),
                enabled = autoEnabled && !motor.busy, horizontalPadding = 1.dp)
            BeichenButton("停止调焦", motor::stop, Modifier.weight(1f),
                BeichenButtonVariant.Danger, horizontalPadding = 1.dp)
        }
        val p = motor.progress
        Text(if (auto || p.message.isBlank()) "按住粗调，松手停 · 点按细调" else p.message,
            color = if (p.failure) c.warn else c.textSecondary, fontSize = 11.sp, lineHeight = 15.sp)
    }
    if (auto) {
        DisposableEffect(motor) { onDispose { motor.cancel() } }
        fun close() {
            if (motor.busy) motor.cancel() else auto = false
        }
        Dialog(onDismissRequest = ::close, properties = DialogProperties(
            dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        )) {
            // 扫描时收起参数区。保持窗口铺满可用空间，避免复拍后按钮被旧窗口高度裁掉。
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(Modifier.safeDrawingPadding().padding(10.dp).widthIn(max = 660.dp).fillMaxWidth()
                    .background(c.surface, RoundedCornerShape(20.dp)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                        Text("自动调焦", Modifier.weight(1f), color = c.textPrimary,
                            fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        BeichenButton(if (motor.busy) "停止调焦" else "完成", ::close,
                            variant = if (motor.busy) BeichenButtonVariant.Danger else BeichenButtonVariant.Tonal)
                        MountStop(compact = true)
                    }
                    val p = motor.progress
                    val stars = motor.subject == FocusSubject.STARS
                    val info = p.message.ifEmpty {
                        if (stars) "先粗调至中心能看到至少 3 颗星。HFR 越小，星点越紧凑。"
                        else "把静止的文字、窗框等对准画面中央，固定曝光。清晰度越高越好。"
                    }
                    Text(info, color = if (p.failure) c.warn else c.accent, fontSize = 13.sp, lineHeight = 17.sp)
                    val scroll = rememberScrollState()
                    LaunchedEffect(motor.busy, motor.subject) { scroll.scrollTo(0) }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!motor.busy) FocusUnitRow(motor, enabled = true) { modifier ->
                            Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (subject in FocusSubject.entries) {
                                    BeichenButton(if (subject == FocusSubject.STARS) "星点" else "普通物体",
                                        { motor.selectSubject(subject) }, Modifier.weight(1f),
                                        if (subject == motor.subject) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                                        height = 34.dp)
                                }
                            }
                        }
                        if (p.samples.isNotEmpty() || motor.busy) FocusPlot(p, motor.unit)
                        if (!motor.busy) {
                            val dslr by Core.polarDslr.collectAsState()
                            val camera = when {
                                Core.client.demoMode -> "演示模式 · 使用模拟设备"
                                host.mainAstro != null -> "天文主相机 · 使用当前曝光和增益，测焦帧不保存"
                                host.mainUvc != null -> "UVC 主相机 · 仅在主相机页使用实时画面"
                                dslr?.directRaw == true -> "D5100 · 直读 RAW14，沿用当前增益"
                                dslr != null -> "单反 / 微单 · 请用 M 档和 MF，测焦将停止取景并设置快门，可能存片"
                                else -> "请先在主相机页连接相机"
                            }
                            Text(camera, color = c.textPrimary, fontSize = 12.sp, lineHeight = 16.sp)
                            if (dslr != null && !Core.client.demoMode && host.mainAstro == null && host.mainUvc == null) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("快门", color = c.textSecondary, fontSize = 12.sp)
                                    for (ms in if (stars) listOf(100, 250, 500, 1000, 2000, 4000) else listOf(1, 2, 4, 8, 20, 100)) {
                                        BeichenButton(if (ms >= 1000) "${ms / 1000}s" else "1/${1000 / ms}",
                                            { motor.setExposure(ms) }, Modifier.weight(1f),
                                            if (ms == motor.exposureMs) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                                            horizontalPadding = 1.dp, height = 34.dp)
                                    }
                                }
                            }
                        }
                        if (!motor.busy) {
                            val steps = listOf(10, 25, 50, 100, 200)
                            val waits = listOf(500, 1000, 2000, 4000)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                                Text("步长（$symbol）", color = c.textSecondary, fontSize = 12.sp)
                                BeichenSegmentedControl(steps.map(Int::toString), steps.indexOf(amounts.step),
                                    { amounts.step = steps[it]; motor.clear() }, Modifier.weight(1f))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                                Text("每步等待", color = c.textSecondary, fontSize = 12.sp)
                                BeichenSegmentedControl(listOf("0.5 s", "1 s", "2 s", "4 s"), waits.indexOf(amounts.waitMs),
                                    { amounts.waitMs = waits[it]; motor.clear() }, Modifier.weight(1f))
                            }
                            Text("共拍 9 帧，仅凭画面验焦。若拍摄时仍在移动，请延长每步等待。失败后不自动回位。",
                                color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    }
                    if (!motor.busy) Text("扫描前请关闭温补，确认两侧各有至少 ${amounts.step * 3} $symbol 的余量。",
                        color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                    if (!motor.busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton("试拍测焦", { motor.scan(true) }, Modifier.weight(1f))
                        BeichenButton("开始扫描", { motor.scan(false) }, Modifier.weight(1f), BeichenButtonVariant.Primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun FocusPlot(progress: FocusProgress, unit: FocusUnit) {
    val c = Beichen.colors
    val points = progress.samples
    val last = points.lastOrNull()
    Text(if (last == null) "等待主相机测量" else buildString {
        append("第 ${points.size} 点 · ${last.summary()}")
        progress.fit?.let { fit ->
            append("  ·  拟合偏移 ${fit.target} ${unit.symbol}")
            fit.r2?.let { append("  ·  R² %.3f".format(it)) }
        }
    }, color = c.textSecondary, fontSize = 12.sp)
    Canvas(Modifier.fillMaxWidth().height(82.dp)
        .background(c.surfaceElevated, RoundedCornerShape(12.dp)).padding(11.dp)) {
        val dx = size.width / 6
        repeat(7) { drawLine(c.border, Offset(it * dx, 0f), Offset(it * dx, size.height)) }
        if (points.isEmpty()) return@Canvas
        val min = points.minOf { it.value }
        val span = (points.maxOf { it.value } - min).coerceAtLeast(0.1)
        val xy = points.mapIndexed { i, p -> Offset(i * dx, size.height * (1 - (p.value - min) / span).toFloat()) }
        xy.zipWithNext { a, b -> drawLine(c.accent, a, b, 2.dp.toPx()) }
        xy.forEach { drawCircle(c.accent, 3.dp.toPx(), it) }
        progress.fit?.let {
            val x = size.width * (it.target - points.first().position) / (points.last().position - points.first().position)
            drawLine(c.ok, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
        }
    }
}
