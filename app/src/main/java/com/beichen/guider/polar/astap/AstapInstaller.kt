package com.beichen.guider.polar.astap

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** 下载与用户导入分开暂存。仅在整个官方 ZIP 通过验证且分区齐全后发布目录。 */
class AstapInstaller(private val root: File) {
    companion object {
        private val mutex = Mutex()
        internal fun responseOffset(code: Int, range: String?, offset: Long, size: Long): Long {
            if (code == 200) return 0
            if (code == 206 && range == "bytes $offset-${size - 1}/$size") return offset
            throw IOException("星库服务器未返回所需文件（HTTP $code）")
        }
    }

    private fun part(db: AstapDatabase) = File(root, db.zipName + ".part")
    private fun previous(db: AstapDatabase) = File(root, db.name + ".previous")
    fun downloaded(db: AstapDatabase) = part(db).length()

    internal suspend fun inspect(
        db: AstapDatabase, full: Boolean = false, progress: (String) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        mutex.withLock { inspectLocked(db, full, progress) }
    }

    private suspend fun inspectLocked(
        db: AstapDatabase, full: Boolean, progress: (String) -> Unit,
    ): LibraryState {
        val target = db.directory(root)
        val old = previous(db)
        // 若应用在替换目录的两次重命名之间退出，先找回旧目录。
        if (!target.exists() && old.isDirectory && !old.renameTo(target)) {
            throw IOException("无法恢复 ${db.name} 旧目录，请检查存储空间")
        }
        return db.integrity.check(db, target, full, progress)
    }

    suspend fun remove(db: AstapDatabase) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(previous(db).deleteRecursively() && db.directory(root).deleteRecursively()) { "无法移除星库" }
            val f = part(db)
            check(!f.exists() || f.delete()) { "无法清除暂存文件" }
        }
    }

    suspend fun install(
        db: AstapDatabase,
        openZip: (() -> InputStream)? = null,
        progress: (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(root.mkdirs() || root.isDirectory) { "无法创建星库目录" }
            if (inspectLocked(db, false, progress).usable) return@withLock
            val manual = openZip != null
            val archive = if (manual) File(root, "import.tmp") else part(db)
            val staging = File(root, "unpacking")
            check(staging.deleteRecursively()) { "无法清理旧的临时目录" }
            if (manual || archive.length() > db.bytes) archive.delete()
            val needed = db.bytes * 5 / 2 + 16_000_000L - archive.length()
            check(root.usableSpace >= needed) { "可用空间不足，至少需要 ${needed / 1_000_000 + 1} MB" }
            try {
                if (openZip != null) {
                    openZip().use { copy(it, archive, 0, db.bytes, "导入", progress) }
                } else if (archive.length() != db.bytes) {
                    download(db, archive, progress)
                }
                progress("校验 SHA-256…")
                if (!verify(archive, db)) {
                    archive.delete()
                    error("文件与 ${db.zipName} 不符，请选择对应的官方原版 ZIP")
                }
                progress("解压星库…")
                check(staging.mkdir()) { "无法创建临时目录" }
                unpack(archive, staging, db, progress)
                currentCoroutineContext().ensureActive()
                val target = db.directory(root)
                val old = previous(db)
                check(File(staging, db.sha256).createNewFile()) { "无法写入星库标记" }
                check(old.deleteRecursively() && (!target.exists() || target.renameTo(old))) {
                    "无法替换旧星库，已保留原文件"
                }
                if (!staging.renameTo(target)) {
                    if (old.exists()) old.renameTo(target)
                    error("星库安装失败，请检查可用空间")
                }
                old.deleteRecursively()
                part(db).delete()
            } finally {
                if (manual) archive.delete()
                staging.deleteRecursively()
            }
        }
    }

    private suspend fun download(db: AstapDatabase, target: File, progress: (String) -> Unit) {
        var lastError: IOException? = null
        for ((index, url) in db.urls.withIndex()) {
            currentCoroutineContext().ensureActive()
            val offset = target.length()
            if (offset == db.bytes) return
            progress("连接下载源 ${index + 1}/${db.urls.size}…")
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 12000
                connection.readTimeout = 20000
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "OnStepGuider/ASTAP")
                if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
                val start = responseOffset(connection.responseCode, connection.getHeaderField("Content-Range"), offset, db.bytes)
                if (connection.contentType?.contains("text/html") == true) throw IOException("下载源返回网页")
                connection.inputStream.use { copy(it, target, start, db.bytes, "下载", progress) }
                return
            } catch (e: IOException) {
                lastError = e
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("下载中断，已保留进度。可继续下载或导入官方 ZIP。\n${lastError?.message}")
    }

    private suspend fun copy(input: InputStream, file: File, start: Long, size: Long, label: String, progress: (String) -> Unit) {
        val buffer = ByteArray(128 * 1024)
        var total = start
        var last = -1L
        java.io.FileOutputStream(file, start > 0).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > size) throw IOException("文件过大，请核对所选星库")
                out.write(buffer, 0, n)
                val percent = total * 100 / size
                if (percent != last) {
                    progress("$label $percent%")
                    last = percent
                }
            }
        }
        if (total != size) throw IOException("文件不完整，请检查网络或 ZIP 版本")
    }

    private suspend fun verify(file: File, db: AstapDatabase): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        file.inputStream().use { stream ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == db.sha256
    }

    private suspend fun unpack(file: File, staging: File, db: AstapDatabase, progress: (String) -> Unit) {
        var count = 0
        ZipInputStream(file.inputStream().buffered(128 * 1024)).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val name = entry.name.substringAfterLast('/').lowercase()
                val tile = db.tile.matches(name)
                if (!tile && name != "acknowledgement of databases.txt") continue
                val output = File(staging, name)
                check(output.createNewFile()) { "星库分区重复" }
                output.outputStream().buffered().use { zip.copyTo(it, 64 * 1024) }
                check(output.length() > 0) { "星库文件为空" }
                if (tile && ++count % 25 == 0) progress("解压 ${count * 100 / db.count}%")
            }
        }
        check(count == db.count) { "星库缺少分区（$count/${db.count}）" }
    }
}
