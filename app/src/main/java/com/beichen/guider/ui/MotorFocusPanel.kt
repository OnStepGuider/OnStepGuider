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
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.MountStop
import com.beichen.guider.ui.components.console
import com.beichen.guider.ui.theme.Beichen

@Composable
internal fun MotorFocusActions(enabled: Boolean = true, onDismiss: () -> Unit = {}) {
    val host = LocalContext.current.console() ?: return
    val motor = host.motorFocus
    var auto by remember { mutableStateOf<Boolean?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (scan in listOf(false, true)) {
            BeichenButton(if (scan) "自动调焦" else "细调焦", {
                motor.clear()
                auto = scan
            }, Modifier.weight(1f), enabled = enabled && !motor.busy, horizontalPadding = 2.dp)
        }
    }
    auto?.let { scan ->
        DisposableEffect(motor) { onDispose { motor.cancel() } }
        fun close() {
            if (motor.busy) motor.cancel() else {
                auto = null
                onDismiss()
            }
        }
        Dialog(onDismissRequest = ::close, properties = DialogProperties(
            dismissOnClickOutside = false, usePlatformDefaultWidth = false,
        )) {
            val c = Beichen.colors
            Column(Modifier.padding(10.dp).widthIn(max = 660.dp).fillMaxWidth()
                .background(c.surface, RoundedCornerShape(20.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (tab in listOf(false, true)) {
                        BeichenButton(if (tab) "自动调焦" else "细调焦", {
                            if (tab != scan) motor.clear()
                            auto = tab
                        }, Modifier.weight(1f), if (tab == scan) BeichenButtonVariant.Primary else BeichenButtonVariant.Ghost,
                            enabled = !motor.busy, horizontalPadding = 2.dp)
                    }
                    BeichenButton(if (motor.busy) "停止调焦" else "完成", ::close, Modifier.weight(1f),
                        if (motor.busy) BeichenButtonVariant.Danger else BeichenButtonVariant.Tonal, horizontalPadding = 2.dp)
                    MountStop(compact = true)
                }
                val p = motor.progress
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.position?.let { "位置 $it µm" } ?: "位置 —", Modifier.weight(1f),
                        color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(p.range?.let { "行程 ${it.first} – ${it.last} µm" } ?: "OnStep",
                        color = c.textSecondary, fontSize = 12.sp)
                }
                val stars = motor.subject == FocusSubject.STARS
                val idleInfo = p.message.ifEmpty {
                    if (!scan) "先读取位置和行程，再选择每次移动的距离。"
                    else if (stars) "先粗调至中心能看到至少 3 颗星。HFR 越小，星点越紧凑。"
                    else "把静止的文字、窗框等对准画面中央，固定曝光。清晰度越高越好。"
                }
                Text(idleInfo, color = if (p.failure) c.warn else c.accent, fontSize = 13.sp, lineHeight = 17.sp)
                val scroll = rememberScrollState()
                LaunchedEffect(scan, motor.busy, motor.subject) { scroll.scrollTo(0) }
                Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (scan && !motor.busy) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (subject in FocusSubject.entries) {
                            BeichenButton(if (subject == FocusSubject.STARS) "星点" else "普通物体",
                                { motor.selectSubject(subject) }, Modifier.weight(1f),
                                if (subject == motor.subject) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                                height = 34.dp)
                        }
                    }
                    if (scan && (p.samples.isNotEmpty() || motor.busy)) FocusPlot(p)
                    if (scan && !motor.busy) {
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
                    if (!scan || !motor.busy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (scan) "步长 · µm" else "每次移动 · µm", color = c.textSecondary, fontSize = 12.sp)
                            for (n in if (scan) listOf(10, 25, 50, 100, 200) else listOf(1, 5, 10, 25, 50)) {
                                val selected = n == if (scan) motor.step else motor.fine
                                BeichenButton("$n", {
                                    if (scan) { motor.step = n; motor.clear() } else motor.fine = n
                                },
                                    Modifier.weight(1f), if (selected) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                                    enabled = !motor.busy, horizontalPadding = 2.dp, height = 34.dp)
                            }
                        }
                        if (scan) Text("扫描 ±${motor.step * 3} µm · 试拍、7 点扫描及复拍共 9 帧。测焦失败时尝试回位，手动停止不回位。",
                            color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                }
                if (!scan || !motor.busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (scan) {
                        BeichenButton("试拍测焦", { motor.scan(true) }, Modifier.weight(1f))
                        BeichenButton("开始扫描", { motor.scan(false) }, Modifier.weight(1f), BeichenButtonVariant.Primary)
                    } else {
                        BeichenButton("读取位置", { motor.adjust(0) }, Modifier.weight(1f), enabled = !motor.busy, horizontalPadding = 2.dp)
                        BeichenButton("缩回 ${motor.fine} µm", { motor.adjust(-motor.fine) }, Modifier.weight(1f), enabled = !motor.busy, horizontalPadding = 2.dp)
                        BeichenButton("伸出 ${motor.fine} µm", { motor.adjust(motor.fine) }, Modifier.weight(1f), enabled = !motor.busy, horizontalPadding = 2.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun FocusPlot(progress: FocusProgress) {
    val c = Beichen.colors
    val points = progress.samples
    val last = points.lastOrNull()
    Text(if (last == null) "等待主相机测量" else buildString {
        append("第 ${points.size} 点 · ${last.summary()}")
        progress.fit?.let { fit ->
            append("  ·  拟合焦点 ${fit.target} µm")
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
