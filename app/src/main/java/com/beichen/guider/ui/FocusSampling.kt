package com.beichen.guider.ui

import android.hardware.usb.UsbManager
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.AstroCameraCapabilities
import com.beichen.guider.camera.astro.AstroFormat
import com.beichen.guider.camera.astro.AstroFrameConverter
import com.beichen.guider.camera.astro.AstroImageAnalyzer
import com.beichen.guider.camera.astro.AstroPhoto
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.focus.FocusSubject
import com.beichen.guider.focus.ObjectSharpness
import com.beichen.guider.guide.StarDetector
import com.beichen.guider.guide.StarSaturation
import com.beichen.guider.polar.PolarCaptureFailure
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal data class FocusReading(val value: Double, val stars: Int, val subject: FocusSubject = FocusSubject.STARS)

/** 只复制中央原图。拜耳对齐到完整 2×2 单元，避免把滤色阵列当作物体的纹理。 */
internal fun AstroPhoto.focusLuma(color: Boolean): AstroFrameConverter.LumaResult {
    val step = if (color || bayer != null) 2 else 1
    val w = minOf(width / step, 384) * step
    val h = minOf(height / step, 384) * step
    require(minOf(w, h) >= 4) { "主相机画幅太小，无法测量清晰度" }
    val x0 = (width - w) / (2 * step) * step
    val y0 = (height - h) / (2 * step) * step
    val stride = if (wide) 2 else 1
    val crop = ByteArray(w * h * stride)
    for (y in 0 until h) {
        val start = ((y + y0) * width + x0) * stride
        bytes.copyInto(crop, y * w * stride, start, start + w * stride)
    }
    val depth = format?.takeIf { it.wide == wide && it.warning == null }
        ?: AstroFormat(if (wide) "RAW16" else "RAW8", wide)
    return AstroFrameConverter.guideLuma(crop, w, h, step == 2, depth)
}

internal fun FrameHub.Frame.objectLuma(uvc: Boolean): ByteArray {
    // D5100 的 wide 已合并完整 4×4 原始像素并线性归一化。data 为逐帧拉伸的解算图。
    wide?.let { words -> return ByteArray(words.size) { ((words[it].toInt() and 65535) ushr 8).toByte() } }
    if (!uvc) return data
    // libuvc 的 NV21 使用 16–235 的亮度范围。
    return ByteArray(data.size) {
        val y = (data[it].toInt() and 255).coerceIn(16, 235)
        (((y - 16) * 255 + 109) / 219).toByte()
    }
}

/** 每趟独立使用一个检测器。对比像素而非回调时间，拒绝缓存重放和循环播放。 */
internal class FocusMeter(private val subject: FocusSubject = FocusSubject.STARS) {
    private val seen = mutableSetOf<List<Byte>>()
    private val detector by lazy { StarDetector().apply { minHfd = 0.9 } }
    private val astroAnalyzer by lazy { AstroImageAnalyzer() }

    private fun checkNew(pixels: ByteArray) {
        check(seen.add(MessageDigest.getInstance("SHA-256").digest(pixels).toList())) {
            "主相机重复返回旧画面，请检查取图是否正常"
        }
    }

    fun reading(hfr: Double?, stars: Int): FocusReading {
        check(stars >= 3 && hfr != null && hfr.isFinite() && hfr > 0) {
            "仅测到 ${stars} 颗可用星，至少需要 3 颗。请检查中心星场、曝光和粗调焦点"
        }
        return FocusReading(hfr, stars)
    }

    private fun objectReading(luma: ByteArray, width: Int, height: Int): FocusReading =
        FocusReading(ObjectSharpness.measure(luma, width, height), 0, FocusSubject.OBJECT)

    fun measure(photo: AstroPhoto, caps: AstroCameraCapabilities): FocusReading {
        checkNew(photo.bytes)
        val color = photo.bayer != null || (caps.isColor && caps.vendor == AstroVendor.QHY)
        if (subject == FocusSubject.OBJECT) {
            val raw = caps.isColor && photo.format?.output?.startsWith("RAW") == true
            val image = photo.focusLuma(color || raw)
            return objectReading(image.luma, image.width, image.height)
        }
        val quality = astroAnalyzer.measure(photo, color)
        return reading(quality.meanHfrPx, quality.stars)
    }

