package com.beichen.guider.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.onstep.MountCmd
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 赤道仪限位全局锁定页。
 *
 * - 全屏遮罩，吞掉返回键与一切底层交互；
 * - 一条警告 + 「一键脱困（回零 :hC#）」按钮 + 「长按 5 秒确认」按钮；
 * - 脱困：本固件 LIMIT_MANUAL_HOME_ESCAPE 下，限位锁住时唯一可执行的运动就是回零命令，
 *   故下发 :hC# 让赤道仪穿过限位走回 Home（固件不回应答，用 fire 发出）；
 * - 按住满 5 秒才调用 [LimitAlarm.acknowledge] 并 finish，中途松开进度清零。
 */
class LimitLockoutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(this)
        val reason = intent?.getStringExtra(LimitAlarm.EXTRA_REASON) ?: "赤道仪限位被触发"

        setContent {
            BeichenTheme(nightRed = BeichenThemeState.nightRed) {
                LockoutScreen(reason = reason, onConfirmed = {
                    LimitAlarm.acknowledge()
                    finish()
                })
            }
        }
    }

    override fun onBackPressed() {
        // 不调用 super，禁止返回退出
    }
}

@Composable
private fun LockoutScreen(reason: String, onConfirmed: () -> Unit) {
    val c = Beichen.colors
    val holdSeconds = 5f
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    // 一键脱困确认弹窗；弹窗打开时不吞返回键，方便取消
    var showEscapeDialog by remember { mutableStateOf(false) }
    // 脱困命令下发状态：null=未下发 / "sending" / "sent" / "error:..."
    var escapeState by remember { mutableStateOf<String?>(null) }

    // 吞掉返回键：限位未确认且脱困弹窗未打开时不允许离开
    BackHandler(enabled = !showEscapeDialog) { /* 忽略 */ }

    fun sendEscapeCommand() {
        showEscapeDialog = false
        escapeState = "sending"
        scope.launch(Dispatchers.IO) {
            val client = Core.client
            // :hC# 在本固件里 numericReply=false，固件不回应答，必须用 fire 发出，
            // 用 cmd 会白等 2s 超时（Home.command.cpp:33-37）。
            client.fire(MountCmd.GOTO_HOME)
            withContext(Dispatchers.Main) {
                escapeState = "sent"
                Toast.makeText(
                    context,
                    "已下发回零脱困命令（:hC#），请观察赤道仪",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1A0606))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(c.surface)
                .border(2.dp, c.danger, RoundedCornerShape(20.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                Icons.Rounded.Warning,
                contentDescription = null,
                tint = c.danger,
                modifier = Modifier.size(56.dp),
            )
            Text(
                "警告：赤道仪限位被触发，请立刻停机检查。",
                color = c.danger,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = 27.sp,
            )
            Text(
                reason,
                color = c.textSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )

            // ---- 一键脱困（回零） ----
            BeichenButton(
                text = when (escapeState) {
                    "sending" -> "正在下发回零命令…"
                    "sent" -> "重新发送回零命令"
                    else -> "一键脱困（回零 Home）"
                },
                onClick = { showEscapeDialog = true },
                icon = Icons.Rounded.Home,
                variant = BeichenButtonVariant.DangerGhost,
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp,
                enabled = escapeState != "sending",
                loading = escapeState == "sending",
            )
            Text(
                text = when (escapeState) {
                    "sent" -> "回零命令已下发：赤道仪将绕过限位开关走回 Home 位置。到位后请重新 GOTO 目标并恢复跟踪。"
                    else -> "限位锁住时仅回零命令可执行。脱困会让赤道仪走回 Home 并停止跟踪，到位后需重新对准。"
                },
                color = if (escapeState == "sent") c.ok else c.textMuted,
                fontSize = 11.5.sp,
                textAlign = TextAlign.Center,
                lineHeight = 17.sp,
            )

            Spacer(Modifier.height(2.dp))
            HoldToConfirmButton(
                label = "长按 5 秒确认",
                seconds = holdSeconds,
                onComplete = onConfirmed,
            )
            Text(
                "确认前屏幕已锁定。检查赤道仪限位开关、线缆与目标位置，排除危险后再确认返回。",
                color = c.textMuted,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp,
            )
        }
    }

    if (showEscapeDialog) {
        AlertDialog(
            onDismissRequest = { showEscapeDialog = false },
            containerColor = c.surface,
            title = {
                Text("一键脱困（回零）", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
            },
            text = {
                Text(
                    "将向赤道仪发送回零命令 :hC#。\n\n" +
                        "按你固件的 LIMIT_MANUAL_HOME_ESCAPE 机制，限位触发时所有运动都被拒绝，只有回零命令可穿过限位开关把赤道仪带回 Home 位置。\n\n" +
                        "注意：请先确认赤道仪周围无障碍、线缆无缠绕；回零过程中跟踪会关闭，到位后需重新 GOTO 目标并恢复跟踪。",
                    fontSize = 13.sp, lineHeight = 19.sp, color = c.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { sendEscapeCommand() }) {
                    Text("确认脱困", color = c.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEscapeDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 长按按钮：按住时进度 0→1，满 [seconds] 秒触发 [onComplete]；中途松开或移出则清零。
 * 用 pointerInput 手动计时，不依赖第三方手势 API。
 */
@Composable
private fun HoldToConfirmButton(label: String, seconds: Float, onComplete: () -> Unit) {
    val c = Beichen.colors
    var progress by remember { mutableFloatStateOf(0f) }
    var pressing by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }

    // 按住期间用协程推进进度；松开由 pointerInput 置 pressing=false
    androidx.compose.runtime.LaunchedEffect(pressing) {
        if (!pressing || completed) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (pressing && !completed) {
            val elapsed = (System.currentTimeMillis() - start) / 1000f
            progress = (elapsed / seconds).coerceIn(0f, 1f)
            if (progress >= 1f) {
                completed = true
                onComplete()
                break
            }
            delay(30)
        }
        if (!completed) progress = 0f
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (pressing) c.danger else c.surfaceElevated)
            .border(2.dp, c.danger, RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressing = true
                    // 等抬起或取消：只要还有按下的指针就继续
                    do {
                        val event = awaitPointerEvent()
                        val anyDown = event.changes.any { it.pressed }
                    } while (anyDown && !completed)
                    pressing = false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // 进度条作为按钮底色填充
        if (progress > 0f) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxSize(),
                color = c.danger.copy(alpha = 0.55f),
                trackColor = Color.Transparent,
            )
        }
        Text(
            if (completed) "已确认" else label,
            color = if (pressing) Color.White else c.danger,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
