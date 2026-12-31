package com.beichen.guider.ui.theme

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.location.LocationManager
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.beichen.guider.ui.WallpaperStyle
import com.beichen.guider.util.Prefs
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan
import kotlinx.coroutines.delay

/**
 * 地平线上（OnStepGuider）主题切换模式：
 * - LOCKED(0)：锁定一种配色，不随时间变化
 * - DAY_NIGHT(1)：随日出日落两时段自动切换，白天/夜晚主题色均可自由指定
 * - THREE_PERIOD(2)：白天 / 日落 / 夜晚三时段自动切换，三种状态主题色均可任意选择
 * - WALLPAPER(3)：跟随主页壁纸主色（默认）
 */
enum class HorizonThemeScheduleMode(
    val prefCode: Int,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
) {
    LOCKED(0, "锁定配色", "锁定", "固定单一主题色，不随时间变化"),
    DAY_NIGHT(1, "日出日落", "日出日落", "随日出日落自动切换白天 / 夜晚配色"),
    THREE_PERIOD(2, "三时段", "三时段", "白天 / 日落 / 夜晚三时段自动切换配色"),
    WALLPAPER(3, "跟随壁纸", "壁纸", "应用新壁纸时自动更新主题色");

    companion object {
        fun fromPrefCode(code: Int): HorizonThemeScheduleMode =
            entries.firstOrNull { it.prefCode == code } ?: WALLPAPER
    }
}

/** 各模式下可独立配置颜色的时段槽位 */
enum class ThemeSlot(val label: String) {
    WALLPAPER("壁纸主色"),
    LOCKED_SINGLE("锁定配色"),
    TWO_DAY("白天"),
    TWO_NIGHT("夜晚"),
    THREE_DAY("白天"),
    THREE_SUNSET("日落"),
    THREE_NIGHT("夜晚"),
}

/** 当地日出/日落时间窗口（以当日 00:00 起的分钟数表示） */
data class SolarWindow(
    val sunriseMin: Int = 6 * 60,
    val sunsetMin: Int = 18 * 60,
    val fromLocation: Boolean = false,
) {
    /** 三时段模式下的「日落」起始分钟（日落前 60 分钟） */
    val sunsetStartMin: Int
        get() = (sunsetMin - 60).coerceAtLeast(sunriseMin + 60)

    /** 三时段模式下的「日落」结束分钟（日落后 120 分钟，涵盖黄金时段与天文昏影） */
    val sunsetEndMin: Int
        get() = (sunsetMin + 120).coerceAtMost(23 * 60 + 30)
}

/**
 * 基于 NOAA 简化太阳赤纬与时差方程计算当日当地日出与日落时刻（分钟）。
 * 极昼/极夜或异常坐标时自动回退至 06:00 / 18:00。
 */
fun computeSolarWindow(
    dayOfYear: Int,
    latDeg: Double,
    lonDeg: Double,
    utcOffsetMinutes: Int,
): SolarWindow {
    if (!latDeg.isFinite() || !lonDeg.isFinite() || latDeg !in -89.0..89.0 || lonDeg !in -180.0..180.0) {
        return SolarWindow()
    }
    val d = dayOfYear.coerceIn(1, 366)
    val g = 2.0 * PI / 365.0 * (d - 1)
    val eqTime = 229.18 * (
        0.000075 +
            0.001868 * cos(g) -
            0.032077 * sin(g) -
            0.014615 * cos(2.0 * g) -
            0.040849 * sin(2.0 * g)
        )
    val decl = 0.006918 -
        0.399912 * cos(g) +
        0.070257 * sin(g) -
        0.006758 * cos(2.0 * g) +
        0.000907 * sin(2.0 * g) -
        0.002697 * cos(3.0 * g) +
        0.00148 * sin(3.0 * g)
    val latRad = Math.toRadians(latDeg)
    val zenithRad = Math.toRadians(90.833)
    val cosHa = (cos(zenithRad) / (cos(latRad) * cos(decl))) - tan(latRad) * tan(decl)
    if (!cosHa.isFinite() || cosHa < -0.999 || cosHa > 0.999) {
        return SolarWindow()
    }
    val haDeg = Math.toDegrees(acos(cosHa))
    val solarNoonMin = 720.0 - 4.0 * lonDeg - eqTime + utcOffsetMinutes
    val sunrise = (solarNoonMin - 4.0 * haDeg).roundToInt().coerceIn(3 * 60, 11 * 60)
    val sunset = (solarNoonMin + 4.0 * haDeg).roundToInt().coerceIn(14 * 60, 23 * 60)
    if (sunset - sunrise < 180) return SolarWindow()
    return SolarWindow(sunriseMin = sunrise, sunsetMin = sunset, fromLocation = true)
}

