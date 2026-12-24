package com.beichen.guider.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenCard
import com.beichen.guider.ui.components.BeichenKeypadDialog
import com.beichen.guider.ui.components.BeichenScreenCanvas
import com.beichen.guider.ui.components.BeichenSegmentedControl
import com.beichen.guider.ui.components.BeichenTopBar
import com.beichen.guider.ui.components.HoldActionButton
import com.beichen.guider.ui.components.KeypadValueField
import com.beichen.guider.ui.components.MetricTile
import com.beichen.guider.ui.components.SectionHeader
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenTheme

private fun previewCallbacks() = MainOverlayCallbacks(
    onCameraSource = {},
    onStarMonitor = {},
    onCalibData = {},
    onLinkSummary = {},
    onAssistant = {},
    onMeasure = { _, _ -> },
    onFinishSampling = {},
    onAbortAssistant = {},
    onMonitorEnabled = {},
    onAssistantEncoders = {},
    onApplyAssistant = { _, _ -> },
    onPolarAlign = {},
    onDeviceProfiles = {},
    onRecalibrate = {},
    onClearCalibration = {},
    onClearStars = {},
    onCmdMonitor = {},
    onCameraDiag = {},
    onStopTrackingConfirmed = {},
    onResumeSidereal = {},
    onSwitchConnect = {},
    onDisconnectMount = {},
    onRefreshGuideRate = {},
    onShowRateHelp = {},
    onSaveSettings = {},
    onToggleDemoQuick = {},
)

@Composable
private fun ConsoleDashboardSample(nightRed: Boolean) {
    BeichenTheme(nightRed = nightRed) {
        val c = Beichen.colors
        BeichenScreenCanvas {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BeichenTopBar(
                    title = "地平线上 · 深空控制台",
                    subtitle = if (nightRed) "NIGHT RED VISION MODE" else "BEICHEN ASTRO WORKSTATION",
                    onBack = {},
                    statusText = "已连 · OnStepX WiFi",
                    statusColor = c.ok,
                    statusPulsing = true,
                    showNightToggle = true,
                    actions = {
                        BeichenButton(
                            text = "开始导星",
                            icon = Icons.Rounded.MyLocation,
                            variant = BeichenButtonVariant.Primary,
                            height = 32.dp,
                            onClick = {},
                        )
                    },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BeichenCard(modifier = Modifier.weight(1f)) {
                        SectionHeader("连接方式与光学参数", "支持 WiFi / USB / 蓝牙 SPP / BLE")
                        Spacer(Modifier.height(8.dp))
                        BeichenSegmentedControl(
                            items = listOf("WiFi", "USB", "SPP", "BLE"),
                            icons = listOf(
                                Icons.Rounded.Wifi,
                                Icons.Rounded.Usb,
                                Icons.Rounded.Bluetooth,
                                Icons.Rounded.Link,
                            ),
                            selectedIndex = 0,
                            onSelect = {},
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KeypadValueField("导星镜焦距", "200", unit = "mm", modifier = Modifier.weight(1f), onClick = {})
                            KeypadValueField("像元尺寸", "3.75", unit = "µm", modifier = Modifier.weight(1f), onClick = {})
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HoldActionButton("调焦 −", onHoldStart = {}, onHoldEnd = {}, modifier = Modifier.weight(1f))
                            HoldActionButton("调焦 +", onHoldStart = {}, onHoldEnd = {}, modifier = Modifier.weight(1f))
                        }
                    }

                    BeichenCard(modifier = Modifier.weight(1f)) {
                        SectionHeader("实时导星遥测", "PHD2 Hysteresis / ResistSwitch")
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetricTile("总 RMS", "0.48″", valueColor = c.accent, modifier = Modifier.weight(1f))
                            MetricTile("RA 误差", "+0.22″", valueColor = c.raColor, modifier = Modifier.weight(1f))
                            MetricTile("DEC 误差", "-0.14″", valueColor = c.decColor, modifier = Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetricTile("赤经 RA", "00:42:44", modifier = Modifier.weight(1f))
                            MetricTile("赤纬 DEC", "+41°16′09″", modifier = Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(10.dp))
                        BeichenButton(
                            text = "触发主相机快门",
                            icon = Icons.Rounded.Camera,
                            variant = BeichenButtonVariant.Primary,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {},
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "深空极光控制台", widthDp = 840, heightDp = 390, showBackground = true)
@Composable
fun DeepSpaceConsolePreview() {
    ConsoleDashboardSample(nightRed = false)
}

@Preview(name = "天文夜间红光模式", widthDp = 840, heightDp = 390, showBackground = true)
@Composable
fun NightRedConsolePreview() {
    ConsoleDashboardSample(nightRed = true)
}

@Preview(name = "主控台工具抽屉", widthDp = 840, heightDp = 390, showBackground = true)
@Composable
fun MainToolsSheetPreview() {
    val state = MainOverlayState().apply {
        toolsOpen = true
        demoMode = true
    }
    BeichenTheme(nightRed = false) {
        BeichenScreenCanvas {
            MainConsoleOverlayHost(state = state, cb = previewCallbacks())
        }
    }
}

@Preview(name = "主控台导星参数设置抽屉", widthDp = 840, heightDp = 390, showBackground = true)
@Composable
fun MainSettingsSheetPreview() {
    val state = MainOverlayState().apply {
        settingsOpen = true
        focalMm = "200"
        pixelUm = "3.75"
        binning = 1
        exposureSec = "2.0"
        camActualSize = 640 to 480
    }
    BeichenTheme(nightRed = false) {
        BeichenScreenCanvas {
            MainConsoleOverlayHost(state = state, cb = previewCallbacks())
        }
    }
}

@Preview(name = "横屏内置数字键盘", widthDp = 840, heightDp = 390, showBackground = true)
@Composable
fun BeichenKeypadPreview() {
    BeichenTheme(nightRed = false) {
        BeichenScreenCanvas {
            BeichenKeypadDialog(
                title = "导星镜焦距（mm）",
                initialValue = "200",
                onConfirm = {},
                onDismiss = {},
            )
        }
    }
}
