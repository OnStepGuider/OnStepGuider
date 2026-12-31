package com.beichen.guider.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_DIM = 80
private fun Context.wallpaperPrefs() = getSharedPreferences("home_appearance", Context.MODE_PRIVATE)

internal data class WallpaperStyle(
    val photo: Bitmap? = null,
    val dim: Int = 0,
    val tools: Boolean = false,
    val accentArgb: Int = photo?.let(WallpaperStore::accent) ?: WallpaperAccent.DEFAULT,
) {
    fun persist(context: Context, original: WallpaperStyle) {
        if (photo !== original.photo) {
            if (photo == null) WallpaperStore.clear(context) else WallpaperStore.save(context, photo)
        }
        context.wallpaperPrefs().edit(commit = true) {
            putInt("dim", dim)
            putBoolean("tools", tools)
            putBoolean("custom", photo != null)
            if (photo == null) remove(ACCENT) else putInt(ACCENT, accentArgb)
        }
    }

    companion object {
        private const val ACCENT = "accent_v1"

        /** 启动先读色值，进入拍摄或导星工作区无需加载壁纸位图。 */
        fun cachedAccent(context: Context): Int = context.wallpaperPrefs().run {
            if (getBoolean("custom", false)) getInt(ACCENT, WallpaperAccent.DEFAULT) else WallpaperAccent.DEFAULT
        }

        fun load(context: Context): WallpaperStyle {
            val prefs = context.wallpaperPrefs()
            val custom = prefs.getBoolean("custom", false)
            val photo = if (custom) WallpaperStore.load(context) else null
            if (custom && photo == null) {
                prefs.edit { remove(ACCENT) }
                return WallpaperStyle()
            }
            // 旧版本已有壁纸但没有取过色，首次加载时补齐缓存。
            val accent = if (photo != null && !prefs.contains(ACCENT)) {
                WallpaperStore.accent(photo).also { prefs.edit { putInt(ACCENT, it) } }
            } else cachedAccent(context)
            return WallpaperStyle(photo, prefs.getInt("dim", 0).coerceIn(0, MAX_DIM),
                prefs.getBoolean("tools", false), accent)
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
}

@Composable
internal fun WallpaperBackdrop(style: WallpaperStyle, ink: HorizonInk, modifier: Modifier, tools: Boolean = false) {
    val tint = if (ink.night) {
        ColorFilter.tint(if (style.photo != null) Color(0xFF990000) else Color.Red, BlendMode.Modulate)
    } else null
    Box(modifier.background(ink.background)) {
        val photo = style.photo
        if (photo == null) {
            Image(painterResource(R.drawable.observation_horizon), null, Modifier.matchParentSize(),
                contentScale = ContentScale.Crop, colorFilter = tint)
        } else {
            Image(remember(photo) { photo.asImageBitmap() }, null, Modifier.matchParentSize(),
                contentScale = ContentScale.Crop, colorFilter = tint)
        }
        // 工具中心的文字直接叠在图上，即使用户选了白色图片也应看得清。
        val shade = style.dim / 100f
        if (tools) {
            Box(Modifier.matchParentSize().background(ink.background.copy(alpha = .68f + .30f * shade)))
        } else {
            if (shade > 0f) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = shade)))
            if (photo != null) Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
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

@Composable
internal fun WallpaperPage(state: MainOverlayState, onApplied: () -> Unit) {
    val original = state.wallpaper
    if (original == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val app = LocalContext.current.applicationContext
    val ink = HorizonInk(Beichen.colors)
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(original) }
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
                draft = withContext(Dispatchers.IO) {
                    val image = WallpaperStore.importImage(app, uri)
                    if (previous == WallpaperStyle()) WallpaperStyle(image, dim = 30, tools = true)
                    else WallpaperStyle(image, previous.dim, previous.tools)
                }
            } catch (e: IOException) {
                error = e.message ?: "无法读取这张图片"
            } finally {
                importing = false
            }
        }
    }
    val album = rememberLauncherForActivityResult(remember { WallpaperAlbum() }, ::importPhoto)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::importPhoto)
    fun openFiles() {
        error = null
        try {
            files.launch(arrayOf("image/*"))
        } catch (_: Exception) {
            error = "无法打开文件管理器，请检查系统选图应用"
        }
    }

    fun applyChanges() {
        if (busy || draft == original) return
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
                BeichenButton("恢复默认", { draft = WallpaperStyle(); error = null }, Modifier.weight(1.3f),
                    variant = BeichenButtonVariant.Outlined, icon = Icons.Outlined.RestartAlt,
                    enabled = !busy && draft != WallpaperStyle(), horizontalPadding = 4.dp)
            }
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
                    WallpaperPreview(draft, previewInk, Modifier.aspectRatio(ratio))
                }
                controls(Modifier.width(panelWidth).verticalScroll(rememberScrollState()))
            }
        } else {
            val previewHeight = maxHeight * .48f
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                WallpaperPreview(draft, previewInk, Modifier.heightIn(max = previewHeight).aspectRatio(ratio))
                controls(Modifier.fillMaxWidth())
            }
        }
    }
}

/** 缩略图沿用主页的裁切与滤镜，预览不启动定位或设备扫描。 */
@Composable
private fun WallpaperPreview(style: WallpaperStyle, ink: HorizonInk, modifier: Modifier) {
    val shape = RoundedCornerShape(18.dp)
    BoxWithConstraints(modifier.clip(shape).border(1.dp, ink.stroke, shape)) {
        WallpaperBackdrop(style, ink, Modifier.matchParentSize())
        val time = remember { SimpleDateFormat("HH:mm", Locale.ROOT).format(Date()) }
        val pad = minOf(maxWidth, maxHeight) * .08f
        Row(Modifier.padding(pad), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.ic_brand), null, Modifier.size(16.dp), tint = ink.accent)
            Text("主页预览", color = ink.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Text(time, Modifier.align(Alignment.CenterStart).padding(start = pad), color = ink.primary,
            fontSize = minOf(maxWidth.value * .21f, maxHeight.value * .23f, 56f).sp,
            fontWeight = FontWeight.Light, letterSpacing = (-1.5).sp)
    }
}
