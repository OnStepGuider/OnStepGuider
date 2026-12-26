package com.beichen.guider.sim

import com.beichen.guider.camera.CapturedGuideFrame
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.GuideDetectionSettings
import com.beichen.guider.camera.GuideFrameRecorder
import com.beichen.guider.guide.Star
import com.beichen.guider.guide.StarDetector
import com.beichen.guider.guide.StarSaturation
import com.beichen.guider.guide.autoGuideCandidates
import com.beichen.guider.guide.starPeak
import java.io.DataInputStream
import java.io.File
import java.io.PrintStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private val entryPattern = Regex("""frames/([1-9][0-9]{0,18})\.ogf""")

/** No live FrameHub, survey, camera, mount, network, file extraction or application commands. */
internal fun replayGuideFrames(args: List<String>, log: PrintStream) {
    require(args.isNotEmpty()) { "replay requires a diagnostics ZIP file" }
    val file = File(args.first())
    require(file.isFile && file.length() <= 64L * 1024 * 1024) { "Expected a local ZIP up to 64 MiB" }
    val raw = "--raw" in args.drop(1)
    ZipFile(file).use { zip ->
        require(zip.size() <= 512) { "Too many ZIP entries" }
        val frames = sortedMapOf<Long, ZipEntry>()
        var remaining = GuideFrameRecorder.MAX_BYTES
        for (entry in zip.entries()) {
            val match = entryPattern.matchEntire(entry.name) ?: continue
            val seq = match.groupValues[1].toLong()
            require(frames.size < GuideFrameRecorder.MAX_FRAMES && frames.put(seq, entry) == null) {
                "Too many frames or duplicate sequence number"
            }
            val n = entry.size - CapturedGuideFrame.HEADER_BYTES
            require(n in 1..remaining) { "Invalid frame size" }
            remaining -= n
        }
        require(frames.isNotEmpty()) { "No guide frames in ZIP. Request a frame before exporting." }
        for ((seq, entry) in frames) {
            val (frame, settings) = readFrame(zip, entry, seq, raw)
            detectFrame(frame, settings, args.drop(1), raw, log)
        }
    }
}

private fun readFrame(
    zip: ZipFile, entry: ZipEntry, seq: Long, raw: Boolean,
): Pair<FrameHub.Frame, GuideDetectionSettings> {
    val crc = CRC32()
    DataInputStream(CheckedInputStream(zip.getInputStream(entry), crc).buffered()).use { stream ->
        require(stream.readInt() == CapturedGuideFrame.MAGIC && stream.readLong() == seq) {
            "Unsupported guide frame or sequence mismatch"
        }
        val timestamp = stream.readLong()
        val w = stream.readInt()
        val h = stream.readInt()
        val bits = stream.readInt()
        val samples = stream.readInt()
        val scale = stream.readDouble()
        val detectorIndex = stream.readInt()
        val peak = stream.readInt()
        val settings = GuideDetectionSettings(
            stream.readInt(), stream.readDouble(), stream.readDouble(), stream.readDouble(),
            stream.readInt(), stream.readInt(), stream.readBoolean(),
        )
        val pixels = w.toLong() * h
        require(w > 0 && h > 0 && pixels in 1..GuideFrameRecorder.MAX_BYTES &&
            (bits == 0 || bits in 8..16) && samples in 0..8 && scale.isFinite() && scale > 0 &&
            detectorIndex in 0..1 && peak in -1..(detectorIndex + 1)) { "Invalid frame metadata" }
        val planes = maxOf(detectorIndex, peak) + 1
        val planeBytes = pixels.toInt() * if (bits > 0) 2 else 1
        require(entry.size == CapturedGuideFrame.HEADER_BYTES + planes * planeBytes) { "Incorrect plane sizes" }
        val index = if (raw) 0 else detectorIndex
        val frame = if (bits == 0) {
            val luma = List(planes) { ByteArray(planeBytes).also { stream.readFully(it) } }
            FrameHub.Frame(luma[index], w, h, timestamp, seq, scale, uvcSamples = samples,
                sourceLuma = luma.getOrNull(peak))
        } else {
            val buf = ByteArray(planeBytes)
            val words = List(planes) {
                stream.readFully(buf)
                ShortArray(pixels.toInt()).also { ByteBuffer.wrap(buf).asShortBuffer().get(it) }
            }
            // The detector reads only wide on this path. Do not quantize or invent a preview.
            FrameHub.Frame(ByteArray(0), w, h, timestamp, seq, scale, uvcSamples = samples,
                wide = words[index], wideBits = bits, sourceWide = words.getOrNull(peak))
        }
        require(stream.read() == -1 && crc.value == entry.crc) { "Corrupt guide frame" }
        return frame to settings
    }
}

