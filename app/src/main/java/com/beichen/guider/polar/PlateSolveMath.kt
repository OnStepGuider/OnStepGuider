package com.beichen.guider.polar

import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Plate solve 的纯数学核心（无 Android 依赖，便于单元测试）。
 *
 * 思路：相机视场与星表在天球上都是小角度区域，二者在各自切平面上的投影
 * 相差一个「相似变换」（缩放 = 像素尺度、旋转 = 相机朝向、平移 = 指向偏移）。
 * 用「三角形边长比」（对相似变换不变）在图像星点与星表星之间找到对应，
 * 解出相似变换，再把图像中心反投影回赤道坐标即视场中心。
 */
object PlateSolveMath {

    data class Xy(val x: Double, val y: Double)
    data class RaDec(val raDeg: Double, val decDeg: Double)

    /** 星表候选星（投影到以参考中心为中心的切平面，单位：弧度） */
    data class CatPoint(val xy: Xy, val raDeg: Double, val decDeg: Double, val mag: Double)

    /** 2D 相似变换：z = c·w + t，c = a+ib（含缩放+旋转），t = (tx,ty) */
    data class Sim(val a: Double, val b: Double, val tx: Double, val ty: Double) {
        fun map(p: Xy) = Xy(a * p.x - b * p.y + tx, b * p.x + a * p.y + ty)
        /** 逆变换 w = (z - t) / c */
        fun inv(p: Xy): Xy {
            val dx = p.x - tx
            val dy = p.y - ty
            val d = a * a + b * b
            if (d < 1e-15) return Xy(Double.NaN, Double.NaN)
            return Xy((dx * a + dy * b) / d, (dy * a - dx * b) / d)
        }
    }

    data class Solve(
        val center: RaDec,
        val matched: Int,
        val totalImage: Int,
        val rmsPix: Double,
        val sim: Sim,
    ) {
        val confidence: Double get() = if (totalImage == 0) 0.0 else matched.toDouble() / totalImage
    }

