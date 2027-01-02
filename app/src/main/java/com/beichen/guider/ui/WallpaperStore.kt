package com.beichen.guider.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.beichen.guider.ui.theme.WallpaperAccent
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CancellationException

/** 不同批次拥有独立目录，取消或导入失败时只需丢弃本批次。 */
internal data class WallpaperSlides(val id: UUID, val count: Int) {
    init { require(count in 2..WallpaperStore.MAX_SLIDES) }

    fun staging(context: Context) = File(context.cacheDir, "wallpaper-staging-$id")
    fun saved(context: Context) = File(context.noBackupFilesDir, "home-wallpapers-$id")
}

/**
 * 同步 IO。导入、保存、清除失败抛带中文提示的 IOException；取消照常传播。
 * 加载失败返回 null，可直接显示默认背景。返回的位图由调用者持有，保存不会回收它。
 */
internal object WallpaperStore {
    /** 在导入或读取图片的 IO 线程执行。最多取 4096 个点，避免复制原尺寸像素。 */
    internal fun accent(bitmap: Bitmap): Int {
        val w = minOf(64, bitmap.width)
        val h = minOf(64, bitmap.height)
        val sample = bitmap.scale(w, h, filter = false)
        return try {
            val pixels = IntArray(w * h)
            sample.getPixels(pixels, 0, w, 0, 0, w, h)
            WallpaperAccent.fromPixels(pixels)
        } finally {
            if (sample !== bitmap) sample.recycle()
        }
    }

    internal const val MAX_SLIDES = 20
    private const val MAX_BYTES = 32L * 1024 * 1024
    private const val MAX_EDGE = 2560
    private const val MAX_PIXELS = 3L * 1024 * 1024
    private const val INVALID = "图片损坏或格式不支持，请选择其他图片"
    private class Failure(message: String, cause: Throwable? = null) : IOException(message, cause)

    private fun image(context: Context) = File(context.noBackupFilesDir, "home-wallpaper.png")
    private fun slideFile(dir: File, index: Int) = File(dir, "slide-$index.png")

