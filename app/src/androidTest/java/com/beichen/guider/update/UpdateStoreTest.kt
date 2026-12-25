package com.beichen.guider.update

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UpdateStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = UpdateStore(context)

    @Test fun realPackageAndCertificateCanBeReadAndDebugIsRejected() {
        val local = store.installed()
        assertEquals(APP_ID, local.id)
        assertEquals(64, local.signer?.length)
        assertEquals(local, store.archive(File(context.applicationInfo.sourceDir)))
        assertNotEquals(RELEASE_SHA256, local.signer)
        val offer = Release(Channel.STABLE, store.generation, local.code + 1, "1.0", "A".repeat(64), 1)
        assertEquals(Decision.SIGNATURE, UpdatePolicy.decide(local, store.generation, offer))
    }

    @Suppress("DEPRECATION")
    @Test fun onlyVerifiedFolderCanBeSharedAndGrantIsReadOnly() {
        val dir = File(context.cacheDir, "updates/verified").apply { mkdirs() }
        val file = File.createTempFile("sample", ".apk", dir)
        try {
            file.writeBytes(byteArrayOf(1, 2))
            assertThrows(UpdateFailure::class.java) { store.archive(file) }
            assertThrows(IllegalArgumentException::class.java) { store.installer(File(context.cacheDir, "unverified.apk")) }
            val intent = store.installer(file)
            assertEquals(Intent.ACTION_INSTALL_PACKAGE, intent.action)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            assertEquals("content", intent.data?.scheme)
            assertEquals("$APP_ID.updates", intent.data?.authority)
            assertArrayEquals(file.readBytes(), context.contentResolver.openInputStream(intent.data!!)!!.use { it.readBytes() })
            if (android.os.Build.VERSION.SDK_INT >= 26)
                assertEquals("package:$APP_ID", store.permissionIntent().dataString)
        } finally {
            file.delete()
        }
    }
}
