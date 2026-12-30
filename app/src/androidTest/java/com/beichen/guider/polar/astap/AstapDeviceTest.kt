package com.beichen.guider.polar.astap

import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.polar.GotoPlateSolver
import com.beichen.guider.polar.PlateSolveMath
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.tan
import kotlin.random.Random

/** 在 ARM64 设备使用官方星库压缩包验证 APK 里的引擎。测试星场由应用亮星表生成。 */
class AstapDeviceTest {
    @Test fun wideField() = checkField(AstapDatabase.W08, "astap-test.zip", 85.0, 0.0, 30.0, 6.5)
    @Test fun pleiades() = checkField(AstapDatabase.D05, "astap-d05.zip", 56.75, 24.1, 3.0, 9.0)

    private fun checkField(db: AstapDatabase, file: String, ra0: Double, dec0: Double,
                           fov: Double, limit: Double) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val archive = File(context.cacheDir, file)
        assumeTrue("先将 $db 原版 ZIP 放到应用 cache/$file", archive.isFile)
        val binary = File(context.applicationInfo.nativeLibraryDir, "libastap_cli.so")
        assertTrue("需要 ARM64 APK", binary.canExecute())
        val root = File(context.cacheDir, "astap-instrumentation")
        try {
            val installer = AstapInstaller(root)
            installer.install(db, { archive.inputStream() }) {}
            // 模拟旧版本只丢了空标记，必须用本地分区恢复并能实际解算。
            assertTrue(File(db.directory(root), db.sha256).delete())
            assertEquals(LibraryState.RECOVERED, installer.inspect(db))
            assertEquals(LibraryState.READY, installer.inspect(db))
            assertTrue(db.installed(root))
            assertTrue(File(db.directory(root), db.sha256).delete())
            assertEquals(db, GotoPlateSolver.selectedDatabase(db.name, root, binary.canExecute()))
            assertTrue(db.installed(root))
            val engine = AstapSolver(binary, root, context.cacheDir, db, true)
            val w = 1536
            val h = 1024
            val scale = h / 2 / tan(Math.toRadians(fov / 2))
            val center = PlateSolveMath.RaDec(ra0, dec0)
            val random = Random(42)
            val pixels = ByteArray(w * h) { random.nextInt(13, 18).toByte() }
            context.assets.open("catalog/stars_compact.csv").bufferedReader().useLines { lines ->
                for (line in lines.drop(1)) {
                    val (ra, dec, mag) = line.split(',').map { it.toDouble() }
                    if (mag > limit) break
                    val p = PlateSolveMath.project(center, ra, dec)
                    val x = (w - 1) / 2.0 - scale * p.x
                    val y = (h - 1) / 2.0 + scale * p.y
                    if (x !in 8.0..w-8.0 || y !in 8.0..h-8.0) continue
                    for (j in y.toInt()-6..y.toInt()+6) for (i in x.toInt()-6..x.toInt()+6) {
                        val k = j * w + i
                        val d2 = (i - x) * (i - x) + (j - y) * (j - y)
                        val brightness = 35 * 1.75.pow(limit - mag) * exp(-d2 / 3)
                        pixels[k] = ((pixels[k].toInt() and 255) + brightness).toInt().coerceAtMost(255).toByte()
                    }
                }
            }
            val frame = FrameHub.Frame(pixels, w, h, System.currentTimeMillis(), 1)
            for (blind in listOf(true, false)) {
                val result = checkNotNull(engine.solve(frame, scale / 250, 4.0, 1, ra0 - 1, dec0 + 1, blind)) { engine.lastNote }
                assertEquals(ra0, result.center.raDeg, fov / 600)
                assertEquals(dec0, result.center.decDeg, fov / 600)
                assertTrue(result.wcs!!.pixel(ra0, dec0 + 1)!!.y > h / 2)
                assertTrue(result.wcs!!.pixel(ra0 + 1, dec0)!!.x < w / 2)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
