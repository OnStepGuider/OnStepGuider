package com.beichen.guider.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.beichen.guider.camera.astro.*
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import com.beichen.guider.focus.FocusReading
import com.beichen.guider.observing.CaptureRun
import com.beichen.guider.observing.CapturePause
import com.beichen.guider.observing.PhoneThermals
import com.beichen.guider.storage.PhotoFolders
import com.beichen.guider.ui.components.*
import com.beichen.guider.ui.theme.Beichen
import kotlinx.coroutines.*

@Composable
internal fun AstroRoleDialog(
    name: String, deviceId: Int, guideHint: String?, mainHint: String?, uvc: Boolean = false,
    choose: (AstroRole?) -> Unit,
) {
    val c = Beichen.colors
    ConsoleDialog({ choose(null) }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 14.dp).widthIn(max = 430.dp).fillMaxWidth(),
            color = c.surface, shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(if (uvc) "这台 UVC 相机用来做什么？" else "这台天文相机用来做什么？",
                    color = c.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("$name  ·  USB #$deviceId", color = c.accent, fontSize = 13.sp)
                BeichenButton("作为导星相机", { choose(AstroRole.GUIDE) }, Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.GpsFixed, enabled = guideHint == null, height = 44.dp, fontSize = 14.sp)
                Text(guideHint ?: "在导星页选星、校准和跟踪", color = if (guideHint == null) c.textSecondary else c.warn,
                    fontSize = 12.sp)
                BeichenButton("作为主相机", { choose(AstroRole.MAIN) }, Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.PhotoCamera, enabled = mainHint == null, height = 44.dp, fontSize = 14.sp)
                Text(mainHint ?: if (uvc) "实时预览、拍摄 JPEG 照片或录制无声 MP4 视频" else "在主相机页预览、单拍或连拍，保存 FITS",
                    color = if (mainHint == null) c.textSecondary else c.warn,
                    fontSize = 12.sp)
                BeichenButton("暂不连接", { choose(null) }, Modifier.fillMaxWidth(), BeichenButtonVariant.Ghost)
            }
        }
    }
}

