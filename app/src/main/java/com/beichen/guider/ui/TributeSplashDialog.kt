package com.beichen.guider.ui

import android.app.Activity
import android.graphics.Color as AndroidColor
import android.os.Build
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.beichen.guider.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 冷启动时随机触发的全屏开源致谢彩蛋。
 *
 * 采用原生矢量布局 + 60fps 动效替代固定比例视频：
 * - 100% 全屏铺满，自适应任意竖屏（16:9 / 19.5:9 / 20:9 / 21:9）、横屏、小屏与平板，无黑边、无拉伸、零解码兼容性风险；
 * - 复刻经典高饱和红黄蓝「开屏广告」视觉反差：左右竖排滚动「开源精神 / 感恩同行」灯箱、顶部彩虹闪耀「特别鸣谢」、
 *   红白斜纹「致谢开源作者」主牌匾、四周俏皮微晃贴纸、底部「致敬每一位开源贡献者」横幅及右上角经典「跳过 5s」倒计时；
 * - 倒计时结束或点击「跳过」后平滑淡出，绝不阻塞主界面初始化。
 */
class TributeSplashDialog private constructor(
    private val host: Activity,
    private val onFinished: () -> Unit,
) : ComponentDialog(host, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {

    companion object {
        private const val TOTAL_SECONDS = 5

        fun show(activity: Activity, onFinished: () -> Unit): TributeSplashDialog? {
            if (activity.isFinishing || activity.isDestroyed) {
                onFinished()
                return null
            }
            return runCatching {
                TributeSplashDialog(activity, onFinished).also { it.show() }
            }.getOrElse {
                onFinished()
                null
            }
        }
    }

    private var finishedNotified = false

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCancelable(false)
        setCanceledOnTouchOutside(false)
        setupFullscreenWindow()
        setOnDismissListener { notifyFinishedOnce() }

        val composeView = ComposeView(host).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                TributeSplashScreen(
                    totalSeconds = TOTAL_SECONDS,
                    onComplete = { dismissImmediately() },
                )
            }
        }
        setContentView(
            composeView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun setupFullscreenWindow() {
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawableResource(android.R.color.transparent)
            statusBarColor = AndroidColor.TRANSPARENT
            navigationBarColor = AndroidColor.TRANSPARENT
            WindowCompat.setDecorFitsSystemWindows(this, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                attributes = attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            WindowInsetsControllerCompat(this, decorView).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
            }
        }
    }

    fun dismissImmediately() {
        if (isShowing) {
            runCatching { super.dismiss() }
        }
        notifyFinishedOnce()
    }

    private fun notifyFinishedOnce() {
        if (finishedNotified) return
        finishedNotified = true
        onFinished()
    }
}

// ------------------------------------------------------------------ 全屏自适应开源致敬 Compose 界面

private val RetroRed = Color(0xFFFF2400)
private val RetroRedDark = Color(0xFFD91400)
private val RetroNavy = Color(0xFF0A215C)
private val RetroNavyDeep = Color(0xFF071742)
private val RetroYellow = Color(0xFFFFD800)
private val RetroOrange = Color(0xFFFF6D00)
private val RetroBlueSticker = Color(0xFF1A438A)
private val RetroCrimsonSticker = Color(0xFFCC1F1A)