internal fun Calendar.solarWindowAt(latitude: Double, longitude: Double) = computeSolarWindow(
    dayOfYear = get(Calendar.DAY_OF_YEAR),
    latDeg = latitude,
    lonDeg = longitude,
    utcOffsetMinutes = (get(Calendar.ZONE_OFFSET) + get(Calendar.DST_OFFSET)) / 60_000,
)

fun formatMinuteOfDay(minuteOfDay: Int): String {
    val m = ((minuteOfDay % 1440) + 1440) % 1440
    return "%02d:%02d".format(m / 60, m % 60)
}

/** 精选天文主题色卡（含 4 套手调曜石招牌配色 + 6 套高对比深空色） */
data class CustomAccentSwatch(val name: String, val argb: Int)

const val DEFAULT_LOCKED_ARGB: Int = 0xFFFF814B.toInt()
const val DEFAULT_TWO_DAY_ARGB: Int = 0xFFFF814B.toInt()
const val DEFAULT_TWO_NIGHT_ARGB: Int = 0xFFB9ACFF.toInt()
const val DEFAULT_THREE_DAY_ARGB: Int = 0xFFDCF56A.toInt()
const val DEFAULT_THREE_SUNSET_ARGB: Int = 0xFFFF814B.toInt()
const val DEFAULT_THREE_NIGHT_ARGB: Int = 0xFFB9ACFF.toInt()

val HorizonCustomSwatches: List<CustomAccentSwatch> = listOf(
    CustomAccentSwatch("日落橙", 0xFFFF814B.toInt()),
    CustomAccentSwatch("月背紫", 0xFFB9ACFF.toInt()),
    CustomAccentSwatch("过境青柠", 0xFFDCF56A.toInt()),
    CustomAccentSwatch("极光青", 0xFF45D6C0.toInt()),
    CustomAccentSwatch("天狼蓝", 0xFF66B8FF.toInt()),
    CustomAccentSwatch("参宿金", 0xFFF7C95C.toInt()),
    CustomAccentSwatch("玫瑰星云", 0xFFFF7EB6.toInt()),
    CustomAccentSwatch("火星赤", 0xFFFF6B57.toInt()),
    CustomAccentSwatch("翡翠星团", 0xFF5CE09B.toInt()),
    CustomAccentSwatch("月光银", 0xFFD9DEE8.toInt()),
)

fun swatchNameForArgb(argb: Int): String {
    val rgb = argb and 0x00FFFFFF
    return HorizonCustomSwatches.firstOrNull { (it.argb and 0x00FFFFFF) == rgb }?.name
        ?: formatHexColor(argb)
}

/**
 * 统一色彩令牌（支持三套随时间渐变曜石主题、自定义主题色与天文「夜间红光」护眼覆盖）。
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
    val dangerBorder: Color,
    val raColor: Color,
    val decColor: Color,
)

/** 01 / 日落后 EMBER · #131415 / #F7F2E9 / #FF814B */
val EmberPalette = BeichenColors(
    isRedMode = false,
    bgDeep = Color(0xFF131415),
    bgCanvas = Color(0xFF131415),
    bgGlow = Color(0xFF131415),
    surface = Color(0xFF1A1B1D),
    surfaceElevated = Color(0xFF222427),
    surfaceHighest = Color(0xFF2C2F33),
    surfaceInput = Color(0xFF151618),
    surfaceGlass = Color(0xE81A1B1D),
    border = Color(0x18F7F2E9),
    borderSubtle = Color(0x0FF7F2E9),
    borderAccent = Color(0xFFFF814B),
    textPrimary = Color(0xFFF7F2E9),
    textSecondary = Color(0xFFA8A39A),
    textMuted = Color(0xFF736F68),
    textDisabled = Color(0xFF4C4944),
    accent = Color(0xFFFF814B),
    accentFill = Color(0xFFFF814B),
    accentSoft = Color(0xFF2C1D16),
    onAccent = Color(0xFF131415),
    ok = Color(0xFF7BD88F),
    okSoft = Color(0xFF162A1D),
    warn = Color(0xFFF4B950),
    warnSoft = Color(0xFF312512),
    danger = Color(0xFFF26D73),
    dangerSoft = Color(0xFF281517),
    dangerBorder = Color(0xFF9E3D42),
    raColor = Color(0xFF66B8FF),
    decColor = Color(0xFFFF9A5C),
)

