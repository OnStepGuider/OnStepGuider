package com.beichen.guider.sky

import android.util.Log
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * DSS 深空影像 HiPS 瓦片缓存（移植自IndigoObservatory IndigoObservatory）。
 *
 * 星图 WebView 只访问 https://beichen.sky/，本类把 /hips/dss/... 的瓦片请求
 * 映射到应用私有缓存；命中缺失时联网从 CDS 拉取并落盘。引擎因此能像访问本地
 * 数据一样加载 DSSColor 巡天图，放大星云/星系时可见真实影像。
 */
class HipsTileCache(
    private val cacheRoot: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val inFlight = ConcurrentHashMap<String, ReentrantLock>()

    fun resolveCacheFile(relativePath: String): File? {
        val safe = normalizeRelativePath(relativePath) ?: return null
        return File(File(cacheRoot, SURVEY_ID), safe)
    }

    /** 命中缓存直接返回；否则联网下载（重复请求用锁合并）。失败返回 null，交由调用方 404。 */
    fun getOrFetch(relativePath: String): File? {
        val file = resolveCacheFile(relativePath) ?: return null
        if (file.isFile && file.length() > 0L) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val safe = normalizeRelativePath(relativePath) ?: return null
        val key = "$SURVEY_ID/$safe"
        val lock = inFlight.computeIfAbsent(key) { ReentrantLock() }
        lock.lock()
        try {
            if (file.isFile && file.length() > 0L) {
                file.setLastModified(System.currentTimeMillis())
                return file
            }
            val bytes = try {
                fetch("$BASE_URL/$safe")
            } catch (e: IOException) {
                Log.w(TAG, "fetch failed: $safe (${e.message})")
                null
            } ?: return null
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    file.writeBytes(bytes)
                    tmp.delete()
                }
            } catch (e: IOException) {
                tmp.delete()
                return null
            }
            enforceLimitLocked()
            return file
        } finally {
            lock.unlock()
            if (!lock.hasQueuedThreads()) inFlight.remove(key, lock)
        }
    }

    fun cacheSizeBytes(): Long =
        if (cacheRoot.isDirectory) cacheRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L

    fun clearCache() {
        if (cacheRoot.exists()) cacheRoot.deleteRecursively()
        cacheRoot.mkdirs()
    }

    private fun enforceLimitLocked() {
        if (!cacheRoot.isDirectory) return
        var total = cacheSizeBytes()
        if (total <= maxBytes) return
        val tiles = cacheRoot.walkTopDown()
            .filter { it.isFile && !isProtected(it.name) }
            .sortedBy { it.lastModified() }
            .toList()
        for (tile in tiles) {
            if (total <= maxBytes) break
            val len = tile.length()
            if (tile.delete()) total -= len
        }
    }

    private fun isProtected(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n == "properties" || n.endsWith(".txt")
    }

    private fun fetch(url: String): ByteArray? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "BeichenGuider/1.0")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TAG = "HipsTileCache"
        private const val SURVEY_ID = "dss"
        private const val BASE_URL = "https://alasky.cds.unistra.fr/DSS/DSSColor"
        const val DEFAULT_MAX_BYTES: Long = 300L * 1024L * 1024L
        const val CACHE_DIR_NAME = "hips-cache"

        fun create(cacheRoot: File): HipsTileCache {
            cacheRoot.mkdirs()
            return HipsTileCache(cacheRoot)
        }

        /** 从 /hips/dss/properties 这类路径中取出 dss 之后的相对路径。 */
        fun parsePath(path: String): String? {
            val marker = "/hips/$SURVEY_ID/"
            val i = path.indexOf(marker)
            if (i < 0) return null
            return normalizeRelativePath(path.substring(i + marker.length))
        }

        fun normalizeRelativePath(relative: String): String? {
            if (relative.isBlank()) return null
            val parts = relative.replace('\\', '/').split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            if (parts.any { it == "." || it == ".." || it.contains(':') }) return null
            return parts.joinToString("/")
        }

        fun mimeFor(relative: String): String = when {
            relative.endsWith(".webp", ignoreCase = true) -> "image/webp"
            relative.endsWith(".jpg", ignoreCase = true) ||
                relative.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
            relative.endsWith(".png", ignoreCase = true) -> "image/png"
            relative.substringAfterLast('/').equals("properties", ignoreCase = true) ||
                relative.endsWith(".txt", ignoreCase = true) -> "text/plain"
            else -> "application/octet-stream"
        }

        fun notFound(): android.webkit.WebResourceResponse =
            android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                emptyMap(), ByteArrayInputStream(ByteArray(0))
            )

        fun response(file: File, relative: String): android.webkit.WebResourceResponse =
            try {
                android.webkit.WebResourceResponse(
                    mimeFor(relative), null, FileInputStream(file)
                )
            } catch (e: IOException) {
                notFound()
            }
    }
}