@Composable
private fun TributeSplashScreen(
    totalSeconds: Int,
    onComplete: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val fadeAlpha = remember { Animatable(1f) }
    var secondsLeft by remember { mutableIntStateOf(totalSeconds) }
    var closing by remember { mutableIntStateOf(0) }

    fun finishWithFade() {
        if (closing != 0) return
        closing = 1
        scope.launch {
            fadeAlpha.animateTo(0f, animationSpec = tween(260, easing = FastOutSlowInEasing))
            onComplete()
        }
    }

    LaunchedEffect(Unit) {
        for (s in totalSeconds downTo 1) {
            secondsLeft = s
            delay(1000L)
            if (closing != 0) return@LaunchedEffect
        }
        secondsLeft = 0
        finishWithFade()
    }

    val infinite = rememberInfiniteTransition(label = "tribute")
    val rainbowPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "rainbow",
    )
    val marqueePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "marquee",
    )
    val titlePulse by infinite.animateFloat(
        initialValue = 0.985f,
        targetValue = 1.035f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    val wobble by infinite.animateFloat(
        initialValue = -2.2f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "wobble",
    )
    val stripeShift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "stripe",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(fadeAlpha.value)
            .background(
                Brush.verticalGradient(
                    colors = listOf(RetroRed, Color(0xFFF31E00), RetroRedDark),
                ),
            ),
    ) {
        // 复古光晕粒子底纹
        RetroSparkleBackdrop(phase = rainbowPhase)

        // 主体全屏自适应布局（左右灯箱通顶通底，中间按横竖屏比例自适应）
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val isLandscape = maxWidth > maxHeight
            val sideWidth = if (isLandscape) {
                (maxWidth * 0.088f).coerceIn(44.dp, 74.dp)
            } else {
                (maxWidth * 0.115f).coerceIn(36.dp, 54.dp)
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (isLandscape) 8.dp else 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 左侧竖排滚动灯箱：开源精神
                VerticalMarqueeBanner(
                    phrase = "开源精神",
                    phase = marqueePhase,
                    scrollUp = true,
                    width = sideWidth,
                    modifier = Modifier.fillMaxHeight(),
                )

                // 中央核心内容区
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = if (isLandscape) 10.dp else 6.dp),
                ) {
                    if (isLandscape) {
                        LandscapeCenterContent(
                            availW = maxWidth,
                            availH = maxHeight,
                            rainbowPhase = rainbowPhase,
                            titlePulse = titlePulse,
                            wobble = wobble,
                            stripeShift = stripeShift,
                        )
                    } else {
                        PortraitCenterContent(
                            availW = maxWidth,
                            availH = maxHeight,
                            rainbowPhase = rainbowPhase,
                            titlePulse = titlePulse,
                            wobble = wobble,
                            stripeShift = stripeShift,
                        )
                    }
                }

                // 右侧竖排滚动灯箱：感恩同行
                VerticalMarqueeBanner(
                    phrase = "感恩同行",
                    phase = marqueePhase,
                    scrollUp = false,
                    width = sideWidth,
                    modifier = Modifier.fillMaxHeight(),
                )
            }

            // 顶部悬浮经典开屏跳过胶囊（始终避开刘海与状态栏）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                // 左上角低调提示标签
                Surface(
                    modifier = Modifier.align(Alignment.CenterStart),
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0x9908101E),
                    border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                ) {
                    Text(
                        text = "非广告 · 特别致敬",
                        color = Color(0xFFE6EEF8),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }

                // 右上角经典开屏「跳过 5s」按钮
                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .clip(RoundedCornerShape(999.dp))
                        .semantics { contentDescription = "跳过开源致谢" }
                        .clickable { finishWithFade() },
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xBA000000),
                    border = BorderStroke(1.2.dp, Color(0x88FFFFFF)),
                ) {
                    Text(
                        text = if (secondsLeft > 0) "跳过 ${secondsLeft}s" else "跳过",
                        color = Color.White,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PortraitCenterContent(
    availW: Dp,
    availH: Dp,
    rainbowPhase: Float,
    titlePulse: Float,
    wobble: Float,
    stripeShift: Float,
) {
    val s = minOf(availW.value / 285f, availH.value / 640f).coerceIn(0.76f, 1.32f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = (34 * s).dp, bottom = (6 * s).dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // 1) 顶部彩虹「特别鸣谢」 + 副标题
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
        ) {
            RainbowBigTitle(
                text = "特别鸣谢",
                fontSizeSp = 44f * s,
                rainbowPhase = rainbowPhase,
                pulse = titlePulse,
            )
            Spacer(Modifier.height((4 * s).dp))
            Text(
                text = "本软件引用了大量开源源代码，\n谨向各位作者致以崇高敬意",
                color = Color.White,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    fontSize = (12.5f * s).sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = (17f * s).sp,
                    shadow = Shadow(Color(0xAA6B0000), Offset(1.5f, 1.5f), 2f),
                ),
            )
        }

        // 2) 上排俏皮倾斜贴纸
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RetroStickerBadge(
                lines = listOf("PHD2", "算法设计师"),
                bgColor = RetroYellow,
                textColor = Color(0xFF1A1000),
                borderColor = Color.White,
                angleDeg = -8f + wobble,
                scale = s,
            )
            RetroStickerBadge(
                lines = listOf("OnStep", "设计团队·霍顿"),
                bgColor = RetroCrimsonSticker,
                textColor = RetroYellow,
                borderColor = RetroYellow,
                angleDeg = 7f - wobble,
                scale = s,
            )
        }

        // 3) 中央红白斜纹致谢主牌匾
        StripedTributePlaque(
            scale = s * 1.04f,
            stripeShift = stripeShift,
            modifier = Modifier.fillMaxWidth(),
        )

        // 4) 下排俏皮倾斜贴纸
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RetroStickerBadge(
                lines = listOf("星图开源设计师"),
                bgColor = RetroBlueSticker,
                textColor = Color.White,
                borderColor = Color.White,
                angleDeg = 6f + wobble,
                scale = s,
            )
            RetroStickerBadge(
                lines = listOf("开源万岁"),
                bgColor = RetroCrimsonSticker,
                textColor = Color.White,
                borderColor = RetroYellow,
                angleDeg = -7f - wobble,
                scale = s,
            )
        }

        // 5) 底部横幅 + 地平线上落版
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((8 * s).dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            BottomSaluteRibbon(scale = s)
            BrandSignatureFooter(scale = s)
        }
    }
}

