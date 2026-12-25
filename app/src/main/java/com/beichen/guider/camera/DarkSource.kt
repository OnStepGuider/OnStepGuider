package com.beichen.guider.camera

import android.hardware.usb.UsbDevice
import java.util.UUID

/** 设备路径和 Android deviceId 在拔插后都可能被另一台相机复用。 */
internal object DarkSource {
    fun usb(device: UsbDevice, mode: String): String = usb(
        device.vendorId, device.productId, mode, runCatching { device.serialNumber }.getOrNull()
    )

    fun usb(vendor: Int, product: Int, mode: String, serial: String?): String {
        val id = serial?.trim().orEmpty()
        if (id.isEmpty() || id.all { it == '0' }) return temporary()
        return stable("$vendor:$product:$mode:$id")
    }

    fun stable(identity: String) = UUID.nameUUIDFromBytes(identity.toByteArray()).toString()
    fun temporary() = "session-${UUID.randomUUID()}"
    fun temporary(source: String) = source.startsWith("session-")
}
