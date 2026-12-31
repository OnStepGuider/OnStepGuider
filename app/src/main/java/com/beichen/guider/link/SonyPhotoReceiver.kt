package com.beichen.guider.link

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.beichen.guider.storage.PhotoFolder
import com.beichen.guider.storage.PhotoFolders
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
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
    val jpeg get() = extension == "jpg" || extension == "jpeg"
    val mime get() = when {
        jpeg -> "image/jpeg"
        extension == "arw" -> "image/x-sony-arw"
        else -> "image/heif"
    }

    // 在保存回调内核对 ObjectInfo 长度与 PTP 最终应答，任一失败都由保存方清理。
    fun writeTo(output: OutputStream, transfer: (OutputStream, Int) -> Boolean) {
        var written = 0L
        val stream = object : FilterOutputStream(output) {
            override fun write(b: Int) {
                out.write(b)
                written++
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                written += len
            }
        }
        if (!transfer(stream, bytes) || written != bytes.toLong()) throw IOException("索尼原片传输未完成")
    }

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

/** 默认保存到公开下载目录，Android 10 之前保存到应用的 DCIM 目录。 */
internal class SonyPhoneStorage(
    private val context: Context,
    private val transfer: (OutputStream, Int) -> Boolean,
) : SonyPhotoReceiver {
    // 同一快门可能依次回传 RAW、JPEG 等文件。仅在下次预检时读取新的目录选择。
    // 未通过预检与已确认使用默认目录必须区分，授权失效时不能悄悄换目录。
    private class Target(val folder: PhotoFolder?)
    @Volatile private var target: Target? = null
    private val root get() = context.getExternalFilesDir(Environment.DIRECTORY_DCIM)

    override fun canSave(): Boolean {
        target = runCatching {
            val folder = PhotoFolders.current(context)
            if (folder != null) {
                folder.checkWritable()
            } else {
                val dir = root ?: return@runCatching null
                if ((!dir.isDirectory && !dir.mkdirs()) || !dir.canWrite() ||
                    dir.usableSpace <= 128L * 1024 * 1024) return@runCatching null
            }
            Target(folder)
        }.getOrNull()
        return target != null
    }

    override fun receive(info: ByteArray): SonyPhoto? = runCatching {
        val checked = target ?: return null
        val obj = SonyObject.parse(info) ?: return null
        val name = "SONY_${System.currentTimeMillis()}.${obj.extension}"
        if (checked.folder != null) {
            val saved = checked.folder.save(name, obj.mime) { obj.writeTo(it, transfer) }
            if (saved.size != obj.bytes.toLong()) return null
            return@runCatching SonyPhoto(saved.path, saved.uri.toString(), obj.jpeg)
        }
        val dir = root ?: return null
        if (dir.usableSpace < obj.bytes + 8L * 1024 * 1024) return null
        if (Build.VERSION.SDK_INT < 29) {
            val folder = File(dir, "单反照片")
            if (!folder.isDirectory && !folder.mkdirs()) return null
            val file = File(folder, name)
            if (!file.createNewFile()) return null
            var complete = false
            try {
                file.outputStream().buffered().use { obj.writeTo(it, transfer) }
                complete = file.length() == obj.bytes.toLong()
                if (complete) SonyPhoto(file.absolutePath, Uri.fromFile(file).toString(), obj.jpeg) else null
            } finally {
                if (!complete) file.delete()
            }
        } else {
            val resolver = context.contentResolver
            val folder = Environment.DIRECTORY_DOWNLOADS + "/OnStepGuider"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.MIME_TYPE, obj.mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            var published = false
            try {
                val output = resolver.openOutputStream(uri) ?: return null
                output.buffered().use { obj.writeTo(it, transfer) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                published = resolver.update(uri, values, null, null) == 1
                if (published) SonyPhoto("$folder/$name", uri.toString(), obj.jpeg) else null
            } finally {
                if (!published) resolver.delete(uri, null, null)
            }
        }
    }.getOrNull()
}
