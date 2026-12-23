package com.beichen.guider.polar

import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.abs
import kotlin.math.max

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
    /** 预计算每颗星的 sin/cos(Dec)，查询时省掉两次三角函数（Double：小半径角距判定需要高精度） */
    private val cosDec: DoubleArray
    private val sinDec: DoubleArray

    init {
        cosDec = DoubleArray(decDeg.size)
        sinDec = DoubleArray(decDeg.size)
        for (i in decDeg.indices) {
            val d = Math.toRadians(decDeg[i].toDouble())
            cosDec[i] = cos(d)
            sinDec[i] = sin(d)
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
        /** 盲解网格（全天快速邻域查询）收录的最大星等（星表本身 mag≤9）。 */
        const val BLIND_MAG = 9.0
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

    // ---------- 全天盲解用的亮星网格（懒加载，首点盲解时构建一次） ----------

    private class BrightIndex(
        val cellDeg: Double,
        val nRa: Int,
        val nDec: Int,
        val start: IntArray,
        val items: IntArray,
        /** mag ≤ BLIND_MAG 的星索引，按星等升序（盲解的种子候选） */
        val byMag: IntArray,
    )

    @Volatile private var brightIndex: BrightIndex? = null

    private fun ensureBrightIndex(): BrightIndex {
        brightIndex?.let { return it }
        synchronized(this) {
            brightIndex?.let { return it }
            val cell = 1.0
            val nRa = (360.0 / cell).toInt()
            val nDec = (180.0 / cell).toInt()
            val nb = nRa * nDec
            val counts = IntArray(nb)
            var n = 0
            for (i in raDeg.indices) {
                if (mag[i] > BLIND_MAG) continue
                counts[brightCell(raDeg[i].toDouble(), decDeg[i].toDouble(), cell, nRa, nDec)]++
                n++
            }
            val start = IntArray(nb + 1)
            for (b in 0 until nb) start[b + 1] = start[b] + counts[b]
            val items = IntArray(n)
            val cursor = start.copyOf(nb)
            val ids = IntArray(n)
            var k = 0
            for (i in raDeg.indices) {
                if (mag[i] > BLIND_MAG) continue
                val b = brightCell(raDeg[i].toDouble(), decDeg[i].toDouble(), cell, nRa, nDec)
                items[cursor[b]++] = i
                ids[k++] = i
            }
            val sorted = ids.sortedBy { mag[it] }
            val sortedIds = sorted.toIntArray()
            val idx = BrightIndex(cell, nRa, nDec, start, items, sortedIds)
            brightIndex = idx
            return idx
        }
    }

    private fun brightCell(ra: Double, dec: Double, cell: Double, nRa: Int, nDec: Int): Int {
        val rc = ((ra / cell).toInt() % nRa + nRa) % nRa
        val dc = ((dec + 90.0) / cell).toInt().coerceIn(0, nDec - 1)
        return dc * nRa + rc
    }

    /** mag ≤ 7.5 的亮星索引（按星等升序），盲解种子 A 的候选列表。 */
    fun blindSeedIndices(magLimit: Double = 7.5): IntArray {
        val idx = ensureBrightIndex()
        val ids = idx.byMag
        var end = 0
        while (end < ids.size && mag[ids[end]] <= magLimit) end++
        return if (end == ids.size) ids else ids.copyOf(end)
    }

    fun raOf(i: Int): Double = raDeg[i].toDouble()
    fun decOf(i: Int): Double = decDeg[i].toDouble()
    fun magOf(i: Int): Double = mag[i].toDouble()

    /**
     * 亮星网格邻域查询：返回 (ra,dec) 半径 radiusDeg 内的亮星（mag≤[BLIND_MAG]），
     * 按星等升序、最多 maxCount 颗。盲解专用，比 [query] 的赤纬带扫描快很多。
     */
    fun brightNear(
        ra: Double,
        dec: Double,
        radiusDeg: Double,
        maxCount: Int = 32,
        sortByMag: Boolean = true,
    ): List<Star> {
        val idx = ensureBrightIndex()
        val cell = idx.cellDeg
        val decMin = (dec - radiusDeg).coerceIn(-90.0, 90.0)
        val decMax = (dec + radiusDeg).coerceIn(-90.0, 90.0)
        val dc0 = ((decMin + 90.0) / cell).toInt().coerceIn(0, idx.nDec - 1)
        val dc1 = ((decMax + 90.0) / cell).toInt().coerceIn(0, idx.nDec - 1)
        val pole = dec + radiusDeg >= 90.0 || dec - radiusDeg <= -90.0
        val maxAbs = max(abs(decMin), abs(decMax)).coerceAtMost(89.0)
        val cosMin = cos(Math.toRadians(maxAbs))
        val raSpan = if (pole || cosMin < 1e-3) 180.0 else (radiusDeg / cosMin).coerceAtMost(360.0)
        val rc0: Int
        val rcCount: Int
        if (pole || raSpan >= 180.0) {
            rc0 = 0
            rcCount = idx.nRa
        } else {
            val rcStart = Math.floor((ra - raSpan) / cell).toInt()
            rc0 = ((rcStart % idx.nRa) + idx.nRa) % idx.nRa
            rcCount = (2 * raSpan / cell).toInt() + 3
        }
        val centerCos = cos(Math.toRadians(dec))
        val centerSin = sin(Math.toRadians(dec))
        val cosR = cos(Math.toRadians(radiusDeg))
        val out = ArrayList<Star>()
        for (dc in dc0..dc1) {
            for (kk in 0 until minOf(rcCount, idx.nRa)) {
                val rc = (rc0 + kk) % idx.nRa
                val b = dc * idx.nRa + rc
                val from = idx.start[b]
                val to = idx.start[b + 1]
                for (p in from until to) {
                    val i = idx.items[p]
                    val dot = cosDec[i] * centerCos * cos(Math.toRadians(raDeg[i] - ra)) + sinDec[i] * centerSin
                    if (dot < cosR) continue
                    val sep = Math.toDegrees(kotlin.math.acos(dot.coerceIn(-1.0, 1.0)))
                    out.add(Star(raDeg[i].toDouble(), decDeg[i].toDouble(), mag[i].toDouble(), sep))
                    if (!sortByMag && out.size >= maxCount) return out
                }
            }
        }
        if (!sortByMag) return out
        out.sortBy { it.mag }
        return if (out.size > maxCount) out.subList(0, maxCount) else out
    }
}
