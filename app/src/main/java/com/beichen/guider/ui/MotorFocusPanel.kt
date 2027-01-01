package com.beichen.guider.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

private enum class FocusPage(val title: String) {
    FINE("细调设置"), AUTO("自动调焦"), SCAN("扫描设置")
}

@Composable
internal fun MotorFocusActions(enabled: Boolean = true, autoEnabled: Boolean = enabled) {
    val motor = LocalContext.current.console()?.motorFocus ?: return
    val c = Beichen.colors
    var page by remember { mutableStateOf<FocusPage?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            if (maxWidth >= 312.dp * scale) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FocusPair(motor, enabled, Modifier.weight(1f))
                    FocusPair(motor, enabled, Modifier.weight(1f)) { page = FocusPage.FINE }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FocusPair(motor, enabled, Modifier.fillMaxWidth())
                    FocusPair(motor, enabled, Modifier.fillMaxWidth()) { page = FocusPage.FINE }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BeichenButton("自动调焦", { motor.clear(); page = FocusPage.AUTO }, Modifier.weight(1f),
                enabled = autoEnabled && !motor.busy, height = 40.dp, horizontalPadding = 2.dp)
            BeichenButton("停止调焦", motor::stop, Modifier.weight(1f),
                BeichenButtonVariant.Danger, height = 40.dp, horizontalPadding = 2.dp)
        }
        val progress = motor.progress
        if (page == null && progress.message.isNotBlank() && (motor.holding == null || progress.failure)) {
            Text(progress.message, color = if (progress.failure) c.warn else c.textSecondary,
                fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
    page?.let { FocusDialog(motor, it) { next -> page = next } }
}

/** 正负键位置固定。粗调按住才移动，只有细调中间的数值可打开设置。 */
@Composable
private fun FocusPair(
    motor: MotorFocusController, enabled: Boolean, modifier: Modifier, onSettings: (() -> Unit)? = null,
) {
    val c = Beichen.colors
    val idle = enabled && !motor.busy
    val fine = onSettings != null
    val amount = motor.amounts.fine
    val symbol = motor.unit.symbol
    @Composable fun RowScope.move(positive: Boolean) {
        val sign = if (positive) "+" else "−"
        val key = Modifier.weight(1f).semantics {
            contentDescription = if (fine) "细调 $sign$amount $symbol" else "粗调 $sign"
        }
        if (fine) {
            BeichenButton(sign, { motor.adjust(if (positive) amount else -amount) }, key,
                enabled = idle, height = 46.dp, horizontalPadding = 0.dp, fontSize = 21.sp)
        } else {
            // 长按中保持原键可用，否则重组会取消手势。
            HoldActionButton(sign, { motor.hold(positive) }, { motor.release(positive) }, key,
                height = 46.dp, fontSize = 21.sp, enabled = enabled && (!motor.busy || motor.holding == positive))
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        move(false)
        val center = Modifier.widthIn(min = 62.dp).heightIn(min = 46.dp)
        Column(if (onSettings == null) center else center.clip(RoundedCornerShape(10.dp))
            .semantics { contentDescription = "细调设置"; stateDescription = "$amount $symbol" }
            .clickable(enabled = idle, role = Role.Button, onClick = onSettings),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(if (fine) "细调" else "粗调", color = c.textPrimary, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, lineHeight = 17.sp)
            if (fine) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$amount $symbol", color = c.accent, fontSize = 12.sp, lineHeight = 16.sp)
                    Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(15.dp), tint = c.accent)
                }
            } else {
                Text(if (motor.holding == null) "按住移动" else "松手停止",
                    color = c.textSecondary, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
        move(true)
    }
}

@Composable
private fun FocusDialog(motor: MotorFocusController, page: FocusPage, navigate: (FocusPage?) -> Unit) {
    val host = LocalContext.current.console() ?: return
    val c = Beichen.colors
    val amounts = motor.amounts
    val symbol = motor.unit.symbol
    val stars = motor.subject == FocusSubject.STARS
    val p = motor.progress
    val reviewing = page == FocusPage.AUTO && !motor.busy && p.samples.isNotEmpty()
    val dslr by Core.polarDslr.collectAsState()
    val camera = when {
        Core.client.demoMode -> "演示模式 · 模拟设备"
        host.mainAstro != null -> "天文主相机 · 沿用曝光和增益，不保存测焦帧"
        host.mainUvc != null -> "UVC · 请在主相机页保持实时预览"
        dslr?.directRaw == true -> "D5100 · RAW14 直读，沿用当前增益"
        dslr != null -> "使用 M 档和 MF。测焦将停止取景、设置快门，可能存片。"
        else -> "请先在主相机页连接相机"
    }
    val showShutter = dslr != null && !Core.client.demoMode && host.mainAstro == null && host.mainUvc == null
    if (page != FocusPage.FINE) DisposableEffect(motor) { onDispose { motor.cancel() } }
    fun close() {
        when {
            motor.busy -> motor.cancel()
            page == FocusPage.SCAN -> navigate(FocusPage.AUTO)
            else -> navigate(null)
        }
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(
        dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp),
            contentAlignment = Alignment.Center) {
            val short = maxHeight < 352.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val compact = short || reviewing
            Column(Modifier.widthIn(max = if (page == FocusPage.FINE) 376.dp else 510.dp).fillMaxWidth()
                .background(c.surface, RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(page.title, Modifier.weight(1f), color = c.textPrimary,
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    BeichenButton(if (motor.busy) "停止调焦" else "完成", ::close,
                        variant = if (motor.busy) BeichenButtonVariant.Danger else BeichenButtonVariant.Ghost)
                    MountStop(compact = true)
                }
                val scroll = rememberScrollState()
                LaunchedEffect(page, motor.busy, motor.subject) { scroll.scrollTo(0) }
                Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
                    when {
                        motor.busy -> {
                            Text(p.message, color = if (p.failure) c.warn else c.accent, fontSize = 14.sp)
                            if (p.samples.isNotEmpty()) FocusPlot(p, motor.unit)
                        }
                        page != FocusPage.AUTO -> FocusSettings(motor, page == FocusPage.FINE, showShutter)
                        else -> {
                            BeichenSegmentedControl(listOf("星点", "普通物体"), if (stars) 0 else 1,
                                { motor.selectSubject(if (it == 0) FocusSubject.STARS else FocusSubject.OBJECT) },
                                height = 40.dp)
                            Text(p.message.ifBlank {
                                if (stars) "先粗调，让画面中央至少有 3 颗清晰的星。"
                                else "固定曝光，将文字或窗框等细节放在画面中央。"
                            }, color = when {
                                p.failure -> c.warn
                                p.message.isNotBlank() -> c.accent
                                else -> c.textPrimary
                            }, fontSize = 13.sp, lineHeight = 18.sp)
                            if (reviewing) FocusPlot(p, motor.unit, sideBySide = short)
                            if (!reviewing || (showShutter && dslr?.directRaw != true)) {
                                Text(camera, color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                            }
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(c.surfaceElevated).clickable { navigate(FocusPage.SCAN) }
                                .heightIn(min = 44.dp).padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("扫描设置", color = c.textPrimary, fontSize = 13.sp)
                                val exposure = if (showShutter) " · 快门 ${shutterLabel(motor.exposureMs)}" else ""
                                Text("${amounts.step} $symbol · 等待 ${waitLabel(amounts.waitMs)}$exposure",
                                    Modifier.weight(1f).padding(horizontal = 6.dp), color = c.textSecondary,
                                    textAlign = TextAlign.End, fontSize = 12.sp)
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                                    Modifier.size(18.dp), tint = c.textSecondary)
                            }
                        }
                    }
                }
                if (!motor.busy && page == FocusPage.AUTO) {
                    Text("先关闭温补，两侧各留 ${amounts.step * 3} $symbol。扫描失败不会自动回位。",
                        color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeichenButton("试拍测焦", { motor.scan(true) }, Modifier.weight(1f), height = 42.dp)
                        BeichenButton("开始扫描", { motor.scan(false) }, Modifier.weight(1f),
                            BeichenButtonVariant.Primary, height = 42.dp)
                    }
                }
            }
        }
    }
}

private fun shutterLabel(ms: Int) = if (ms >= 1000) "${ms / 1000} s" else "1/${1000 / ms}"
private fun waitLabel(ms: Int) = if (ms < 1000) "0.5 s" else "${ms / 1000} s"

@Composable
private fun FocusSettings(motor: MotorFocusController, fine: Boolean, showShutter: Boolean) {
    val amounts = motor.amounts
    val c = Beichen.colors
    @Composable fun choices(label: String, labels: List<String>, selected: Int, pick: (Int) -> Unit) {
        val select = { index: Int -> if (!motor.busy && index != selected) pick(index) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            if (!fine && maxWidth >= 438.dp * scale) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.width(96.dp * scale), color = c.textSecondary, fontSize = 12.sp)
                    BeichenSegmentedControl(labels, selected, select, Modifier.weight(1f), height = 40.dp)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, color = c.textSecondary, fontSize = 12.sp)
                    BeichenSegmentedControl(labels, selected, select, height = 40.dp)
                }
            }
        }
    }
    val units = FocusUnit.entries
    choices("位移单位", units.map { it.label }, units.indexOf(motor.unit)) { motor.selectUnit(units[it]) }
    if (fine) {
        val ranges = listOf(1, 5, 10, 25, 50)
        choices("细调量（${motor.unit.symbol}）", ranges.map(Int::toString), ranges.indexOf(amounts.fine)) {
            amounts.fine = ranges[it]
            motor.clear()
        }
    } else {
        val steps = listOf(10, 25, 50, 100, 200)
        val waits = listOf(500, 1000, 2000, 4000)
        choices("扫描步长（${motor.unit.symbol}）", steps.map(Int::toString), steps.indexOf(amounts.step)) {
            amounts.step = steps[it]
            motor.clear()
        }
        choices("每步等待", waits.map(::waitLabel), waits.indexOf(amounts.waitMs)) {
            amounts.waitMs = waits[it]
            motor.clear()
        }
        if (showShutter) {
            val speeds = if (motor.subject == FocusSubject.STARS) listOf(100, 250, 500, 1000, 2000, 4000)
                else listOf(1, 2, 4, 8, 20, 100)
            choices("快门", speeds.map(::shutterLabel), speeds.indexOf(motor.exposureMs)) {
                motor.setExposure(speeds[it])
            }
        }
        Text("共拍 9 帧，按画面验焦。若拍摄时电机仍在移动，请延长每步等待。",
            color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
    }
    if (motor.unit == FocusUnit.MICRONS) Text("使用微米前，请先在 OnStep 标定每微米步数。",
        color = c.warn, fontSize = 12.sp, lineHeight = 16.sp)
}

@Composable
private fun FocusPlot(progress: FocusProgress, unit: FocusUnit, sideBySide: Boolean = false) {
    val c = Beichen.colors
    val points = progress.samples
    val last = points.lastOrNull() ?: return
    val summary = buildString {
        append("第 ${points.size} 点 · ${last.summary()}")
        progress.fit?.let { fit ->
            append("  ·  拟合偏移 ${fit.target} ${unit.symbol}")
            fit.r2?.let { append("  ·  R² %.3f".format(it)) }
        }
    }
    if (sideBySide) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(summary, Modifier.weight(1f), color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
            FocusGraph(progress, Modifier.weight(1f).height(48.dp))
        }
    } else {
        Text(summary, color = c.textSecondary, fontSize = 12.sp)
        FocusGraph(progress, Modifier.fillMaxWidth().height(62.dp))
    }
}

@Composable
private fun FocusGraph(progress: FocusProgress, modifier: Modifier) {
    val c = Beichen.colors
    val points = progress.samples
    Canvas(modifier
        .background(c.surfaceElevated, RoundedCornerShape(12.dp)).padding(11.dp)) {
        val dx = size.width / 6
        repeat(7) { drawLine(c.border, Offset(it * dx, 0f), Offset(it * dx, size.height)) }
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
