package com.beichen.guider.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.guide.GuideState
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.theme.Beichen

@Composable
internal fun GuideAssistantBody(
    status: GuideIntro,
    hasReport: Boolean,
    onNext: () -> Unit,
    onMeasure: (Int) -> Unit,
    onLastReport: () -> Unit,
) {
    val c = Beichen.colors
    val durations = listOf(30, 60, 120)
    var selected by remember { mutableIntStateOf(1) }
    val ready = status.canMeasure
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.fillMaxWidth().background(c.surfaceElevated, RoundedCornerShape(14.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val title = when {
                    ready && status.demo -> "演示测量 · 模拟星场"
                    ready -> "测量漂移、抖动和赤纬空程"
                    status.state == GuideState.ASSISTANT -> "正在测量"
                    status.step == GuideStep.ACTIVE -> "当前任务正在运行"
                    !status.camera -> "等待导星相机画面"
                    else -> "等待赤道仪连接"
                }
                val message = when {
                    ready -> "助手会自动锁星，记录漂移和抖动，再向赤道仪发送脉冲测量空程。测量期间不做导星修正，请避开正式拍摄。"
                    status.state == GuideState.ASSISTANT -> "测量结束后会显示报告。关闭面板不会中断测量。"
                    status.step == GuideStep.ACTIVE -> "测量需要暂停导星修正。请先在导星页停止当前任务，再开始测量。"
                    !status.camera && !status.mount -> "测量漂移和空程需要导星相机和赤道仪。先选择导星相机，看到画面后再连接赤道仪。"
                    !status.camera -> "赤道仪已连接。选择导星相机并确认有清晰的星点后，再开始测量。"
                    else -> "已收到相机画面。连接赤道仪后，助手才能发送脉冲测量赤纬空程。"
                }
                Text(title, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Text(message, fontSize = 13.sp, lineHeight = 19.sp, color = c.textSecondary)
            }
            if (ready) {
                Text("漂移采样时长 · 推荐 60 秒", color = c.textPrimary, fontSize = 13.sp, lineHeight = 18.sp)
                BeichenSegmentedControl(durations.map { "$it 秒" }, selected, { selected = it }, height = 48.dp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasReport) BeichenButton("上次报告", onClick = onLastReport, modifier = Modifier.weight(1f), height = 48.dp)
            BeichenButton(
                text = if (ready) "开始测量" else status.action,
                onClick = { if (ready) onMeasure(durations[selected]) else onNext() },
                variant = BeichenButtonVariant.Primary, modifier = Modifier.weight(1.4f), height = 48.dp,
            )
        }
    }
}
