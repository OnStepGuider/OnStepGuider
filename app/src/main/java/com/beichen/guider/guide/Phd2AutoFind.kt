/*
 * Adapted from GuideStar::AutoFind, PHD2 v2.6.14 src/star.cpp.
 * Copyright (c) 2006-2010 Craig Stark. Copyright (c) 2012 Bret McKee.
 * BSD terms and disclaimer in assets/licenses/THIRD_PARTY_PHD2_AUTOFIND.txt.
 */
package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import kotlin.math.abs
import kotlin.math.hypot

/** 只用于建立新锁定。后续曝光仍按原星的参考位置和星群跟踪。 */
internal object Phd2AutoFind {
    fun edgeDistance(frame: FrameHub.Frame, detector: StarDetector, search: Int, extra: Int, trackingBin: Int): Int {
        return maxOf(search.coerceIn(7, 50), detector.trackingMarginPx(frame, trackingBin)) +
            extra.coerceIn(0, maxOf(frame.width, frame.height).coerceAtLeast(0))
    }

    fun clearOfEdge(frame: FrameHub.Frame, x: Double, y: Double, edge: Int) =
        x > edge && x < frame.width - edge && y > edge && y < frame.height - edge

    data class Result(
        val bin: Int, val edge: Int,
        val peakCount: Int = 0, val merged: Int = 0, val crowded: Int = 0, val nearEdge: Int = 0,
        val scores: Map<Star, Double> = emptyMap(), val eligible: List<Star> = emptyList(),
        val lowSnr: Int = 0, val badHfd: Int = 0, val lowContrast: Int = 0,
    ) {
        val stars = scores.keys.toList()
        val primary = eligible.firstOrNull()
        val saturated = stars.count { it.saturated || it.clippedCore }

        /**
         * PHD2 按 PSF 次序逐对检查 25px 间距，再从所选主星开始截取。
         * 已有锁定时沿用确认过的质心，若无法对应到此帧 PSF 峰，只登记原星。
         */
        fun groupFor(primary: Star, limit: Int): List<Star> {
            if (limit <= 1 || primary.saturated || primary.clippedCore) return listOf(primary)
            val group = ArrayList<Star>()
            for (s in stars) {
                if (s.saturated || s.clippedCore) continue
                if (group.none { hypot(it.x - s.x, it.y - s.y) < 25.0 }) group.add(s)
            }
            val index = group.indexOfFirst { it === primary || hypot(it.x - primary.x, it.y - primary.y) < 2.0 }
            if (index < 0) return listOf(primary)
            return listOf(primary) + group.drop(index + 1)
                .filter { hypot(it.x - primary.x, it.y - primary.y) >= 25.0 }.take(limit - 1)
        }
    }

    fun find(
        frame: FrameHub.Frame, detector: StarDetector, searchRegion: Int, extraEdge: Int,
        arcsecPerPixel: Double, detectBin: Int = 1, roi: IntArray? = null,
        onRejected: ((Star, StarDetector.Rejection) -> Unit)? = null,
        checkActive: () -> Unit = {},
    ): Result {
        val w = frame.width
        val h = frame.height
        val search = searchRegion.coerceIn(7, 50)
        val edge = edgeDistance(frame, detector, search, extraEdge, detectBin)
        val bin = when {
            detectBin > 1 -> detectBin.coerceAtMost(4)
            arcsecPerPixel > 0.0 && arcsecPerPixel <= 0.6 -> 2
            else -> 1
        }
        val empty = Result(bin, edge)
        if (w < 32 || h < 32 || w.toLong() * h > Int.MAX_VALUE) return empty
        val bounds = if (roi == null) PsfSearch.Bounds(0, 0, w, h) else {
            if (roi.size < 4 || roi[2] <= 0 || roi[3] <= 0) return empty
            val left = roi[0].coerceIn(0, w)
            val top = roi[1].coerceIn(0, h)
            val right = (roi[0].toLong() + roi[2]).coerceIn(0, w.toLong()).toInt()
            val bottom = (roi[1].toLong() + roi[3]).coerceIn(0, h.toLong()).toInt()
            if (right - left < search || bottom - top < search) return empty
            PsfSearch.Bounds(left, top, right, bottom)
        }
        checkActive()
        val wide = frame.widePixels
        val raw = frame.data
        if (wide == null && raw.size < w * h) return empty
        val pixels = if (wide != null) IntArray(w * h) { wide[it].toInt() and 65535 }
            else IntArray(w * h) { raw[it].toInt() and 255 }
        val peaks = PsfSearch.peaks(pixels, w, h, bounds, bin, checkActive)
        if (peaks.isEmpty()) return empty

        // std::set 以分数为唯一键会吞掉等亮双星。保留不同位置的同分峰，同分才优先靠近中心。
        val ranked = peaks.sortedWith(compareByDescending<PsfSearch.Peak> { it.score }
            .thenBy { hypot(it.x - w / 2.0, it.y - h / 2.0) })
        val distinct = ranked.filterIndexed { i, p ->
            (0 until i).none { j ->
                val dx = p.x - ranked[j].x
                val dy = p.y - ranked[j].y
                dx * dx + dy * dy < 25
            }
        }
        val crowded = BooleanArray(distinct.size)
        for (i in distinct.indices) {
            val bright = distinct[i]
            for (j in i + 1 until distinct.size) {
                val faint = distinct[j]
                if (bright.score >= 5.0 * faint.score) break
                if (abs(bright.x - faint.x) <= search + 5 && abs(bright.y - faint.y) <= search + 5) {
                    crowded[i] = true
                    crowded[j] = true
                }
            }
        }
        fun inside(x: Double, y: Double) = clearOfEdge(frame, x, y, edge) && bounds.contains(x, y)
        val seeds = distinct.filterIndexed { i, p -> !crowded[i] && inside(p.x.toDouble(), p.y.toDouble()) }
        val confused = crowded.count { it }
        var nearEdge = distinct.size - confused - seeds.size
        var lowSnr = 0
        var badHfd = 0
        var lowContrast = 0
        checkActive()
        val measured = detector.measurePeaks(frame, pixels, seeds, search, detectBin.coerceIn(1, 4)) { star, reason ->
            when (reason) {
                StarDetector.Rejection.LOW_SNR -> lowSnr++
                StarDetector.Rejection.SMALL_HFD, StarDetector.Rejection.LARGE_HFD -> badHfd++
                StarDetector.Rejection.LOW_MASS -> Unit
                StarDetector.Rejection.LOW_CONTRAST -> lowContrast++
            }
            onRejected?.invoke(star, reason)
        }
        val scores = linkedMapOf<Star, Double>()
        for ((seed, star) in measured) {
            // 噪声峰的搜索框可能只擦到亮星的星翼。质心已在框外时不能凭星翼重新接纳这颗星。
            if (abs(star.x - seed.x) > search || abs(star.y - seed.y) > search) continue
            if (!inside(star.x, star.y)) {
                nearEdge++
                continue
            }
            // 两个搜索框都可能回到同一强峰，保留排名靠前的一次。
            if (star !in scores) scores[star] = seed.score
        }
        // 保留本项目的原始 ADU 和平顶保护。仅允许放宽首选亮度，禁止第三轮放行饱和或低 SNR。
        val eligible = frame.autoGuideCandidates(scores.keys.toList(), detector.saturation.preferredPercent)
        return Result(bin, edge, peaks.size, ranked.size - distinct.size, confused, nearEdge,
            scores, eligible, lowSnr, badHfd, lowContrast)
    }
}
