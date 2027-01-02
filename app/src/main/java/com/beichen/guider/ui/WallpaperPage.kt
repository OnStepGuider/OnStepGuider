package com.beichen.guider.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.beichen.guider.R
import com.beichen.guider.ui.components.BeichenButton
import com.beichen.guider.ui.components.BeichenButtonVariant
import com.beichen.guider.ui.components.BeichenSwitchRow
import com.beichen.guider.ui.theme.Beichen
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.HorizonThemeScheduleMode
import com.beichen.guider.ui.theme.WallpaperAccent
import com.beichen.guider.ui.theme.paletteForAccentArgb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private const val MAX_DIM = 80
private val SLIDESHOW_SPEEDS = listOf(10, 30, 60)
private const val CROSSFADE_MS = 900
private fun Context.wallpaperPrefs() = getSharedPreferences("home_appearance", Context.MODE_PRIVATE)

internal data class WallpaperStyle(
    val photo: Bitmap? = null,
    val dim: Int = 0,
    val tools: Boolean = false,
    val accentArgb: Int = photo?.let(WallpaperStore::accent) ?: WallpaperAccent.DEFAULT,
    /** 裁切对齐偏移，-1..1；与 Compose Alignment 一致，拖动预览可调整。 */
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val slideshow: Boolean = false,
    val slideshowSeconds: Int = DEFAULT_SLIDESHOW_SECONDS,
    val slides: WallpaperSlides? = null,
    val slideIndex: Int = 0,
) {
    val slideCount get() = slides?.count ?: 0

    /** 自动换图只更新内存。用户点应用时才保存当前帧和取色，避免每次换图都写闪存。 */
    fun nextSlide(context: Context): WallpaperStyle? {
        val album = slides ?: return null
        if (!slideshow) return null
        for (step in 1 until album.count) {
            val index = (slideIndex + step) % album.count
            val next = WallpaperStore.loadSlide(context, album, index) ?: continue
            return copy(photo = next, accentArgb = WallpaperStore.accent(next), slideIndex = index)
        }
        return null
    }

    fun persist(context: Context, original: WallpaperStyle) {
        val previous = original.slides
        val replacing = slides != null && slides != previous
        if (replacing) WallpaperStore.commitSlides(context, checkNotNull(slides))
        if (slides == null && photo != null && photo !== original.photo) WallpaperStore.save(context, photo)

        val prefs = context.wallpaperPrefs()
        val saved = prefs.edit().apply {
            putInt("dim", dim)
            putBoolean("tools", tools)
            putBoolean("custom", photo != null)
            putFloat("offset_x", offsetX)
            putFloat("offset_y", offsetY)
            putBoolean("slideshow", slideshow && slides != null)
            putInt("slideshow_seconds", slideshowSeconds)
            putString("slide_album", slides?.id?.toString())
            putInt("slide_count", slideCount)
            putInt("slide_index", slideIndex)
            if (photo == null) remove(ACCENT) else putInt(ACCENT, accentArgb)
        }.commit()
        if (!saved) throw IOException("壁纸设置未能保存，请检查手机剩余空间")
        if (previous != null && previous != slides) previous.saved(context).deleteRecursively()
        if (photo == null || slides != null) WallpaperStore.clear(context)
    }

    companion object {
        private const val ACCENT = "accent_v1"
        internal const val DEFAULT_SLIDESHOW_SECONDS = 30

        /** 启动先读色值，进入拍摄或导星工作区无需加载壁纸位图。 */
        fun cachedAccent(context: Context): Int = context.wallpaperPrefs().run {
            if (getBoolean("custom", false)) getInt(ACCENT, WallpaperAccent.DEFAULT) else WallpaperAccent.DEFAULT
        }

        fun load(context: Context): WallpaperStyle {
            val prefs = context.wallpaperPrefs()
            val custom = prefs.getBoolean("custom", false)
            val count = prefs.getInt("slide_count", 0)
            val slides = if (custom && count in 2..WallpaperStore.MAX_SLIDES) {
                prefs.getString("slide_album", null)?.let { id ->
                    runCatching { WallpaperSlides(UUID.fromString(id), count) }.getOrNull()
                }
            } else null
            val index = if (slides != null) prefs.getInt("slide_index", 0).coerceIn(0, slides.count - 1) else 0
            val photo = when {
                slides != null -> WallpaperStore.loadSlide(context, slides, index)
                custom -> WallpaperStore.load(context)
                else -> null
            }
            if (custom && photo == null) {
                prefs.edit {
                    remove(ACCENT)
                    remove("slideshow")
                    remove("slide_count")
                    remove("slide_album")
                    remove("slide_index")
                }
                return WallpaperStyle()
            }
            // 旧版本已有壁纸但没有取过色，首次加载时补齐缓存。
            val accent = if (photo != null && !prefs.contains(ACCENT)) {
                WallpaperStore.accent(photo).also { prefs.edit { putInt(ACCENT, it) } }
            } else cachedAccent(context)
            val seconds = prefs.getInt("slideshow_seconds", DEFAULT_SLIDESHOW_SECONDS)
                .takeIf { it in SLIDESHOW_SPEEDS } ?: DEFAULT_SLIDESHOW_SECONDS
            return WallpaperStyle(
                photo = photo,
                dim = prefs.getInt("dim", 0).coerceIn(0, MAX_DIM),
                tools = prefs.getBoolean("tools", false),
                accentArgb = accent,
                offsetX = prefs.getFloat("offset_x", 0f).coerceIn(-1f, 1f),
                offsetY = prefs.getFloat("offset_y", 0f).coerceIn(-1f, 1f),
                slideshow = slides != null && prefs.getBoolean("slideshow", false),
                slideshowSeconds = seconds,
                slides = slides,
                slideIndex = index,
            )
        }
    }
}

