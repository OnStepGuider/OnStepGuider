package com.beichen.guider.link

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow

/**
 * 富士 USB 联机的属性与文件格式。参照 libgphoto2 的 ptp2/config.c、ptp-pack.c，
 * 以及 X-T4 的机身属性记录 https://github.com/gphoto/libgphoto2/issues/505 。
 * 只解释已知档位，实际写回仍以本机 GetDevicePropDesc 枚举的原码为准。
 */
internal object FujiCodec {
    private const val LEGACY_SHUTTER = 0xd219
    private const val RAF = 0xb103
    private const val MAX_JPEG = 32 * 1024 * 1024 - 12 // PtpCameraLink 的单个 PTP 容器上限，扣掉头部

    // 从 1 s 开始每三分之一档的标称读数。快于 1 s 时作为分母。
    private val steps = doubleArrayOf(
        1.0, 1.3, 1.6, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0,
        25.0, 30.0, 40.0, 50.0, 60.0, 80.0, 100.0, 125.0, 160.0, 200.0, 250.0,
        320.0, 400.0, 500.0, 640.0, 800.0, 1000.0, 1250.0, 1600.0, 2000.0, 2500.0,
        3200.0, 4000.0, 5000.0, 6400.0, 8000.0, 10000.0, 13000.0, 16000.0, 20000.0,
        25000.0, 32000.0,
    )

    // 0x500D 在富士上是按整微秒截断的二进制曝光档，不能直接套标准 PTP 的 0.1 ms。
    private val exposureTimes = buildMap {
        for (n in -steps.lastIndex..18) {
            val raw = (1_000_000.0 * 2.0.pow(n / 3.0)).toInt()
            put(raw, when (n) {
                -1 -> 0.8
                -2 -> 0.6
                -4 -> 0.4
                else -> if (n < 0) 1.0 / steps[-n] else steps[n]
            })
        }
        // 64 000 000 对应 60 s。更长的曝光以 30 为步长编码档号。
        listOf(2, 4, 8, 15, 30, 60).forEachIndexed { index, minutes ->
            put(64_000_000 + 30 * (index + 1), minutes * 60.0)
        }
    }

    fun shutterSeconds(raw: Int, code: Int = PtpCameraLink.DPC_EXPOSURE_TIME): Double? = when (code) {
        PtpCameraLink.DPC_EXPOSURE_TIME -> exposureTimes[raw]
        // D219 的有符号数每 6 单位为一整档，-31 是 B 门。
        LEGACY_SHUTTER -> if (raw !in -30..78 || raw % 2 != 0) null
            else steps[abs(raw) / 2].let { if (raw > 0) 1.0 / it else it }
        else -> null
    }

    fun isBulb(raw: Int, code: Int = PtpCameraLink.DPC_EXPOSURE_TIME) = when (code) {
        PtpCameraLink.DPC_EXPOSURE_TIME -> raw == -1
        LEGACY_SHUTTER -> raw == -31
        else -> false
    }

    fun iso(raw: Int): Int? = raw.takeIf { it in 1..409_600 && it != 0xffff }
    fun isAutoIso(raw: Int) = raw in -3..-1

    private fun width(type: Int): Int = when (type) {
        PtpCameraLink.DT_INT8, PtpCameraLink.DT_UINT8 -> 1
        PtpCameraLink.DT_INT16, PtpCameraLink.DT_UINT16 -> 2
        PtpCameraLink.DT_INT32, PtpCameraLink.DT_UINT32 -> 4
        else -> 0
    }

    fun value(dataType: Int, data: ByteArray?): Int? {
        if (data == null || data.isEmpty() || data.size != width(dataType)) return null
        return when (dataType) {
            PtpCameraLink.DT_INT8 -> data[0].toInt()
            PtpCameraLink.DT_INT16 -> PtpCameraLink.toUInt16(data).toShort().toInt()
            else -> PtpCameraLink.decodePropValue(dataType, data)
        }
    }

    fun encode(dataType: Int, value: Int): ByteArray {
        require(width(dataType) > 0)
        val bytes = PtpCameraLink.encodePropValue(dataType, value)
        require(this.value(dataType, bytes) == value)
        return bytes
    }

    private fun ByteArray.littleEndian() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

    /** 通用解码器对短包有补零逻辑。富士的零可能是有效档位，所以先检查整个数据集。 */
    fun propDesc(data: ByteArray?): PtpCameraLink.PropDesc? {
        if (data == null || !validScalar(data.littleEndian(), 0, data.size)) return null
        return PtpCameraLink.parsePropDescStatic(data)
    }

    private fun validScalar(input: ByteBuffer, start: Int, end: Int): Boolean {
        if (end - start < 8) return false
        val bytes = width(input.getShort(start + 2).toInt())
        val form = start + 5 + bytes * 2
        if (bytes == 0 || input[start + 4].toInt() !in 0..1 || end <= form) return false
        val extra = when (input[form].toInt()) {
            0 -> 0
            1 -> bytes * 3
            2 -> {
                if (end < form + 3) return false
                val count = input.getShort(form + 1).toInt() and 0xffff
                if (count > 256) return false
                2 + bytes * count
            }
            else -> return false
        }
        return end == form + 1 + extra
    }

