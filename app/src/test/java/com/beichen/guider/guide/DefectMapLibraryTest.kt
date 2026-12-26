package com.beichen.guider.guide

import com.beichen.guider.camera.DarkSource
import com.beichen.guider.guide.DarkFrameManager.Key
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32

class DefectMapLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = Key(640, 480, 2000, 120, 1, 12, "camera-A", "导星镜/北辰")
    private fun map(key: Key = base, created: Long = 42L) =
        DefectMap(key, intArrayOf(0, 452), intArrayOf(155, key.width * key.height - 1), 9, 14, created)
    private fun fresh() = DefectMapLibrary(tmp.root)
    private fun onlyFile() = tmp.root.walkTopDown().single { it.isFile }

    @Test fun reloadsBothListsAndKeepsTheBuildParametersWhenExposureAndGainChange() {
        val first = fresh()
        assertNull(first.select(base))
        assertTrue(first.store(map()))
        val other = base.copy(exposureMs = 500, gain = 100)
        assertNotNull(first.selected(other))
        val restarted = fresh()
        assertNull(restarted.selected(base))
        val found = checkNotNull(restarted.select(other))
        assertEquals(base, found.key)
        assertEquals(42L, found.createdAt)
        assertEquals(9, found.hotAggression)
        assertEquals(14, found.coldAggression)
        assertArrayEquals(map().hot, found.hot)
        assertArrayEquals(map().cold, found.cold)
        assertSame(found, restarted.selected(base))
        assertSame(found, restarted.select(base))
        assertFalse(onlyFile().name.contains(base.darkSource))
    }

    @Test fun missingAndPresentMapsAreIsolatedAcrossDevicesProfilesAndFormats() {
        val lib = fresh()
        assertTrue(lib.store(map()))
        val others = listOf(base.copy(width = 641), base.copy(height = 481), base.copy(bin = 2),
            base.copy(wideBits = 0), base.copy(wideBits = 14), base.copy(darkSource = "camera-B"),
            base.copy(profile = ""), base.copy(profile = "../导星镜 B"))
        for (key in others) {
            assertNull(lib.selected(key))
            assertNull(lib.select(key))
            assertTrue(lib.store(map(key)))
            assertEquals(key, lib.select(key)?.key)
        }
        assertTrue(lib.remove(map()))
        val reader = fresh()
        assertNull(reader.select(base))
        for (key in others) assertEquals(key, reader.select(key)?.key)
    }

    @Test fun replacementSurvivesStaleDeletionAndOnlyTheLatestMapCanBeRemoved() {
        val lib = fresh()
        val old = map()
        val newer = map(base.copy(gain = 300), 43L)
        assertTrue(lib.store(old))
        assertTrue(lib.store(newer))
        assertFalse(lib.remove(old))
        assertEquals(43L, lib.selected(base)?.createdAt)
        val reloaded = checkNotNull(fresh().select(base))
        assertEquals(43L, reloaded.createdAt)
        assertTrue(lib.remove(reloaded))
        assertNull(lib.selected(base))
        assertNull(lib.select(base))
        assertNull(fresh().select(base))
    }

    @Test fun noSerialIsConfinedToTheSessionAndNoSourceOrNoDefectsCannotReplaceAValidMap() {
        val data = tmp.newFolder("data")
        val cache = tmp.newFolder("cache")
        val lib = DefectMapLibrary(data, cache)
        val session = base.copy(darkSource = DarkSource.temporary())
        assertTrue(lib.store(map(session)))
        assertTrue(data.listFiles().orEmpty().isEmpty())
        assertTrue(cache.walkTopDown().any { it.isFile })
        assertNull(DefectMapLibrary(data, cache).select(session.copy(darkSource = DarkSource.temporary())))
        assertNull(lib.select(base.copy(darkSource = "")))
        assertFalse(lib.store(map(base.copy(darkSource = " "))))
        assertTrue(lib.store(map()))
        assertFalse(lib.store(DefectMap(base, intArrayOf(), intArrayOf(), 10, 10, 44L)))
        assertFalse(lib.store(map(base.copy(exposureMs = 0))))
        assertFalse(lib.store(map(created = -1L)))
        assertEquals(42L, DefectMapLibrary(data, cache).select(base)?.createdAt)
    }

    @Test fun withoutASeparateSessionCacheTemporaryMapsNeverReachPersistentStorage() {
        val lib = fresh()
        val key = base.copy(darkSource = DarkSource.temporary())
        assertTrue(lib.store(map(key)))
        assertNotNull(lib.select(key.copy(exposureMs = 300)))
        assertFalse(tmp.root.walkTopDown().any { it.isFile })
        assertNull(fresh().select(key))
        assertTrue(lib.remove(map(key)))
        assertNull(lib.select(key))
    }

    @Test fun changingExposureDoesNotRetryAMissingMapOnEveryFrame() {
        val first = fresh()
        assertNull(first.select(base))
        // 模拟一次外部写入。当前模式应仍命中缺档缓存，切换采集模式时再读盘。
        assertTrue(fresh().store(map()))
        assertNull(first.select(base.copy(exposureMs = 500, gain = 300)))
        assertNull(first.select(base.copy(bin = 2)))
        assertNotNull(first.select(base))
    }

    @Test fun rejectsDamageWrongDeviceOutOfBoundsAndOversizedCountsBeforeAllocation() {
        assertTrue(fresh().store(map()))
        val file = onlyFile()
        val good = file.readBytes()
        fun rejects(bytes: ByteArray) {
            file.writeBytes(bytes)
            assertNull(fresh().select(base))
        }
        rejects(good.copyOf(good.size - 1))
        rejects(good + 0.toByte())
        rejects(good.clone().apply { this[0] = 0 })
        rejects(good.clone().apply { this[lastIndex - 4] = 0 })
        // 文件尾部是两组数量、四个像素下标、CRC。重算校验值，单独验证结构检查。
        fun edited(fromEnd: Int, value: Int) = good.clone().also { bytes ->
            val buf = ByteBuffer.wrap(bytes)
            buf.putInt(bytes.size - fromEnd, value)
            val crc = CRC32().apply { update(bytes, 0, bytes.size - 4) }
            buf.putInt(bytes.size - 4, crc.value.toInt())
        }
        rejects(edited(28, Int.MAX_VALUE))
        rejects(edited(24, -1))
        rejects(edited(36, 101))
        rejects(edited(44, -1))
        rejects(edited(8, base.width * base.height))
        rejects(edited(16, 0))
        rejects(edited(12, 452))
        file.writeBytes(good)
        val other = base.copy(darkSource = "other")
        assertTrue(fresh().store(map(other)))
        val wrong = tmp.root.walkTopDown().single { it.isFile && it != file }
        rejects(wrong.readBytes())
    }

    @Test fun failedSaveDoesNotReplaceTheCachedOrOnDiskMap() {
        val lib = fresh()
        assertTrue(lib.store(map()))
        val directory = onlyFile().parentFile!!
        val preserved = File(tmp.root, "preserved")
        assertTrue(directory.renameTo(preserved))
        assertTrue(directory.createNewFile())
        assertFalse(lib.store(map(created = 43L)))
        assertEquals(42L, lib.selected(base)?.createdAt)
        assertTrue(directory.delete())
        assertTrue(preserved.renameTo(directory))
        assertEquals(42L, fresh().select(base)?.createdAt)
    }
}
