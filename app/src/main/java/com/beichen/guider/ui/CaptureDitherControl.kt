package com.beichen.guider.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.guide.CaptureDither
import com.beichen.guider.guide.DitherOptions
import com.beichen.guider.ui.components.*
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 两种主相机共用配置。正在执行的连拍不随界面修改而改变。 */
internal fun captureDither(context: Context, total: Int, status: (String) -> Unit): CaptureDither {
    val options = Prefs(context).ditherOptions
    val engine = Core.engine
    if (engine == null || Core.client.demoMode) {
        return CaptureDither(options, total, { error("请先连接设备并开始真实导星，或关闭连拍抖动") },
            { error("导星不可用") })
    }
    return engine.capturePlan(options, total) { message ->
        withContext(Dispatchers.Main.immediate) { status(message) }
    }
}

@Composable
internal fun CaptureDitherControl(enabled: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { Prefs(context) }
    var options by remember(prefs) { mutableStateOf(prefs.ditherOptions) }
    DisposableEffect(prefs) {
        val sp = context.getSharedPreferences("guider_prefs", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith("burst_dither")) options = prefs.ditherOptions
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        onDispose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var show by remember { mutableStateOf(false) }
    val text = if (options.enabled) "导星抖动 · 每 ${options.every} 张" else "导星抖动 · 关闭"
    BeichenButton(text, { show = true }, modifier, enabled = enabled)
    if (!show || !enabled) return
    var active by remember { mutableStateOf(options.enabled) }
    var every by remember { mutableStateOf(options.every.toString()) }
    var amount by remember { mutableStateOf(options.amount.toString()) }
    var raOnly by remember { mutableStateOf(options.raOnly) }
    var pixels by remember { mutableStateOf(options.pixels.toString()) }
    var seconds by remember { mutableStateOf(options.seconds.toString()) }
    var timeout by remember { mutableStateOf(options.timeout.toString()) }
    val error = when {
        !active -> null
        (every.toIntOrNull() ?: 0) !in 1..999 -> "每组应为 1–999 张"
        (amount.toDoubleOrNull() ?: 0.0) !in 0.5..30.0 -> "幅度应为 0.5–30 导星像素"
        (pixels.toDoubleOrNull() ?: 0.0) !in 0.1..10.0 -> "误差上限应为 0.1–10 导星像素"
        (seconds.toIntOrNull() ?: 0) !in 1..120 -> "稳定时长应为 1–120 秒"
        (timeout.toIntOrNull() ?: 0) !in 5..600 || timeout.toInt() <= seconds.toInt() ->
            "超时应为 5–600 秒，并长于稳定时长"
        else -> null
    }
    val c = Beichen.colors
    ConsoleDialog({ show = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 12.dp).widthIn(max = 460.dp).fillMaxWidth(),
            shape = RoundedCornerShape(16.dp), color = c.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BeichenSwitchRow("连拍时抖动", active, { active = it },
                    subtitle = "单反与天文主相机共用。只在两组亮场之间移动，需已开始导星。")
                if (active) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadInput("每组张数", every, Modifier.weight(1f), false, false) { every = it }
                        KeypadInput("幅度（导星 px）", amount, Modifier.weight(1f), false) { amount = it }
                    }
                    BeichenSwitchRow("仅赤经方向", raOnly, { raOnly = it },
                        subtitle = "未校准赤纬或未启用双向赤纬修正时，自动仅沿赤经移动。")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KeypadInput("误差上限（px）", pixels, Modifier.weight(1f), false) { pixels = it }
                        KeypadInput("稳定（秒）", seconds, Modifier.weight(1f), false, false) { seconds = it }
                        KeypadInput("超时（秒）", timeout, Modifier.weight(1f), false, false) { timeout = it }
                    }
                    Text(error ?: "连续稳定后才开下一次快门。超时或导星停止会中止连拍。拍暗场、平场时请关闭。",
                        color = if (error == null) c.textSecondary else c.warn, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton("取消", { show = false }, Modifier.weight(1f))
                    BeichenButton("保存抖动设置", {
                        prefs.ditherOptions = if (active) DitherOptions(true, every.toInt(), amount.toDouble(),
                            raOnly, pixels.toDouble(), seconds.toInt(), timeout.toInt()) else options.copy(enabled = false)
                        show = false
                    }, Modifier.weight(1f), BeichenButtonVariant.Primary, enabled = error == null)
                }
            }
        }
    }
}
