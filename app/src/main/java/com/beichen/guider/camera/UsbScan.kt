package com.beichen.guider.camera

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.beichen.guider.camera.astro.AstroVendor
import com.beichen.guider.camera.astro.AstroVendorRegistry
import com.beichen.guider.link.NikonZ30
import com.beichen.guider.link.PtpCameraLink

/** 标识本次插入的设备，包含总线地址以区分同一 Hub 上型号相同的两台相机。 */
internal data class UsbPermissionTarget(val id: Int, val vid: Int, val pid: Int) {
    constructor(dev: UsbDevice) : this(dev.deviceId, dev.vendorId, dev.productId)

    fun fill(intent: Intent): Intent = intent.putExtra("usbId", id)
        .putExtra("usbVid", vid).putExtra("usbPid", pid)

    companion object {
        fun read(intent: Intent) = UsbPermissionTarget(intent.getIntExtra("usbId", -1),
            intent.getIntExtra("usbVid", -1), intent.getIntExtra("usbPid", -1))
    }
}

/**
 * OTG 相机扫描与自检。
 *
 * 预览直接使用 libuvc，旧版 AUSBC 的设备判定只保留作诊断对照。
 * 这里把真实设备和接口一并列出来，便于定位：
 *   1. 设备根本没枚举到  → OTG/线/供电问题
 *   2. 枚举到但不满足上面两条 → 本机预览跳过的原因，可据此加白名单/改判定
 *   3. 满足条件但没画面 → 授权、被占用、分辨率/格式不支持
 */
object UsbScan {

    const val ACTION_USB_PERMISSION = "com.beichen.guider.USB_PERMISSION"

    private const val CLASS_VIDEO = UsbConstants.USB_CLASS_VIDEO          // 14
    private const val CLASS_MISC = UsbConstants.USB_CLASS_MISC            // 239

    data class IfaceInfo(
        val index: Int,
        val cls: Int,
        val sub: Int,
        val proto: Int,
        val endpoints: Int,
    )

    data class DevInfo(
        val device: UsbDevice,
        val vid: Int,
        val pid: Int,
        val devClass: Int,
        val devSub: Int,
        val devProto: Int,
        val product: String?,
        val manufacturer: String?,
        val serial: String?,
        val ifaces: List<IfaceInfo>,
    ) {
        /** 接口里有视频类接口 → 大概率是 UVC 相机 */
        val uvcLike: Boolean get() = ifaces.any { it.cls == CLASS_VIDEO }
        val uvcCamera: Boolean get() = astroVendor == null && (uvcLike || devClass == CLASS_VIDEO) && ptpName == null

        /** 仅为已支持的相机厂商提供主相机入口，不按通用 MTP 端点抢占手机或未知天文相机。 */
        val ptpName: String? get() {
            if (NikonZ30.matches(vid, pid)) return NikonZ30.NAME
            val brand = when (vid) {
                PtpCameraLink.VID_NIKON -> "尼康"
                PtpCameraLink.VID_CANON -> "佳能"
                PtpCameraLink.VID_FUJI -> "富士"
                PtpCameraLink.VID_SONY -> "索尼"
                else -> return null
            }
            if (!PtpCameraLink.isLikelyPtpDevice(device)) return null
            return product?.takeIf { it.isNotBlank() } ?: "$brand USB 相机"
        }

        /** 是否命中已适配的天文相机驱动 */
        val astroVendor: AstroVendor?
            get() = AstroVendorRegistry.classifyVendor(
                vid = vid,
                pid = pid,
                deviceClass = devClass,
                interfaceClasses = ifaces.map { it.cls },
                productName = product,
            )
    }

    /** 当前 USB 上看得见的所有设备 */
    fun scan(ctx: Context): List<DevInfo> {
        val manager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        return manager.deviceList.values.map { dev ->
            DevInfo(
                device = dev,
                vid = dev.vendorId,
                pid = dev.productId,
                devClass = dev.deviceClass,
                devSub = dev.deviceSubclass,
                devProto = dev.deviceProtocol,
                product = runCatching { dev.productName }.getOrNull(),
                manufacturer = runCatching { dev.manufacturerName }.getOrNull(),
                serial = runCatching { dev.serialNumber }.getOrNull(),
                ifaces = (0 until dev.interfaceCount).map { i ->
                    val intf = dev.getInterface(i)
                    IfaceInfo(i, intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol, intf.endpointCount)
                },
            )
        }.sortedWith(compareByDescending<DevInfo> { it.astroVendor != null }.thenByDescending { it.uvcLike })
    }

    /** 系统是否已对该设备授权 */
    fun hasPermission(ctx: Context, dev: UsbDevice): Boolean {
        val manager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        return runCatching { manager.hasPermission(dev) }.getOrDefault(false)
    }