@Composable
private fun LandscapeCenterContent(
    availW: Dp,
    availH: Dp,
    rainbowPhase: Float,
    titlePulse: Float,
    wobble: Float,
    stripeShift: Float,
) {
    val s = minOf(availW.value / 610f, availH.value / 350f).coerceIn(0.68f, 1.28f)
    val showSideStickers = availW >= 460.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = (4 * s).dp, bottom = (3 * s).dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // 1) 顶部彩虹「特别鸣谢」 + 一行副标题
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RainbowBigTitle(
                text = "特别鸣谢",
                fontSizeSp = 34f * s,
                rainbowPhase = rainbowPhase,
                pulse = titlePulse,
            )
            Text(
                text = "本软件引用了大量开源源代码，谨向各位作者致以崇高敬意",
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = (11.5f * s).sp,
                    fontWeight = FontWeight.Bold,
                    shadow = Shadow(Color(0xAA6B0000), Offset(1.5f, 1.5f), 2f),
                ),
            )
        }

        // 2) 中段白底广告板：左侧贴纸 + 中央斜纹主牌匾 + 右侧贴纸（高保真复刻原片横版构图）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(vertical = (4 * s).dp)
                .clip(RoundedCornerShape((8 * s).dp))
                .background(Color(0xFFFDFDFD))
                .padding(horizontal = (8 * s).dp, vertical = (5 * s).dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((8 * s).dp),
            ) {
                if (showSideStickers) {
                    Column(
                        modifier = Modifier
                            .weight(0.24f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        RetroStickerBadge(
                            lines = listOf("PHD2", "算法设计师"),
                            bgColor = RetroYellow,
                            textColor = Color(0xFF1A1000),
                            borderColor = RetroRedDark,
                            angleDeg = 10f + wobble,
                            scale = s * 0.84f,
                        )
                        RetroStickerBadge(
                            lines = listOf("OnStep", "设计团队·霍顿"),
                            bgColor = RetroCrimsonSticker,
                            textColor = RetroYellow,
                            borderColor = RetroYellow,
                            angleDeg = 8f - wobble,
                            scale = s * 0.84f,
                        )
                        RetroStickerBadge(
                            lines = listOf("星图开源设计师"),
                            bgColor = RetroBlueSticker,
                            textColor = Color.White,
                            borderColor = Color(0xFFBDD4FF),
                            angleDeg = 10f + wobble,
                            scale = s * 0.80f,
                        )
                        RetroStickerBadge(
                            lines = listOf("开源万岁"),
                            bgColor = RetroCrimsonSticker,
                            textColor = Color.White,
                            borderColor = RetroYellow,
                            angleDeg = -8f - wobble,
                            scale = s * 0.86f,
                        )
                    }
                }

                StripedTributePlaque(
                    scale = s * 0.86f,
                    stripeShift = stripeShift,
                    compact = true,
                    modifier = Modifier.weight(if (showSideStickers) 0.52f else 1f),
                )

                if (showSideStickers) {
                    Column(
                        modifier = Modifier
                            .weight(0.24f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        RetroStickerBadge(
                            lines = listOf("PHD2", "算法设计师"),
                            bgColor = RetroYellow,
                            textColor = Color(0xFF1A1000),
                            borderColor = RetroRedDark,
                            angleDeg = -10f - wobble,
                            scale = s * 0.84f,
                        )
                        RetroStickerBadge(
                            lines = listOf("OnStep", "设计团队·霍顿"),
                            bgColor = RetroCrimsonSticker,
                            textColor = RetroYellow,
                            borderColor = RetroYellow,
                            angleDeg = -8f + wobble,
                            scale = s * 0.84f,
                        )
                        RetroStickerBadge(
                            lines = listOf("星图开源设计师"),
                            bgColor = RetroBlueSticker,
                            textColor = Color.White,
                            borderColor = Color(0xFFBDD4FF),
                            angleDeg = -10f - wobble,
                            scale = s * 0.80f,
                        )
                        RetroStickerBadge(
                            lines = listOf("开源万岁"),
                            bgColor = RetroCrimsonSticker,
                            textColor = Color.White,
                            borderColor = RetroYellow,
                            angleDeg = 8f + wobble,
                            scale = s * 0.86f,
                        )
                    }
                }
            }
        }

        // 3) 底部致敬横幅 + 紧凑品牌落版
        BottomSaluteRibbon(scale = s * 0.90f)
        Spacer(Modifier.height((2 * s).dp))
        BrandSignatureFooter(scale = s * 0.86f)
    }
}

