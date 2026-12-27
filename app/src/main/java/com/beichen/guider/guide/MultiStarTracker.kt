package com.beichen.guider.guide

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 亮度和星像大小只用来排除明显不一致的候选。缺少测量时仍须依赖位置。 */
internal fun Star.consistentWith(previous: Star): Boolean {
    if (previous.mass > 0 && mass > 0 && mass / previous.mass !in 0.35..2.8) return false
    if (previous.hfd > 0 && hfd > 0 && hfd / previous.hfd !in 0.4..2.5) return false
    return true
}

/**
 * 被跟踪的一颗星（主星 + 副星）。
 * 字段对应 PHD2 guider_multistar.h 里的 `Star m_primaryStar` / `std::vector<GuideStar> m_guideStars`：
 *  - refX/refY 参考点（主星=锁定位置，副星=登记时的位置，可用 RefineOffset 的重置逻辑改）
 *  - offsetFromPrimary 副星相对主星的固定偏移，副星丢失后就用它重新找回（guider_multistar.cpp:810）
 *  - wasLost / missCount / zeroCount 对应源码里的 `wasLost` / `missCount` / `zeroCount`
 */
class GuideStarRef(
    val primary: Boolean,
    var x: Double,
    var y: Double,
    var refX: Double,
    var refY: Double,
    var offsetFromPrimaryX: Double,
    var offsetFromPrimaryY: Double,
    var snr: Double,
    var hfd: Double,
    var mass: Double,
) {
    var wasLost = false
    var missCount = 0
    var zeroCount = 0
    var used = false

    /** 界面上的状态词 */
    fun statusText(): String = when {
        !used && wasLost -> "丢失"
        !used -> "未用"
        else -> "在用"
    }
}

/** 一帧的跟踪结果 */
data class TrackResult(
    val primaryFound: Boolean,
    val offsetX: Double,
    val offsetY: Double,
    val starsUsed: Int,
    val starsTotal: Int,
    val secondariesLost: Int,
    val refined: Boolean,
    /** PHD2 MassChecker 判定质量突变，本帧被丢弃（不出修正、不动参考点） */
    val massRejected: Boolean = false,
    /** 被拒绝那一帧的星点质量 */
    val rejectedMass: Double = 0.0,
    /** 判定时的窗口质量中位数（给日志看） */
    val medianMass: Double = 0.0,
    /** 保留被拒的本帧测量值供诊断，不能把它当作成功回捕或参与修正。 */
    val rejectedStar: Star? = null,
    /** 仍能看到原星，但新出现的满量程平台使质心不可用于修正。 */
    val clippingRejected: Boolean = false,
    /** 已通过星群验证并使用了常规窄窗最近点以外的质心。校准、重建锁定点不走这条路径。 */
    val verifiedSearch: Boolean = false,
)

/**
 * 多星导星（PHD2 GuiderMultiStar 的移植）。
 *
 * 对照的源码：
 *  - 副星找回：`guider_multistar.cpp:807-818`（丢失的用 `m_primaryStar + offsetFromPrimary` 作为期望位置，
 *    没丢的就按上次位置找）
 *  - 热像素剔除：`:876-881`（两个轴都正好 0 位移的，直接删）
 *  - 异常偏移：`:843-864`（偏差 > 2.5σ 记 miss，连续 10 次就把参考点重置到现在）
 *  - 加权合并：`:867-872`（权重 = 副星 SNR / 主星 SNR），`:896-908`（加权平均，只有比单星位移更小才采用）
 *  - 主星大误差进入「稳定期」：`:746-758`（主星距离 > 5σ 时只用副星收集数据、不参与合并）
 */
class MultiStarTracker {

    /** 搜索区域（像素，上下左右各这么多）。PHD2 默认 15，范围 7–50（guider_multistar.cpp:186-188） */
    var searchRegion = 15
        set(v) {
            field = v.coerceIn(7, 50)
        }