/** 02 / 月背 LUNAR · #14131B / #F1EFF9 / #B9ACFF */
val LunarPalette = BeichenColors(
    isRedMode = false,
    bgDeep = Color(0xFF14131B),
    bgCanvas = Color(0xFF14131B),
    bgGlow = Color(0xFF14131B),
    surface = Color(0xFF1B1A24),
    surfaceElevated = Color(0xFF232230),
    surfaceHighest = Color(0xFF2E2C3E),
    surfaceInput = Color(0xFF16151E),
    surfaceGlass = Color(0xE81B1A24),
    border = Color(0x1AF1EFF9),
    borderSubtle = Color(0x10F1EFF9),
    borderAccent = Color(0xFFB9ACFF),
    textPrimary = Color(0xFFF1EFF9),
    textSecondary = Color(0xFFA6A1B8),
    textMuted = Color(0xFF726D86),
    textDisabled = Color(0xFF4B475C),
    accent = Color(0xFFB9ACFF),
    accentFill = Color(0xFFB9ACFF),
    accentSoft = Color(0xFF25213A),
    onAccent = Color(0xFF14131B),
    ok = Color(0xFF7BD88F),
    okSoft = Color(0xFF16291E),
    warn = Color(0xFFF3BA58),
    warnSoft = Color(0xFF302614),
    danger = Color(0xFFF26D73),
    dangerSoft = Color(0xFF29151A),
    dangerBorder = Color(0xFF9E3D46),
    raColor = Color(0xFF75BCFF),
    decColor = Color(0xFFF2A663),
)

/** 03 / 过境 TRANSIT · #10130F / #F1F4E9 / #DCF56A */
val TransitPalette = BeichenColors(
    isRedMode = false,
    bgDeep = Color(0xFF10130F),
    bgCanvas = Color(0xFF10130F),
    bgGlow = Color(0xFF10130F),
    surface = Color(0xFF171B16),
    surfaceElevated = Color(0xFF20251E),
    surfaceHighest = Color(0xFF2A3127),
    surfaceInput = Color(0xFF131712),
    surfaceGlass = Color(0xE8171B16),
    border = Color(0x18F1F4E9),
    borderSubtle = Color(0x0FF1F4E9),
    borderAccent = Color(0xFFDCF56A),
    textPrimary = Color(0xFFF1F4E9),
    textSecondary = Color(0xFF9FA798),
    textMuted = Color(0xFF6D7466),
    textDisabled = Color(0xFF474E42),
    accent = Color(0xFFDCF56A),
    accentFill = Color(0xFFDCF56A),
    accentSoft = Color(0xFF222B16),
    onAccent = Color(0xFF10130F),
    ok = Color(0xFF8BE07C),
    okSoft = Color(0xFF172B17),
    warn = Color(0xFFF2BC52),
    warnSoft = Color(0xFF302713),
    danger = Color(0xFFF26D73),
    dangerSoft = Color(0xFF281517),
    dangerBorder = Color(0xFF9E3D42),
    raColor = Color(0xFF6DBBFF),
    decColor = Color(0xFFF2AA5E),
)

/** 经典极光青 AURORA（曜石底色 + 极光青绿） */
val AuroraPalette = BeichenColors(
    isRedMode = false,
    bgDeep = Color(0xFF111417),
    bgCanvas = Color(0xFF111417),
    bgGlow = Color(0xFF111417),
    surface = Color(0xFF181C20),
    surfaceElevated = Color(0xFF21262C),
    surfaceHighest = Color(0xFF2B323A),
    surfaceInput = Color(0xFF13171B),
    surfaceGlass = Color(0xE8181C20),
    border = Color(0x18EDF3F7),
    borderSubtle = Color(0x0FEDF3F7),
    borderAccent = Color(0xFF45D6C0),
    textPrimary = Color(0xFFEDF3F7),
    textSecondary = Color(0xFF9CA9B6),
    textMuted = Color(0xFF6B7885),
    textDisabled = Color(0xFF47525E),
    accent = Color(0xFF45D6C0),
    accentFill = Color(0xFF45D6C0),
    accentSoft = Color(0xFF142D2B),
    onAccent = Color(0xFF0E1516),
    ok = Color(0xFF7BD88F),
    okSoft = Color(0xFF152A1D),
    warn = Color(0xFFF5B547),
    warnSoft = Color(0xFF332713),
    danger = Color(0xFFF26D73),
    dangerSoft = Color(0xFF281518),
    dangerBorder = Color(0xFF9E3D42),
    raColor = Color(0xFF5EB8FF),
    decColor = Color(0xFFF2A555),
)

