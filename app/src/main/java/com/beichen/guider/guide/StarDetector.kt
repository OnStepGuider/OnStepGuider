package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 一颗被检测到的星。字段口径照 PHD2 的 Star（src/star.cpp）：
 *  - x/y   亚像素质心（star.cpp:393-394 `newX = peak_x + cx / mass`）
 *  - snr   信噪比（star.cpp:366 `SNR = mass / sqrt(mass/gain + sigma2*n*(1+1/n))`，gain=0.5）
 *  - hfd   半通量直径（star.cpp:396 `HFD = 2.0 * hfr(...)`）
 *  - mass  星点质量 = 光圈内 (像素-局部背景) 之和（star.cpp:350-353）
 *  - saturated 饱和（star.cpp:430-446 的「顶部三个值贴平」判据）
 */
data class Star(
    val x: Double,
    val y: Double,
    val snr: Double,
    val peak: Int,
    val hfd: Double = 0.0,
    val mass: Double = 0.0,
    val saturated: Boolean = false,
) {
    /** 给界面用的一行字，例如 `SNR 32 HFD 2.3 Mass 380` */
    fun brief(): String = "SNR %.1f  HFD %.1f  Mass %.0f%s".format(
        snr, hfd, mass, if (saturated) "  饱和" else ""
    )
}

/**
 * 星点检测 + 亚像素质心 + HFD，**逐步照抄 PHD2 `src/star.cpp` 的 Star::Find**。
 *
 * 和之前那版（全局直方图阈值 + 7×7 平方加权质心）的区别，正是这次要修的地方：
 *
 * | 项目 | 旧实现 | PHD2（star.cpp 行号） | 现在的实现 |
 * |------|--------|----------------------|-----------|
 * | 峰值定位 | 3×3 原始局部极大 | 3×3 高斯权平滑（4/2/1，÷16）后取最大（:198-227） | 同 PHD2 |
 * | 背景 | 整帧直方图分位数 | **每颗星自己的 7–12px 环形窗口**，迭代求均值/σ，第二轮起剔除 ±2σ 离群（:229-297） | 同 PHD2 |
 * | 阈值 | 全局 bg+kσ | `mean_bg + 3σ_local`（:316） | 同 PHD2 |
 * | 质心窗口 | 7×7 方窗 | **半径 7 的圆**（:320-357） | 同 PHD2 |
 * | 权重 | (像素-bg)²（平方加权，会被星晕拉偏） | (像素-mean_bg) **一次方**，且只算 ≥ 阈值 的像素（:348-352） | 同 PHD2 |
 * | 质心公式 | Σw·x/Σw 直接出绝对坐标 | 相对峰值算偏移，再加回峰值：`newX = peak_x + Σdx·d / Σd`（:350-351,393-394） | 同 PHD2 |
 * | SNR | 峰值/全局σ | `mass/√(mass/gain + σ²·n·(1+1/n))`，gain=0.5、mass/σ² 先折算回 16 位原始 ADU（:365-366） | 同 PHD2，数值可直接对照 |
 * | 假星 | 无 | 平滑峰值 ≤ 阈值却 SNR 达标 → 判假（:372-377） | 同 PHD2 |
 * | 饱和 | 峰值 ≥250 | 8 位「top3 贴平」判据 `(max3[0]-max3[2])*191 < max3[0]`（:435-441） | 同 PHD2 |
 *
 * 平方加权的问题：星点有 4 个像素级的亮核时，(v-bg)² 会把最亮的一两个像素放大成几十倍权重，
 * 质心被死死钉在那两个像素上，定位只能到 0.3px 级且随噪声跳；PHD2 的一次方权重 + 圆形光圈
 * 一圈像素都参与，质心抖动小一个档次 —— 导星 RMS 里这部分是纯粹白送的噪声。
 */
class StarDetector {