    fun unit(raDeg: Double, decDeg: Double): Triple<Double, Double, Double> {
        val ra = Math.toRadians(raDeg)
        val dec = Math.toRadians(decDeg)
        return Triple(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
    }

    fun separationDeg(ra1: Double, dec1: Double, ra2: Double, dec2: Double): Double {
        val (x1, y1, z1) = unit(ra1, dec1)
        val (x2, y2, z2) = unit(ra2, dec2)
        val d = (x1 * x2 + y1 * y2 + z1 * z2).coerceIn(-1.0, 1.0)
        return Math.toDegrees(acos(d))
    }

    /**
     * 简化 WCS：由「切平面 ↔ 像素」相似变换构成，供靛空台风格的校正几何把
     * 参考星与拧螺丝后的目标位置投影回图像。
     */
    class Wcs(val center: RaDec, val sim: Sim, val width: Int, val height: Int) {
        /** 天球方向 → 像素坐标（可落在图像外，由调用方判断边界）。 */
        fun pixel(raDeg: Double, decDeg: Double): Xy? {
            val xy = project(center, raDeg, decDeg)
            if (!xy.x.isFinite() || !xy.y.isFinite()) return null
            val p = sim.map(xy)
            return if (p.x.isFinite() && p.y.isFinite()) p else null
        }

        /** 像素坐标 → 天球方向。 */
        fun direction(p: Xy): RaDec? {
            val xy = sim.inv(p)
            if (!xy.x.isFinite() || !xy.y.isFinite()) return null
            return unproject(center, xy.x, xy.y)
        }
    }

    /** gnomonic 正投影：球面点 → 以 center 为原点的切平面（弧度） */
    fun project(center: RaDec, raDeg: Double, decDeg: Double): Xy {
        val ra0 = Math.toRadians(center.raDeg)
        val dec0 = Math.toRadians(center.decDeg)
        val ra = Math.toRadians(raDeg)
        val dec = Math.toRadians(decDeg)
        val dra = ra - ra0
        val cosc = sin(dec0) * sin(dec) + cos(dec0) * cos(dec) * cos(dra)
        if (cosc <= 1e-9) return Xy(Double.NaN, Double.NaN)
        val xi = cos(dec) * sin(dra) / cosc
        val eta = (cos(dec0) * sin(dec) - sin(dec0) * cos(dec) * cos(dra)) / cosc
        return Xy(xi, eta)
    }

    /** gnomonic 逆投影：切平面（弧度）→ 赤道坐标 */
    fun unproject(center: RaDec, xi: Double, eta: Double): RaDec {
        val ra0 = Math.toRadians(center.raDeg)
        val dec0 = Math.toRadians(center.decDeg)
        val denom = cos(dec0) - eta * sin(dec0)
        val ra = ra0 + atan2(xi, denom)
        val dec = atan2(sin(dec0) + eta * cos(dec0), sqrt(xi * xi + denom * denom))
        return RaDec(((Math.toDegrees(ra) % 360) + 360) % 360, Math.toDegrees(dec))
    }

    /** 由 2~3 对对应点解相似变换（最小二乘，复数表示） */
    fun solveSimilarity(image: List<Xy>, catalog: List<Xy>): Sim? {
        val n = min(image.size, catalog.size)
        if (n < 2) return null
        var isx = 0.0; var isy = 0.0; var csx = 0.0; var csy = 0.0
        for (i in 0 until n) {
            isx += image[i].x; isy += image[i].y
            csx += catalog[i].x; csy += catalog[i].y
        }
        val ibx = isx / n; val iby = isy / n
        val cbx = csx / n; val cby = csy / n
        var re = 0.0; var im = 0.0; var den = 0.0
        for (i in 0 until n) {
            val ix = image[i].x - ibx
            val iy = image[i].y - iby
            val ux = catalog[i].x - cbx
            val uy = catalog[i].y - cby
            // c = Σ(z'·conj(w')) / Σ|w'|²
            re += ix * ux + iy * uy
            im += iy * ux - ix * uy
            den += ux * ux + uy * uy
        }
        if (den < 1e-18) return null
        val a = re / den
        val b = im / den
        val tx = ibx - (a * cbx - b * cby)
        val ty = iby - (b * cbx + a * cby)
        if (a * a + b * b < 1e-18) return null
        return Sim(a, b, tx, ty)
    }

    private data class Tri(val ids: IntArray, val sides: DoubleArray)

    private fun triangles(pts: List<Xy>, limit: Int): List<Tri> {
        val n = min(pts.size, limit)
        val out = ArrayList<Tri>()
        for (i in 0 until n) for (j in i + 1 until n) for (k in j + 1 until n) {
            val dij = dist(pts[i], pts[j])
            val djk = dist(pts[j], pts[k])
            val dki = dist(pts[k], pts[i])
            val mx = max(dij, max(djk, dki))
            if (mx < 1e-12) continue
            out.add(Tri(intArrayOf(i, j, k), doubleArrayOf(dij / mx, djk / mx, dki / mx)))
        }
        return out
    }

    private fun dist(a: Xy, b: Xy) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))

    private val PERMS = intArrayOf(
        0, 1, 2, 0, 2, 1, 1, 0, 2, 1, 2, 0, 2, 0, 1, 2, 1, 0,
    )

    /**
     * 主求解：图像星点（像素）↔ 星表候选星（已投影到参考中心切平面，弧度）。
     * @param centerPx 图像中心像素坐标（一般是 (w/2, h/2)）
     * @param tolPix 匹配容差（像素）
     * @param ratioTol 三角形边长比容差
     */
    fun solve(
        imagePts: List<Xy>,
        catalogPts: List<CatPoint>,
        approxCenter: RaDec,
        centerPx: Xy,
        tolPix: Double,
        ratioTol: Double = 0.04,
        mirror: Boolean = false,
    ): Solve? {
        if (imagePts.size < 3 || catalogPts.size < 3) return null

        // 星表切平面坐标（可选镜像，处理相机下落/镜像安装）
        val catXy = catalogPts.map { p ->
            if (mirror) Xy(p.xy.x, -p.xy.y) else p.xy
        }

        val imgTris = triangles(imagePts, 8)
        val catTris = triangles(catXy, 18)
        if (imgTris.isEmpty() || catTris.isEmpty()) return null

        var best: Solve? = null
        var bestScore = -1

        for (it in imgTris) {
            val ii = it.ids[0]; val ij = it.ids[1]; val ik = it.ids[2]
            for (ct in catTris) {
                for (p in 0 until 6) {
                    val a0 = ct.ids[PERMS[p * 3]]
                    val a1 = ct.ids[PERMS[p * 3 + 1]]
                    val a2 = ct.ids[PERMS[p * 3 + 2]]
                    // 图像 i-j ↔ 星表 a0-a1, j-k ↔ a1-a2, k-i ↔ a2-a0
                    val c01 = dist(catXy[a0], catXy[a1])
                    val c12 = dist(catXy[a1], catXy[a2])
                    val c20 = dist(catXy[a2], catXy[a0])
                    val cmx = max(c01, max(c12, c20))
                    if (cmx < 1e-12) continue
                    val cs = doubleArrayOf(c01 / cmx, c12 / cmx, c20 / cmx)
                    if (kotlin.math.abs(cs[0] - it.sides[0]) > ratioTol ||
                        kotlin.math.abs(cs[1] - it.sides[1]) > ratioTol ||
                        kotlin.math.abs(cs[2] - it.sides[2]) > ratioTol) continue

                    val sim = solveSimilarity(
                        listOf(imagePts[ii], imagePts[ij], imagePts[ik]),
                        listOf(catXy[a0], catXy[a1], catXy[a2]),
                    ) ?: continue

                    // 投票：每个图像点找最近的变换后星表点
                    val mapped = catXy.map { sim.map(it) }
                    var matched = 0
                    var sq = 0.0
                    for (ip in imagePts) {
                        var bestD = Double.MAX_VALUE
                        for (mp in mapped) {
                            val d = dist(ip, mp)
                            if (d < bestD) bestD = d
                        }
                        if (bestD <= tolPix) { matched++; sq += bestD * bestD }
                    }
                    if (matched < 3) continue
                    val rms = sqrt(sq / matched)
                    val score = matched * 1000 - rms.toInt()
                    if (score > bestScore) {
                        bestScore = score
                        val c = sim.inv(centerPx)
                        val center = if (c.x.isFinite() && c.y.isFinite())
                            unproject(approxCenter, c.x, c.y) else approxCenter
                        best = Solve(center, matched, imagePts.size, rms, sim)
                    }
                }
            }
        }
        return best
    }
}
