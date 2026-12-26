package com.beichen.guider.camera.astro

/** FX2 每帧以 AA 11 CC EE 和帧编号结束。仅交付长度正确的完整帧。 */
internal class QhyFrames(private val pixels: Int) {
    private val buffer = ByteArray(pixels + 5)
    private var used = 0

    fun reset() { used = 0 }

    // buffer 由下一帧复用，接收方须在回调返回前完成拷贝或转换。
    fun accept(packet: ByteArray, count: Int, receive: (ByteArray) -> Unit) {
        require(count in 0..packet.size)
        var start = 0
        while (start < count) {
            val n = minOf(buffer.size - used, count - start)
            packet.copyInto(buffer, used, start, start + n)
            used += n
            start += n
            if (used == buffer.size && trailer(pixels)) {
                used = 0
                receive(buffer)
            } else if (used >= 5 && trailer(used - 5)) {
                // 残帧在 USB 短包结束，下一次传输从新帧开始。
                used = 0
            } else if (used == buffer.size) {
                // 发生丢包后，可能已读进下一帧。保留上个帧尾后的数据，或跨包的帧尾前缀。
                val end = (pixels - 1 downTo 0).firstOrNull { trailer(it) }
                val offset = end?.plus(5) ?: (used - 4)
                buffer.copyInto(buffer, 0, offset, used)
                used -= offset
            }
        }
    }

    private fun trailer(i: Int) = buffer[i] == 0xaa.toByte() && buffer[i + 1] == 0x11.toByte() &&
        buffer[i + 2] == 0xcc.toByte() && buffer[i + 3] == 0xee.toByte()
}

/** 彩色 Bin1 用滑动 2×2 亮度均值去拜耳，保持角秒/像素与设置一致。 */
internal fun qhyLuma(raw: ByteArray, width: Int, height: Int, color: Boolean, bin: Int): AstroFrameConverter.LumaResult {
    if (bin == 1 && !color) return AstroFrameConverter.guideLuma(raw, width, height, false, AstroFormat("RAW8", false))
    // Keep the colour camera's sliding 2×2 Bayer window at Bin 1. Do not round
    // fractional means back to bytes before dark calibration and centroiding.
    val size = if (bin == 1) 2 else bin
    val w = width / bin
    val h = height / bin
    val words = ShortArray(w * h)
    val preview = ByteArray(w * h)
    val peaks = ShortArray(w * h)
    for (y in 0 until h) {
        val row = minOf(y * bin, height - size) * width
        for (x in 0 until w) {
            var i = row + minOf(x * bin, width - size)
            var sum = 0
            var peak = 0
            repeat(size) {
                for (dx in 0 until size) {
                    val v = raw[i + dx].toInt() and 255
                    sum += v
                    peak = maxOf(peak, v)
                }
                i += width
            }
            val value = (sum shl 8) / (size * size)
            peaks[y * w + x] = (peak shl 8).toShort()
            words[y * w + x] = value.toShort()
            preview[y * w + x] = ((value + 128) ushr 8).toByte()
        }
    }
    return AstroFrameConverter.LumaResult(preview, w, h, wide = words, wideBits = 8,
        sourceWide = peaks)
}