    /** 候选峰值的粗筛门槛（全局，只为省 CPU；真正判定用每颗星的局部阈值） */
    var thresholdSigma = 5.0
    /**
     * 绝对亮度下限（8 位域）。PHD2 没有这条：它靠「局部背景 + 3σ」判，所以在很暗的天空
     * 也能吃到峰值 40、50 的星。我们原来取 18，等于先把暗星砍掉一层，压到 10（约 4% 满量程）
     * 让它回到「只在纯噪声上兜底」的作用。
     */
    /**
     * 候选峰的绝对下限（8 位 ADU）。0 = 不设（只按 σ 定门槛）。
     *
     * 以前写死 10 是个坑：同样的星，在 320×240 上峰值可能 40，换到 1280×960 光摊到 4 倍像素上
     * 只剩 10 上下；在低噪声的帧里（σ 只有 1–2 个 ADU）这个绝对数就成了唯一门槛，等于
     * 「分辨率越高，暗星越检不出来」。判据只能是「比这块天空的噪声高多少 σ」，跟分辨率无关。
     */
    var minPeak = 0

    /** 星点筛选（对应 PHD2 参数页的 Min SNR / Min HFD / Max HFD，guider_multistar.h 的配置项） */
    var minSnr = 10.0
    var minHfd = 0.6
    var maxHfd = 10.0

    /** PHD2 认为低于这个质量的是热像素/噪声（star.cpp:379 `if (mass < 10.0) STAR_LOWMASS`） */
    var minMass = 10.0

    /** PHD2 的 STARS_LOW_SNR = 3.0（star.cpp:368 `LOW_SNR`） */
    private val lowSnr = 3.0

    /** 亮度缓冲区（复用，见 detect 里的说明） */
    private var lumaBuf = IntArray(0)
    private var smoothBuf = IntArray(0)
    /** 合并模式的中间帧（复用，1920×1080 合并 2×2 后只有 518KB） */
    private var binBuf = ByteArray(0)

    companion object {
        /** PHD2 star.cpp:230-233：背景环内半径 7、外半径 12 */
        private const val BG_INNER = 7
        private const val BG_OUTER = 12

        /** star.cpp:230 `A = 7`：质心光圈半径 */
        private const val APERTURE = 7
        private const val APERTURE2 = APERTURE * APERTURE

        /** 点击选星时在落点多大范围里找亮度峰（相机像素） */
        private const val SEED_RADIUS = 6
        private const val BG_INNER2 = BG_INNER * BG_INNER
        private const val BG_OUTER2 = BG_OUTER * BG_OUTER
    }

    /**
     * @param bin 像素合并倍数（1 = 原分辨率，>1 先按 bin×bin 求平均再检星）。
     *   合并后：星点峰值几乎不变、噪声降到 1/bin、星点占的像素数降到 1/bin²，
     *   所以「峰值 ÷ 噪声」好过 bin 倍 —— 大分辨率下也能把暗星检出来，质心抖动同比例变小。
     *   关键是**视场不变**：这跟把相机分辨率调小完全不同（调小往往是裁视场/降采样到小图）。
     *   代价：坐标分辨率降到 1/bin 像素，HFD 精度同比例变粗。
     * @param roiX/roiY/roiW/roiH 只在画面这块区域里检星（roiW ≤ 0 表示整帧）。
     */
    fun detect(
        frame: FrameHub.Frame,
        maxStars: Int = 12,
        roiX: Int = 0,
        roiY: Int = 0,
        roiW: Int = -1,
        roiH: Int = -1,
        bin: Int = 1,
    ): List<Star> {
        val b = bin.coerceIn(1, 4)
        // HFD 上下限是按 640×480 的像素口径给的（PHD2 的默认 10 也是在它那个采样尺度上）。
        // 同一颗星在 1920×1080 上占的像素是 3 倍宽，HFD 也是 3 倍 —— 不折算的话上限 10 会把
        // 大分辨率下的星全部砍掉，表现就是「分辨率越大越找不到星」。
        val hfdRef = hfdRefOf(frame.width, frame.height)
        if (b == 1) {
            return detectCore(frame.data, frame.lsbScale, frame.width, frame.height,
                maxStars, roiX, roiY, roiW, roiH, 1, hfdRef)
        }
        val w = frame.width
        val h = frame.height
        if (w < 32 || h < 32) return emptyList()
        val bw = w / b
        val bh = h / b
        if (bw < 32 || bh < 32) return emptyList()

        // ---- bin×bin 求平均（整数舍入）：线性平均不改变信号幅度，只把随机噪声压到 1/bin ----
        if (binBuf.size < bw * bh) binBuf = ByteArray(bw * bh)
        val dst = binBuf
        val src = frame.data
        for (by in 0 until bh) {
            val y0 = by * b
            for (bx in 0 until bw) {
                var sum = 0
                var cnt = 0
                val x0 = bx * b
                for (yy in y0 until y0 + b) {
                    val row = yy * w
                    for (xx in x0 until x0 + b) {
                        val i = row + xx
                        if (i < src.size) {
                            sum += src[i].toInt() and 0xFF
                            cnt++
                        }
                    }
                }
                dst[by * bw + bx] = (if (cnt > 0) (sum + cnt / 2) / cnt else 0).toByte()
            }
        }

        val rbX = if (roiW <= 0 || roiH <= 0) 0 else roiX / b
        val rbY = if (roiW <= 0 || roiH <= 0) 0 else roiY / b
        val rbW = if (roiW <= 0 || roiH <= 0) -1 else max(1, roiW / b)
        val rbH = if (roiW <= 0 || roiH <= 0) -1 else max(1, roiH / b)
        val stars = detectCore(dst, frame.lsbScale, bw, bh, maxStars, rbX, rbY, rbW, rbH, b, hfdRef)
        // 合并域的格心 → 原帧像素坐标
        return stars.map { it.copy(x = (it.x + 0.5) * b - 0.5, y = (it.y + 0.5) * b - 0.5) }
    }

