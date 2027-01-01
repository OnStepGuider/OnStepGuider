package com.beichen.guider.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.observing.*
import com.beichen.guider.onstep.MountPointing
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class BoardCamera(val image: Bitmap?, val name: String?, val hint: String, val live: Boolean)
internal data class BoardMount(val state: String, val tracking: Boolean, val pointing: MountPointing?)
internal data class BoardReading(
    val reading: ObservationReading,
    val main: BoardCamera,
    val guider: BoardCamera,
    val mount: BoardMount,
    val remaining: String?,
    val demo: Boolean,
)
internal class BoardActions(
    val fullGuide: () -> Unit,
    val mainCamera: () -> Unit,
    val mount: () -> Unit,
    val guideCamera: () -> Unit,
    val pip: (() -> Unit)?,
    val toggle: (String, Long) -> Boolean,
)

/** 工作台只持有当前已经渲染的两张位图。页面不可见时由宿主移出组合，停止所有 UI 采样。 */
@Composable
internal fun ObservationBoard(read: () -> BoardReading, actions: BoardActions) {
    var data by remember { mutableStateOf(read()) }
    LaunchedEffect(read) {
        while (isActive) {
            data = read()
            delay(if (data.reading.thermal.severe) 1_000 else 350)
        }
    }
    val c = Beichen.colors
    BoxWithConstraints(Modifier.fillMaxSize().background(c.bgDeep)) {
        val landscape = maxWidth >= 430.dp && maxWidth > maxHeight
        val short = landscape && (maxHeight < 410.dp || maxWidth < 650.dp)
        val cramped = maxWidth < 490.dp
        val narrowHeader = maxWidth < 540.dp
        val minHeight = when {
            short -> 244.dp
            landscape -> 394.dp
            cramped -> 775.dp
            else -> 636.dp
        }
        val spaces = Arrangement.spacedBy(if (short) 7.dp else 12.dp)
        val height = maxHeight.coerceAtLeast(minHeight)
        val scroll = if (maxHeight < minHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.fillMaxWidth().then(scroll).height(height), verticalArrangement = spaces) {
            BoardHeader(data, actions, compact = short || cramped, narrow = narrowHeader)
            if (landscape) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = spaces) {
                    Column(Modifier.weight(if (cramped) .94f else if (short) 1.2f else 1.43f), verticalArrangement = spaces) {
                        BoardPreview(data.main, true, actions.mainCamera, short, Modifier.weight(1f))
                        SequencePanel(data, actions, short)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = spaces) {
                        GuidePanel(data.reading.guide, actions.fullGuide, short, Modifier.weight(if (short) 1f else .95f))
                        if (short) {
                            Row(Modifier.weight(.86f), horizontalArrangement = spaces) {
                                MountPanel(data.mount, actions.mount, true, Modifier.weight(1.02f).fillMaxHeight())
                                BoardPreview(data.guider, false, actions.guideCamera, true, Modifier.weight(1f))
                            }
                        } else {
                            MountPanel(data.mount, actions.mount, false)
                            BoardPreview(data.guider, false, actions.guideCamera, false, Modifier.weight(1f))
                        }
                    }
                }
            } else {
                BoardPreview(data.main, true, actions.mainCamera, false, Modifier.weight(1.25f))
                SequencePanel(data, actions, false)
                if (cramped) {
                    GuidePanel(data.reading.guide, actions.fullGuide, false, Modifier.weight(1f))
                    BoardPreview(data.guider, false, actions.guideCamera, false, Modifier.weight(1f))
                } else {
                    Row(Modifier.weight(1f), horizontalArrangement = spaces) {
                        GuidePanel(data.reading.guide, actions.fullGuide, false, Modifier.weight(1.27f).fillMaxHeight())
                        BoardPreview(data.guider, false, actions.guideCamera, false, Modifier.weight(1f))
                    }
                }
                MountPanel(data.mount, actions.mount, false)
            }
        }
    }
}

