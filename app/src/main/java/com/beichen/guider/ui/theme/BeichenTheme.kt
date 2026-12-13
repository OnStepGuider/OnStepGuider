package com.beichen.guider.ui.theme

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
    val textDisabled: Color,
    val accent: Color,
    val accentFill: Color,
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
    bgDeep = Color(0xFF070B13),
    bgCanvas = Color(0xFF070B13),
    bgGlow = Color(0xFF070B13),
    surface = Color(0xFF101827),
    surfaceElevated = Color(0xFF172235),
    surfaceHighest = Color(0xFF1F2D44),
    surfaceInput = Color(0xFF0B111C),
    surfaceGlass = Color(0xE6101827),
    border = Color(0x0FFFFFFF),
    borderSubtle = Color(0x0DFFFFFF),
    borderAccent = Color(0xFF45D6C0),
    textPrimary = Color(0xFFE6EDF7),
    textSecondary = Color(0xFF9AABC2),
    textMuted = Color(0xFF6F82A0),
    textDisabled = Color(0xFF546885),
    accent = Color(0xFF45D6C0),
    accentFill = Color(0xFF2A9E8D),
    accentSoft = Color(0xFF12302F),
    onAccent = Color(0xFFE9FFFB),
    ok = Color(0xFF7BD88F),
    okSoft = Color(0xFF132E1E),
    warn = Color(0xFFF5B547),
    warnSoft = Color(0xFF362812),
    danger = Color(0xFFFF5C66),
    dangerSoft = Color(0xFF36161B),
    raColor = Color(0xFF5EB8FF),
    decColor = Color(0xFFF2A555),
)

val NightRedPalette = BeichenColors(
    isRedMode = true,
    bgDeep = Color(0xFF0B0305),
    bgCanvas = Color(0xFF0B0305),
    bgGlow = Color(0xFF0B0305),
    surface = Color(0xFF17070A),
    surfaceElevated = Color(0xFF230B10),
    surfaceHighest = Color(0xFF321118),
    surfaceInput = Color(0xFF110507),
    surfaceGlass = Color(0xE617070A),
    border = Color(0x18FF6B73),
    borderSubtle = Color(0x12FF6B73),
    borderAccent = Color(0xFFD9454E),
    textPrimary = Color(0xFFF4B8BA),
    textSecondary = Color(0xFFB56C70),
    textMuted = Color(0xFF8C5155),
    textDisabled = Color(0xFF542D30),
    accent = Color(0xFFE34B53),
    accentFill = Color(0xFFB3363E),
    accentSoft = Color(0xFF3B1016),
    onAccent = Color(0xFFFFEAEA),
    ok = Color(0xFFE07558),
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
    fontFeatureSettings = "tnum",
    fontSize = 12.sp,
    fontWeight = FontWeight.Medium,
)

@Composable
fun BeichenTheme(
    nightRed: Boolean = BeichenThemeState.nightRed,
    immersive: Boolean = false,
    manageWindow: Boolean = true,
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
    val textDisabled by animateColorAsState(target.textDisabled, animSpec, label = "textDisabled")
    val accent by animateColorAsState(target.accent, animSpec, label = "accent")
    val accentFill by animateColorAsState(target.accentFill, animSpec, label = "accentFill")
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
        textDisabled = textDisabled,
        accent = accent,
        accentFill = accentFill,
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

    val ctx = LocalContext.current
    val cfg = LocalConfiguration.current
    LaunchedEffect(nightRed, cfg.orientation, immersive, manageWindow) {
        if (manageWindow) {
            (ctx as? Activity)?.configureAstroWindow(
                keepScreenOn = true,
                nightRed = nightRed,
                forceImmersive = immersive,
            )
        }
    }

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
 * 统一横竖屏窗口配置 + 屏幕常亮：
 * - 横屏或夜间红光模式：沉浸式隐藏状态栏与导航栏（避免白色系统图标破坏暗适应）
 * - 竖屏常规深蓝模式：保留透明暗色状态栏与手势导航栏，边缘通透融入 #070B13
 */
@Suppress("DEPRECATION")
fun Activity.configureAstroWindow(
    keepScreenOn: Boolean = true,
    nightRed: Boolean = BeichenThemeState.nightRed,
    forceImmersive: Boolean = false,
) {
    if (keepScreenOn) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.statusBarColor = android.graphics.Color.TRANSPARENT
    window.navigationBarColor = android.graphics.Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    val controller = WindowInsetsControllerCompat(window, window.decorView)
    controller.isAppearanceLightStatusBars = false
    controller.isAppearanceLightNavigationBars = false
    val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (forceImmersive || isLandscape || nightRed) {
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * 按用户偏好与导星状态应用屏幕方向：
 * - forceLock = true（导星/校准中防误转）：锁定当前实际朝向
 * - mode 0 = 跟随系统（SCREEN_ORIENTATION_USER：严格遵守系统自动旋转开关，且不允许 180° 倒置竖屏）
 * - mode 1 = 锁定竖屏（仅正向竖屏，不倒置）
 * - mode 2 = 锁定横屏（支持左右双方向横屏，不切竖屏不倒置）
 */
fun Activity.applyOrientationPreference(
    mode: Int = Prefs(this).orientationMode,
    forceLock: Boolean = false,
) {
    val target = if (forceLock) {
        ActivityInfo.SCREEN_ORIENTATION_LOCKED
    } else {
        when (mode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_USER
        }
    }
    if (requestedOrientation != target) {
        requestedOrientation = target
    }
}
