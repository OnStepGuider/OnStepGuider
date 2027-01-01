package com.beichen.guider.link

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlin.concurrent.thread

/**
 * USB 链路：手机 OTG 直连赤道仪的串口（ESP32 原生 USB / CH340 / CP210x / FTDI / CDC-ACM）。
 *
 * 注意：OnStep 的 USB 口就是一路串口命令通道，固件里 SERIAL_A 的默认波特率是
 * 9600（见 Config.h:23），实际以你固件里配的为准，界面上可切换。
 */
class UsbSerialLink(
    private val context: Context,
    private val baudRate: Int,
    private val wantedVendorId: Int = -1,
    private val wantedProductId: Int = -1,
    private val wantedDeviceId: Int? = null,
) : OnStepLink {

    override val displayName: String get() = "USB 串口 @$baudRate"

    override var callback: OnStepLink.Callback? = null

    private var port: UsbSerialPort? = null
    private var reader: Thread? = null

    @Volatile
    private var running = false

    /** 列出当前挂着的串口设备，给连接页做选择列表 */
    companion object {
        fun listDevices(context: Context): List<UsbDevice> {
            val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            return UsbSerialProber.getDefaultProber()
                .findAllDrivers(manager)
                .map { it.device }
        }

        fun hasPermission(context: Context, device: UsbDevice): Boolean {
            val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            return manager.hasPermission(device)
        }
    }

    override fun open() = ConnectionDiagnostics.opening(this) {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
        val driver = drivers.firstOrNull { d ->
            (wantedDeviceId == null || d.device.deviceId == wantedDeviceId) &&
                (wantedVendorId < 0 || d.device.vendorId == wantedVendorId && d.device.productId == wantedProductId)
        } ?: throw IllegalIOException("没有找到可用的 USB 串口设备（检查 OTG 线与驱动芯片）")

        if (!manager.hasPermission(driver.device)) {
            throw IllegalIOException("USB 权限未授予，请回到连接页重新授权")
        }

        val connection = manager.openDevice(driver.device)
            ?: throw IllegalIOException("打开 USB 设备失败，可能被系统或其他 App 占用")

        val p = driver.ports.firstOrNull()
            ?: throw IllegalIOException("该 USB 设备没有可用的串口")

        p.open(connection)
        p.setParameters(baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        port = p
        running = true
        callback?.onState(true, "USB 已连接")

        reader = thread(name = "usb-reader", isDaemon = true) {
            val buf = ByteArray(512)
            try {
                while (running) {
                    val n = p.read(buf, 500)
                    if (n > 0) callback?.onData(buf.copyOf(n))
                }
            } catch (e: Exception) {
                if (running) callback?.onState(false, "USB 读取中断：${e.message}")
            } finally {
                running = false
            }
        }
    }

    override fun write(data: ByteArray) {
        try {
            port?.write(data, 800)
        } catch (e: Exception) {
            callback?.onState(false, "USB 写入失败：${e.message}")
        }
    }

    override fun close() {
        running = false
        try {
            port?.close()
        } catch (_: Exception) {
        }
        port = null
        callback?.onState(false, null)
    }

    class IllegalIOException(message: String) : Exception(message)
}
