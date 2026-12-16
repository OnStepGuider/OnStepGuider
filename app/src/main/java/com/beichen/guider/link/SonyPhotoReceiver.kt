package com.beichen.guider.link

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class SonyPhoto(val path: String, val uri: String, val jpeg: Boolean)

internal interface SonyPhotoReceiver {
    fun canSave(): Boolean
    fun receive(info: ByteArray): SonyPhoto?
}

/** 跳过 12 字节容器头，写入精确长度，保留最后一个 USB 包中可能附带的响应。 */
internal fun streamSonyObject(
    head: ByteArray, length: Int, expected: Int, output: OutputStream, next: () -> ByteArray?,
): ByteArray? {
    if (head.size < 12 || expected !in 1..SonyObject.LIMIT || length != expected + 12) return null
    var remaining = expected
    var packet = head
    var start = 12
    var zeros = 0
    while (true) {
        val size = minOf(remaining, packet.size - start)
        output.write(packet, start, size)
        remaining -= size
        if (remaining == 0) return packet.copyOfRange(start + size, packet.size)
        packet = next() ?: return null
        if (packet.isEmpty()) {
            if (++zeros > 3) return null
        } else zeros = 0
        start = 0
    }
}

internal data class SonyObject(val bytes: Int, val extension: String) {
    companion object {
        const val LIMIT = 256 * 1024 * 1024

        // PTP ObjectInfo。只取扩展名，不将机身提供的名称拼接到本地路径中。
        fun parse(info: ByteArray): SonyObject? {
            if (info.size < 53) return null
            val b = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN)
            val format = b.getShort(4).toInt() and 0xffff
            val bytes = b.getInt(8)
            if (bytes !in 1..LIMIT) return null
            val n = (info[52].toInt() and 0xff) * 2
            if (53 + n > info.size) return null
            val suffix = String(info, 53, n, Charsets.UTF_16LE).trimEnd('\u0000').substringAfterLast('.', "").lowercase()
            val ext = when {
                suffix in listOf("jpg", "jpeg", "arw", "hif", "heif", "heic") -> suffix
                format == 0xb101 -> "arw"
                format == 0x3801 -> "jpg"
                else -> return null
            }
            return SonyObject(bytes, ext)
        }
    }
}

/** Android 10 起保存到公开下载目录，较老系统保存在应用的 DCIM 目录。 */
internal class SonyPhoneStorage(
    private val context: Context,
    private val transfer: (OutputStream, Int) -> Boolean,
) : SonyPhotoReceiver {
    private val root get() = context.getExternalFilesDir(Environment.DIRECTORY_DCIM)
    override fun canSave() = runCatching {
        val dir = root ?: return false
        (dir.isDirectory || dir.mkdirs()) && dir.canWrite() && dir.usableSpace > 128L * 1024 * 1024
    }.getOrDefault(false)

    override fun receive(info: ByteArray): SonyPhoto? = runCatching {
        val obj = SonyObject.parse(info) ?: return null
        val name = "SONY_${System.currentTimeMillis()}.${obj.extension}"
        val jpeg = obj.extension == "jpg" || obj.extension == "jpeg"
        val dir = root ?: return null
        if (dir.usableSpace < obj.bytes + 8L * 1024 * 1024) return null
        if (Build.VERSION.SDK_INT < 29) {
            val folder = File(dir, "单反照片")
            if (!folder.isDirectory && !folder.mkdirs()) return null
            val file = File(folder, name)
            if (!file.createNewFile()) return null
            var complete = false
            try {
                complete = file.outputStream().buffered().use { transfer(it, obj.bytes) }
                if (complete) SonyPhoto(file.absolutePath, Uri.fromFile(file).toString(), jpeg) else null
            } finally {
                if (!complete) file.delete()
            }
        } else {
            val resolver = context.contentResolver
            val folder = Environment.DIRECTORY_DOWNLOADS + "/OnStepGuider"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.MIME_TYPE, when {
                    jpeg -> "image/jpeg"
                    obj.extension == "arw" -> "image/x-sony-arw"
                    else -> "image/heif"
                })
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            var received = false
            try {
                received = resolver.openOutputStream(uri)?.buffered()?.use { transfer(it, obj.bytes) } == true
                if (!received) return null
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                val complete = resolver.update(uri, values, null, null) == 1
                if (complete) SonyPhoto("$folder/$name", uri.toString(), jpeg) else null
            } finally {
                if (!received) resolver.delete(uri, null, null)
            }
        }
    }.getOrNull()
}
