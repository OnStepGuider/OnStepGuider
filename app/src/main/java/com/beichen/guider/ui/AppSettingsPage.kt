package com.beichen.guider.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.dslr.FrelitRaw
import com.beichen.guider.dslr.RawStretch
import com.beichen.guider.dslr.StretchMode
import com.beichen.guider.observing.ObservingOptions
import com.beichen.guider.observing.ThermalMode
import com.beichen.guider.observing.WorkspaceMode
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.KeypadInput
import com.beichen.guider.ui.theme.Beichen

@Composable
internal fun AppSettingsPage(
    options: ObservingOptions,
    ink: HorizonInk,
    save: (ObservingOptions.() -> ObservingOptions) -> Unit,
) {
    val pipAvailable = LocalContext.current.canShowGuidePip()
    val columnGap = Arrangement.spacedBy(12.dp)

    @Composable
    fun section(title: String, content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(ink.panel)
            .padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, color = ink.primary,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }

    @Composable
    fun hint(text: String) {
        Text(text, color = ink.secondary, fontSize = 12.sp, lineHeight = 17.sp)
    }

    @Composable
    fun toggle(title: String, description: String, value: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = change),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = ink.primary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                hint(description)
            }
            Switch(checked = value, enabled = enabled, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = ink.accent, checkedThumbColor = ink.background,
                    uncheckedBorderColor = ink.stroke, uncheckedThumbColor = ink.secondary,
                    uncheckedTrackColor = ink.background))
        }
    }

    @Composable
    fun backgroundControls() {
        section("后台导星") {
            toggle("实时通知", "关闭后仅保留后台服务通知", options.liveUpdates) {
                save { copy(liveUpdates = it) }
            }
            HorizontalDivider(color = ink.stroke)
            toggle("切后台自动画中画", if (pipAvailable) "USB 导星或校准时自动打开小窗" else "当前设备不支持画中画",
                options.autoPip && pipAvailable, pipAvailable) { save { copy(autoPip = it) } }
        }
        section("智能温控") {
            val modes = listOf(ThermalMode.AUTO, ThermalMode.PERFORMANCE, ThermalMode.SAVER)
            BeichenSegmentedControl(listOf("自动", "性能优先", "节能优先"), modes.indexOf(options.thermal),
                { save { copy(thermal = modes[it]) } }, Modifier.fillMaxWidth(), height = 40.dp)
            hint(when (options.thermal) {
                ThermalMode.AUTO -> "根据手机发热程度调整预览和星图刷新率"
                ThermalMode.PERFORMANCE -> "优先保持画面流畅，严重发热时仍会降载"
                ThermalMode.SAVER -> "降低预览和星图刷新率，导星采样和拍摄不变"
            })
        }
    }

    @Composable
    fun displayControls() {
        section("默认导星布局") {
            val modes = listOf(WorkspaceMode.AUTO, WorkspaceMode.GUIDE, WorkspaceMode.OVERVIEW)
            BeichenSegmentedControl(listOf("自动", "经典", "工作台"), modes.indexOf(options.workspace),
                { save { copy(workspace = modes[it]) } }, Modifier.fillMaxWidth(), height = 40.dp)
            hint(when (options.workspace) {
                WorkspaceMode.AUTO -> "小屏显示完整导星，大屏自动进入工作台"
                WorkspaceMode.GUIDE -> "直接进入选星、校准和导星控制页"
                WorkspaceMode.OVERVIEW -> "同时查看两路相机、导星曲线和拍摄进度"
            })
        }
        section("D5100 预览拉伸") {
            val raw = options.stretch
            val modes = listOf(StretchMode.AUTO, StretchMode.LINEAR, StretchMode.MANUAL)
            BeichenSegmentedControl(listOf("自动", "线性", "手动"), modes.indexOf(raw.mode),
                { save { copy(stretch = stretch.copy(mode = modes[it])) } }, Modifier.fillMaxWidth(), height = 40.dp)
            hint(when (raw.mode) {
                StretchMode.AUTO -> "根据天光和噪声提亮星点，避免背景发白"
                StretchMode.LINEAR -> "按 0–16383 原值显示，暗星可能不明显"
                StretchMode.MANUAL -> "固定黑白点和伽马，连续拍摄时保持相同亮度映射"
            })
            if (raw.mode == StretchMode.MANUAL) {
                ManualStretch(raw, ink) { save { copy(stretch = it) } }
            }
            HorizontalDivider(color = ink.stroke)
            hint("仅影响 FReLIT 取景和新 JPEG，FITS 和解算不变")
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 580.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val scroll = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)
        if (wide) {
            Row(scroll, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = columnGap) { backgroundControls() }
                Column(Modifier.weight(1f), verticalArrangement = columnGap) { displayControls() }
            }
        } else {
            Column(scroll, verticalArrangement = columnGap) { backgroundControls(); displayControls() }
        }
    }
}

@Composable
private fun ManualStretch(raw: RawStretch, ink: HorizonInk, save: (RawStretch) -> Unit) {
    var error by remember(raw) { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KeypadInput("黑点", raw.black.toString(), Modifier.weight(1f), allowSign = false, allowDecimal = false) {
            val value = it.toIntOrNull()
            if (value == null || value !in 0 until raw.white) error = "黑点范围为 0–${raw.white - 1}"
            else { error = null; save(raw.copy(black = value)) }
        }
        KeypadInput("白点", raw.white.toString(), Modifier.weight(1f), allowSign = false, allowDecimal = false) {
            val value = it.toIntOrNull()
            if (value == null || value !in (raw.black + 1)..FrelitRaw.MAX_VALUE) error = "白点范围为 ${raw.black + 1}–16383"
            else { error = null; save(raw.copy(white = value)) }
        }
        KeypadInput("伽马", raw.gamma.toString(), Modifier.weight(1f), allowSign = false) {
            val value = it.toFloatOrNull()
            if (value == null || value !in 0.5f..4f) error = "伽马范围为 0.5–4.0"
            else { error = null; save(raw.copy(gamma = value)) }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(error ?: "黑白点单位为 ADU", Modifier.weight(1f),
            color = if (error == null) ink.secondary else Beichen.colors.warn, fontSize = 11.sp)
        Text("重置参数", Modifier.clip(RoundedCornerShape(8.dp)).horizonAction {
            error = null
            save(RawStretch(mode = StretchMode.MANUAL))
        }.padding(8.dp), color = ink.accent, fontSize = 12.sp)
    }
}
