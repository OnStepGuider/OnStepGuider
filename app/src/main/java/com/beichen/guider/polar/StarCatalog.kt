package com.beichen.guider.polar

import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.abs

/**
 * 精简星表：从 CSV（ra_deg,dec_deg,mag）加载，按赤纬分桶建索引。
 *
 * 内存优化：51 万颗星不用对象数组，赤经/赤纬/星等各存一个 FloatArray，
 * 查询时按赤纬带取出候选再算球面角距，避免每次全表扫描。
 */
class StarCatalog private constructor(
    private val raDeg: FloatArray,
    private val decDeg: FloatArray,
    private val mag: FloatArray,
) {
    /** 预计算每颗星的 sin/cos(Dec)，查询时省掉两次三角函数 */
    private val cosDec: FloatArray
    private val sinDec: FloatArray

    init {
        cosDec = FloatArray(decDeg.size)
        sinDec = FloatArray(decDeg.size)
        for (i in decDeg.indices) {
            val d = Math.toRadians(decDeg[i].toDouble())
            cosDec[i] = cos(d).toFloat()
            sinDec[i] = sin(d).toFloat()
        }
    }

    /** 星数 */
    val size: Int get() = raDeg.size

    /** mag 上限（加载时已过滤） */
    val magLimit: Double get() = _magLimit
    private var _magLimit: Double = 99.0

    /** 赤纬分桶：每桶 BAND 度，索引 0..(BAND_COUNT-1) 对应 -90..+90。
     *  用连续 IntArray + 偏移代替 HashMap<Int, MutableList<Int>>，避免 11.7 万次装箱与 GC。 */
    private val bandStart = IntArray(BAND_COUNT)
    private val bandCount = IntArray(BAND_COUNT)
    private var bandIndices = IntArray(0)

    data class Star(val raDeg: Double, val decDeg: Double, val mag: Double, val sepDeg: Double)

    companion object {
        private const val BAND = 5.0
        private const val BAND_COUNT = 180 / BAND.toInt()

        /** 从 CSV 文件加载；magLimit 过滤暗星（越小越快、越亮越稳） */
        fun load(file: File, magLimit: Double = 11.0): StarCatalog {
            val ras = ArrayList<Float>(200_000)
            val decs = ArrayList<Float>(200_000)
            val mags = ArrayList<Float>(200_000)
            file.bufferedReader(Charsets.UTF_8).use { r ->
                var first = true
                while (true) {
                    val line = r.readLine() ?: break
                    if (first) { first = false; continue } // 表头
                    val p = line.split(',')
                    if (p.size < 3) continue
                    val ra = p[0].toFloatOrNull() ?: continue
                    val dec = p[1].toFloatOrNull() ?: continue
                    val m = p[2].toFloatOrNull() ?: continue
                    if (m > magLimit) continue
                    ras.add(ra); decs.add(dec); mags.add(m)
                }
            }
            return fromArrays(
                ras.toFloatArray(), decs.toFloatArray(), mags.toFloatArray(), magLimit
            )
        }

        /** 供单元测试从内存数组构造 */
        fun fromArrays(ra: FloatArray, dec: FloatArray, mag: FloatArray, magLimit: Double = 99.0): StarCatalog {
            val c = StarCatalog(ra, dec, mag)
            c._magLimit = magLimit
            c.buildIndex()
            return c
        }
    }

    private fun bandOf(dec: Double): Int = ((dec + 90.0) / BAND).toInt().coerceIn(0, BAND_COUNT - 1)

    private fun buildIndex() {
        // 两遍计数排序：只分配一次连续 IntArray，无装箱、无临时 List
        for (i in decDeg.indices) bandCount[bandOf(decDeg[i].toDouble())]++
        for (b in 1 until BAND_COUNT) bandStart[b] = bandStart[b - 1] + bandCount[b - 1]
        val cursor = bandStart.copyOf()
        bandIndices = IntArray(decDeg.size)
        for (i in decDeg.indices) {
            val b = bandOf(decDeg[i].toDouble())
            bandIndices[cursor[b]++] = i
        }
    }

    /**
     * 查询以 (ra,dec) 为中心、半径 radiusDeg 内的星，按角距升序、最多 maxStars 颗。
     * magBelow 可再按星等收紧（越小越亮）。
     */
    fun query(ra: Double, dec: Double, radiusDeg: Double, maxStars: Int = 24, magBelow: Double = 99.0): List<Star> {
        val centerCosDec = cos(Math.toRadians(dec))
        val centerSinDec = sin(Math.toRadians(dec))
        val cosR = cos(Math.toRadians(radiusDeg))
        val out = ArrayList<Star>()

        val b0 = bandOf(dec - radiusDeg)
        val b1 = bandOf(dec + radiusDeg)
        for (b in b0..b1) {
            val from = bandStart[b]
            val to = from + bandCount[b]
            for (k in from until to) {
                val i = bandIndices[k]
                if (mag[i] > magBelow) continue
                val r = raDeg[i].toDouble()
                // 单位向量点积判角距；sin/cos(Dec) 已在加载时预计算
                val dot = cosDec[i] * centerCosDec * cos(Math.toRadians(r - ra)) + sinDec[i] * centerSinDec
                if (dot < cosR) continue
                val sep = Math.toDegrees(kotlin.math.acos(dot.coerceIn(-1.0, 1.0)))
                out.add(Star(r, decDeg[i].toDouble(), mag[i].toDouble(), sep))
            }
        }
        // 图像星点检测按亮度排序，所以星表候选也必须取最亮的星，而非角距最近的。
        out.sortBy { it.mag }
        // 去掉过近的重复（双星/星表重复项）
        val result = ArrayList<Star>(minOf(maxStars, out.size))
        for (s in out) {
            if (result.size >= maxStars) break
            if (result.any { abs(it.raDeg - s.raDeg) < 0.002 && abs(it.decDeg - s.decDeg) < 0.002 }) continue
            result.add(s)
        }
        return result
    }
}