    fun measure(frame: FrameHub.Frame, uvc: Boolean = false): FocusReading {
        if (subject == FocusSubject.OBJECT) {
            val luma = frame.objectLuma(uvc)
            checkNew(luma)
            return objectReading(luma, frame.width, frame.height)
        }
        checkNew(frame.data)
        // NV21 的电视范围白点为 235，不能把削平的亮星误当成清晰星。
        detector.saturation = StarSaturation(limitPercent = if (uvc) 92 else 0)
        val usable = detector.detect(frame, maxStars = 160).filterNot { it.saturated || it.clippedCore }
        return reading(usable.map { it.hfd }.average() * frame.pixelScaleFactor / 2, usable.size)
    }
}

/** 在主线程绑定一次主相机。断开或换机即停止，绝不订阅导星画面。 */
internal class FocusSampler(
    private val host: MainActivity,
    private val subject: FocusSubject = FocusSubject.STARS,
    private val exposureMs: Int = 1000,
) {
    private val astro = host.mainAstro
    private val uvc = host.mainUvc
    private val stream = uvc?.state?.value?.stream
    private val dslr = Core.polarDslr.value
    val label = astro?.name ?: uvc?.name ?: dslr?.model ?: "未连接主相机"

    private fun checkSession() {
        check(host.mainAstro === astro && host.mainUvc === uvc && Core.polarDslr.value === dslr &&
            dslr?.connected != false) { "主相机已断开或更换，请重新开始调焦" }
    }

    fun checkReady() {
        checkSession()
        check(listOfNotNull(astro, uvc, dslr).size == 1) { "请先在主相机页连接一台主相机" }
        if (astro != null) {
            check(!astro.busy) { "请先停止天文主相机预览或拍摄" }
            val device = astro.target.device
            val usb = host.getSystemService(UsbManager::class.java)
            check(usb != null && usb.deviceList[device.deviceName]?.deviceId == device.deviceId &&
                usb.hasPermission(device)) { "天文主相机已拔出或未授权" }
        }
        if (uvc != null) check(uvc.focusReady(stream)) { "请在主相机页等待 UVC 出图并结束拍照或录像" }
        if (dslr != null) {
            check(exposureMs > 0) { "单反曝光时间必须大于零" }
            dslr.checkFocusReady()
        }
    }

    suspend fun <T> use(block: suspend (suspend () -> FocusReading) -> T): T {
        checkReady()
        val timeoutMs = astro?.let { it.settings.exposureUs / 500 + 30_000 }
            ?: if (dslr != null) 60_000L + exposureMs else 60_000L
        suspend fun scan(sample: suspend () -> FocusReading): T {
            var open = true
            var reading = false
            try {
                return block {
                    check(open && !reading) { "调焦取图已结束或正在读取上一帧" }
                    currentCoroutineContext().ensureActive()
                    checkSession()
                    reading = true
                    try {
                        val value = withTimeout(timeoutMs) { sample() }
                        checkSession()
                        check(uvc == null || uvc.focusReady(stream, true)) { "UVC 视频流已中断或变更" }
                        value
                    } catch (e: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        error("等待主相机调焦帧超时")
                    } catch (e: PolarCaptureFailure) {
                        error(e.message ?: "单反调焦取图失败")
                    } finally {
                        reading = false
                    }
                }
            } finally {
                open = false
            }
        }
        val meter = FocusMeter(subject)
        if (astro != null) return astro.withFocus(host.applicationContext, meter, ::scan)
        if (uvc != null && stream != null) return uvc.withFocus(stream) {
            scan {
                val frame = uvc.focusFrame(stream)
                withContext(Dispatchers.Default) { meter.measure(frame, uvc = true) }
            }
        }
        checkNotNull(dslr) { "主相机未就绪" }
        return dslr.withFocus {
            scan {
                val frame = dslr.sample(host.contentResolver, exposureMs, null, focus = true) {}
                withContext(Dispatchers.Default) { meter.measure(frame) }
            }
        }
    }
}
