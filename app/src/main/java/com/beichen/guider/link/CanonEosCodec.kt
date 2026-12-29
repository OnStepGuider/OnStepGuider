package com.beichen.guider.link

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * 佳能 EOS USB 遥控的数据段。属性取值参照 Canon EDSDK API 5.2.22 / 5.2.26。
 * 协议布局参考 libgphoto2 的 ptp-pack.c、ptp.c 和 library.c：
 * https://github.com/gphoto/libgphoto2/tree/303aa8e991d3e99e89b329206d9247918ebcdf0d/camlibs/ptp2
 */
internal object CanonEosCodec {
    const val BULB = 0x0c
    private const val TV = 0xd102
    private const val ISO = 0xd103
    private const val OLC_VERSION = 0xd199

    fun isBulb(raw: Int?) = raw == BULB || raw == 0x04

    // 每整档相差 8。机身按 1/3 档或 1/2 档步进时，同一标称时间可能有两个编码。
    // 每组四个数依次表示整档、1/3 档、1/2 档、2/3 档。短曝光改用秒数的倒数。
    private val times = doubleArrayOf(
        30.0, 25.0, 20.0, 20.0,   15.0, 13.0, 10.0, 10.0,
        8.0, 6.0, 6.0, 5.0,       4.0, 3.2, 3.0, 2.5,
        2.0, 1.6, 1.5, 1.3,       1.0, 0.8, 0.7, 0.6,
        0.5, 0.4, 0.3, 0.3,
    )
    private val denominators = intArrayOf(
        4, 5, 6, 6,                 8, 10, 10, 13,
        15, 20, 20, 25,             30, 40, 45, 50,
        60, 80, 90, 100,            125, 160, 180, 200,
        250, 320, 350, 400,         500, 640, 750, 800,
        1000, 1250, 1500, 1600,     2000, 2500, 3000, 3200,
        4000, 5000, 6000, 6400,     8000, 10000, 0, 12800,
        16000, 20000, 0, 25600,     32000,
    )

    fun seconds(raw: Int): Double? {
        if (raw !in 0x10..0xb0) return null
        val column = when (raw and 7) {
            0 -> 0
            3 -> 1
            4 -> 2
            5 -> 3
            else -> return null
        }
        val i = (raw - 0x10) / 8 * 4 + column
        if (i < times.size) return times[i]
        val denominator = denominators[i - times.size]
        return if (denominator == 0) null else 1.0 / denominator
    }

    private val isoThirds = intArrayOf(
        50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640,
        800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000,
        12800, 16000, 20000, 25600, 32000, 40000, 51200, 64000, 80000, 102400,
    )

    fun iso(raw: Int): Int? = when (raw) {
        0x28 -> 6
        0x30 -> 12
        0x38 -> 25
        in 0x40..0x98 -> when (raw and 7) {
            0, 3, 5 -> isoThirds[(raw - 0x40) / 8 * 3 + (raw and 7) / 2]
            else -> null
        }
        0xa0 -> 204800
        0xa8 -> 409600
        0xb0 -> 819200
        else -> null // Auto、缺省值和未识别的编码都不是手动 ISO
    }

    fun shutterCode(seconds: Double, choices: List<Int>): Int? {
        if (!seconds.isFinite() || seconds <= 0) return null
        return choices.firstOrNull { raw ->
            seconds(raw)?.let { abs(it - seconds) <= seconds * 0.01 } == true
        }
    }

    fun isoCode(iso: Int, choices: List<Int>) = choices.firstOrNull { iso(it) == iso }

