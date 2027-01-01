package com.beichen.guider.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.theme.Beichen

/** 镜头半按与 OnStep 调焦必须各自显式触发，不能靠有没有光圈猜测对焦设备。 */
@Composable
internal fun FocusPanel(
    zoom: Int, canAf: Boolean, canMove: Boolean, live: Boolean, connected: Boolean, hasFrame: Boolean,
    canPreview: Boolean,
    onZoom: (Int) -> Unit, onClose: () -> Unit, onLive: () -> Unit, onAf: () -> Unit,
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
                Text("OnStep 调焦", Modifier.weight(1f), color = c.textPrimary,
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                BeichenButton("完成", onClose, variant = BeichenButtonVariant.Ghost,
                    height = 36.dp, horizontalPadding = 8.dp)
            }
            MotorFocusActions(enabled = canMove)
        }
        if ((connected && canPreview) || canAf || hasFrame) Column(
            Modifier.align(Alignment.CenterEnd).width(if (small) 128.dp else 146.dp)
                .background(glass, shape).verticalScroll(rememberScrollState()).padding(9.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (connected && canPreview) BeichenButton(if (live) "停止取景" else "开启取景",
                onLive, Modifier.fillMaxWidth())
            if (canAf) BeichenButton("镜头 AF", onAf, Modifier.fillMaxWidth())
            if (hasFrame) BeichenButton("放大 ${zoom}×", { onZoom(if (zoom == 4) 1 else zoom * 2) },
                Modifier.fillMaxWidth(), horizontalPadding = 4.dp)
        }
        if (!small && connected && !(live && hasFrame)) Text(when {
            live -> "等待实时画面"
            hasFrame -> "静态画面"
            !canPreview -> "机身不支持 USB 取景，请试拍检查焦点"
            else -> "开启取景查看焦点"
        }, fontSize = 11.sp, color = c.textSecondary,
            modifier = Modifier.align(Alignment.BottomCenter).background(glass, shape).padding(8.dp))
    }
}
