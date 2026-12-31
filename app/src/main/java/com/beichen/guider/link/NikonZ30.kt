package com.beichen.guider.link

import android.hardware.usb.UsbConstants
import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.DeviceInfo
import com.beichen.guider.link.PtpCameraLink.Response

/** Nikon DSC Z 30. USB 身份用于发现，拍摄能力仍以机身返回的操作列表为准。 */
internal object NikonZ30 {
    const val NAME = "尼康 Z30"
    const val USB_HINT = "请在机身「设定菜单 → USB」选择 MTP/PTP，重新插拔数据线"

    fun matches(vid: Int, pid: Int) = vid == Ptp.VID_NIKON && pid == 0x0452

    /** 仅比较同一接口上同时拥有 bulk IN、OUT 的候选，绝不向存储、串口或视频接口发 PTP。 */
    fun interfaceRank(cls: Int, sub: Int, protocol: Int, interruptIn: Boolean): Int = when {
        cls == UsbConstants.USB_CLASS_STILL_IMAGE ->
            (if (sub == 1 && protocol == 1) 6 else 4) + (if (interruptIn) 1 else 0)
        cls == UsbConstants.USB_CLASS_VENDOR_SPEC -> if (interruptIn) 3 else 1
        cls == 0 && interruptIn -> 2
        else -> 0
    }

    // 0x201E 有的机身不附会话号。不主动关闭重开，随后必须通过 GetDeviceInfo 核对。
    fun sessionId(response: Response, requested: Int): Int = when (response.code) {
        Ptp.RC_OK -> requested
        Ptp.RC_SESSION_ALREADY_OPEN -> response.param(0).takeIf { it != 0 } ?: requested
        else -> 0
    }

    /** 刚上电时只对明确的忙碌状态短暂重试。断线、拒绝访问或无效数据不继续发厂商命令。 */
    fun identify(read: () -> Response, pause: () -> Unit): DeviceInfo? {
        repeat(3) { attempt ->
            val r = read()
            if (r.ok) {
                val info = DeviceInfo.parse(r.data ?: return null)
                if (info.operations.none { it in Ptp.OC_GET_DEVICE_INFO..Ptp.OC_CLOSE_SESSION } ||
                    info.isSony || info.isCanon || info.isFuji) return null
                return info.copy(
                    manufacturer = info.manufacturer.ifBlank { "Nikon" },
                    model = info.model.ifBlank { "Z 30" },
                )
            }
            if (r.code != Ptp.RC_DEVICE_BUSY && r.code != Ptp.RC_NIKON_NOT_READY) return null
            if (attempt < 2) pause()
        }
        return null
    }
}