/** 彩虹动态描边大字「特别鸣谢」 */
@Composable
private fun RainbowBigTitle(
    text: String,
    fontSizeSp: Float,
    rainbowPhase: Float,
    pulse: Float,
) {
    val palette = listOf(
        Color(0xFFFFEA00),
        Color(0xFF00FF66),
        Color(0xFF00E5FF),
        Color(0xFF448AFF),
        Color(0xFFE040FB),
        Color(0xFFFFEA00),
        Color(0xFF00FF66),
        Color(0xFF00E5FF),
    )
    val startShift = rainbowPhase * 600f
    val brush = Brush.linearGradient(
        colors = palette,
        start = Offset(startShift - 300f, 0f),
        end = Offset(startShift + 300f, 120f),
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.scale(pulse),
    ) {
        // 外层粗描边发光
        Text(
            text = text,
            maxLines = 1,
            style = TextStyle(
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 4.sp,
                color = Color(0xFFFFF176),
                drawStyle = Stroke(width = (fontSizeSp * 0.16f).coerceAtLeast(4f), join = StrokeJoin.Round),
                shadow = Shadow(Color(0xBB8A0000), Offset(0f, 4f), 10f),
            ),
        )
        // 内层流光彩虹填充
        Text(
            text = text,
            maxLines = 1,
            style = TextStyle(
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 4.sp,
                brush = brush,
            ),
        )
    }
}

