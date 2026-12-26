package com.beichen.guider.camera

import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Settings when the user armed the recorder. Defaults follow the App's Prefs. */
internal data class GuideDetectionSettings(
    val bin: Int = 1,
    val minSnr: Double = 6.0,
    val minHfd: Double = 1.5,
    val maxHfd: Double = 10.0,
    val saturation: Int = 0,
    val preferred: Int = 90,
    val flatTop: Boolean = true,
)

/**
 * Only an explicit request retains pixels. Raw means FrameHub luminance BEFORE dark subtraction
 * and spatial filtering, AFTER decoding, hardware binning and any UVC averaging. Never SDK Bayer.
 * No I/O, compression, frame queues or waits on an exporter in the camera path.
 */
internal class GuideFrameRecorder {
    companion object {
        const val MAX_FRAMES = 5
        const val MAX_BYTES = 24L * 1024 * 1024
    }

    private val frames = mutableListOf<CapturedGuideFrame>()
    private val copying = AtomicBoolean()
    @Volatile var pending = 0
        private set
    @Volatile var bytes = 0L
        private set
    @Volatile var issue: String? = null
        private set
    @Volatile var activeRequest: Request? = null
        private set

    @Synchronized fun request(count: Int, settings: GuideDetectionSettings = GuideDetectionSettings()) {
        cancel()
        issue = null
        if (count <= 0) return
        if (!FrameHub.canCapture(this)) {
            issue = "当前相机还没有新帧，请在画面恢复后重新抓取"
            return
        }
        if (frames.size >= MAX_FRAMES || bytes >= MAX_BYTES) {
            issue = "已达到抓帧上限，请先导出并清空"
            return
        }
        pending = minOf(count, MAX_FRAMES - frames.size)
        activeRequest = Request(settings)
    }

    @Synchronized fun snapshot(): List<CapturedGuideFrame> = frames.toList()

    @Synchronized fun cancel() {
        activeRequest = null
        pending = 0
    }

    @Synchronized fun clear() {
        cancel()
        frames.clear()
        bytes = 0L
        issue = null
    }

    /** A reset, cancellation or replacement between publication and copying invalidates this ticket. */
    inner class Request(private val settings: GuideDetectionSettings) {
        fun capture(raw: FrameHub.Frame, input: FrameHub.Frame, seq: Long) {
            if (activeRequest !== this || !copying.compareAndSet(false, true)) return
            try {
                val frame = CapturedGuideFrame.copy(raw, input, seq, MAX_BYTES - bytes, settings)
                synchronized(this@GuideFrameRecorder) {
                    if (activeRequest !== this) return
                    frames.add(frame)
                    bytes += frame.bytes
                    if (--pending == 0) cancel()
                }
            } catch (error: IllegalArgumentException) {
                fail(error.message ?: "帧数据无效")
            } catch (_: OutOfMemoryError) {
                fail("内存不足，已停止抓帧")
            } finally {
                copying.set(false)
            }
        }

        private fun fail(message: String) = synchronized(this@GuideFrameRecorder) {
            if (activeRequest === this) {
                issue = message
                cancel()
            }
        }
    }
}

/** Immutable, self-contained snapshot. Never keep camera buffers, USB details or darkSource. */
internal class CapturedGuideFrame private constructor(
    val seq: Long,
    private val timestampMs: Long,
    private val width: Int,
    private val height: Int,
    private val wideBits: Int,
    private val uvcSamples: Int,
    private val lsbScale: Double,
    private val inputIndex: Int,
    private val peakIndex: Int,
    private val settings: GuideDetectionSettings,
    private val planes: List<ByteArray>,
) {
    val bytes = planes.sumOf { it.size.toLong() }

    companion object {
        const val MAGIC = 0x4f474631 // OGF1
        const val HEADER_BYTES = 89L

        fun copy(
            raw: FrameHub.Frame, input: FrameHub.Frame, seq: Long, budget: Long, settings: GuideDetectionSettings,
        ): CapturedGuideFrame {
            val pixels = input.width.toLong() * input.height
            val wide = input.wide != null
            require(input.width > 0 && input.height > 0 && raw.width == input.width &&
                raw.height == input.height && (raw.wide != null) == wide &&
                input.lsbScale.isFinite() && input.lsbScale > 0) { "帧数据无效" }
            val bits = if (wide) input.wideBits.takeIf { it in 8..16 } ?: 16 else 0
            // Deduplicate by array identity. Commonly the peak plane is the uncorrected input,
            // but a camera that bins before publishing may have its own pre-bin maxima.
            val original = raw.wide ?: raw.data
            val corrected = input.wide ?: input.data
            val peaks = if (wide) input.sourceWide else input.sourceLuma
            val sources = listOfNotNull(original, corrected, peaks).distinct()
            require(pixels <= budget / sources.size / (if (wide) 2 else 1)) {
                "本帧无法放入剩余的 24 MiB 抓帧缓存，请清空或降低分辨率"
            }
            val n = pixels.toInt()
            val planes = sources.map { source ->
                when (source) {
                    is ByteArray -> {
                        require(source.size >= n) { "亮度数据不完整" }
                        source.copyOf(n) // Never retain NV21 chroma.
                    }
                    is ShortArray -> {
                        require(source.size >= n) { "高位深亮度数据不完整" }
                        ByteArray(n * 2).also { ByteBuffer.wrap(it).asShortBuffer().put(source, 0, n) }
                    }
                    else -> throw IllegalArgumentException("帧格式无效")
                }
            }
            return CapturedGuideFrame(seq, input.timestampMs, input.width, input.height, bits,
                input.uvcSamples, input.lsbScale, sources.indexOf(corrected),
                if (peaks == null) -1 else sources.indexOf(peaks), settings, planes)
        }
    }

    /** Big-endian OGF1. Plane 0 is raw, inputIndex selects detector data, peakIndex -1 means absent.
     * Wide samples retain unsigned, left-aligned 16-bit values, including original low bits. */
    fun writeTo(zip: ZipOutputStream) {
        zip.putNextEntry(ZipEntry("frames/$seq.ogf"))
        with(DataOutputStream(zip)) {
            writeInt(MAGIC)
            writeLong(seq)
            writeLong(timestampMs)
            writeInt(width)
            writeInt(height)
            writeInt(wideBits)
            writeInt(uvcSamples)
            writeDouble(lsbScale)
            writeInt(inputIndex)
            writeInt(peakIndex)
            writeInt(settings.bin)
            writeDouble(settings.minSnr)
            writeDouble(settings.minHfd)
            writeDouble(settings.maxHfd)
            writeInt(settings.saturation)
            writeInt(settings.preferred)
            writeBoolean(settings.flatTop)
            planes.forEach { write(it) }
        }
        zip.closeEntry()
    }
}
