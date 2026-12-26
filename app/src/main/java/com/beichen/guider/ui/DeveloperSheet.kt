package com.beichen.guider.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.diagnostics.JournalSnapshot
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.theme.Beichen

@Composable
internal fun DeveloperSheet(dev: DeveloperTools) {
    BackHandler(dev.visible, dev::close)
    BeichenSideSheet(
        visible = dev.visible, title = "开发者工具", width = 540.dp, compactOnShortScreens = true,
        onDismiss = dev::close,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BeichenSegmentedControl(listOf("现场记录", "设备状态", "选星分析"), dev.page, dev::showPage)
            key(dev.page) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    when (dev.page) {
                        0 -> RecordingPanel(dev)
                        1 -> dev.current?.let { s ->
                            DataGroup("相机与帧率", s.camera + "\n" + s.stream)
                            DataGroup("链路与性能", s.mount + "\n" + s.performance)
                            Note("每秒更新。亮度为原始参考 / 处理后采样均值，按 8 位显示。天文相机合并像素时原始参考取格内峰值。")
                        }
                        2 -> {
                            val s = dev.current
                            val sample = dev.review?.events?.lastOrNull { it.event == "guide" }?.values()
                            val rejected = s?.monitorSeq != null && sample != null &&
                                sample["seq"] == s.monitorSeq.toString() && sample["status"] == "mass_rejected"
                            DataGroup("导星测量", if (rejected) "#${s?.monitorSeq}  星点总亮度突变，本帧拒绝修正"
                                else s?.guiding.orEmpty())
                            SelectionReview(dev.review)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = Beichen.colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
private fun DataGroup(title: String, text: String) {
    Text(title, color = Beichen.colors.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Text(text, color = Beichen.colors.textPrimary, fontSize = 13.sp, lineHeight = 20.sp)
}

@Composable
private fun RecordingPanel(dev: DeveloperTools) {
    val c = Beichen.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BeichenButton(if (dev.recording) "停止记录" else if (dev.count > 0) "继续记录" else "开始记录",
            { if (dev.recording) dev.stop() else dev.start() }, Modifier.weight(1f),
            if (dev.recording) BeichenButtonVariant.Danger else BeichenButtonVariant.Primary,
            enabled = !dev.exporting)
        if (dev.recording) {
            BeichenButton("标记问题", dev::mark, Modifier.weight(1f))
        } else {
            BeichenButton("导出 ZIP", dev::export, Modifier.weight(1f),
                enabled = dev.count > 0 && !dev.exporting)
        }
    }
    Text("${if (dev.recording) "● 记录中" else "未在记录"}  ·  ${dev.count} 条事件  ·  ${dev.frameInfo}",
        color = if (dev.recording) c.accent else c.textPrimary, fontSize = 13.sp, lineHeight = 19.sp)
    Note(dev.notice.ifBlank { "记录导星、校准、相机和赤道仪事件。保留最近 4096 条，停录后可导出到自选位置。" })
    HorizontalDivider(color = c.borderSubtle)
    Note("可选抓取导星画面用于回放，可能包含现场影像。导出时会包含已抓取的图像，应用不会自动上传。")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val available = dev.recording && dev.current?.canCapture == true && dev.captured < 5 && dev.pending == 0
        BeichenButton("抓取 1 帧", { dev.capture(1) }, Modifier.weight(1f), enabled = available, horizontalPadding = 4.dp)
        BeichenButton(if (dev.pending > 0) "取消等待" else "连抓 5 帧",
            { dev.capture(if (dev.pending > 0) 0 else 5) }, Modifier.weight(1f),
            enabled = available || dev.pending > 0, horizontalPadding = 4.dp)
        BeichenButton("清除图像", dev::clearFrames, Modifier.weight(1f),
            enabled = !dev.exporting && (dev.captured > 0 || dev.pending > 0), horizontalPadding = 4.dp)
    }
    if (dev.recording && dev.current?.canCapture != true) Note("导星相机出帧后可以抓取图像。")
    Note("关闭面板会继续记录。退出应用、清空记录或关闭开发者模式会丢弃未导出的数据。")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BeichenButton("清空记录", dev::clear, Modifier.weight(1f), BeichenButtonVariant.Ghost,
            enabled = dev.count > 0 && !dev.recording && !dev.exporting)
        BeichenButton("关闭开发者模式", dev::toggle, Modifier.weight(1f), BeichenButtonVariant.DangerGhost,
            enabled = !dev.recording && !dev.exporting)
    }
}

@Composable
private fun SelectionReview(log: JournalSnapshot?) {
    val rows = log?.events.orEmpty()
    rows.lastOrNull { it.event == "correction" }?.values()?.let { pulse ->
        Note("最近修正 #${pulse["seq"]}  ·  RA ${pulse["raMs"]} ms  ·  DEC ${pulse["decMs"]} ms" +
            if (pulse["ok"] == "false") "  ·  发送异常" else "")
    }
    rows.lastOrNull { it.event == "tap" }?.values()?.let { tap ->
        val status = when (tap["status"]) {
            "cached", "measured", "reselect" -> "命中星点"
            "low_snr" -> "信噪比不足"
            else -> "未命中"
        }
        Note("最近手动点选 #${tap["seq"]}  ·  $status  ·  (${tap["tapX"]}, ${tap["tapY"]})")
    }
    val trigger = rows.lastOrNull { it.event == "selection" }
    if (trigger == null) {
        Note("开始记录后进行一次选星。在这里查看选中、饱和和被排除的候选星。")
        return
    }
    val s = trigger.values()
    val seq = s["seq"]
    val mode = when (s["mode"]) {
        "peak" -> "自动选星"
        "center" -> "中心优先"
        "manual_lock", "tap" -> "手动锁定"
        else -> "自动锁定"
    }
    val scale = s["hfdScale"]?.toDoubleOrNull() ?: 1.0
    fun hfd(key: String) = s[key]?.toDoubleOrNull()?.let { "%.1f".format(it * scale) } ?: "—"
    DataGroup("最近筛选  #$seq  ·  $mode", "检出 ${s["detected"]}  ·  候选 ${s["eligible"]}  ·  " +
        "最低 SNR ${s["minSnr"]}  ·  常规 HFD ${hfd("minHfd")} – ${hfd("maxHfd")} px\n" +
        "饱和阈值 ${s["rawThreshold"]} ADU  ·  优先低于 ${s["preferredPercent"]}%")
    val stars = rows.asReversed().asSequence()
        .filter { it.event == "candidate" && it.fields.startsWith("seq=$seq\tid=${s["id"]}\t") }
        .take(24).map { it.values() }.toList().asReversed()
    if (stars.isEmpty()) Note("此帧没有候选星明细。")
    for (star in stars.sortedByDescending { it["reason"] == "selected" }) {
        val clip = when (star["clip"]) {
            "flat" -> "平顶饱和"
            "threshold" -> "峰值饱和"
            else -> ""
        }
        val reason = when (star["reason"]) {
            "selected" -> if (clip.isEmpty()) "已选中" else "已选中 · $clip"
            "eligible" -> "候选"
            "bright" -> "优先较暗星"
            "saturated" -> clip.ifEmpty { "饱和" }
            "edge" -> "靠近边缘"
            "other_target" -> "目标以外"
            "low_snr" -> "信噪比低"
            "low_mass" -> "星点总亮度低"
            "small_hfd" -> "HFD 偏小"
            "large_hfd" -> "HFD 偏大"
            else -> "其他"
        }
        fun number(name: String) = star[name]?.toDoubleOrNull()?.let { "%.1f".format(it) } ?: "—"
        HorizontalDivider(color = Beichen.colors.borderSubtle)
        Text("$reason  ·  (${number("x")}, ${number("y")})  ·  峰值 ${star["peak"] ?: "—"} / ${star["fullScale"] ?: "—"} (${number("percent")}%)\n" +
            "SNR ${number("snr")}  ·  HFD ${number("hfd")}  ·  Mass ${number("mass")}",
            color = if (star["reason"] == "selected") Beichen.colors.accent else Beichen.colors.textPrimary,
            fontSize = 13.sp, lineHeight = 18.sp)
    }
}
