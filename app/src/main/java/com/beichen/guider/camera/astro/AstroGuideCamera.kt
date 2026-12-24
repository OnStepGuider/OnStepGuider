package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection

/**
 * 统一天文导星相机能力与当前参数快照。
 */
data class AstroCameraCapabilities(
    val vendor: AstroVendor,
    val modelName: String,
    val sensorWidth: Int,
    val sensorHeight: Int,
    val pixelSizeUm: Double,
    val isColor: Boolean,
    val minExposureUs: Long,
    val maxExposureUs: Long,
    val minGain: Int,
    val maxGain: Int,
    val supportedBins: List<Int> = listOf(1, 2),
    /** 相机/SDK 报告的原始位深（8/10/12/14/16）；未知按 8 */
    val sensorBitDepth: Int = 8,
    /** 是否支持 12bit/16bit 宽帧采集（ToupTek 单色相机等） */
    val supports12Bit: Boolean = false,
) {
    fun clampExposureUs(wantedUs: Long): Long =
        wantedUs.coerceIn(minExposureUs.coerceAtLeast(1L), maxExposureUs.coerceAtLeast(minExposureUs.coerceAtLeast(1L)))

    fun clampGain(wantedGain: Int): Int =
        wantedGain.coerceIn(minGain, maxGain.coerceAtLeast(minGain))
}

/**
 * 统一天文导星相机驱动接口：
 * 屏蔽 不同厂商的 USB 协议与 SDK 差异，统一输出 8-bit 灰度亮度帧直推 FrameHub。
 */
interface AstroGuideCamera {
    val vendor: AstroVendor
    val isOpen: Boolean
    val capabilities: AstroCameraCapabilities?

    /**
     * 打开并初始化相机。
     * @param appCtx Application Context（供 ZWO/PlayerOne SDK 枚举绑定使用）
     * @param device 已获 Android USB 授权的 UsbDevice
     * @param connection 由控制器持有生命周期的 UsbDeviceConnection（部分 SDK 如 ToupTek 直接使用其 fd）
     */
    fun open(
        appCtx: Context,
        device: UsbDevice,
        connection: UsbDeviceConnection?,
    ): Result<AstroCameraCapabilities>

    /** 启动连续导星采集线程，通过 [onFrame] 输出 8-bit 亮度帧（width * height 字节） */
    fun startCapture(
        exposureUs: Long,
        gain: Int,
        bin: Int,
        onFrame: (luma: ByteArray, width: Int, height: Int, lsbScale: Double, wide: ShortArray?, wideBits: Int) -> Unit,
        onError: (String) -> Unit,
    ): Boolean

    /** 在线更新真实曝光时长（微秒），不中断导星会话 */
    fun updateExposureUs(exposureUs: Long): Boolean

    /** 在线更新硬件增益 */
    fun updateGain(gain: Int): Boolean

    /** 更新 Binning（范围由 supportedBins 指定） */
    fun updateBin(bin: Int): Boolean

    /**
     * 硬停采（PHD2 脉冲时序：停采 → 脉冲 → 重启采集 → 丢旧帧）：
     * 停止采集并让当前采集线程失效，确认停采后返回 true，调用方必须在脉冲结束后调用 [startCaptureAfterPulse]。
     * 返回 false = 本驱动不支持或停流失败，此时必须保证采集仍在/已恢复运行（上层退回软件闸门兜底）。
     */
    fun stopCaptureHard(): Boolean = false

    /**
     * 重启采集（仅在 [stopCaptureHard] 返回 true 后调用）。
     * 重启后必须丢弃重启前就已曝光/缓冲的旧帧，返回 true 表示已重新开始出帧。
     */
    fun startCaptureAfterPulse(): Boolean = false

    /** 停止采集并释放相机句柄 */
    fun close()
}