/** 主页和工具中心共享一张位图，退出动画结束后释放引用，给拍摄腾出内存。 */
@Composable
internal fun WallpaperLifecycle(state: MainOverlayState, visible: Boolean) {
    val app = LocalContext.current.applicationContext
    LaunchedEffect(state, visible) {
        if (!visible) {
            delay(350)
            state.wallpaper = null
        } else if (state.wallpaper == null) {
            val style = withContext(Dispatchers.IO) { WallpaperStyle.load(app) }
            BeichenThemeState.updateWallpaperAccent(style.accentArgb)
            state.wallpaper = style
        }
    }
    val owner = LocalLifecycleOwner.current
    val current = state.wallpaper
    val playing = visible && !state.toolsOpen && current?.slideshow == true
    LaunchedEffect(owner, playing, current?.slides, current?.slideshowSeconds) {
        if (!playing) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val active = state.wallpaper ?: break
                delay(active.slideshowSeconds * 1000L)
                if (state.toolsOpen || state.wallpaper !== active) break
                val next = withContext(Dispatchers.IO) { active.nextSlide(app) } ?: break
                if (state.toolsOpen || state.wallpaper !== active) break
                state.wallpaper = next
                BeichenThemeState.updateWallpaperAccent(next.accentArgb)
            }
        }
    }
}

/** 与 Compose 的偏差对齐一致：-1 贴起点、0 居中、1 贴终点，用于裁切后拖动取景。 */
private fun cropAlignment(x: Float, y: Float) = Alignment { size, space, _ ->
    IntOffset(
        ((space.width - size.width) * (x.coerceIn(-1f, 1f) + 1f) / 2f).roundToInt(),
        ((space.height - size.height) * (y.coerceIn(-1f, 1f) + 1f) / 2f).roundToInt(),
    )
}

@Composable
private fun WallpaperPhoto(
    bitmap: Bitmap?, tint: ColorFilter?, alignment: Alignment, modifier: Modifier,
) {
    if (bitmap == null) {
        Image(painterResource(R.drawable.observation_horizon), null, modifier,
            contentScale = ContentScale.Crop, alignment = alignment, colorFilter = tint)
    } else {
        Image(remember(bitmap) { bitmap.asImageBitmap() }, null, modifier,
            contentScale = ContentScale.Crop, alignment = alignment, colorFilter = tint)
    }
}

