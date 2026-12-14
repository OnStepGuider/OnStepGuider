package com.beichen.guider.polar

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 精简深星表的下载与本地管理。
 *
 * 三点极轴对准的真实解析（plate solve）需要一份到约 10 等的星表；
 * App 内置星表仅 227 颗亮星，不够用。本管理器负责把外部星表文件下载到
 * 应用私有目录，供后续 [CatalogPlateSolver] 读取。
 *
 * 下载地址通过 [DEFAULT_URL] 配置（编译期默认值），运行时也可由用户在界面上
 * 临时替换为任意直链。下载采用临时文件 + 原子改名，避免半截文件被当成有效星表。
 */
object StarCatalogManager {

    /** 星表直链默认值。拿到地址后填入此常量即可作为界面预填地址。 */
    const val DEFAULT_URL: String = ""

    private const val CATALOG_DIR = "catalog"
    private const val CATALOG_FILE = "stars_compact.csv"
    /** 小于此大小视为无效文件（防止把错误页 HTML 当成星表） */
    private const val MIN_VALID_BYTES = 1024L

    /** 进程内记住用户上次输入的地址，下次打开弹窗预填 */
    var lastUsedUrl: String = DEFAULT_URL

    data class CatalogState(
        val installed: Boolean,
        val bytes: Long,
        val file: File,
        val modifiedAt: Long,
    )

    data class DownloadResult(
        val ok: Boolean,
        val message: String,
        val bytes: Long = 0,
    )

    fun catalogFile(context: Context): File = File(File(context.filesDir, CATALOG_DIR), CATALOG_FILE)

    fun state(context: Context): CatalogState {
        val f = catalogFile(context)
        val len = if (f.exists()) f.length() else 0L
        return CatalogState(
            installed = f.exists() && len >= MIN_VALID_BYTES,
            bytes = len,
            file = f,
            modifiedAt = if (f.exists()) f.lastModified() else 0L,
        )
    }

    suspend fun download(
        context: Context,
        url: String,
        onProgress: (percent: Int) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return@withContext DownloadResult(false, "请先填写星表下载地址")
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)) {
            return@withContext DownloadResult(false, "地址需以 http:// 或 https:// 开头")
        }

        val target = catalogFile(context)
        val tmp = File(target.parentFile, target.name + ".part")
        var conn: HttpURLConnection? = null
        try {
            conn = URL(trimmed).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "OnStepGuider-StarCatalog/1.0")

            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext DownloadResult(false, "服务器返回 HTTP $code")
            }
            val total = conn.contentLengthLong
            target.parentFile?.mkdirs()
            if (tmp.exists()) tmp.delete()

            var written = 0L
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        if (total > 0) {
                            onProgress(((written * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                    out.flush()
                }
            }
            if (written < MIN_VALID_BYTES) {
                tmp.delete()
                return@withContext DownloadResult(false, "文件仅 ${formatSize(written)}，疑似无效星表，已丢弃")
            }
            // 原子替换：先删旧文件再改名；跨目录 rename 失败时退回复制
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            lastUsedUrl = trimmed
            onProgress(100)
            DownloadResult(true, "星表已保存：${formatSize(written)}", written)
        } catch (e: Exception) {
            tmp.delete()
            DownloadResult(false, "下载失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    fun delete(context: Context): Boolean {
        val f = catalogFile(context)
        return if (f.exists()) f.delete() else true
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
    }
}