    internal fun currentDevice(ctx: Context, id: Int?): UsbDevice? {
        if (id == null) return null
        val manager = ctx.getSystemService(UsbManager::class.java) ?: return null
        return runCatching { manager.deviceList.values.firstOrNull { it.deviceId == id } }.getOrNull()
    }

    // 不可变 PendingIntent 不依赖系统补写 EXTRA_PERMISSION_GRANTED。回调只唤醒复查，
    // 设备必须仍在总线上且身份一致，授权始终以 UsbManager.hasPermission 的实时读数为准。
    internal fun permissionDevice(ctx: Context, result: Intent): UsbDevice? =
        currentDevice(ctx, UsbPermissionTarget.read(result))

    internal fun currentDevice(ctx: Context, expected: UsbPermissionTarget): UsbDevice? =
        currentDevice(ctx, expected.id)?.takeIf { UsbPermissionTarget(it) == expected }

    private const val PERMISSION_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or
        PendingIntent.FLAG_ONE_SHOT

    internal fun permissionBroadcast(ctx: Context, target: UsbPermissionTarget, action: String): PendingIntent =
        PendingIntent.getBroadcast(ctx, target.id, target.fill(Intent(action).setPackage(ctx.packageName)), PERMISSION_FLAGS)

    fun requestPermission(ctx: Context, dev: UsbDevice, action: String = ACTION_USB_PERMISSION): Boolean {
        val manager = ctx.getSystemService(UsbManager::class.java) ?: return false
        return runCatching {
            manager.requestPermission(dev, permissionBroadcast(ctx, UsbPermissionTarget(dev), action))
            true
        }.getOrDefault(false)
    }

    /**
     * 备用授权方式：把结果交给一个 Activity（系统会自己拉起授权界面，结果回到 onNewIntent）。
     * 少数 ROM 上广播式请求被吞掉、这一种能把界面带出来，所以两种都试。
     */
    fun requestPermissionViaActivity(
        activity: android.app.Activity,
        dev: UsbDevice,
        target: Class<*>,
    ): Boolean {
        val manager = activity.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val intent = UsbPermissionTarget(dev).fill(Intent(activity, target).setAction(ACTION_USB_PERMISSION))
        return runCatching {
            val pi = PendingIntent.getActivity(activity, dev.deviceId + 9000, intent, PERMISSION_FLAGS)
            manager.requestPermission(dev, pi)
            true
        }.getOrElse { false }
    }

    /**
     * 复刻 AUSBC 的可见性判定（CameraUtils.isUsbCamera + isFilterDevice），
     * 用它回答「为什么本机预览不打开这台相机」。
     */
    fun ausbcVisible(ctx: Context, info: DevInfo): Boolean {
        if (info.devClass == CLASS_VIDEO) return true
        if (info.devClass == CLASS_MISC && info.ifaces.any { it.cls == CLASS_VIDEO }) return true
        return filterHit(ctx, info)
    }

    /** AUSBC 白名单（res/xml/default_device_filter.xml）里的 VID/PID 对，自己解析，不依赖它的内部类 */
    private var cachedFilterPairs: List<Pair<Int, Int>>? = null