@Composable
internal fun WallpaperBackdrop(style: WallpaperStyle, ink: HorizonInk, modifier: Modifier, tools: Boolean = false) {
    val tint = if (ink.night) {
        ColorFilter.tint(if (style.photo != null) Color(0xFF990000) else Color.Red, BlendMode.Modulate)
    } else null
    val alignment = cropAlignment(style.offsetX, style.offsetY)
    // 双层叠画 + 淡入实现渐变：保持原本 Image 的 matchParentSize 测量方式，避免动画容器尺寸塌陷。
    var current by remember { mutableStateOf(style.photo) }
    var previous by remember { mutableStateOf<Bitmap?>(null) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(style.photo) {
        if (style.photo !== current) {
            previous = current
            current = style.photo
            fade.snapTo(0f)
            fade.animateTo(1f, tween(CROSSFADE_MS, easing = FastOutSlowInEasing))
            previous = null
        }
    }
    Box(modifier.background(ink.background)) {
        if (previous != null) {
            WallpaperPhoto(previous, tint, alignment, Modifier.matchParentSize())
        }
        WallpaperPhoto(current, tint, alignment, Modifier.matchParentSize().alpha(fade.value))
        // 工具中心的文字直接叠在图上，即使用户选了白色图片也应看得清。
        val shade = style.dim / 100f
        if (tools) {
            Box(Modifier.matchParentSize().background(ink.background.copy(alpha = .68f + .30f * shade)))
        } else {
            if (shade > 0f) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = shade)))
            if (style.photo != null) Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                listOf(Color.Black.copy(alpha = .52f), Color.Transparent, Color.Black.copy(alpha = .12f)))))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                ink.background.copy(alpha = .35f), Color.Transparent, ink.background.copy(alpha = .48f)))))
        }
    }
}

/** 没有系统照片选择器的旧手机优先唤起图库，无需查询已安装的应用。 */
private class WallpaperAlbum : ActivityResultContracts.PickVisualMedia() {
    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent {
        val intent = super.createIntent(context, input)
        if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return intent
        return Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
    }
}

/** 多选相册；旧设备回退到支持 EXTRA_ALLOW_MULTIPLE 的图库选择器。 */
private class WallpaperAlbumMultiple :
    ActivityResultContracts.PickMultipleVisualMedia(maxItems = WallpaperStore.MAX_SLIDES) {
    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent {
        val intent = super.createIntent(context, input)
        if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return intent
        return Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }
}

