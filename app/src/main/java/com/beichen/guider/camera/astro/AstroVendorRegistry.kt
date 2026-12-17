package com.beichen.guider.camera.astro

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice

/**
 * 主流天文导星相机厂商枚举。
 */
enum class AstroVendor(val displayName: String, val shortTag: String) {
    ZWO("ZWO 振旺", "ZWO"),
    PLAYER_ONE("Player One 玩家一号", "POA"),
    TOUPTEK("ToupTek 图谱", "ToupTek"),
    QHY("QHY5-II / 5L-II", "QHY"),
}

/**
 * 识别到的天文导星相机 USB 设备信息。
 */
data class AstroDeviceCandidate(
    val device: UsbDevice,
    val vendor: AstroVendor,
    val vid: Int,
    val pid: Int,
    val productName: String,
)

/**
 * 纯函数 USB VID/PID 分类器（便于单元测试覆盖）：
 * - 精准区分 ZWO / Player One / ToupTek / QHY 导星相机；
 * - 严格排除 ZWO AM5 赤道仪串口、ToupTek GS-AAF 电调焦、USB 串口芯片、UVC 与 PTP 单反，避免互相抢设备。
 */
object AstroVendorRegistry {

    const val VID_ZWO = 0x03C3
    const val VID_PLAYER_ONE = 0xA0A0
    const val VID_TOUPTEK = 0x0547
    const val VID_CYPRESS = 0x04B4
    const val VID_TOUPTEK_U3V = 0x2BA2

    // ZWO 非相机产品（赤道仪串口 / 滤镜轮 / 电调焦等）
    private val ZWO_NON_CAMERA_PIDS = setOf(
        0x4001, // AM5 / AM3 USB CDC 串口
        0x1F01, // EFW 滤镜轮
        0x1F10, // EAF 电调焦
    )

    // ToupTek 非相机配件
    private val TOUPTEK_NON_CAMERA_PIDS = setOf(
        0x16C4, // GS-AAF 电调焦
    )

    // 常见 USB 串口芯片 VID（绝不误判为天文相机）
    private val USB_SERIAL_VIDS = setOf(
        0x1A86, // CH340 / CH341
        0x10C4, // CP210x
        0x0403, // FTDI
        0x067B, // Prolific PL2303
        0x303A, // Espressif
        0x2341, // Arduino
    )

    /**
     * 按 VID/PID 及接口类别判定是否属于已支持的主流天文导星相机。
     * @param hasCdcOrHidOnly 若设备仅暴露 CDC 串口或 HID 接口（典型电调焦/滤镜轮/赤道仪），直接排除。
     */
    fun classifyVendor(
        vid: Int,
        pid: Int,
        deviceClass: Int = 0,
        interfaceClasses: List<Int> = emptyList(),
        productName: String? = null,
    ): AstroVendor? {
        if (vid in USB_SERIAL_VIDS) return null

        // 标准单反 PTP 静态图像接口绝不归类为导星相机
        if (deviceClass == UsbConstants.USB_CLASS_STILL_IMAGE ||
            interfaceClasses.any { it == UsbConstants.USB_CLASS_STILL_IMAGE }
        ) {
            return null
        }

        // 若全部接口都是 CDC 串口 / HID / 存储 / 音频，则不是相机
        if (interfaceClasses.isNotEmpty()) {
            val nonCameraOnly = interfaceClasses.all { cls ->
                cls == UsbConstants.USB_CLASS_COMM ||
                    cls == UsbConstants.USB_CLASS_CDC_DATA ||
                    cls == UsbConstants.USB_CLASS_HID ||
                    cls == UsbConstants.USB_CLASS_MASS_STORAGE ||
                    cls == UsbConstants.USB_CLASS_AUDIO
            }
            if (nonCameraOnly) return null
        }

        val lowerName = (productName ?: "").lowercase()
        // 明确带有电调焦 / 滤镜轮 / 赤道仪关键词的配件排除
        if ("eaf" in lowerName || "efw" in lowerName || "focuser" in lowerName ||
            "filter wheel" in lowerName || "aaf" in lowerName
        ) {
            return null
        }

        return when (vid) {
            Qhy5Protocol.VID -> if (
                (pid == Qhy5Protocol.BOOT || pid == Qhy5Protocol.READY) &&
                deviceClass !in listOf(UsbConstants.USB_CLASS_VIDEO, UsbConstants.USB_CLASS_HID,
                    UsbConstants.USB_CLASS_COMM, UsbConstants.USB_CLASS_MASS_STORAGE) &&
                UsbConstants.USB_CLASS_VIDEO !in interfaceClasses &&
                "polemaster" !in lowerName
            ) AstroVendor.QHY else null
            VID_ZWO -> if (pid in ZWO_NON_CAMERA_PIDS) null else AstroVendor.ZWO
            VID_PLAYER_ONE -> AstroVendor.PLAYER_ONE
            VID_TOUPTEK -> if (pid in TOUPTEK_NON_CAMERA_PIDS) null else AstroVendor.TOUPTEK
            VID_TOUPTEK_U3V -> AstroVendor.TOUPTEK
            VID_CYPRESS -> {
                // Cypress 通用芯片可能被部分图谱导星相机使用，也可能是其它实验板；排除标准 UVC 视频类后按图谱候选处理
                val isUvc = deviceClass == UsbConstants.USB_CLASS_VIDEO ||
                    interfaceClasses.any { it == UsbConstants.USB_CLASS_VIDEO }
                if (isUvc) null else AstroVendor.TOUPTEK
            }
            else -> null
        }
    }

    fun classifyDevice(device: UsbDevice): AstroVendor? {
        val classes = (0 until device.interfaceCount).mapNotNull { idx ->
            runCatching { device.getInterface(idx).interfaceClass }.getOrNull()
        }
        val prod = runCatching { device.productName }.getOrNull()
        return classifyVendor(device.vendorId, device.productId, device.deviceClass, classes, prod)
    }

    fun isSupportedAstroCamera(device: UsbDevice): Boolean = classifyDevice(device) != null

    /**
     * 常见导星相机像元尺寸参考（µm），当 SDK 未返回像元尺寸时作温和兜底。
     */
    fun guessPixelSizeUm(modelName: String?): Double? {
        val s = (modelName ?: "").uppercase()
        return when {
            "120" in s -> 3.75
            "220" in s -> 4.0
            "290" in s -> 2.9
            "462" in s -> 2.9
            "585" in s -> 2.9
            "678" in s -> 2.0
            "178" in s -> 2.4
            "174" in s -> 5.86
            "CERES" in s || "SEDNA" in s -> 3.75
            "MARS" in s || "NEPTUNE" in s || "URANUS" in s -> 2.9
            "XENA" in s -> 3.75
            else -> null
        }
    }
}
