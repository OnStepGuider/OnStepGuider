package com.beichen.guider.ui

import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.storage.PhotoFolders
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.ConsoleDialog
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ADD_SLOT = -1

/** 各主相机共用一套手机目录，只在用户主动选择时请求该目录的读写权限。 */
@Composable
internal fun PhotoSlotButton(enabled: Boolean, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null) {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { PhotoFolders.prefs(app) }
    var active by remember { mutableIntStateOf(PhotoFolders.active(app)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> active = PhotoFolders.active(app) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var open by rememberSaveable { mutableStateOf(false) }
    BeichenButton(if (active == 0) "保存目录 · 默认" else "保存目录 · 槽位 $active",
        onOpen ?: { open = true }, modifier, enabled = enabled, height = 36.dp, horizontalPadding = 6.dp)
    if (open) PhotoSlotDialog(enabled) { open = false }
}

@Composable
internal fun PhotoSlotDialog(enabled: Boolean, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val active = PhotoFolders.active(app)
    val slots = remember(app) { listOf(0) + PhotoFolders.slots(app) }
    val currentIndex = slots.indexOf(active)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (currentIndex > 3) currentIndex - 1 else 0)
    var picking by rememberSaveable { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val ready = enabled && !saving && picking == 0
    val scope = rememberCoroutineScope()
    fun applySelection(change: () -> Unit) {
        if (!enabled || saving || picking != 0) {
            notice = "请先结束当前拍摄或定时任务，再设置目录"
            return
        }
        saving = true
        notice = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) { change() }
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = (e as? IllegalStateException)?.message ?: "目录不可用，请重新选择可读写的文件夹"
            } finally {
                saving = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        val slot = picking
        picking = 0
        if (tree != null && slot != 0) applySelection {
            PhotoFolders.bind(app, slot.takeUnless { it == ADD_SLOT }, tree)
        }
    }
    fun pick(slot: Int) {
        if (!ready) return
        notice = ""
        picking = slot
        try {
            picker.launch(runCatching { PhotoFolders.get(app, slot)?.root }.getOrNull())
        } catch (_: Exception) {
            picking = 0
            notice = "无法打开系统文件夹选择器，请检查系统文件管理器"
        }
    }

    val c = Beichen.colors
    ConsoleDialog(onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 500.dp).fillMaxWidth(.96f), shape = RoundedCornerShape(18.dp),
            color = c.surface, border = BorderStroke(1.dp, c.border)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("手机照片保存目录", Modifier.weight(1f), color = c.textPrimary, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold)
                    BeichenButton("添加槽位", { pick(ADD_SLOT) }, enabled = ready,
                        variant = BeichenButtonVariant.Tonal, horizontalPadding = 10.dp)
                    BeichenButton("关闭", onDismiss, enabled = !saving, variant = BeichenButtonVariant.Ghost)
                }
                Text(when {
                    saving -> "正在检查目录权限…"
                    notice.isNotBlank() -> notice
                    else -> "各主相机共用，切换仅影响新照片。移除槽位会解除授权，保留照片。"
                }, color = if (notice.isBlank()) c.textSecondary else c.warn, fontSize = 12.sp, lineHeight = 16.sp)
                LazyColumn(Modifier.weight(1f, fill = false), state = listState,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(slots, key = { it }) { slot ->
                        val folder = PhotoFolders.get(app, slot)
                        val chosen = active == slot
                        val label = if (slot == 0) "默认目录" else "槽位 $slot"
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Surface(Modifier.weight(1f).clickable(enabled = ready) {
                                if (slot > 0 && folder == null) pick(slot)
                                else applySelection { PhotoFolders.select(app, slot) }
                            }, shape = RoundedCornerShape(12.dp), color = if (chosen) c.accentSoft else c.surfaceElevated,
                                border = BorderStroke(1.dp, if (chosen) c.accent else c.borderSubtle)) {
                                Column(Modifier.padding(horizontal = 10.dp, vertical = 3.dp)) {
                                    Text(if (chosen) "$label · 当前" else label, fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold, color = if (chosen) c.accent else c.textPrimary)
                                    Text(if (slot == 0) "使用各相机原来的保存位置" else folder?.label ?: "选择文件夹",
                                        color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (folder != null) {
                                BeichenButton("更换", { pick(slot) }, enabled = ready, horizontalPadding = 8.dp)
                                BeichenButton("移除", { applySelection { PhotoFolders.forget(app, slot) } },
                                    variant = BeichenButtonVariant.Ghost, enabled = ready, horizontalPadding = 8.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}
