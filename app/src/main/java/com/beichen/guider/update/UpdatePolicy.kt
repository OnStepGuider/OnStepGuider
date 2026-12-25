package com.beichen.guider.update

import org.json.JSONObject
import org.json.JSONTokener
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest

internal const val APP_ID = "com.beichen.guider"
internal const val RELEASE_SHA256 = "EC517C13D21DE15ECB60F8C13D5BDB788A66DB189B7AB95AC77326898A4B36DE"
private const val CNB = "https://cnb.cool/OnStepGuider"
private const val MAX_APK_BYTES = 512L * 1024 * 1024
private const val MAX_NOTES_BYTES = 4096

internal enum class Channel(val id: String, val title: String, val repo: String) {
    STABLE("stable", "正式版", "releases"), BETA("beta", "测试版", "beta");

    val manifest get() = "$CNB/api/-/git/raw/main/app/$id.json"
    fun apkUrl(name: String) = "$CNB/$repo/-/releases/download/v$name/OnStepGuider-v$name.apk"
}

internal data class Release(
    val channel: Channel, val generation: Int, val code: Long, val name: String,
    val sha256: String, val size: Long, val releaseNotes: String = "",
) {
    val url get() = channel.apkUrl(name)
    val key get() = "${channel.id}/$generation/$code/$sha256"
}

internal data class ApkIdentity(val id: String, val code: Long, val name: String, val signer: String?)

internal enum class Decision { EMPTY, CURRENT, UPDATE, OLD_CODE, SIGNATURE, OLD_GENERATION }

internal class UpdateFailure(message: String) : Exception(message)

internal object UpdatePolicy {
    private val version = Regex("""[0-9]+(?:\.[0-9]+)*(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?""")
    private val digest = Regex("[A-Fa-f0-9]{64}")

    // Optional, display-only metadata. An old or malformed notes field must not block a valid update.
    fun notes(value: Any?): String {
        if (value !is String || value.length > MAX_NOTES_BYTES ||
            value.toByteArray().size > MAX_NOTES_BYTES) return ""
        return value.removePrefix("\uFEFF").lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun JSONObject.integer(key: String): Long = when (val n = get(key)) {
        is Int -> n.toLong()
        is Long -> n
        else -> throw IllegalArgumentException(key)
    }

    // Only the exact URL emitted by tools/cnb/publish.py is allowed. Never open a URL from arbitrary JSON.
    fun parse(json: String, channel: Channel): Release? {
        val tokens = JSONTokener(json)
        val obj = tokens.nextValue()
        require(obj is JSONObject && tokens.nextClean() == '\u0000')
        require(obj.integer("schema") == 1L && obj.get("channel") == channel.id)
        val generation = if (obj.has("generation")) obj.integer("generation") else 0L
        require(generation in 0..Int.MAX_VALUE.toLong())
        val code = obj.integer("versionCode")
        val available = obj.get("available")
        require(available is Boolean)
        if (!available) {
            require(code == 0L)
            return null
        }
        val name = obj.get("versionName") as? String
        val hash = obj.get("sha256") as? String
        val size = obj.integer("size")
        require(code in 1..2_100_000_000L && size in 1..MAX_APK_BYTES)
        require(name != null && name.length in 1..80 && name.matches(version))
        require(hash != null && hash.matches(digest))
        require(obj.get("url") == channel.apkUrl(name))
        return Release(channel, generation.toInt(), code, name, hash.uppercase(), size,
            notes(obj.opt("releaseNotes")))
    }

    // CNB issues a short-lived signed redirect for release assets. Do not redirect manifest requests.
    fun assetRedirect(location: String): URI {
        val uri = URI(location)
        require(uri.scheme == "https" && uri.rawAuthority == "asset.cnb.cool" &&
            !uri.rawPath.isNullOrEmpty() && uri.rawFragment == null)
        return uri
    }

    fun decide(installed: ApkIdentity, generation: Int, next: Release?): Decision = when {
        next == null -> Decision.EMPTY
        next.generation < generation -> Decision.OLD_GENERATION
        installed.id != APP_ID || installed.signer != RELEASE_SHA256 -> Decision.SIGNATURE
        next.code > installed.code -> Decision.UPDATE
        next.code == installed.code && next.name == installed.name && next.generation == generation -> Decision.CURRENT
        else -> Decision.OLD_CODE
    }

    fun verifyArchive(installed: ApkIdentity, generation: Int, next: Release, archive: ApkIdentity) {
        if (decide(installed, generation, next) != Decision.UPDATE ||
            archive.id != APP_ID || archive.code != next.code || archive.name != next.name ||
            archive.signer != RELEASE_SHA256
        ) throw UpdateFailure("安装包的包名、版本或签名不匹配，已停止安装。")
    }

    fun shouldCheck(auto: Boolean, idle: Boolean, last: Long, now: Long): Boolean =
        auto && idle && (last <= 0 || now < last || now - last >= 24L * 60 * 60 * 1000)

    fun notify(next: Release, ignored: String?, manual: Boolean) = manual || ignored != next.key
}

internal fun ByteArray.hexSha256() = MessageDigest.getInstance("SHA-256").digest(this).hex()
private fun ByteArray.hex() = joinToString("") { "%02X".format(it) }

/** Shared by streaming download and the final verification after visiting system settings. */
internal fun verifyBytes(
    input: InputStream, release: Release, output: OutputStream? = null, progress: (Long) -> Unit = {},
) {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n == -1) break
        total += n
        if (total > release.size) throw UpdateFailure("安装包超出清单大小，下载已停止。")
        hash.update(buffer, 0, n)
        output?.write(buffer, 0, n)
        progress(total)
    }
    if (total != release.size || hash.digest().hex() != release.sha256)
        throw UpdateFailure("安装包大小或 SHA-256 校验失败，请重新下载。")
}
