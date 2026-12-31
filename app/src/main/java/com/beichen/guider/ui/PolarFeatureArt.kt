package com.beichen.guider.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** 三点极轴入口的静态风景。只在尺寸改变时栅格化，抽屉过渡期间直接复用整张画面。 */
@Composable
internal fun PolarFeatureArt(modifier: Modifier = Modifier, night: Boolean = false) {
    Spacer(modifier.fillMaxSize().drawWithCache {
        val target = IntSize(size.width.roundToInt(), size.height.roundToInt())
        if (target.width <= 0 || target.height <= 0) return@drawWithCache onDrawBehind {}
        val scale = minOf(1f, 1280f / maxOf(size.width, size.height))
        val sky = Bitmap.createBitmap(
            (size.width * scale).roundToInt().coerceAtLeast(1),
            (size.height * scale).roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        Canvas(sky).paintPolarLandscape()
        val image = sky.asImageBitmap()
        val filter = if (night) ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            0.25f, 0.46f, 0.10f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))) else null
        onDrawBehind { drawImage(image, dstSize = target, colorFilter = filter) }
    })
}

private fun Canvas.paintPolarLandscape() {
    // 高度统一到 400，避免不同长宽比把恒星的圆弧拉成椭圆。
    val w = width * 400f / height
    scale(height / 400f, height / 400f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val clamped = Shader.TileMode.CLAMP
    paint.shader = LinearGradient(0f, 0f, 0f, 328f,
        intArrayOf(0xff070e25.toInt(), 0xff102654.toInt(), 0xff345fa8.toInt(), 0xffaf89ad.toInt()),
        floatArrayOf(0f, 0.46f, 0.78f, 1f), clamped)
    drawPaint(paint)
    paint.shader = RadialGradient(w * 0.79f, 320f, 171f, 0xbfffb87a.toInt(), 0x00ffa46e, clamped)
    drawPaint(paint)
    paint.shader = null

    val random = Random(7281)
    val cx = w * 0.68f
    val cy = 144f
    val light = intArrayOf(0x98beff, 0x65aaff, 0xbeafff, 0xb4eaff, 0xe6f6ff, 0x90a6fb, 0xffc59a)
    repeat(930) {
        paint.color = (random.nextInt(22, 158) shl 24) or light.random(random)
        drawCircle(random.nextFloat() * w, random.nextFloat() * 325f, 0.24f + random.nextFloat() * 0.63f, paint)
    }
    // 轨迹方向和曝光时长相近，星等决定线宽和光晕；亮星留一颗较亮的星核。
    paint.style = Paint.Style.STROKE
    paint.strokeCap = Paint.Cap.ROUND
    repeat(720) {
        val radius = 4f + random.nextFloat() * (cx + 28f)
        val angle = random.nextFloat() * 360f
        val sweep = 28f + random.nextFloat() * 21f
        val m = random.nextFloat()
        val brightness = m * m * m * m
        val rgb = light.random(random)
        val opacity = (27 + brightness * 204).toInt()
        if (brightness > 0.58f) {
            paint.color = (opacity / 9 shl 24) or rgb
            paint.strokeWidth = 4.2f
            drawArc(cx - radius, cy - radius, cx + radius, cy + radius, angle, sweep, false, paint)
        }
        paint.color = (opacity shl 24) or rgb
        paint.strokeWidth = 0.55f + brightness * 1.2f
        drawArc(cx - radius, cy - radius, cx + radius, cy + radius, angle, sweep, false, paint)
        if (brightness > 0.78f) {
            val end = (angle + sweep) * PI / 180
            paint.strokeWidth = 2.9f
            drawPoint(cx + radius * cos(end).toFloat(), cy + radius * sin(end).toFloat(), paint)
        }
    }
    paint.style = Paint.Style.FILL
    drawCircle(cx, cy, 1.65f, paint.apply { color = 0xfff5fbff.toInt() })

    // 山脊用几层不同波长的轮廓叠加碎岩，山顶给天文台留出一块平台。
    val dome = w * 0.79f
    fun ridge(color: Int, level: Float, peak: Float, phase: Float, plateau: Boolean = false) {
        val path = Path()
        path.moveTo(0f, 400f)
        for (i in 0..480) {
            val x = i * w / 480f
            val distance = kotlin.math.abs(x - dome)
            val slope = (distance / (w * 0.28f)).coerceAtMost(1f)
            val rough = 10 * sin(phase + x / 34f) + 5 * sin(2 * phase + x / 11f) +
                3 * sin(x / 4f) + 3 * random.nextFloat()
            val y = if (plateau && distance < 38f) level - peak
                else level - peak * (1f - slope) + rough
            path.lineTo(x, y)
        }
        path.lineTo(w, 400f)
        path.close()
        drawPath(path, paint.apply { this.color = color })
    }
    ridge(0xff303966.toInt(), 301f, 5f, 1f)
    ridge(0xff1a274a.toInt(), 317f, 9f, 4f)
    ridge(0xff090f25.toInt(), 356f, 64f, 6f, plateau = true)
    drawRect(dome - 26, 270f, dome + 26, 297f, paint)
    drawArc(dome - 25, 246f, dome + 25, 296f, 180f, 180f, true, paint)
    drawRect(dome - 29, 269f, dome + 29, 273f, paint)
    drawRect(dome - 14, 282f, dome - 8, 286f, paint.apply { color = 0xffff9e64.toInt() })
    drawRect(dome - 4, 282f, dome + 2, 286f, paint)
    ridge(0xff060a15.toInt(), 374f, 46f, 2f)

    paint.color = 0xff000000.toInt()
    paint.shader = LinearGradient(0f, 344f, w * 0.64f, 140f,
        0xff080e1e.toInt(), 0x00080e1e, clamped)
    drawPaint(paint)
}