    private fun detectCore(
        data: ByteArray,
        lsbScale: Double,
        w: Int,
        h: Int,
        maxStars: Int,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        binPx: Int,
        hfdRef: Double,
    ): List<Star> {
        if (w < 32 || h < 32) return emptyList()

        // 复用缓冲区：1920×1080 一帧就要 8MB 的 IntArray，按秒级节奏反复 new 会让 GC 抖
        val total = w * h
        if (lumaBuf.size < total) lumaBuf = IntArray(total)
        if (smoothBuf.size < total) smoothBuf = IntArray(total)
        val luma = lumaBuf
        val smooth = smoothBuf

        val n = minOf(total, data.size)
        for (i in 0 until n) luma[i] = data[i].toInt() and 0xFF
        for (i in n until total) luma[i] = 0

        // ---- 检星窗口（离边界留 1px 给 3×3 平滑，另留按分辨率折算后的背景环）----
        val margin = ceil(BG_OUTER * (hfdRef / binPx)).toInt() + 1
        val rx1 = if (roiW <= 0 || roiH <= 0) w - 1 else roiX + roiW - 1
        val ry1 = if (roiW <= 0 || roiH <= 0) h - 1 else roiY + roiH - 1
        val wx0 = max(margin, roiX.coerceAtLeast(0))
        val wy0 = max(margin, roiY.coerceAtLeast(0))
        val wx1 = minOf(w - margin - 1, rx1)
        val wy1 = minOf(h - margin - 1, ry1)
        if (wx1 <= wx0 || wy1 <= wy0) return emptyList()

        val area = (wx1 - wx0 + 1) * (wy1 - wy0 + 1)
        val hist = IntArray(256)
        for (y in wy0..wy1) {
            val row = y * w
            for (x in wx0..wx1) hist[luma[row + x]]++
        }

        val bg = percentile(hist, area, 0.5)
        val p16 = percentile(hist, area, 0.16)
        // σ 只用「下半边」估（p50-p16，高斯下正好 1σ）。星点只会把高端抬起来：
        // 密星场里星点像素占得越多，p84 被抬得越狠，σ 就估得越大、门槛跟着变高。
        // 用 p50-p16 就与星点占多少像素无关，门槛只反映真实天空噪声。
        val sigma = max(1.0, bg - p16)
        val coarseThreshold =
            if (minPeak > 0) max(minPeak.toDouble(), bg + thresholdSigma * sigma)
            else bg + thresholdSigma * sigma

        // ---- 峰值：PHD2 star.cpp:202-214 的 3×3 平滑（中心 4、边 2、角 1，÷16）----
        val sy0 = max(1, wy0 - 1)
        val sy1 = minOf(h - 2, wy1 + 1)
        val sx0 = max(1, wx0 - 1)
        val sx1 = minOf(w - 2, wx1 + 1)
        for (y in sy0..sy1) {
            val row = y * w
            for (x in sx0..sx1) {
                val i = row + x
                smooth[i] = (
                    4 * luma[i] +
                        2 * luma[i - 1] + 2 * luma[i + 1] + 2 * luma[i - w] + 2 * luma[i + w] +
                        luma[i - w - 1] + luma[i - w + 1] + luma[i + w - 1] + luma[i + w + 1]
                    ) / 16
            }
        }

        val candidates = ArrayList<Int>(64)
        for (y in wy0..wy1) {
            val row = y * w
            for (x in wx0..wx1) {
                val s = smooth[row + x]
                if (s < coarseThreshold) continue
                var isMax = true
                for (dy in -1..1) {
                    val r2 = row + dy * w
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        if (smooth[r2 + x + dx] > s) {
                            isMax = false
                            break
                        }
                    }
                    if (!isMax) break
                }
                if (isMax) candidates.add(row + x)
            }
        }

