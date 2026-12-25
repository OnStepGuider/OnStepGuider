package com.beichen.guider.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import com.beichen.guider.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

class UpdateFileProvider : FileProvider()

@Suppress("DEPRECATION")
private fun PackageInfo.identity(): ApkIdentity {
    val signer = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    return ApkIdentity(packageName, PackageInfoCompat.getLongVersionCode(this), versionName.orEmpty(),
        signer?.singleOrNull()?.toByteArray()?.hexSha256())
}

internal class UpdateStore(private val context: Context) {
    private val pm = context.packageManager
    private val directory = File(context.cacheDir, "updates")
    val generation = context.resources.getInteger(R.integer.update_generation)

    @Suppress("DEPRECATION")
    private val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES

    fun installed() = pm.getPackageInfo(context.packageName, flags).identity()

    fun archive(file: File): ApkIdentity = pm.getPackageArchiveInfo(file.absolutePath, flags)?.identity()
        ?: throw UpdateFailure("无法读取 APK 或签名，已停止安装。")

    private fun <T> read(uri: URI, allowAssetRedirect: Boolean, block: (InputStream, Long) -> T): T {
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 8_000
            connection.readTimeout = if (allowAssetRedirect || uri.host == "asset.cnb.cool") 20_000 else 8_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Cache-Control", "no-cache")
            val status = connection.responseCode
            if (allowAssetRedirect && status in listOf(301, 302, 303, 307, 308)) {
                val to = connection.getHeaderField("Location") ?: throw UpdateFailure("下载地址缺失。")
                val target = try { UpdatePolicy.assetRedirect(to) } catch (_: Exception) {
                    throw UpdateFailure("下载来源未通过验证。")
                }
                connection.disconnect()
                return read(target, false, block)
            }
            if (status != 200) throw UpdateFailure("更新服务暂不可用（HTTP $status），请稍后再试。")
            return connection.inputStream.use { block(it, connection.contentLengthLong) }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun latest(channel: Channel): Release? {
        val job = currentCoroutineContext()
        // A process may have died between verification and the system reading the granted URI.
        val cutoff = System.currentTimeMillis() - 86_400_000L
        for (folder in listOf(directory, File(directory, "verified"))) {
            folder.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        }
        return read(URI(channel.manifest), false) { input, _ ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                job.ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                if (bytes.size() + n > 64 * 1024) throw UpdateFailure("更新清单过大。")
                bytes.write(buffer, 0, n)
            }
            try { UpdatePolicy.parse(bytes.toString("UTF-8"), channel) } catch (_: Exception) {
                throw UpdateFailure("更新清单格式、渠道或下载来源异常，已停止。")
            }
        }
    }

    suspend fun download(next: Release, progress: (Int) -> Unit): File {
        val job = currentCoroutineContext()
        val local = installed()
        if (UpdatePolicy.decide(local, generation, next) != Decision.UPDATE)
            throw UpdateFailure("当前签名或版本不支持覆盖安装。")
        if (StatFs(context.cacheDir.path).availableBytes < next.size) throw UpdateFailure("存储空间不足，请清理后重试。")
        var last = -1
        return read(URI(next.url), true) { input, size ->
            if (size >= 0 && size != next.size) throw UpdateFailure("服务器返回的安装包大小与清单不一致。")
            stageApk(directory, next, input, verify = { apk ->
                job.ensureActive()
                UpdatePolicy.verifyArchive(local, generation, next, archive(apk))
                job.ensureActive()
            }) { count ->
                job.ensureActive()
                val percent = (count * 100 / next.size).toInt()
                if (percent != last) {
                    last = percent
                    progress(percent)
                }
            }
        }
    }

    suspend fun recheck(next: Release, file: File) {
        val job = currentCoroutineContext()
        file.inputStream().use { input -> verifyBytes(input, next) { job.ensureActive() } }
        UpdatePolicy.verifyArchive(installed(), generation, next, archive(file))
    }

    fun needsPermission() = Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()

    fun permissionIntent(): Intent {
        if (Build.VERSION.SDK_INT < 26) throw UnsupportedOperationException()
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
    }

    @Suppress("DEPRECATION")
    fun installer(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        return Intent(Intent.ACTION_INSTALL_PACKAGE, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Keep partial and rejected files outside FileProvider's only shareable directory. */
internal fun stageApk(
    directory: File, next: Release, input: InputStream, verify: (File) -> Unit, progress: (Long) -> Unit,
): File {
    val ready = File(directory, "verified")
    if (!ready.isDirectory && !ready.mkdirs()) throw IOException("cache")
    val temp = File.createTempFile("download-", ".apk", directory)
    try {
        temp.outputStream().use { output -> verifyBytes(input, next, output, progress) }
        verify(temp)
        val result = File(ready, temp.name)
        if (!temp.renameTo(result)) throw IOException("cache")
        return result
    } finally {
        temp.delete()
    }
}