    /** 仅导星时按已验证的 UVC 采样倍率设置。默认关闭，不改变窄窗和校准步长。 */
    internal var verifiedSearchRegion: Int = 0
        set(value) { field = value.coerceIn(0, 50) }

    /** 最多用几颗星。PHD2 DEFAULT_MAX_STAR_COUNT = 9（guider_multistar.cpp:189） */
    var maxStars = 9
        set(v) {
            field = v.coerceIn(1, 12)
        }

    /** 多星开关（PHD2 SetMultiStarMode） */
    var multiStar = true

    /** 主星误差超过这个倍数 σ 就进入稳定期（PHD2 DEFAULT_STABILITY_SIGMAX = 5） */
    var stabilitySigmaX = 5.0

    /** 质量突变检测（PHD2 guider_multistar.cpp:963-990 的 MassChecker）；阈值是比例，默认 0.5 = ±50% */
    var massCheckEnabled = true
    var massThreshold = 0.5
    var exposureMs = 2000
    var autoExposure = false

    private val massChecker = MassChecker()
    private var registeredClipped = false
    private var lastAccepted: Star? = null
    private var lastAcceptedExposureMs = 0
    private var registeredWidth = 0
    private var registeredHeight = 0

    val stars = ArrayList<GuideStarRef>()

    var starsUsed = 1
        private set

    var lastStarsUsed = 1
        private set

    private var stabilizing = false
    private val distStats = MovingStats(30)

    val primary: GuideStarRef? get() = stars.firstOrNull()
    /** 仅保存本帧实际接受的主星，丢星时不能把邻近副星读数显示为主星。 */
    internal var primaryMeasurement: Star? = null
        private set

    /** 抖动只平移参考坐标，真实质心及副星相对主星的搜索位置不变。 */
    internal fun shiftReferences(move: DitherMove): DoubleArray {
        val p = checkNotNull(primary)
        for (star in stars) {
            star.refX += move.dx
            star.refY += move.dy
        }
        distStats.clear()
        stabilizing = false
        return doubleArrayOf(p.refX, p.refY)
    }

    fun clear() {
        stars.clear()
        registeredClipped = false
        primaryMeasurement = null
        lastAccepted = null
        starsUsed = 0
        lastStarsUsed = 0
        stabilizing = false
        distStats.clear()
        massChecker.reset()
    }

    /** 手动锁定和原星回捕沿用按位置登记的流程。 */
    fun register(all: List<Star>, lockX: Double, lockY: Double, frameW: Int, frameH: Int): Star? =
        register(all, lockX, lockY, frameW, frameH, psfRanked = false)

    /** 仅接收 AutoFind 筛过的星群，防止再次按 SNR 重排或把混淆星重新引入。 */
    internal fun registerAuto(group: List<Star>, frameW: Int, frameH: Int): Star? {
        val p = group.firstOrNull() ?: return null
        if (p.saturated || p.clippedCore) return null
        return register(group, p.x, p.y, frameW, frameH, psfRanked = true)
    }