/** 兼容旧符号引用（指向默认曜石日落主题） */
val DeepSpacePalette: BeichenColors = EmberPalette

/** 天文夜间红光护眼主题（最高优先级，保护暗适应视力） */
val NightRedPalette = BeichenColors(
    isRedMode = true,
    bgDeep = Color(0xFF0B0305),
    bgCanvas = Color(0xFF0B0305),
    bgGlow = Color(0xFF0B0305),
    surface = Color(0xFF16070A),
    surfaceElevated = Color(0xFF210B10),
    surfaceHighest = Color(0xFF301118),
    surfaceInput = Color(0xFF100507),
    surfaceGlass = Color(0xE816070A),
    border = Color(0x22FF6B73),
    borderSubtle = Color(0x14FF6B73),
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
    danger = Color(0xFFFF4D56),
    dangerSoft = Color(0xFF340D12),
    dangerBorder = Color(0xFFB8353D),
    raColor = Color(0xFFE85A60),
    decColor = Color(0xFFCC824B),
)

/** 日出日落两时段模式：解析当前分钟对应的槽位（白天 / 夜晚） */
fun resolveTwoPeriodSlot(minuteOfDay: Int, solar: SolarWindow = SolarWindow()): ThemeSlot {
    val m = ((minuteOfDay % 1440) + 1440) % 1440
    return if (m in solar.sunriseMin until solar.sunsetMin) ThemeSlot.TWO_DAY else ThemeSlot.TWO_NIGHT
}

/** 白天 / 日落 / 夜晚三时段模式：解析当前分钟对应的槽位 */
fun resolveThreePeriodSlot(minuteOfDay: Int, solar: SolarWindow = SolarWindow()): ThemeSlot {
    val m = ((minuteOfDay % 1440) + 1440) % 1440
    return when {
        m in solar.sunriseMin until solar.sunsetStartMin -> ThemeSlot.THREE_DAY
        m in solar.sunsetStartMin until solar.sunsetEndMin -> ThemeSlot.THREE_SUNSET
        else -> ThemeSlot.THREE_NIGHT
    }
}

fun resolveActiveSlot(
    mode: HorizonThemeScheduleMode,
    minuteOfDay: Int,
    solar: SolarWindow = SolarWindow(),
): ThemeSlot = when (mode) {
    HorizonThemeScheduleMode.WALLPAPER -> ThemeSlot.WALLPAPER
    HorizonThemeScheduleMode.LOCKED -> ThemeSlot.LOCKED_SINGLE
    HorizonThemeScheduleMode.DAY_NIGHT -> resolveTwoPeriodSlot(minuteOfDay, solar)
    HorizonThemeScheduleMode.THREE_PERIOD -> resolveThreePeriodSlot(minuteOfDay, solar)
}

/**
 * 解析用户输入的十六进制颜色字符串（支持 "#FF814B" 或 "FF814B"），非法时返回 null。
 */
fun parseHexColor(raw: String): Int? {
    val cleaned = raw.trim().removePrefix("#")
    if (cleaned.length != 6) return null
    val rgb = cleaned.toIntOrNull(16) ?: return null
    return (0xFF shl 24) or rgb
}

fun formatHexColor(argb: Int): String = "#%06X".format(argb and 0x00FFFFFF)

/**
 * 根据强调色获取完整曜石色板：
 * - 命中四套手调招牌色（日落橙 / 月背紫 / 过境青柠 / 极光青）时直接返回对应手调色板；
 * - 其余任意色值自动派生高对比曜石暗色主题。
 */