        if (candidates.isEmpty()) return emptyList()

        candidates.sortByDescending { smooth[it] }
        val limited = if (candidates.size > 160) candidates.subList(0, 160) else candidates

        val stars = ArrayList<Star>(limited.size)
        for (idx in limited) {
            val px = idx % w
            val py = idx / w
            // 光圈/背景环也要按分辨率放大：1920×1080 上星点的 PSF 是 640×480 的 3 倍宽，
            // 还用半径 7 的光圈等于把星点拦腰截断 —— mass 变小、SNR 变低、HFD 也量不准。
            val geo = (hfdRef / binPx).coerceAtLeast(1.0)
            val st = findStar(luma, w, h, px, py, lsbScale, binPx, geo) ?: continue
            if (st.mass < minMass) continue
            if (st.snr < lowSnr) continue
            if (st.snr < minSnr) continue
            if (st.hfd < minHfd * hfdRef || st.hfd > maxHfd * hfdRef) continue
            stars.add(st)
        }

        val merged = ArrayList<Star>(stars.size)
        for (s2 in stars.sortedByDescending { it.snr }) {
            var dup = false
            for (k in merged) {
                if (hypot(s2.x - k.x, s2.y - k.y) < APERTURE.toDouble()) {
                    dup = true
                    break
                }
            }
            if (!dup) merged.add(s2)
        }