/** 中央红白斜纹警戒边框致谢主牌匾 */
@Composable
private fun StripedTributePlaque(
    scale: Float,
    stripeShift: Float,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val borderThickness = ((if (compact) 7f else 9f) * scale).dp
    val headPadV = ((if (compact) 4f else 6f) * scale).dp
    val bodyPadV = ((if (compact) 6f else 9f) * scale).dp
    val bodyGap = ((if (compact) 2.5f else 4f) * scale).dp
    val footPadV = ((if (compact) 4f else 6f) * scale).dp
    Box(
        modifier = modifier
            .clip(RoundedCornerShape((8 * scale).dp))
            .background(Color.White),
    ) {
        // 动态红白斜纹边框
        Canvas(modifier = Modifier.matchParentSize()) {
            val stripeW = 14.dp.toPx() * scale
            val period = stripeW * 2f
            val offset = stripeShift * period
            val diag = size.width + size.height + period * 2
            var x = -size.height - period + offset
            while (x < diag) {
                val path = Path().apply {
                    moveTo(x, 0f)
                    lineTo(x + stripeW, 0f)
                    lineTo(x + stripeW - size.height, size.height)
                    lineTo(x - size.height, size.height)
                    close()
                }
                drawPath(path, color = Color(0xFFE31B0C))
                x += period
            }
        }

        // 内层三段式经典牌匾（红顶 / 深蓝中 / 亮黄底）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(borderThickness)
                .border((1.5f * scale).dp, RetroNavyDeep),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 红底黄字标题
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFFD91604), Color(0xFFFF3D00), Color(0xFFD91604)),
                        ),
                    )
                    .padding(vertical = headPadV, horizontal = (8 * scale).dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "致谢开源作者",
                    color = RetroYellow,
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = ((if (compact) 19.5f else 22f) * scale).sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        shadow = Shadow(Color(0xAA4A0000), Offset(1.5f, 1.5f), 2f),
                    ),
                )
            }

            // 深蓝底白字开源致谢名单
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RetroNavy)
                    .padding(vertical = bodyPadV, horizontal = (8 * scale).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(bodyGap),
            ) {
                Text(
                    text = "PHD2 算法设计师",
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = ((if (compact) 15.5f else 17f) * scale).sp,
                        fontWeight = FontWeight.ExtraBold,
                    ),
                )
                Text(
                    text = "OnStep 设计团队 · 霍华德·霍顿",
                    color = Color(0xFFEAF2FF),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = ((if (compact) 12.5f else 13.5f) * scale).sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Text(
                    text = "星图开源设计师",
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = ((if (compact) 14.5f else 16f) * scale).sp,
                        fontWeight = FontWeight.ExtraBold,
                    ),
                )
            }

            // 亮黄底黑字「感谢分享」
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RetroYellow)
                    .padding(vertical = footPadV, horizontal = (8 * scale).dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "感谢分享",
                    color = Color(0xFF141414),
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = ((if (compact) 21f else 24f) * scale).sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 3.sp,
                    ),
                )
            }
        }
    }
}

