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
import com.beichen.guider.guide.GuideState
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.theme.Beichen

internal enum class GuideStep { CAMERA, MOUNT, STAR, START, ACTIVE }
internal enum class GuideEntry(val label: String) {
    INTRO("使用引导"), CAMERA("选择相机"), MOUNT("连接赤道仪"), START("开始导星")
}

internal data class GuideIntro(
    val camera: Boolean = false,
    val mount: Boolean = false,
    val stars: Int = 0,
    val selected: Boolean = false,
    val calibrated: Boolean = false,
    val demo: Boolean = false,
    val state: GuideState = GuideState.IDLE,
) {
    val step get() = when {
        state != GuideState.IDLE && state != GuideState.ERROR -> GuideStep.ACTIVE
        !camera -> GuideStep.CAMERA
        !mount -> GuideStep.MOUNT
        !selected -> GuideStep.STAR
        else -> GuideStep.START
    }

    // 引导只在待机时接管缺设备的入口。正在运行时始终保留停止操作。
    val entry get() = when (step) {
        GuideStep.CAMERA -> if (!mount && !demo) GuideEntry.INTRO else GuideEntry.CAMERA
        GuideStep.MOUNT -> GuideEntry.MOUNT
        GuideStep.ACTIVE -> null
        else -> GuideEntry.START
    }
    val canTryDemo get() = !demo && !camera && !mount && step == GuideStep.CAMERA
    // 助手自行锁星，只要求已有画面、赤道仪就绪且没有正在运行的任务。
    val canMeasure get() = step == GuideStep.STAR || step == GuideStep.START
    val action get() = when (step) {
        GuideStep.CAMERA -> "选择导星相机"
        GuideStep.MOUNT -> "连接赤道仪"
        GuideStep.STAR -> if (stars > 0) "自动选星" else "查看画面"
        GuideStep.START -> "返回导星页"
        GuideStep.ACTIVE -> "查看导星状态"
    }
    val instruction get() = when (step) {
        GuideStep.CAMERA -> "用 OTG 数据线连接导星相机，选择设备并允许 USB 访问。看到实时画面后再对焦。拍摄用的索尼或尼康相机请到「主相机」页连接。"
        GuideStep.MOUNT -> "已收到相机画面。选择赤道仪的连接方式。使用 Wi-Fi 时，先把手机连到赤道仪热点，再核对 IP 和端口。"
        GuideStep.STAR -> if (stars > 0) "当前检出 ${stars} 颗星。可以自动选星，也可以返回画面点选一颗圆而清晰、没有饱和的星。"
            else "当前没有检出星点。先检查镜头盖、对焦和曝光间隔，看到清晰星点后点「自动选星」。"
        GuideStep.START -> if (calibrated) "已选星，已有校准数据。核对设备和导星速率后，在导星页点「开始导星」。"
            else "已选星。请先核对焦距、像元和导星速率。点「开始导星」后会自动校准，校准期间保持设备稳定。"
        GuideStep.ACTIVE -> when (state) {
            GuideState.CALIBRATING -> "正在校准，请保持设备稳定，等待校准完成。"
            GuideState.ACQUIRING -> "正在锁定星点，请观察相机画面。"
            GuideState.STAR_LOST -> "星点丢失。检查云层、对焦和相机画面，必要时停止导星后重新选星。"
            GuideState.ASSISTANT -> "导星助手正在测量，请等待测量完成。"
            else -> "导星正在运行。查看 RMS 和误差曲线，收起面板不会停止导星。"
        }
    }
}

@Composable
internal fun GuideIntroBody(status: GuideIntro, onAction: () -> Unit, onDemo: () -> Unit) {
    val c = Beichen.colors
    val labels = listOf("相机", "赤道仪", "选星", "导星")
    val done = listOf(status.camera, status.mount, status.camera && status.selected, status.state == GuideState.GUIDING)
    val index = status.step.ordinal.coerceAtMost(3)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                labels.forEachIndexed { i, label ->
                    val color = when {
                        done[i] -> c.ok
                        i == index -> c.accent
                        else -> c.textMuted
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.fillMaxWidth().height(3.dp).background(color, RoundedCornerShape(3.dp)))
                        Text(if (done[i]) "✓ $label" else "${i + 1} $label", color = color, fontSize = 12.sp)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().background(c.surfaceElevated, RoundedCornerShape(14.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(if (status.step == GuideStep.ACTIVE) "当前任务" else "第 ${index + 1} 步 · ${status.action}",
                    fontSize = 16.sp, color = c.textPrimary, fontWeight = FontWeight.Bold)
                Text(status.instruction, fontSize = 13.sp, lineHeight = 20.sp, color = c.textSecondary)
            }
            Text(if (status.demo) "点顶栏「演示模式」可退出演示。"
                else "引导可随时关闭，之后从「工具中心 → 使用引导」继续。", color = c.textMuted, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (status.canTryDemo) BeichenButton("无设备演示", onClick = onDemo, modifier = Modifier.weight(1f), height = 44.dp)
            BeichenButton(status.action, onClick = onAction, modifier = Modifier.weight(1.25f),
                height = 44.dp, variant = BeichenButtonVariant.Primary)
        }
    }
}
