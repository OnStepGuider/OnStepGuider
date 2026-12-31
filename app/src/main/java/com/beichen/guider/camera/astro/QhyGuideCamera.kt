package com.beichen.guider.camera.astro

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import kotlin.concurrent.thread

private fun UsbDeviceConnection.qhyProtocol() = Qhy5Protocol { type, request, value, index, bytes ->
    controlTransfer(type, request, value, index, bytes, bytes.size, 500)
}

/** 必须先释放启动设备，等待系统以 0921 重新枚举并再次授权。 */
internal fun loadQhyFirmware(context: Context, device: UsbDevice) {
    require(AstroVendorRegistry.classifyDevice(device) == AstroVendor.QHY && device.productId == Qhy5Protocol.BOOT)
    val image = context.assets.open(Qhy5Protocol.FIRMWARE).use { it.readBytes() }
    val manager = context.getSystemService(UsbManager::class.java)
    val attached = manager.deviceList[device.deviceName]
    check(attached != null && attached.vendorId == Qhy5Protocol.VID &&
        attached.productId == Qhy5Protocol.BOOT && AstroVendorRegistry.classifyDevice(attached) == AstroVendor.QHY
    ) { "QHY 启动设备已拔出或已重新枚举" }
    val connection = checkNotNull(manager.openDevice(attached)) { "无法打开 QHY 启动设备，请重新授权" }
    try {
        connection.qhyProtocol().boot(device.vendorId, device.productId, image)
    } finally {
        connection.close()
    }
}

internal class QhyGuideCamera(private val photo: AstroPhotoSink? = null) : AstroGuideCamera {
    override val depth = DepthSession()
    override val vendor = AstroVendor.QHY
    @Volatile override var capabilities: AstroCameraCapabilities? = null
        private set
    override val isOpen get() = capabilities != null

    private lateinit var usb: UsbDeviceConnection
    private lateinit var protocol: Qhy5Protocol
    private lateinit var sensor: QhySensor
    private lateinit var input: UsbEndpoint
    private var claimed: UsbInterface? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var exposure = 0L
    @Volatile private var gainLevel = 0
    @Volatile private var binning = 1

    override fun open(appCtx: Context, device: UsbDevice, connection: UsbDeviceConnection?) = runCatching {
        require(AstroVendorRegistry.classifyDevice(device) == vendor && device.productId == Qhy5Protocol.READY) {
            "仅支持已初始化的 QHY5-II / QHY5L-II"
        }
        usb = checkNotNull(connection)
        val (iface, ep) = (0 until device.interfaceCount).firstNotNullOfOrNull { n ->
            val intf = device.getInterface(n)
            (0 until intf.endpointCount).map { intf.getEndpoint(it) }.firstOrNull {
                it.address == 0x82 && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK
            }?.let { intf to it }
        } ?: error("未找到 QHY 图像端点 0x82")
        check(usb.claimInterface(iface, false)) { "QHY 接口被占用，请关闭其他相机应用" }
        claimed = iface
        input = ep
        protocol = usb.qhyProtocol()
        sensor = protocol.identify()
        protocol.initialize(sensor) { path -> appCtx.assets.open(path).use { it.readBytes() } }
        sensor.caps().also { capabilities = it }
    }.onFailure { close() }

    override fun startCapture(
        exposureUs: Long, gain: Int, bin: Int,
        onFrame: (AstroFrameConverter.LumaResult) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        val caps = capabilities ?: return false
        if (running) return false
        exposure = caps.clampExposureUs(exposureUs)
        gainLevel = caps.clampGain(gain)
        binning = if (bin in caps.supportedBins) bin else 1
        running = true
        worker = thread(name = "QHY5-Capture", isDaemon = true) {
            try {
                capture(caps, onFrame)
            } catch (e: Exception) {
                if (running) {
                    running = false
                    capabilities = null
                    onError("${sensor.model} 取帧失败：${e.message}")
                }
            } finally {
                runCatching { protocol.stop() }
                claimed?.let { runCatching { usb.releaseInterface(it) } }
                claimed = null
            }
        }
        return true
    }

    private fun capture(caps: AstroCameraCapabilities, onFrame: (AstroFrameConverter.LumaResult) -> Unit) {
        val w = caps.sensorWidth
        val h = caps.sensorHeight
        val frames = QhyFrames(w * h)
        val packet = ByteArray(16 * 1024)
        var appliedExp = -1L
        var appliedGain = -1
        var lastFrame = 0L
        var discard = false
        while (running) {
            val exp = exposure
            val gain = gainLevel
            if (exp != appliedExp || gain != appliedGain) {
                discard = appliedExp > 0
                protocol.configure(sensor, exp, gain)
                if (!running) break
                if (appliedExp < 0) protocol.start()
                appliedExp = exp
                appliedGain = gain
                frames.reset()
                lastFrame = SystemClock.elapsedRealtime()
            }
            // 短超时仅供检查停止信号。整帧超时按真实曝光计算，长曝光时允许多次空读。
            val count = usb.bulkTransfer(input, packet, packet.size, 250)
            if (!running) break
            if (count > 0) {
                frames.accept(packet, count) { raw ->
                    lastFrame = SystemClock.elapsedRealtime()
                    if (discard) {
                        discard = false
                    } else if (running && exp == exposure && gain == gainLevel) {
                        if (photo != null) {
                            photo.frame(raw, w, h, false, null)
                            return@accept
                        }
                        val frame = qhyLuma(raw, w, h, caps.isColor, binning)
                        if (running) onFrame(frame)
                    }
                }
            } else {
                Thread.sleep(5)
            }
            check(SystemClock.elapsedRealtime() - lastFrame < exp / 1000 * 2 + 5000) {
                ConnectionDiagnostics.qhyTimeout(photo != null, count)
                "超时未收到完整图像，请检查 OTG 线和供电，重新连接相机"
            }
        }
    }

    override fun updateExposureUs(exposureUs: Long): Boolean {
        exposure = capabilities?.clampExposureUs(exposureUs) ?: return false
        return true
    }

    override fun updateGain(gain: Int): Boolean {
        gainLevel = capabilities?.clampGain(gain) ?: return false
        return true
    }

    override fun updateBin(bin: Int): Boolean {
        if (capabilities?.supportedBins?.contains(bin) != true) return false
        binning = bin
        return true
    }

    override fun close() {
        running = false
        capabilities = null
        val t = worker
        if (t == null) {
            claimed?.let { runCatching { usb.releaseInterface(it) } }
            claimed = null
        } else if (t !== Thread.currentThread()) {
            t.join(900)
        }
    }
}
