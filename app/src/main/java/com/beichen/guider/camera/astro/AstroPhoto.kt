package com.beichen.guider.camera.astro

import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout

/** Buffers belong to the SDK until this call returns. No guide binning, dark subtraction or stretch. */
fun interface AstroPhotoSink {
    fun frame(data: ByteBuffer, width: Int, height: Int, wide: Boolean, bayer: String?)
    fun frame(data: ByteArray, width: Int, height: Int, wide: Boolean, bayer: String?) =
        frame(ByteBuffer.wrap(data), width, height, wide, bayer)
}

internal data class AstroPhoto(
    val bytes: ByteArray, val width: Int, val height: Int, val wide: Boolean, val bayer: String?,
    val receivedMs: Long,
    val format: AstroFormat? = null,
) {
    init {
        require(width > 0 && height > 0 && width.toLong() * height * (if (wide) 2 else 1) == bytes.size.toLong())
    }

    fun sample(index: Int): Int = if (wide) {
        (bytes[index * 2].toInt() and 255) or ((bytes[index * 2 + 1].toInt() and 255) shl 8)
    } else bytes[index].toInt() and 255

    /** Keep the sensor's first row first so the reported Bayer pattern remains valid. */
    fun writeFits(out: OutputStream, model: String, exposureUs: Long, gain: Int, dateObs: String) {
        fun card(name: String, value: String) = (name.padEnd(8) + "= " + value).padEnd(80)
        fun number(name: String, value: Number) = card(name, value.toString().padStart(20))
        fun string(name: String, value: String) = card(name, "'" +
            value.map { if (it in ' '..'~' && it != '\'') it else ' ' }.joinToString("").take(64) + "'")
        val header = buildString {
            append(card("SIMPLE", "T".padStart(20)))
            append(number("BITPIX", if (wide) 16 else 8))
            append(number("NAXIS", 2))
            append(number("NAXIS1", width))
            append(number("NAXIS2", height))
            if (wide) {
                append(number("BZERO", 32768))
                append(number("BSCALE", 1))
            }
            append(string("ROWORDER", "TOP-DOWN"))
            format?.let { f ->
                append(string("PIXFMT", f.output))
                f.bits?.let { append(number("SRCBITS", it)) }
                if (f.wide && f.alignment != WordAlignment.UNKNOWN) append(string("BITALIGN", f.alignment.name))
            }
            if (bayer != null) append(string("BAYERPAT", bayer))
            append(string("INSTRUME", model))
            append(card("EXPTIME", String.format(Locale.US, "%20.6f", exposureUs / 1e6)))
            append(number("GAIN", gain))
            append(string("DATE-OBS", dateObs))
            append("END".padEnd(80))
        }
        out.write(header.padEnd(2880).toByteArray(Charsets.US_ASCII))
        if (!wide) out.write(bytes) else {
            val row = ByteArray(width * 2)
            for (y in 0 until height) {
                var i = y * row.size
                for (x in row.indices step 2) {
                    row[x] = (bytes[i + 1].toInt() xor 128).toByte()
                    row[x + 1] = bytes[i]
                    i += 2
                }
                out.write(row)
            }
        }
        out.write(ByteArray((2880 - bytes.size % 2880) % 2880))
    }
}

/** One frame per request. Discard callbacks while saving or after cancellation, before copying. */
internal class AstroPhotoInbox : AstroPhotoSink {
    private val requested = AtomicBoolean(true)
    private val channel = Channel<AstroPhoto>(1)

    override fun frame(data: ByteBuffer, width: Int, height: Int, wide: Boolean, bayer: String?) {
        if (!requested.compareAndSet(true, false)) return
        val size = width.toLong() * height * (if (wide) 2 else 1)
        if (width <= 0 || height <= 0 || size !in 1..data.remaining().toLong()) {
            fail("主相机返回了不完整的图像")
            return
        }
        val now = System.currentTimeMillis()
        try {
            val pixels = ByteArray(size.toInt())
            data.duplicate().get(pixels)
            channel.trySend(AstroPhoto(pixels, width, height, wide, bayer, now))
        } catch (_: OutOfMemoryError) {
            fail("图像过大，手机内存不足")
        }
    }

    fun requestNext() { requested.set(true) }
    suspend fun next(timeoutMs: Long): AstroPhoto = withTimeout(timeoutMs) { channel.receive() }
    fun fail(reason: String) {
        requested.set(false)
        channel.close(IllegalStateException(reason))
    }
    fun close() { requested.set(false); channel.cancel() }
}

internal fun bayerPattern(code: String?): String? = when (code) {
    "RG" -> "RGGB"
    "GR" -> "GRBG"
    "BG" -> "BGGR"
    "GB" -> "GBRG"
    else -> null
}
