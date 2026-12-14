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
import com.beichen.guider.util.Prefs
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay

/**
 * 地平线上（OnStepGuider）外观主题预设：
 * - AUTO：按本地时间自动切换三套极简暗色主题（17-21 日落后 / 21-03 月背 / 03-17 过境）
 * - EMBER / LUNAR / TRANSIT / AURORA：固定主题
 * - CUSTOM：用户自定义主题色（自动推导协调底色、淡高亮与高对比前景字色）
 */
enum class HorizonThemePreset(
    val prefCode: Int,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
    val previewAccentArgb: Int,
) {
    AUTO(0, "随时间自动", "自动", "傍晚日落 · 深夜月背 · 拂晓过境", 0xFFFF814B.toInt()),
    EMBER(1, "日落后", "日落", "17:00–21:00 · 暖曜石与珊瑚橙", 0xFFFF814B.toInt()),
    LUNAR(2, "月背", "月背", "21:00–03:00 · 暗月紫与星雾靛", 0xFFB9ACFF.toInt()),
    TRANSIT(3, "过境", "过境", "03:00–17:00 · 墨绿曜石与荧光青柠", 0xFFDCF56A.toInt()),
    AURORA(4, "极光青", "极光", "经典深空青绿", 0xFF45D6C0.toInt()),
    CUSTOM(5, "自定义", "自定", "自由指定专属主题色", 0xFFFF814B.toInt());

    companion object {
        fun fromPrefCode(code: Int): HorizonThemePreset =
            entries.firstOrNull { it.prefCode == code } ?: AUTO
    }
}

/**
 * 精选天文自定义主题色卡（全部在深曜石暗底上具备优秀可读性与层次）。
 */
data class CustomAccentSwatch(val name: String, val argb: Int)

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

/**
 * 按当地小时数（0..23）解析随时间自适应的主题预设：
 * - 17:00–20:59：日落后 EMBER (#FF814B)
 * - 21:00–02:59：月背 LUNAR (#B9ACFF)
 * - 03:00–16:59：过境 TRANSIT (#DCF56A)
 */
fun resolveTimePreset(hourOfDay: Int): HorizonThemePreset {
    val h = ((hourOfDay % 24) + 24) % 24
    return when {
        h in 17..20 -> HorizonThemePreset.EMBER
        h >= 21 || h < 3 -> HorizonThemePreset.LUNAR
        else -> HorizonThemePreset.TRANSIT
    }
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

fun resolvePalette(
    nightRed: Boolean,
    preset: HorizonThemePreset,
    customAccentArgb: Int,
    hourOfDay: Int,
): BeichenColors {
    if (nightRed) return NightRedPalette
    val effective = if (preset == HorizonThemePreset.AUTO) resolveTimePreset(hourOfDay) else preset
    return when (effective) {
        HorizonThemePreset.EMBER -> EmberPalette
        HorizonThemePreset.LUNAR -> LunarPalette
        HorizonThemePreset.TRANSIT -> TransitPalette
        HorizonThemePreset.AURORA -> AuroraPalette
        HorizonThemePreset.CUSTOM -> buildCustomPalette(customAccentArgb)
        HorizonThemePreset.AUTO -> EmberPalette
    }
}

val LocalBeichenColors = staticCompositionLocalOf { EmberPalette }

/**
 * 进程级主题状态：
 * - 统一管理「夜间红光模式」「随时间自适应主题」「用户自定义主题色」；
 * - 任意页面切换时，全部 Compose 页面与原生 MainActivity 视图即时同步并落盘。
 */
object BeichenThemeState {
    var nightRed by mutableStateOf(false)
        private set
    var themePreset by mutableStateOf(HorizonThemePreset.AUTO)
        private set
    var customAccentArgb by mutableIntStateOf(0xFFFF814B.toInt())
        private set
    var currentHour by mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
        private set

    private var loaded = false
    private val listeners = CopyOnWriteArrayList<(BeichenColors) -> Unit>()

    fun init(ctx: Context) {
        if (!loaded) {
            val p = Prefs(ctx)
            nightRed = p.nightRedMode
            themePreset = HorizonThemePreset.fromPrefCode(p.themeMode)
            customAccentArgb = p.customThemeColor
            currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            loaded = true
        } else {
            refreshClock()
        }
    }

    fun currentPalette(): BeichenColors =
        resolvePalette(nightRed, themePreset, customAccentArgb, currentHour)

    fun effectivePreset(): HorizonThemePreset =
        if (themePreset == HorizonThemePreset.AUTO) resolveTimePreset(currentHour) else themePreset

    fun statusDescription(): String = when {
        nightRed -> "夜间红光保护中"
        themePreset == HorizonThemePreset.AUTO -> {
            val cur = resolveTimePreset(currentHour)
            "随时间自动 · 当前「${cur.label}」"
        }
        themePreset == HorizonThemePreset.CUSTOM ->
            "自定义主题色 · ${formatHexColor(customAccentArgb)}"
        else -> "${themePreset.label} · ${themePreset.subtitle}"
    }

    fun refreshClock() {
        val nowHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (nowHour != currentHour) {
            val before = currentPalette()
            currentHour = nowHour
            val after = currentPalette()
            if (before != after) notifyListeners(after)
        }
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

    fun setThemePreset(ctx: Context, preset: HorizonThemePreset) {
        themePreset = preset
        loaded = true
        Prefs(ctx).themeMode = preset.prefCode
        refreshClock()
        notifyListeners(currentPalette())
    }

    fun setCustomAccent(ctx: Context, argb: Int) {
        val opaque = argb or (0xFF shl 24)
        customAccentArgb = opaque
        themePreset = HorizonThemePreset.CUSTOM
        loaded = true
        Prefs(ctx).apply {
            customThemeColor = opaque
            themeMode = HorizonThemePreset.CUSTOM.prefCode
        }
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
    val preset = BeichenThemeState.themePreset
    val customArgb = BeichenThemeState.customAccentArgb
    val hour = BeichenThemeState.currentHour

    // 随时间自动模式下，每 60 秒静默核对整点边界（17:00 / 21:00 / 03:00）平滑过渡
    LaunchedEffect(preset) {
        if (preset == HorizonThemePreset.AUTO) {
            while (true) {
                BeichenThemeState.refreshClock()
                delay(60_000L)
            }
        }
    }

    val target = resolvePalette(
        nightRed = nightRed,
        preset = preset,
        customAccentArgb = customArgb,
        hourOfDay = hour,
    )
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

/** Helper to convert Compose Color to Android ARGB Int cleanly */
fun Color.toAndroidInt(): Int = this.toArgb()
