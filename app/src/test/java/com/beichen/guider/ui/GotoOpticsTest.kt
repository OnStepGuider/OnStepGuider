package com.beichen.guider.ui

import com.beichen.guider.polar.GotoPlateSolver
import com.beichen.guider.polar.astap.AstapDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GotoOpticsTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun invalidOpticsAreNotGuessedFromAnotherCamera() {
        for (text in listOf(null, "", "-1", "0", "NaN", "Infinity", "35000")) {
            assertNull(GotoOptics.focal(text))
            assertNull(GotoOptics.pixel(text))
        }
        assertEquals(400.0, GotoOptics.focal("400"))
        assertEquals(4.8, GotoOptics.pixel("4.8"))
        assertNull(GotoOptics.pixel("0.05"))
    }

    @Test fun exposureInSecondsIsLimitedLikePolarImaging() {
        assertEquals(100, GotoOptics.exposure("0.1"))
        assertEquals(2500, GotoOptics.exposure("2.5"))
        assertEquals(30000, GotoOptics.exposure("30"))
        assertNull(GotoOptics.exposure("30.01"))
        assertNull(GotoOptics.exposure("0.09"))
    }

    @Test fun staleMarkerNeverSelectsAnEmptyDatabaseForGoto() = runBlocking {
        val root = directory.root
        val db = AstapDatabase.D50
        assertNull(GotoPlateSolver.selectedDatabase(db.name, root, true))
        assertTrue(db.directory(root).mkdir())
        assertTrue(File(db.directory(root), db.sha256).createNewFile())
        assertNull(GotoPlateSolver.selectedDatabase("D20", root, true))
        assertNull(GotoPlateSolver.selectedDatabase(null, root, true))
        assertNull(GotoPlateSolver.selectedDatabase(db.name, root, false))
        assertTrue(db.installed(root))
        assertNull(GotoPlateSolver.selectedDatabase(db.name, root, true))
        assertFalse(db.installed(root))
    }
}