    /** SetDevicePropValueEx (0x9110) 的标量写入。即使属性为 UINT16 也占四字节。 */
    fun propertyPayload(code: Int, value: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(12).putInt(code).putInt(value).array()

    sealed interface Event
    data class Property(val code: Int, val value: Int) : Event
    data class Options(val code: Int, val values: List<Int>) : Event
    data class ObjectAdded(val handle: Int, val format: Int, val size: Long, val name: String) : Event
    data class Transfer(val handle: Int, val format: Int, val size: Long, val name: String) : Event
    data class State(val value: Int) : Event
    data class CaptureError(val code: Int) : Event
    data object Lost : Event

    private fun ByteBuffer.u8(offset: Int) = get(offset).toInt() and 255
    private fun ByteBuffer.u16(offset: Int) = getShort(offset).toInt() and 65535
    private fun ByteBuffer.u32(offset: Int) = getInt(offset).toLong() and 0xffffffffL

    // 保持每条记录独立的边界，避免截断事件把下一条记录的头部误当成参数或文件名。
    private inline fun records(data: ByteArray, read: (Int, ByteBuffer) -> Boolean): Boolean {
        val packet = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var count = 0
        while (packet.hasRemaining()) {
            if (++count > 8192 || packet.remaining() < 8) return false
            val start = packet.position()
            val size = packet.getInt(start)
            if (size !in 8..packet.remaining()) return false
            val type = packet.getInt(start + 4)
            if (type == 0 && size == 8) return packet.remaining() == 8
            val record = packet.slice().order(ByteOrder.LITTLE_ENDIAN)
            record.limit(size)
            if (!read(type, record)) return false
            packet.position(start + size)
        }
        return true
    }

    private fun ByteBuffer.filename(offset: Int, unicode: Boolean): String? {
        if (offset >= limit()) return null
        if (unicode) {
            val count = u8(offset) * 2
            if (offset + 1 + count > limit()) return null
            return String(array(), arrayOffset() + offset + 1, count, Charsets.UTF_16LE).substringBefore('\u0000')
        }
        var end = offset
        while (end < limit() && end - offset < 255 && u8(end) != 0) end++
        return String(array(), arrayOffset() + offset, end - offset, Charsets.US_ASCII)
    }

    /** GetEvent (0x9116)。只解码标量和文件通知，跳过照片格式、镜头信息等结构体。 */
    fun parseEvents(data: ByteArray, olcVersion: Int = 0): List<Event>? {
        if (data.size > 2 * 1024 * 1024) return null
        val events = mutableListOf<Event>()
        var version = olcVersion
        val valid = records(data) { type, b ->
            val size = b.limit()
            when (type) {
                0xc189 -> {
                    if (size < 12) return null
                    val code = b.getInt(8)
                    val value = when (code) {
                        TV, ISO, 0xd105, 0xd106, 0xd111, 0xd1b1 ->
                            if (size == 14 || size == 16) b.u16(12) else return null
                        0xd11b, 0xd11c, OLC_VERSION, 0xd1b0, 0xd1c4 ->
                            if (size == 16) b.getInt(12) else return null
                        else -> return@records true
                    }
                    if (code == OLC_VERSION) version = value
                    if (code == 0xd1c4 && value != 0) events += CaptureError(value)
                    else events += Property(code, value)
                }
                0xc18a -> {
                    if (size < 20) return null
                    val code = b.getInt(8)
                    if (b.getInt(12) != 3 || (code != TV && code != ISO && code != 0xd11c)) return@records true
                    val count = b.getInt(16)
                    if (count !in 0..1024 || count > (size - 20) / 4) return null
                    // 空列表也要通知上层。切换曝光模式可能使上一组可写档位失效。
                    events += Options(code, List(count) {
                        if (code == 0xd11c) b.getInt(20 + it * 4) else b.u16(20 + it * 4)
                    })
                }
                0xc181, 0xc1a7, 0xc1b6 -> {
                    val offset = when (type) {
                        0xc181 -> 40
                        0xc1a7 -> 44
                        else -> 48
                    }
                    val name = b.filename(offset, type == 0xc1b6) ?: return null
                    val length = if (type == 0xc181) b.u32(28) else b.getLong(28)
                    if (length < 0) return null
                    events += ObjectAdded(b.getInt(8), b.u16(16), length, name)
                }
                0xc186, 0xc1a9, 0xc1b8 -> {
                    // 64LFN 的传输请求无内联短文件名，不能将父对象编号读成字符串。
                    val minSize = if (type == 0xc1b8) 37 else 29
                    if (size < minSize) return null
                    val name = if (type == 0xc1b8) "" else b.filename(28, false) ?: return null
                    val length = if (type == 0xc186) b.u32(20) else b.getLong(20)
                    if (length < 0) return null
                    events += Transfer(b.getInt(8), b.u16(12), length, name)
                }
                0xc18b -> if (size >= 12) events += State(b.getInt(8)) else return null
                0xc1a5 -> readDialChanges(b, version, events)
                0x400e -> events += Lost
                0xc18f, 0xc1af -> events += CaptureError(type)
            }
            true
        }
        return if (valid) events else null
    }

    // OLCInfoChanged 中，按键、快门、光圈、ISO 按位图顺序出现，长度由机身上报的版本决定。
    private fun readDialChanges(b: ByteBuffer, version: Int, events: MutableList<Event>) {
        if (version !in 7..0x14 || b.limit() < 16) return
        val length = b.getInt(8)
        if (length != b.limit() - 8 && length != b.limit() - 4) return
        val mask = b.u16(12)
        var offset = if (mask and 1 == 0) 16 else 18
        if (mask and 2 != 0) {
            val width = when (version) {
                in 7..14 -> 6
                20 -> 9
                else -> 7
            }
            if (offset + width > b.limit()) return
            events += Property(TV, b.u8(offset + if (version < 20) 5 else 7))
            offset += width
        }
        if (mask and 4 != 0) offset += when (version) {
            in 7..14 -> 5
            in 15..17 -> 6
            else -> 9
        }
        if (mask and 8 != 0 && offset + 4 <= b.limit()) events += Property(ISO, b.u8(offset + 3))
    }

    /** 取景数据中还包含直方图、对焦框等。不跨记录搜索 JPEG，也不在内嵌缩略图处截断。 */
    fun previewJpeg(data: ByteArray): ByteArray? {
        var start = -1
        var end = -1
        val valid = records(data) { type, b ->
            if ((type == 1 || type == 9 || type == 11) && b.limit() >= 12 && b.u16(8) == 0xd8ff) {
                var last = b.limit()
                while (last > 12 && b.u8(last - 1) == 0) last--
                if (b.u16(last - 2) == 0xd9ff && last - 8 > end - start) {
                    start = b.arrayOffset() + 8
                    end = b.arrayOffset() + last
                }
            }
            true
        }
        return if (valid && start >= 0) data.copyOfRange(start, end) else null
    }
}