    private inline fun <T> guarded(message: String, action: () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Failure) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw Failure("可用内存不足，请稍后重试或选择较小的图片", e)
    } catch (e: Exception) {
        throw Failure(message, e)
    }

    /** 一次性读取授权，防止提供方在尺寸检查和解码之间替换内容。原始图片仅作临时输入。 */
    fun importImage(context: Context, uri: Uri): Bitmap = guarded("无法读取图片，请检查权限和存储空间后重新选择") {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT && uri.scheme != ContentResolver.SCHEME_FILE)
            throw Failure("请选择本地图片")
        val source = File.createTempFile("wallpaper-import-", ".tmp", context.cacheDir)
        try {
            val stream = context.contentResolver.openInputStream(uri) ?: throw Failure("无法打开图片，请重新选择")
            stream.use { input ->
                source.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) throw Failure(INVALID)
                        total += count
                        if (total > MAX_BYTES) throw Failure("图片文件超过 32 MiB，请选择较小的图片")
                        output.write(buffer, 0, count)
                    }
                }
            }
            decode(source)
        } finally {
            source.delete()
        }
    }

    private fun sample(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) throw Failure(INVALID)
        if (maxOf(width, height) > 32768 || width.toLong() * height > 128_000_000L)
            throw Failure("原图分辨率过高，请缩小后重新选择")
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        // 给解码器、镜像旋转的第二份位图和正在显示的相机画面留出余量。
        val limit = minOf(MAX_PIXELS, (available - 8L * 1024 * 1024) / 16)
        if (limit <= 0L) throw Failure("可用内存不足，请稍后重试")
        var factor = 1
        while (true) {
            val w = (width + factor - 1) / factor
            val h = (height + factor - 1) / factor
            if (maxOf(w, h) <= MAX_EDGE && w.toLong() * h <= limit) return factor
            factor *= 2
        }
    }

    private fun fits(bitmap: Bitmap) = !bitmap.isRecycled && maxOf(bitmap.width, bitmap.height) <= MAX_EDGE &&
        bitmap.width.toLong() * bitmap.height <= MAX_PIXELS && bitmap.allocationByteCount <= MAX_PIXELS * 4

    /** PNG 首尾标记。即使编码器未报告短写，也不发布没有 IEND 的文件。 */
    private fun completePng(file: File) = RandomAccessFile(file, "r").use { input ->
        if (input.length() !in 45..MAX_BYTES || input.readLong() != 0x89504e470d0a1a0auL.toLong()) return@use false
        input.seek(input.length() - 12)
        input.readInt() == 0 && input.readLong() == 0x49454e44ae426082L
    }

    private fun decode(file: File): Bitmap = guarded(INVALID) {
        if (file.length() !in 1..MAX_BYTES) throw Failure(INVALID)
        val bitmap = if (Build.VERSION.SDK_INT >= 28) modern(file) else legacy(file)
        if (!fits(bitmap)) {
            bitmap.recycle()
            throw Failure("图片解码后过大，请选择较小的图片")
        }
        bitmap
    }

    /** ImageDecoder 自动应用 EXIF 的旋转与反射，不再手工变换一次。 */
    @RequiresApi(28)
    private fun modern(file: File): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.setTargetSampleSize(sample(info.size.width, info.size.height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setOnPartialImageListener { false }
        }

    @VisibleForTesting
    internal fun legacy(file: File): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        opts.inSampleSize = sample(opts.outWidth, opts.outHeight)
        // 旧版 BitmapFactory 对部分截断文件也可能返回位图。
        when (opts.outMimeType) {
            "image/jpeg" -> RandomAccessFile(file, "r").use { input ->
                input.seek(input.length() - 2)
                if (input.readUnsignedShort() != 0xffd9) throw Failure(INVALID)
            }
            "image/png" -> if (!completePng(file)) throw Failure(INVALID)
        }
        val orientation = if (opts.outMimeType == "image/jpeg")
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) else 1
        opts.inJustDecodeBounds = false
        opts.inScaled = false
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888
        if (Build.VERSION.SDK_INT >= 26) opts.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        val bitmap = BitmapFactory.decodeFile(file.path, opts) ?: throw Failure(INVALID)
        val transform = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { transform.setRotate(90f); transform.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { transform.setRotate(-90f); transform.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(-90f)
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
        } finally {
            bitmap.recycle()
        }
    }

    /** 重新编码像素，不复制来源 URI 或 EXIF。同一文件系统内用 rename 一次替换，失败时保留旧图。 */
    @Synchronized
    fun save(context: Context, bitmap: Bitmap): Unit = guarded("保存壁纸失败，请检查存储空间") {
        if (!fits(bitmap)) throw Failure("壁纸无效或过大，请重新选择")
        val dest = image(context)
        val temp = File.createTempFile("wallpaper-", ".tmp", dest.parentFile)
        try {
            temp.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw Failure("壁纸编码失败")
                output.fd.sync()
            }
            if (!completePng(temp) || !temp.renameTo(dest)) throw Failure("无法保存壁纸，原壁纸已保留")
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun load(context: Context): Bitmap? = try {
        guarded(INVALID) { image(context).takeIf { it.isFile && completePng(it) }?.let(::decode) }
    } catch (_: IOException) {
        null
    }

    private fun writeSlide(dir: File, index: Int, bitmap: Bitmap): Unit = guarded("保存壁纸失败，请检查存储空间") {
        val dest = slideFile(dir, index)
        val temp = File.createTempFile("slide-", ".tmp", dir)
        try {
            temp.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw Failure("壁纸编码失败")
                output.fd.sync()
            }
            if (!completePng(temp) || !temp.renameTo(dest)) throw Failure("无法保存壁纸，原壁纸已保留")
        } finally {
            temp.delete()
        }
    }

    /** 每次仅解码一张。任何一张失败都不向设置页交付半套照片。 */
    fun importSlides(context: Context, slides: WallpaperSlides, uris: List<Uri>, checkActive: () -> Unit = {}): Bitmap =
        guarded("无法读取这些图片，请检查权限和存储空间后重新选择") {
            val dir = slides.staging(context)
            if (!dir.mkdir()) throw Failure("无法创建临时目录，请检查存储空间")
            var ready = false
            try {
                for (index in 0 until slides.count) {
                    checkActive()
                    val bitmap = importImage(context, uris[index])
                    try {
                        writeSlide(dir, index, bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                }
                checkActive()
                val preview = decode(slideFile(dir, 0))
                ready = true
                preview
            } finally {
                if (!ready) dir.deleteRecursively()
            }
        }

    fun loadSlide(context: Context, slides: WallpaperSlides, index: Int): Bitmap? = try {
        guarded(INVALID) {
            slideFile(slides.saved(context), index).takeIf { it.isFile && completePng(it) }?.let(::decode)
        }
    } catch (_: IOException) {
        null
    }

    /** 只在所有文件都存在时发布，旧相册在设置写入成功之后才清理。 */
    fun commitSlides(context: Context, slides: WallpaperSlides): Unit = guarded("保存轮播失败，请重新选择照片") {
        val dir = slides.staging(context)
        for (index in 0 until slides.count) {
            val file = slideFile(dir, index)
            if (!file.isFile || !completePng(file)) throw Failure("暂存照片已失效，请重新选择")
        }
        if (!dir.renameTo(slides.saved(context))) throw Failure("无法保存轮播，原壁纸已保留")
    }

    @Synchronized
    fun clear(context: Context): Unit = guarded("清除壁纸失败，请稍后重试") {
        val file = image(context)
        if (file.exists() && !file.delete()) throw Failure("无法清除壁纸，请稍后重试")
    }
}
