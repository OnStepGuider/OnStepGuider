package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** EOS 存卡后按句柄读原图。卡上的对象不能用主机临时对象的 TransferComplete 或删除指令。 */
internal class CanonCard(
    private val operations: Set<Int>,
    private val read: (Int, IntArray) -> Response,
) {
    data class Photo(val handle: Int, val format: Int, val size: Long, val name: String) {
        private val extension get() = name.substringAfterLast('.', "").lowercase()
        val jpeg get() = extension in setOf("jpg", "jpeg") ||
            (extension.isEmpty() && format == 0x3801)
        val image get() = handle != 0 && handle != -1 && format != 0x3001 &&
            (jpeg || extension in setOf("crw", "cr2", "cr3", "hif", "heif", "heic") ||
                format in setOf(0xb101, 0xb103, 0xb108))
    }

    companion object {
        private const val CHUNK = 1024 * 1024
        private const val LIMIT = 32 * CHUNK - 12

        fun complete(bytes: ByteArray) = bytes.size >= 4 &&
            bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
    }

    fun info(handle: Int): Photo? {
        if (PtpCameraLink.OC_GET_OBJECT_INFO !in operations) return null
        val r = read(PtpCameraLink.OC_GET_OBJECT_INFO, intArrayOf(handle))
        val data = r.data?.takeIf { r.ok && it.size >= 53 } ?: return null
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val length = (data[52].toInt() and 255) * 2
        if (53 + length > data.size) return null
        return Photo(handle, b.getShort(4).toInt() and 0xffff, b.getInt(8).toLong() and 0xffffffffL,
            String(data, 53, length, Charsets.UTF_16LE).trimEnd('\u0000'))
    }

    val readable get() = PtpCameraLink.OC_GET_PARTIAL_OBJECT in operations ||
        PtpCameraLink.OC_GET_OBJECT in operations

    fun jpeg(photo: Photo, active: () -> Boolean): ByteArray? {
        if (!photo.image || !photo.jpeg || !active()) return null
        // 部分 ObjectAddedEx64 只提供有效的低 32 位大小。高位异常时复查同一对象，不截断长度。
        val size = if (photo.size == 0L || photo.size > 0xffffffffL) {
            info(photo.handle)?.takeIf { it.image && it.jpeg }?.size ?: return null
        } else photo.size
        if (size !in 4..LIMIT.toLong()) return null
        // 较新的 EOS 不宜整块读大图。短读按实际字节推进，传输中断绝不拼接其他照片。
        if (PtpCameraLink.OC_GET_PARTIAL_OBJECT in operations) {
            var result: ByteArray? = null
            var offset = 0
            while (offset < size) {
                if (!active()) return null
                val request = minOf(CHUNK, size.toInt() - offset)
                val r = read(PtpCameraLink.OC_GET_PARTIAL_OBJECT, intArrayOf(photo.handle, offset, request))
                if (offset == 0 && r.code == PtpCameraLink.RC_OPERATION_NOT_SUPPORTED) break
                val part = r.data?.takeIf { r.ok && it.size in 1..request } ?: return null
                if (r.params.isNotEmpty() && r.param(0) != part.size) return null
                if (result == null) result = ByteArray(size.toInt())
                part.copyInto(result, offset)
                offset += part.size
            }
            if (result != null) return result.takeIf { active() && complete(it) }
        }
        if (PtpCameraLink.OC_GET_OBJECT !in operations || !active()) return null
        val r = read(PtpCameraLink.OC_GET_OBJECT, intArrayOf(photo.handle))
        return r.data?.takeIf { r.ok && active() && it.size.toLong() == size && complete(it) }
    }
}
