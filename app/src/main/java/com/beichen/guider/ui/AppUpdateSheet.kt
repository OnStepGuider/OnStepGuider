package com.beichen.guider.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenCard
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenSideSheet
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.update.AppUpdates
import com.beichen.guider.update.Channel
import com.beichen.guider.update.Release
import com.beichen.guider.update.UpdatePolicy
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AppUpdateSheet(updates: AppUpdates, developer: DeveloperTools?) {
    val c = Beichen.colors
    BackHandler(updates.visible, updates::close)
    BeichenSideSheet(
        visible = updates.visible, title = "应用更新", width = 460.dp, compactOnShortScreens = true,
        onDismiss = updates::close,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val next = updates.offer
            val assets = LocalContext.current.assets
            val installedNotes by produceState("", assets) {
                value = withContext(Dispatchers.IO) {
                    try {
                        assets.open("release-notes.txt").bufferedReader().use { UpdatePolicy.notes(it.readText()) }
                    } catch (_: IOException) { "" }
                }
            }
            var showInstalled by remember(updates.channel, next?.key) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("当前 V${updates.local.name}  ·  版本代码 ${updates.local.code}",
                    Modifier.weight(1f).clickable { developer?.tapVersion() },
                    color = c.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (next == null && installedNotes.isNotEmpty()) {
                    BeichenButton(if (showInstalled) "收起说明" else "本版更新",
                        { showInstalled = !showInstalled }, variant = BeichenButtonVariant.Ghost, height = 32.dp)
                }
            }
            if (showInstalled) NotesText(installedNotes)
            BeichenSegmentedControl(Channel.entries.map { it.title }, updates.channel.ordinal,
                onSelect = { updates.select(Channel.entries[it]) })
            if (next != null) {
                val size = "%.1f MB".format(next.size / 1_000_000.0)
                Text("${next.channel.title} V${next.name}  ·  版本代码 ${next.code}  ·  $size",
                    color = c.accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                if (next.releaseNotes.isNotEmpty()) UpdateNotes(next)
            }
            val work = updates.work
            if (work != null) {
                val label = when (work) {
                    AppUpdates.Work.CHECK -> "正在检查${updates.channel.title}…"
                    AppUpdates.Work.DOWNLOAD -> if (updates.percent == 100) "正在校验安装包…" else "正在下载  ${updates.percent}%"
                    AppUpdates.Work.VERIFY -> "正在复核安装包…"
                }
                Text(label, color = c.textPrimary, fontSize = 13.sp)
                if (work == AppUpdates.Work.DOWNLOAD) LinearProgressIndicator(
                    progress = { updates.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = c.accent,
                    trackColor = c.surfaceElevated,
                )
                BeichenButton("取消", { updates.cancel() })
            } else {
                if (updates.message.isNotBlank()) Text(updates.message, fontSize = 13.sp, lineHeight = 18.sp,
                    color = if (updates.migration) c.warn else c.textSecondary)
                if (updates.migration) {
                    Text("如需重新安装，先把照片和日志复制到应用目录外并确认能打开，截图保存设备档案、站点和导星参数。卸载可能删除暗场、校准及应用内数据。确认备份后，可自行卸载并从 CNB 官方渠道安装。应用不会代为卸载或清除数据。",
                        color = c.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        updates.downloaded -> BeichenButton(if (updates.needsPermission) "去授权" else "安装更新",
                            updates::install, variant = BeichenButtonVariant.Primary)
                        next != null -> {
                            BeichenButton("确认下载", updates::download, variant = BeichenButtonVariant.Primary)
                            BeichenButton("忽略此版", updates::ignore)
                        }
                        else -> BeichenButton("检查更新", { updates.check() }, variant = BeichenButtonVariant.Primary)
                    }
                }
            }
            BeichenSwitchRow("自动检查更新", updates.auto, { updates.setAutomatic(!updates.auto) },
                subtitle = if (updates.auto) "每天在前台空闲时检查一次，不会自动下载或安装。"
                    else "已关闭自动检查，仍可手动检查更新。")
            Text("来源  CNB · OnStepGuider/${updates.channel.repo}" +
                if (updates.channel == Channel.BETA) "\n测试版可能不稳定。正式首发时可切换至正式版。" else "",
                color = c.textMuted, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun UpdateNotes(release: Release) {
    var expanded by remember(release) { mutableStateOf(false) }
    var overflow by remember(release) { mutableStateOf(false) }
    BeichenCard(Modifier.fillMaxWidth(), elevated = true, padding = PaddingValues(10.dp)) {
        SectionHeader("更新内容") {
            if (overflow || expanded) {
                BeichenButton(if (expanded) "收起" else "展开全文", { expanded = !expanded },
                    variant = BeichenButtonVariant.Ghost, height = 30.dp)
            }
        }
        NotesText(release.releaseNotes, if (expanded) Int.MAX_VALUE else 3) {
            if (!expanded) overflow = it
        }
    }
}

@Composable
private fun NotesText(notes: String, maxLines: Int = Int.MAX_VALUE, onOverflow: (Boolean) -> Unit = {}) {
    val text = remember(notes) { notes.lineSequence().joinToString("\n") { "•  $it" } }
    Text(text, color = Beichen.colors.textSecondary, fontSize = 13.sp, lineHeight = 19.sp,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis, onTextLayout = { onOverflow(it.hasVisualOverflow) })
}
