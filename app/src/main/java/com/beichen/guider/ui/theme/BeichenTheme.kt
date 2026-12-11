package com.beichen.guider.ui.theme

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.beichen.guider.util.Prefs

/**
 * 北辰导星统一色彩令牌（支持「深空极光」与天文「夜间红光」双主题）。
 */
@Immutable
data class BeichenColors(
    val isRedMode: Boolean,
    val bgDeep: Color,
    val bgCanvas: Color,
    val bgGlow: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceHighest: Color,
    val surfaceInput: Color,
    val surfaceGlass: Color,
    val border: Color,
    val borderSubtle: Color,
    val borderAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val raColor: Color,
    val decColor: Color,
)

val DeepSpacePalette = BeichenColors(
    isRedMode = false,
    bgDeep = Color(0xFF0B1018),
    bgCanvas = Color(0xFF0B1018),
    bgGlow = Color(0xFF0B1018),
    surface = Color(0xFF141D29),
    surfaceElevated = Color(0xFF1D2838),
    surfaceHighest = Color(0xFF263447),
    surfaceInput = Color(0xFF0F1620),
    surfaceGlass = Color(0xD9111924),
    border = Color(0xFF233143),
    borderSubtle = Color(0xFF1B2736),
    borderAccent = Color(0xFF3CC7B2),
    textPrimary = Color(0xFFEEF4FB),
    textSecondary = Color(0xFF8C9EB2),
    textMuted = Color(0xFF5D7085),
    accent = Color(0xFF45D6C0),
    accentSoft = Color(0xFF163A3B),
    onAccent = Color(0xFF052420),
    ok = Color(0xFF56D49B),
    okSoft = Color(0xFF143428),
    warn = Color(0xFFF3B75E),
    warnSoft = Color(0xFF3A2A15),
    danger = Color(0xFFF2666E),
    dangerSoft = Color(0xFF361A20),
    raColor = Color(0xFF42CFE3),
    decColor = Color(0xFFF2A555),
)

val NightRedPalette = BeichenColors(
    isRedMode = true,
    bgDeep = Color(0xFF0D0406),
    bgCanvas = Color(0xFF0D0406),
    bgGlow = Color(0xFF0D0406),
    surface = Color(0xFF1A090C),
    surfaceElevated = Color(0xFF260E12),
    surfaceHighest = Color(0xFF34141A),
    surfaceInput = Color(0xFF130608),
    surfaceGlass = Color(0xDD17070A),
    border = Color(0xFF441921),
    borderSubtle = Color(0xFF2F1016),
    borderAccent = Color(0xFFD9454E),
    textPrimary = Color(0xFFF4B8BA),
    textSecondary = Color(0xFFB56C70),
    textMuted = Color(0xFF7A4448),
    accent = Color(0xFFE34B53),
    accentSoft = Color(0xFF3B1016),
    onAccent = Color(0xFF1D0406),
    ok = Color(0xFFE06D58),
    okSoft = Color(0xFF381611),
    warn = Color(0xFFDF874B),
    warnSoft = Color(0xFF381F10),
    danger = Color(0xFFFF3A44),
    dangerSoft = Color(0xFF471015),
    raColor = Color(0xFFE85A60),
    decColor = Color(0xFFCC824B),
)

val LocalBeichenColors = staticCompositionLocalOf { DeepSpacePalette }

/**
 * 进程级主题状态：任意页面切换「夜间红光模式」，全部 Compose 页面即时响应并落盘。
 */
object BeichenThemeState {
    var nightRed by mutableStateOf(false)
        private set
    private var loaded = false

    fun init(ctx: Context) {
        if (!loaded) {
            nightRed = Prefs(ctx).nightRedMode
            loaded = true
        }
    }

    fun toggle(ctx: Context) {
        setNightRed(ctx, !nightRed)
    }

    fun setNightRed(ctx: Context, enabled: Boolean) {
        nightRed = enabled
        loaded = true
        Prefs(ctx).nightRedMode = enabled
    }
}

