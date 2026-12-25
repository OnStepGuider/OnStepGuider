package com.beichen.guider.guide

import android.os.Environment
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.FrameHub
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WideDarkDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val storage = TemporaryFolder(context.getExternalFilesDir(Environment.DIRECTORY_DCIM))
    @get:Rule val cache = TemporaryFolder(context.cacheDir)

    @Test fun twelveBitStackCanReplaceAndReloadAnExistingMasterOnAndroid() = runBlocking {
        val w = 1280
        val h = 960
        val dm = DarkFrameManager
        // 左对齐 12 位，含符号位两侧的数值。相差 17 ADU 能检测低四位丢失。
        fun frame(delta: Int): FrameHub.Frame {
            val raw = ShortArray(w * h) { ((it % 4000 + delta) shl 4).toShort() }
            return FrameHub.Frame(ByteArray(raw.size) { (raw[it].toInt() ushr 8).toByte() },
                w, h, 0, 0, wide = raw, wideBits = 12, darkSource = "test-sensor")
        }
        val dark = frame(0)
        val light = frame(17)
        val key = dm.key(dark, 2000, 150, 1)
        val master = DarkFrameStack(cache.root, key).use { stack ->
            repeat(19) { stack.add(dark) }
            stack.add(light)
            stack.combine()
        }
        assertTrue(cache.root.listFiles()!!.isEmpty())
        assertTrue(dm.save(storage.root, master.copy(data = ByteArray(master.data.size))))
        assertTrue(dm.save(storage.root, master))
        try {
            val library = DarkFrameManager.Library(storage.root)
            library.select(key, true)
            assertEquals(20, dm.current()?.frameCount)
            val result = dm.apply(light, key)
            assertTrue(result.wide!!.all { it.toInt() == (17 shl 4) })
            assertTrue(result.data.all { it.toInt() == 1 })
            assertTrue(library.remove(dm.current()!!))
            assertNull(dm.load(storage.root, key))
        } finally {
            dm.clearCurrent()
        }
    }
}
