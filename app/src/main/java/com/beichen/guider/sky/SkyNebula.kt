package com.beichen.guider.sky

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader

/**
 * 星云 / 星系层：把一批明亮的深空天体按**真实银道坐标**画进一张等距柱状（银道）位图，
 * 主渲染循环里和银河贴图用同一套 u,v 取样后叠加。
 *
 * 说明：深空天体肉眼都是暗的，这里画的是「让人看得出结构」的效果层 —— 位置是真的（RA/Dec 转银经银纬），
 * 大小按实际角径，颜色按类型取（HII 红粉、行星状青蓝、反射星云蓝、星系暖白、球状星团淡黄）。
 */
object SkyNebula {
    const val W = 2048
    const val H = 1024
    /** 角径放大倍数：真实星云在 80° 视场下只有十几像素，放大一点才「看得出」是星云（不改变位置） */
    private const val DIA_SCALE = 1.9

    private class N(
        val ra: Double, val dec: Double, val diaArcmin: Double,
        val r: Int, val g: Int, val b: Int, val i: Int
    )

    private val LIST = listOf(
        // 发射星云（HII，红粉）
        N(83.82, -5.39, 65.0, 255, 132, 112, 200),    // M42 猎户座大星云
        N(83.88, -5.27, 12.0, 255, 152, 132, 150),    // M43
        N(270.90, -24.38, 90.0, 255, 122, 120, 175),  // M8 礁湖
        N(270.60, -23.03, 28.0, 255, 132, 142, 145),  // M20 三叶
        N(274.70, -13.83, 35.0, 255, 142, 130, 148),  // M16 鹰状
        N(275.20, -16.17, 46.0, 255, 146, 132, 152),  // M17 欧米伽
        N(314.70, 44.30, 120.0, 255, 122, 132, 118),  // NGC7000 北美洲
        N(324.80, 57.50, 170.0, 255, 122, 132, 112),  // IC1396 仙王座
        N(311.40, 30.70, 70.0, 150, 210, 220, 110),   // NGC6960 面纱（OIII 青）
        // 行星状星云（青蓝）
        N(299.90, 22.72, 8.0, 142, 220, 235, 150),    // M27 哑铃
        N(283.40, 33.03, 1.4, 150, 225, 240, 145),    // M57 环状
        N(25.60, 51.57, 2.7, 150, 210, 235, 120),     // M76 小哑铃
        N(168.70, 55.02, 3.5, 142, 215, 235, 120),    // M97 猫头鹰
        // 反射星云（蓝）
        N(56.75, 24.12, 110.0, 170, 200, 255, 95),    // M45 昴星团
        N(86.70, 0.08, 8.0, 165, 195, 255, 120),      // M78
        // 星系（暖白 / 淡黄）
        N(10.68, 41.27, 178.0, 255, 236, 206, 135),   // M31 仙女星系
        N(23.48, 30.66, 70.0, 235, 230, 225, 120),    // M33 三角座星系
        N(202.47, 47.20, 11.0, 235, 235, 230, 110),   // M51 涡状
        N(210.80, 54.35, 29.0, 225, 230, 235, 105),   // M101 风车
        N(189.99, -11.62, 9.0, 240, 235, 220, 105),   // M104 草帽
        N(80.90, -69.75, 645.0, 200, 215, 245, 110),  // 大麦哲伦云
        N(13.20, -72.80, 320.0, 200, 215, 245, 95),   // 小麦哲伦云
        // 球状星团（柔和黄白）
        N(250.42, 36.46, 20.0, 255, 240, 210, 95),    // M13
        N(279.10, -23.90, 32.0, 255, 235, 205, 90),   // M22
        N(282.80, -6.27, 14.0, 255, 240, 215, 85),    // M11
        N(268.50, -34.80, 80.0, 240, 235, 215, 80),   // M7
        N(205.50, 28.40, 18.0, 250, 240, 215, 85),    // M3
        N(322.50, 12.20, 18.0, 250, 240, 215, 85)     // M15
    )

    @Volatile
    private var cache: IntArray? = null

    /** 懒构建一次：银道等距柱状位图的像素数组（ARGB，alpha 当强度用） */
    fun pixels(): IntArray {
        cache?.let { return it }
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val degPerPx = 360.0 / W
        for (n in LIST) {
            val (l, b) = SkyMath.equatorialToGalactic(n.ra, n.dec)
            val (u, v) = SkyMath.galacticUv(l, b)
            val cx = (u * W).toFloat()
            val cy = (v * H).toFloat()
            val rad = ((n.diaArcmin * DIA_SCALE / 60.0) / 2.0 / degPerPx).toFloat().coerceAtLeast(6.0f)
            val c0 = (n.i shl 24) or (n.r shl 16) or (n.g shl 8) or n.b
            val c1 = ((n.i / 2) shl 24) or (n.r shl 16) or (n.g shl 8) or n.b
            // 银经首尾相接：靠近 0/360 边界的星云左右各补一份，免得被切断
            for (dx in floatArrayOf(-W.toFloat(), 0f, W.toFloat())) {
                val x = cx + dx
                if (x + rad < 0f || x - rad > W) continue
                paint.shader = RadialGradient(
                    x, cy, rad,
                    intArrayOf(c0, c1, 0x00FFFFFF),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(x, cy, rad, paint)
            }
        }
        val px = IntArray(W * H)
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        bmp.recycle()
        cache = px
        return px
    }
}
