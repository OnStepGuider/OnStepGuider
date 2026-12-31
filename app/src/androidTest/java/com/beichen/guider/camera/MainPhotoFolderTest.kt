package com.beichen.guider.camera

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.storage.PhotoFolders
import com.beichen.guider.ui.MainAstroSession
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 模拟已拔出的存储设备。隔离槽位和抖动偏好，不读写用户目录或触发真实曝光。 */
class MainPhotoFolderTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefsName = "photo_test_${UUID.randomUUID()}"
    private val isolated = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    @Before fun missingDirectory() {
        val tree = DocumentsContract.buildTreeDocumentUri("${app.packageName}.absent", "missing")
        PhotoFolders.prefs(isolated).edit().putString("tree_1", tree.toString())
            .putInt(PhotoFolders.ACTIVE, 1).apply()
        assertNotNull(PhotoFolders.current(isolated))
    }

    @After fun cleanup() {
        app.deleteSharedPreferences(prefsName)
    }

    @Test fun invalidDirectoryBlocksAstroExposuresButAllowsPreview() = runBlocking {
        val opens = mutableListOf<Boolean>()
        val camera = MainAstroSession(1, "测试相机") { _, _, _, preview, _, _ -> opens += preview }
        withTimeout(5000) {
            for (frames in listOf(1, 3)) {
                camera.settings = camera.settings.copy(frames = frames)
                withContext(Dispatchers.Main) {
                    camera.start(isolated, this, previewOnly = false)
                    if (frames > 1) PhotoFolders.select(isolated, 0)
                }
                assertTrue(camera.status, camera.failed && camera.status.contains("目录"))
                assertFalse(camera.busy)
                assertTrue(opens.isEmpty())
                assertTrue(camera.lastSaved.isEmpty())
            }
            missingDirectory()
            withContext(Dispatchers.Main) { camera.start(isolated, this, previewOnly = true) }
            assertFalse(camera.status, camera.failed)
            assertEquals(listOf(true), opens)
            assertTrue(camera.lastSaved.isEmpty())
        }
    }

    @Test fun uvcRetainsTheSelectedDirectoryAtShutterAndDoesNotFallBack() = runBlocking {
        val stream = UvcStream(320, 240, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO)
        UvcMainSession(isolated, 42, "模拟 UVC").use { camera ->
            withTimeout(5000) {
                camera.connected(stream, emptyList())
                camera.state.first { it.stream != null }
                camera.frame(ByteBuffer.allocate(stream.bytes), stream)
                camera.preview.first { it != null }
                camera.takePhoto()
                PhotoFolders.select(isolated, 0)
                val state = camera.state.first { it.error || it.capture == UvcCapture.PHOTO }
                assertTrue(state.status, state.error && state.status.contains("目录"))
                assertFalse(state.busy)
                assertNull(state.lastSaved)
                assertNotNull(camera.preview.value)
            }
        }
    }
}