    private fun filterPairs(ctx: Context): List<Pair<Int, Int>> {
        cachedFilterPairs?.let { return it }
        val pairs = ArrayList<Pair<Int, Int>>()
        runCatching {
            val id = ctx.resources.getIdentifier("default_device_filter", "xml", ctx.packageName)
            if (id == 0) return@runCatching
            val parser = ctx.resources.getXml(id)
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "usb-device") {
                    val ns = "http://schemas.android.com/apk/res/android"
                    val vid = parser.getAttributeValue(ns, "vendor-id")?.toIntOrNull() ?: -1
                    val pid = parser.getAttributeValue(ns, "product-id")?.toIntOrNull() ?: -1
                    if (vid >= 0 && pid >= 0) pairs.add(vid to pid)
                }
                event = parser.next()
            }
        }
        cachedFilterPairs = pairs
        return pairs
    }

    /** 这组 VID/PID 是否在 AUSBC 白名单里 */
    private fun filterHit(ctx: Context, info: DevInfo): Boolean =
        filterPairs(ctx).any { (vid, pid) -> vid == info.vid && pid == info.pid }

    /**
     * 试打开：能不能拿到 USB 连接、能不能声明第一个接口。
     * 只做探测，用完立刻释放，不占用相机。
     */
    fun probeOpen(ctx: Context, dev: UsbDevice): String {
        val manager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return "取不到 USB 服务"
        if (!manager.hasPermission(dev)) return "还没有授权：先点「授权」再试"
        val conn = manager.openDevice(dev) ?: return "系统拒绝打开（授权未生效，或被别的 App 独占）"
        return try {
            if (dev.interfaceCount == 0) return "设备没有接口，不是标准相机"
            val intf = dev.getInterface(0)
            val claimed = conn.claimInterface(intf, true)
            if (claimed) conn.releaseInterface(intf)
            if (claimed) "USB 通道正常：已能声明接口（类 ${intf.interfaceClass}），说明没画面不是权限/占用问题"
            else "USB 能打开，但接口 ${intf.interfaceClass} 声明失败（可能被另一个相机 App 占用）"
        } catch (t: Throwable) {
            "打开时出错：" + (t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { conn.close() }
        }
    }

    /** 单个设备的可读描述（弹窗里一行一条） */
    fun describe(ctx: Context, info: DevInfo): String {
        val sb = StringBuilder()
        val name = listOfNotNull(info.manufacturer, info.product).joinToString(" ").ifBlank { "USB 设备" }
        sb.appendLine(name)
        sb.appendLine("VID 0x%04X · PID 0x%04X".format(info.vid, info.pid))
        sb.appendLine("设备类 %d / 子类 %d / 协议 %d".format(info.devClass, info.devSub, info.devProto))
        info.ifaces.forEach { f ->
            sb.appendLine("  接口%d：类 %d 子类 %d 协议 %d，端点 %d".format(f.index, f.cls, f.sub, f.proto, f.endpoints))
        }
        sb.appendLine("USB 授权：" + if (hasPermission(ctx, info.device)) "已授权" else "未授权")
        info.ptpName?.let { model ->
            sb.appendLine("$model · PTP 主相机，请在「相机来源」点「连接主相机」")
            if (NikonZ30.matches(info.vid, info.pid)) sb.appendLine("尼康 Z30 连接异常时，${NikonZ30.USB_HINT}")
            return sb.toString().trimEnd()
        }
        val av = info.astroVendor
        if (av == AstroVendor.QHY) {
            sb.appendLine("QHY5-II / QHY5L-II USB 直连（实验性），连接后读取传感器型号")
            sb.append(if (info.pid == com.beichen.guider.camera.astro.Qhy5Protocol.BOOT)
                "等待加载临时固件，设备重连后请再次允许 USB 授权" else "支持硬件曝光、增益与软件 Binning")
            return sb.toString()
        }
        if (av != null) {
            sb.appendLine("天文相机：已识别【${av.displayName}】原厂 SDK（支持真实曝光、硬件增益与 Binning）")
            sb.append("点击「选择用途」可用作导星相机或主相机")
            return sb.toString().trimEnd()
        }
        sb.appendLine(
            "UVC 相机：" + when {
                info.uvcLike -> "是（接口里有视频类）"
                info.devClass == CLASS_VIDEO -> "是（设备类 14）"
                else -> "描述符里没看到视频类接口"
            }
        )
        if (info.uvcCamera) {
            sb.append("点击「选择用途」可导星或在主相机页拍照、录像")
        } else if (ausbcVisible(ctx, info)) {
            val why = when {
                info.devClass == CLASS_VIDEO -> "设备类 14"
                info.devClass == CLASS_MISC -> "设备类 239 + 视频接口"
                else -> "白名单命中"
            }
            sb.append("本机预览：" + if (info.uvcLike) "应当能自动打开（$why）" else "按白名单/设备类放行（$why）")
        } else {
            sb.append("本机预览：会被跳过（设备类 ${info.devClass} 且不在白名单）")
        }
        return sb.toString().trimEnd()
    }

    /** 整份诊断文本，方便一键复制发给别人看 */
    fun diagnosticText(ctx: Context): String {
        val manager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager
        val list = scan(ctx)
        if (list.isEmpty()) {
            return "USB 上没有枚举到任何设备。\n" +
                "可能原因：OTG 线是充电线 / 需要 OTG 转接头 / 相机供电不足（试试带供电的 HUB）/ 手机未开启 OTG。\n" +
                "USB 服务：" + (manager != null) + "，主机模式：" +
                (ctx.packageManager.hasSystemFeature("android.hardware.usb.host"))
        }
        return buildString {
            appendLine(
                "共 ${list.size} 个 USB 设备，天文相机 ${list.count { it.astroVendor != null }} 个，" +
                    "PTP 主相机 ${list.count { it.ptpName != null }} 个，" +
                    "UVC 相机 ${list.count { it.uvcCamera }} 个，UVC 预览可见 ${list.count { it.uvcCamera && ausbcVisible(ctx, it) }} 个"
            )
            list.forEachIndexed { i, d ->
                appendLine()
                appendLine("【${i + 1}】" + describe(ctx, d))
            }
        }.trimEnd()
    }
}