private fun detectFrame(
    frame: FrameHub.Frame, recorded: GuideDetectionSettings, options: List<String>, raw: Boolean, log: PrintStream,
) {
    var settings = recorded
    val args = options.iterator()
    while (args.hasNext()) {
        val key = args.next()
        fun value(): String {
            require(args.hasNext()) { "Missing value for $key" }
            return args.next()
        }
        settings = when (key) {
            "--raw" -> settings
            "--bin" -> settings.copy(bin = value().toInt())
            "--snr" -> settings.copy(minSnr = value().toDouble())
            "--min-hfd" -> settings.copy(minHfd = value().toDouble())
            "--max-hfd" -> settings.copy(maxHfd = value().toDouble())
            "--saturation" -> settings.copy(saturation = value().toInt())
            "--preferred" -> settings.copy(preferred = value().toInt())
            "--no-flat-top" -> settings.copy(flatTop = false)
            "--flat-top" -> settings.copy(flatTop = true)
            else -> error("Unknown replay option $key. See --help")
        }
    }
    require(settings.bin in 1..4 && settings.minSnr.isFinite() && settings.minSnr >= 0 &&
        settings.maxHfd.isFinite() && settings.minHfd in 0.0..settings.maxHfd) { "Invalid bin, SNR or HFD" }
    val detector = StarDetector().apply {
        minSnr = settings.minSnr
        minHfd = settings.minHfd
        maxHfd = settings.maxHfd
        saturation = requireNotNull(StarSaturation.validated(settings.saturation, settings.preferred, settings.flatTop)) {
            "Invalid saturation. Set --preferred below --saturation (below 98 for auto)."
        }
    }
    val rejected = mutableListOf<Pair<Star, StarDetector.Rejection>>()
    val stars = detector.detect(frame, maxStars = Int.MAX_VALUE, bin = settings.bin) { star, reason ->
        rejected.add(star to reason)
    }
    // Only the saturation preference is applied. No tracking state, guide pulses or automatic selection.
    val candidates = frame.autoGuideCandidates(stars, settings.preferred)
    log.println("seq=${frame.seq} timestampMs=${frame.timestampMs} ${frame.width}x${frame.height} " +
        "bits=${frame.wideBits.takeIf { it > 0 } ?: 8} uvcSamples=${frame.uvcSamples} " +
        "input=${if (raw) "raw" else "processed"} detected=${stars.size} rejected=${rejected.size} " +
        "candidates=${candidates.size} $settings")
    log.println("status,x,y,snr,hfd,mass,peak,sourceADU,fullScale,saturated")
    fun report(star: Star, status: String) {
        val peak = star.sourcePeak ?: frame.starPeak(star.peak)
        log.printf(Locale.ROOT, "%s,%.5f,%.5f,%.4f,%.4f,%.2f,%d,%d,%d,%b%n", status, star.x, star.y,
            star.snr, star.hfd, star.mass, star.peak, peak.value, peak.fullScale, star.saturated)
    }
    for (star in stars) report(star, when {
        star.saturated -> "SATURATED"
        star in candidates -> "CANDIDATE"
        else -> "ABOVE_PREFERRED"
    })
    for ((star, reason) in rejected) report(star, reason.name)
}
