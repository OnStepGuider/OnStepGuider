package com.beichen.guider.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ScrollState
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
import com.beichen.guider.diagnostics.FeedbackClient
import com.beichen.guider.diagnostics.GuiderApplication
import com.beichen.guider.diagnostics.DeviceStages
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.FeedbackPacket
import com.beichen.guider.diagnostics.PreviousExit
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.ConsoleDialog
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                    UsageDisclosure()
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
        val reportScroll = rememberScrollState()
        if (maxWidth >= 560.dp * LocalDensity.current.fontScale) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
                UsagePanel(status, Modifier.weight(0.45f).verticalScroll(rememberScrollState()))
                ReportPanel(status.devices, reportScroll, Modifier.weight(0.55f).verticalScroll(reportScroll))
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(reportScroll), verticalArrangement = gap) {
                ReportPanel(status.devices, reportScroll, Modifier.fillMaxWidth())
                UsagePanel(status, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Beichen.colors.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)
}

@Composable
private fun UsageDisclosure() {
    Hint("同意后，本机生成随机密钥，用公钥作为安装编号发送，跨重启和升级去重。即使未连接设备，也会统计活跃日期、应用和 Android 版本。")
    Hint("连接设备后，另汇总 USB 型号编号、驱动、用途、连接方式及连接、断联、拍照和取景恢复次数。前台空闲时发送，不含位置、序列号、照片或日志。")
    Hint("服务端用编号摘要去重，按日保留 30 天。可在「问题反馈」随时关闭，清除本机编号和待发记录。故障报告需单独确认，不带安装编号。")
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
                UsageDisclosure()
                Hint("离线记录最多保留 7 天。已提交的统计到期清理，重新开启会生成新编号。")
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
private fun DiagnosticPreview(packet: FeedbackPacket) {
    val log = packet.log
    val c = Beichen.colors
    var open by remember(log) { mutableStateOf(false) }
    val count = remember(log) { log.count { it == '\n' } + 1 }
    val marker = remember(log) { log.lineSequence().firstOrNull { it.endsWith(" anchor=true") } }
    if (marker != null) {
        val ago = marker.substringAfter('-').substringBefore("ms").toLongOrNull() ?: 0L
        val rc = marker.split(' ').firstOrNull { it.startsWith("rc=") || it.startsWith("code=") }
        Hint("故障标记 · 预览前 ${ago / 1000} 秒" + (rc?.let { " · 返回码 ${it.substringAfter('=')}" } ?: ""))
    }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BeichenButton("查看诊断日志", { open = true })
        Hint("已附 $count 条记录")
    }
    if (open) ConsoleDialog(onDismissRequest = { open = false }) {
        Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(16.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("诊断日志 · $count 条", color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                BeichenButton("收起日志", { open = false })
            }
            Hint(if (packet.crashId != null) "上次闪退前的事件与应用调用位置，-1000ms 表示闪退前 1 秒。"
                else "按时间顺序排列，-1000ms 表示预览前 1 秒，anchor=true 是故障标记。")
            // 分块排版，避免小屏或大字号时构造一个极高的文本节点。
            val blocks = remember(packet) { packet.timeline.lines().chunked(8) }
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(blocks) { lines ->
                    SelectionContainer {
                        Text(lines.joinToString("\n"), color = c.textPrimary, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportPanel(devices: DeviceStages, scroll: ScrollState, modifier: Modifier) {
    val context = LocalContext.current
    val c = Beichen.colors
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var description by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(BugCategory.CAMERA) }
    var expanded by remember { mutableStateOf(false) }
    var attach by remember(devices.isEmpty()) { mutableStateOf(false) }
    var includeLog by remember { mutableStateOf(true) }
    var preparing by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<FeedbackPacket?>(null) }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var limited by remember { mutableStateOf(false) }
    val crashes = (context.applicationContext as? GuiderApplication)?.crashes
    var savedId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(crashes) { savedId = withContext(Dispatchers.IO) { crashes?.read()?.id } }
    LaunchedEffect(limited) {
        if (limited) {
            kotlinx.coroutines.delay(60_000L)
            limited = false
        }
    }
    LaunchedEffect(preview) { scroll.scrollTo(0) }
    LaunchedEffect(devices, sending, preview) {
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
        if (preparing) {
            Hint("正在整理故障信息…")
        } else if (packet == null) {
            savedId?.let { id ->
                Hint("本机有一份闪退记录，24 小时内可用。仅选「闪退」并附上日志时才会加入报告。")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (category != BugCategory.CRASH) BeichenButton("反馈闪退", { category = BugCategory.CRASH })
                    BeichenButton("清除闪退记录", {
                        scope.launch {
                            savedId = withContext(Dispatchers.IO) {
                                crashes?.discard(id)
                                crashes?.read()?.id
                            }
                            result = if (savedId == null) "本机闪退记录已清除" else "记录已更新或未能清除"
                        }
                    })
                }
            }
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
                    if (text.length <= FeedbackPacket.MAX_DESCRIPTION && text.none { it.isISOControl() && it !in "\n\r\t" }) {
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
            Hint("${description.length}/${FeedbackPacket.MAX_DESCRIPTION}  ·  请勿填写联系方式、位置、序列号或密钥。")
            BeichenSwitchRow("附上诊断日志", includeLog, { includeLog = it },
                subtitle = if (category == BugCategory.CRASH) "优先附上次闪退记录，包含异常类型、代码位置和事发前状态"
                else "近 15 分钟的设备和算法记录，优先保留故障前 30 秒、后 10 秒")
            if (devices.isNotEmpty()) {
                BeichenSwitchRow("附上本次设备记录", attach, { attach = it })
            }
            BeichenButton("预览报告", {
                if (preparing) return@BeichenButton
                focus.clearFocus()
                preparing = true
                result = null
                failed = false
                val selected = category
                val text = description
                val selectedDevices = if (attach) devices else emptyMap()
                val withLog = includeLog
                scope.launch {
                    val report = withContext(Dispatchers.IO) {
                        runCatching { EquipmentUsage.report(context, selected, text, selectedDevices, withLog) }.getOrNull()
                    }
                    preview = report
                    result = if (report == null) "请检查应用版本和报告内容" else null
                    preparing = false
                }
            }, enabled = description.isNotBlank(), variant = BeichenButtonVariant.Primary)
        } else {
            val content = packet.preview()
            if (includeLog && packet.log.isEmpty()) {
                Hint("暂无相关记录，本次不会附带日志。")
            } else if (packet.crashId != null) {
                Hint("已附上次闪退前的记录。提交成功后清除本机副本。")
            } else if (includeLog && packet.category == BugCategory.CRASH) {
                val exit = PreviousExit.entries.firstOrNull { packet.log.startsWith("previous_exit reason=" + it.name) }
                Hint(exit?.let { "上次退出原因 · ${it.title}。详细事件仅来自本次运行。" }
                    ?: "系统未提供近期异常退出原因，仅附本次运行记录。")
            }
            SelectionContainer {
                Text(content, Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(12.dp)).padding(12.dp),
                    color = c.textPrimary, fontSize = 13.sp, lineHeight = 19.sp)
            }
            if (packet.log.isNotEmpty()) DiagnosticPreview(packet)
            EquipmentUsage.origin?.let { origin ->
                Hint("提交至 $origin，供项目维护者排查，满 30 天后定期删除。附随机回执编号，不附照片或系统日志。")
                BeichenButton(if (limited) "请稍后重试" else if (failed) "重试提交" else "确认提交", {
                    if (!sending && !limited) {
                        sending = true
                        result = null
                        scope.launch {
                            val delivery = EquipmentUsage.submit(packet, crashes)
                            val ok = delivery == FeedbackClient.Delivery.ACCEPTED
                            sending = false
                            failed = !ok
                            if (ok) {
                                result = "报告已收到 · 编号 ${packet.id}"
                                if (packet.crashId != null) savedId = null
                                description = ""
                                attach = false
                                preview = null
                            } else if (delivery == FeedbackClient.Delivery.LIMITED) {
                                limited = true
                                result = "反馈服务暂时限流。已保留预览，至少等 1 分钟再重试，或自行分享。"
                            } else {
                                result = "未收到回执。可用原编号重试，或自行分享。"
                            }
                        }
                    }
                }, enabled = !sending && !limited, loading = sending, variant = BeichenButtonVariant.Primary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BeichenButton("继续编辑", { preview = null; result = null }, enabled = !sending)
                BeichenButton("分享报告", {
                    if (!EquipmentUsage.canSubmit(packet)) return@BeichenButton
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, if (packet.log.isEmpty()) content
                            else "$content\n\n${packet.timeline}")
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