/** The activity owns this session so changing tabs or rotating does not interrupt a sequence. */
internal class MainAstroSession<T>(
    val target: T,
    val name: String,
    private val capture: suspend (
        Context, T, MainExposure, Boolean,
        AstroStarted, AstroReceived,
    ) -> Unit,
) {
    var settings by mutableStateOf(MainExposure(1_000_000, 100, 1))
    var preview by mutableStateOf<Bitmap?>(null)
    var captureRun by mutableStateOf<CaptureRun?>(null)
        private set
    var quality by mutableStateOf<AstroImageQuality?>(null)
        private set
    var status by mutableStateOf("已就绪，预览时不保存照片")
    var detail by mutableStateOf("Bin 1 · FITS · 仅预览自动拉伸")
    var lastSaved by mutableStateOf("")
    var previewing by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var capability by mutableStateOf<AstroCameraCapabilities?>(null)
    private var job: Job? = null

    fun stop() { job?.cancel() }

    suspend fun <R> withFocus(
        context: Context, meter: FocusMeter = FocusMeter(), block: suspend (suspend () -> FocusReading) -> R,
    ): R = coroutineScope {
        check(!busy) { "请先停止主相机预览或拍摄" }
        val params = settings.copy(frames = 1)
        busy = true
        job = coroutineContext.job
        failed = false
        status = "自动调焦中 · 不保存照片"
        try {
            block {
                // SDK 可能提前开始下一次曝光。每个位置单独开流，关闭驱动后才允许移动。
                val (frame, caps) = withContext(Dispatchers.IO) {
                    var shot: Pair<AstroPhoto, AstroCameraCapabilities>? = null
                    capture(context, target, params, false, { _, _ -> }) { index, image, caps, _ ->
                        check(index == 1 && shot == null) { "主相机返回了意外的帧序号" }
                        shot = image to caps
                    }
                    checkNotNull(shot) { "主相机未返回调焦帧" }
                }
                withContext(Dispatchers.Default) { meter.measure(frame, caps) }
            }
        } finally {
            status = "自动调焦已结束 · 未保存照片"
            job = null
            busy = false
        }
    }

    fun start(context: Context, scope: CoroutineScope, previewOnly: Boolean) {
        if (busy) return
        val params = settings
        // 按下快门即锁定目录，等候调度或抖动后重新打开相机也沿用同一目标。
        val selection = runCatching { if (previewOnly) null else PhotoFolders.current(context) }
        failed = false
        busy = true
        previewing = previewOnly
        preview = null
        quality = null
        status = "正在打开主相机…"
        val run = if (previewOnly) null else CaptureRun(params.frames, (params.exposureUs / 1000).coerceAtLeast(1))
        captureRun = run
        job = scope.launch {
            var saved = 0
            try {
                val destination = selection.getOrThrow()
                val dither = if (previewOnly || params.frames == 1) null else
                    captureDither(context, params.frames) { status = it }
                withContext(Dispatchers.IO) {
                    destination?.checkWritable()
                    val analyzer = AstroImageAnalyzer()
                    var lastPreview = 0L
                    captureMainSequence(params, previewOnly, dither, run,
                        stream = { segment, started, received ->
                            capture(context, target, segment, previewOnly, started, received)
                        },
                        started = { next, caps, actual ->
                            withContext(Dispatchers.Main) {
                                capability = caps
                                settings = actual
                                detail = "${caps.modelName} · ${caps.sensorWidth} × ${caps.sensorHeight} · Bin 1"
                                status = if (previewOnly) "实时预览 · 不保存" else "正在曝光 $next / ${actual.frames}"
                            }
                        },
                    ) { index, frame, caps, actual ->
                        val now = android.os.SystemClock.elapsedRealtime()
                        val budget = PhoneThermals.current
                        // 高温下只跳过中间帧的显示和测星，实际拍摄逐张写入，最后一张始终可见。
                        val render = budget.allowPreview(lastPreview, now) || (!previewOnly && index == actual.frames)
                        if (previewOnly && !render) return@captureMainSequence
                        currentCoroutineContext().ensureActive()
                        val path = if (previewOnly) null else frame.saveFits(context, caps.modelName, actual, destination)
                        if (path != null) saved++
                        val bitmap = if (render) {
                            lastPreview = now
                            frame.previewBitmap()
                        } else null
                        // 不持有额外的原图队列。先完成 FITS，再测量同帧的中央区域。
                        val colorRaw = frame.bayer != null || (caps.isColor && caps.vendor == AstroVendor.QHY)
                        val measured = if (!render || budget.severe) null else withContext(Dispatchers.Default) {
                            try {
                                analyzer.measure(frame, colorRaw)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                android.util.Log.w("AstroMain", "主相机测星失败", e)
                                null
                            }
                        }
                        withContext(Dispatchers.Main) {
                            if (bitmap != null) {
                                preview = bitmap
                                quality = measured
                            }
                            val kind = frame.bayer ?: if (colorRaw) "RAW" else "灰度"
                            val depth = frame.format?.description ?: if (frame.wide) "16 位容器" else "8 位"
                            detail = "${frame.width} × ${frame.height} · $kind · $depth"
                            if (path != null) {
                                lastSaved = path
                                status = when {
                                    index == actual.frames -> "已保存 $saved 张"
                                    dither?.due(index) == true -> "已保存 $saved / ${actual.frames} 张 · 准备抖动"
                                    else -> "正在曝光 ${index + 1} / ${actual.frames}"
                                }
                            }
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                failed = true
                status = "主相机等待图像超时，已保存 $saved 张"
            } catch (e: CancellationException) {
                status = if (previewOnly) "预览已停止" else "已停止，保存 $saved 张"
                throw e
            } catch (e: Throwable) {
                failed = true
                val progress = if (previewOnly) "" else " · 已保存 $saved 张"
                status = "主相机失败 · ${e.message ?: e.javaClass.simpleName}$progress"
            } finally {
                captureRun = null
                previewing = false
                busy = false
                // 抖动后会重新打开驱动，每组实拍只按已成功保存的 FITS 统计一次。
                if (!previewOnly && saved > 0 && target is AstroDeviceCandidate) {
                    target.recordUsage(true, Stage.CAPTURED)
                }
            }
        }
    }
}

@Composable
internal fun AstroMainPanel(
    camera: MainAstroSession<*>, modifier: Modifier, start: (Boolean) -> Unit, reassign: () -> Unit, disconnect: () -> Unit,
) {
    val c = Beichen.colors
    val params = camera.settings
    val name = camera.name
    var edit by remember(camera) { mutableIntStateOf(-1) }
    var error by remember(camera) { mutableStateOf("") }
    val fields = listOf("曝光 (秒)", "增益", "张数")
    val values = listOf((params.exposureUs / 1e6).toString(), params.gain.toString(), params.frames.toString())
    if (edit >= 0) BeichenKeypadDialog(
        title = fields[edit], initialValue = values[edit], allowSign = false, allowDecimal = edit == 0,
        onDismiss = { edit = -1 },
        onConfirm = { text ->
            error = ""
            when (edit) {
                0 -> text.toDoubleOrNull()?.takeIf { it in 0.001..300.0 }?.let {
                    camera.settings = params.copy(exposureUs = (it * 1e6).toLong())
                } ?: run { error = "曝光范围 0.001–300 秒，以相机支持范围为准" }
                1 -> text.toIntOrNull()?.takeIf { it >= 0 }?.let {
                    camera.settings = params.copy(gain = it)
                } ?: run { error = "增益须为非负整数" }
                2 -> text.toIntOrNull()?.takeIf { it in 1..999 }?.let {
                    camera.settings = params.copy(frames = it)
                } ?: run { error = "请填写 1–999 张" }
            }
            edit = -1
        },
    )
    @Composable fun image(mod: Modifier) {
        Column(mod, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val bitmap = camera.preview
            Box(Modifier.fillMaxWidth().weight(1f).tourTarget("camera.focus")
                .clip(RoundedCornerShape(14.dp)).background(Color.Black),
                contentAlignment = Alignment.Center) {
                if (bitmap != null) Image(bitmap.asImageBitmap(), "主相机预览", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Text(if (camera.busy) "等待第一帧…" else "等待拍摄", color = c.textMuted, fontSize = 14.sp)
            }
            if (bitmap != null) MainImageReadout(camera.quality)
        }
    }
    @Composable fun controls(mod: Modifier) {
        Column(mod.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("主相机 · $name", Modifier.tourTarget("camera.connect"),
                fontWeight = FontWeight.SemiBold, color = c.textPrimary, fontSize = 15.sp)
            Text("仅手机 · ${camera.detail}", color = c.textSecondary, fontSize = 12.sp)
            Row(Modifier.tourTarget("camera.exposure"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fields.forEachIndexed { i, label ->
                    val field = Modifier.weight(1f)
                    Column(if (i == 2) field.tourTarget("camera.mode") else field,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(label, color = c.textSecondary, fontSize = 11.sp)
                        BeichenButton(values[i], { edit = i }, Modifier.fillMaxWidth(), enabled = !camera.busy,
                            fontSize = 14.sp, horizontalPadding = 2.dp)
                    }
                }
            }
            val caps = camera.capability
            val maxBits = caps?.sensorBitDepth?.takeIf { it > 0 }?.let { " · 标称 $it 位" }.orEmpty()
            Text("采集位深$maxBits", color = c.textSecondary, fontSize = 11.sp)
            Row(Modifier.tourTarget("camera.format"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DepthMode.entries.forEach { mode ->
                    BeichenButton(mode.label, { camera.settings = camera.settings.copy(depthMode = mode) },
                        Modifier.weight(1f),
                        if (mode == params.depthMode) BeichenButtonVariant.Primary else BeichenButtonVariant.Tonal,
                        enabled = !camera.busy && (mode != DepthMode.HIGH || caps?.supportsWide != false),
                        fontSize = 12.sp, horizontalPadding = 2.dp, height = 34.dp)
                }
            }
            val paused = camera.captureRun?.state?.collectAsState()?.value?.takeUnless { it.pause == CapturePause.RUNNING }
            val status = paused?.let { "${it.stageLabel} · ${it.countLabel}" } ?: camera.status
            Text(error.ifEmpty { status }, Modifier.tourTarget("camera.sequence"),
                color = if (error.isNotEmpty() || camera.failed) c.warn else c.ok, fontSize = 12.sp)
            if (camera.busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    camera.captureRun?.let { SequencePauseButton(it, Modifier.weight(1.3f)) }
                    BeichenButton("停止", camera::stop, Modifier.weight(1f), BeichenButtonVariant.Danger, height = 44.dp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BeichenButton("实时预览", { error = ""; start(true) },
                        Modifier.weight(1f).tourTarget("camera.preview"), height = 44.dp)
                    BeichenButton(if (params.frames == 1) "拍摄" else "连拍 ${params.frames} 张",
                        { error = ""; start(false) }, Modifier.weight(1.35f).tourTarget("camera.capture"), BeichenButtonVariant.Primary,
                        icon = Icons.Rounded.PhotoCamera, height = 44.dp)
                }
            }
            MotorFocusActions(enabled = !camera.busy || camera.previewing, autoEnabled = !camera.busy)
            if (params.frames > 1) CaptureDitherControl(enabled = !camera.busy, modifier = Modifier.fillMaxWidth())
            PhotoSlotButton(enabled = !camera.busy, modifier = Modifier.fillMaxWidth())
            if (camera.lastSaved.isNotEmpty()) Text(camera.lastSaved, color = c.textSecondary, fontSize = 11.sp)
            Row(Modifier.tourTarget("camera.device"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BeichenButton("重新选择用途", reassign, Modifier.weight(1f), BeichenButtonVariant.Ghost, enabled = !camera.busy)
                BeichenButton("断开主相机", disconnect, Modifier.weight(1f), BeichenButtonVariant.Ghost, enabled = !camera.busy)
            }
        }
    }
    BoxWithConstraints(modifier) {
        val panelWidth = minOf(340.dp, maxWidth * .48f)
        val panelHeight = maxHeight * .62f
        if (maxWidth > maxHeight) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            image(Modifier.weight(1f).fillMaxHeight())
            controls(Modifier.width(panelWidth).fillMaxHeight())
        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            image(Modifier.fillMaxWidth().weight(1f))
            controls(Modifier.fillMaxWidth().heightIn(max = panelHeight))
        }
    }
}

@Composable
private fun MainImageReadout(q: AstroImageQuality?) {
    val c = Beichen.colors
    if (q == null) {
        Text("本帧无法测星", color = c.warn, fontSize = 12.sp)
        return
    }
    val focus = if (q.meanHfrPx == null) "暂无可测星，请检查曝光和焦点" else buildString {
        append("可用 ${q.stars} 星  ·  平均 HFR %.2f px".format(q.meanHfrPx))
        q.sigmaHfrPx?.let { append("  ·  σ %.2f".format(it)) }
    }
    val sky = if (q.fullScale != null) "中值 %.0f ADU  ·  饱和 ${q.clipped} px".format(q.median)
        else "原始中值 %.0f  ·  饱和未知".format(q.median)
    Column {
        Text(focus, color = if (q.stars > 0) c.accent else c.warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("中央 ${q.width}×${q.height}  ·  $sky", color = c.textSecondary, fontSize = 11.sp)
    }
}