fun paletteForAccentArgb(accentArgb: Int): BeichenColors = when (accentArgb and 0x00FFFFFF) {
    0xFF814B -> EmberPalette
    0xB9ACFF -> LunarPalette
    0xDCF56A -> TransitPalette
    0x45D6C0 -> AuroraPalette
    else -> buildCustomPalette(accentArgb)
}

/**
 * 根据用户自定义强调色自动派生一整套曜石暗色主题：
 * - 底色与卡片保持极克制的 2.5%–5% 微弱色相倾向，确保层次自然高级
 * - 按 WCAG 相对亮度自动决定按钮前景文字用深曜石还是浅暖白，避免低对比度
 */
fun buildCustomPalette(accentArgb: Int): BeichenColors {
    val opaqueArgb = accentArgb or (0xFF shl 24)
    val accent = Color(opaqueArgb)
    val baseCanvas = Color(0xFF131415)
    val baseSurface = Color(0xFF1A1B1D)
    val baseElevated = Color(0xFF222427)
    val baseHighest = Color(0xFF2C2F33)
    val baseInput = Color(0xFF151618)

    val bgCanvas = lerp(baseCanvas, accent, 0.025f)
    val surface = lerp(baseSurface, accent, 0.035f)
    val surfaceElevated = lerp(baseElevated, accent, 0.045f)
    val surfaceHighest = lerp(baseHighest, accent, 0.06f)
    val surfaceInput = lerp(baseInput, accent, 0.025f)
    val accentSoft = lerp(baseCanvas, accent, 0.16f)
    val textPrimary = lerp(Color(0xFFF4F3F0), accent, 0.04f)
    val textSecondary = lerp(Color(0xFFA4A4A8), accent, 0.04f)
    val textMuted = lerp(Color(0xFF6F7075), accent, 0.04f)
    val onAccent = if (accent.luminance() >= 0.34f) Color(0xFF121315) else Color(0xFFF7F5F2)

    return BeichenColors(
        isRedMode = false,
        bgDeep = bgCanvas,
        bgCanvas = bgCanvas,
        bgGlow = bgCanvas,
        surface = surface,
        surfaceElevated = surfaceElevated,
        surfaceHighest = surfaceHighest,
        surfaceInput = surfaceInput,
        surfaceGlass = surface.copy(alpha = 0.91f),
        border = textPrimary.copy(alpha = 0.10f),
        borderSubtle = textPrimary.copy(alpha = 0.06f),
        borderAccent = accent,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        textMuted = textMuted,
        textDisabled = Color(0xFF4A4B50),
        accent = accent,
        accentFill = accent,
        accentSoft = accentSoft,
        onAccent = onAccent,
        ok = Color(0xFF7BD88F),
        okSoft = Color(0xFF162A1D),
        warn = Color(0xFFF4B950),
        warnSoft = Color(0xFF312512),
        danger = Color(0xFFF26D73),
        dangerSoft = Color(0xFF281517),
        dangerBorder = Color(0xFF9E3D42),
        raColor = Color(0xFF66B8FF),
        decColor = Color(0xFFF2A555),
    )
}

private val defaultWallpaperPalette = paletteForAccentArgb(WallpaperAccent.DEFAULT)

fun resolvePalette(
    nightRed: Boolean,
    mode: HorizonThemeScheduleMode,
    lockedArgb: Int,
    twoDayArgb: Int,
    twoNightArgb: Int,
    threeDayArgb: Int,
    threeSunsetArgb: Int,
    threeNightArgb: Int,
    minuteOfDay: Int,
    solar: SolarWindow = SolarWindow(),
    wallpaperPalette: BeichenColors = defaultWallpaperPalette,
): BeichenColors {
    if (nightRed) return NightRedPalette
    val activeAccent = when (resolveActiveSlot(mode, minuteOfDay, solar)) {
        ThemeSlot.WALLPAPER -> return wallpaperPalette
        ThemeSlot.LOCKED_SINGLE -> lockedArgb
        ThemeSlot.TWO_DAY -> twoDayArgb
        ThemeSlot.TWO_NIGHT -> twoNightArgb
        ThemeSlot.THREE_DAY -> threeDayArgb
        ThemeSlot.THREE_SUNSET -> threeSunsetArgb
        ThemeSlot.THREE_NIGHT -> threeNightArgb
    }
    return paletteForAccentArgb(activeAccent)
}

val LocalBeichenColors = staticCompositionLocalOf { EmberPalette }

