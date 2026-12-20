package com.beichen.guider.polar

import android.content.Context
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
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

    data class CatalogStatus(val name: String, val count: Int, val note: String) {
        val ready get() = count >= 10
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
    ): SolveResult? {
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
        if (stars.size < 4) {
            lastNote = "仅检出 ${stars.size} 颗星（需≥4）：检查对焦/曝光/星野"
            return null
        }
        // 去饱和星（质心不可靠），保留亮的
        val usable = stars.filter { !it.saturated }.takeIf { it.size >= 4 } ?: stars
        val imgPts = usable.take(10).map { PlateSolveMath.Xy(it.x, it.y) }

        // ---- 2. 估算视场，查询星表候选 ----
        // 像素尺度 arcsec/px = 206.265 * 像元(µm) / 焦距(mm)，注意 bin 后方格更大
        val plateScale = if (focalMm > 0 && pixelUm > 0) 206.265 * pixelUm * bin / focalMm else 2.0
        val fovWDeg = width * plateScale / 3600.0
        val fovHDeg = height * plateScale / 3600.0
        // 搜索半径：视场对角线一半 + 余量（容忍 Goto 指向误差）
        val fovDiag = hypot(fovWDeg, fovHDeg)
        val searchR = (fovDiag / 2.0 + max(1.5, fovDiag)).coerceIn(2.0, 12.0)

        val approx = PlateSolveMath.RaDec(approxRaDeg, approxDecDeg)
        // 匹配只用前 18 颗亮星构造三角形。先按视场筛选再截取，防止视场外
        // 的亮星占满名额。指向有偏差时逐级扩大，保留原来的最大搜索范围。
        val centerPx = PlateSolveMath.Xy(width / 2.0, height / 2.0)
        val tolPix = (minOf(width, height) * 0.006).coerceIn(3.0, 8.0)
        val expectedScale = 206264.806 / plateScale
        val quality = compareBy<PlateSolveMath.Solve> { it.matched }.thenByDescending { it.rmsPix }
        var previous = emptyList<StarCatalog.Star>()
        var solution: PlateSolveMath.Solve? = null
        for (radius in listOf(fovDiag * 0.5, fovDiag * 0.85, searchR).map { minOf(it, searchR) }.distinct()) {
            val candidates = cat.query(approxRaDeg, approxDecDeg, radius, maxStars = 60)
            if (candidates == previous) continue
            previous = candidates
            if (candidates.size < 4) continue
            val catPts = candidates.map { s ->
                val xy = PlateSolveMath.project(approx, s.raDeg, s.decDeg)
                PlateSolveMath.CatPoint(xy, s.raDeg, s.decDeg, s.mag)
            }.filter { it.xy.x.isFinite() && it.xy.y.isFinite() }
            for (mirror in listOf(false, true)) {
                val match = PlateSolveMath.solve(imgPts, catPts, approx, centerPx, tolPix, mirror = mirror,
                    expectedPixelsPerRad = expectedScale) ?: continue
                if (solution == null || quality.compare(match, solution) > 0) solution = match
            }
            if ((solution?.matched ?: 0) >= minOf(imgPts.size, max(5, imgPts.size - 1))) break
        }
        val best = solution
        if (best == null || best.matched < 4) {
            lastNote = if (previous.size < 4) "$catalogName 在附近仅有 ${previous.size} 颗候选星（需≥4），请换天区或使用更深星表"
                else "$catalogName 匹配不足（最多 ${best?.matched ?: 0} 颗），请核对指向、焦距、像元与合并倍率"
            return null
        }

        val elapsed = System.currentTimeMillis() - t0
        lastNote = "$catalogName 匹配 ${best.matched}/${best.totalImage} 颗，RMS ${best.rmsPix.toInt()}px，置信度 %.0f%%".format(
            best.confidence * 100)
        // 简化 WCS：星表切平面以 approxCenter 为原点，best.sim 即「切平面弧度 → 像素」
        val wcs = PlateSolveMath.Wcs(
            center = PlateSolveMath.RaDec(approxRaDeg, approxDecDeg),
            sim = best.sim, width = width, height = height,
        )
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
}