    private fun register(
        all: List<Star>, lockX: Double, lockY: Double, frameW: Int, frameH: Int, psfRanked: Boolean,
    ): Star? {
        clear()
        if (all.isEmpty()) return null

        val p = all.minByOrNull { hypot(it.x - lockX, it.y - lockY) } ?: return null
        primaryMeasurement = p
        lastAccepted = p
        lastAcceptedExposureMs = exposureMs
        registeredWidth = frameW
        registeredHeight = frameH
        // 保留用户手动指定过曝星并以它建锁的行为。首次恢复正常后也启用保护。
        registeredClipped = p.clippedCore
        stars.add(
            GuideStarRef(
                primary = true,
                x = p.x, y = p.y,
                refX = lockX, refY = lockY,
                offsetFromPrimaryX = 0.0, offsetFromPrimaryY = 0.0,
                snr = p.snr, hfd = p.hfd, mass = p.mass,
            )
        )
        starsUsed = 1
        lastStarsUsed = 1

        if (multiStar && maxStars > 1) {
            val maxSep = min(frameW, frameH) * 0.45
            val available = all.filter { it !== p && !it.saturated && !it.clippedCore }
            val cands = if (psfRanked) available else available
                .filter {
                    val d = hypot(it.x - p.x, it.y - p.y)
                    d >= 20.0 && d <= maxSep
                }
                .sortedByDescending { it.snr }
            for (c in cands) {
                if (stars.size >= maxStars) break
                stars.add(
                    GuideStarRef(
                        primary = false,
                        x = c.x, y = c.y,
                        refX = c.x, refY = c.y,
                        offsetFromPrimaryX = c.x - p.x,
                        offsetFromPrimaryY = c.y - p.y,
                        snr = c.snr, hfd = c.hfd, mass = c.mass,
                    )
                )
            }
            lastStarsUsed = stars.size
        }
        return p
    }

