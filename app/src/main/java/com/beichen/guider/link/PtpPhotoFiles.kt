package com.beichen.guider.link

import java.io.File
import com.beichen.guider.storage.PhonePhoto

/** 适用于主相机的 JPEG 回传。只在完整写入后发布照片，临时文件不参与相册预览。 */
internal object PtpPhotoFiles {
    fun ready(dir: File): Boolean = runCatching {
        (dir.isDirectory || dir.mkdirs()) && dir.canWrite() && dir.usableSpace >= 32L * 1024 * 1024
    }.getOrDefault(false)

    fun save(dir: File, jpeg: ByteArray): File {
        val pending = File.createTempFile("DSC_${System.currentTimeMillis()}_", ".part", dir)
        try {
            pending.outputStream().use {
                it.write(jpeg)
                it.fd.sync()
            }
            val photo = File(dir, pending.nameWithoutExtension + ".jpg")
            check(pending.length() == jpeg.size.toLong() && !photo.exists() && pending.renameTo(photo))
            return photo
        } finally {
            if (pending.exists()) pending.delete()
        }
    }

    /** 清理相机临时缓冲前，核对存档内容，不额外分配另一整张照片。 */
    fun matches(file: File, jpeg: ByteArray): Boolean = matches(PhonePhoto.local(file), jpeg)

    fun matches(file: PhonePhoto, jpeg: ByteArray): Boolean = runCatching {
        if (file.size != jpeg.size.toLong()) return@runCatching false
        file.open().use { input ->
            val buffer = ByteArray(64 * 1024)
            var pos = 0
            while (pos < jpeg.size) {
                val count = input.read(buffer, 0, minOf(buffer.size, jpeg.size - pos))
                if (count <= 0) return@runCatching false
                for (i in 0 until count) if (jpeg[pos + i] != buffer[i]) return@runCatching false
                pos += count
            }
            input.read() == -1
        }
    }.getOrDefault(false)
}
