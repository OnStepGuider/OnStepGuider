package com.beichen.guider.storage

import com.beichen.guider.link.PtpPhotoFiles
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoFoldersTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun newAndLegacyPreferencesKeepAllThreeOriginalSlots() {
        val legacy = setOf("active", "tree_3", "label_3", "tree_1", "label_1")
        for (keys in listOf(emptySet(), legacy, legacy + "tree_2")) {
            val ids = photoSlotIds(keys)
            assertEquals(listOf(1, 2, 3), ids)
            assertEquals(4, nextPhotoSlot(ids))
        }
    }

    @Test fun onlyCanonicalPositiveTreeKeysAddSlots() {
        val keys = setOf(
            "active", "4", "label_4", "tree_", "tree_0", "tree_-4", "tree_+4", "tree_04",
            "tree_ 4", "tree_4 ", "tree_4.0", "tree_4_backup", "old_tree_4", "TREE_4",
            "tree_abc", "tree_2147483648", "tree_7", "label_7",
        )
        val ids = photoSlotIds(keys)
        assertEquals(listOf(1, 2, 3, 7), ids)
        assertEquals(4, nextPhotoSlot(ids))
    }

    @Test fun additionalSlotsAreSortedNumericallyAcrossTwoDigitIds() {
        val keys = (12 downTo 1).map { "tree_$it" }.toSet()
        val ids = photoSlotIds(keys)
        assertEquals((1..12).toList(), ids)
        assertEquals(13, nextPhotoSlot(ids))
    }

    @Test fun removingMiddleSlotsKeepsLaterIdsAndReusesTheLowestGapFirst() {
        val keys = (4..9).map { "tree_$it" }.toMutableSet()
        keys.remove("tree_5")
        keys.remove("tree_8")
        val ids = photoSlotIds(keys)
        assertEquals(listOf(1, 2, 3, 4, 6, 7, 9), ids)
        assertEquals(5, nextPhotoSlot(ids))
        keys += "tree_5"
        assertEquals(8, nextPhotoSlot(photoSlotIds(keys)))
        keys += "tree_8"
        assertEquals(10, nextPhotoSlot(photoSlotIds(keys)))
    }

    @Test fun volumeNamesAreReadableAndProviderIdsAreOpaque() {
        val external = "com.android.externalstorage.documents"
        assertEquals("内部存储/Pictures/M42", folderLabel(external, "primary:Pictures/M42", "M42"))
        assertEquals("ABCD-1234/观测", folderLabel(external, "ABCD-1234:观测", "观测"))
        assertEquals("夜空", folderLabel("test.provider", "secret-id:234", "夜空"))
        assertTrue(canPreviewPhoto("夜空.JPEG"))
        assertFalse(canPreviewPhoto("X.JPG.part"))
        assertFalse(canPreviewPhoto("Y.fits"))
    }

    @Test fun readbackChecksAllBytesIncludingTailAndRejectsEmptyFiles() {
        val original = ByteArray(131077) { (it * 71).toByte() }
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(original)
        assertEquals(original.size.toLong(), verifyPhoto(original.inputStream(), hash))
        for (bad in listOf(original.copyOf(original.size - 1), original + 1.toByte(),
            original.clone().apply { this[65537]++ }, ByteArray(0))) {
            assertTrue(runCatching { verifyPhoto(bad.inputStream(), hash) }.isFailure)
        }
        assertTrue(runCatching { verifyPhoto(ByteArrayInputStream(ByteArray(0)), digest.digest()) }.isFailure)
    }

    @Test fun releasingCameraBufferRequiresThatTheSavedPhotoStillMatches() {
        val bytes = ByteArray(100000) { it.toByte() }
        val file = PtpPhotoFiles.save(temp.root, bytes)
        val saved = PhonePhoto.local(file)
        assertTrue(PtpPhotoFiles.matches(saved, bytes))
        file.appendBytes(byteArrayOf(2))
        assertFalse(PtpPhotoFiles.matches(saved, bytes))
        file.writeBytes(bytes.clone().apply { this[lastIndex]++ })
        assertFalse(PtpPhotoFiles.matches(saved, bytes))
        assertTrue(file.delete())
        assertFalse(PtpPhotoFiles.matches(saved, bytes))
    }
}