    /**
     * 更新一帧。找不到主星就返回 `primaryFound = false`，调用方按 PHD2 的丢星流程处理
     * （guided 时不死等：继续循环、发零位移、报警；锁定阶段则回到未选星）。
     */
    fun track(all: List<Star>): TrackResult {
        primaryMeasurement = null
        val p = stars.firstOrNull() ?: return TrackResult(false, 0.0, 0.0, 0, 0, 0, false)
        p.used = false

        val narrow = nearest(all, p.x, p.y, searchRegion.toDouble())
        val verify = verifiedSearchRegion > searchRegion && multiStar && maxStars >= 3 && stars.size >= 3
        val found = if (verify) verifiedCandidate(all, p, narrow) else narrow
        val verifiedSearch = found != null && found !== narrow
        // 丢星后即使窄窗命中也要验证星群，防止整场平移把副星送到旧主星附近。
        // 只在恢复时检查，连续跟踪中的轻微过曝和正常帧处理保持原行为。
        val rejectRecovery = p.wasLost && found != null && (
            found.saturated || found.clippedCore || (multiStar && stars.size >= 3 && !matchesField(found, all))
        )
        if (found == null || rejectRecovery) {
            val rejected = found ?: narrow ?: if (verify) nearest(all, p.x, p.y, verifiedSearchRegion.toDouble()) else null
            return lost(rejected)
        }

        // 新出现的削顶会改变双星的相对权重。保留最近可靠位置，不让异常值进入亮度历史。
        if (found.clippedCore && !registeredClipped) {
            for (s in stars) s.used = false
            starsUsed = 0
            return TrackResult(true, 0.0, 0.0, 0, stars.size, 0, false,
                rejectedStar = found, clippingRejected = true)
        }
        if (!found.clippedCore) registeredClipped = false

        // PHD2 MassChecker（guider_multistar.cpp:963-990）：先拿本帧质量跟最近 45s 的中位数/高低水位比。
        // 云、露水、遮挡造成质量突变时，PHD2 把这一帧当丢帧（STAR_MASSCHANGE）丢弃：
        // 不更新参考点、不出修正，只把这次质量记进窗口等中位数恢复。
        if (massCheckEnabled) {
            massChecker.setExposure(exposureMs, autoExposure)
            val nowMs = System.currentTimeMillis()
            val limits = DoubleArray(4)
            if (massChecker.checkMass(found.mass, massThreshold, limits, nowMs)) {
                massChecker.append(found.mass, nowMs)
                for (s in stars) s.used = false
                return TrackResult(
                    primaryFound = true,
                    offsetX = 0.0,
                    offsetY = 0.0,
                    starsUsed = 0,
                    starsTotal = stars.size,
                    secondariesLost = 0,
                    refined = false,
                    massRejected = true,
                    rejectedMass = found.mass,
                    medianMass = limits[1],
                    rejectedStar = found,
                )
            }
            massChecker.append(found.mass, nowMs)
        }

        primaryMeasurement = found
        lastAccepted = found
        lastAcceptedExposureMs = exposureMs
        p.wasLost = false
        p.x = found.x
        p.y = found.y
        p.snr = found.snr
        p.hfd = found.hfd
        p.mass = found.mass
        p.used = true

        var sumX = p.x - p.refX
        var sumY = p.y - p.refY
        val origX = sumX
        val origY = sumY
        var starsUsedNow = 1
        var secondariesLost = 0
        var refined = false

        if (multiStar && stars.size > 1) {
            val primaryDistance = hypot(sumX, sumY)
            distStats.add(primaryDistance)
            var primarySigma = 0.0
            if (distStats.count > 5) {
                primarySigma = distStats.sigma()
                if (!stabilizing && primaryDistance > stabilitySigmaX * primarySigma) {
                    stabilizing = true
                } else if (stabilizing && primaryDistance <= 2 * primarySigma) {
                    stabilizing = false
                }
            }

            // 大平移后按原副星坐标搜可能把主星自己或邻星混入加权。稳定期跳过加权时
            // 也要更新查找中心，避免下一帧 ROI 仍围绕旧位置。质量检查前不改动参考。
            val translated = if (verifiedSearch) HashSet<Star>() else null
            if (translated != null && (stabilizing || primaryDistance == 0.0)) {
                for (s in stars) if (!s.primary) {
                    s.used = false
                    val f = matchSecondary(found, s, all)?.takeIf { translated.add(it) }
                    s.wasLost = f == null
                    if (f == null) secondariesLost++ else {
                        s.x = f.x
                        s.y = f.y
                    }
                }
            }
            if (!stabilizing && (sumX != 0.0 || sumY != 0.0)) {
                var sumWeights = 1.0

                var i = 1
                while (i < stars.size) {
                    if (starsUsedNow >= maxStars || stars.size == 1) break
                    val s = stars[i]
                    s.used = false

                    // 丢失的副星按「主星 + 原始偏移」去找，没丢的按上次位置找（:807-818）
                    val ex = if (s.wasLost) p.x + s.offsetFromPrimaryX else s.x
                    val ey = if (s.wasLost) p.y + s.offsetFromPrimaryY else s.y
                    val f = if (translated != null) matchSecondary(found, s, all)?.takeIf { translated.add(it) }
                        else nearest(all, ex, ey, searchRegion.toDouble())

                    if (f == null || (s.wasLost && f.saturated)) {
                        s.wasLost = true
                        s.snr = 0.0
                        s.hfd = 0.0
                        s.mass = 0.0
                        secondariesLost++
                        i++
                        continue
                    }

                    s.x = f.x
                    s.y = f.y
                    s.snr = f.snr
                    s.hfd = f.hfd
                    s.mass = f.mass

                    val dX = s.x - s.refX
                    val dY = s.y - s.refY

                    s.wasLost = false
                    starsUsedNow++
                    s.used = true

                    if (dX != 0.0 || dY != 0.0) {
                        // 怀疑是热像素：某一轴连续 5 次正好 0 → 删掉（:829-841）
                        if (dX == 0.0 || dY == 0.0) {
                            s.zeroCount++
                            if (s.zeroCount >= 5) {
                                stars.removeAt(i)
                                continue
                            }
                        } else if (s.zeroCount > 0) {
                            s.zeroCount--
                        }

                        // 离谱的位移当「miss」，连续 10 次就把参考点挪到当前位置（:843-860）
                        val secondaryDistance = hypot(dX, dY)
                        if (primarySigma > 0 && secondaryDistance > 2.5 * primarySigma) {
                            if (++s.missCount > 10) {
                                s.refX = s.x
                                s.refY = s.y
                                s.missCount = 0
                            }
                            i++
                            continue
                        } else if (s.missCount > 0) {
                            s.missCount--
                        }

                        // 权重 = 副星 SNR / 主星 SNR（:867-872）
                        val wt = if (p.snr > 0.1) s.snr / p.snr else 0.0
                        sumX += wt * dX
                        sumY += wt * dY
                        sumWeights += wt
                        refined = true
                    } else {
                        // 两个轴都正好 0，几乎肯定是热像素，删（:876-881）
                        stars.removeAt(i)
                        continue
                    }
                    i++
                }

                if (refined && sumWeights > 1.0) {
                    val avgX = sumX / sumWeights
                    val avgY = sumY / sumWeights
                    // 只有平均值比单星位移更小才采用（:900）；
                    // 不采用就退回主星位移本身（PHD2 这时不动 origOffset，而不是用加权和）
                    if (hypot(avgX, avgY) < primaryDistance) {
                        sumX = avgX
                        sumY = avgY
                    } else {
                        sumX = origX
                        sumY = origY
                        refined = false
                    }
                } else {
                    sumX = origX
                    sumY = origY
                }
            }
        }

        starsUsed = starsUsedNow
        lastStarsUsed = max(lastStarsUsed, starsUsedNow)

        return TrackResult(
            primaryFound = true,
            offsetX = sumX,
            offsetY = sumY,
            starsUsed = starsUsedNow,
            starsTotal = stars.size,
            secondariesLost = secondariesLost,
            refined = refined,
            verifiedSearch = verifiedSearch,
        )
    }

