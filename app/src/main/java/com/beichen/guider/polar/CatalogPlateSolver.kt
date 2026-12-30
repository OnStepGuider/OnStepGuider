package com.beichen.guider.polar

import android.content.Context
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.Star
import com.beichen.guider.guide.StarDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * 真实星图解析器：从一帧灰度图提取星点，用内置星表做三角形匹配，反解视场中心赤道坐标。
 *
 * 默认使用随包亮星表。已安装自定义 CSV 时优先使用它，用户也可指定只使用内置星表。
 *
 * 算法（见 [PlateSolveMath]）：小视场里相机平面与星表切平面只差一个相似变换，
 * 三角形边长比对相似变换不变，据此建立对应并解出变换，把图像中心反投影回天球。
 */
class CatalogPlateSolver : PlateSolver {

    override val displayName get() = "星表匹配（$catalogName）"

    /** 最近一次求解的诊断信息（供 UI 显示为什么失败/成功） */
    @Volatile
    var lastNote: String = "未初始化"
        private set
    internal var canRetryBlind = false
        private set
    internal var detectedCount: Int? = null
        private set
    internal var usedBlind = false
        private set

    data class CatalogStatus(val name: String, val count: Int, val note: String) {
        val ready get() = count >= 10
        internal val custom get() = name == CUSTOM
    }