/** 左右竖排无缝滚动灯箱（开源精神 / 感恩同行） */
@Composable
private fun VerticalMarqueeBanner(
    phrase: String,
    phase: Float,
    scrollUp: Boolean,
    width: Dp,
    modifier: Modifier = Modifier,
) {
    val chars = phrase.toList()
    BoxWithConstraints(
        modifier = modifier
            .width(width)
            .clip(RoundedCornerShape(6.dp))
            .background(RetroNavyDeep)
            .border(1.5.dp, RetroYellow.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
            .clipToBounds(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val cellH = (width.value * 1.06f).coerceIn(36f, 64f)
        val phraseH = cellH * chars.size
        val repeatCount = ((maxHeight.value / phraseH).toInt() + 3).coerceAtLeast(4)
        val shiftDp = if (scrollUp) {
            -phase * phraseH
        } else {
            -(1f - phase) * phraseH
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationY = shiftDp.dp.toPx() },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            repeat(repeatCount) {
                chars.forEach { ch ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cellH.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = ch.toString(),
                            color = RetroYellow,
                            style = TextStyle(
                                fontSize = (width.value * 0.62f).coerceIn(22f, 40f).sp,
                                fontWeight = FontWeight.Black,
                                shadow = Shadow(Color(0xCC000000), Offset(2f, 2f), 3f),
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** 四周俏皮倾斜贴纸标签 */
@Composable
private fun RetroStickerBadge(
    lines: List<String>,
    bgColor: Color,
    textColor: Color,
    borderColor: Color,
    angleDeg: Float,
    scale: Float,
) {
    Surface(
        modifier = Modifier.rotate(angleDeg),
        shape = RoundedCornerShape((4 * scale).dp),
        color = bgColor,
        border = BorderStroke((1.5f * scale).dp, borderColor),
        shadowElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = (8 * scale).dp, vertical = (4 * scale).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            lines.forEachIndexed { idx, line ->
                Text(
                    text = line,
                    color = textColor,
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = ((if (idx == 0 && lines.size > 1) 12.5f else 11.5f) * scale).sp,
                        fontWeight = FontWeight.Black,
                    ),
                )
            }
        }
    }
}

/** 底部「[开源] 致敬每一位开源贡献者 [致谢]」横幅 */
@Composable
private fun BottomSaluteRibbon(scale: Float) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape((6 * scale).dp))
            .background(RetroOrange)
            .border((1.5f * scale).dp, RetroYellow, RoundedCornerShape((6 * scale).dp))
            .padding(horizontal = (6 * scale).dp, vertical = (5 * scale).dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        RibbonTag("开源", scale)
        Spacer(Modifier.width((6 * scale).dp))
        Text(
            text = "致敬每一位开源贡献者",
            color = RetroYellow,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = (14.5f * scale).sp,
                fontWeight = FontWeight.Black,
                shadow = Shadow(Color(0xAA7A1800), Offset(1.5f, 1.5f), 2f),
            ),
        )
        Spacer(Modifier.width((6 * scale).dp))
        RibbonTag("致谢", scale)
    }
}

@Composable
private fun RibbonTag(label: String, scale: Float) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape((4 * scale).dp))
            .background(RetroNavyDeep)
            .border(1.dp, RetroYellow, RoundedCornerShape((4 * scale).dp))
            .padding(horizontal = (5 * scale).dp, vertical = (2 * scale).dp),
    ) {
        Text(
            text = label,
            color = RetroYellow,
            fontSize = (11f * scale).sp,
            fontWeight = FontWeight.Black,
        )
    }
}

/** 底部品牌落版：点破「绝无广告，纯粹致敬」 */
@Composable
private fun BrandSignatureFooter(scale: Float) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color(0xB8070E1A),
        border = BorderStroke(1.dp, Color(0x44FFFFFF)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = (12 * scale).dp, vertical = (5 * scale).dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((6 * scale).dp),
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_brand),
                contentDescription = "地平线上",
                modifier = Modifier.size((16 * scale).dp),
            )
            Text(
                text = "地平线上 · 绝无商业广告 · 致敬开源精神",
                color = Color(0xFFE6EEF8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = (10.5f * scale).sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** 复古放射星芒闪光底纹 */
@Composable
private fun RetroSparkleBackdrop(phase: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.45f
        val maxR = maxOf(size.width, size.height) * 0.72f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x55FFE600), Color(0x18FF6D00), Color.Transparent),
                center = Offset(cx, cy),
                radius = maxR,
            ),
            radius = maxR,
            center = Offset(cx, cy),
        )
        // 闪烁星点装饰
        val spots = listOf(
            0.18f to 0.14f,
            0.82f to 0.16f,
            0.22f to 0.84f,
            0.79f to 0.82f,
            0.50f to 0.08f,
        )
        spots.forEachIndexed { i, (fx, fy) ->
            val a = ((kotlin.math.sin((phase * 2 * Math.PI + i * 1.3)).toFloat() + 1f) * 0.5f)
            drawCircle(
                color = Color(0xFFFFF59D).copy(alpha = 0.25f + 0.45f * a),
                radius = (3f + 4f * a).dp.toPx(),
                center = Offset(size.width * fx, size.height * fy),
            )
        }
    }
}
