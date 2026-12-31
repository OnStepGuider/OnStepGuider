package com.beichen.guider.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.diagnostics.BugCategory
import com.beichen.guider.diagnostics.DeviceStages
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.FeedbackPacket
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.ConsoleDialog
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.launch

@Composable
internal fun UsageConsentDialog(origin: String, answer: (Boolean) -> Unit) {
    val c = Beichen.colors
    ConsoleDialog(
        onDismissRequest = { answer(false) },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 440.dp).fillMaxWidth(),
            shape = RoundedCornerShape(22.dp), color = c.surface, border = BorderStroke(1.dp, c.border),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Insights, null, Modifier.size(22.dp), tint = c.accent)
                    Text("自动发送设备统计？", color = c.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("帮助我们优先适配大家常用的相机和赤道仪。不开启也能使用全部功能。",
                        color = c.textPrimary, fontSize = 14.sp, lineHeight = 21.sp)
                    Hint("开启后，应用会在前台空闲时发送应用与 Android 版本、USB 型号编号、驱动、连接方式、设备用途及连接和拍摄结果。")
                    Hint("不发送照片、位置、序列号或日志。故障报告仍需手动确认。可随时在「问题反馈」中关闭。")
                    Hint("接收方  $origin")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BeichenButton("不开启", { answer(false) }, Modifier.weight(1f), height = 44.dp)
                    BeichenButton("同意并开启", { answer(true) }, Modifier.weight(1f),
                        variant = BeichenButtonVariant.Primary, height = 44.dp)
                }
            }
        }
    }
}

@Composable
internal fun FeedbackPage() {
    val status by EquipmentUsage.status.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val gap = Arrangement.spacedBy(14.dp)
        if (maxWidth >= 560.dp * LocalDensity.current.fontScale) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
                UsagePanel(status, Modifier.weight(0.45f).verticalScroll(rememberScrollState()))
                ReportPanel(status.devices, Modifier.weight(0.55f).verticalScroll(rememberScrollState()))
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = gap) {
                ReportPanel(status.devices, Modifier.fillMaxWidth())
                UsagePanel(status, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Beichen.colors.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)
}

private fun DeviceStages.summary() = entries.joinToString("\n") { (key, stages) ->
    key.label() + "\n" + stages.joinToString(" · ") { it.title }
}

@Composable
private fun UsagePanel(status: EquipmentUsage.Status, modifier: Modifier) {
    val c = Beichen.colors
    val context = LocalContext.current
    val origin = EquipmentUsage.origin
    var explaining by remember { mutableStateOf(false) }
    Column(modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("设备使用统计", color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Hint("自愿参加。帮助我们了解哪些相机和赤道仪连接方式常用，优先修复连接和拍摄故障。")
        if (origin == null) {
            Hint("此版本未配置接收服务，统计关闭。可以预览并自行分享报告。")
        } else if (status.ready) {
            Hint("接收方  $origin")
            if (status.enabled || explaining) {
                Hint("自动发送应用版本、Android API、驱动与用途、USB 型号编号、连接与拍照结果。每次运行每个型号和用途的每种结果只记一次。")
                Hint("不采集位置、序列号、照片或日志。每批用随机编号去重。空闲时发送，超过 7 天不再发送，下次启动清理。关闭会清除待发记录，已汇总的计数保留。")
            }
            if (explaining && !status.enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton("取消", { explaining = false })
                    BeichenButton("同意并开启", { explaining = false; EquipmentUsage.enable(true) },
                        variant = BeichenButtonVariant.Primary)
                }
            } else {
                BeichenSwitchRow("自动发送设备统计", status.enabled, {
                    if (it) explaining = true else EquipmentUsage.enable(false)
                }, subtitle = if (status.enabled) "待发 ${status.pending} 批 · 关闭并清除本机记录" else "默认关闭 · 查看收集说明")
            }
            if (status.message.isNotEmpty()) Hint(status.message)
            if (status.enabled) {
                Text("本次运行", color = c.accent, fontSize = 13.sp)
                Hint(status.devices.summary().ifEmpty { "开启后连接设备，记录会显示在这里。" })
            }
        }
        BeichenButton("GitHub 问题列表", { context.openAboutLink("$PROJECT/issues") },
            variant = BeichenButtonVariant.Outlined)
    }
}