        return merged.sortedByDescending { it.snr }.take(maxStars)
    }

    /**
     * 在用户点的那一点附近实测一颗星（不管它有没有过全局检测的门槛）。
     *
     * 用途：点击选星时「点哪儿都行」——落点附近没有检出星点时，App 也要能告诉你这里到底有没有信号。
     * 做法：在 ±[SEED_RADIUS] 内找原始亮度峰（不套全局阈值），再用 `findStar` 走完整套
     * PHD2 的环形背景 → 质心 → SNR/HFD。返回 null 表示连质量都没有（纯背景）。
     */
    fun measureAt(frame: FrameHub.Frame, x: Double, y: Double, bin: Int = 1): Star? {
        val w = frame.width
        val h = frame.height
        if (w < 32 || h < 32) return null

        val total = w * h
        val luma = IntArray(total)
        val n = minOf(total, frame.data.size)
        for (i in 0 until n) luma[i] = frame.data[i].toInt() and 0xFF

        val b = bin.coerceIn(1, 4)
        if (b > 1) {
            // 合并模式下按格坐标找峰，结果再换回原帧坐标
            val bw = w / b
            val bh = h / b
            if (bw >= 32 && bh >= 32) {
                if (binBuf.size < bw * bh) binBuf = ByteArray(bw * bh)
                val dst = binBuf
                val src = frame.data
                for (by in 0 until bh) {
                    val y0 = by * b
                    for (bx in 0 until bw) {
                        var sum = 0
                        var cnt = 0
                        val x0 = bx * b
                        for (yy in y0 until y0 + b) {
                            val row = yy * w
                            for (xx in x0 until x0 + b) {
                                val i = row + xx
                                if (i < src.size) { sum += src[i].toInt() and 0xFF; cnt++ }
                            }
                        }
                        dst[by * bw + bx] = (if (cnt > 0) (sum + cnt / 2) / cnt else 0).toByte()
                    }
                }
                val st = measureCore(dst, bw, bh, x / b, y / b, frame.lsbScale, b, hfdRefOf(w, h) / b)
                if (st != null) return st.copy(x = (st.x + 0.5) * b - 0.5, y = (st.y + 0.5) * b - 0.5)
                return null
            }
        }
        val cx = x.toInt().coerceIn(SEED_RADIUS + 1, w - SEED_RADIUS - 2)
        val cy = y.toInt().coerceIn(SEED_RADIUS + 1, h - SEED_RADIUS - 2)

        var bestX = cx
        var bestY = cy
        var bestVal = -1
        for (yy in (cy - SEED_RADIUS)..(cy + SEED_RADIUS)) {
            val row = yy * w
            for (xx in (cx - SEED_RADIUS)..(cx + SEED_RADIUS)) {
                val v = luma[row + xx]
                if (v > bestVal) {
                    bestVal = v
                    bestX = xx
                    bestY = yy
                }
            }
        }
        return findStar(luma, w, h, bestX, bestY, frame.lsbScale, 1, hfdRefOf(w, h))
    }

    /** [measureAt] 的实际实现：在 8 位灰度缓冲里找落点附近的亮度峰，走完整套 findStar */
    private fun measureCore(
        data: ByteArray, w: Int, h: Int, x: Double, y: Double,
        lsbScale: Double, binPx: Int, geoScale: Double = 1.0,
    ): Star? {
        val luma = IntArray(w * h)
        val n = minOf(w * h, data.size)
        for (i in 0 until n) luma[i] = data[i].toInt() and 0xFF
        val cx = x.toInt().coerceIn(SEED_RADIUS + 1, w - SEED_RADIUS - 2)
        val cy = y.toInt().coerceIn(SEED_RADIUS + 1, h - SEED_RADIUS - 2)
        var bestX = cx
        var bestY = cy
        var bestVal = -1
        for (yy in (cy - SEED_RADIUS)..(cy + SEED_RADIUS)) {
            val row = yy * w
            for (xx in (cx - SEED_RADIUS)..(cx + SEED_RADIUS)) {
                val v = luma[row + xx]
                if (v > bestVal) { bestVal = v; bestX = xx; bestY = yy }
            }
        }
        return findStar(luma, w, h, bestX, bestY, lsbScale, binPx, geoScale)
    }

    /**
     * 单颗星的完整测量，逐行照 PHD2 `Star::Find`（star.cpp:126-477）：
     * 峰值已在外面找到，这里做「环形背景 → 局部阈值 → 圆光圈一次方加权质心 → SNR/HFD/饱和」。
     */
    private fun findStar(
        luma: IntArray, w: Int, h: Int, peakX: Int, peakY: Int,
        lsbScale: Double = 256.0, binPx: Int = 1, geoScale: Double = 1.0,
    ): Star? {
        // 光圈半径 A=7、背景环 7–12 都是 PHD2 在它默认采样尺度上的值，按分辨率比例缩放
        val aperture = (APERTURE * geoScale).coerceIn(4.0, 40.0)
        val aperture2 = aperture * aperture
        val bgIn = BG_INNER * geoScale
        val bgIn2 = bgIn * bgIn
        val bgOut = (BG_OUTER * geoScale).coerceIn(bgIn + 2.0, 90.0)
        val bgOut2 = bgOut * bgOut
        val bgOutI = ceil(bgOut).toInt()
        val x0 = max(bgOutI, minOf(peakX - bgOutI, w - bgOutI - 1))
        val y0 = max(bgOutI, minOf(peakY - bgOutI, h - bgOutI - 1))
        val x1 = minOf(peakX + bgOutI, w - 1)
        val y1 = minOf(peakY + bgOutI, h - 1)
        if (x1 <= x0 || y1 <= y0) return null

        // ---- 环形背景：star.cpp:248-297（最多 9 轮，第一轮之后剔除 ±2σ 离群点）----
        var meanBg = 0.0
        var sigma2Bg = 0.0
        var sigmaBg = 0.0
        var nbg = 0
        var prevMean = 0.0
        for (iter in 0 until 9) {
            var sum = 0.0
            var a = 0.0
            var q = 0.0
            nbg = 0
            for (y in y0..y1) {
                val row = y * w
                val dy = y - peakY
                val dy2 = dy * dy
                for (x in x0..x1) {
                    val dx = x - peakX
                    val r2 = dx * dx + dy2
                    if (r2 <= bgIn2 || r2 > bgOut2) continue
                    val v = luma[row + x].toDouble()
                    if (iter > 0 && (v < meanBg - 2.0 * sigmaBg || v > meanBg + 2.0 * sigmaBg)) continue
                    sum += v
                    nbg++
                    val k = nbg.toDouble()
                    val a0 = a
                    a += (v - a) / k
                    q += (v - a0) * (v - a)
                }
            }
            if (nbg < 10) return null
            prevMean = meanBg
            meanBg = sum / nbg
            sigma2Bg = if (nbg > 1) q / (nbg - 1) else 0.0
            sigmaBg = sqrt(max(0.0, sigma2Bg))
            if (iter > 0 && abs(meanBg - prevMean) < 0.5) break
        }

        // star.cpp:316 阈值 = 背景均值 + 3σ
        val threshold = meanBg + 3.0 * sigmaBg

        // ---- 圆光圈内一次方加权质心：star.cpp:320-357 ----
        val apI = ceil(aperture).toInt()
        val ax0 = max(0, peakX - apI)
        val ax1 = minOf(w - 1, peakX + apI)
        val ay0 = max(0, peakY - apI)
        val ay1 = minOf(h - 1, peakY + apI)

        var cx = 0.0
        var cy = 0.0
        var mass = 0.0
        var count = 0
        val max3 = intArrayOf(0, 0, 0)
        val radii = ArrayList<R2M>(200)
        for (y in ay0..ay1) {
            val row = y * w
            val dy = y - peakY
            val dy2 = dy * dy
            if (dy2.toDouble() > aperture2) continue
            for (x in ax0..ax1) {
                val dx = x - peakX
                if ((dx * dx + dy2).toDouble() > aperture2) continue
                val raw = luma[row + x]
                // 顶部三个值（饱和判据用）
                if (raw > max3[0]) { max3[2] = max3[1]; max3[1] = max3[0]; max3[0] = raw }
                else if (raw > max3[1]) { max3[2] = max3[1]; max3[1] = raw }
                else if (raw > max3[2]) { max3[2] = raw }

                if (raw.toDouble() < threshold) continue
                val d = raw.toDouble() - meanBg
                cx += dx.toDouble() * d
                cy += dy.toDouble() * d
                mass += d
                count++
                radii.add(R2M(x.toDouble(), y.toDouble(), d))
            }
        }

        if (count <= 0 || mass <= 0.0) return null

        // star.cpp:365-366：SNR = mass / sqrt(mass/gain + σ²·n·(1+1/n))，gain = 0.5 e-/原始ADU
        // PHD2 全程在 16 位原始 ADU 域算，而 UVC 给我们的是 8 位（1 个 LSB = 256 个原始 ADU）。
        // 直接在 8 位域套 gain=0.5，散粒噪声项 mass/gain 会被放大 256 倍，SNR 只有 PHD2 的约 1/16；
        // 连 Min SNR=6 这个 PHD2 默认值也会变成另一个意思。所以先把 mass、σ² 折算回原始 ADU 域，
        // 报出去的 mass 也统一用原始 ADU，和 PHD2 日志里的 Mass 同量纲、可直接对照。
        val gain = 0.5
        val s = if (lsbScale > 0.0) lsbScale else 1.0
        // 合并格的平均值代表 bin×bin 个原像素的平均，总光量要乘回 bin² 才是原帧口径
        val massRaw = mass * s * binPx * binPx
        val sigma2Raw = sigma2Bg * s * s
        val snrDen = massRaw / gain + sigma2Raw * count.toDouble() * (1.0 + 1.0 / count.toDouble())
        var snr = if (snrDen > 0) massRaw / sqrt(snrDen) else 0.0

        // star.cpp:372-377：平滑峰值都不到阈值，却算出一堆像素超阈值 → 假星
        val smoothedPeak = smoothPeakOf(luma, w, h, peakX, peakY) / 16.0
        if (smoothedPeak <= threshold && snr >= lowSnr) snr = lowSnr - 0.1

        val px = peakX + cx / mass
        val py = peakY + cy / mass
        if (px < 0.0 || py < 0.0 || px > w - 1 || py > h - 1) return null

        // 合并模式下 hfr 算的是「合并格」为单位的半径，乘回 bin 才是原帧像素口径
        val hfd = 2.0 * hfr(radii, px, py, mass) * binPx

        // star.cpp:430-446：8 位相机用「top3 贴平」判饱和（16 位相机是另一种比例）
        val mx = max3[0]
        val d3 = max3[0] - max3[2]
        val saturated = mx >= 250 || d3 * 191 < mx

        // mass 折算成原始 ADU（×256），和 PHD2 日志里的 Mass 同量纲；minMass=10 也就恢复成
        // star.cpp:379 的原意（10 个原始 ADU，而不是 10 个 8 位 LSB = 2560 原始 ADU）
        return Star(px, py, snr, max3[0], hfd = hfd, mass = massRaw, saturated = saturated)
    }

    /**
     * HFD 门槛的分辨率折算系数：以 640×480（307200 像素）为基准，
     * 按面积的线性比例（sqrt(面积比)）折算 —— 分辨率翻倍，同一颗星的 HFD 像素数也翻倍。
     * 夹在 1.0–6.0，避免奇怪的宽高比把上限放大到没边。
     */
    private fun hfdRefOf(w: Int, h: Int): Double {
        val px = w.toDouble() * h.toDouble()
        if (px <= 0.0) return 1.0
        return sqrt(px / 307200.0).coerceIn(1.0, 6.0)
    }

    /** star.cpp:203-208 的 3×3 平滑分子（不除 16） */
    private fun smoothPeakOf(luma: IntArray, w: Int, h: Int, x: Int, y: Int): Int {
        if (x < 1 || y < 1 || x >= w - 1 || y >= h - 1) return luma[y * w + x] * 16
        val i = y * w + x
        return 4 * luma[i] +
            2 * luma[i - 1] + 2 * luma[i + 1] + 2 * luma[i - w] + 2 * luma[i + w] +
            luma[i - w - 1] + luma[i - w + 1] + luma[i + w - 1] + luma[i + w + 1]
    }

    /** PHD2 star.cpp:73-81 的 R2M：像素坐标、相对质心的 r²、质量 */
    private class R2M(val x: Double, val y: Double, val m: Double) {
        var r2: Double = 0.0
    }

    /**
     * 半通量半径：把光圈内像素按到质心的距离平方排序，
     * 累加质量到一半处，在相邻两个半径之间线性插值。逐行照 star.cpp:83-124。
     */
    private fun hfr(vec: List<R2M>, cx: Double, cy: Double, mass: Double): Double {
        if (vec.size == 1) return 0.25   // hot pixel

        for (v in vec) {
            val dx = v.x - cx
            val dy = v.y - cy
            v.r2 = dx * dx + dy * dy
        }
        val sorted = vec.sortedBy { it.r2 }

        var r20 = 0.0
        var r21 = 0.0
        var m0 = 0.0
        var m1 = 0.0
        val half = 0.5 * mass
        for (v in sorted) {
            r20 = r21
            m0 = m1
            r21 = v.r2
            m1 += v.m
            if (m1 > half) break
        }

        if (m1 <= m0) return 0.25
        val r0 = sqrt(r20)
        val r1 = sqrt(r21)
        val s = (r1 - r0) / (m1 - m0)
        return r0 + s * (half - m0)
    }

    private fun percentile(hist: IntArray, total: Int, p: Double): Double {
        val target = (total * p).toInt()
        var acc = 0
        for (v in 0 until 256) {
            acc += hist[v]
            if (acc >= target) return v.toDouble()
        }
        return 0.0
    }
}
