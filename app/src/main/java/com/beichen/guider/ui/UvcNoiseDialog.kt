package com.beichen.guider.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcDenoise
import com.beichen.guider.ui.components.*
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.util.Prefs

@Composable
internal fun UvcNoiseDialog(
    prefs: Prefs, onDismiss: () -> Unit, onApply: (UvcDenoise, Int) -> Unit,
) {
    val c = Beichen.colors
    var options by remember { mutableStateOf(prefs.uvcDenoise) }
    var white by remember { mutableIntStateOf(prefs.uvcWhitePoint) }
    val samples = remember { FrameHub.latest?.uvcSamples?.takeIf { it > 0 && FrameHub.isCameraFresh() } }
    ConsoleDialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 500.dp).fillMaxWidth(),
            color = c.surface, shape = RoundedCornerShape(16.dp),
        ) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("UVC 降噪与预览", color = c.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text(samples?.let { "最近取样 · $it 帧" } ?: "未连接 · 可预设", color = c.textSecondary, fontSize = 11.sp)
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text("多帧平均", color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(5.dp))
                    val limits = listOf(1, 4, 8)
                    BeichenSegmentedControl(listOf("单帧", "最多 4 帧", "最多 8 帧"), limits.indexOf(options.frames),
                        { options = options.copy(frames = limits[it]) })
                    Spacer(Modifier.height(5.dp))
                    Text("只合成最近 ${FrameHub.minIntervalMs} ms 内的画面。导星脉冲后重新取样，拍暗场时暂停降噪。",
                        color = c.textSecondary, fontSize = 11.sp, lineHeight = 15.sp)
                    @Composable fun hot(modifier: Modifier) {
                        BeichenSwitchRow("剔除热像素", options.hotPixels, { options = options.copy(hotPixels = it) },
                            modifier, "抑制孤立亮点，减少误选星")
                    }
                    @Composable fun median(modifier: Modifier) {
                        BeichenSwitchRow("3 × 3 中值滤波", options.median, { options = options.copy(median = it) },
                            modifier, "小星点消失时请关闭")
                    }
                    BoxWithConstraints {
                        if (maxWidth >= 410.dp) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                hot(Modifier.weight(1f))
                                median(Modifier.weight(1f))
                            }
                        } else {
                            Column { hot(Modifier); median(Modifier) }
                        }
                    }
                    Text("预览亮度 · 仅影响显示", color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(5.dp))
                    val whites = listOf(255, 128, 0)
                    BeichenSegmentedControl(listOf("原始亮度", "增强 2×", "自动拉伸"), whites.indexOf(white),
                        { white = whites[it] })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton("恢复默认", { options = UvcDenoise(); white = 0 }, modifier = Modifier.weight(1f),
                        variant = BeichenButtonVariant.Ghost)
                    BeichenButton("取消", onDismiss, modifier = Modifier.weight(1f))
                    BeichenButton("应用", { onApply(options, white) }, modifier = Modifier.weight(1f),
                        variant = BeichenButtonVariant.Primary)
                }
            }
        }
    }
}
