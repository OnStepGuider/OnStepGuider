package com.beichen.guider.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.R
import com.beichen.guider.ui.theme.HorizonThemeScheduleMode
import com.beichen.guider.ui.theme.WallpaperAccent
import com.beichen.guider.util.Prefs
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 原图、私有目录和导入缓存全部隔离，不加载或替换用户壁纸。 */
class WallpaperStoreTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val sandbox = TemporaryFolder(app.cacheDir)
    private lateinit var context: Context
    private val prefsName = "wallpaper_test_${UUID.randomUUID()}"

    @Before fun isolate() {
        val saved = sandbox.newFolder("saved")
        val cache = sandbox.newFolder("cache")
        context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = saved
            override fun getCacheDir() = cache
            override fun getSharedPreferences(name: String?, mode: Int) =
                app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        }
    }

    @After fun cleanup() { app.deleteSharedPreferences(prefsName) }

    @Test fun builtInWallpaperHasMatchingStartupAccent() {
        val photo = BitmapFactory.decodeResource(context.resources, R.drawable.observation_horizon)
        try {
            val expected = WallpaperStore.accent(photo)
            val actual = WallpaperStyle().accentArgb
            // 不同版本的 WebP 解码器可能有少量取整差异。
            for (shift in listOf(0, 8, 16)) {
                val delta = (expected shr shift and 255) - (actual shr shift and 255)
                assertTrue("内置壁纸需更新预取色 #${Integer.toHexString(expected)}", kotlin.math.abs(delta) <= 4)
            }
        } finally {
            photo.recycle()
        }
    }

    @Test fun defaultFollowsWallpaperButExplicitAndLegacySettingsSurvive() {
        val prefs = Prefs(context)
        assertEquals(HorizonThemeScheduleMode.WALLPAPER.prefCode, prefs.themeScheduleMode)
        prefs.themeTwoNightColor = Color.RED
        assertEquals(HorizonThemeScheduleMode.DAY_NIGHT.prefCode, Prefs(context).themeScheduleMode)
        for (mode in HorizonThemeScheduleMode.entries) {
            prefs.themeScheduleMode = mode.prefCode
            assertEquals(mode.prefCode, Prefs(context).themeScheduleMode)
            assertEquals(Color.RED, prefs.themeTwoNightColor)
        }
    }

    @Test fun accentOnlyChangesOnApplyAndOldWallpapersGetACache() {
        val first = WallpaperStyle()
        val photo = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val draft = WallpaperStyle(photo)
        assertFalse(photo.isRecycled)
        assertNotEquals(first.accentArgb, draft.accentArgb)
        assertEquals(first.accentArgb, WallpaperStyle.cachedAccent(context))
        draft.persist(context, first)
        assertEquals(draft.accentArgb, WallpaperStyle.cachedAccent(context))
        assertEquals(draft.accentArgb, draft.copy(dim = 80, tools = true).accentArgb)
        context.getSharedPreferences("home_appearance", 0).edit().remove("accent_v1").commit()
        val migrated = WallpaperStyle.load(context)
        assertEquals(draft.accentArgb, migrated.accentArgb)
        assertEquals(migrated.accentArgb, WallpaperStyle.cachedAccent(context))
        first.persist(context, migrated)
        assertEquals(WallpaperAccent.DEFAULT, WallpaperStyle.cachedAccent(context))
        photo.recycle()
        migrated.photo?.recycle()
    }

    @Test fun missingOrBrokenCustomPhotoFallsBackToDefaultOnStartup() {
        val photo = WallpaperStore.importImage(context, Uri.fromFile(source()))
        WallpaperStyle(photo, dim = 60, tools = true).persist(context, WallpaperStyle())
        photo.recycle()
        val file = context.noBackupFilesDir.listFiles()!!.single()
        file.writeText("truncated")
        assertEquals(WallpaperStyle(), WallpaperStyle.load(context))
        assertEquals(WallpaperAccent.DEFAULT, WallpaperStyle.cachedAccent(context))
        assertTrue(file.delete())
        assertEquals(WallpaperStyle(), WallpaperStyle.load(context))
    }

    @Test fun appliedStyleReloadsWithoutOriginalFileAndResetRestoresTheBuiltInTheme() {
        val file = source()
        val photo = WallpaperStore.importImage(context, Uri.fromFile(file))
        val original = WallpaperStyle.load(context)
        assertEquals(WallpaperStyle(), original)
        WallpaperStyle(photo, dim = 46, tools = true).persist(context, original)
        assertTrue(file.delete())
        val loaded = WallpaperStyle.load(context)
        assertEquals(46, loaded.dim)
        assertTrue(loaded.tools)
        assertEquals(Color.RED, checkNotNull(loaded.photo).getPixel(1, 1))
        val homeOnly = loaded.copy(tools = false)
        homeOnly.persist(context, loaded)
        assertFalse(WallpaperStyle.load(context).tools)
        WallpaperStyle().persist(context, homeOnly)
        assertNull(WallpaperStore.load(context))
        assertEquals(WallpaperStyle(), WallpaperStyle.load(context))
    }

    private fun slideUris() = listOf(Uri.fromFile(source(color = Color.RED)), Uri.fromFile(source(color = Color.GREEN)))

    private fun albumDraft(): WallpaperStyle {
        val batch = WallpaperSlides(UUID.randomUUID(), 2)
        val first = WallpaperStore.importSlides(context, batch, slideUris())
        return WallpaperStyle(first, dim = 20, tools = true, offsetX = -.4f, offsetY = .25f,
            slideshow = true, slideshowSeconds = 10, slides = batch)
    }

    @Test fun slideshowStagingIsCommittedOnApplyAndSurvivesSpeedEdits() {
        val draft = albumDraft()
        val batch = checkNotNull(draft.slides)
        assertTrue(batch.staging(context).exists())
        assertFalse(batch.saved(context).exists())
        draft.persist(context, WallpaperStyle())
        assertFalse(batch.staging(context).exists())
        val loaded = WallpaperStyle.load(context)
        assertTrue(loaded.slideshow)
        assertEquals(10, loaded.slideshowSeconds)
        assertEquals(2, loaded.slideCount)
        assertEquals(-.4f, loaded.offsetX, .0001f)
        assertEquals(.25f, loaded.offsetY, .0001f)
        val slower = loaded.copy(slideshowSeconds = 60)
        slower.persist(context, loaded)
        assertEquals(2, batch.saved(context).listFiles()!!.size)
        assertEquals(60, WallpaperStyle.load(context).slideshowSeconds)
        WallpaperStyle().persist(context, slower)
        assertFalse(batch.saved(context).exists())
        assertEquals(WallpaperStyle(), WallpaperStyle.load(context))
        assertTrue(context.cacheDir.listFiles()!!.isEmpty())
    }

    @Test fun slideAccentTracksPhotoAndPauseKeepsPositionAndAlbumAfterRestart() {
        val first = albumDraft()
        first.persist(context, WallpaperStyle())
        val next = checkNotNull(first.nextSlide(context))
        assertEquals(Color.GREEN, next.photo!!.getPixel(0, 0))
        assertNotEquals(first.accentArgb, next.accentArgb)
        assertEquals(WallpaperStore.accent(checkNotNull(next.photo)), next.accentArgb)
        assertEquals(first.accentArgb, WallpaperStyle.cachedAccent(context))
        next.copy(slideshow = false).persist(context, next)
        val paused = WallpaperStyle.load(context)
        assertFalse(paused.slideshow)
        assertNull(paused.nextSlide(context))
        assertEquals(next.slides, paused.slides)
        assertEquals(1, paused.slideIndex)
        assertEquals(next.accentArgb, WallpaperStyle.cachedAccent(context))
        assertEquals(Color.GREEN, paused.photo!!.getPixel(0, 0))
        paused.copy(slideshow = true).persist(context, paused)
        val resumed = WallpaperStyle.load(context)
        val wrapped = checkNotNull(resumed.nextSlide(context))
        assertEquals(first.accentArgb, wrapped.accentArgb)
        assertEquals(Color.RED, wrapped.photo!!.getPixel(0, 0))
    }

    @Test fun brokenOrCancelledBatchDoesNotReplacePendingOrSavedPictures() {
        val saved = albumDraft()
        saved.persist(context, WallpaperStyle())
        val pending = albumDraft()
        val bad = Uri.fromFile(sandbox.newFile().apply { writeText("broken") })
        val batch = WallpaperSlides(UUID.randomUUID(), 2)
        expectFailure { WallpaperStore.importSlides(context, batch, listOf(slideUris().first(), bad)) }
        assertFalse(batch.staging(context).exists())
        var reads = 0
        try {
            WallpaperStore.importSlides(context, batch, slideUris()) {
                if (++reads == 2) throw java.util.concurrent.CancellationException()
            }
            fail("取消后应立即停止导入")
        } catch (_: java.util.concurrent.CancellationException) {
            assertFalse(batch.staging(context).exists())
        }
        assertEquals(saved.slides, WallpaperStyle.load(context).slides)
        assertEquals(2, pending.slides!!.staging(context).listFiles()!!.size)
        pending.persist(context, saved)
        assertFalse(saved.slides!!.saved(context).exists())
        assertEquals(pending.slides, WallpaperStyle.load(context).slides)
    }

    @Test fun evictedStagingPreservesAppliedAlbumAndSinglePhotoReplacesIt() {
        val saved = albumDraft()
        saved.persist(context, WallpaperStyle())
        val replacement = albumDraft()
        assertTrue(replacement.slides!!.staging(context).listFiles()!!.last().delete())
        expectFailure { replacement.persist(context, saved) }
        assertEquals(saved.slides, WallpaperStyle.load(context).slides)
        assertNotNull(saved.nextSlide(context))
        val single = WallpaperStyle(WallpaperStore.importImage(context, Uri.fromFile(source())))
        single.persist(context, saved)
        assertFalse(saved.slides!!.saved(context).exists())
        val loaded = WallpaperStyle.load(context)
        assertFalse(loaded.slideshow)
        assertEquals(0, loaded.slideCount)
        assertNotNull(loaded.photo)
    }

    private fun source(width: Int = 96, height: Int = 48, jpeg: Boolean = false, color: Int? = null): File {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val file = sandbox.newFile()
        try {
            image.eraseColor(color ?: Color.RED)
            if (color == null) Canvas(image).drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), Paint().apply { this.color = Color.BLUE })
            val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            file.outputStream().use { assertTrue(image.compress(format, 95, it)) }
        } finally {
            image.recycle()
        }
        return file
    }

    private fun expectFailure(action: () -> Unit) {
        val error = runCatching(action).exceptionOrNull()
        assertTrue("应拒绝输入，实际为 $error", error is IOException && !error.message.isNullOrBlank())
    }

    @Test fun previewIsIndependentAndClearPreservesOtherFiles() {
        val sentinel = File(context.noBackupFilesDir, "other-data").also { it.writeText("keep") }
        val file = source()
        val preview = WallpaperStore.importImage(context, Uri.fromFile(file))
        try {
            assertNull(WallpaperStore.load(context))
            WallpaperStore.save(context, preview)
            assertFalse(preview.isRecycled)
            val replacement = checkNotNull(preview.copy(Bitmap.Config.ARGB_8888, true))
            replacement.eraseColor(Color.GREEN)
            val old = checkNotNull(WallpaperStore.load(context))
            try { assertEquals(Color.RED, old.getPixel(0, 0)) } finally { old.recycle() }
            try { WallpaperStore.save(context, replacement) } finally { replacement.recycle() }
            assertTrue(file.delete())
        } finally {
            preview.recycle()
        }
        expectFailure { WallpaperStore.save(context, preview) }
        val loaded = checkNotNull(WallpaperStore.load(context))
        try { assertEquals(Color.GREEN, loaded.getPixel(0, 0)) } finally { loaded.recycle() }
        WallpaperStore.clear(context)
        WallpaperStore.clear(context)
        assertNull(WallpaperStore.load(context))
        assertEquals("keep", sentinel.readText())
        assertEquals(listOf(sentinel), context.noBackupFilesDir.listFiles()!!.toList())
        assertTrue(context.cacheDir.listFiles()!!.isEmpty())
    }

    @Test fun orientationAndMirrorAreAppliedOnceAndOriginalExifIsDiscarded() {
        val marker = "PRIVATE-CAMERA-MODEL"
        for (orientation in listOf(ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE)) {
            val file = source(jpeg = true)
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                setAttribute(ExifInterface.TAG_MODEL, marker)
                saveAttributes()
            }
            assertEquals(marker, ExifInterface(file.path).getAttribute(ExifInterface.TAG_MODEL))
            val legacy = WallpaperStore.legacy(file)
            try {
                assertEquals(48, legacy.width)
                assertEquals(96, legacy.height)
                val top = legacy.getPixel(24, 16)
                assertEquals(orientation == ExifInterface.ORIENTATION_ROTATE_90, Color.red(top) > Color.blue(top))
            } finally {
                legacy.recycle()
            }
            val image = WallpaperStore.importImage(context, Uri.fromFile(file))
            try {
                assertEquals(48, image.width)
                assertEquals(96, image.height)
                val top = image.getPixel(24, 16)
                assertEquals(orientation == ExifInterface.ORIENTATION_ROTATE_90, Color.red(top) > Color.blue(top))
                WallpaperStore.save(context, image)
                val loaded = checkNotNull(WallpaperStore.load(context))
                try { assertTrue(loaded.sameAs(image)) } finally { loaded.recycle() }
                val saved = context.noBackupFilesDir.listFiles()!!.single()
                assertFalse(saved.readBytes().toString(Charsets.ISO_8859_1).contains(marker))
            } finally {
                image.recycle()
            }
        }
    }

    @Test fun oversizedImagesAreSampledAndOutlandishDimensionsRejected() {
        val file = source(3000, 1200)
        val image = WallpaperStore.importImage(context, Uri.fromFile(file))
        try {
            assertTrue(image.width in 1..2560)
            assertEquals(5 * image.height, 2 * image.width)
            assertTrue(image.allocationByteCount <= 12 * 1024 * 1024)
        } finally {
            image.recycle()
        }
        val strip = source(33000, 2)
        expectFailure { WallpaperStore.importImage(context, Uri.fromFile(strip)) }
        assertTrue(context.cacheDir.listFiles()!!.isEmpty())
    }

    @Test fun malformedTruncatedAndInaccessibleSourcesLeaveTheExistingWallpaperUntouched() {
        val input = source()
        val image = WallpaperStore.importImage(context, Uri.fromFile(input))
        try { WallpaperStore.save(context, image) } finally { image.recycle() }
        val saved = context.noBackupFilesDir.listFiles()!!.single()
        val before = saved.readBytes()
        val broken = source(jpeg = true)
        RandomAccessFile(broken, "rw").use { it.setLength(it.length() / 2) }
        val garbage = sandbox.newFile().apply { writeText("not an image") }
        for (uri in listOf(Uri.fromFile(broken), Uri.fromFile(garbage),
            Uri.parse("content://${app.packageName}.missing/image"), Uri.parse("https://example.invalid/image"))) {
            expectFailure { WallpaperStore.importImage(context, uri) }
            assertArrayEquals(before, saved.readBytes())
        }
        assertTrue(context.cacheDir.listFiles()!!.isEmpty())
        RandomAccessFile(saved, "rw").use { it.setLength(it.length() - 1) }
        assertNull(WallpaperStore.load(context))
        saved.writeText("invalid")
        assertNull(WallpaperStore.load(context))
    }
}