@Composable
private fun BoardHeader(data: BoardReading, actions: BoardActions, compact: Boolean, narrow: Boolean) {
    val c = Beichen.colors
    val budget = data.reading.thermal
    val thermalColor = when {
        budget.severe -> c.danger
        budget.elevated -> c.warn
        else -> c.textSecondary
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)) {
        if (!narrow) Text(if (data.demo) "观测工作台 · 演示" else "观测工作台",
            fontSize = if (compact) 15.sp else 20.sp, color = c.textPrimary, fontWeight = FontWeight.SemiBold)
        Box {
            var show by remember { mutableStateOf(false) }
            Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable { show = true }
                .height(if (compact) 36.dp else 42.dp).padding(horizontal = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Thermostat, null, tint = thermalColor, modifier = Modifier.size(18.dp))
                Text("手机${budget.label}", color = thermalColor, fontSize = 12.sp, maxLines = 1)
            }
            DropdownMenu(expanded = show, onDismissRequest = { show = false }, containerColor = c.surfaceElevated) {
                Column(Modifier.widthIn(max = 288.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("手机温控 · ${budget.label}", color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(budget.advice, color = thermalColor, fontSize = 13.sp)
                    budget.loadText?.let { Text("热负荷 $it（100% 为严重限速阈值）", color = c.textSecondary, fontSize = 12.sp) }
                    Text("仅调整显示与辅助分析，保留导星采样和拍摄参数。", color = c.textSecondary, fontSize = 12.sp)
                }
            }
        }
        if (budget.severe && !narrow) Text(if (budget.critical) "请立即降温" else "已自动降载",
            color = c.danger, fontSize = 12.sp, maxLines = 1)
        Spacer(Modifier.weight(1f))
        if (actions.pip != null && data.reading.guide.phase.observing) {
            BeichenButton("导星小窗", actions.pip, icon = Icons.Outlined.PictureInPictureAlt,
                height = if (compact) 36.dp else 42.dp, horizontalPadding = 8.dp)
        }
        BeichenButton("完整导星", actions.fullGuide, icon = Icons.Outlined.OpenInFull,
            height = if (compact) 36.dp else 42.dp, horizontalPadding = 8.dp)
    }
}

@Composable
private fun Panel(modifier: Modifier, onClick: (() -> Unit)? = null, alert: Boolean = false, content: @Composable () -> Unit) {
    val c = Beichen.colors
    val shape = RoundedCornerShape(16.dp)
    Surface(modifier.fillMaxWidth().clip(shape).then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)),
        shape = shape, color = if (alert) c.dangerSoft else c.surface,
        border = BorderStroke(1.dp, if (alert) c.dangerBorder else c.borderSubtle), content = content)
}