private val BeichenTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.2.sp,
    ),
    titleMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.15.sp,
    ),
    titleSmall = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 17.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 15.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.25.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.3.sp,
    ),
)

val MonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.sp,
    fontWeight = FontWeight.Medium,
)

@Composable
fun BeichenTheme(
    nightRed: Boolean = BeichenThemeState.nightRed,
    content: @Composable () -> Unit,
) {
    val target = if (nightRed) NightRedPalette else DeepSpacePalette
    val animSpec = tween<Color>(durationMillis = 220)

    val bgDeep by animateColorAsState(target.bgDeep, animSpec, label = "bgDeep")
    val bgCanvas by animateColorAsState(target.bgCanvas, animSpec, label = "bgCanvas")
    val bgGlow by animateColorAsState(target.bgGlow, animSpec, label = "bgGlow")
    val surface by animateColorAsState(target.surface, animSpec, label = "surface")
    val surfaceElevated by animateColorAsState(target.surfaceElevated, animSpec, label = "surfaceElevated")
    val surfaceHighest by animateColorAsState(target.surfaceHighest, animSpec, label = "surfaceHighest")
    val surfaceInput by animateColorAsState(target.surfaceInput, animSpec, label = "surfaceInput")
    val surfaceGlass by animateColorAsState(target.surfaceGlass, animSpec, label = "surfaceGlass")
    val border by animateColorAsState(target.border, animSpec, label = "border")
    val borderSubtle by animateColorAsState(target.borderSubtle, animSpec, label = "borderSubtle")
    val borderAccent by animateColorAsState(target.borderAccent, animSpec, label = "borderAccent")
    val textPrimary by animateColorAsState(target.textPrimary, animSpec, label = "textPrimary")
    val textSecondary by animateColorAsState(target.textSecondary, animSpec, label = "textSecondary")
    val textMuted by animateColorAsState(target.textMuted, animSpec, label = "textMuted")
    val accent by animateColorAsState(target.accent, animSpec, label = "accent")
    val accentSoft by animateColorAsState(target.accentSoft, animSpec, label = "accentSoft")
    val onAccent by animateColorAsState(target.onAccent, animSpec, label = "onAccent")

    val palette = target.copy(
        bgDeep = bgDeep,
        bgCanvas = bgCanvas,
        bgGlow = bgGlow,
        surface = surface,
        surfaceElevated = surfaceElevated,
        surfaceHighest = surfaceHighest,
        surfaceInput = surfaceInput,
        surfaceGlass = surfaceGlass,
        border = border,
        borderSubtle = borderSubtle,
        borderAccent = borderAccent,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        textMuted = textMuted,
        accent = accent,
        accentSoft = accentSoft,
        onAccent = onAccent,
    )

    val m3Scheme = darkColorScheme(
        primary = palette.accent,
        onPrimary = palette.onAccent,
        primaryContainer = palette.accentSoft,
        onPrimaryContainer = palette.accent,
        secondary = palette.accent,
        onSecondary = palette.onAccent,
        tertiary = palette.warn,
        background = palette.bgCanvas,
        onBackground = palette.textPrimary,
        surface = palette.surface,
        onSurface = palette.textPrimary,
        surfaceVariant = palette.surfaceElevated,
        onSurfaceVariant = palette.textSecondary,
        outline = palette.border,
        error = palette.danger,
        onError = palette.bgDeep,
    )

    CompositionLocalProvider(LocalBeichenColors provides palette) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = BeichenTypography,
            content = content,
        )
    }
}

object Beichen {
    val colors: BeichenColors
        @Composable get() = LocalBeichenColors.current
}

/**
 * 统一横屏沉浸式配置 + 屏幕常亮，避免每个 Activity 重复写样板代码。
 */
fun Activity.configureAstroWindow(keepScreenOn: Boolean = true) {
    if (keepScreenOn) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}
