package com.beichen.guider.storage

import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.UvcMedia
import com.beichen.guider.camera.astro.AstroPhoto
import com.beichen.guider.camera.astro.MainExposure
import com.beichen.guider.camera.astro.saveFits
import com.beichen.guider.link.PtpPhotoFiles
import com.beichen.guider.link.SonyPhoneStorage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 只在显式授权两个测试目录的模拟器上运行，详见 docs/CI.md。 */
class PhotoFolderDeviceTest {
    @Test fun writeAndReadAcrossPersistedTrees() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("slotCheck") == "1" &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = app.contentResolver
        fun testFolder(slot: Int, suffix: String): PhotoFolder {
            val folder = requireNotNull(PhotoFolders.get(app, slot))
            assertEquals("com.android.externalstorage.documents", folder.tree.authority)
            assertEquals("primary:Pictures/OSGSlotTest$suffix", DocumentsContract.getTreeDocumentId(folder.tree))
            assertTrue(resolver.persistedUriPermissions.any {
                it.uri == folder.tree && it.isReadPermission && it.isWritePermission
            })
            folder.checkWritable()
            return folder
        }
        val a = testFolder(1, "A")
        val b = testFolder(2, "B")
        val initial = PhotoFolders.active(app)
        check(initial in 0..2)
        val created = mutableListOf<Uri>()
        try {
            PhotoFolders.select(app, 1)
            assertEquals(a.tree, PhotoFolders.current(app)?.tree)
            assertThrows(IllegalStateException::class.java) { PhotoFolders.bind(app, 2, a.tree) }
            assertEquals(b.tree, PhotoFolders.get(app, 2)?.tree)

            val id = UUID.randomUUID().toString()
            val jpeg = UvcMedia.jpeg(app, a, ByteArray(16 * 16 * 3 / 2) { 120 }, 16, 16)
            created += jpeg.uri
            val bytes = resolver.openInputStream(jpeg.uri)!!.use { it.readBytes() }
            assertTrue(bytes.size > 100)
            val sony = SonyPhoneStorage(app) { out, expected -> out.write(bytes); expected == bytes.size }
            assertTrue(sony.canSave())
            PhotoFolders.select(app, 2)
            val info = ByteBuffer.allocate(53).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(4, 0x3801).putInt(8, bytes.size).array()
            val sonyPhoto = requireNotNull(sony.receive(info))
            created += Uri.parse(sonyPhoto.uri)
            val aImages = a.images()
            assertTrue(aImages.any { it.uri == jpeg.uri })
            assertTrue(PtpPhotoFiles.matches(aImages.single { it.uri.toString() == sonyPhoto.uri }, bytes))

            val target = requireNotNull(PhotoFolders.current(app))
            assertEquals(b.tree, target.tree)
            repeat(2) {
                val saved = target.save("$id.jpg", "image/jpeg") { it.write(bytes) }
                created += saved.uri
                assertTrue(PtpPhotoFiles.matches(saved, bytes))
            }
            assertThrows(IllegalStateException::class.java) {
                target.save("${id}_failed.jpg", "image/jpeg") { it.write(bytes); error("模拟中断") }
            }
            assertEquals(2, b.images().count { it.name.startsWith(id) })
            val fits = AstroPhoto(ByteArray(32), 4, 4, true, null, System.currentTimeMillis())
                .saveFits(app, "TEST", MainExposure(1000, 1, 1), target)
            val fitsUri = DocumentsContract.buildDocumentUriUsingTree(b.tree,
                DocumentsContract.getTreeDocumentId(b.tree) + "/" + fits.substringAfterLast('/'))
            created += fitsUri
            val data = resolver.openInputStream(fitsUri)!!.use { it.readBytes() }
            assertEquals(5760, data.size)
            assertEquals("SIMPLE", String(data, 0, 6, Charsets.US_ASCII))
            PhotoFolders.select(app, 0)
            assertNull(PhotoFolders.current(app))
            assertEquals(created.size, created.toSet().size)
        } finally {
            created.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            PhotoFolders.select(app, initial)
        }
    }
}
