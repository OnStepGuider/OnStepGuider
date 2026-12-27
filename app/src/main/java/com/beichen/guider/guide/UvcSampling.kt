package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/** One attachment and optical setup. A mode describes the actual stream, never the requested size. */
internal data class UvcMode(val source: String, val width: Int, val height: Int) {
    fun accepts(f: FrameHub.Frame) = f.uvcSamples > 0 && f.darkSource == source &&
        f.width == width && f.height == height && width > 0 && height > 0 &&
        f.data.size.toLong() == width.toLong() * height

    // Existing optical fingerprints store 0×0 for auto mode. Bind the actual negotiated stream too.
    val calibrationKey get() = "uvc:${width}x${height}:$source"

    fun acceptsCalibration(record: String): Boolean {
        val saved = record.substringAfterLast(',', "")
        if (saved.startsWith("uvc:")) return saved == calibrationKey
        val fields = record.substringBefore(',').split('|')
        return fields.getOrNull(4)?.toIntOrNull() == width && fields.getOrNull(5)?.toIntOrNull() == height
    }
}

internal data class UvcScale(
    val arcsecPerPixel: Double,
    val density: Double,
    val matched: Boolean,
    val anchored: Boolean,
) {
    /** Only a verified group of stars may use this additional search area. */
    fun searchLimit(base: Int) = if (matched) (base * density).roundToInt().coerceIn(base, 50) else base
}

/** Stars measure relative sampling, not absolute sky angles. Use a known scale if one was supplied.
 * Otherwise estimate native sampling at the finest verified mode, allowing crops to have equal pitch.
 */
internal class UvcScaleTable {
    private val factors = mutableMapOf<UvcMode, Double>()
    private var anchor: Pair<UvcMode, Double>? = null

    fun anchor(mode: UvcMode, arcsecPerPixel: Double?) {
        require(arcsecPerPixel == null || arcsecPerPixel in 0.01..600.0)
        anchor = arcsecPerPixel?.let { mode to it }
    }

    fun link(old: UvcMode, new: UvcMode, first: Double, second: Double): Boolean {
        if (old == new || old.source != new.source || first !in 0.2..5.0 || second !in 0.2..5.0 ||
            abs(first / second - 1.0) > 0.015) return false
        val raw = (first + second) / 2
        val ratio = if (abs(raw - 1.0) < 0.015) 1.0 else raw
        val a = factors[old]
        val b = factors[new]
        // A closed loop validates the previous measurement. Do not accumulate round-trip error.
        if (a != null && b != null) return abs(b / a / ratio - 1.0) <= 0.025
        if (a == null && b == null) factors.clear()
        val from = a ?: b?.div(ratio) ?: 1.0
        factors[old] = from
        factors[new] = b ?: (from * ratio)
        return true
    }

    fun scale(mode: UvcMode, nominal: Double): UvcScale {
        val current = factors[mode]
        val absolute = anchor?.let { (ref, scale) ->
            when {
                ref == mode -> scale
                current != null -> factors[ref]?.let { scale * it / current }
                else -> null
            }
        }
        val density = if (current != null) current / factors.values.min() else 1.0
        val estimated = if (current != null) nominal * factors.values.max() / current else nominal
        return UvcScale(absolute ?: estimated, density, current != null, absolute != null)
    }
}