    /** 0x902B 为带长度的属性表。兼容长度包含或不包含自身的机型，整表有效才采用。 */
    fun extendedProps(data: ByteArray?): Set<Int> {
        if (data == null || data.size < 4) return emptySet()
        fun read(lengthHeader: Int): Set<Int>? {
            val input = data.littleEndian()
            val count = input.int
            if (count !in 1..4096) return null
            val codes = mutableSetOf<Int>()
            repeat(count) {
                if (input.remaining() < 4) return null
                val length = input.int
                if (length < lengthHeader + 6 || length - lengthHeader > input.remaining()) return null
                val start = input.position()
                val end = start + (length - lengthHeader)
                val code = input.short.toInt() and 0xffff
                if (code !in 0x5000..0x5fff && code !in 0xd000..0xdfff) return null
                if (width(input.short.toInt()) > 0 && !validScalar(input, start, end)) return null
                codes.add(code)
                input.position(end)
            }
            return codes.takeUnless { input.hasRemaining() }
        }
        return read(0) ?: read(4) ?: emptySet()
    }

    fun handles(data: ByteArray?): List<Int>? {
        if (data == null || data.size < 4) return null
        val input = data.littleEndian()
        val count = input.int
        if (count !in 0..65536 || input.remaining() != count * 4) return null
        // 某些机型预览句柄为 0x80000001，不能因符号位而丢失。
        return List(count) { input.int }.filterNot { it == 0 || it == -1 }
    }

    /** X-T3 的 Still 与 Live 都是 Fixed RAM，需要同时核对存储类型、访问权限及名称。 */
    fun isStillRam(data: ByteArray?): Boolean {
        if (data == null || data.size < 27) return false
        val input = data.littleEndian()
        if (input.getShort(0).toInt() != 3 || input.getShort(4).toInt() !in setOf(0, 2)) return false
        val length = (data[26].toInt() and 0xff) * 2
        return length == 12 && data.size >= 27 + length &&
            String(data, 27, length, Charsets.UTF_16LE).equals("Still\u0000", ignoreCase = true)
    }

    // PTP StorageInfo。仅接受可读写、有剩余容量的可移动介质，排除固定的 Still / Live RAM。
    fun isWritableCard(data: ByteArray?): Boolean {
        if (data == null || data.size < 28) return false
        val input = data.littleEndian()
        return input.getShort(0).toInt() == 4 && input.getShort(4).toInt() == 0 &&
            input.getLong(14) > 0 && input.getInt(22) != 0
    }

    // D20C 的附加写卡格式与 D018 的机身画质是两套枚举。绝不改写 D018。
    const val CARD_RAW_JPEG = 1
    const val CARD_RAW = 2
    const val CARD_JPEG = 3
    const val CARD_OFF = 4

    fun cardFormat(quality: Int?): Int? = when (quality) {
        1 -> CARD_RAW
        2, 3 -> CARD_JPEG
        4, 5 -> CARD_RAW_JPEG
        else -> null
    }

    private data class ObjectInfo(val format: Int, val size: Int, val extension: String)

    private fun objectInfo(data: ByteArray?): ObjectInfo? {
        if (data == null || data.size < 53) return null
        val input = data.littleEndian()
        val length = (data[52].toInt() and 0xff) * 2
        if (53 + length > data.size) return null
        val name = String(data, 53, length, Charsets.UTF_16LE).trimEnd('\u0000')
        return ObjectInfo(input.getShort(4).toInt() and 0xffff, input.getInt(8),
            name.substringAfterLast('.', "").lowercase())
    }

    fun isRaf(info: ByteArray?): Boolean {
        val file = objectInfo(info) ?: return false
        return file.format != 0x3001 && (file.format == RAF || file.extension == "raf")
    }

    private fun declaredJpegSize(info: ByteArray?): Int? {
        val file = objectInfo(info) ?: return null
        val namedJpeg = file.extension == "jpg" || file.extension == "jpeg"
        return when (file.format) {
            0x3801, 0x3808 -> file.size.takeIf { namedJpeg || file.extension.isEmpty() }
            0x3000 -> file.size.takeIf { namedJpeg }
            else -> null
        }
    }

    fun jpegSize(info: ByteArray?) = declaredJpegSize(info)?.takeIf { it in 4..MAX_JPEG }
    fun oversizedJpeg(info: ByteArray?) = (declaredJpegSize(info) ?: 0) > MAX_JPEG
    fun cardImage(info: ByteArray?): Int? = when {
        (declaredJpegSize(info) ?: 0) >= 4 -> CARD_JPEG
        isRaf(info) && (objectInfo(info)?.size ?: 0) > 0 -> CARD_RAW
        else -> null
    }

    fun jpeg(data: ByteArray?, expectedSize: Int): ByteArray? = data?.takeIf {
        expectedSize in 4..MAX_JPEG && it.size == expectedSize &&
            it[0] == 0xff.toByte() && it[1] == 0xd8.toByte() &&
            it[it.lastIndex - 1] == 0xff.toByte() && it.last() == 0xd9.toByte()
    }
}