@Composable
internal fun WallpaperPage(state: MainOverlayState, onApplied: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val original = state.wallpaper
    if (original == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val ink = HorizonInk(Beichen.colors)
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(original) }
    val pending = draft.slides?.takeUnless { it == original.slides }
    DisposableEffect(pending) {
        onDispose {
            // 更换选图或退出时仅清理本批次。已应用的目录已移出缓存。
            pending?.staging(app)?.deleteRecursively()
        }
    }
    val slideshowPanel = state.wallpaperSlideshowPanel
    BackHandler(enabled = slideshowPanel) { state.wallpaperSlideshowPanel = false }
    val following = BeichenThemeState.scheduleMode == HorizonThemeScheduleMode.WALLPAPER && !ink.night
    val previewInk = if (following) remember(draft.accentArgb) {
        HorizonInk(paletteForAccentArgb(draft.accentArgb))
    } else ink
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy = importing || state.savingWallpaper

    fun importPhoto(uri: Uri?) {
        if (uri == null || busy) return
        if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) {
            error = "无法读取这张图片，请换用其他方式选择"
            return
        }
        importing = true
        error = null
        scope.launch {
            try {
                val previous = draft
                val image = withContext(Dispatchers.IO) {
                    WallpaperStore.importImage(app, uri)
                }
                draft = if (previous == WallpaperStyle()) WallpaperStyle(image, dim = 30, tools = true)
                else WallpaperStyle(image, previous.dim, previous.tools,
                    offsetX = previous.offsetX, offsetY = previous.offsetY,
                    slideshowSeconds = previous.slideshowSeconds)
            } catch (e: IOException) {
                error = e.message ?: "无法读取这张图片"
            } finally {
                importing = false
            }
        }
    }

    fun importSlides(uris: List<Uri>) {
        if (uris.isEmpty() || busy) return
        if (uris.size < 2) {
            error = "请至少选择 2 张照片。单张壁纸可返回上一级选择"
            return
        }
        if (uris.any { it.scheme != android.content.ContentResolver.SCHEME_CONTENT }) {
            error = "无法读取这些图片，请重新选择"
            return
        }
        importing = true
        error = null
        scope.launch {
            val batch = WallpaperSlides(UUID.randomUUID(), minOf(uris.size, WallpaperStore.MAX_SLIDES))
            try {
                val previous = draft
                draft = withContext(Dispatchers.IO) {
                    val first = WallpaperStore.importSlides(app, batch, uris) { ensureActive() }
                    previous.copy(photo = first, accentArgb = WallpaperStore.accent(first),
                        slideshow = true, slides = batch, slideIndex = 0)
                }
                if (batch.count < uris.size) error = "最多支持 ${batch.count} 张照片，已选取前 ${batch.count} 张"
            } catch (e: IOException) {
                error = e.message ?: "无法读取这些图片"
            } finally {
                if (draft.slides != batch) withContext(NonCancellable + Dispatchers.IO) {
                    batch.staging(app).deleteRecursively()
                }
                importing = false
            }
        }
    }
    val album = rememberLauncherForActivityResult(remember { WallpaperAlbum() }, ::importPhoto)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::importPhoto)
    val albumMultiple = rememberLauncherForActivityResult(remember { WallpaperAlbumMultiple() }, ::importSlides)
    val multipleFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::importSlides)
    fun openFiles() {
        error = null
        try {
            files.launch(arrayOf("image/*"))
        } catch (_: Exception) {
            error = "无法打开文件管理器，请检查系统选图应用"
        }
    }
    fun openMultipleFiles() {
        error = null
        try {
            multipleFiles.launch(arrayOf("image/*"))
        } catch (_: Exception) {
            error = "无法打开文件管理器，请检查系统选图应用"
        }
    }

    fun applyChanges() {
        if (busy || draft == original) return
        if (draft.slideshow && draft.slides == null) {
            error = "请先选择至少 2 张轮播照片"
            return
        }
        val selection = draft
        state.savingWallpaper = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { selection.persist(app, original) }
                BeichenThemeState.updateWallpaperAccent(selection.accentArgb)
                state.wallpaper = selection
                Toast.makeText(app, if (selection == WallpaperStyle()) "已恢复默认壁纸" else "壁纸已应用",
                    Toast.LENGTH_SHORT).show()
                onApplied()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? IOException)?.message ?: "应用失败，请检查手机剩余空间"
            } finally {
                state.savingWallpaper = false
            }
        }
    }

    fun resetPosition() {
        if (!busy) draft = draft.copy(offsetX = 0f, offsetY = 0f)
    }

    @Composable
    fun controls(modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BeichenButton("相册", {
                    error = null
                    try {
                        album.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        openFiles()
                    } catch (_: Exception) {
                        error = "无法打开相册，请点「文件」选择图片"
                    }
                }, Modifier.weight(1f), icon = Icons.Outlined.PhotoLibrary, enabled = !busy,
                    horizontalPadding = 4.dp)
                BeichenButton("文件", ::openFiles, Modifier.weight(1f), icon = Icons.Outlined.FolderOpen,
                    enabled = !busy, horizontalPadding = 4.dp)
                BeichenButton("恢复默认", {
                    draft = WallpaperStyle()
                    error = null
                }, Modifier.weight(1.3f), variant = BeichenButtonVariant.Outlined, icon = Icons.Outlined.RestartAlt,
                    enabled = !busy && draft != WallpaperStyle(), horizontalPadding = 4.dp)
            }
            BeichenButton(
                text = if (draft.slideshow && draft.slideCount > 1)
                    "壁纸自动播放 · 每 ${draft.slideshowSeconds} 秒（${draft.slideCount} 张）"
                else if (draft.slides != null) "壁纸自动播放 · 已暂停（${draft.slideCount} 张）" else "壁纸自动播放",
                onClick = { state.wallpaperSlideshowPanel = true; error = null },
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Outlined.Slideshow,
                enabled = !busy,
                horizontalPadding = 8.dp,
            )
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(ink.panel).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("背景调暗", Modifier.weight(1f), color = ink.primary, fontSize = 12.sp)
                    Text("${draft.dim}%", color = ink.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(draft.dim.toFloat(), { draft = draft.copy(dim = it.roundToInt()) },
                    modifier = Modifier.semantics { contentDescription = "背景调暗" },
                    enabled = !busy, valueRange = 0f..MAX_DIM.toFloat(),
                    colors = SliderDefaults.colors(thumbColor = ink.accent, activeTrackColor = ink.accent,
                        inactiveTrackColor = ink.stroke))
                if (draft.offsetX != 0f || draft.offsetY != 0f) {
                    TextButton(onClick = ::resetPosition, enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                        Text("重置照片位置", color = ink.accent, fontSize = 11.sp)
                    }
                }
                HorizontalDivider(color = ink.stroke)
                BeichenSwitchRow("同时用于工具中心", draft.tools,
                    { if (!busy) draft = draft.copy(tools = it) })
            }
            Text(error ?: "壁纸仅保存在本机，拍摄和导星画面保持原样。",
                color = if (error != null) Beichen.colors.warn else ink.secondary, fontSize = 11.sp, lineHeight = 15.sp)
            BeichenButton(if (importing) "读取图片中" else "应用壁纸", ::applyChanges, Modifier.fillMaxWidth(),
                variant = BeichenButtonVariant.Primary, enabled = !busy && draft != original, loading = busy)
        }
    }

    @Composable
    fun slideshowControls(modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { state.wallpaperSlideshowPanel = false }, enabled = !busy) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = ink.primary)
                }
                Text("壁纸自动播放", color = ink.primary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(ink.panel).padding(horizontal = 14.dp, vertical = 6.dp)) {
                BeichenSwitchRow("开启自动播放", draft.slideshow,
                    { if (!busy) draft = draft.copy(slideshow = it) },
                    subtitle = "关闭后保留当前壁纸和已选照片")
                HorizontalDivider(color = ink.stroke)
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("播放速度", Modifier.weight(1f), color = ink.primary, fontSize = 12.sp)
                    Text("每 ${draft.slideshowSeconds} 秒", color = ink.accent, fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (seconds in SLIDESHOW_SPEEDS) {
                        BeichenButton("$seconds 秒", { if (!busy) draft = draft.copy(slideshowSeconds = seconds) },
                            Modifier.weight(1f),
                            variant = if (draft.slideshowSeconds == seconds) BeichenButtonVariant.Primary
                            else BeichenButtonVariant.Tonal,
                            enabled = !busy, horizontalPadding = 4.dp)
                    }
                }
                HorizontalDivider(color = ink.stroke)
                Text("轮播照片（可多选）", Modifier.padding(top = 10.dp), color = ink.primary,
                    fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton("相册多选", {
                        error = null
                        try {
                            albumMultiple.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        } catch (_: ActivityNotFoundException) {
                            openMultipleFiles()
                        } catch (_: Exception) {
                            error = "无法打开相册，请点「文件多选」选择图片"
                        }
                    }, Modifier.weight(1f), icon = Icons.Outlined.PhotoLibrary, enabled = !busy,
                        horizontalPadding = 4.dp)
                    BeichenButton("文件多选", ::openMultipleFiles, Modifier.weight(1f),
                        icon = Icons.Outlined.FolderOpen, enabled = !busy, horizontalPadding = 4.dp)
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("已选 ${draft.slideCount} 张（最多 ${WallpaperStore.MAX_SLIDES} 张）",
                        Modifier.weight(1f), color = ink.secondary, fontSize = 11.sp)
                    if (draft.slides != null) {
                        TextButton(onClick = {
                            draft = draft.copy(photo = null, slides = null, slideIndex = 0, slideshow = false,
                                accentArgb = WallpaperAccent.DEFAULT)
                            error = null
                        }, enabled = !busy, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                            Text("清空照片", color = Beichen.colors.warn, fontSize = 11.sp)
                        }
                    }
                }
            }
            Text(error ?: "选择 2 至 20 张照片，在主页渐变切换。可拖动预览图调整位置。",
                color = if (error != null) Beichen.colors.warn else ink.secondary, fontSize = 11.sp, lineHeight = 15.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BeichenButton("返回", { state.wallpaperSlideshowPanel = false }, Modifier.weight(1f),
                    variant = BeichenButtonVariant.Outlined, enabled = !busy, horizontalPadding = 4.dp)
                BeichenButton(if (importing) "读取图片中" else "应用壁纸", ::applyChanges, Modifier.weight(1.4f),
                    variant = BeichenButtonVariant.Primary, enabled = !busy && draft != original, loading = busy,
                    horizontalPadding = 4.dp)
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // 与主页全屏背景使用相同的宽高比，包含系统栏和刘海留白。
        val view = LocalView.current
        val ratio = if (view.width > 0 && view.height > 0) view.width.toFloat() / view.height
            else maxWidth.value / maxHeight.value.coerceAtLeast(1f)
        if (maxWidth >= 580.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            val panelWidth = minOf(maxWidth * .42f, 370.dp)
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    WallpaperPreview(draft, previewInk, Modifier.aspectRatio(ratio)) { x, y ->
                        draft = draft.copy(offsetX = x, offsetY = y)
                    }
                }
                val panel = Modifier.width(panelWidth).verticalScroll(rememberScrollState())
                if (slideshowPanel) slideshowControls(panel) else controls(panel)
            }
        } else {
            val previewHeight = maxHeight * .48f
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                WallpaperPreview(draft, previewInk, Modifier.heightIn(max = previewHeight).aspectRatio(ratio)) { x, y ->
                    draft = draft.copy(offsetX = x, offsetY = y)
                }
                if (slideshowPanel) slideshowControls(Modifier.fillMaxWidth()) else controls(Modifier.fillMaxWidth())
            }
        }
    }
}