/** Only runs on a real mode transition. No detector, image buffer or tracker is shared with guiding. */
internal class UvcSampling(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val notify: (String) -> Unit,
    private val latest: () -> FrameHub.Frame? = { FrameHub.latestUvcForSampling() },
) {
    private data class Optics(val focal: Double, val pixel: Double, val bin: Int)
    private fun optics() = Optics(prefs.focalMm, prefs.pixelUm, prefs.binning)
    private data class Before(val frame: FrameHub.Frame, val mode: UvcMode, val time: Long)

    private var camera: String? = null
    private var setup: Optics? = null
    private var table = UvcScaleTable()
    private var before: Before? = null
    private var expiry: Job? = null
    private var generation = 0L
    private var measurement: Job? = null
    @Volatile var current: UvcMode? = null
        private set

    @Synchronized
    fun clear() {
        generation++
        expiry?.cancel()
        expiry = null
        measurement?.cancel()
        measurement = null
        before = null
        current = null
        camera = null
        setup = null
        table = UvcScaleTable()
    }

    @Synchronized
    fun scale(): UvcScale? {
        val mode = current ?: return null
        if (setup != optics()) return null
        return table.scale(mode, prefs.pixelScale)
    }

    @Synchronized
    fun setAnchor(expected: UvcMode, scale: Double?): Boolean {
        if (current != expected || measurement?.isActive == true) return false
        refreshOptics()
        table.anchor(expected, scale)
        return true
    }

    private fun refreshOptics() {
        val next = optics()
        if (setup == next) return
        before = null
        table = UvcScaleTable()
        setup = next
    }

    @Synchronized
    fun beforeChange(frame: FrameHub.Frame?, attachment: String) {
        generation++
        measurement?.cancel()
        measurement = null
        val unchanged = setup == optics()
        refreshOptics()
        val old = current
        before = if (unchanged && old != null && frame != null && camera == attachment &&
            frame.data.size <= 4_194_304 && old.accepts(frame))
            Before(frame, old, System.nanoTime()) else null
        // A failed re-open may never deliver a new frame. Don't retain a full old image indefinitely.
        expiry?.cancel()
        val serial = generation
        expiry = if (before == null) null else scope.launch(Dispatchers.Default) {
            delay(12_000)
            synchronized(this@UvcSampling) { if (generation == serial) before = null }
        }
    }

    @Synchronized
    fun ready(attachment: String, source: String, width: Int, height: Int) {
        if (camera != attachment || current?.source != source) clear()
        camera = attachment
        refreshOptics()
        val mode = UvcMode(source, width, height)
        val previous = before
        before = null
        expiry?.cancel()
        expiry = null
        generation++
        val serial = generation
        measurement?.cancel()
        measurement = null
        current = mode
        if (previous == null || previous.mode == mode ||
            System.nanoTime() - previous.time > 12_000_000_000L) return
        measurement = scope.launch(Dispatchers.Default) {
            val matches = try {
                withTimeoutOrNull(5_000L) { measure(previous, mode) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: RuntimeException) {
                GuideDiagnostics.emit("uvc_sampling") { "error=${failure.javaClass.simpleName}" }
                null
            }
            val result = synchronized(this@UvcSampling) {
                if (generation != serial || setup != optics()) return@launch
                if (matches != null && table.link(previous.mode, mode, matches.first.ratio, matches.second.ratio))
                    table.scale(mode, prefs.pixelScale) else null
            }
            GuideDiagnostics.emit("uvc_sampling") {
                "from=${previous.mode.width}x${previous.mode.height}\tto=${width}x$height" +
                    "\taccepted=${result != null}\tratio=${matches?.first?.ratio}\tinliers=${matches?.first?.inliers}" +
                    "\tresidualPx=${matches?.first?.residualPx}\tscale=${result?.arcsecPerPixel}\tanchored=${result?.anchored}"
            }
            if (result == null) notify("星场倍率未确认，保留当前档的比例和搜索设置")
            else notify("星场间距变为 %.2f 倍，%s %.2f″/px".format(
                matches!!.first.ratio, if (result.anchored) "换算" else "估算", result.arcsecPerPixel))
        }
    }

    suspend fun awaitMeasurement() {
        synchronized(this) { measurement }?.join()
    }

    private suspend fun measure(old: Before, mode: UvcMode): Pair<UvcFieldMatcher.Match, UvcFieldMatcher.Match>? {
        // Bound scratch arrays, including malformed or unusually large negotiated video modes.
        if (maxOf(old.mode.width.toLong() * old.mode.height, mode.width.toLong() * mode.height) > 4_194_304L)
            return null
        val detector = StarDetector().apply {
            minHfd = prefs.minStarHfd
            maxHfd = prefs.maxStarHfd
            minSnr = prefs.minStarSnr
            saturation = prefs.starSaturation
        }
        val bin = prefs.detectBin
        val reference = detector.detect(old.frame, 32, bin = bin)
        if (reference.size < 4) return null
        var first: UvcFieldMatcher.Match? = null
        var seq = old.frame.seq
        var attempts = 0
        while (attempts < 4) {
            delay(50)
            val fresh = latest() ?: continue
            if (fresh.seq <= seq || !mode.accepts(fresh)) continue
            seq = fresh.seq
            attempts++
            val stars = detector.detect(fresh, 32, bin = bin)
            currentCoroutineContext().ensureActive()
            val match = UvcFieldMatcher.match(reference, stars) ?: continue
            if (first != null) return first to match
            first = match
        }
        return null
    }
}
