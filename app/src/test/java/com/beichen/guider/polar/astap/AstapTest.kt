package com.beichen.guider.polar.astap

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class AstapTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun opticsAndRecommendation() {
        val fov = verticalFov(960, 400.0, 3.75, 1)
        assertEquals(0.51566, fov, 0.0001)
        assertEquals(fov, verticalFov(480, 400.0, 3.75, 2), 1e-8)
        assertNull(AstapDatabase.recommend(0.19))
        assertEquals(AstapDatabase.D50, AstapDatabase.recommend(0.2))
        assertEquals(AstapDatabase.D20, AstapDatabase.recommend(fov))
        assertEquals(AstapDatabase.D05, AstapDatabase.recommend(0.6))
        assertEquals(AstapDatabase.G05, AstapDatabase.recommend(5.5))
        assertEquals(AstapDatabase.W08, AstapDatabase.recommend(30.0))
    }

    @Test fun fitsPreservesRowsAndBlockSize() {
        val bytes = ByteArrayOutputStream()
        val raster = byteArrayOf(0, 127, -1, -128, 1, 2)
        AstapFormat.writeFits(bytes, raster, 3, 2)
        val fits = bytes.toByteArray()
        assertEquals(5760, fits.size)
        assertEquals("END", String(fits, 400, 3))
        assertArrayEquals(raster, fits.copyOfRange(2880, 2886))
    }

    @Test fun hintUsesHoursAndSouthPolarDistance() {
        val db = AstapDatabase.D20
        val local = AstapFormat.arguments(db, "tiles", "frame", "out", 0.55, 330.0, -32.0, false)
        assertEquals("22.0000000", local[local.indexOf("-ra") + 1])
        assertEquals("58.0000000", local[local.indexOf("-spd") + 1])
        val blind = AstapFormat.arguments(db, "tiles", "frame", "out", 0.55, 0.0, 0.0, true)
        assertFalse(blind.contains("-ra"))
        assertFalse(blind.contains("-spd"))
        assertEquals("180", blind[blind.indexOf("-r") + 1])
    }

    @Test fun wcsInverseAndBadSolutions() {
        val ini = """
            PLTSOLVD=T
            CRVAL1=359.99
            CRVAL2=-10
            CRPIX1=320.5
            CRPIX2=240.5
            CD1_1=-1.2D-3
            CD1_2=0.0003
            CD2_1=0.0001
            CD2_2=0.001
        """.trimIndent()
        val wcs = checkNotNull(AstapFormat.parse(ini, 640, 480))
        assertEquals(319.5, wcs.pixel(359.99, -10.0)!!.x, 1e-8)
        val p = wcs.pixel(0.01, -9.9)!!
        val direction = wcs.direction(p)!!
        assertEquals(0.01, direction.raDeg, 1e-7)
        assertEquals(-9.9, direction.decDeg, 1e-7)
        for (bad in listOf(ini.replace("=T", "=F"), ini.replace("-10", "NaN"),
            ini.replace("CD2_2", "MISSING"), ini.replace("-1.2D-3", "0").replace("0.0003", "0"))) {
            assertNull(AstapFormat.parse(bad, 640, 480))
        }
    }

    @Test fun resumeNeverAppendsWrongResponse() {
        assertEquals(12L, AstapInstaller.responseOffset(206, "bytes 12-99/100", 12, 100))
        assertEquals(0L, AstapInstaller.responseOffset(200, null, 12, 100))
        assertThrows(IOException::class.java) { AstapInstaller.responseOffset(206, "bytes 0-99/100", 12, 100) }
        assertThrows(IOException::class.java) { AstapInstaller.responseOffset(404, null, 0, 100) }
    }

    @Test fun corruptImportLeavesPartialDownloadAlone() = runBlocking {
        val db = AstapDatabase.W08
        val root = folder.newFolder()
        val installer = AstapInstaller(root)
        File(root, db.zipName + ".part").writeText("partial")
        val failure = runCatching {
            installer.install(db, { ByteArray(db.bytes.toInt()).inputStream() }) {}
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertFalse(db.installed(root))
        assertEquals(7L, installer.downloaded(db))
        assertEquals(1, root.listFiles()!!.size)
    }
}