    /**
     * 窄窗和扩展窗必须一起判定：整场平移时，一颗原副星可能正好占住旧主星位置。
     * 两套星群都能成立就保留原参考等待，不凭距离猜。云层暂时遮住副星、没有冲突
     * 证据时仍走通常的窄窗跟踪，包括原有的过曝保护和质量突变检查。
     */
    private fun verifiedCandidate(all: List<Star>, p: GuideStarRef, narrow: Star?): Star? {
        val radius = verifiedSearchRegion.toDouble()
        var match: Star? = null
        for (candidate in all) {
            if (hypot(candidate.x - p.x, candidate.y - p.y) >= radius || !matchesField(candidate, all)) continue
            if (match != null) return null
            match = candidate
        }
        if (match == null) {
            if (narrow == null || p.wasLost) return null
            // 主星本身可能没检出。若窄窗命中的是随星群一起平移的某颗副星，拒绝替代。
            if (all.size >= 2) for (i in 1 until stars.size) {
                val ref = stars[i]
                val x = narrow.x - ref.offsetFromPrimaryX
                val y = narrow.y - ref.offsetFromPrimaryY
                if (matchesField(narrow.copy(x = x, y = y), all)) return null
            }
            return narrow
        }
        if (match === narrow) return narrow
        val previous = previousAtExposure() ?: return null
        if (match.saturated || match.clippedCore || !(match.mass > 0 && match.hfd > 0 &&
                previous.mass > 0 && previous.hfd > 0) || !match.consistentWith(previous)) return null
        return match
    }

    private fun lost(rejected: Star?): TrackResult {
        primaryMeasurement = null
        primary?.apply {
            wasLost = true
            snr = 0.0
            hfd = 0.0
            mass = 0.0
        }
        for (s in stars) s.used = false
        starsUsed = 0
        return TrackResult(false, 0.0, 0.0, 0, stars.size, 0, false, rejectedStar = rejected)
    }

    /**
     * 断流后不能假设旧质心附近的星就是主星。只用原参考验证，失败时不更新亮度基准。
     * 有星群才允许扩大搜索；稀疏视场只接受窄窗内唯一匹配，若有一颗副星也必须对得上。
     * 成功帧只重建参考，不产生位移测量。
     */
    internal fun recoverAfterInterruption(all: List<Star>, wide: Boolean): TrackResult {
        val radius = if (wide && multiStar && stars.size >= 3) 120.0 else searchRegion.toDouble()
        if (reacquire(all, radius, interrupted = true) != null)
            return TrackResult(true, 0.0, 0.0, 0, stars.size, 0, false)
        return lost(primary?.let { nearest(all, it.x, it.y, radius) })
    }

