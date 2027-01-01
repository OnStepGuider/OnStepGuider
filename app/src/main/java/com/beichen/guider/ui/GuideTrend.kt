package com.beichen.guider.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.observing.GuidePoint
import com.beichen.guider.observing.GuideReadout
import com.beichen.guider.observing.ThermalBudget
import com.beichen.guider.ui.theme.Beichen
import kotlin.math.abs
import kotlin.math.ceil

/** 同一条历史曲线在画中画和工作台均按角秒绘制。断帧时保留历史，但不连接缺口。 */
@Composable
internal fun GuideTrend(points: List<GuidePoint>, modifier: Modifier, compact: Boolean = false) {
    val c = Beichen.colors
    val limit = remember(points) {
        ceil(points.maxOfOrNull { maxOf(abs(it.ra), abs(it.dec)) } ?: 0f).coerceAtLeast(1f)
    }
    Box(modifier.semantics { contentDescription = "赤经和赤纬误差曲线，正负${limit.toInt()}角秒" }) {
        Canvas(Modifier.fillMaxSize().padding(vertical = 4.dp)) {
            val mid = size.height / 2
            val w = size.width
            for (line in 0..4) {
                val y = size.height * line / 4
                drawLine(if (line == 2) c.textMuted.copy(alpha = .52f) else c.borderSubtle,
                    Offset(0f, y), Offset(w, y), 1.dp.toPx())
            }
            if (!compact) for (line in 1..5) {
                val x = w * line / 6
                drawLine(c.borderSubtle, Offset(x, 0f), Offset(x, size.height))
            }
            if (points.isEmpty()) return@Canvas
            val stride = w / (points.size - 1).coerceAtLeast(if (compact) 20 else 40)
            for (isRa in listOf(true, false)) {
                val color = if (isRa) c.raColor else c.decColor
                val path = Path()
                points.forEachIndexed { i, p ->
                    val x = w - stride * (points.lastIndex - i)
                    val y = mid - (if (isRa) p.ra else p.dec) * mid / limit
                    if (p.breakBefore || i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    if (i == points.lastIndex) drawCircle(color, 2.dp.toPx(), Offset(x, y))
                }
                drawPath(path, color, style = Stroke(width = (if (compact) 1.4f else 1.8f).dp.toPx(),
                    join = StrokeJoin.Round, cap = StrokeCap.Round))
            }
        }
        if (!compact) {
            Text("±${limit.toInt()}″", color = c.textSecondary, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopStart))
            if (points.isEmpty()) Text("等待导星数据", color = c.textMuted, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.Center).background(c.surface).padding(horizontal = 8.dp))
        }
    }
}

@Composable
internal fun PipGuideView(g: GuideReadout, thermal: ThermalBudget) {
    val c = Beichen.colors
    val warning = g.warning || thermal.severe
    val heat = if (thermal.critical) "立即降温" else "手机过热"
    BoxWithConstraints(Modifier.fillMaxSize().background(if (warning) c.dangerSoft else c.bgDeep)) {
        val small = maxWidth < 205.dp || maxHeight < 106.dp
        val font = if (small) 11.sp else 13.sp
        val status = when {
            g.waitingForFrame -> "等画面"
            g.lost -> if (g.elapsedSec > 0) "丢星 ${g.elapsedSec}s" else "丢星回捕中"
            else -> g.label
        }
        Column(Modifier.fillMaxSize().padding(horizontal = if (small) 7.dp else 10.dp, vertical = 5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(6.dp).background(if (warning) c.danger else c.ok, CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(status, Modifier.weight(1f), color = if (g.warning) c.danger else c.textPrimary,
                    fontSize = font, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(if (thermal.severe && g.warning) heat else "RMS ${g.rmsText}",
                    color = if (thermal.severe && g.warning) c.danger else c.textPrimary,
                    fontSize = font, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            GuideTrend(g.points, Modifier.fillMaxWidth().weight(1f), compact = true)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("RA", color = c.raColor, fontSize = font, maxLines = 1)
                Text("DEC", color = c.decColor, fontSize = font, maxLines = 1)
                Text("SNR ${g.snrText}", color = c.textPrimary, fontSize = font, maxLines = 1)
                Text(if (thermal.severe && !g.warning) heat else "丢 ${g.lostFrames} 帧",
                    color = if (warning) c.danger else c.textSecondary, fontSize = font, maxLines = 1)
            }
        }
    }
}