/** 缩略图沿用主页的裁切与滤镜，预览不启动定位或设备扫描；支持拖动调整照片位置。 */
@Composable
private fun WallpaperPreview(
    style: WallpaperStyle, ink: HorizonInk, modifier: Modifier,
    onOffsetChange: (Float, Float) -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    var dragging by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(style.offsetX to style.offsetY)
    val changeOffset by rememberUpdatedState(onOffsetChange)
    BoxWithConstraints(
        modifier.clip(shape).border(1.dp, ink.stroke, shape)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, dragAmount ->
                    change.consume()
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    val height = size.height.toFloat().coerceAtLeast(1f)
                    val (offsetX, offsetY) = current
                    changeOffset(
                        (offsetX - 2f * dragAmount.x / width).coerceIn(-1f, 1f),
                        (offsetY - 2f * dragAmount.y / height).coerceIn(-1f, 1f),
                    )
                }
            }
            .semantics { contentDescription = "拖动调整壁纸位置" },
    ) {
        WallpaperBackdrop(style, ink, Modifier.matchParentSize())
        val time = remember { SimpleDateFormat("HH:mm", Locale.ROOT).format(Date()) }
        val pad = minOf(maxWidth, maxHeight) * .08f
        Row(Modifier.padding(pad), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.ic_brand), null, Modifier.size(16.dp), tint = ink.accent)
            Text("主页预览", color = ink.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Icon(Icons.Outlined.OpenWith, "拖动调整壁纸位置", Modifier.align(Alignment.TopEnd).padding(pad).size(20.dp),
            tint = ink.accent.copy(alpha = if (dragging) 1f else .7f))
        Text(time, Modifier.align(Alignment.CenterStart).padding(start = pad), color = ink.primary,
            fontSize = minOf(maxWidth.value * .21f, maxHeight.value * .23f, 56f).sp,
            fontWeight = FontWeight.Light, letterSpacing = (-1.5).sp)
    }
}
