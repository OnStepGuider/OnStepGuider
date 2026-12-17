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
 * 星表来源（二选一，优先级从高到低）：
 *  1. 用户通过下载按钮安装到私有目录的星表（[StarCatalogManager]）；
 *  2. APK 内置的亮星表 assets/catalog/stars_compact.csv（mag≤9，约 11.7 万颗）——开箱即用。
 *
 * 算法（见 [PlateSolveMath]）：小视场里相机平面与星表切平面只差一个相似变换，
 * 三角形边长比对相似变换不变，据此建立对应并解出变换，把图像中心反投影回天球。
 */
class CatalogPlateSolver : PlateSolver {

    override val displayName = "星表匹配（内置亮星表）"

    /** 最近一次求解的诊断信息（供 UI 显示为什么失败/成功） */
    @Volatile
    var lastNote: String = "未初始化"
        private set

    companion object {
        private const val ASSET_CATALOG = "catalog/stars_compact.csv"
        @Volatile
        private var cachedCatalog: StarCatalog? = null
        @Volatile
        private var cachedKey: String = ""

        /** 星表是否可用（必须在后台 prepare 完成后才为 true） */
        val isReady: Boolean get() = (cachedCatalog?.size ?: 0) >= 10

        /** 加载状态，供 UI 显示"星表加载中"而不是卡住主线程 */
        @Volatile
        var loading: Boolean = false
            private set

        @Volatile
        var loadNote: String = "未加载"
            private set

        /**
         * 在后台线程预热星表。优先用用户下载的自定义星表（更深），
         * 否则用 APK 内置的亮星表。这是 suspend 函数，绝不能在主线程直接调用。
         *
         * 旧实现先用 ArrayList<String> 存下 11.7 万行，再对每行 split(',') 生成
         * 三个临时字符串，模拟器上会阻塞主线程 5 秒以上触发 ANR（已实测）。
         * 现在改为流式解析 + 预分配 FloatArray，不再产生 35 万个临时字符串。
         */
        suspend fun prepare(context: Context) = withContext(Dispatchers.IO) {
            loading = true
            loadNote = "正在加载星表…"
            try {
                prepareBlocking(context.applicationContext)
            } finally {
                loading = false
            }
        }

        @Synchronized
        private fun prepareBlocking(context: Context) {
            if (isReady) return
            // 优先：用户下载的星表
            try {
                if (StarCatalogManager.state(context).installed) {
                    val file = StarCatalogManager.catalogFile(context)
                    val cat = file.bufferedReader(Charsets.UTF_8, 64 * 1024).use {
                        parseCsv(it, magLimit = 11.0)
                    }
                    if (cat != null) {
                        cachedCatalog = cat
                        cachedKey = "downloaded"
                        loadNote = "已加载本地星表 ${cat.size} 颗"
                        return
                    }
                }
            } catch (_: Exception) {
                // 下载星表损坏则回退内置
            }
            // 兜底：APK 内置亮星表
            try {
                val cat = context.assets.open(ASSET_CATALOG).let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8), 64 * 1024)
                }.use { parseCsv(it, magLimit = 9.0) }
                cachedCatalog = cat
                cachedKey = "asset"
                loadNote = if (cat != null) "已加载内置星表 ${cat.size} 颗" else "星表加载失败"
            } catch (e: Exception) {
                cachedCatalog = null
                loadNote = "星表加载失败：${e.message}"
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
                    if (m > magLimit) continue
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

        /** 星表变更后（下载/删除）清缓存，下次 solve 前需重新 prepare */
        fun resetCache() {
            cachedCatalog = null
            cachedKey = ""
            loadNote = "未加载"
        }

        /** 供单元测试注入自定义星表 */
        internal fun injectForTest(cat: StarCatalog?) {
            cachedCatalog = cat
            cachedKey = "test"
        }
    }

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
        val cat = cachedCatalog
        if (cat == null || cat.size < 10) {
            lastNote = if (loading) "星表加载中，请稍候再测量" else "星表未加载：$loadNote"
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
        val candidates = cat.query(approxRaDeg, approxDecDeg, searchR, maxStars = 60)
        if (candidates.size < 4) {
            lastNote = "视场内星表候选仅 ${candidates.size} 颗（需≥4）"
            return null
        }
        val catPts = candidates.map { s ->
            val xy = PlateSolveMath.project(approx, s.raDeg, s.decDeg)
            PlateSolveMath.CatPoint(xy, s.raDeg, s.decDeg, s.mag)
        }.filter { it.xy.x.isFinite() && it.xy.y.isFinite() }
        if (catPts.size < 4) {
            lastNote = "星表投影失败"
            return null
        }

        // ---- 3. 三角形匹配（正像 + 镜像各试一次，取匹配多者）----
        val centerPx = PlateSolveMath.Xy(width / 2.0, height / 2.0)
        val tolPix = (minOf(width, height) * 0.006).coerceIn(3.0, 8.0)
        val expectedScale = 206264.806 / plateScale
        val best = listOf(false, true).mapNotNull { mirror ->
            PlateSolveMath.solve(imgPts, catPts, approx, centerPx, tolPix, mirror = mirror,
                expectedPixelsPerRad = expectedScale)
        }.maxWithOrNull(compareBy<PlateSolveMath.Solve> { it.matched }.thenByDescending { it.rmsPix })

        if (best == null || best.matched < 4) {
            lastNote = "匹配不足（最多 ${best?.matched ?: 0} 颗），请核对指向、焦距、像元与合并倍率"
            return null
        }

        val elapsed = System.currentTimeMillis() - t0
        lastNote = "匹配 ${best.matched}/${best.totalImage} 颗，RMS ${best.rmsPix.toInt()}px，置信度 %.0f%%".format(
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
