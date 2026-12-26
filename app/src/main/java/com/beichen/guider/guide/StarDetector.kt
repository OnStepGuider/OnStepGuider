package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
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
    /** 校正后峰值 peak 用于排序。原始峰值用于饱和判断和显示。 */
    val sourcePeak: StarPeak? = null,
    /** 仅由平顶判据触发饱和。峰值已越限的星优先归入阈值饱和。 */
    val flatTopSaturation: Boolean = false,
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
    internal var saturation = StarSaturation()
    enum class Rejection { LOW_MASS, LOW_SNR, SMALL_HFD, LARGE_HFD }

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

    // Keep all low bits (especially on 14-bit cameras) without allocating 256 KiB per tracked star.
    private val wideHistogram = object : ThreadLocal<IntArray>() {
        override fun initialValue() = IntArray(65536)
    }
    private fun histogram(wide: Boolean): IntArray = if (wide)
        checkNotNull(wideHistogram.get()).also { it.fill(0) } else IntArray(256)

    /** 合并模式的中间帧（复用，1920×1080 合并 2×2 后只有 518KB） */
    private var binBuf = ByteArray(0)
    /** 饱和平台 BFS 的访问标记（复用，按 stamp 清零，免得每颗亮星都分配 w*h 的数组） */
    private var blobMark = IntArray(0)
    private var blobStamp = 0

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

        /** 饱和平台的搜索上限：像素数与半径，防止整片过曝（月亮、强反光）把检星拖死 */
        private const val BLOB_MAX_PX = 6000
        private const val BLOB_MAX_R = 48.0

        /** detectCore 最多真正测量多少颗候选 / 最多扫描多少候选（平台像素先按距离去重） */
        private const val MAX_EVAL = 160
        private const val MAX_SCAN = 6000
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
        onRejected: ((Star, Rejection) -> Unit)? = null,
    ): List<Star> {
        val b = bin.coerceIn(1, 4)
        // HFD 上下限是按 640×480 的像素口径给的（PHD2 的默认 10 也是在它那个采样尺度上）。
        // 同一颗星在 1920×1080 上占的像素是 3 倍宽，HFD 也是 3 倍 —— 不折算的话上限 10 会把
        // 大分辨率下的星全部砍掉，表现就是「分辨率越大越找不到星」。
        val hfdRef = hfdRefOf(frame.width, frame.height)
        val wide = frame.widePixels
        if (wide != null) {
            return detectWide(frame, wide, b, hfdRef, maxStars, roiX, roiY, roiW, roiH, onRejected)
        }
        if (b == 1) {
            return detectCore(frame, frame.data, frame.width, frame.height,
                maxStars, roiX, roiY, roiW, roiH, 1, hfdRef, onRejected)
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
        val stars = detectCore(frame, dst, bw, bh, maxStars, rbX, rbY, rbW, rbH, b, hfdRef, onRejected)
        // 合并域的格心 → 原帧像素坐标
        return stars.map { it.copy(x = (it.x + 0.5) * b - 0.5, y = (it.y + 0.5) * b - 0.5) }
    }

    /**
     * 12/14/16 位宽帧（[FrameHub.Frame.wide]，值已换算到 16 位域）检星。
     * 不做软件 bin 时直接把 16 位亮度交给与 8 位相同的 PHD2 流程，只是不做 /256 量化，
     * 阈值/背景/质心/HFD/SNR 全部按 16 位原始 ADU 计算（lsbScale = 1）。
     */
    private fun detectWide(
        frame: FrameHub.Frame,
        wide: ShortArray,
        b: Int,
        hfdRef: Double,
        maxStars: Int,
        roiX: Int, roiY: Int, roiW: Int, roiH: Int,
        onRejected: ((Star, Rejection) -> Unit)?,
    ): List<Star> {
        val w = frame.width
        val h = frame.height
        if (w < 32 || h < 32) return emptyList()
        if (b == 1) {
            val luma = IntArray(w * h) { wide[it].toInt() and 0xFFFF }
            return detectLuma(frame, luma, lsbScale = 1.0, w = w, h = h,
                maxStars = maxStars, roiX = roiX, roiY = roiY, roiW = roiW, roiH = roiH,
                binPx = 1, hfdRef = hfdRef, onRejected = onRejected)
        }
        val bw = w / b
        val bh = h / b
        if (bw < 32 || bh < 32) return emptyList()
        val luma = IntArray(bw * bh)
        for (by in 0 until bh) {
            val y0 = by * b
            for (bx in 0 until bw) {
                var sum = 0
                val x0 = bx * b
                for (yy in y0 until y0 + b) {
                    val row = yy * w
                    for (xx in x0 until x0 + b) {
                        sum += wide[row + xx].toInt() and 0xFFFF
                    }
                }
                luma[by * bw + bx] = (sum + (b * b) / 2) / (b * b)
            }
        }
        val rbX = if (roiW <= 0 || roiH <= 0) 0 else roiX / b
        val rbY = if (roiW <= 0 || roiH <= 0) 0 else roiY / b
        val rbW = if (roiW <= 0 || roiH <= 0) -1 else max(1, roiW / b)
        val rbH = if (roiW <= 0 || roiH <= 0) -1 else max(1, roiH / b)
        val stars = detectLuma(frame, luma, lsbScale = 1.0, w = bw, h = bh,
            maxStars = maxStars, roiX = rbX, roiY = rbY, roiW = rbW, roiH = rbH,
            binPx = b, hfdRef = hfdRef, onRejected = onRejected)
        return stars.map { it.copy(x = (it.x + 0.5) * b - 0.5, y = (it.y + 0.5) * b - 0.5) }
    }

    private fun detectCore(
        frame: FrameHub.Frame,
        data: ByteArray,
        w: Int,
        h: Int,
        maxStars: Int,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        binPx: Int,
        hfdRef: Double,
        onRejected: ((Star, Rejection) -> Unit)?,
    ): List<Star> {
        if (w < 32 || h < 32) return emptyList()
        val total = w * h
        val n = minOf(total, data.size)
        // 复用缓冲区：1920×1080 一帧就要 8MB 的 IntArray，按秒级节奏反复 new 会让 GC 抖
        if (lumaBuf.size < total) lumaBuf = IntArray(total)
        val luma = lumaBuf
        for (i in 0 until n) luma[i] = data[i].toInt() and 0xFF
        for (i in n until total) luma[i] = 0
        return detectLuma(frame, luma, lsbScale = frame.lsbScale, w = w, h = h,
            maxStars = maxStars, roiX = roiX, roiY = roiY, roiW = roiW, roiH = roiH,
            binPx = binPx, hfdRef = hfdRef, onRejected = onRejected)
    }

    private fun detectLuma(
        frame: FrameHub.Frame,
        luma: IntArray,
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
        onRejected: ((Star, Rejection) -> Unit)?,
    ): List<Star> {
        val isWide = frame.widePixels != null
        val sampleStep = frame.sourceStep.toDouble()
        val total = w * h
        if (smoothBuf.size < total) smoothBuf = IntArray(total)
        val smooth = smoothBuf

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
        val hist = histogram(isWide)
        for (y in wy0..wy1) {
            val row = y * w
            for (x in wx0..wx1) hist[luma[row + x]]++
        }

        val bg = percentile(hist, area, 0.5)
        val p16 = percentile(hist, area, 0.16)
        // σ 只用「下半边」估（p50-p16，高斯下正好 1σ）。星点只会把高端抬起来：
        // 密星场里星点像素占得越多，p84 被抬得越狠，σ 就估得越大、门槛跟着变高。
        // 用 p50-p16 就与星点占多少像素无关，门槛只反映真实天空噪声。
        val sigma = max(sampleStep, bg - p16)
        val minPeakScaled = if (minPeak > 0) minPeak.toDouble() * (if (isWide) 256.0 else 1.0) else 0.0
        val coarseThreshold =
            if (minPeak > 0) max(minPeakScaled, bg + thresholdSigma * sigma)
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
        // 光圈/背景环也要按分辨率放大：1920×1080 上星点的 PSF 是 640×480 的 3 倍宽，
        // 还用半径 7 的光圈等于把星点拦腰截断 —— mass 变小、SNR 变低、HFD 也量不准。
        val geo = (hfdRef / binPx).coerceAtLeast(1.0)

        // 饱和亮星的核心被削平成一片 255：3×3 平滑后平台像素全都相等，会成百上千个并列成为「候选峰」。
        // 以前只取按亮度排序的前 160 个候选送 findStar —— 一颗大亮星的平台就能把 160 个名额全占满，
        // 实测平台 >160 像素时整帧 detect 直接返回 0 颗星（其他星一颗都轮不到测量）。
        // 现在先按距离对候选做非极大值抑制（同一条平台只测少数几个点），再最多真正测 MAX_EVAL 个位置。
        val suppress = maxOf(3.0, minOf(APERTURE * geo * 0.75, APERTURE.toDouble()))
        val suppress2 = suppress * suppress
        val tested = ArrayList<Int>(MAX_EVAL)
        val stars = ArrayList<Star>(minOf(candidates.size, MAX_EVAL))
        var scanned = 0
        for (idx in candidates) {
            if (tested.size >= MAX_EVAL || scanned >= MAX_SCAN) break
            scanned++
            val px = idx % w
            val py = idx / w
            var near = false
            for (t in tested) {
                val dx = (t % w) - px
                val dy = (t / w) - py
                if (dx * dx + dy * dy <= suppress2) {
                    near = true
                    break
                }
            }
            if (near) continue
            tested.add(idx)
            val st = findStar(frame, luma, w, h, px, py, lsbScale, binPx, geo, bg, sigma,
                globalNbg = area.toDouble()) ?: continue
            // 饱和星的 HFD 天然偏大（饱和平台 + 星晕，不是失焦）：上限按非饱和星卡它的话，
            // 越亮的星越容易在「检出列表 / 导星跟踪」里被当成坏星过滤掉，手动锁上也每帧丢星。
            // 只对饱和星放宽到 4 倍光圈半径（约 28–36px），整片过曝/眩光那种超大团块仍然挡在外面。
            val hfdMinOk = st.hfd >= minHfd * hfdRef
            val hfdMaxOk = st.hfd <= maxHfd * hfdRef ||
                (st.saturated && st.hfd <= maxOf(maxHfd * hfdRef, 4.0 * APERTURE * geo))
            val rejection = when {
                st.mass < minMass -> Rejection.LOW_MASS
                st.snr < lowSnr || st.snr < minSnr -> Rejection.LOW_SNR
                !hfdMinOk -> Rejection.SMALL_HFD
                !hfdMaxOk -> Rejection.LARGE_HFD
                else -> null
            }
            if (rejection != null) {
                // 和成功候选一样，报告原帧像素坐标，不额外进行一次检星。
                onRejected?.invoke(if (binPx == 1) st else st.copy(
                    x = (st.x + 0.5) * binPx - 0.5, y = (st.y + 0.5) * binPx - 0.5
                ), rejection)
                continue
            }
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
        val b = bin.coerceIn(1, 4)
        val w = frame.width
        val h = frame.height
        if (w < 32 || h < 32) return null

        val wide = frame.widePixels
        if (wide != null) {
            if (b == 1) {
                val luma = IntArray(w * h) { wide[it].toInt() and 0xFFFF }
                return measureLuma(frame, luma, w = w, h = h, x = x, y = y,
                    lsbScale = 1.0, binPx = 1, geoScale = hfdRefOf(w, h))
            }
            val bw = w / b
            val bh = h / b
            if (bw < 32 || bh < 32) return null
            val luma = IntArray(bw * bh)
            for (by in 0 until bh) {
                val y0 = by * b
                for (bx in 0 until bw) {
                    var sum = 0
                    val x0 = bx * b
                    for (yy in y0 until y0 + b) {
                        val row = yy * w
                        for (xx in x0 until x0 + b) sum += wide[row + xx].toInt() and 0xFFFF
                    }
                    luma[by * bw + bx] = (sum + (b * b) / 2) / (b * b)
                }
            }
            val st = measureLuma(frame, luma, w = bw, h = bh, x = x / b, y = y / b,
                lsbScale = 1.0, binPx = b, geoScale = hfdRefOf(w, h) / b) ?: return null
            return st.copy(x = (st.x + 0.5) * b - 0.5, y = (st.y + 0.5) * b - 0.5)
        }

        val total = w * h
        val luma = IntArray(total)
        val n = minOf(total, frame.data.size)
        for (i in 0 until n) luma[i] = frame.data[i].toInt() and 0xFF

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
                val lumaBin = IntArray(bw * bh)
                for (i in 0 until bw * bh) lumaBin[i] = dst[i].toInt() and 0xFF
                val st = measureLuma(frame, lumaBin, w = bw, h = bh, x = x / b, y = y / b,
                    lsbScale = frame.lsbScale, binPx = b, geoScale = hfdRefOf(w, h) / b)
                if (st != null) return st.copy(x = (st.x + 0.5) * b - 0.5, y = (st.y + 0.5) * b - 0.5)
                return null
            }
        }
        return measureLuma(frame, luma, w = w, h = h, x = x, y = y,
            lsbScale = frame.lsbScale, binPx = 1, geoScale = hfdRefOf(w, h))
    }

    /** [measureAt] 的实际实现：在给定亮度缓冲（8 位或 16 位域）里找落点附近的亮度峰，走完整套 findStar */
    private fun measureLuma(
        frame: FrameHub.Frame, luma: IntArray, w: Int, h: Int, x: Double, y: Double,
        lsbScale: Double, binPx: Int, geoScale: Double,
    ): Star? {
        if (w < 32 || h < 32) return null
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
        // 整帧背景兜底：饱和亮星把局部背景环占满时，findStar 用整帧 p50/σ 当背景
        val isWide = frame.widePixels != null
        val gs = globalBgSigma(luma, w * h, isWide, frame.sourceStep.toDouble())
        return findStar(frame, luma, w, h, bestX, bestY, lsbScale, binPx, geoScale,
            gs[0], gs[1], globalNbg = gs[2])
    }

    /**
     * 整帧背景与噪声（p50 与 p50−p16，与 detectCore 同口径；大帧抽样到约 26 万像素控制开销）。
     * @return [bg, sigma, nbg]：nbg 为实际采样像素数（饱和平台兜底时给 SNR 公式的 1/nbg 项用）
     */
    private fun globalBgSigma(luma: IntArray, count: Int, isWide: Boolean, sampleStep: Double): DoubleArray {
        val n = minOf(count, luma.size)
        if (n <= 0) return doubleArrayOf(0.0, 1.0, 1.0)
        val step = if (n > 262_144) n / 262_144 else 1
        val hist = histogram(isWide)
        var total = 0
        var i = 0
        while (i < n) {
            hist[luma[i]]++
            total++
            i += step
        }
        val bg = percentile(hist, total, 0.5)
        val p16 = percentile(hist, total, 0.16)
        val sigma = max(sampleStep, bg - p16)
        return doubleArrayOf(bg, sigma, total.toDouble())
    }

    private class RingBg(val mean: Double, val sigma2: Double, val sigma: Double, val n: Int)

    /**
     * 环形窗口背景估计（PHD2 star.cpp:248-297）：以 (cx, cy) 为中心，环内半径 bgIn、环外 bgOut，
     * 最多 9 轮，第一轮之后剔除 ±2σ 离群点。返回 null 表示第一轮就找不到足够背景像素。
     */
    private fun ringBackground(
        luma: IntArray, w: Int, h: Int, cx: Int, cy: Int, bgIn: Double, bgOut: Double,
    ): RingBg? {
        val bgIn2 = bgIn * bgIn
        val bgOut2 = bgOut * bgOut
        val outI = ceil(bgOut).toInt()
        // PHD2 是直接把窗口裁到图像边界内（不整体平移窗口）
        val x0 = max(0, cx - outI)
        val y0 = max(0, cy - outI)
        val x1 = minOf(cx + outI, w - 1)
        val y1 = minOf(cy + outI, h - 1)
        if (x1 < x0 || y1 < y0) return null

        var meanBg = 0.0
        var sigma2Bg = 0.0
        var sigmaBg = 0.0
        var nbg = 0
        for (iter in 0 until 9) {
            var sum = 0.0
            var a = 0.0
            var q = 0.0
            var pass = 0
            for (y in y0..y1) {
                val row = y * w
                val dy = y - cy
                val dy2 = dy * dy
                for (x in x0..x1) {
                    val dx = x - cx
                    val r2 = dx * dx + dy2
                    if (r2 <= bgIn2 || r2 > bgOut2) continue
                    val v = luma[row + x].toDouble()
                    if (iter > 0 && (v < meanBg - 2.0 * sigmaBg || v > meanBg + 2.0 * sigmaBg)) continue
                    sum += v
                    pass++
                    val k = pass.toDouble()
                    val a0 = a
                    a += (v - a) / k
                    q += (v - a0) * (v - a)
                }
            }
            // PHD2：nbg < 10 只可能出现在第一轮之后，break 保留上一轮均值/方差
            if (pass < 10) {
                if (iter == 0) return null
                nbg = pass
                break
            }
            val prevMean = meanBg
            meanBg = sum / pass.toDouble()
            sigma2Bg = q / (pass - 1).toDouble()
            sigmaBg = sqrt(max(0.0, sigma2Bg))
            nbg = pass
            if (iter > 0 && abs(meanBg - prevMean) < 0.5) break
        }
        return RingBg(meanBg, sigma2Bg, sigmaBg, nbg)
    }

    /** 只回查星核和参与测量的采样格。已被暗场完全扣除的坏点不计入峰值。 */
    private fun FrameHub.Frame.sourceValue(value: Int, x: Int, y: Int, bin: Int): Int {
        if (value <= 0 || (bin == 1 && sourceWide == null && sourceLuma == null)) return value
        val start = (y * width + x) * bin
        val words = widePixels
        var peak = 0
        for (dy in 0 until bin) for (dx in 0 until bin) {
            val i = start + dy * width + dx
            val raw = if (words != null) {
                if (words[i].toInt() == 0) continue
                (sourceWide?.getOrNull(i) ?: words[i]).toInt() and 65535
            } else {
                val corrected = data.getOrNull(i) ?: continue
                if (corrected.toInt() == 0) continue
                (sourceLuma?.getOrNull(i) ?: corrected).toInt() and 255
            }
            peak = maxOf(peak, raw)
        }
        return peak
    }

    /**
     * 饱和亮星测量：核心被削平成饱和平台后，
     *  1. 从峰值像素 4 邻域 BFS 找出整块饱和平台（限 [BLOB_MAX_PX] 像素、[BLOB_MAX_R] 半径），取其几何中心；
     *  2. 背景环挪到平台外面；环仍被星晕/过曝污染时用整帧背景 [globalBg]/[globalSigma] 兜底；
     *  3. 光圈放大到盖住平台（半径最大 40px），以平台中心做一次方加权质心 / HFD / SNR；
     *  4. 结果一律标 saturated = true（峰值即 255 左右的饱和平台）。
     */
    private fun findSaturatedStar(
        frame: FrameHub.Frame, luma: IntArray, w: Int, h: Int, peakX: Int, peakY: Int,
        lsbScale: Double, binPx: Int, geoScale: Double,
        globalBg: Double, globalSigma: Double, globalNbg: Double, satLevel: Int,
    ): Star? {
        val total = w * h
        if (peakX < 0 || peakY < 0 || peakX >= w || peakY >= h) return null
        if (blobMark.size < total) blobMark = IntArray(total)
        val stamp = nextBlobStamp()
        val mark = blobMark

        // ---- 1) 饱和平台 BFS ----
        val queue = IntArray(BLOB_MAX_PX)
        var head = 0
        var tail = 0
        val startIdx = peakY * w + peakX
        mark[startIdx] = stamp
        queue[tail++] = startIdx
        var sumX = 0L
        var sumY = 0L
        var cnt = 0
        var sourceMax = 0
        val maxR2 = BLOB_MAX_R * BLOB_MAX_R
        while (head < tail) {
            val idx = queue[head++]
            val x = idx % w
            val y = idx / w
            sourceMax = maxOf(sourceMax, frame.sourceValue(luma[idx], x, y, binPx))
            sumX += x
            sumY += y
            cnt++
            // 4 邻域
            for (k in 0 until 4) {
                val nx = if (k == 0) x + 1 else if (k == 1) x - 1 else x
                val ny = if (k == 2) y + 1 else if (k == 3) y - 1 else y
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                val nidx = ny * w + nx
                if (mark[nidx] == stamp) continue
                if (frame.sourceValue(luma[nidx], nx, ny, binPx) < satLevel) continue
                val ddx = nx - peakX
                val ddy = ny - peakY
                if (ddx * ddx + ddy * ddy > maxR2) continue
                mark[nidx] = stamp
                if (tail < BLOB_MAX_PX) queue[tail++] = nidx
                else break
            }
        }
        if (cnt <= 0) return null
        val bx = sumX.toDouble() / cnt
        val by = sumY.toDouble() / cnt
        var blobR2 = 0.0
        for (i in 0 until cnt) {
            val idx = queue[i]
            val dx = (idx % w) - bx
            val dy = (idx / w) - by
            val r2 = dx * dx + dy * dy
            if (r2 > blobR2) blobR2 = r2
        }
        val blobR = sqrt(blobR2)

        // ---- 2) 背景：环取在平台外面；环被污染就用整帧背景兜底 ----
        val geo = geoScale.coerceAtLeast(1.0)
        val bgIn = blobR + 1.5 * geo
        val bgOut = (bgIn + 5.0 * geo).coerceAtMost(120.0)
        val ring = ringBackground(luma, w, h, bx.toInt(), by.toInt(), bgIn, bgOut)
        val bgMean: Double
        val bgSigma: Double
        val bgNbg: Double
        val ringLimit = satLevel - (if (frame.widePixels != null) 1000.0 else 5.0)
        if (ring != null && ring.mean < ringLimit && ring.n > 0) {
            bgMean = ring.mean
            bgSigma = ring.sigma.coerceAtLeast(1.0)
            bgNbg = ring.n.toDouble()
        } else if (globalBg >= 0.0) {
            bgMean = globalBg
            bgSigma = globalSigma.coerceAtLeast(1.0)
            bgNbg = globalNbg
        } else {
            return null
        }
        // PHD2 star.cpp:316：thresh = (unsigned short)(mean_bg + 3.0 * sigma_bg + 0.5)
        val threshold = (bgMean + 3.0 * bgSigma + 0.5).toInt().coerceAtMost(65535)

        // ---- 3) 以平台中心放大光圈，一次方加权求质心 / HFD ----
        val apR = maxOf(APERTURE * geoScale, blobR + 3.0 * geo).coerceIn(4.0, 40.0)
        val apR2 = apR * apR
        val apI = ceil(apR).toInt()
        val cxI = bx.roundToInt()
        val cyI = by.roundToInt()
        val ax0 = max(0, cxI - apI)
        val ax1 = minOf(w - 1, cxI + apI)
        val ay0 = max(0, cyI - apI)
        val ay1 = minOf(h - 1, cyI + apI)
        var cx = 0.0
        var cy = 0.0
        var mass = 0.0
        var count = 0
        var mx = 0
        val radii = ArrayList<R2M>(256)
        for (y in ay0..ay1) {
            val row = y * w
            val dy = y - by
            val dy2 = dy * dy
            if (dy2 > apR2) continue
            for (x in ax0..ax1) {
                val dx = x - bx
                if (dx * dx + dy2 > apR2) continue
                val raw = luma[row + x]
                if (raw > mx) mx = raw
                if (raw < threshold) continue
                val d = raw - bgMean
                cx += dx * d
                cy += dy * d
                mass += d
                count++
                radii.add(R2M(x.toDouble(), y.toDouble(), d))
            }
        }
        if (count <= 0 || mass <= 0.0) return null
        val px = bx + cx / mass
        val py = by + cy / mass
        if (px < 0.0 || py < 0.0 || px > w - 1 || py > h - 1) return null

        val hfd = 2.0 * hfr(radii, px, py, mass) * binPx
        val gain = 0.5
        val s = if (lsbScale > 0.0) lsbScale else 1.0
        val massRaw = mass * s * binPx * binPx
        val sigma2Raw = bgSigma * bgSigma * s * s
        // PHD2 star.cpp:365：分母是 sigma2_bg * n * (1 + 1/nbg)，nbg 是背景环像素数（不是 n）
        val nbg = bgNbg.coerceAtLeast(1.0)
        val snrDen = massRaw / gain + sigma2Raw * count.toDouble() * (1.0 + 1.0 / nbg)
        val snr = if (snrDen > 0) massRaw / sqrt(snrDen) else 0.0
        return Star(px, py, snr, mx, hfd = hfd, mass = massRaw, saturated = true,
            sourcePeak = frame.starPeak(sourceMax))
    }

    private fun nextBlobStamp(): Int {
        blobStamp++
        if (blobStamp == 0) {
            java.util.Arrays.fill(blobMark, 0)
            blobStamp = 1
        }
        return blobStamp
    }

    /**
     * 单颗星的完整测量，逐行照 PHD2 `Star::Find`（star.cpp:126-477）：
     * 峰值已在外面找到，这里做「环形背景 → 局部阈值 → 圆光圈一次方加权质心 → SNR/HFD/饱和」。
     *
     * 饱和亮星走 [findSaturatedStar]：它的核心可能被 8 位输出削平成一片 255，
     * 原来的环形背景会被平台占满（mean=255、σ=0 → mass=0 → 返回 null），
     * 表现为「画面里明明有很亮的星，自动选星选不到、手动点它提示几乎只有背景噪声」。
     *
     * @param globalBg/globalSigma 整帧背景与噪声（detectCore / measureAt 提供），
     *   只在饱和星的局部背景环不可用时兜底；< 0 表示没有兜底值。
     */
    private fun findStar(
        frame: FrameHub.Frame, luma: IntArray, w: Int, h: Int, peakX: Int, peakY: Int,
        lsbScale: Double = 256.0, binPx: Int = 1, geoScale: Double = 1.0,
        globalBg: Double = -1.0, globalSigma: Double = 1.0,
        globalNbg: Double = 100.0,
    ): Star? {
        if (peakX < 0 || peakY < 0 || peakX >= w || peakY >= h) return null
        val wide = frame.widePixels != null
        val satLevel = saturation.threshold(frame)
        var sourceMax = frame.sourceValue(luma[peakY * w + peakX], peakX, peakY, binPx)
        if (sourceMax >= satLevel) {
            findSaturatedStar(frame, luma, w, h, peakX, peakY, lsbScale, binPx, geoScale,
                globalBg, globalSigma, globalNbg, satLevel)?.let { return it }
            // 饱和测量也失败（例如平台贴边/整片过曝）时继续下面的常规路径，尽量给出结果
        }

        // 光圈半径 A=7、背景环 7–12 都是 PHD2 在它默认采样尺度上的值，按分辨率比例缩放
        val aperture = (APERTURE * geoScale).coerceIn(4.0, 40.0)
        val aperture2 = aperture * aperture

        // ---- 环形背景：star.cpp:248-297（最多 9 轮，第一轮之后剔除 ±2σ 离群点）----
        val bgIn = BG_INNER * geoScale
        val bgOut = (BG_OUTER * geoScale).coerceIn(bgIn + 2.0, 90.0)
        val ring = ringBackground(luma, w, h, peakX, peakY, bgIn, bgOut) ?: return null
        val meanBg = ring.mean
        val sigmaBg = ring.sigma
        val sigma2Bg = ring.sigma2

        // star.cpp:316 阈值 = (unsigned short)(背景均值 + 3σ + 0.5)，按整数阈值比较
        val threshold = (meanBg + 3.0 * sigmaBg + 0.5).toInt().coerceAtMost(65535)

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

                if (raw < threshold) continue
                sourceMax = maxOf(sourceMax, frame.sourceValue(raw, x, y, binPx))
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
        // star.cpp:365：SNR = mass / sqrt(mass/gain + sigma2_bg * n * (1 + 1/nbg))
        // 注意分母第二项是 nbg（背景环像素数），不是 n（光圈内超阈值像素数）
        val nbg = ring.n.coerceAtLeast(1).toDouble()
        val snrDen = massRaw / gain + sigma2Raw * count.toDouble() * (1.0 + 1.0 / nbg)
        var snr = if (snrDen > 0) massRaw / sqrt(snrDen) else 0.0

        // star.cpp:372-377：平滑峰值（整数 /16）都不到阈值，却算出一堆像素超阈值 → 假星
        val smoothedPeak = smoothPeakOf(luma, w, h, peakX, peakY) / 16
        if (smoothedPeak <= threshold && snr >= lowSnr) snr = lowSnr - 0.1

        val px = peakX + cx / mass
        val py = peakY + cy / mass
        if (px < 0.0 || py < 0.0 || px > w - 1 || py > h - 1) return null

        // 合并模式下 hfr 算的是「合并格」为单位的半径，乘回 bin 才是原帧像素口径
        val hfd = 2.0 * hfr(radii, px, py, mass) * binPx

        // RAW8 左移后仍然只有 8 位精度。顶部三个值的贴平判据须与普通 8 位相同。
        val mx = max3[0]
        val d3 = (max3[0] - max3[2]).toLong()
        val flatTop = if (!wide || frame.wideBits == 8) {
            d3 * 191L < mx.toLong()
        } else {
            d3 * 65535L < 32L * mx.toLong()
        }
        val saturated = sourceMax >= satLevel || mx >= satLevel || (saturation.detectFlatTop && flatTop)

        // mass 折算成原始 ADU（×256），和 PHD2 日志里的 Mass 同量纲；minMass=10 也就恢复成
        // star.cpp:379 的原意（10 个原始 ADU，而不是 10 个 8 位 LSB = 2560 原始 ADU）
        return Star(px, py, snr, max3[0], hfd = hfd, mass = massRaw, saturated = saturated,
            sourcePeak = frame.starPeak(sourceMax),
            flatTopSaturation = saturated && sourceMax < satLevel && mx < satLevel)
    }

    /**
     * HFD 门槛的分辨率折算系数：以 640×480（307200 像素）为基准，
     * 按面积的线性比例（sqrt(面积比)）折算 —— 分辨率翻倍，同一颗星的 HFD 像素数也翻倍。
     * 夹在 1.0–6.0，避免奇怪的宽高比把上限放大到没边。
     */
    internal fun hfdRefOf(w: Int, h: Int): Double {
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
        for (v in hist.indices) {
            acc += hist[v]
            if (acc >= target) return v.toDouble()
        }
        return 0.0
    }
}
