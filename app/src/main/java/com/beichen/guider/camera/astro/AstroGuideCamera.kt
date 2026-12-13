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
) {
    fun clampExposureUs(wantedUs: Long): Long =
        wantedUs.coerceIn(minExposureUs.coerceAtLeast(1L), maxExposureUs.coerceAtLeast(minExposureUs.coerceAtLeast(1L)))

    fun clampGain(wantedGain: Int): Int =
        wantedGain.coerceIn(minGain, maxGain.coerceAtLeast(minGain))
}

/**
 * 统一天文导星相机驱动接口：
 * 屏蔽 ZWO ASI / Player One / ToupTek 三家 SDK 差异，统一输出 8-bit 灰度亮度帧直推 FrameHub。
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
        onFrame: (luma: ByteArray, width: Int, height: Int, lsbScale: Double) -> Unit,
        onError: (String) -> Unit,
    ): Boolean

    /** 在线更新真实曝光时长（微秒），不中断导星会话 */
    fun updateExposureUs(exposureUs: Long): Boolean

    /** 在线更新硬件增益 */
    fun updateGain(gain: Int): Boolean

    /** 更新 Binning（1 或 2） */
    fun updateBin(bin: Int): Boolean

    /** 停止采集并释放相机句柄 */
    fun close()
}
