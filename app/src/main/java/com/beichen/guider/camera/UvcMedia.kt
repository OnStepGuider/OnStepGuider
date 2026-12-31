package com.beichen.guider.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.beichen.guider.storage.PhotoFolder
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class UvcSaved(val uri: Uri, val path: String)

/** 只在完整写入 JPEG 或 MP4 封装成功后才发布。失败、无有效帧时移除临时文件。 */
internal class UvcMedia(context: Context, video: Boolean) : Closeable {
    private val resolver = context.contentResolver
    private val directory = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
    private val folder = "$directory/OnStepGuider"
    private val name = mediaName(video)
    private val legacy: File?
    private val uri: Uri
    private var published = false

    init {
        if (Build.VERSION.SDK_INT >= 29) {
            legacy = null
            val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = checkNotNull(resolver.insert(collection, values)) { "无法创建媒体文件" }
        } else {
            val dir = File(checkNotNull(context.getExternalFilesDir(directory)), "OnStepGuider")
            check(dir.isDirectory || dir.mkdirs()) { "无法创建保存目录" }
            legacy = File(dir, ".$name.part")
            check(legacy.createNewFile()) { "无法创建临时文件" }
            uri = Uri.fromFile(legacy)
        }
    }

    companion object {
        private fun mediaName(video: Boolean): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            return "UVC_$stamp." + if (video) "mp4" else "jpg"
        }

        fun jpeg(context: Context, destination: PhotoFolder?, frame: ByteArray, w: Int, h: Int): UvcSaved {
            fun write(out: OutputStream) {
                check(YuvImage(frame, ImageFormat.NV21, w, h, null)
                    .compressToJpeg(Rect(0, 0, w, h), 96, out)) { "JPEG 编码失败" }
            }
            // 构造 UvcMedia 就会创建相册条目，自选目录必须直接写入，避免重复文件。
            if (destination != null) {
                val photo = destination.save(mediaName(false), "image/jpeg", ::write)
                return UvcSaved(photo.uri, photo.path)
            }
            return UvcMedia(context, video = false).use { media ->
                val stream = media.legacy?.outputStream() ?: checkNotNull(media.resolver.openOutputStream(media.uri))
                stream.buffered().use(::write)
                media.publish()
            }
        }
    }

    fun muxer(): MediaMuxer {
        val format = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        return if (Build.VERSION.SDK_INT >= 29) {
            checkNotNull(resolver.openFileDescriptor(uri, "rw")).use { MediaMuxer(it.fileDescriptor, format) }
        } else MediaMuxer(checkNotNull(legacy).absolutePath, format)
    }

    fun publish(): UvcSaved {
        val saved = if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, values, null, null) == 1) { "保存到相册失败" }
            UvcSaved(uri, "$folder/$name")
        } else {
            val file = checkNotNull(legacy)
            val target = File(file.parentFile, name)
            check(!target.exists() && file.renameTo(target)) { "文件保存失败" }
            UvcSaved(Uri.fromFile(target), target.absolutePath)
        }
        published = true
        return saved
    }

    override fun close() {
        if (published) return
        if (legacy != null) legacy.delete() else resolver.delete(uri, null, null)
    }
}
