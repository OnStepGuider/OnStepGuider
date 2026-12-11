package com.beichen.guider.sky

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 著名深空天体（梅西耶）的局部 DSS 增强影像。
 *
 * 全天 DSS 纹理分辨率有限，聚焦到单个天体时不够清晰；这里为 M31/M42 等
 * 15 个天体各准备了一张 512×512 的局部图（边缘羽化），在星图上按天体的
 * 视场跨度贴到对应位置，效果接近 Stellarium 的 DSO 影像。
 *
 * 数据来自 assets/sky/dso/index.tsv 与同名 PNG，纯本地、不联网。
 */
object SkyDsoImages {

    data class Image(
        val name: String,
        val raDeg: Double,
        val decDeg: Double,
        /** 影像覆盖的视场跨度（度） */
        val spanDeg: Double,
        val bitmap: Bitmap
    )

    private var loaded = false
    private val images = ArrayList<Image>(16)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val reader = BufferedReader(InputStreamReader(ctx.assets.open("sky/dso/index.tsv"), "UTF-8"))
            reader.useLines { lines ->
                for (line in lines) {
                    if (line.isBlank() || line.startsWith("#")) continue
                    val f = line.split("\t")
                    if (f.size < 5) continue
                    val bmp = try {
                        BitmapFactory.decodeStream(ctx.assets.open("sky/dso/" + f[1]))
                    } catch (t: Throwable) {
                        null
                    } ?: continue
                    images.add(
                        Image(
                            f[0].trim(),
                            f[2].trim().toDoubleOrNull() ?: continue,
                            f[3].trim().toDoubleOrNull() ?: continue,
                            f[4].trim().toDoubleOrNull() ?: continue,
                            bmp
                        )
                    )
                }
            }
        } catch (t: Throwable) {
            // 资产缺失就静默跳过，星图仍用全天 DSS
        }
    }

    /** 所有已加载的局部影像（供画布逐个投影绘制） */
    fun all(): List<Image> = images

    /** 找出与给定目标匹配的局部影像（按 M 号） */
    fun find(obj: SkyObj): Image? {
        if (images.isEmpty()) return null
        val name = obj.name.trim().uppercase()
        return images.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}