/**
 * 进程级主题状态：
 * - 默认跟随壁纸，另可锁定配色或按日出日落、三时段切换；
 * - 每个时段的主题色均可自由指定，并支持最高优先级的「夜间红光护眼模式」覆盖；
 * - 任意页面切换时，全部 Compose 页面与原生 MainActivity 视图即时同步并落盘。
 */
object BeichenThemeState {
    var nightRed by mutableStateOf(false)
        private set
    var scheduleMode by mutableStateOf(HorizonThemeScheduleMode.WALLPAPER)
        private set
    private var wallpaperPalette by mutableStateOf(defaultWallpaperPalette)
    val wallpaperAccentArgb get() = wallpaperPalette.accent.toArgb()
    var lockedAccentArgb by mutableIntStateOf(DEFAULT_LOCKED_ARGB)
        private set
    var twoDayAccentArgb by mutableIntStateOf(DEFAULT_TWO_DAY_ARGB)
        private set
    var twoNightAccentArgb by mutableIntStateOf(DEFAULT_TWO_NIGHT_ARGB)
        private set
    var threeDayAccentArgb by mutableIntStateOf(DEFAULT_THREE_DAY_ARGB)
        private set
    var threeSunsetAccentArgb by mutableIntStateOf(DEFAULT_THREE_SUNSET_ARGB)
        private set
    var threeNightAccentArgb by mutableIntStateOf(DEFAULT_THREE_NIGHT_ARGB)
        private set
    var currentMinuteOfDay by mutableIntStateOf(nowMinuteOfDay())
        private set
    var solarWindow by mutableStateOf(SolarWindow())
        private set

    private var loaded = false
    private var lastSolarDay = -1
    private val listeners = CopyOnWriteArrayList<(BeichenColors) -> Unit>()

    private fun nowMinuteOfDay(cal: Calendar = Calendar.getInstance()): Int =
        cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

    @Suppress("MissingPermission")
    private fun queryPassiveSolarWindow(ctx: Context, cal: Calendar): SolarWindow {
        val loc = runCatching {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return@runCatching null
            listOf(
                LocationManager.PASSIVE_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
            ).firstNotNullOfOrNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }
        }.getOrNull() ?: return SolarWindow()

