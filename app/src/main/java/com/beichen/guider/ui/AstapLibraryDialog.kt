package com.beichen.guider.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.polar.astap.AstapDatabase
import com.beichen.guider.polar.astap.AstapInstaller
import com.beichen.guider.polar.astap.LibraryState
import com.beichen.guider.polar.astap.verticalFov
import com.beichen.guider.ui.components.KeypadInput
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun AstapLibraryDialog(
    root: File, available: Boolean, selected: AstapDatabase?, frameRows: Int,
    focal: Double, pixel: Double, bin: Int, onSelect: (AstapDatabase?) -> Unit,
    solverStatus: String, solverReady: Boolean, hasCustom: Boolean, onUseCsv: (Boolean) -> Unit,
    previous: AstapDatabase?, onInvalid: (AstapDatabase) -> Unit, onCsv: () -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val c = Beichen.colors
    val installer = remember { AstapInstaller(root) }
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(frameRows.takeIf { it > 0 }?.toString().orEmpty()) }
    val fov = verticalFov(rows.toIntOrNull() ?: 0, focal, pixel, bin)
    val recommended = AstapDatabase.recommend(fov)
    var target by remember { mutableStateOf(selected ?: previous ?: recommended ?: AstapDatabase.D20) }
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    val working = job != null
    var local by remember(target) { mutableStateOf<LibraryState?>(null) }
    val installed = local?.usable == true
    val partial = installer.downloaded(target)

    fun runTask(action: suspend () -> Unit) {
        message = "正在准备…"
        job = scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                message = "已取消，下载进度保留"
                throw e
            } catch (e: Exception) {
                message = e.message ?: "星库操作失败"
            } finally {
                job = null
            }
        }
    }

    fun inspect(db: AstapDatabase, full: Boolean) {
        deleting = false
        runTask {
            val result = installer.inspect(db, full) { message = it }
            local = result
            if (!result.usable && db == selected) onInvalid(db)
            message = when (result) {
                LibraryState.RECOVERED -> "$db 本地文件完整，已恢复安装标记"
                LibraryState.DAMAGED -> "$db 分区缺失或校验不符，请重新导入或下载"
                LibraryState.READY -> if (full) "$db 所有分区校验通过" else ""
                LibraryState.ABSENT -> ""
            }
        }
    }

    LaunchedEffect(target) {
        inspect(target, false)
    }

    fun install(uri: Uri?) {
        val db = target
        runTask {
            installer.install(db, uri?.let { source ->
                { checkNotNull(context.contentResolver.openInputStream(source)) { "无法读取文件" } }
            }) { message = it }
            local = LibraryState.READY
            onSelect(db)
            message = "${db.name} 校验通过，已启用"
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) install(uri)
    }

    Dialog(onDismissRequest = { if (!working) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 620.dp).fillMaxWidth(0.95f).fillMaxHeight(0.94f),
            color = c.surface, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("解析星库", color = c.textPrimary, fontSize = 17.sp)
                    Spacer(Modifier.weight(1f))
                    Text(solverStatus, color = if (solverReady) c.ok else c.warn, fontSize = 12.sp)
                    TextButton(onClick = { if (working) job?.cancel() else onClose() }) {
                        Text(if (working) "取消任务" else "完成")
                    }
                }
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
                if (message.isNotBlank()) Text(message, color = c.accent, fontSize = 12.sp, maxLines = 3)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row {
                        TextButton(onClick = { onUseCsv(true) }, enabled = !working) { Text("使用内置星表") }
                        if (hasCustom) TextButton(onClick = { onUseCsv(false) }, enabled = !working) { Text("使用自定义 CSV") }
                        TextButton(onClick = onCsv, enabled = !working) { Text("管理自定义 CSV") }
                    }
                    Text("内置约 11.7 万颗亮星，可离线解析。需提供近似指向，画面中至少有 4 颗可匹配的星。",
                        color = c.textSecondary, fontSize = 12.sp)
                    HorizontalDivider()
                    if (!available) Text("ASTAP 需要 Android 8.0 以上的 ARM64 环境，本机可使用 CSV。", color = c.warn)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        KeypadInput("图像高度（像素）", rows, Modifier.weight(1f),
                            allowSign = false, allowDecimal = false) {
                            rows = it
                            if (!working) {
                                val degrees = verticalFov(it.toIntOrNull() ?: 0, focal, pixel, bin)
                                AstapDatabase.recommend(degrees)?.let { db -> target = db }
                                deleting = false
                                message = ""
                            }
                        }
                        Text(when {
                            fov <= 0 -> "填写拍摄照片的像素高度，并在参数页设置焦距、像元和 Bin"
                            recommended == null || fov > 90 -> "视场 %.2f° 超出支持范围".format(fov)
                            else -> "垂直视场 %.2f°\n推荐 ${recommended.name}".format(fov)
                        }, color = c.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1.3f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        AstapDatabase.values().forEach { db ->
                            TextButton(onClick = { target = db; message = ""; deleting = false },
                                enabled = !working, contentPadding = PaddingValues(horizontal = 4.dp),
                                modifier = Modifier.weight(1f)) {
                                Text(db.name, color = if (target == db) c.accent else if (db.installed(root)) c.ok else c.textSecondary)
                            }
                        }
                    }
                    Text("${target.name}  ·  ${target.range}  ·  ${target.sizeLabel}" +
                        if (installed) "  ·  已安装" else if (local == LibraryState.DAMAGED) "  ·  文件异常"
                        else if (partial > 0) "  ·  已下载 ${partial * 100 / target.bytes}%" else "",
                        color = c.textPrimary, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (local == null) {
                            if (!working) TextButton(onClick = { inspect(target, false) }) { Text("检查本地文件") }
                        } else if (installed) {
                            Button(onClick = { onSelect(target); onClose() }, enabled = available && !working) {
                                Text("启用 ${target.name}")
                            }
                            TextButton(onClick = { inspect(target, true) }, enabled = !working) { Text("校验文件") }
                        } else {
                            Button(onClick = { install(null) }, enabled = available && !working) {
                                Text(if (partial > 0) "继续下载" else "下载并启用")
                            }
                            TextButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = available && !working) {
                                Text("导入 ZIP")
                            }
                        }
                        if (installed || local == LibraryState.DAMAGED || partial > 0) {
                            TextButton(onClick = {
                                if (!deleting) deleting = true else {
                                    deleting = false
                                    runTask {
                                        installer.remove(target)
                                        local = LibraryState.ABSENT
                                        if (selected == target || previous == target) onSelect(null)
                                        message = "已移除 ${target.name}"
                                    }
                                }
                            }, enabled = !working) { Text(if (deleting) "确认删除" else "删除", color = c.danger) }
                        }
                    }
                    if (local != null && !installed) Text("离线导入请选择 ${target.zipName}", fontSize = 12.sp, color = c.textSecondary)
                    Text("像素高度仅用于推荐，解析时按实际帧计算。选一份星库即可离线使用。",
                        color = c.textSecondary, fontSize = 12.sp)
                    HorizontalDivider()
                    Text("ASTAP 星库来自 SourceForge，D20、D50 优先使用镜像下载。下载与导入后均校验 SHA-256。", color = c.textMuted, fontSize = 12.sp)
                    Text("ASTAP CLI · Han Kleijn · MPL 2.0\nhttps://github.com/han-k59/astap", color = c.textMuted, fontSize = 11.sp)
                }
            }
        }
    }
}