@Composable
private fun PanelLabel(
    title: String, subtitle: String?, color: Color, compact: Boolean, live: Boolean = false, arrow: Boolean = true,
) {
    val c = Beichen.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, color = c.textPrimary, fontWeight = FontWeight.SemiBold,
            fontSize = if (compact) 12.sp else 14.sp, maxLines = 1)
        if (live) Spacer(Modifier.size(6.dp).background(c.ok, CircleShape))
        Text(subtitle.orEmpty(), Modifier.weight(1f), color = color,
            fontSize = if (compact) 11.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (arrow) Icon(Icons.Outlined.ChevronRight, null, tint = c.textMuted, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun BoardPreview(camera: BoardCamera, main: Boolean, open: () -> Unit, compact: Boolean, modifier: Modifier) {
    val c = Beichen.colors
    val title = if (main) "主相机" else "导星相机"
    Panel(modifier, open) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 6.dp else 11.dp)) {
                PanelLabel(title, camera.name, c.textSecondary, compact, camera.live, arrow = main || !compact)
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
                val image = camera.image?.takeUnless { it.isRecycled }
                if (image != null) {
                    Image(image.asImageBitmap(), "$title · ${camera.hint}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    if (!camera.live && maxHeight > 90.dp) {
                        Text(camera.hint, Modifier.align(Alignment.BottomStart).padding(10.dp)
                            .background(c.surfaceGlass, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 4.dp),
                            color = c.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    val paneHeight = maxHeight
                    Column(Modifier.padding(5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        if (paneHeight > 84.dp) Icon(if (main) Icons.Outlined.PhotoCamera else Icons.Outlined.GpsFixed,
                            null, Modifier.size(if (paneHeight > 190.dp) 36.dp else 25.dp), tint = c.textMuted)
                        Text(camera.hint, color = c.textSecondary, fontSize = if (compact) 11.sp else 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun GuidePanel(guide: GuideReadout, open: () -> Unit, compact: Boolean, modifier: Modifier) {
    val c = Beichen.colors
    val status = if (guide.warning) c.danger else if (guide.phase.observing) c.ok else c.textSecondary
    Panel(modifier, open, alert = guide.warning) {
        Column(Modifier.fillMaxSize().padding(if (compact) 9.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp)) {
            val alert = if ((guide.lost || guide.waitingForFrame) && guide.elapsedSec > 0) " · ${guide.elapsedSec} 秒" else ""
            PanelLabel("导星曲线", guide.label + alert, status, compact)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 5.dp)) {
                Text("RMS", fontSize = 11.sp, color = c.textSecondary)
                Text(guide.rmsText, fontSize = if (compact) 17.sp else 22.sp,
                    fontWeight = FontWeight.SemiBold, color = c.textPrimary, maxLines = 1)
                Spacer(Modifier.width(3.dp))
                Text("SNR ${guide.snrText}", fontSize = if (compact) 12.sp else 14.sp, color = c.textPrimary, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text("RA", fontSize = 11.sp, color = c.raColor, maxLines = 1)
                Text("DEC", fontSize = 11.sp, color = c.decColor, maxLines = 1)
            }
            GuideTrend(guide.points, Modifier.fillMaxWidth().weight(1f), compact)
            if (!compact) {
                val detail = when {
                    !guide.phase.observing -> "启动导星后显示实时偏差"
                    guide.waitingForFrame -> "检查相机连接"
                    guide.lost -> "连续丢失 ${guide.lostFrames} 帧"
                    guide.phase == com.beichen.guider.guide.GuideState.CALIBRATING -> guide.step
                    else -> "采样 ${guide.intervalText} · 连续丢失 0 帧"
                }
                Text(detail, color = if (guide.warning) c.danger else c.textSecondary,
                    fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun MountPanel(mount: BoardMount, open: () -> Unit, compact: Boolean, modifier: Modifier = Modifier) {
    val c = Beichen.colors
    val p = mount.pointing
    val stale = p != null && p.ageSeconds >= 12
    val color = if (mount.tracking) c.ok else c.textSecondary
    Panel(modifier, open) {
        Column(Modifier.padding(if (compact) 9.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 8.dp)) {
            val state = mount.state + when {
                !stale -> ""
                compact -> " · 上次"
                else -> " · 上次读取于 ${remainingLabel(p!!.ageSeconds * 1000)}前"
            }
            PanelLabel("赤道仪", state, color, compact, arrow = !compact)
            @Composable fun coordinate(label: String, text: String?, tint: Color) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label, color = tint, fontSize = 11.sp, modifier = Modifier.width(26.dp))
                    Text(text ?: "—", fontSize = if (compact) 12.sp else 16.sp,
                        color = if (stale) c.textSecondary else c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (compact) {
                coordinate("RA", p?.ra, c.raColor)
                coordinate("DEC", p?.dec, c.decColor)
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { coordinate("RA", p?.ra, c.raColor) }
                Box(Modifier.weight(1f)) { coordinate("DEC", p?.dec, c.decColor) }
            }
        }
    }
}

@Composable
private fun SequencePanel(data: BoardReading, actions: BoardActions, compact: Boolean) {
    val seq = data.reading.capture
    val c = Beichen.colors
    val gap = if (compact) 6.dp else 10.dp
    Panel(Modifier, if (seq == null) actions.mainCamera else null) {
        Column(Modifier.padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 7.dp else 13.dp),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            if (seq == null) {
                val activity = data.reading.uvcCapture
                PanelLabel("拍摄序列", activity ?: "前往主相机设置拍摄",
                    if (activity == null) c.textSecondary else c.ok, compact)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${seq.stageLabel}  ·  ${seq.countLabel}", color = c.textPrimary,
                            fontWeight = FontWeight.SemiBold, fontSize = if (compact) 12.sp else 15.sp, maxLines = 1)
                        val detail = listOfNotNull(seq.exposureMs?.let { "曝光 ${durationMs(it)}" },
                            data.remaining?.let { "预计剩余 $it" }).joinToString(" · ")
                        if (detail.isNotEmpty()) Text(detail, color = c.textSecondary, fontSize = if (compact) 11.sp else 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (seq.canPause) BeichenButton(seq.actionLabel, { actions.toggle(seq.id, seq.revision) },
                        height = if (compact) 36.dp else 42.dp, horizontalPadding = 8.dp)
                }
                if (seq.total > 1) Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.surfaceHighest)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((seq.completed.toFloat() / seq.total).coerceIn(0f, 1f))
                        .background(c.accent))
                }
            }
        }
    }
}
