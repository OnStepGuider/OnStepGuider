package com.beichen.guider.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.FrameRender
import com.beichen.guider.ui.theme.Beichen
import kotlin.math.roundToInt

private const val THUMB_EDGE = 240

/** 与解算器读取相同的亮度平面，分块取峰保留细星。缩略帧不持有原图或宽帧。 */
internal fun gotoThumbnailFrame(frame: FrameHub.Frame): FrameHub.Frame? {
    val w = frame.width
    val h = frame.height
    if (w <= 0 || h <= 0 || w.toLong() * h > frame.data.size) return null
    val scale = THUMB_EDGE.toDouble() / maxOf(w, h, THUMB_EDGE)
    val width = (w * scale).roundToInt().coerceAtLeast(1)
    val height = (h * scale).roundToInt().coerceAtLeast(1)
    val pixels = ByteArray(width * height)
    val edges = IntArray(width + 1) { (it.toLong() * w / width).toInt() }
    for (y in 0 until height) {
        val top = (y.toLong() * h / height).toInt()
        val bottom = ((y + 1L) * h / height).toInt()
        for (x in 0 until width) {
            var peak = 0
            for (row in top until bottom) {
                val offset = row * w
                for (i in offset + edges[x] until offset + edges[x + 1]) {
                    peak = maxOf(peak, frame.data[i].toInt() and 0xff)
                }
            }
            pixels[y * width + x] = peak.toByte()
        }
    }
    return FrameHub.Frame(pixels, width, height, frame.timestampMs, frame.seq)
}

/** 调用方在后台生成一次，附近解与盲解共用同一张图。 */
internal fun gotoThumbnail(frame: FrameHub.Frame): Bitmap? =
    gotoThumbnailFrame(frame)?.let { FrameRender.toBitmap(it) }

@Composable
internal fun GotoCenterPreview(
    bitmap: Bitmap?, status: String, detail: String, warning: Boolean, tight: Boolean,
) {
    val c = Beichen.colors
    val font = if (tight) 11.sp else 12.sp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tight) 5.dp else 8.dp),
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = "本次居中解算画面",
                modifier = Modifier.size(if (tight) 40.dp else 54.dp, if (tight) 30.dp else 36.dp)
                    .clip(RoundedCornerShape(4.dp)).background(Color.Black),
                contentScale = ContentScale.Fit,
                colorFilter = if (c.isRedMode) ColorFilter.tint(Color.Red, BlendMode.Modulate) else null,
            )
        }
        Column(Modifier.weight(1f, fill = false)) {
            Text(status, color = c.textPrimary, fontSize = font, lineHeight = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = if (warning) c.warn else c.textSecondary, fontSize = font,
                lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