    companion object {
        private const val ASSET_CATALOG = "catalog/stars_compact.csv"
        private const val BUILTIN = "内置亮星表"
        private const val CUSTOM = "自定义 CSV 星表"

        private data class Loaded(val stars: StarCatalog?, val status: CatalogStatus)
        @Volatile private var cached = Loaded(null, CatalogStatus(BUILTIN, 0, "未加载"))

        /** 只在后台解析 CSV。切换来源时不能沿用上一个星表的缓存。 */
        suspend fun prepare(context: Context, useCustom: Boolean = true, reload: Boolean = false) =
            withContext(Dispatchers.IO) { prepareBlocking(context.applicationContext, useCustom, reload) }

        @Synchronized
        private fun prepareBlocking(context: Context, useCustom: Boolean, reload: Boolean): CatalogStatus {
            val custom = useCustom && StarCatalogManager.state(context).installed
            val wanted = if (custom) CUSTOM else BUILTIN
            fun loaded(cat: StarCatalog?, name: String, note: String): CatalogStatus {
                val status = CatalogStatus(name, cat?.size ?: 0, note)
                cached = Loaded(cat, status)
                return status
            }
            if (!reload && cached.status.name == wanted && cached.status.ready) {
                return loaded(cached.stars, wanted, "已加载$wanted ${cached.status.count} 颗")
            }
            if (custom) {
                val cat = try {
                    StarCatalogManager.catalogFile(context).bufferedReader(Charsets.UTF_8, 64 * 1024).use {
                        parseCsv(it, magLimit = 11.0)
                    }
                } catch (_: Exception) { null }
                if (cat != null) return loaded(cat, CUSTOM, "已加载$CUSTOM ${cat.size} 颗")
            }
            return try {
                val cat = context.assets.open(ASSET_CATALOG).let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8), 64 * 1024)
                }.use { parseCsv(it, magLimit = 9.0) }
                val prefix = if (custom) "自定义 CSV 无效，已切回" else "已加载"
                loaded(cat, BUILTIN, if (cat != null) "$prefix$BUILTIN ${cat.size} 颗" else "内置亮星表加载失败")
            } catch (e: Exception) {
                loaded(null, BUILTIN, "星表加载失败：${e.message}")
            }
        }

        /** 流式 CSV 解析：一行只做三次 substring，不建任何 List，数组按需扩容 */
        private fun parseCsv(reader: BufferedReader, magLimit: Double): StarCatalog? {
            var capacity = 130_000
            var ra = FloatArray(capacity)
            var dec = FloatArray(capacity)
            var mag = FloatArray(capacity)
            var n = 0
            reader.useLines { seq ->
                val it = seq.iterator()
                if (it.hasNext()) it.next() // 表头
                while (it.hasNext()) {
                    val line = it.next()
                    val c1 = line.indexOf(',')
                    if (c1 <= 0) continue
                    val c2 = line.indexOf(',', c1 + 1)
                    if (c2 < 0) continue
                    val r = line.substring(0, c1).toFloatOrNull() ?: continue
                    val d = line.substring(c1 + 1, c2).toFloatOrNull() ?: continue
                    val m = line.substring(c2 + 1).toFloatOrNull() ?: continue
                    if (r !in 0f..360f || d !in -90f..90f || !m.isFinite() || m > magLimit) continue
                    if (n == capacity) {
                        capacity *= 2
                        ra = ra.copyOf(capacity); dec = dec.copyOf(capacity); mag = mag.copyOf(capacity)
                    }
                    ra[n] = r; dec[n] = d; mag[n] = m; n++
                }
            }
            return if (n >= 10) StarCatalog.fromArrays(
                ra.copyOf(n), dec.copyOf(n), mag.copyOf(n), magLimit
            ) else null
        }

        /** 供单元测试注入自定义星表 */
        internal fun injectForTest(cat: StarCatalog?) {
            cached = Loaded(cat, CatalogStatus("测试星表", cat?.size ?: 0, "测试"))
        }
    }

    val catalogName get() = cached.status.name
    private val detector = StarDetector()

    override fun solve(
        luma: ByteArray,
        width: Int,
        height: Int,
        focalMm: Double,
        pixelUm: Double,
        bin: Int,
        approxRaDeg: Double,
        approxDecDeg: Double,
    ): SolveResult? = solve(luma, width, height, focalMm, pixelUm, bin, approxRaDeg, approxDecDeg, blind = false)

    override fun solve(
        luma: ByteArray,
        width: Int,
        height: Int,
        focalMm: Double,
        pixelUm: Double,
        bin: Int,
        approxRaDeg: Double,
        approxDecDeg: Double,
        blind: Boolean,
    ): SolveResult? {
        canRetryBlind = false
        detectedCount = null
        usedBlind = false
        val t0 = System.currentTimeMillis()
        val (cat, status) = cached
        val catalogName = status.name
        if (cat == null || !status.ready) {
            lastNote = "星表未加载：${status.note}"
            return null
        }

        // ---- 1. 提取图像星点 ----
        val frame = FrameHub.Frame(luma, width, height, System.currentTimeMillis(), 0L)
        detector.minSnr = 8.0
        detector.minMass = 20.0
        val stars = try {
            detector.detect(frame, maxStars = 16, bin = 1)
        } catch (e: Exception) {
            lastNote = "星点提取出错：${e.message}"
            return null
        }
        detectedCount = stars.size
        if (stars.size < 4) {
            lastNote = "仅检出 ${stars.size} 颗星（需≥4）：检查对焦/曝光/星野"
            return null
        }
        // 饱和星的峰位/质心仍可用（只是略偏），不再剔除：亮星野（如 M45 6s）里常有过半亮星
        // 饱和，一旦过滤掉只剩 3~5 颗暗星，盲解种子和三角形匹配都会直接失败。
        val usable = stars
        val imgPts = usable.take(10).map { PlateSolveMath.Xy(it.x, it.y) }

        // ---- 2. 估算视场，查询星表候选 ----
        // 像素尺度 arcsec/px = 206.265 * 像元(µm) / 焦距(mm)，注意 bin 后方格更大
        val plateScale = if (focalMm > 0 && pixelUm > 0) 206.265 * pixelUm * bin / focalMm else 2.0
        val fovWDeg = width * plateScale / 3600.0
        val fovHDeg = height * plateScale / 3600.0
        val fovDiag = hypot(fovWDeg, fovHDeg)
        val searchR = (fovDiag / 2.0 + max(1.5, fovDiag)).coerceIn(2.0, 12.0)

        // 起点未知时（盲解或赤道仪回报 +90° 占位/无效），先全天找出大致中心，再做局部精解。
        // 对齐 NINA TPPA：起点不应该依赖赤道仪 :GR/:GD，画面里解出的才是真实指向。
        usedBlind = blind || !approxRaDeg.isFinite() || !approxDecDeg.isFinite() || abs(approxDecDeg) > 89.0
        if (!usedBlind) {
            val approx = PlateSolveMath.RaDec(approxRaDeg, approxDecDeg)
            val local = solveLocal(cat, catalogName, imgPts, approx, plateScale, width, height, fovDiag, searchR)
            if (local == null || local.second < 4) {
                // 星表已加载且图像星数足够，附近匹配失败可能是指向偏差。
                canRetryBlind = true
                return null
            }
            return finish(local.first, approx, width, height, t0, blindSolved = false)
        }
        val cands = findBlindCenters(cat, usable, width, height, plateScale)
        if (cands.isEmpty()) {
            lastNote = "$catalogName 全天搜索未找到匹配：请检查焦距/像元/曝光和星野（或填写近似起点）"
            return null
        }
        var best: Pair<PlateSolveMath.Solve, PlateSolveMath.RaDec>? = null
        var bestMatched = 0
        for (c in cands) {
            val (sol, matched) = solveLocal(cat, catalogName, imgPts, c, plateScale, width, height, fovDiag, searchR)
                ?: continue
            if (matched >= 4 && matched > bestMatched) {
                best = sol to c
                bestMatched = matched
            }
            if (matched >= minOf(imgPts.size, 6)) break
        }
        val pick = best
        // 盲解接受门槛：星少时误配代价大（4/6 颗偶然相似就能给出错误天区），至少要求 5 颗；
        // 星多时要求 60% 以上匹配。4 颗星以内没有更可靠判据，只能全中才接受。
        val minBlindMatched = if (imgPts.size >= 6) maxOf(5, (imgPts.size * 3 + 4) / 5) else imgPts.size
        if (pick == null || bestMatched < minBlindMatched || bestMatched < 4) {
            lastNote = "$catalogName 全天搜索到候选但精解验证不足（需匹配 $minBlindMatched 颗，最多 $bestMatched 颗），请检查焦距/像元/曝光或填写近似起点"
            return null
        }
        return finish(pick.first, pick.second, width, height, t0, blindSolved = true)
    }

    private fun finish(
        best: PlateSolveMath.Solve,
        approx: PlateSolveMath.RaDec,
        width: Int,
        height: Int,
        t0: Long,
        blindSolved: Boolean,
    ): SolveResult {
        val elapsed = System.currentTimeMillis() - t0
        val catalogName = cached.status.name
        lastNote = (if (blindSolved) "全天盲解 · " else "") +
            "$catalogName 匹配 ${best.matched}/${best.totalImage} 颗，RMS ${best.rmsPix.toInt()}px，置信度 %.0f%%".format(
                best.confidence * 100)
        // 简化 WCS：星表切平面以 approx 为原点，best.sim 即「切平面弧度 → 像素」
        val wcs = PlateSolveMath.Wcs(center = approx, sim = best.sim, width = width, height = height)
        return SolveResult(
            center = PolarAlignSolver.SkyPoint(best.center.raDeg, best.center.decDeg),
            confidence = best.confidence,
            elapsedMs = elapsed,
            note = lastNote,
            imageWidth = width,
            imageHeight = height,
            wcs = wcs,
            matchedStars = best.matchedStars,
        )
    }

    /** 局部三角形匹配：在近似中心附近查星表候选并解相似变换，返回最优解与匹配数。 */
    private fun solveLocal(
        cat: StarCatalog,
        catalogName: String,
        imgPts: List<PlateSolveMath.Xy>,
        approx: PlateSolveMath.RaDec,
        plateScale: Double,
        width: Int,
        height: Int,
        fovDiag: Double,
        searchR: Double,
    ): Pair<PlateSolveMath.Solve, Int>? {
        val approxRa = approx.raDeg
        val approxDec = approx.decDeg
        // 匹配只用前 18 颗亮星构造三角形。先按视场筛选再截取，防止视场外
        // 的亮星占满名额。指向有偏差时逐级扩大，保留原来的最大搜索范围。
        val centerPx = PlateSolveMath.Xy(width / 2.0, height / 2.0)
        val tolPix = (minOf(width, height) * 0.006).coerceIn(3.0, 8.0)
        val expectedScale = 206264.806 / plateScale
        val quality = compareBy<PlateSolveMath.Solve> { it.matched }.thenByDescending { it.rmsPix }
        var previous = emptyList<StarCatalog.Star>()
        var solution: PlateSolveMath.Solve? = null
        for (radius in listOf(fovDiag * 0.5, fovDiag * 0.85, searchR).map { minOf(it, searchR) }.distinct()) {
            // 候选给 160 颗：宽搜索半径里星密集，只取最亮 60 颗会把图像中较暗的星挤出候选集。
            val candidates = cat.query(approxRa, approxDec, radius, maxStars = 160)
            if (candidates == previous) continue
            previous = candidates
            if (candidates.size < 4) continue
            val catPts = candidates.map { s ->
                val xy = PlateSolveMath.project(approx, s.raDeg, s.decDeg)
                PlateSolveMath.CatPoint(xy, s.raDeg, s.decDeg, s.mag)
            }.filter { it.xy.x.isFinite() && it.xy.y.isFinite() }
            val targetMatched = minOf(imgPts.size, max(5, imgPts.size - 1))
            // 三角种子逐级放大：先用最亮 18 颗（常见场景最快，多数一次成功），不够再放到 40、60。
            // 图像星偏暗时它们在星表亮星序列里排得靠后（M45 暗星常在 40+），只取前 18 颗会导致
            // 明明候选中心正确却 0 匹配（窄视场的 f600 场景）。逐级避免常见场景为罕见情况买单。
            for (limit in listOf(18, 40, 60)) {
                val catTriLimit = minOf(catPts.size, limit)
                if (catTriLimit < 3) break
                for (mirror in listOf(false, true)) {
                    val match = PlateSolveMath.solve(imgPts, catPts, approx, centerPx, tolPix, mirror = mirror,
                        expectedPixelsPerRad = expectedScale, catTriangleLimit = catTriLimit) ?: continue
                    if (solution == null || quality.compare(match, solution) > 0) solution = match
                    if ((solution?.matched ?: 0) >= targetMatched) break
                }
                if ((solution?.matched ?: 0) >= targetMatched || catTriLimit >= catPts.size) break
            }
            if ((solution?.matched ?: 0) >= targetMatched) break
        }
        val best = solution
        if (best == null || best.matched < 4) {
            lastNote = if (previous.size < 4) "$catalogName 在附近仅有 ${previous.size} 颗候选星（需≥4），请换天区或使用更深星表"
                else "$catalogName 匹配不足（最多 ${best?.matched ?: 0} 颗），请核对指向、焦距、像元与合并倍率"
            return null
        }
        return best to best.matched
    }

    /**
     * 全天盲解：在不知道视场中心的情况下，用图像最亮几颗星的两两角距去星表亮星里找种子对，
     * 再按「旋转 + 手性 + 像素尺度」预测其它图像星的天球位置，验证是否落在星表星上。
     * 返回若干粗中心候选（交 solveLocal 做局部三角形精解与二次验证）。
     *
     * 种子星等按 7.5 → 8.5 → 9 逐级放宽，避免暗星野（最亮星 8+ 等）漏检；网格按 5°×5°
     * 分桶做 O(1) 邻域查询，单次盲解通常百毫秒~秒级，只在首点且无有效指向时走一次。
     */
    private fun findBlindCenters(
        cat: StarCatalog,
        stars: List<Star>,
        width: Int,
        height: Int,
        plateScaleArcsec: Double,
    ): List<PlateSolveMath.RaDec> {
        val n = minOf(stars.size, 8)
        if (n < 4) return emptyList()
        val radPerPx = Math.toRadians(plateScaleArcsec / 3600.0)
        val fovDeg = hypot(width.toDouble(), height.toDouble()) * plateScaleArcsec / 3600.0
        val maxLen = minOf(fovDeg * 0.85, 12.0)
        val minLen = maxOf(fovDeg * 0.05, 0.05)
        val cx = width / 2.0
        val cy = height / 2.0
        val seedCount = minOf(n, 5)
        val matchTol = maxOf(0.02, fovDeg * 0.005)
        val verifyTol = minOf(matchTol, maxOf(0.012, matchTol * 0.6))
        val need = if (n >= 6) n - 1 else n

        class Seed(val si: Int, val sj: Int, val vx: Double, val vy: Double,
                   val lenRad: Double, val lenDeg: Double, val tolDeg: Double)
        val seeds = ArrayList<Seed>()
        // 只用最亮的 1~2 颗做种子起点（0-1/0-2/0-3/1-2），种子对太多会把候选数放大
        for (si in 0 until minOf(2, seedCount - 1)) {
            for (sj in si + 1 until seedCount) {
                if (si == 0 && sj > 3) continue
                if (si == 1 && sj > 2) continue
                val vx = (stars[sj].x - stars[si].x) * radPerPx
                val vy = (stars[sj].y - stars[si].y) * radPerPx
                val lenRad = hypot(vx, vy)
                if (lenRad < 1e-9) continue
                val lenDeg = Math.toDegrees(lenRad)
                if (lenDeg < minLen || lenDeg > maxLen) continue
                seeds.add(Seed(si, sj, vx, vy, lenRad, lenDeg, maxOf(0.02, lenDeg * 0.03)))
            }
        }
        if (seeds.isEmpty()) return emptyList()
        val maxQuery = seeds.maxOf { it.lenDeg + it.tolDeg } + 0.02

        val out = ArrayList<PlateSolveMath.RaDec>(4)
        for (level in doubleArrayOf(7.5, 8.5, StarCatalog.BLIND_MAG)) {
            val seedIds = cat.blindSeedIndices(level)
            if (seedIds.isEmpty()) continue
            for (aIdx in seedIds) {
                val raA = cat.raOf(aIdx)
                val decA = cat.decOf(aIdx)
                val aVec = PlateSolveMath.RaDec(raA, decA)
                // 每个 A 只查一次邻域，在该邻域里对所有种子对找长度匹配的 B
                val near = cat.brightNear(raA, decA, maxQuery, maxCount = 512, sortByMag = false)
                if (near.size < 2) continue
                for (seed in seeds) {
                    for (b in near) {
                        if (b.sepDeg < seed.lenDeg - seed.tolDeg || b.sepDeg > seed.lenDeg + seed.tolDeg) continue
                        if (b.sepDeg <= 1e-6) continue
                        val bxy = PlateSolveMath.project(aVec, b.raDeg, b.decDeg)
                        if (!bxy.x.isFinite() || !bxy.y.isFinite()) continue
                        val blen = hypot(bxy.x, bxy.y)
                        if (blen < 1e-9) continue
                        val scale = blen / seed.lenRad
                        if (scale < 0.72 || scale > 1.35) continue
                        for (mirror in 0..1) {
                            val sy = if (mirror == 0) -1.0 else 1.0
                            val ux = seed.vx * scale / blen
                            val uy = sy * seed.vy * scale / blen
                            val tx = bxy.x / blen
                            val ty = bxy.y / blen
                            val cosR = ux * tx + uy * ty
                            val sinR = ux * ty - uy * tx
                            var matched = 0
                            var missed = 0
                            for (k in 0 until n) {
                                if (k == seed.si) {
                                    matched++
                                    continue
                                }
                                val dx = (stars[k].x - stars[seed.si].x) * radPerPx * scale
                                val dy = sy * (stars[k].y - stars[seed.si].y) * radPerPx * scale
                                val rx = cosR * dx - sinR * dy
                                val ry = sinR * dx + cosR * dy
                                val pred = PlateSolveMath.unproject(aVec, rx, ry)
                                if (pred.raDeg.isFinite() && pred.decDeg.isFinite() &&
                                    cat.brightNear(pred.raDeg, pred.decDeg, verifyTol, maxCount = 1, sortByMag = false).isNotEmpty()) {
                                    matched++
                                } else {
                                    missed++
                                    if (missed > n - need) break
                                }
                            }
                            if (matched >= need) {
                                val cdx = (cx - stars[seed.si].x) * radPerPx * scale
                                val cdy = sy * (cy - stars[seed.si].y) * radPerPx * scale
                                val crx = cosR * cdx - sinR * cdy
                                val cry = sinR * cdx + cosR * cdy
                                val center = PlateSolveMath.unproject(aVec, crx, cry)
                                if (center.raDeg.isFinite() && center.decDeg.isFinite() &&
                                    abs(center.decDeg) < 89.0 &&
                                    out.none { PlateSolveMath.separationDeg(it.raDeg, it.decDeg, center.raDeg, center.decDeg) < 1.5 }) {
                                    out.add(center)
                                    if (out.size >= 4) return out
                                }
                            }
                        }
                    }
                }
            }
            if (out.isNotEmpty()) return out
        }
        return out
    }
}
