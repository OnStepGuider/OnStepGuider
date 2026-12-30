package com.beichen.guider.polar.astap

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AstapIntegrityTest {
    @get:Rule val folder = TemporaryFolder()

    private val db = AstapDatabase.W08
    // 虚拟单分区 w08_0001.001，内容为 ASCII "stars"，摘要与生产星库隔离。
    private val sample = AstapIntegrity(
        "139af2480271e3af71a98bb7eb7a47324133650b6e868d4d037b321a6110a962",
        "cafcaef88d465180b2a994dd98fe5c8a315ac8eb753712b8094ed9781de6c15f",
    )

    @Test fun recoversOnlyAfterContentVerificationAndSkipsRehashOnReopen() = runBlocking {
        val dir = db.directory(folder.root)
        assertEquals(LibraryState.ABSENT, sample.check(db, dir, false) {})
        assertTrue(dir.mkdir())
        File(dir, "w08_0001.001").writeText("stars")
        File(dir, "acknowledgement of databases.txt").writeText("info")
        assertEquals(LibraryState.RECOVERED, sample.check(db, dir, false) {})
        assertTrue(db.installed(folder.root))
        assertEquals(LibraryState.READY, sample.check(db, dir, false) { fail("unexpected rehash") })
    }

    @Test fun sameSizeCorruptionIsRejectedAndFilesAreKept() = runBlocking {
        val dir = folder.newFolder(db.name)
        val tile = File(dir, "w08_0001.001").apply { writeText("wrong") }
        assertEquals(LibraryState.DAMAGED, sample.check(db, dir, false) {})
        assertFalse(db.installed(folder.root))
        File(dir, db.sha256).createNewFile()
        assertEquals(LibraryState.DAMAGED, sample.check(db, dir, true) {})
        assertFalse(db.installed(folder.root))
        assertEquals("wrong", tile.readText())
    }

    @Test fun staleMarkerCannotHideMissingTruncatedOrMisnamedFiles() = runBlocking {
        val dir = folder.newFolder(db.name)
        val marker = File(dir, db.sha256)
        val tile = File(dir, "w08_0001.001")
        for (variant in 0..2) {
            marker.createNewFile()
            if (variant == 1) tile.writeText("star")
            if (variant == 2) {
                tile.writeText("stars")
                assertTrue(tile.renameTo(File(dir, "w08_0002.001")))
            }
            assertEquals(LibraryState.DAMAGED, sample.check(db, dir, false) {})
            assertFalse(marker.exists())
        }
    }

    @Test fun cancellationDoesNotPublishOrDeleteFiles() = runBlocking {
        val dir = folder.newFolder(db.name)
        val tile = File(dir, "w08_0001.001").apply { writeText("stars") }
        val failure = runCatching {
            sample.check(db, dir, false) { throw CancellationException() }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertFalse(db.installed(folder.root))
        assertEquals("stars", tile.readText())
    }

    @Test fun interruptedReplacementRestoresDirectoryEvenIfReimportFails() = runBlocking {
        val old = folder.newFolder("D50.previous")
        File(old, "d50_0101.1476").writeText("previous")
        val installer = AstapInstaller(folder.root)
        assertEquals(LibraryState.DAMAGED, installer.inspect(AstapDatabase.D50))
        assertFalse(old.exists())
        assertTrue(runCatching {
            installer.install(AstapDatabase.D50, { "truncated".byteInputStream() }) {}
        }.isFailure)
        assertEquals("previous", File(folder.root, "D50/d50_0101.1476").readText())
    }
}