    /**
     * 丢星后的重新捕获（PHD2 在 STATE_SELECTED 之后靠 Star::Find + searchRegion 找，找不到就一直 Lost；
     * 手机端给一个更宽的回捕窗口，避免被迫重来）。
     */
    fun reacquire(all: List<Star>, radiusPx: Double): Star? = reacquire(all, radiusPx, interrupted = false)

    private fun reacquire(all: List<Star>, radiusPx: Double, interrupted: Boolean): Star? {
        val p = stars.firstOrNull() ?: return null
        // 扩大搜索后，仍停在原位的副星往往离丢失点最近。不能自动把它当成回来的主星。
        val candidates = all.filterNot { candidate ->
            stars.any { !it.primary && hypot(candidate.x - it.x, candidate.y - it.y) < searchRegion }
        }
        // 先找最近的星，再核对饱和状态，避免跳到更远的另一颗星。
        val closest = nearest(candidates, p.x, p.y, radiusPx) ?: return null
        if (closest.saturated || closest.clippedCore) return null
        // 丢星期间自动延长曝光时，按相同曝光量比较积分亮度。
        val previous = previousAtExposure() ?: return null
        val found = if (interrupted || (multiStar && stars.size >= 3)) {
            // 无法唯一解释原星群时，继续等，保留旧锁定点。
            candidates.singleOrNull { candidate ->
                !candidate.saturated && !candidate.clippedCore && candidate.consistentWith(previous) &&
                    hypot(candidate.x - p.x, candidate.y - p.y) < radiusPx &&
                    (stars.size == 1 || matchesField(candidate, all))
            } ?: return null
        } else {
            if (!closest.consistentWith(previous)) return null
            val distance = hypot(closest.x - p.x, closest.y - p.y)
            if (candidates.any { it !== closest && !it.saturated && it.consistentWith(previous) &&
                    hypot(it.x - p.x, it.y - p.y) < min(radiusPx, distance + 1.0) }) return null
            closest
        }

        // 这里会改变锁定点，主副星、亮度基准和稳定统计必须来自同一帧。
        return register(all, found.x, found.y, registeredWidth, registeredHeight)
    }

    private fun previousAtExposure(): Star? {
        val last = lastAccepted ?: return null
        return if (autoExposure && lastAcceptedExposureMs > 0 && exposureMs > 0 && exposureMs != lastAcceptedExposureMs)
            last.copy(mass = last.mass * exposureMs / lastAcceptedExposureMs) else last
    }

    private fun matchSecondary(candidate: Star, ref: GuideStarRef, all: List<Star>): Star? {
        val x = candidate.x + ref.offsetFromPrimaryX
        val y = candidate.y + ref.offsetFromPrimaryY
        return all.singleOrNull {
            val dx = it.x - x
            val dy = it.y - y
            dx * dx + dy * dy <= 9.0 && !it.saturated && !it.clippedCore
        }
    }

    /** 用 PHD2 的副星相对偏移反验主星候选。至少两颗、且超过半数的副星应符合相同平移。 */
    private fun matchesField(candidate: Star, all: List<Star>): Boolean {
        val matched = HashSet<Star>()
        for (i in 1 until stars.size) {
            // 允许 3 px 的星心抖动。窗口内出现双星或相邻窗口复用同一颗星时，不能重复计票。
            val star = matchSecondary(candidate, stars[i], all) ?: continue
            matched.add(star)
            if (matched.size * 2 > stars.size - 1) return true
        }
        return false
    }

    /** 只清副星（PHD2 ClearSecondaryStars） */
    fun clearSecondaries() {
        while (stars.size > 1) stars.removeAt(stars.size - 1)
        lastStarsUsed = 1
    }

