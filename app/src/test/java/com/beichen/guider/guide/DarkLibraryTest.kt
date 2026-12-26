package com.beichen.guider.guide

import com.beichen.guider.camera.DarkSource
import com.beichen.guider.guide.DarkFrameManager.Key
import com.beichen.guider.guide.DarkFrameManager.MasterDark
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class DarkLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = Key(4, 3, 1000, 120, 1, 12, "sensor-01", "主镜")
    private fun master(key: Key, value: Int = 1) = MasterDark(key.width, key.height, key.exposureMs,
        key.gain, key.bin, 5, ByteArray(key.planeBytes) { value.toByte() }, 10L,
        key.wideBits, key.darkSource, key.profile)

    @After fun reset() = DarkFrameManager.clearCurrent()

    @Test fun storingMissingOrReplacedMasterInvalidatesCurrentSelection() {
        val library = DarkFrameManager.Library(tmp.root)
        library.select(base, true)
        assertNull(DarkFrameManager.current())
        for (value in 1..2) {
            assertTrue(library.store(master(base, value)))
            library.select(base, true)
            assertEquals(value, DarkFrameManager.current()?.data?.first()?.toInt())
            assertTrue(DarkFrameManager.enabled)
        }
    }

    @Test fun groupsSortedExposuresByEveryAcquisitionParameterAndReopensOnlyTheRequestedOne() {
        val lib = DarkFrameManager.Library(tmp.root)
        val other = listOf(
            base.copy(width = 5), base.copy(height = 5), base.copy(bin = 2), base.copy(gain = 121),
            base.copy(wideBits = 14), base.copy(wideBits = 0), base.copy(darkSource = "sensor-02"),
            base.copy(profile = "另一档案"), base.copy(profile = ""), base.copy(profile = "", wideBits = 0, darkSource = ""),
        )
        assertTrue(lib.exposures(base).isEmpty())
        for (key in other) assertTrue(lib.store(master(key.copy(exposureMs = 1500))))
        for (ms in listOf(2000, 500, 1000)) assertTrue(lib.store(master(base.copy(exposureMs = ms))))
        lib.select(base, true)
        val active = DarkFrameManager.current()!!
        val restored = DarkFrameManager.Library(tmp.root)
        assertEquals(listOf(500, 1000, 2000), restored.exposures(base.copy(exposureMs = 1500)))
        for (key in other) assertEquals(listOf(1500), restored.exposures(key))
        assertNull(restored.prepare(base.copy(exposureMs = 1500)))
        assertNull(restored.prepare(base.copy(exposureMs = 1998)))
        val next = restored.prepare(base.copy(exposureMs = 1999))!!
        assertEquals(2000, next.exposureMs)
        assertSame(active, DarkFrameManager.current())
        restored.install(next, true)
        restored.select(base.copy(exposureMs = 2000), true)
        assertSame(next, DarkFrameManager.current())
        assertTrue(restored.remove(next))
        assertEquals(listOf(500, 1000), restored.exposures(base))
        assertNull(DarkFrameManager.current())
        assertNull(restored.prepare(next.key))
    }

    @Test fun temporaryDeviceStaysInSessionCache() {
        val key = base.copy(darkSource = DarkSource.temporary())
        val cache = tmp.newFolder("session")
        val lib = DarkFrameManager.Library(tmp.root, cache)
        assertTrue(lib.store(master(key)))
        assertTrue(DarkFrameManager.Library(tmp.root).exposures(key).isEmpty())
        assertEquals(listOf(1000), lib.exposures(key))
        assertNotNull(lib.prepare(key))
        assertTrue(lib.exposures(key.copy(darkSource = DarkSource.temporary())).isEmpty())
        assertTrue(lib.exposures(base).isEmpty())
    }

    @Test fun malformedAndMisnamedFilesDoNotAdvertiseAnUnavailableExposure() {
        val lib = DarkFrameManager.Library(tmp.root)
        for (ms in listOf(500, 1000, 2000, 3000)) assertTrue(lib.store(master(base.copy(exposureMs = ms))))
        val directory = File(tmp.root, "dark_library")
        fun file(ms: Int) = directory.listFiles()!!.single { "_${ms}ms_" in it.name }
        assertEquals(4, lib.exposures(base).size)
        RandomAccessFile(file(1000), "rw").use { it.setLength(it.length() - 1) }
        assertNull(lib.prepare(base))
        assertEquals(listOf(500, 2000, 3000), lib.exposures(base))
        file(2000).writeBytes(byteArrayOf(0))
        file(500).copyTo(file(3000), overwrite = true)
        assertEquals(listOf(500), lib.exposures(base, refresh = true))
        assertNull(lib.prepare(base.copy(exposureMs = 3000)))
        assertEquals(500, lib.prepare(base.copy(exposureMs = 500))?.exposureMs)
    }
}