private fun FeedbackPacket.preview() = buildString {
    appendLine("OnStepGuider $version  ·  Android API $api")
    appendLine(category?.title)
    append(description)
    if (devices.isNotEmpty()) append("\n\n" + devices.summary())
}

@Composable
private fun ReportPanel(devices: DeviceStages, modifier: Modifier) {
    val context = LocalContext.current
    val c = Beichen.colors
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var description by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(BugCategory.CAMERA) }
    var expanded by remember { mutableStateOf(false) }
    var attach by remember(devices.isEmpty()) { mutableStateOf(false) }
    var preview by remember { mutableStateOf<FeedbackPacket?>(null) }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(devices, sending) {
        if (!sending && preview?.let { !EquipmentUsage.canSubmit(it) } == true) {
            preview = null
            result = "已清除设备记录，请再次预览"
        }
    }
    val packet = preview
    Column(modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(if (packet == null) "报告故障" else "提交前预览",
            color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        result?.let { Text(it, color = c.accent, fontSize = 13.sp) }
        if (packet == null) {
            Box {
                BeichenButton("问题类型  ·  ${category.title}  ▾", { expanded = true })
                DropdownMenu(expanded, { expanded = false }, containerColor = c.surfaceElevated) {
                    BugCategory.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(option.title, color = c.textPrimary) },
                            onClick = { category = option; expanded = false })
                    }
                }
            }
            BasicTextField(
                description, { text ->
                    if (text.length <= 1500 && text.none { it.isISOControl() && it !in "\n\r\t" }) {
                        description = text
                        result = null
                    }
                },
                Modifier.fillMaxWidth().background(c.surfaceInput, RoundedCornerShape(12.dp)).padding(12.dp)
                    .semantics { contentDescription = "故障描述" },
                textStyle = TextStyle(color = c.textPrimary, fontSize = 14.sp, lineHeight = 20.sp),
                cursorBrush = SolidColor(c.accent), minLines = 4, maxLines = 7,
                decorationBox = { field ->
                    Box {
                        if (description.isEmpty()) Hint("用的什么设备？做了哪些操作？\n预期结果和实际提示分别是什么？")
                        field()
                    }
                },
            )
            Hint("${description.length}/1500  ·  请勿填写联系方式、位置、序列号或密钥。")
            if (devices.isNotEmpty()) {
                BeichenSwitchRow("附上本次设备记录", attach, { attach = it })
            }
            BeichenButton("预览报告", {
                focus.clearFocus()
                preview = runCatching {
                    EquipmentUsage.report(category, description, if (attach) devices else emptyMap())
                }.getOrNull()
                result = if (preview == null) "请检查应用版本和报告内容" else null
                failed = false
            }, enabled = description.isNotBlank(), variant = BeichenButtonVariant.Primary)
        } else {
            val content = packet.preview()
            SelectionContainer {
                Text(content, Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(12.dp)).padding(12.dp),
                    color = c.textPrimary, fontSize = 13.sp, lineHeight = 19.sp)
            }
            EquipmentUsage.origin?.let { origin ->
                Hint("提交至 $origin，供项目维护者排查，满 30 天后定期删除。附随机回执编号，无照片或原始日志。")
                BeichenButton(if (failed) "重试提交" else "确认提交", {
                    if (!sending) {
                        sending = true
                        result = null
                        scope.launch {
                            val ok = EquipmentUsage.submit(packet)
                            sending = false
                            failed = !ok
                            if (ok) {
                                result = "报告已收到 · 编号 ${packet.id}"
                                description = ""
                                attach = false
                                preview = null
                            } else {
                                result = "未收到回执。可用原编号重试，或自行分享。"
                            }
                        }
                    }
                }, enabled = !sending, loading = sending, variant = BeichenButtonVariant.Primary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BeichenButton("继续编辑", { preview = null; result = null }, enabled = !sending)
                BeichenButton("分享报告", {
                    if (!EquipmentUsage.canSubmit(packet)) return@BeichenButton
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, content)
                    }
                    try {
                        context.startActivity(Intent.createChooser(intent, "分享报告"))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "未找到可分享的应用", Toast.LENGTH_SHORT).show()
                    }
                }, enabled = !sending)
            }
        }
    }
}