    private fun nearest(list: List<Star>, x: Double, y: Double, radius: Double): Star? {
        var best: Star? = null
        var bestD = radius
        for (s in list) {
            val d = hypot(s.x - x, s.y - y)
            if (d < bestD) {
                bestD = d
                best = s
            }
        }
        return best
    }
}

/**
 * 星点质量突变检测（PHD2 guider_multistar.cpp:52-176 的 MassChecker 移植）。
 * 只看最近 45s（PHD2 时间窗 22500ms × 2）的样本：
 *   - 低于历史低水位 ×(1−容差)、高于高水位 ×(1+容差)、或高于中位数 ×(1+2×容差) 都拒绝；
 *   - 低水位每帧向中位数漂 5%，云散后能慢慢恢复；样本不足 5 个不判定。
 */
private class MassChecker {
    private val times = ArrayDeque<Long>()
    private val masses = ArrayDeque<Double>()
    private var highMass = 0.0
    private var lowMass = 9e99
    private var exposure = 0
    private var autoExposure = false

    fun reset() {
        times.clear()
        masses.clear()
        highMass = 0.0
        lowMass = 9e99
    }

    fun setExposure(ms: Int, auto: Boolean) {
        if (auto != autoExposure) {
            autoExposure = auto
            exposure = ms
            reset()
        } else if (ms != exposure) {
            exposure = ms
            if (!autoExposure) reset()
        }
    }

    private fun adjusted(mass: Double): Double =
        if (autoExposure && exposure > 0) mass / exposure else mass

    private fun prune(nowMs: Long) {
        val oldest = nowMs - TIME_WINDOW_MS
        while (times.isNotEmpty() && times.first() < oldest) {
            times.removeFirst()
            masses.removeFirst()
        }
    }

    fun append(mass: Double, nowMs: Long) {
        prune(nowMs)
        times.addLast(nowMs)
        masses.addLast(adjusted(mass))
        while (times.size > MAX_SAMPLES) {
            times.removeFirst()
            masses.removeFirst()
        }
    }

    fun checkMass(mass: Double, threshold: Double, limits: DoubleArray, nowMs: Long): Boolean {
        prune(nowMs)
        if (masses.size < 5) return false
        val sorted = ArrayList(masses).apply { sort() }
        val median = sorted[sorted.size / 2]      // PHD2 nth_element(mid)：偶数个取上中位数
        if (median > highMass) highMass = median
        if (median < lowMass) lowMass = median
        // 低水位向中位数慢漂：间歇云层把中位数拉低后还能恢复上去
        lowMass += 0.05 * (median - lowMass)
        limits[0] = lowMass * (1.0 - threshold)
        limits[1] = median
        limits[2] = highMass * (1.0 + threshold)
        limits[3] = median * (1.0 + 2.0 * threshold)
        val v = adjusted(mass)
        val rejected = v < limits[0] || v > limits[2] || v > limits[3]
        // PHD2 MassChecker::CheckMass 对外报告的限值与本次测得的亮度保持同一单位。
        if (rejected && autoExposure && exposure > 0) {
            for (i in 0..3) limits[i] = limits[i] * exposure
        }
        return rejected
    }

    private companion object {
        const val TIME_WINDOW_MS = 45_000L
        const val MAX_SAMPLES = 512
    }
}

/** 一个窗口内的均值/标准差（PHD2 DescriptiveStats 的简化版） */
private class MovingStats(private val maxCount: Int) {
    private val values = ArrayList<Double>()
    val count: Int get() = values.size

    fun add(v: Double) {
        if (values.size >= maxCount) values.removeAt(0)
        values.add(v)
    }

    fun clear() = values.clear()

    fun sigma(): Double {
        if (values.size < 2) return 0.0
        val mean = values.sum() / values.size
        var acc = 0.0
        for (v in values) acc += (v - mean) * (v - mean)
        return sqrt(acc / (values.size - 1))
    }
}
