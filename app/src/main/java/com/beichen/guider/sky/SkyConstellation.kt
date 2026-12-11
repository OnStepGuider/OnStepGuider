package com.beichen.guider.sky

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Stellarium 星座数据（离线资产，来自 skycultures）：
 *
 *  - constellation_boundaries.txt : 781 段星座边界（IAU 官方边界），每行
 *      ra1 dec1 ra2 dec2 constA constB   （赤经单位=度，赤纬单位=度）
 *    用它在星图上画淡淡的星座分界线，视觉上一下子就有「专业星图」的感觉。
 *  - constellations_zh.txt : 88 星座中文名 + IAU 缩写 + 用到的 HIP 列表
 *  - chinese_asterisms.txt : 312 个中国星官（ name|hip,... ）
 *  - chinese_star_names.txt: HIP -> 星官英文名（3021 条）
 *
 * 说明：星座「连线」（constellation lines）用的是 HIP 星号，本地星表只有
 * 227 颗亮星且不带 HIP，故连线暂不绘制；边界线自带赤道坐标，可以准确画出。
 */
object SkyConstellation {

    /** 一段边界：两端赤道坐标（度） */
    data class Edge(val ra1: Double, val dec1: Double, val ra2: Double, val dec2: Double, val a: String, val b: String)

    /** 一个西方星座 */
    data class Western(val iau: String, val zh: String, val hips: IntArray)

    /** 一个中国星官 */
    data class Asterism(val name: String, val hips: IntArray)

    /** 星座中心（用于放名称标注） */
    data class Center(val ra: Double, val dec: Double, val iau: String, val zh: String)

    var edges: List<Edge> = emptyList()
        private set
    var western: List<Western> = emptyList()
        private set
    var asterisms: List<Asterism> = emptyList()
        private set
    var centers: List<Center> = emptyList()
        private set
    val hipNames = HashMap<Int, String>()
    /** IAU 缩写 -> 中文名 */
    val zhOfIau = HashMap<String, String>()

    @Volatile
    var loaded = false
        private set

    fun load(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val e = ArrayList<Edge>(800)
            readLines(ctx, "sky/constellation_boundaries.txt") { line ->
                if (line.startsWith("#")) return@readLines
                val f = line.split(Regex("\\s+"))
                if (f.size < 4) return@readLines
                val ra1 = f[0].toDoubleOrNull() ?: return@readLines
                val d1 = f[1].toDoubleOrNull() ?: return@readLines
                val ra2 = f[2].toDoubleOrNull() ?: return@readLines
                val d2 = f[3].toDoubleOrNull() ?: return@readLines
                e.add(Edge(ra1, d1, ra2, d2, f.getOrNull(4) ?: "", f.getOrNull(5) ?: ""))
            }
            edges = e

            val w = ArrayList<Western>(90)
            readLines(ctx, "sky/constellations_zh.txt") { line ->
                if (line.startsWith("#")) return@readLines
                val f = line.split("|")
                if (f.size < 2) return@readLines
                val hips = if (f.size > 2 && f[2].isNotBlank())
                    f[2].split(",").mapNotNull { it.toIntOrNull() }.toIntArray()
                else IntArray(0)
                w.add(Western(f[0], f[1], hips))
                zhOfIau[f[0]] = f[1]
            }
            western = w

            val a = ArrayList<Asterism>(320)
            readLines(ctx, "sky/chinese_asterisms.txt") { line ->
                if (line.startsWith("#")) return@readLines
                val f = line.split("|")
                if (f.size < 2) return@readLines
                val hips = if (f[1].isNotBlank())
                    f[1].split(",").mapNotNull { it.toIntOrNull() }.toIntArray()
                else IntArray(0)
                a.add(Asterism(f[0], hips))
            }
            asterisms = a

            val centersList = ArrayList<Center>(90)
            readLines(ctx, "sky/constellation_centers.txt") { line ->
                if (line.startsWith("#")) return@readLines
                val f = line.split(Regex("\\s+"))
                if (f.size < 4) return@readLines
                val ra = f[0].toDoubleOrNull() ?: return@readLines
                val dec = f[1].toDoubleOrNull() ?: return@readLines
                centersList.add(Center(ra, dec, f[2], f[3]))
            }
            centers = centersList

            readLines(ctx, "sky/chinese_star_names.txt") { line ->
                if (line.startsWith("#")) return@readLines
                val f = line.split("|")
                if (f.size >= 2) {
                    val hip = f[0].toIntOrNull() ?: return@readLines
                    hipNames[hip] = f[1]
                }
            }
            loaded = true
        }
    }

    private inline fun readLines(ctx: Context, asset: String, crossinline onLine: (String) -> Unit) {
        try {
            BufferedReader(InputStreamReader(ctx.assets.open(asset), Charsets.UTF_8)).use { br ->
                var line: String?
                while (true) {
                    line = br.readLine() ?: break
                    onLine(line)
                }
            }
        } catch (t: Throwable) {
            // 资产缺失不能拖垮星图
        }
    }
}
