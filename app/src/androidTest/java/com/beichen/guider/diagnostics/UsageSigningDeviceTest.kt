package com.beichen.guider.diagnostics

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.R
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

@RunWith(AndroidJUnit4::class)
class UsageSigningDeviceTest {
    @Test fun consentCreatesAnIdentityAndRevocationRemovesKeyAndPendingQueue() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val origin = context.getString(R.string.feedback_origin)
        val file = context.noBackupFilesDir.resolve("device-usage.json")
        assumeTrue(origin == "https://feedback.invalid" && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeTrue(!file.exists() && !file.resolveSibling("device-usage.json.bak").exists())
        val prefs = Prefs(context)
        val answered = prefs.usagePromptAnswered
        fun waitFor(enabled: Boolean) = runBlocking {
            withTimeout(10_000) { EquipmentUsage.status.first { it.ready && it.enabled == enabled } }
        }
        fun enable(): UsageBatch {
            EquipmentUsage.enable(true)
            assertEquals(1, waitFor(true).pending)
            val now = System.currentTimeMillis()
            return UsageJournal.restore(origin, "test", 35, file.readBytes(), now)!!.next(now)!!
        }
        EquipmentUsage.init(context)
        try {
            assertEquals(0, waitFor(false).pending)
            val first = enable()
            val publicKey = UsageSigning.sign(first).json().getString("publicKey")
            val manual = EquipmentUsage.report(context, BugCategory.OTHER, "test", emptyMap(), false).json()
            assertFalse(manual.has("publicKey") || manual.has("signature") || manual.has("install"))
            EquipmentUsage.enable(false)
            assertEquals(0, waitFor(false).pending)
            assertFalse(file.exists())
            assertTrue(runCatching { UsageSigning.sign(first) }.isFailure)
            val again = enable()
            assertNotEquals(publicKey, UsageSigning.sign(again).json().getString("publicKey"))
        } finally {
            EquipmentUsage.enable(false)
            waitFor(false)
            prefs.usagePromptAnswered = answered
        }
    }

    @Test fun installedKeySurvivesQueueRestoreAndDeletionPreventsSigning() {
        val now = System.currentTimeMillis()
        val origin = "https://feedback.invalid"
        val journal = UsageJournal(origin, "test", 35)
        val key = EquipmentKey("PTP", "MAIN", 0x04cb, 0x02dd)
        journal.record(key, EquipmentUsage.Stage.OPEN, now)
        journal.record(key, EquipmentUsage.Stage.CONNECTED, now)
        val batch = journal.next(now)!!
        try {
            UsageSigning.create(journal.install)
            val first = UsageSigning.sign(batch).json()
            val restart = UsageJournal.restore(origin, "next", 36, journal.encode(), now)!!
            val envelope = UsageSigning.sign(restart.next(now)!!).json()
            assertEquals(first.getString("publicKey"), envelope.getString("publicKey"))
            assertFalse(envelope.toString().contains(journal.install))
            val payload = envelope.getString("payload")
            assertEquals(batch.id, JSONObject(payload).getString("id"))
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(
                Base64.decode(envelope.getString("publicKey"), Base64.DEFAULT)))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(("OnStepGuider /v1/usage schema=3\n" + payload).toByteArray())
            assertTrue(verifier.verify(Base64.decode(envelope.getString("signature"), Base64.DEFAULT)))
            // Optional local interoperability check, with a disposable test key and synthetic data only.
            if (InstrumentationRegistry.getArguments().getString("exportUsageFixture") == "true") {
                val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
                cache.resolve("usage-fixture.json").writeText(envelope.toString())
            }
        } finally {
            UsageSigning.remove(journal.install)
        }
        assertTrue(runCatching { UsageSigning.sign(batch) }.isFailure)
    }
}
