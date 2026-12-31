package com.beichen.guider.ui.components

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.ui.theme.Beichen

internal tailrec fun Context.console(): MainActivity? = when (this) {
    is MainActivity -> this
    is ContextWrapper -> baseContext.console()
    else -> null
}

/** 弹窗拦截了主窗口的触摸，必须在当前窗口提供同一条停止指令。 */
@Composable
internal fun MountStop(modifier: Modifier = Modifier, moving: Boolean = false, compact: Boolean = false) {
    val console = LocalContext.current.console() ?: return
    val red = Beichen.colors.danger
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.clip(shape).background(if (moving) red else Color(0xff2a161e))
            .border(1.dp, red.copy(alpha = 0.72f), shape)
            .clickable(role = Role.Button, onClickLabel = "停止赤道仪转动") { console.stopMount() }
            .sizeIn(minWidth = 64.dp, minHeight = 40.dp)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        // The tour overlays an existing, fixed-width control. Keep the entire STOP label visible.
        val size = if (compact) with(LocalDensity.current) { minOf(14.dp, 12.sp.toDp()).toSp() } else 12.sp
        Text(if (compact) "STOP" else "■ STOP", color = if (moving) Color.White else red, fontSize = size,
            maxLines = 1, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun ConsoleDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    val console = LocalContext.current.console()
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        if (console == null) content() else Column(horizontalAlignment = Alignment.End) {
            MountStop(Modifier.padding(bottom = 4.dp))
            Box { content() }
        }
    }
}
