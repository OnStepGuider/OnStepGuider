package com.beichen.guider.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.link.PhotoDestination
import com.beichen.guider.link.PhotoStorage
import com.beichen.guider.link.PhotoStorage.Driver
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.ConsoleDialog
import com.beichen.guider.ui.theme.Beichen

private val PhotoDestination.title get() = when (this) {
    PhotoDestination.PHONE -> "仅手机"
    PhotoDestination.CARD -> "仅机身"
    PhotoDestination.BOTH -> "手机和机身"
}

internal fun PhotoStorage.label(short: Boolean): String = when (current) {
    PhotoDestination.PHONE -> if (short) "手机" else current.title
    PhotoDestination.CARD -> if (short) "机身" else current.title
    PhotoDestination.BOTH -> if (short) "双存" else current.title
    null -> if (driver == Driver.OFFLINE) "未连接" else "待确认"
}

internal fun PhotoStorage.hint(mode: PhotoDestination): String {
    if (driver == Driver.OFFLINE) return when (mode) {
        PhotoDestination.PHONE -> "由手机接收照片"
        PhotoDestination.CARD -> "照片保留在相机存储卡"
        PhotoDestination.BOTH -> "机身存卡，手机也保存一份"
    }
    if (driver == Driver.FRELIT) return if (mode.phone && !mode.card) "直读 RAW14，保存 JPEG 和 FITS"
        else "直读模式不写卡，可切换至普通 PTP 后重连"
    if (mode !in writable && mode != current) return when {
        driver == Driver.CANON && mode == PhotoDestination.PHONE -> "EOS 需先存卡才能下载照片"
        driver == Driver.FUJI && mode == PhotoDestination.CARD -> "未确认可写存储卡或写卡格式"
        driver == Driver.SONY -> "请检查机身的电脑遥控保存设置"
        else -> "此连接未开放该选项"
    }
    return when (mode) {
        PhotoDestination.CARD -> "机身存卡，手机不保存副本"
        PhotoDestination.PHONE -> when (driver) {
            Driver.SONY -> "按机身传输格式接收，保存完成后再拔线"
            Driver.NIKON -> "从相机内存接收 JPEG，请勿使用纯 RAW"
            else -> "接收 JPEG，不要求机身写卡"
        }
        PhotoDestination.BOTH -> when (driver) {
            Driver.FUJI -> "手机保存 JPEG，机身按联机设置写卡，请先试拍核对"
            Driver.SONY -> "机身存卡，手机接收格式由机身决定"
            else -> "机身存卡，手机另存本次 JPEG，需开启 JPEG"
        }
    }
}

@Composable
internal fun PhotoStorageDialog(
    storage: PhotoStorage, onPick: (PhotoDestination) -> Unit, canChangeFolder: Boolean = true, onDismiss: () -> Unit,
) {
    var foldersOpen by rememberSaveable { mutableStateOf(false) }
    if (foldersOpen) {
        PhotoSlotDialog(canChangeFolder) { foldersOpen = false }
        return
    }
    val c = Beichen.colors
    ConsoleDialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(min = 280.dp, max = 440.dp).fillMaxWidth(), shape = RoundedCornerShape(18.dp),
            color = c.surface, border = BorderStroke(1.dp, c.border)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("照片保存位置", Modifier.weight(1f), color = c.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    PhotoSlotButton(enabled = canChangeFolder) { foldersOpen = true }
                    BeichenButton("关闭", variant = BeichenButtonVariant.Ghost, onClick = onDismiss)
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (storage.driver == Driver.OFFLINE) {
                        Text("连接相机后显示可选档位", color = c.textSecondary, fontSize = 12.sp)
                    } else if (storage.bodySetting && storage.current == null) {
                        Text("机身未报告保存位置，无法确认是否存卡。请先试拍核对。", color = c.warn, fontSize = 12.sp)
                    }
                    for (mode in PhotoDestination.entries) {
                        val current = mode == storage.current
                        val enabled = mode in storage.writable
                        Surface(Modifier.fillMaxWidth().selectable(current, enabled = enabled, role = Role.RadioButton) { onPick(mode) },
                            shape = RoundedCornerShape(12.dp), color = if (current) c.accentSoft else c.surfaceElevated,
                            border = BorderStroke(1.dp, if (current) c.accent else c.borderSubtle)) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(mode.title, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                        color = if (current) c.accent else if (enabled) c.textPrimary else c.textMuted)
                                    if (current) Text("当前", fontSize = 12.sp, color = c.accent)
                                    else if (!enabled) Text("不可用", fontSize = 12.sp, color = c.textMuted)
                                }
                                Text(storage.hint(mode), color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
