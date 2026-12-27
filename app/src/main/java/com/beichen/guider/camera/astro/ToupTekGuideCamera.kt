package com.beichen.guider.camera.astro

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.StreamPhase
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * ToupTek（图谱及 RisingCam / Altair / Ogma / 欧尼等贴牌生态）导星相机驱动。
 * 通过 Android USB fd 直通官方 libtoupcam.so，回读采集格式，输出无行填充的 RAW 或灰度帧。
 */
class ToupTekGuideCamera(private val photo: AstroPhotoSink? = null, private val onNotice: (String) -> Unit = {}) : AstroGuideCamera {
    override val depth = DepthSession()

    companion object {
        private const val TAG = "ToupTekGuideCam"
    }

    override val vendor: AstroVendor = AstroVendor.TOUPTEK

    @Volatile
    private var handle: Long = 0L

    @Volatile
    private var caps: AstroCameraCapabilities? = null

    // 取帧、恢复和关机串行化。即使关闭时正在 WaitImage，也不会释放仍在使用的句柄。
    private val sdk = ReentrantLock(true)
    @Volatile private var captureThread: Thread? = null
    @Volatile private var failed = false
    @Volatile private var stream: ToupTekStream? = null
    @Volatile private var triggerStream: ToupTekTriggerStream? = null
    val recovering get() = stream?.recovering == true || triggerStream?.recovering == true

    @Volatile
    private var currentExposureUs: Long = 1_000_000L

    /** 本次会话是否走每像素两字节的宽帧 */
    @Volatile
    private var wideMode: Boolean = false

    val exposureMs get() = (currentExposureUs + 999L) / 1000L
    override val isOpen: Boolean get() = handle != 0L && !failed
    override val capabilities: AstroCameraCapabilities? get() = caps

    override fun open(
        appCtx: Context,
        device: UsbDevice,
        connection: UsbDeviceConnection?,
    ): Result<AstroCameraCapabilities> {
        close()
        if (!ToupcamGuideJni.isAvailable()) {
            return Result.failure(UnsupportedOperationException("ToupTek SDK 仅支持 64 位 (arm64-v8a) 设备"))
        }
        val fd = connection?.fileDescriptor ?: -1
        if (fd < 0) {
            return Result.failure(IllegalStateException("无法获取 ToupTek USB 文件描述符（请检查 USB 授权）"))
        }
        val h = ToupcamGuideJni.nativeOpen(fd, device.vendorId, device.productId)
        if (h == 0L) {
            return Result.failure(IllegalStateException("Toupcam_Open 失败（VID 0x%04X PID 0x%04X）".format(device.vendorId, device.productId)))
        }
        failed = false
        handle = h

        val rawName = runCatching { ToupcamGuideJni.nativeGetModelName(h) }.getOrNull().orEmpty()
        val prodName = runCatching { device.productName }.getOrNull().orEmpty()
        val modelName = rawName.ifBlank { prodName.ifBlank { "ToupTek Camera" } }
        val q = ToupcamGuideJni.nativeQueryCaps(h)
        val w = q.getOrElse(0) { 1280 }.coerceAtLeast(16)
        val ht = q.getOrElse(1) { 960 }.coerceAtLeast(16)
        val isColor = q.getOrElse(2) { 0 } != 0
        val pxNm = q.getOrElse(3) { 0 }
        val pxUm = if (pxNm > 100) pxNm / 1000.0 else (AstroVendorRegistry.guessPixelSizeUm(modelName) ?: 3.75)
        val minExp = q.getOrElse(4) { 1000 }.toLong().coerceAtLeast(100L)
        val maxExp = q.getOrElse(5) { 5_000_000 }.toLong().coerceAtLeast(minExp)
        val minGain = q.getOrElse(6) { 100 }.coerceAtLeast(0)
        val maxGain = q.getOrElse(7) { 1000 }.coerceAtLeast(minGain)
        val reportedBits = q.getOrNull(8)?.takeIf { it in 8..16 } ?: 0
        val supportsWide = q.getOrNull(9) == 1
        val c = AstroCameraCapabilities(
            vendor = AstroVendor.TOUPTEK,
            modelName = modelName,
            sensorWidth = w,
            sensorHeight = ht,
            pixelSizeUm = pxUm,
            isColor = isColor,
            minExposureUs = minExp,
            maxExposureUs = maxExp,
            minGain = minGain,
            maxGain = maxGain,
            supportedBins = listOf(1, 2),
            sensorBitDepth = reportedBits,
            supportsWide = supportsWide,
        )
        caps = c
        Log.i(TAG, "Opened $modelName ${w}x${ht} px=${pxUm}um color=$isColor maxBits=$reportedBits exp=[$minExp..$maxExp]us gain=[$minGain..$maxGain]")
        return Result.success(c)
    }

