package com.beichen.guider.update

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    private val local = ApkIdentity(APP_ID, 162, "1.5.40", RELEASE_SHA256)
    private val data = "test APK".toByteArray()
    private val release = Release(Channel.STABLE, 0, 163, "1.0.0", data.hexSha256(), data.size.toLong())

    private fun manifest(r: Release = release) = JSONObject()
        .put("schema", 1).put("channel", r.channel.id).put("available", true)
        .put("versionCode", r.code).put("versionName", r.name).put("size", r.size)
        .put("sha256", r.sha256.lowercase()).put("url", r.url)

    @Test fun emptyChannelsAreNormalEvenOnOldDebugBuilds() {
        for (channel in Channel.entries) {
            val json = """{"schema":1,"channel":"${channel.id}","available":false,"versionCode":0}"""
            val next = UpdatePolicy.parse(json, channel)
            assertNull(next)
            assertEquals(Decision.EMPTY, UpdatePolicy.decide(local.copy(signer = null), 0, next))
        }
    }

    @Test fun publishContractAndCrossChannelUpgrade() {
        assertEquals("https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/stable.json", Channel.STABLE.manifest)
        assertEquals("https://cnb.cool/OnStepGuider/releases/-/releases/download/v1.0.0/OnStepGuider-v1.0.0.apk", release.url)
        val beta = release.copy(channel = Channel.BETA, name = "1.5.41-rc.1")
        assertEquals("https://cnb.cool/OnStepGuider/beta/-/releases/download/v1.5.41-rc.1/OnStepGuider-v1.5.41-rc.1.apk", beta.url)
        for (item in listOf(release, beta, release.copy(name = "1.6.0"))) {
            val next = UpdatePolicy.parse(manifest(item).toString(), item.channel)
            assertEquals(item, next)
            assertEquals(Decision.UPDATE, UpdatePolicy.decide(local, 0, next))
            UpdatePolicy.verifyArchive(local, 0, item, local.copy(code = item.code, name = item.name))
        }
        assertEquals(Decision.UPDATE, UpdatePolicy.decide(local.copy(code = 1), 0, release.copy(code = 2)))
    }

    @Test fun betaSeriesRenumberingKeepsInstalledUsersOnTheUpgradePath() {
        val installed = local.copy(name = "1.5.40-beta.3", code = 166)
        val beta = release.copy(channel = Channel.BETA, name = "0.1.0", code = 167)
        val next = checkNotNull(UpdatePolicy.parse(manifest(beta).toString(), Channel.BETA))
        assertEquals("https://cnb.cool/OnStepGuider/beta/-/releases/download/v0.1.0/OnStepGuider-v0.1.0.apk", next.url)
        assertEquals(Decision.UPDATE, UpdatePolicy.decide(installed, 0, next))
        UpdatePolicy.verifyArchive(installed, 0, next, installed.copy(name = next.name, code = next.code))
        assertEquals(Decision.OLD_CODE, UpdatePolicy.decide(installed, 0, next.copy(code = installed.code)))
    }

    @Test fun releaseNotesArePlainTextAndDoNotChangeTheUpdateIdentity() {
        val notes = "相机暗场校正\n支持离线查看本版更新。"
        for (channel in Channel.entries) {
            val item = release.copy(channel = channel)
            val json = manifest(item).put("releaseNotes", "\uFEFF  相机暗场校正 \r\n \r\n支持离线查看本版更新。\n")
            val parsed = checkNotNull(UpdatePolicy.parse(json.toString(), channel))
            assertEquals(item.copy(releaseNotes = notes), parsed)
            assertFalse(UpdatePolicy.notify(parsed, item.key, manual = false))
            assertEquals(Decision.UPDATE, UpdatePolicy.decide(local, 0, parsed))
            assertThrows(IllegalArgumentException::class.java) {
                UpdatePolicy.parse(json.put("url", "https://example.org/app.apk").toString(), channel)
            }
        }
    }

    @Test fun optionalNotesMayBeMissingMalformedOrTooLarge() {
        for (value in listOf(null, JSONObject.NULL, 3, JSONObject(), " \t\n", "星".repeat(1366))) {
            val json = manifest().put("releaseNotes", value)
            assertEquals(release, UpdatePolicy.parse(json.toString(), release.channel))
        }
        val limit = "光".repeat(1365) + "a"
        assertEquals(limit, UpdatePolicy.notes(limit))
    }

    @Test fun noDowngradeOrSignatureBypass() {
        assertEquals(Decision.CURRENT, UpdatePolicy.decide(local, 0, release.copy(code = 162, name = local.name)))
        assertEquals(Decision.OLD_CODE, UpdatePolicy.decide(local, 0, release.copy(code = 162)))
        val reset = release.copy(code = 1, generation = 1)
        assertEquals(reset, UpdatePolicy.parse(manifest(reset).put("generation", 1).toString(), Channel.STABLE))
        assertEquals(Decision.OLD_CODE, UpdatePolicy.decide(local, 0, reset))
        assertEquals(Decision.OLD_GENERATION, UpdatePolicy.decide(local.copy(code = 1), 1, release))
        for (signer in listOf("debug", null)) {
            assertEquals(Decision.SIGNATURE, UpdatePolicy.decide(local.copy(signer = signer), 0, release))
        }
        val valid = local.copy(code = release.code, name = release.name)
        for (bad in listOf(valid.copy(id = "another.app"), valid.copy(name = "9.0"),
            valid.copy(code = 164), valid.copy(signer = "debug"), valid.copy(signer = null))) {
            assertThrows(UpdateFailure::class.java) { UpdatePolicy.verifyArchive(local, 0, release, bad) }
        }
        assertThrows(UpdateFailure::class.java) { UpdatePolicy.verifyArchive(local, 0, reset, valid.copy(code = 1)) }
        assertThrows(UpdateFailure::class.java) {
            UpdatePolicy.verifyArchive(local.copy(signer = "debug"), 0, release, valid.copy(signer = "debug"))
        }
    }

    @Test fun invalidManifestOrDownloadOriginStopsBeforeNetwork() {
        val badFields = listOf("schema" to 2, "channel" to "beta", "generation" to -1, "available" to "true",
            "versionCode" to 0, "versionCode" to 8.3, "size" to 0, "size" to "6", "size" to 600_000_000,
            "sha256" to "oops", "versionName" to "../1.0", "available" to false)
        for ((key, value) in badFields) {
            assertThrows(key, Exception::class.java) {
                UpdatePolicy.parse(manifest().put(key, value).toString(), Channel.STABLE)
            }
        }
        for (url in listOf(release.url.replace("https:", "http:"), release.url.replace(".cool", ".cool.evil.test"),
            release.url.replace("releases/", "beta/"), release.url + "?target=evil", release.url + "#x",
            release.url.replace("/v1", "/%2e%2e/v1"), release.url.replace("v1.0", "v0.1"))) {
            assertThrows(IllegalArgumentException::class.java) {
                UpdatePolicy.parse(manifest().put("url", url).toString(), Channel.STABLE)
            }
        }
        assertThrows(Exception::class.java) { UpdatePolicy.parse("{}", Channel.STABLE) }
        assertThrows(Exception::class.java) { UpdatePolicy.parse("not json", Channel.STABLE) }
        assertThrows(Exception::class.java) { UpdatePolicy.parse(manifest().toString() + "{}", Channel.STABLE) }
    }

    @Test fun allowOnlyCnbAssetRedirect() {
        assertEquals("asset.cnb.cool", UpdatePolicy.assetRedirect("https://asset.cnb.cool/assets/a?token=1").host)
        for (url in listOf("http://asset.cnb.cool/a", "//asset.cnb.cool/a", "https://asset.cnb.cool.evil.test/a",
            "https://evil@asset.cnb.cool/a", "https://asset.cnb.cool:443/a", "https://asset.cnb.cool/a#x")) {
            assertThrows(Exception::class.java) { UpdatePolicy.assetRedirect(url) }
        }
    }

    @Test fun ignoreIsPerArtifactManualCheckAlwaysWins() {
        assertFalse(UpdatePolicy.notify(release, release.key, false))
        assertTrue(UpdatePolicy.notify(release, release.key, true))
        for (different in listOf(release.copy(generation = 1), release.copy(channel = Channel.BETA),
            release.copy(code = 164), release.copy(sha256 = "other"))) {
            assertTrue(UpdatePolicy.notify(different, release.key, false))
        }
        assertFalse(UpdatePolicy.shouldCheck(true, false, 0, 1))
        assertFalse(UpdatePolicy.shouldCheck(false, true, 0, 1))
        assertFalse(UpdatePolicy.shouldCheck(true, true, 1, 86_400_000))
        assertTrue(UpdatePolicy.shouldCheck(true, true, 1, 86_400_001))
        assertTrue(UpdatePolicy.shouldCheck(true, true, 2, 1))
    }

    @Test fun corruptedCancelledAndRejectedFilesAreNeverShared() {
        val dir = Files.createTempDirectory("apk-check").toFile()
        try {
            for (bad in listOf(data.drop(1).toByteArray(), data + 1.toByte(), ByteArray(data.size))) {
                assertThrows(UpdateFailure::class.java) {
                    stageApk(dir, release, bad.inputStream(), { fail("reached package check") }, {})
                }
            }
            assertThrows(UpdateFailure::class.java) {
                stageApk(dir, release, data.inputStream(), { throw UpdateFailure("wrong signature") }, {})
            }
            assertThrows(CancellationException::class.java) {
                stageApk(dir, release, data.inputStream(), {}, { throw CancellationException() })
            }
            assertTrue(dir.walk().none { it.isFile })
            var count = 0L
            val apk = stageApk(dir, release, data.inputStream(), { assertArrayEquals(data, it.readBytes()) }, { count = it })
            assertEquals(File(dir, "verified"), apk.parentFile)
            assertEquals(release.size, count)
            apk.writeBytes(ByteArray(data.size))
            assertThrows(UpdateFailure::class.java) { apk.inputStream().use { verifyBytes(it, release) } }
        } finally {
            dir.deleteRecursively()
        }
    }
}