        return cal.solarWindowAt(loc.latitude, loc.longitude)
    }

    fun init(ctx: Context) {
        val appCtx = ctx.applicationContext
        if (!loaded) {
            val p = Prefs(appCtx)
            nightRed = p.nightRedMode
            scheduleMode = HorizonThemeScheduleMode.fromPrefCode(p.themeScheduleMode)
            wallpaperPalette = paletteForAccentArgb(WallpaperStyle.cachedAccent(appCtx))
            lockedAccentArgb = p.themeLockedColor
            twoDayAccentArgb = p.themeTwoDayColor
            twoNightAccentArgb = p.themeTwoNightColor
            threeDayAccentArgb = p.themeThreeDayColor
            threeSunsetAccentArgb = p.themeThreeSunsetColor
            threeNightAccentArgb = p.themeThreeNightColor
            val cal = Calendar.getInstance()
            currentMinuteOfDay = nowMinuteOfDay(cal)
            solarWindow = queryPassiveSolarWindow(appCtx, cal)
            lastSolarDay = cal.get(Calendar.DAY_OF_YEAR)
            loaded = true
        } else {
            refreshClock(appCtx)
        }
    }

    fun activeSlot(): ThemeSlot = resolveActiveSlot(scheduleMode, currentMinuteOfDay, solarWindow)

    fun colorForSlot(slot: ThemeSlot): Int = when (slot) {
        ThemeSlot.WALLPAPER -> wallpaperAccentArgb
        ThemeSlot.LOCKED_SINGLE -> lockedAccentArgb
        ThemeSlot.TWO_DAY -> twoDayAccentArgb
        ThemeSlot.TWO_NIGHT -> twoNightAccentArgb
        ThemeSlot.THREE_DAY -> threeDayAccentArgb
        ThemeSlot.THREE_SUNSET -> threeSunsetAccentArgb
        ThemeSlot.THREE_NIGHT -> threeNightAccentArgb
    }

    fun currentPalette(nightRed: Boolean = this.nightRed): BeichenColors = resolvePalette(
        nightRed = nightRed,
        mode = scheduleMode,
        lockedArgb = lockedAccentArgb,
        twoDayArgb = twoDayAccentArgb,
        twoNightArgb = twoNightAccentArgb,
        threeDayArgb = threeDayAccentArgb,
        threeSunsetArgb = threeSunsetAccentArgb,
        threeNightArgb = threeNightAccentArgb,
        minuteOfDay = currentMinuteOfDay,
        solar = solarWindow,
        wallpaperPalette = wallpaperPalette,
    )

    fun statusDescription(): String {
        if (nightRed) return "夜间红光保护中"
        val slot = activeSlot()
        val colorName = swatchNameForArgb(colorForSlot(slot))
        return when (scheduleMode) {
            HorizonThemeScheduleMode.WALLPAPER -> "跟随壁纸 · $colorName"
            HorizonThemeScheduleMode.LOCKED -> "锁定配色 · $colorName"
            HorizonThemeScheduleMode.DAY_NIGHT -> "日出日落 · 当前「${slot.label}」($colorName)"
            HorizonThemeScheduleMode.THREE_PERIOD -> "三时段 · 当前「${slot.label}」($colorName)"
        }
    }

    fun refreshClock(ctx: Context? = null) {
        val cal = Calendar.getInstance()
        val window = if (ctx != null && cal.get(Calendar.DAY_OF_YEAR) != lastSolarDay) {
            queryPassiveSolarWindow(ctx.applicationContext, cal)
        } else null
        applyClock(cal, window)
    }

    /** 首次授权的定位结果可能晚于主题初始化。仅更新当天日出日落，不保留坐标。 */
    internal fun updateSolarSite(latitude: Double, longitude: Double) {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        val cal = Calendar.getInstance()
        applyClock(cal, cal.solarWindowAt(latitude, longitude))
    }

    private fun applyClock(cal: Calendar, window: SolarWindow?) {
        val nowMin = nowMinuteOfDay(cal)
        if (window != null) lastSolarDay = cal.get(Calendar.DAY_OF_YEAR)
        if (nowMin == currentMinuteOfDay && (window == null || window == solarWindow)) return
        val before = currentPalette()
        currentMinuteOfDay = nowMin
        if (window != null) solarWindow = window
        val after = currentPalette()
        if (before != after) notifyListeners(after)
    }

    fun toggle(ctx: Context) {
        setNightRed(ctx, !nightRed)
    }

    fun setNightRed(ctx: Context, enabled: Boolean) {
        nightRed = enabled
        loaded = true
        Prefs(ctx).nightRedMode = enabled
        notifyListeners(currentPalette())
    }

    fun setScheduleMode(ctx: Context, mode: HorizonThemeScheduleMode) {
        scheduleMode = mode
        loaded = true
        Prefs(ctx).themeScheduleMode = mode.prefCode
        refreshClock(ctx)
        notifyListeners(currentPalette())
    }

    /** 主线程更新，只持有色板。离开主页释放壁纸时，工作区仍沿用同一配色。 */
    internal fun updateWallpaperAccent(argb: Int) {
        if (wallpaperAccentArgb == argb) return
        wallpaperPalette = paletteForAccentArgb(argb)
        if (scheduleMode == HorizonThemeScheduleMode.WALLPAPER && !nightRed) notifyListeners(wallpaperPalette)
    }

    fun setSlotColor(ctx: Context, slot: ThemeSlot, argb: Int) {
        val opaque = argb or (0xFF shl 24)
        val p = Prefs(ctx)
        when (slot) {
            ThemeSlot.WALLPAPER -> return
            ThemeSlot.LOCKED_SINGLE -> {
                lockedAccentArgb = opaque
                p.themeLockedColor = opaque
            }
            ThemeSlot.TWO_DAY -> {
                twoDayAccentArgb = opaque
                p.themeTwoDayColor = opaque
            }
            ThemeSlot.TWO_NIGHT -> {
                twoNightAccentArgb = opaque
                p.themeTwoNightColor = opaque
            }
            ThemeSlot.THREE_DAY -> {
                threeDayAccentArgb = opaque
                p.themeThreeDayColor = opaque
            }
            ThemeSlot.THREE_SUNSET -> {
                threeSunsetAccentArgb = opaque
                p.themeThreeSunsetColor = opaque
            }
            ThemeSlot.THREE_NIGHT -> {
                threeNightAccentArgb = opaque
                p.themeThreeNightColor = opaque
            }
        }
        loaded = true
        notifyListeners(currentPalette())
    }

    fun swapTwoPeriodColors(ctx: Context) {
        val oldDay = twoDayAccentArgb
        val oldNight = twoNightAccentArgb
        twoDayAccentArgb = oldNight
        twoNightAccentArgb = oldDay
        Prefs(ctx).apply {
            themeTwoDayColor = oldNight
            themeTwoNightColor = oldDay
        }
        loaded = true
        notifyListeners(currentPalette())
    }

    fun resetModeDefaults(ctx: Context, mode: HorizonThemeScheduleMode) {
        val p = Prefs(ctx)
        when (mode) {
            HorizonThemeScheduleMode.WALLPAPER -> return
            HorizonThemeScheduleMode.LOCKED -> {
                lockedAccentArgb = DEFAULT_LOCKED_ARGB
                p.themeLockedColor = DEFAULT_LOCKED_ARGB
            }
            HorizonThemeScheduleMode.DAY_NIGHT -> {
                twoDayAccentArgb = DEFAULT_TWO_DAY_ARGB
                twoNightAccentArgb = DEFAULT_TWO_NIGHT_ARGB
                p.themeTwoDayColor = DEFAULT_TWO_DAY_ARGB
                p.themeTwoNightColor = DEFAULT_TWO_NIGHT_ARGB
            }
            HorizonThemeScheduleMode.THREE_PERIOD -> {
                threeDayAccentArgb = DEFAULT_THREE_DAY_ARGB
                threeSunsetAccentArgb = DEFAULT_THREE_SUNSET_ARGB
                threeNightAccentArgb = DEFAULT_THREE_NIGHT_ARGB
                p.themeThreeDayColor = DEFAULT_THREE_DAY_ARGB
                p.themeThreeSunsetColor = DEFAULT_THREE_SUNSET_ARGB
                p.themeThreeNightColor = DEFAULT_THREE_NIGHT_ARGB
            }
        }
        loaded = true
        notifyListeners(currentPalette())
    }

    fun addListener(listener: (BeichenColors) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: (BeichenColors) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(palette: BeichenColors) {
        for (l in listeners) {
            runCatching { l(palette) }
        }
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
    val ctx = LocalContext.current
    val mode = BeichenThemeState.scheduleMode

    // 日出日落 / 三时段自动模式下，每 60 秒静默核对时间边界并平滑过渡配色
    LaunchedEffect(mode) {
        if (mode == HorizonThemeScheduleMode.DAY_NIGHT || mode == HorizonThemeScheduleMode.THREE_PERIOD) {
            while (true) {
                BeichenThemeState.refreshClock(ctx)
                delay(60_000L)
            }
        }
    }

    val target = BeichenThemeState.currentPalette(nightRed)
    val animSpec = tween<Color>(durationMillis = 260)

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
    val danger by animateColorAsState(target.danger, animSpec, label = "danger")
    val dangerSoft by animateColorAsState(target.dangerSoft, animSpec, label = "dangerSoft")
    val dangerBorder by animateColorAsState(target.dangerBorder, animSpec, label = "dangerBorder")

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
        danger = danger,
        dangerSoft = dangerSoft,
        dangerBorder = dangerBorder,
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
 * - 竖屏常规曜石模式：保留透明暗色状态栏与手势导航栏，边缘通透融入当前主题底色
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
    // 挖孔屏横屏时挖孔位于左右「长边」。SHORT_EDGES 只准延伸到上下短边，
    // 左右长边的挖孔区会被系统强制留黑——这正是挖孔屏左侧那条擦不掉的黑带。
    // ALWAYS(API30+) 允许内容延伸到所有挖孔边，画面/UI 才能真正铺满全屏。
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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
    // 本版本起：全应用强制横屏，取消竖屏模式。
    // 平时用 SENSOR_LANDSCAPE（左右两个横屏方向都能用）；
    // 导星/校准中 forceLock 时用 LOCKED 锁住当前横屏朝向，防止平放到托盘上误翻转。
    val target = if (forceLock) {
        ActivityInfo.SCREEN_ORIENTATION_LOCKED
    } else {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    if (requestedOrientation != target) {
        requestedOrientation = target
    }
}

/** Helper to convert Compose Color to Android ARGB Int cleanly */
fun Color.toAndroidInt(): Int = this.toArgb()
