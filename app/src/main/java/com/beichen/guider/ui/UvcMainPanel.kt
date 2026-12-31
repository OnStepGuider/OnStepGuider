package com.beichen.guider.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.camera.UvcCapture
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcMainSession
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.theme.Beichen

@Composable
internal fun UvcMainPanel(
    camera: UvcMainSession, modifier: Modifier,
    changeSize: (Int, Int) -> Unit, retry: () -> Unit, reassign: () -> Unit, disconnect: () -> Unit,
) {
    val c = Beichen.colors
    val state by camera.state.collectAsState()
    val preview = camera.preview.collectAsState()
    val ready by remember(camera) { derivedStateOf { preview.value != null } }
    val recording = state.capture == UvcCapture.RECORDING
    val stream = state.stream
    val shape = RoundedCornerShape(14.dp)
    var sizesOpen by remember(camera) { mutableStateOf(false) }

    @Composable fun viewfinder(mod: Modifier) {
        Box(mod.tourTarget("camera.preview").clip(shape).background(Color.Black).tourTarget("camera.focus"),
            contentAlignment = Alignment.Center) {
            val bitmap = preview.value
            if (bitmap == null) {
                Text(state.status, Modifier.padding(12.dp), color = if (state.error) c.warn else c.textSecondary,
                    fontSize = 13.sp)
            } else {
                Image(bitmap.asImageBitmap(), "UVC 实时画面", Modifier.fillMaxSize())
            }
            if (recording) {
                Text("●  %02d:%02d".format(state.elapsed / 60, state.elapsed % 60),
                    Modifier.align(Alignment.TopStart).padding(10.dp)
                        .background(Color.Black.copy(alpha = .75f), shape).padding(10.dp, 5.dp),
                    fontWeight = FontWeight.Bold, color = c.danger, fontSize = 15.sp)
            }
        }
    }

    @Composable fun controls(mod: Modifier) {
        Column(mod.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${camera.name} · USB #${camera.deviceId}", Modifier.tourTarget("camera.connect"),
                color = c.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (stream == null) "UVC" else "UVC · ${UvcFormats.formatLabel(stream.format)}",
                    Modifier.weight(1f).tourTarget("camera.exposure"), color = c.textSecondary, fontSize = 12.sp)
                Box(Modifier.tourTarget("camera.format")) {
                    BeichenButton(if (stream == null) "分辨率" else "${stream.width} × ${stream.height}  ▾",
                        { sizesOpen = true }, enabled = stream != null && !state.busy && state.sizes.isNotEmpty(),
                        height = 36.dp)
                    DropdownMenu(expanded = sizesOpen, onDismissRequest = { sizesOpen = false },
                        modifier = Modifier.background(c.surfaceElevated)) {
                        state.sizes.asReversed().forEach { (w, h) ->
                            val selected = stream?.width == w && stream.height == h
                            DropdownMenuItem(text = {
                                Text("$w × $h", color = if (selected) c.accent else c.textPrimary)
                            }, onClick = {
                                sizesOpen = false
                                if (!selected && !state.busy) changeSize(w, h)
                            })
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BeichenButton(if (state.capture == UvcCapture.PHOTO) "拍照中…" else "拍照",
                    camera::takePhoto, Modifier.weight(1f).tourTarget("camera.capture"), BeichenButtonVariant.Primary,
                    Icons.Rounded.PhotoCamera, enabled = ready && !state.busy, height = 46.dp, fontSize = 14.sp)
                BeichenButton(if (recording) "停止录像" else "录像",
                    { if (recording) camera.stopRecording() else camera.record() }, Modifier.weight(1f).tourTarget("camera.mode"),
                    if (recording) BeichenButtonVariant.Danger else BeichenButtonVariant.Tonal,
                    if (recording) Icons.Rounded.Stop else Icons.Rounded.Videocam,
                    enabled = recording || ready && !state.busy, height = 46.dp, fontSize = 14.sp,
                    horizontalPadding = 4.dp)
            }
            MotorFocusActions(enabled = !state.busy)
            if (!ready && !state.busy) {
                BeichenButton("重新连接", retry, Modifier.fillMaxWidth(), BeichenButtonVariant.Outlined)
            } else {
                Text(state.status, color = if (state.error) c.warn else if (recording) c.danger else c.ok,
                    fontSize = 13.sp)
            }
            PhotoSlotButton(enabled = !state.busy, modifier = Modifier.fillMaxWidth())
            Column(Modifier.tourTarget("camera.sequence"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("仅手机 · JPEG 照片 · MP4 无声视频", color = c.textSecondary, fontSize = 12.sp)
                Text("所选目录仅用于照片。离开主相机页或切到后台将停止录像并保存到默认目录。", color = c.textMuted, fontSize = 11.sp)
                state.lastSaved?.let { Text(it.path, color = c.textSecondary, fontSize = 11.sp) }
            }
            Row(Modifier.tourTarget("camera.device"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BeichenButton("重新选择用途", reassign, Modifier.weight(1f), BeichenButtonVariant.Ghost,
                    enabled = !state.busy, horizontalPadding = 3.dp)
                BeichenButton("断开主相机", disconnect, Modifier.weight(1f), BeichenButtonVariant.Ghost,
                    enabled = !state.busy, horizontalPadding = 3.dp)
            }
        }
    }

    BoxWithConstraints(modifier) {
        val panelWidth = minOf(316.dp, maxWidth * .44f)
        val panelHeight = maxHeight * .55f
        if (maxWidth > maxHeight) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                viewfinder(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.width(panelWidth).fillMaxHeight())
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                viewfinder(Modifier.fillMaxWidth().weight(1f))
                controls(Modifier.fillMaxWidth().heightIn(max = panelHeight))
            }
        }
    }
}
