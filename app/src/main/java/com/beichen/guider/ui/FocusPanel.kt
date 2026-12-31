package com.beichen.guider.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.HoldActionButton
import com.beichen.guider.ui.theme.Beichen

/** 镜头半按与 OnStep 调焦必须各自显式触发，不能靠有没有光圈猜测对焦设备。 */
@Composable
internal fun FocusPanel(
    zoom: Int, position: String, canAf: Boolean, canMove: Boolean, live: Boolean, connected: Boolean, hasFrame: Boolean,
    canPreview: Boolean,
    onZoom: (Int) -> Unit, onClose: () -> Unit, onLive: () -> Unit, onAf: () -> Unit,
    onRead: () -> Unit, onMove: (Boolean) -> Unit, onRelease: () -> Unit, onStop: () -> Unit,
) {
    val c = Beichen.colors
    val glass = c.surface.copy(alpha = 0.86f)
    val shape = RoundedCornerShape(14.dp)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val small = maxHeight < 245.dp || maxWidth < 560.dp
        val gap = if (small) 5.dp else 9.dp
        Column(
            Modifier.align(Alignment.CenterStart).widthIn(max = if (small) 202.dp else 232.dp)
                .background(glass, shape).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("望远镜", Modifier.weight(1f), color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("OnStep", fontSize = 12.sp, color = c.accent)
            }
            Row(Modifier.fillMaxWidth().clip(shape).background(c.surfaceElevated)
                .clickable { onRead() }.padding(horizontal = 8.dp, vertical = gap),
                verticalAlignment = Alignment.CenterVertically) {
                Text(position, Modifier.weight(1f), color = c.textSecondary, fontSize = 12.sp, maxLines = 1)
                Text("刷新", color = c.accent, fontSize = 11.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (positive in listOf(false, true)) {
                    HoldActionButton(if (positive) "按住 +" else "按住 −", { onMove(positive) },
                        onRelease, Modifier.weight(1f), height = 44.dp, enabled = canMove)
                }
            }
            MotorFocusActions(enabled = canMove, onDismiss = onRead)
            BeichenButton("停止调焦", onStop, Modifier.fillMaxWidth(), BeichenButtonVariant.Danger)
            if (!small) Text("松手即停，单次最长 3 秒", fontSize = 11.sp, color = c.textSecondary)
        }
        Column(
            Modifier.align(Alignment.CenterEnd).width(if (small) 128.dp else 146.dp)
                .background(glass, shape).verticalScroll(rememberScrollState()).padding(9.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            BeichenButton("完成", onClose, Modifier.fillMaxWidth(), BeichenButtonVariant.Primary)
            BeichenButton(if (live) "停止取景" else "开启取景", onLive, Modifier.fillMaxWidth(), enabled = connected && canPreview)
            BeichenButton("镜头 AF", onAf, Modifier.fillMaxWidth(), enabled = canAf)
            BeichenButton("放大 ${zoom}×", { onZoom(if (zoom == 4) 1 else zoom * 2) },
                Modifier.fillMaxWidth(), enabled = hasFrame, horizontalPadding = 4.dp)
        }
        if (!small) Text(when {
            live && hasFrame -> "手动调焦时可放大中心画面"
            live -> "等待实时画面"
            !canPreview -> "机身未提供 USB 取景，可试拍检查焦点"
            hasFrame -> "当前为静态画面，请开启取景"
            connected -> "请开启取景查看焦点"
            else -> "无需连接相机也可使用 OnStep 调焦"
        }, fontSize = 11.sp, color = c.textSecondary,
            modifier = Modifier.align(Alignment.BottomCenter).background(glass, shape).padding(8.dp))
    }
}
