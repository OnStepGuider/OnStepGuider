package com.beichen.guider.camera.astro

/** User policy. Only evaluated before opening the stream, never during a guide pulse. */
enum class DepthMode(val label: String) {
    AUTO("自动"), LOW("8 位"), HIGH("高位深");

    fun requestWide(main: Boolean, supported: Boolean, pixels: Long, exposureUs: Long): Boolean {
        if (!supported || this == LOW) return false
        if (main || this == HIGH) return true
        // Conservative payload budget for guiding on a shared OTG hub, not a USB speed measurement.
        return pixels * 2 <= 24L * exposureUs
    }
}

enum class WordAlignment(val label: String) { LEFT("左对齐"), RIGHT("右对齐"), UNKNOWN("排列未知") }

/** bits is the verified sample format, never the sensor maximum or an inferred ADC setting. */
data class AstroFormat(
    val output: String,
    val wide: Boolean,
    val bits: Int? = if (wide) null else 8,
    val alignment: WordAlignment = WordAlignment.UNKNOWN,
    val hardwareBin: Int = 1,
    val estimate: Int? = null,
    val warning: String? = null,
) {
    init {
        require(if (wide) bits == null || bits in 9..16 else bits == 8)
    }

    val shift get() = when {
        !wide -> 8
        alignment == WordAlignment.RIGHT && bits != null -> 16 - bits
        else -> 0
    }
    // Never let a histogram, cloud or star change correction, dark matching or intensity scale.
    val darkTag get() = "v2_${output}_${bits ?: 0}_${alignment.name}_b$hardwareBin"
    val description get() = buildString {
        append(output)
        when {
            bits != null -> append(" · $bits 位已确认")
            estimate != null -> append(" · 推测 $estimate 位")
            else -> append(" · 有效位深未知")
        }
        if (wide && bits != 16) append(" · ${alignment.label}")
        warning?.let { append(" · $it") }
    }
}

/** One instance per opened camera. The initial three samples are diagnostic only. */
class DepthSession {
    var mode = DepthMode.AUTO
    @Volatile var current = AstroFormat("RAW8", false)
        private set
    private var samples = 0
    private var common = 0
    private var peak = 0
    private var varied = 0

    fun configure(format: AstroFormat) {
        current = format
        samples = 0
        common = 0
        peak = 0
        varied = 0
    }

    fun observe(src: ByteArray, pixels: Int) {
        val f = current
        if (!f.wide || samples >= 3 || pixels < 1 || pixels > src.size / 2) return
        var prev = -1
        val step = (pixels / 4096).coerceAtLeast(1)
        for (p in samples.coerceAtMost(pixels - 1) until pixels step step) {
            val v = src.u16(p)
            if (prev >= 0 && v != prev) varied++
            prev = v
            common = common or v
            peak = maxOf(peak, v)
        }
        if (++samples != 3) return
        val candidate = 16 - Integer.numberOfTrailingZeros(common)
        val bits = f.bits
        val conflict = bits != null && when (f.alignment) {
            WordAlignment.RIGHT -> peak >= (1 shl bits)
            WordAlignment.LEFT -> candidate > bits
            else -> false
        }
        if (conflict) current = f.copy(warning = "样本与格式不符，请检查相机模式")
        else if (bits == null && f.alignment != WordAlignment.RIGHT &&
            peak >= 32768 && varied >= 64 && candidate in setOf(8, 10, 11, 12, 14)) {
            current = f.copy(estimate = candidate)
        }
    }
}

internal fun ByteArray.u16(i: Int) = (this[2 * i].toInt() and 255) or
    ((this[2 * i + 1].toInt() and 255) shl 8)

/** ToupCam RAW format identifiers per toupcam.h. RGB/packed modes are not interchangeable. */
internal fun toupFormat(wide: Boolean, raw: Boolean, readback: IntArray, bin: Int): AstroFormat {
    val output = (if (raw) "RAW" else "Grey") + (if (wide) "16" else "8")
    if (!wide) return AstroFormat(output, false, hardwareBin = bin)
    val pixelBits = when (readback.getOrNull(0)) {
        1 -> 10
        2 -> 12
        3 -> 14
        4 -> 16
        0x0d -> 11
        else -> null
    }
    val rawBits = readback.getOrNull(1)?.takeIf { it in 9..16 }
    val mismatch = pixelBits != null && rawBits != null && rawBits != pixelBits
    val bits = if (mismatch) null else pixelBits ?: rawBits
    // ZERO_PADDING describes raw words. Grey16 is the SDK's processed 16-bit grey scale.
    val alignment = when {
        !raw -> WordAlignment.UNKNOWN
        readback.getOrNull(2) == 0 -> WordAlignment.RIGHT
        readback.getOrNull(2) == 1 -> WordAlignment.LEFT
        else -> WordAlignment.UNKNOWN
    }
    return AstroFormat(output, true, bits, alignment, bin,
        warning = if (mismatch) "SDK 位深读数不一致" else null)
}