    override fun startCapture(
        exposureUs: Long,
        gain: Int,
        bin: Int,
        onFrame: (AstroFrameConverter.LumaResult) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        val h = handle
        val c = caps
        if (h == 0L || c == null) return false
        if (captureThread != null) return false

        val chosenBin = if (photo != null) 1 else AstroFrameConverter.chooseGuideBin(c.sensorWidth, c.sensorHeight, bin, c.supportedBins)
        if (!ToupcamGuideJni.nativeSetBinning(h, chosenBin)) {
            onNotice("ToupTek 设置合并 bin$chosenBin 失败，按当前硬件输出继续")
        }
        val pixelsPerFrame = c.sensorWidth.toLong() * c.sensorHeight / chosenBin / chosenBin
        val wantWide = depth.mode.requestWide(photo != null, c.supportsWide, pixelsPerFrame, exposureUs)
        var rawPattern = if (wantWide) ToupcamGuideJni.nativeRawPattern(h, true) else null
        if (rawPattern != null && photo == null) {
            val probe = toupFormat(true, true, ToupcamGuideJni.nativeDepthInfo(h), chosenBin)
            // Only use RAW for guiding if we can map its samples to the 16-bit scale.
            if (probe.bits == null || (probe.bits != 16 && probe.alignment == WordAlignment.UNKNOWN)) rawPattern = null
        }
        wideMode = rawPattern != null ||
            (!c.isColor && wantWide && ToupcamGuideJni.nativeSetBitDepth(h, 16))
        if (!wideMode && c.isColor && photo != null) {
            rawPattern = ToupcamGuideJni.nativeRawPattern(h, false)
            if (rawPattern == null) {
                onError("图谱相机未报告可用的 Bayer RAW 格式")
                return false
            }
        }
        if (!wideMode && rawPattern == null) ToupcamGuideJni.nativeSetBitDepth(h, 8)
        val photoBayer = rawPattern?.takeUnless { it == "YYYY" }

        fun readFormat(): AstroFormat? {
            val info = ToupcamGuideJni.nativeDepthInfo(h)
            val raw = rawPattern != null
            if (info[3] != (if (raw) 1 else 0)) return null
            if (wideMode && info[4] != 1 || !wideMode && info[4] > 0) return null
            return toupFormat(wideMode, raw, info, chosenBin)
        }
        val clampedExp = c.clampExposureUs(exposureUs)
        if (!ToupcamGuideJni.nativeSetExposureUs(h, clampedExp)) {
            failed = true
            onError("ToupTek 设置曝光失败")
            return false
        }
        currentExposureUs = clampedExp
        val clampedGain = c.clampGain(gain)
        if (!ToupcamGuideJni.nativeSetGain(h, clampedGain)) {
            if (photo != null) {
                onError("ToupTek 设置主相机增益失败")
                return false
            }
            onNotice("ToupTek 设置增益 $clampedGain 失败（相机范围 ${c.minGain}–${c.maxGain}）")
        }

        // 优先用「软件触发（单帧曝光）」取帧：连续视频模式在部分机型上会随机卡死（SDK 仍返回成功但不出帧），
        // 卡死后只能 Stop/Start 重启流，画面会冻结/闪黑几秒；触发模式曝光之间没有流在跑，实测基本不卡。
        // 相机不支持或 SDK 读回不是 1 时退回原来的连续视频模式。
        val useTrigger = runCatching { ToupcamGuideJni.nativeSetTriggerMode(h, true) }.getOrDefault(false)

        // 在触发模式切换之后读回管线参数，日志里的 trigger 才是实际生效值
        val pipeline = runCatching { ToupcamGuideJni.nativeGetPipelineInfo(h) }.getOrDefault("")
        if (pipeline.isNotBlank()) onNotice("ToupTek 输出管线：$pipeline")
        val format = readFormat() ?: run {
            onError("图谱输出格式回读不符，已停止采集")
            return false
        }
        val fallback = !wideMode && (wantWide || depth.mode == DepthMode.HIGH)
        depth.configure(if (fallback) format.copy(warning = "高位深不可用，已回退 8 位") else format)
        onNotice(
            "ToupTek 取帧方式：${if (useTrigger) "软件触发（单帧曝光）" else "连续视频"}；" +
                "位深 ${depth.current.description}；" +
                "曝光 ${clampedExp / 1000} ms，增益 $clampedGain（${c.minGain}–${c.maxGain}），合并 bin$chosenBin"
        )

        if (!ToupcamGuideJni.nativeStartPull(h)) {
            failed = true
            onError("ToupTek 启动拉流失败")
            return false
        }

        ConnectionDiagnostics.toupStream(photo != null, if (useTrigger) StreamPhase.START_TRIGGER else StreamPhase.START_VIDEO)
        val session = ToupTekStream(SystemClock::elapsedRealtime)
        stream = session
        val worker = Thread({
            val wide = wideMode
            val pixelCount = (c.sensorWidth * c.sensorHeight).coerceAtLeast(640 * 480)
            val pixels = try {
                ByteArray(if (wide) pixelCount * 2 else pixelCount)
            } catch (_: OutOfMemoryError) {
                onError("图谱采集缓冲区内存不足")
                return@Thread
            }
            val dims = IntArray(2)
            fun active() = captureThread === Thread.currentThread() && handle == h

            fun convertGuideFrame() = AstroFrameConverter.guideLuma(
                pixels, dims[0], dims[1], photoBayer != null, depth.current,
            )
            var recoveredFrame: AstroFrameConverter.LumaResult? = null
            var lastMean = -1.0
            var darkSkipArmed = false
            var firstFrameStatsLogged = false
            var frameCount = 0
            var baselineMean = -1.0
            var lastStatsLogFrame = 0
            fun acceptFrame(): Boolean {
                // 与上一个导星帧按相同位深、排列和合并方式比较，不能拿右对齐 RAW12 的
                // 高字节直接和归一化后的均值比较。通过的帧交给 publishFrame，避免重复转换。
                val candidate = if (photo == null && darkSkipArmed && lastMean > 8.0) convertGuideFrame() else null
                val skip = candidate != null && FrameBrightness.isDarkRestart(lastMean, candidate)
                recoveredFrame = candidate?.takeUnless { skip }
                ConnectionDiagnostics.toupStream(photo != null, if (skip) StreamPhase.DARK_REJECTED else StreamPhase.RECOVERED)
                darkSkipArmed = false
                return !skip
            }

            /** 连接后的第一帧记录亮度分布（0–255），方便现场判断「没星」是画面太暗还是检星门槛问题 */
            fun logFirstFrameStats(st: FrameBrightness.Stats, frame: AstroFrameConverter.LumaResult) {
                if (firstFrameStatsLogged) return
                firstFrameStatsLogged = true
                val range = frame.wide?.let { FrameBrightness.wideRange(it) }
                val detail = if (range == null) "" else " · 导星值 ${range.first}–${range.last}（0–65535）"
                onNotice(
                    "ToupTek 首帧亮度：中位 %d · 99%% %d · 最大 %d（0–255）".format(st.median, st.p99, st.max) + detail
                )
                ConnectionDiagnostics.toupBrightness(1, st, shift = false, range = range)
            }

            /**
             * 亮度突变诊断：均值相对基准变化 ≥25% 时写一条进 App 日志（方便现场反馈），
             * 平稳时每 30 帧只记 Logcat。配合 JNI 关闭自动黑电平后正常不应再出现突变；
             * 若仍出现，看中位/99% 是否同步下降即可区分是相机输出变暗还是显示拉伸变化。
             */
            fun logBrightness(st: FrameBrightness.Stats) {
                if (baselineMean < 0.0) {
                    baselineMean = st.mean
                    lastStatsLogFrame = frameCount
                    return
                }
                val shift = FrameBrightness.isNoticeableShift(baselineMean, st.mean)
                ConnectionDiagnostics.toupBrightness(frameCount, st, shift)
                if (shift) {
                    val prev = baselineMean
                    val pct = FrameBrightness.changePercent(prev, st.mean)
                    baselineMean = st.mean
                    lastStatsLogFrame = frameCount
                    onNotice(
                        "ToupTek 帧亮度突变：均值 %.1f → %.1f（%+d%%），中位 %d · 99%% %d · 最大 %d（第 %d 帧）"
                            .format(prev, st.mean, pct, st.median, st.p99, st.max, frameCount)
                    )
                } else if (frameCount - lastStatsLogFrame >= 30) {
                    baselineMean = st.mean
                    lastStatsLogFrame = frameCount
                    Log.i(
                        TAG,
                        "帧亮度：均值 %.1f · 中位 %d · 99%% %d · 最大 %d（第 %d 帧）"
                            .format(st.mean, st.median, st.p99, st.max, frameCount)
                    )
                }
            }

            fun publishFrame() {
                if (photo != null) {
                    if (!active()) return
                    if (dims[0] != c.sensorWidth || dims[1] != c.sensorHeight) {
                        onError("图谱相机未返回所选的 Bin 1 画幅")
                    } else {
                        photo.frame(pixels, dims[0], dims[1], wide, photoBayer)
                    }
                    return
                }
                depth.observe(pixels, dims[0] * dims[1])
                val frame = recoveredFrame ?: convertGuideFrame()
                recoveredFrame = null
                if (!active()) return
                frameCount++
                val st = FrameBrightness.measure(frame.luma, 0, frame.width * frame.height)
                lastMean = st.mean
                logFirstFrameStats(st, frame)
                logBrightness(st)
                onFrame(frame)
            }

            fun pullOnce(): Int = sdk.withLock {
                if (!active()) return@withLock 0
                if (wide) ToupcamGuideJni.nativeWaitGrey16(h, ToupTekStream.POLL_MS, pixels, dims)
                else ToupcamGuideJni.nativeWaitGrey8(h, ToupTekStream.POLL_MS, pixels, dims)
            }.also { code ->
                if (code < 0) ConnectionDiagnostics.toupStream(photo != null, StreamPhase.PULL_ERROR, code)
            }

            /** 重启采集流；fromTrigger=true 时先取消在途触发，wantTrigger 决定重启后是否仍是触发模式 */
            fun restartPull(wantTrigger: Boolean, fromTrigger: Boolean): Boolean = sdk.withLock {
                if (!active()) return@withLock false
                if (fromTrigger) ToupcamGuideJni.nativeCancelTrigger(h)
                ToupcamGuideJni.nativeStop(h)
                if (!active()) return@withLock false
                // 流重启后重新固定位深管线（与打开时一致）
                if (rawPattern != null) {
                    if (ToupcamGuideJni.nativeRawPattern(h, wide) != rawPattern) return@withLock false
                } else if (!ToupcamGuideJni.nativeSetBitDepth(h, if (wide) 16 else 8) && wide) {
                    return@withLock false
                }
                ToupcamGuideJni.nativeSetTriggerMode(h, wantTrigger)
                active() && readFormat() == format && ToupcamGuideJni.nativeStartPull(h)
            }.also { ok ->
                val phase = when {
                    !ok -> StreamPhase.RESTART_FAILED
                    wantTrigger -> StreamPhase.RESTART_TRIGGER
                    fromTrigger -> StreamPhase.FALLBACK_VIDEO
                    else -> StreamPhase.RESTART_VIDEO
                }
                ConnectionDiagnostics.toupStream(photo != null, phase)
            }

            fun runVideoStream(): String? = try {
                session.run(
                    active = ::active,
                    exposureMs = { exposureMs },
                    pull = ::pullOnce,
                    restart = {
                        darkSkipArmed = true
                        restartPull(wantTrigger = false, fromTrigger = false).also { if (!it) darkSkipArmed = false }
                    },
                    publish = ::publishFrame,
                    notice = { if (active()) onNotice(it) },
                    accept = ::acceptFrame,
                )
            } finally {
                stream = null
            }

            val failure: String? = try {
                var result: String? = null
                if (useTrigger) {
                    val ts = ToupTekTriggerStream(SystemClock::elapsedRealtime)
                    triggerStream = ts
                    try {
                        result = ts.run(
                            active = ::active,
                            exposureMs = { exposureMs },
                            trigger = { sdk.withLock { if (active()) ToupcamGuideJni.nativeTrigger(h) else false } },
                            cancelTrigger = { sdk.withLock { if (active()) ToupcamGuideJni.nativeCancelTrigger(h) } },
                            pull = ::pullOnce,
                            restartStream = {
                                darkSkipArmed = true
                                restartPull(wantTrigger = true, fromTrigger = true).also { if (!it) darkSkipArmed = false }
                            },
                            publish = ::publishFrame,
                            notice = { if (active()) onNotice(it) },
                            accept = ::acceptFrame,
                        )
                    } finally {
                        if (triggerStream === ts) triggerStream = null
                    }
                    if (result != null && active()) {
                        // 触发模式实在出不帧：退回连续视频模式，至少保证还能取图（兜底）
                        onNotice("ToupTek 触发取帧不可用（$result），回退连续取帧")
                        val ok = restartPull(wantTrigger = false, fromTrigger = true).also {
                            if (!it) darkSkipArmed = false
                        }
                        if (ok) {
                            darkSkipArmed = true
                            result = runVideoStream()
                        } else if (active()) {
                            result = "ToupTek 回退连续取帧失败，请检查 USB 连接和供电"
                        } else {
                            result = null
                        }
                    }
                } else {
                    result = runVideoStream()
                }
                result
            } catch (e: Exception) {
                "ToupTek 取帧异常：${e.message}"
            }
            if (failure != null && active()) {
                failed = true
                onError(failure)
            }
        }, "ToupTekGuideCapture")
        worker.isDaemon = true
        captureThread = worker
        worker.start()
        return true
    }

    override fun updateExposureUs(exposureUs: Long): Boolean = sdk.withLock {
        val clamped = caps?.clampExposureUs(exposureUs) ?: return false
        if (!isOpen || !ToupcamGuideJni.nativeSetExposureUs(handle, clamped)) return false
        currentExposureUs = clamped
        true
    }

    override fun updateGain(gain: Int): Boolean = sdk.withLock {
        val clamped = caps?.clampGain(gain) ?: return false
        isOpen && ToupcamGuideJni.nativeSetGain(handle, clamped)
    }

    override fun updateBin(bin: Int): Boolean = sdk.withLock {
        isOpen && ToupcamGuideJni.nativeSetBinning(handle, bin)
    }

    override fun close() {
        captureThread = null
        stream = null
        triggerStream = null
        sdk.withLock {
            val h = handle
            handle = 0L
            caps = null
            if (h != 0L) ToupcamGuideJni.nativeClose(h)
        }
    }
}
