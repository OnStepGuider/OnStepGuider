package com.beichen.guider.link

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * PTP (Picture Transfer Protocol) over Android USB Host.
 *
 * 面向尼康 D610 的最小可用实现：连接识别、会话、属性读写、快门、事件轮询。
 * 命令码来自 libgphoto2 的逆向成果，本文件独立实现，不引入 GPL 依赖。
 *
 * 所有方法都是**阻塞式**的，调用方必须在后台线程（withContext(Dispatchers.IO)）里调用。
 * 方法全部 synchronized，保证同一时刻只有一个 PTP 事务在跑——PTP 协议本身不允许事务交错。
 */
class PtpCameraLink(private val ctx: Context) {

    companion object {
        private const val TAG = "PtpCamera"

        // ---- PTP 容器类型 ----
        private const val CT_COMMAND = 0x0001
        private const val CT_DATA = 0x0002
        private const val CT_RESPONSE = 0x0003
        private const val CT_EVENT = 0x0004

        // ---- PTP 标准操作码 ----
        const val OC_GET_DEVICE_INFO = 0x1001
        const val OC_OPEN_SESSION = 0x1002
        const val OC_CLOSE_SESSION = 0x1003
        const val OC_GET_STORAGE_IDS = 0x1004
        const val OC_GET_STORAGE_INFO = 0x1005
        const val OC_GET_NUM_OBJECTS = 0x1006
        const val OC_GET_OBJECT_HANDLES = 0x1007
        const val OC_GET_OBJECT_INFO = 0x1008
        const val OC_GET_OBJECT = 0x1009
        const val OC_GET_THUMB = 0x100A
        const val OC_DELETE_OBJECT = 0x100B
        const val OC_INITIATE_CAPTURE = 0x100E
        const val OC_GET_DEVICE_PROP_DESC = 0x1014
        const val OC_GET_DEVICE_PROP_VALUE = 0x1015
        const val OC_SET_DEVICE_PROP_VALUE = 0x1016
        const val OC_GET_PARTIAL_OBJECT = 0x101B

        // ---- 尼康厂商扩展操作码 ----
        const val OC_NIKON_CAPTURE = 0x90C0              // 拍到 SDRAM，1 个参数
        const val OC_NIKON_AF_DRIVE = 0x90C1             // 自动对焦
        const val OC_NIKON_CHANGE_CAMERA_MODE = 0x90C2   // 1=进入电脑控制，0=退出
        const val OC_NIKON_GET_DEVICE_READY = 0x90C8     // 查询拍摄就绪，用响应码报告
        const val OC_NIKON_GET_VENDOR_PROPS = 0x90CA     // 枚举厂商属性码
        const val OC_NIKON_AF_CAPTURE_SDRAM = 0x90CB     // 对焦后拍到 SDRAM
        const val OC_NIKON_GET_EVENT = 0x90C7            // 轮询事件（data in）
        const val OC_NIKON_START_LIVE_VIEW = 0x9201
        const val OC_NIKON_END_LIVE_VIEW = 0x9202
        const val OC_NIKON_GET_LIVE_VIEW_IMG = 0x9203    // 取一帧 JPEG（data in）
        // 2 个参数：param1=0xFFFFFFFF 不预对焦 / 0xFFFFFFFE 先对焦；param2=0 存卡 / 1 存 SDRAM
        const val OC_NIKON_CAPTURE_REC_MEDIA = 0x9207
        const val OC_NIKON_GET_LARGE_THUMB = 0x90C4

        // ---- 标准设备属性码 ----
        const val DPC_BATTERY_LEVEL = 0x5001
        const val DPC_IMAGE_SIZE = 0x5003
        const val DPC_COMPRESSION_SETTING = 0x5004
        const val DPC_WHITE_BALANCE = 0x5005
        const val DPC_FNUMBER = 0x5007
        const val DPC_FOCAL_LENGTH = 0x5008
        const val DPC_EXPOSURE_TIME = 0x500D
        const val DPC_EXPOSURE_PROGRAM_MODE = 0x500E
        const val DPC_EXPOSURE_INDEX = 0x500F            // ISO 等效
        const val DPC_EXPOSURE_BIAS = 0x5010

        // ---- 尼康 vendor 属性（0xD000–0xD1FF）----
        const val DP_NIKON_SHUTTER = 0xD100            // u32: 分子<<16 | 分母
        const val DP_NIKON_ISO = 0xD11F                // ISO 感光度（部分机型）
        const val DP_NIKON_EXPOSURE_INDEX = 0x500F     // ISO（标准，与 DSLR Control+ 一致）
        const val DP_NIKON_RECORDING_MEDIA = 0xD10B    // 记录介质：1=卡 2=sdram 等
        const val DP_NIKON_EXPOSURE_PROGRAM = 0xD120   // 曝光模式（P/A/S/M 等）

        // ---- 数据类型 ----
        private const val DT_INT8 = 0x0001
        private const val DT_UINT8 = 0x0002
        private const val DT_INT16 = 0x0003
        private const val DT_UINT16 = 0x0004
        private const val DT_INT32 = 0x0005
        private const val DT_UINT32 = 0x0006
        private const val DT_INT64 = 0x0007
        private const val DT_UINT64 = 0x0008
        private const val DT_STRING = 0xFFFF

        // ---- 响应码 ----
        const val RC_OK = 0x2001
        private const val RC_GENERAL_ERROR = 0x2002
        /** 本地 USB 传输失败（bulk OUT 写不进 / bulk IN 读不到），不是相机返回的响应码 */
        private const val RC_LOCAL_IO = 0xFFFF
        private const val RC_SESSION_NOT_OPEN = 0x2003
        private const val RC_INVALID_TRANSACTION = 0x2004
        private const val RC_OPERATION_NOT_SUPPORTED = 0x2005
        private const val RC_PARAMETER_NOT_SUPPORTED = 0x2006
        private const val RC_DEVICE_BUSY = 0x2019
        private const val RC_SESSION_ALREADY_OPEN = 0x201E
        private const val RC_INVALID_PARAMETER = 0x201D
        private const val RC_NIKON_SHUTTER_OPEN = 0xA200
        private const val RC_NIKON_NOT_READY = 0xA004

        private const val VID_NIKON = 0x04B0
        private const val TIMEOUT_CMD = 5000
        private const val TIMEOUT_DATA = 15000
        /** 属性读取专用短超时：尼康机身对不支持的属性直接不回包，用默认 15s 会把界面卡死 */
        const val PROP_TIMEOUT = 1500
        private const val USB_CLASS_STILL_IMAGE = 6
        private const val USB_SUBCLASS_PTP = 1
        private const val MAX_BULK_CHUNK = 16384
    }

    // ---- 结果模型 ----

    data class DeviceInfo(
        val manufacturer: String = "",
        val model: String = "",
        val deviceVersion: String = "",
        val serialNumber: String = "",
        val vendorExtensionId: Long = 0,
        val operations: Set<Int> = emptySet(),
        val events: Set<Int> = emptySet(),
    ) {
        val isNikon: Boolean get() = vendorExtensionId == 6L ||
            manufacturer.contains("NIKON", ignoreCase = true)
        val supportLiveView: Boolean get() = OC_NIKON_START_LIVE_VIEW in operations
        val supportNikonCapture: Boolean get() = OC_NIKON_CAPTURE in operations ||
            OC_NIKON_AF_CAPTURE_SDRAM in operations
    }

    /** 一次 PTP 事务的结果 */
    data class Response(
        val code: Int,
        val params: IntArray,
        val data: ByteArray?,
        val tid: Int = 0,
        val type: Int = CT_RESPONSE,
    ) {
        val ok: Boolean get() = code == RC_OK
        fun param(i: Int): Int = if (i in params.indices) params[i] else 0
    }

    /** 设备属性描述 */
    data class PropDesc(
        val code: Int,
        val dataType: Int,
        val readOnly: Boolean,
        val defaultRaw: ByteArray,
        val currentRaw: ByteArray,
        /** 枚举/范围形式的候选值 */
        val enumValues: List<ByteArray> = emptyList(),
        val rangeMin: ByteArray? = null,
        val rangeMax: ByteArray? = null,
        val rangeStep: ByteArray? = null,
    )

    /** 人类可读的相机状态 */
    data class CameraStatus(
        val connected: Boolean,
        val deviceName: String,
        val info: DeviceInfo?,
        val battery: Int,
        val shutter: String,
        val aperture: String,
        val iso: String,
        val message: String,
    )

    /** 相机支持的快门范围（单位：秒）。读不到时 min/max 为 null，由 UI 用机型默认值兜底。 */
    data class ShutterRange(
        val minSec: Double?,
        val maxSec: Double?,
        val source: String,
    ) {
        val available: Boolean get() = minSec != null && minSec!! > 0
    }

    /** 一次性快照：参数 + 快门范围 + ISO 列表，全部串行读完，避免 UI 并发调用导致 PTP 事务交错 */
    data class CameraSnapshot(
        val status: CameraStatus,
        val shutterRange: ShutterRange,
        val isoValues: List<Int>,
    )

    // ---- 内部状态 ----

    private var usbManager: UsbManager? = null
    private var device: UsbDevice? = null
    private var connection: UsbDeviceConnection? = null
    private var bulkOut: UsbEndpoint? = null
    private var bulkIn: UsbEndpoint? = null
    private var interruptIn: UsbEndpoint? = null
    private var claimInterface: UsbInterface? = null
    private var sessionId: Int = 0
    private val transactionId = AtomicInteger(1)
    private var deviceInfo: DeviceInfo? = null
    private var lastError: String = ""
    // 最近一次 bulk IN/OUT 的原始返回码，诊断报告里带出（0=超时 / -1=一般错误 / -2=设备断开 / -3=取消）
    private var lastBulkError: String = ""
    /** 最近一次读容器的解析结果，诊断用 */
    private var lastReadInfo: String = ""
    /** bulk IN 端点一个 USB packet 的字节数；读响应必须按这个大小申请 buffer */
    private var packetInSize: Int = 512
    /** 上一次 packet 里超出当前容器的字节，留给下一个容器（相机可能合并发送） */
    private var pendingIn: ByteArray = ByteArray(0)
    private var nikonControlMode: Int = 0
    private var infoReadOk: Boolean = false
    private val handshakeLog = ArrayList<String>()
    // 能力探测缓存：尼康机身对 Desc 基本都拒绝，读一次失败就记住，别每次刷新都重试拖慢界面
    private var cachedShutterRange: ShutterRange? = null
    private var cachedIsoValues: List<Int>? = null
    // 尼康 0x90CA 报告的、本机真实支持的 vendor 属性码
    private var vendorPropCodes: IntArray = intArrayOf()
    // 从 GetDevicePropDesc 枚举出的合法值（尼康只接受枚举里的值，不接受任意数字）
    private var shutterEnumValues: List<Int> = emptyList()
    private var isoEnumValues: List<Int> = emptyList()
    private var enumsLoaded: Boolean = false
    /** 各属性的描述摘要（dataType / formFlag / 枚举数量 / 当前值），诊断用 */
    private val propDescInfo = LinkedHashMap<Int, String>()
    /** 最近一次写入属性的完整记录，诊断用 */
    private var lastWriteInfo: String = ""
    /** 0x90C7 事件里上报的新照片句柄，拍后预览优先用它 */
    private val recentObjectHandles = ArrayList<Int>()
    /** 端点 halt 恢复次数，诊断用 */
    private var haltRecoveries: Int = 0

    val isConnected: Boolean get() = connection != null && sessionId != 0
    val info: DeviceInfo? get() = deviceInfo
    val connectedDevice: UsbDevice? get() = device
    val isNikonCamera: Boolean get() = device?.vendorId == VID_NIKON || deviceInfo?.isNikon == true
    fun lastError(): String = lastError

    // ---- USB 枚举 ----

    /** 扫描总线上所有"看起来像 PTP 相机"的设备（含只有 bulk 端点但设备类为 0 的） */
    fun scan(): List<UsbDevice> {
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        usbManager = mgr
        return mgr.deviceList.values.filter { looksLikePtp(it) }
    }

    private fun looksLikePtp(dev: UsbDevice): Boolean {
        // 尼康 D610 在 PTP 模式下设备类 = 6（Still Image），子类 1
        if (dev.deviceClass == USB_CLASS_STILL_IMAGE && dev.deviceSubclass == USB_SUBCLASS_PTP) return true
        // 有些机型把类放在接口上，或者干脆设备类为 0 —— 只要有 bulk in/out + 端点数足够也算候选
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            if (intf.interfaceClass == USB_CLASS_STILL_IMAGE) return true
            val hasBulkIn = (0 until intf.endpointCount).any { epOf(intf, it)?.direction == UsbConstants.USB_DIR_IN &&
                epOf(intf, it)?.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val hasBulkOut = (0 until intf.endpointCount).any { epOf(intf, it)?.direction == UsbConstants.USB_DIR_OUT &&
                epOf(intf, it)?.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            if (hasBulkIn && hasBulkOut) return true
        }
        return false
    }

    private fun epOf(intf: UsbInterface, index: Int): UsbEndpoint? =
        runCatching { intf.getEndpoint(index) }.getOrNull()

    fun hasPermission(dev: UsbDevice): Boolean {
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        return mgr.hasPermission(dev)
    }

    // ---- 连接 / 会话 ----

    /**
     * 连接设备并打开 PTP 会话。调用方需先确保已获得 USB 权限。
     * @return 可读的结果描述，成功时以"OK:"开头
     */
    @Synchronized
    fun connect(dev: UsbDevice): String {
        disconnect()
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return "取不到 USB 服务".also { lastError = it }
        usbManager = mgr
        if (!mgr.hasPermission(dev)) {
            return "未授权：请先点授权按钮".also { lastError = it }
        }
        val conn = mgr.openDevice(dev)
            ?: return "openDevice 失败：可能被其他 App 占用".also { lastError = it }

        // 找到 PTP 接口与端点
        var picked: UsbInterface? = null
        var out: UsbEndpoint? = null
        var input: UsbEndpoint? = null
        var intr: UsbEndpoint? = null
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            var o: UsbEndpoint? = null
            var inEp: UsbEndpoint? = null
            var it: UsbEndpoint? = null
            for (j in 0 until intf.endpointCount) {
                val ep = epOf(intf, j) ?: continue
                when (ep.type) {
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> {
                        if (ep.direction == UsbConstants.USB_DIR_OUT && o == null) o = ep
                        if (ep.direction == UsbConstants.USB_DIR_IN && inEp == null) inEp = ep
                    }
                    UsbConstants.USB_ENDPOINT_XFER_INT -> {
                        if (ep.direction == UsbConstants.USB_DIR_IN && it == null) it = ep
                    }
                }
            }
            // 优先选 PTP 类接口；否则选第一个同时有 bulk in/out 的接口
            val ptpClass = intf.interfaceClass == USB_CLASS_STILL_IMAGE
            if ((ptpClass || picked == null) && o != null && inEp != null) {
                picked = intf; out = o; input = inEp; intr = it
                if (ptpClass) break
            }
        }
        if (picked == null || out == null || input == null) {
            conn.close()
            return "找不到 PTP 接口（需要 bulk in/out 端点）".also { lastError = it }
        }
        if (!conn.claimInterface(picked, true)) {
            conn.close()
            return "claimInterface 失败：接口被占用".also { lastError = it }
        }
        connection = conn
        claimInterface = picked
        bulkOut = out
        bulkIn = input
        interruptIn = intr
        // 关键：USB bulk 传输以 packet 为单位。缓冲小于 maxPacketSize 时，
        // 相机发来的同一个包里剩余字节会被内核丢弃，之后所有事务 TID 全部错乱。
        // DSLR Control+ 正是用 maxPacketInSize 一次性读整个包（见 PtpCamera$USBWorkerThread.handleCommand）。
        // 这里取「至少 512、实际 8KB」：>= 一个 USB 包保证不丢字节，内核会自动把连续
        // packet 组装进同一个 URB，实时取景几百 KB 的帧不必拆成几百次 bulkTransfer。
        packetInSize = maxOf(input.maxPacketSize, 8192).coerceIn(512, 65535)
        pendingIn = ByteArray(0)
        lastReadInfo = ""
        device = dev
        sessionId = 0
        nikonControlMode = 0
        infoReadOk = false
        transactionId.set(1)

        return try {
            // ===== 握手顺序完全对齐 DSLR Control+ 的 NikonOpenSessionAction =====
            // 它只有三步：OpenSession → 0x90CA GetVendorPropCodes → 0xD10B SetDevicePropValue(uint16,1)。
            // 关键教训（来自真机诊断）：之前这里 drainStaleBulk() + waitNikonReady() 15 秒轮询，
            // 连发几十条短超时事务，配合 bulkWrite 失败后的 CLEAR_FEATURE(HALT)，
            // 把 bulk 通道彻底搞坏——诊断里 TID=28、之后所有命令 0x2002 tid=0 就是这么来的。
            // 现在：不 drain、不轮询、不清 HALT，命令之间只留极短间隔。
            val opened = openSessionRobust()
            if (!opened.first) {
                disconnect()
                return "OpenSession 失败：GeneralError（已重试 3 次，可先关掉 MTP/OTG Camera 再试）"
                    .also { lastError = it }
            }
            sessionId = opened.second

            if (isNikonCamera) {
                // 真机（D610）必须先发 0x90C2(1) 进入电脑控制模式，屏幕提示进入 PC 模式，
                // 这是机身接受后续属性/快门指令的前提（v5.9.9 删掉后真机不进 PC 模式，以真机为准保留）。
                val mode = setNikonPcMode(true)
                Log.i(TAG, "Nikon PC mode(1) -> ${rcName(mode.code)}")
                runCatching { Thread.sleep(150) }

                // 以下两步严格对齐 DSLR Control+ 的 NikonOpenSessionAction：
                // 1) 0x90CA 枚举 vendor 属性码
                vendorPropCodes = getVendorPropCodes()
                // 2) 0xD10B NikonRecordingMedia = uint16(1)（DSLR 反编译里 value=1 datatype=2）
                val mediaOk = setDevicePropValue(DP_NIKON_RECORDING_MEDIA, uint16(1))
                note("D10B-media(1)", if (mediaOk) Response(RC_OK, intArrayOf(), null) else Response(RC_GENERAL_ERROR, intArrayOf(), null))
            }

            // 设备信息在握手之后读；D610 可能不回，读不到不影响连接。
            val infoResult = getDeviceInfoInternal()
            deviceInfo = infoResult?.let { parseDeviceInfo(it) }
            infoReadOk = deviceInfo != null

            val name = deviceInfo?.let { "${it.manufacturer} ${it.model}".trim() }.takeUnless { it.isNullOrBlank() }
                ?: runCatching { dev.productName }.getOrNull()?.takeUnless { it.isBlank() }
                ?: "USB 相机"
            "OK:已连接 $name (VID %04X PID %04X)".format(dev.vendorId, dev.productId)
        } catch (t: Throwable) {
            Log.e(TAG, "connect failed", t)
            disconnect()
            "连接异常：${t.message ?: t.javaClass.simpleName}".also { lastError = it }
        }
    }

    /** 记录握手过程，诊断报告里会原样带出，方便真机定位 */
    private fun note(label: String, r: Response) {
        val line = "%s -> 0x%04X %s params=%s tid=%d".format(
            label, r.code and 0xFFFF, rcName(r.code),
            r.params.joinToString(",") { "0x%04X".format(it and 0xFFFF) }, r.tid
        )
        synchronized(handshakeLog) {
            handshakeLog.add(line)
            while (handshakeLog.size > 60) handshakeLog.removeAt(0)
        }
        Log.i(TAG, "PTP $line")
    }

    /** 尼康开机就绪等待：最多 15 秒，避免机身只报 12 个操作时我们过早发命令 */
    @Synchronized
    private fun waitNikonReady() {
        if (!isNikonCamera) return
        val deadline = System.currentTimeMillis() + 15000
        var attempt = 0
        while (System.currentTimeMillis() < deadline) {
            attempt++
            val ready = transaction(OC_NIKON_GET_DEVICE_READY, timeoutMs = 2000)
            note("90C8-ready#$attempt", ready)
            if (ready.ok) break
            // 有些机身就绪前连 DeviceReady 都不支持，用无害属性读代替探测
            val battery = transaction(
                OC_GET_DEVICE_PROP_VALUE, intArrayOf(DPC_BATTERY_LEVEL),
                expectDataIn = true, timeoutMs = 2000
            )
            note("1015-battery#$attempt", battery)
            if (battery.ok || battery.data != null) break
            val infoProbe = transaction(OC_GET_DEVICE_INFO, expectDataIn = true, timeoutMs = 2000)
            note("1001-info#$attempt", infoProbe)
            if (infoProbe.ok && infoProbe.data != null) break
            runCatching { Thread.sleep(400) }
        }
    }

    /** 清掉上一次失败事务残留在 bulk-in 上的响应，避免 OpenSession 读到旧包 */
    private fun drainStaleBulk() {
        val conn = connection ?: return
        val ep = bulkIn ?: return
        repeat(6) {
            val buf = ByteArray(512)
            val n = conn.bulkTransfer(ep, buf, buf.size, 20)
            if (n <= 0) return
        }
    }

    /**
     * 打开会话。相机可能已经被别的 App 打开过会话，这时会回 0x201E，
     * 参数里带着已存在的 session id；直接复用它比盲目用 1 更稳。
     */
    private fun openSessionRobust(): Pair<Boolean, Int> {
        repeat(3) { attempt ->
            val candidate = attempt + 1
            // 对齐 DSLR Control+ 的 bulkTransfer 超时 10000ms：相机进 PC 模式切换期间响应慢，
            // 短超时会让 OpenSession 在第一条就误判失败（诊断里 session=2 说明 candidate=1 就是被短超时坑了）。
            val r = transaction(OC_OPEN_SESSION, intArrayOf(candidate), timeoutMs = 10000)
            note("1002-open#$candidate", r)
            if (r.ok) return true to candidate
            if (r.code == RC_SESSION_ALREADY_OPEN) {
                val existing = r.param(0)
                if (existing != 0) return true to existing
                runCatching { transaction(OC_CLOSE_SESSION) }
            }
            if (r.code == RC_DEVICE_BUSY) {
                runCatching { Thread.sleep(250) }
            }
            // 不再 drain：短超时下读走的可能正是相机稍后发出的合法响应，只会造成 TID 错配。
        }
        return false to 0
    }

    @Synchronized
    fun disconnect() {
        if (sessionId != 0 && connection != null) {
            // 退出尼康 PC 控制，让相机面板恢复正常操作
            if (nikonControlMode == 1) runCatching { setNikonPcMode(false) }
            runCatching { transaction(OC_CLOSE_SESSION, intArrayOf()) }
        }
        sessionId = 0
        nikonControlMode = 0
        infoReadOk = false
        deviceInfo = null
        cachedShutterRange = null
        cachedIsoValues = null
        enumsLoaded = false
        shutterEnumValues = emptyList()
        isoEnumValues = emptyList()
        vendorPropCodes = intArrayOf()
        synchronized(propDescInfo) { propDescInfo.clear() }
        recentObjectHandles.clear()
        lastWriteInfo = ""
        haltRecoveries = 0
        val conn = connection
        claimInterface?.let { runCatching { conn?.releaseInterface(it) } }
        runCatching { conn?.close() }
        connection = null
        claimInterface = null
        bulkOut = null
        bulkIn = null
        interruptIn = null
        pendingIn = ByteArray(0)
        lastReadInfo = ""
        device = null
    }

    // ---- PTP 事务核心 ----

    /** 构造 12 字节容器头 + 参数 */
    private fun container(type: Int, code: Int, tid: Int, params: IntArray): ByteArray {
        val len = 12 + params.size * 4
        val buf = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(len)
        buf.putShort(type.toShort())
        buf.putShort(code.toShort())
        buf.putInt(tid)
        params.forEach { buf.putInt(it) }
        return buf.array()
    }

    private fun bulkWrite(data: ByteArray, timeout: Int): Boolean {
        val conn = connection ?: return false.also { lastBulkError = "OUT: no connection" }
        val ep = bulkOut ?: return false.also { lastBulkError = "OUT: no endpoint" }
        var off = 0
        while (off < data.size) {
            val chunk = minOf(data.size - off, MAX_BULK_CHUNK)
            val slice = data.copyOfRange(off, off + chunk)
            var n = conn.bulkTransfer(ep, slice, slice.size, timeout)
            if (n < 0) {
                // 机身拒绝一条 data-out（非法属性值/不支持的属性）时会 STALL bulk OUT 端点。
                // USB 规范要求主机发 CLEAR_FEATURE(ENDPOINT_HALT) 才能继续，否则**之后每条命令
                // 都写不进去**——真机表现就是「写入快门/ISO 失败后连实时预览都打不开」。
                // DSLR Control+ 不需要这一步，是因为它写入的值永远是机身枚举里的合法值。
                val clearedOut = clearHalt(ep)
                val clearedIn = bulkIn?.let { clearHalt(it) } ?: 0
                pendingIn = ByteArray(0)
                haltRecoveries++
                Log.w(TAG, "bulkWrite: OUT n=$n，清 HALT(OUT=$clearedOut IN=$clearedIn) 后重试")
                n = conn.bulkTransfer(ep, slice, slice.size, timeout)
                if (n < 0) {
                    lastBulkError = "OUT n=$n（清 HALT 后仍失败）want=$chunk off=$off ep=0x%02X timeout=%d".format(ep.address, timeout)
                    return false
                }
            }
            if (n != chunk) {
                lastBulkError = "OUT n=$n want=$chunk off=$off ep=0x%02X timeout=%d".format(ep.address, timeout)
                Log.w(TAG, "bulkWrite: $lastBulkError")
                return false
            }
            off += n
        }
        return true
    }

    /** bmRequestType=0x02(OUT/STANDARD/ENDPOINT)、CLEAR_FEATURE(1)、ENDPOINT_HALT(0) */
    private fun clearHalt(ep: UsbEndpoint): Int {
        val conn = connection ?: return -1
        return runCatching {
            conn.controlTransfer(0x02, 0x01, 0x00, ep.address, null, 0, 1000)
        }.getOrDefault(-1)
    }

    /**
     * 读一个完整 USB packet。
     *
     * 必须按 bulk IN 端点的 maxPacketSize 申请 buffer：PTP 数据容器（DeviceInfo、
     * DevicePropDesc、vendor 属性码…）都是几百字节，相机用一个 512 字节包发出来。
     * 之前这里只申请"恰好需要的字节数"（先 12 字节读头），同一个包里剩余的字节
     * 会被内核丢弃并残留在端点上，把后续所有事务的 TID 全部冲乱——表现就是
     * 纯命令（0x90C2 进 PC 模式）能成功，但凡带数据阶段的读取一律 0x2002。
     * DSLR Control+ 的 PtpCamera$USBWorkerThread.handleCommand 正是用 maxPacketInSize
     * 缓冲一次读整个包，再解析长度、用 UsbRequest 队列补齐剩余。
     *
     * 返回空数组表示 ZLP（容器长度恰为包长整数倍时相机补的空包），调用方跳过即可。
     */
    private fun readPacket(timeout: Int): ByteArray? {
        val conn = connection ?: return null.also { lastBulkError = "IN: no connection" }
        val ep = bulkIn ?: return null.also { lastBulkError = "IN: no endpoint" }
        if (pendingIn.isNotEmpty()) {
            val p = pendingIn
            pendingIn = ByteArray(0)
            return p
        }
        val buf = ByteArray(packetInSize)
        val n = conn.bulkTransfer(ep, buf, buf.size, timeout)
        if (n < 0) {
            val cleared = clearHalt(ep)
            lastBulkError = "IN n=$n want=${buf.size} pkt=$packetInSize ep=0x%02X timeout=%d CLEAR_FEATURE=$cleared".format(ep.address, timeout)
            Log.w(TAG, "readPacket: $lastBulkError")
            return null
        }
        if (n == 0) return ByteArray(0)
        return buf.copyOf(n)
    }

    /**
     * 读一个完整 PTP 容器：按 USB packet 连续读，先攒够 12 字节头解析 length，
     * 再攒够 length 字节；多读的字节缓存到 pendingIn，供紧随其后的响应容器使用。
     */
    private fun readContainer(timeout: Int): Response? {
        val acc = ByteArrayOutputStream()
        var zeros = 0
        // 1) 攒够容器头
        while (acc.size() < 12) {
            val p = readPacket(timeout) ?: return null
            if (p.isEmpty()) {
                if (++zeros > 3) {
                    lastBulkError = "IN: 连续空包，端点无响应"
                    return null
                }
                continue
            }
            zeros = 0
            acc.write(p)
        }
        val head = acc.toByteArray()
        val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val length = bb.int
        val type = bb.short.toInt() and 0xFFFF
        val code = bb.short.toInt() and 0xFFFF
        val tid = bb.int
        if (length < 12 || length > 32 * 1024 * 1024) {
            lastBulkError = "IN: 非法容器长度=$length type=$type head=" +
                head.take(12).joinToString(" ") { "%02X".format(it) }
            Log.w(TAG, "bad container length=$length type=$type")
            return null
        }
        // 2) 攒够整个容器（数据容器可能跨多个 packet）
        while (acc.size() < length) {
            val p = readPacket(timeout) ?: return null
            if (p.isEmpty()) {
                if (++zeros > 3) {
                    lastBulkError = "IN: 连续空包，容器长度=$length 已收=${acc.size()}"
                    return null
                }
                continue
            }
            zeros = 0
            acc.write(p)
        }
        val all = acc.toByteArray()
        val rest = all.copyOfRange(12, length)
        pendingIn = if (all.size > length) all.copyOfRange(length, all.size) else ByteArray(0)
        lastReadInfo = "len=$length type=$type code=0x%04X tid=$tid got=${all.size} leftover=${pendingIn.size} pkt=$packetInSize".format(code)
        // 数据容器：data 统一返回"剥掉 12 字节头之后的 payload"，让上层解析数据集时不必再处理头
        val data = if (type == CT_DATA) rest else null
        val count = rest.size / 4
        val params = IntArray(count) { i ->
            ByteBuffer.wrap(rest, i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
        // 响应容器的"code"字段其实是 response code；事件容器 code 是事件码
        return Response(code, params, data, tid, type).also {
            if (type != CT_RESPONSE && type != CT_DATA && type != CT_EVENT) {
                Log.w(TAG, "unexpected container type=$type")
            }
        }
    }

    /**
     * 执行一个 PTP 事务。
     * @param dataOut 数据输出阶段（SetDevicePropValue 等）要发送的字节；null 表示无数据输出
     * @param expectDataIn 是否期望相机回传数据容器（GetDeviceInfo / GetDevicePropValue / GetLiveViewImg 等）
     */
    @Synchronized
    fun transaction(
        opCode: Int,
        params: IntArray = intArrayOf(),
        dataOut: ByteArray? = null,
        expectDataIn: Boolean = false,
        timeoutMs: Int = TIMEOUT_CMD,
    ): Response {
        if (connection == null) return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        val tid = transactionId.getAndIncrement().let { if (it <= 0) 1 else it }
        val dataTimeout = if (timeoutMs == TIMEOUT_CMD) TIMEOUT_DATA else timeoutMs
        if (!bulkWrite(container(CT_COMMAND, opCode, tid, params), timeoutMs)) {
            // 带上 tid：以前这里不带，诊断里显示 tid=0 会被误读成相机没分配事务号
            return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
        }
        if (dataOut != null) {
            // 数据容器头：长度 = 12 + payload；type=DATA；code 与操作码相同；tid 相同
            val framed = ByteBuffer.allocate(12 + dataOut.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(12 + dataOut.size).putShort(CT_DATA.toShort())
                .putShort(opCode.toShort()).putInt(tid).put(dataOut).array()
            if (!bulkWrite(framed, dataTimeout)) {
                return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
            }
        }
        var dataContainer: Response? = null
        if (expectDataIn) {
            for (i in 0 until 4) {
                val c = readContainer(dataTimeout) ?: return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
                if (c.tid != tid && c.tid != 0) {
                    Log.w(TAG, "跳过旧数据容器 tid=${c.tid} 期望=$tid")
                    continue
                }
                // 不支持/失败的操作只会回响应容器，没有数据阶段。直接返回，别再等一个不存在的响应。
                if (c.type == CT_RESPONSE || c.type == CT_EVENT) {
                    return c.copy(tid = tid)
                }
                dataContainer = c
                break
            }
            if (dataContainer == null) return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
        }
        var response: Response? = null
        for (i in 0 until 5) {
            val c = readContainer(timeoutMs) ?: return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
            if (c.tid == tid || c.tid == 0) {
                response = c
                break
            }
            Log.w(TAG, "跳过旧响应 tid=${c.tid} 期望=$tid code=0x%04X".format(c.code))
        }
        val resp = response ?: return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
        return if (dataContainer != null) {
            // 保留数据阶段拿到的 payload；响应码用响应容器的
            Response(resp.code, resp.params, dataContainer.data, tid)
        } else resp.copy(tid = tid)
    }

    private fun getDeviceInfoInternal(): ByteArray? {
        val r = transaction(OC_GET_DEVICE_INFO, expectDataIn = true)
        note("1001-deviceinfo", r)
        return if (r.code == RC_OK) r.data else null
    }

    // ---- 设备信息解析 ----

    private fun parseDeviceInfo(raw: ByteArray): DeviceInfo {
        // PTP(PIMA 15740) 的 DeviceInfo 数据集：
        // StandardVersion u16, VendorExtensionID u32, VendorExtensionVersion u16,
        // VendorExtensionDesc string, FunctionalMode u16,
        // OpsSupported / EventsSupported / PropsSupported / CaptureFormats / ImageFormats
        //   —— 都是「u32 count + N 个 **u16** 元素」（之前误按 u32 元素读，每个数组多吃一倍
        //      字节，后面的 Manufacturer/Model 被读到二进制数据上，界面显示成缅甸文乱码），
        // Manufacturer string, Model string, DeviceVersion string, SerialNumber string
        val u16Parsed = parseDeviceInfoWith(raw, sixteenBitItems = true)
        if (looksLikeText(u16Parsed.manufacturer) || looksLikeText(u16Parsed.model)) return u16Parsed
        // 极少数厂商把数组元素写成 u32，回退解析一次，避免矫枉过正
        val u32Parsed = parseDeviceInfoWith(raw, sixteenBitItems = false)
        if (looksLikeText(u32Parsed.manufacturer) || looksLikeText(u32Parsed.model)) return u32Parsed
        return u16Parsed
    }

    /** 厂商/型号应是可打印文本；出现大量西亚/东南亚文字或私用区码位说明解析错位 */
    private fun looksLikeText(s: String): Boolean {
        if (s.isBlank()) return false
        val weird = s.count { c ->
            val v = c.code
            v in 0x0600..0x1FFF || v in 0xE000..0xF8FF || v > 0xFFFD
        }
        return weird * 2 < s.length
    }

    private fun parseDeviceInfoWith(raw: ByteArray, sixteenBitItems: Boolean): DeviceInfo {
        val cur = Cursor(raw)
        val standardVersion = cur.u16()
        val vendorExt = cur.u32()
        val vendorExtVer = cur.u16()
        val vendorDesc = cur.string()
        val functionalMode = cur.u16()
        val ops = cur.array(sixteenBitItems)
        val events = cur.array(sixteenBitItems)
        val props = cur.array(sixteenBitItems)
        val captureFormats = cur.array(sixteenBitItems)
        val imageFormats = cur.array(sixteenBitItems)
        val manufacturer = cur.string()
        val model = cur.string()
        val deviceVersion = cur.string()
        val serial = cur.string()
        Log.i(TAG, "DeviceInfo std=$standardVersion vendorExt=$vendorExt desc=$vendorDesc model=$model ops=${ops.size} events=${events.size}")
        return DeviceInfo(
            manufacturer = manufacturer,
            model = model,
            deviceVersion = deviceVersion,
            serialNumber = serial,
            vendorExtensionId = vendorExt,
            operations = ops.map { it and 0xFFFF }.toSet(),
            events = events.map { it and 0xFFFF }.toSet(),
        )
    }

    /** 从 PTP 数据集里剥出 JPEG：尼康实时取景帧前面带一段厂商图像信息头 */
    fun extractJpeg(payload: ByteArray?): ByteArray? {
        if (payload == null || payload.size < 4) return null
        var start = -1
        for (i in 0 until payload.size - 1) {
            if ((payload[i].toInt() and 0xFF) == 0xFF && (payload[i + 1].toInt() and 0xFF) == 0xD8) {
                start = i; break
            }
        }
        if (start < 0) return null
        var end = payload.size
        for (i in start + 2 until payload.size - 1) {
            if ((payload[i].toInt() and 0xFF) == 0xFF && (payload[i + 1].toInt() and 0xFF) == 0xD9) {
                end = i + 2; break
            }
        }
        return payload.copyOfRange(start, end)
    }

    /** PTP 数据集顺序读取游标 */
    private class Cursor(private val b: ByteArray) {
        private var pos = 0
        fun remaining(): Int = b.size - pos
        fun u8(): Int = if (pos + 1 <= b.size) (b[pos++].toInt() and 0xFF) else 0
        fun u16(): Int {
            if (pos + 2 > b.size) return 0
            val v = (b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2; return v
        }
        fun u32(): Long {
            if (pos + 4 > b.size) return 0
            val v = (u16().toLong()) or ((u16().toLong()) shl 16)
            return v
        }
        /** u32 count + N 个元素；sixteenBitItems=true 时元素为 u16（PTP DeviceInfo 标准） */
        fun array(sixteenBitItems: Boolean): List<Int> {
            val n = u32().toInt()
            if (n < 0 || n > 4096) return emptyList()
            return (0 until n).map { if (sixteenBitItems) u16() else u32().toInt() }
        }
        fun string(): String {
            // PTP String = u8 count（**含结尾 null**）+ count 个 UTF-16LE 字符。
            // 之前只读 count-1 个，漏掉结尾 null 的 2 字节，导致后面 5 个数组整体前移 2 字节：
            // ops count 被读成巨大值→空列表，Manufacturer/Model 正好落到 OperationsSupported
            // 数组里（0x1014/0x1015/0x90C2 被当成缅甸文/CJK 显示）。
            val count = u8()
            if (count <= 0) return ""
            if (pos + count * 2 > b.size) {
                pos = b.size
                return ""
            }
            val sb = StringBuilder()
            repeat(count) { i ->
                val c = u16()
                if (i < count - 1 && c != 0) sb.append(c.toChar())
            }
            return sb.toString()
        }

        /** 按 PTP 数据类型取一个值（返回原始小端字节） */
        fun value(type: Int): ByteArray {
            val size = when (type) {
                DT_INT8, DT_UINT8 -> 1
                DT_INT16, DT_UINT16 -> 2
                DT_INT32, DT_UINT32 -> 4
                DT_INT64, DT_UINT64 -> 8
                DT_STRING -> {
                    // 同 string()：count 含结尾 null，必须走满 count*2 字节
                    val count = u8()
                    if (count <= 0) return byteArrayOf(0)
                    val bytes = ByteArray(count * 2)
                    for (i in bytes.indices) bytes[i] = u8().toByte()
                    return bytes
                }
                else -> 4
            }
            if (pos + size > b.size) return ByteArray(size)
            val out = b.copyOfRange(pos, pos + size)
            pos += size
            return out
        }
    }

    // ---- 属性读写 ----

    /**
     * 0x90CA GetVendorPropCodes：返回尼康机身真实支持的 vendor 属性码列表（u16 数组）。
     * DSLR Control+ 在 OpenSession 后第一件事就是读它，之后只对这个列表里的属性发 GetDevicePropDesc。
     */
    @Synchronized
    fun getVendorPropCodes(): IntArray {
        // 握手关键数据，给 5s（不是属性探测的 1.5s）：DSLR Control+ 读这一步用 10s。
        val r = transaction(OC_NIKON_GET_VENDOR_PROPS, expectDataIn = true, timeoutMs = 5000)
        note("90CA-vendorProps", r)
        if (!r.ok || r.data == null || r.data!!.isEmpty()) return intArrayOf()
        val d = r.data!!
        val out = ArrayList<Int>()
        // 数据集格式（对齐 DSLR Control+ 的 PacketUtil.readU16Array）：
        // u32 count，随后 count 个 u16 属性码。以前从第 0 字节直接按 u16 读，
        // 会把 count 的低 16 位当成第一个属性码，导致整张列表错位。
        val count = if (d.size >= 4) {
            ByteBuffer.wrap(d, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(0, 4096)
        } else 0
        var i = 4
        var read = 0
        while (i + 1 < d.size && (count == 0 || read < count)) {
            val v = (d[i].toInt() and 0xFF) or ((d[i + 1].toInt() and 0xFF) shl 8)
            if (v != 0) out += v
            i += 2
            read++
        }
        return out.toIntArray()
    }

    /** 读属性描述：类型、只读、当前值、枚举/范围 */
    @Synchronized
    fun getDevicePropDesc(code: Int, timeoutMs: Int = PROP_TIMEOUT): PropDesc? {
        val r = transaction(OC_GET_DEVICE_PROP_DESC, intArrayOf(code), expectDataIn = true, timeoutMs = timeoutMs)
        note("1014-desc-${codeHex(code)}", r)
        if (!r.ok || r.data == null) {
            Log.w(TAG, "GetDevicePropDesc ${codeHex(code)} -> ${rcName(r.code)}")
            return null
        }
        val d = r.data
        // 最小结构 = prop(2)+datatype(2)+getSet(1)+default(1)+current(1)，UINT8 属性只有 7 字节
        if (d.size < 7) return null
        val cur = Cursor(d)
        val prop = cur.u16()
        val dataType = cur.u16()
        val getSet = cur.u8()
        val defaultRaw = cur.value(dataType)
        val currentRaw = cur.value(dataType)
        val formFlag = if (cur.remaining() > 0) cur.u8() else 0
        var enums = emptyList<ByteArray>()
        var rmin: ByteArray? = null
        var rmax: ByteArray? = null
        var rstep: ByteArray? = null
        // PTP(PIMA 15740) DevicePropDesc 的 FormFlag：0x00=None, **0x01=Range, 0x02=Enumeration**。
        // 之前两者写反了：快门实际是 Range，min 的低 16 位被当成「枚举个数」所以只得到 2 个值；
        // ISO 实际是 Enumeration，被当成 Range 读所以一个合法值都没有 → 写入非法值被机身拒绝。
        when (formFlag) {
            0x01 -> { // Range: min / max / step
                rmin = cur.value(dataType)
                rmax = cur.value(dataType)
                rstep = cur.value(dataType)
            }
            0x02 -> { // Enumeration: u16 count + N 个值
                val n = cur.u16()
                enums = (0 until minOf(n, 256)).map { cur.value(dataType) }
            }
        }
        synchronized(propDescInfo) {
            propDescInfo[code] = "dt=0x%04X form=0x%02X enums=%d cur=%s".format(
                dataType, formFlag, enums.size,
                (currentRaw ?: ByteArray(0)).joinToString("") { "%02X".format(it) }
            )
        }
        return PropDesc(prop, dataType, getSet == 0x00, defaultRaw, currentRaw, enums, rmin, rmax, rstep)
    }

    @Synchronized
    fun getDevicePropValue(code: Int, timeoutMs: Int = PROP_TIMEOUT): ByteArray? {
        val r = transaction(OC_GET_DEVICE_PROP_VALUE, intArrayOf(code), expectDataIn = true, timeoutMs = timeoutMs)
        note("1015-value-${codeHex(code)}", r)
        return if (r.ok) r.data else null
    }

    @Synchronized
    fun setDevicePropValue(code: Int, raw: ByteArray): Boolean {
        val r = transaction(OC_SET_DEVICE_PROP_VALUE, intArrayOf(code), dataOut = raw)
        return r.ok.also {
            if (!it) Log.w(TAG, "SetDevicePropValue ${codeHex(code)} -> ${rcName(r.code)}")
        }
    }

    /**
     * 尼康很多机型（含 D610）对 GetDevicePropDesc 返回 0x2002，
     * 但 GetDevicePropValue 仍能读。描述失败时按已知类型兜底，保证界面能显示参数。
     */
    @Synchronized
    fun getDeviceProp(code: Int, timeoutMs: Int = PROP_TIMEOUT): PropDesc? {
        getDevicePropDesc(code, timeoutMs)?.let { return it }
        val raw = getDevicePropValue(code, timeoutMs) ?: return null
        val type = guessDataType(code)
        return PropDesc(code, type, false, raw, raw)
    }

    private fun guessDataType(code: Int): Int = when (code) {
        DPC_EXPOSURE_INDEX -> DT_UINT16
        DPC_BATTERY_LEVEL -> DT_UINT8
        DPC_FNUMBER, DPC_EXPOSURE_TIME, DPC_EXPOSURE_BIAS -> DT_UINT32
        else -> DT_UINT32
    }

    // ---- 数值编解码辅助（供 UI 层读写光圈/快门/ISO） ----

    fun uint16(value: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(value.toShort()).array()

    fun uint32(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(value).array()

    /** 光圈是 16.16 定点有理数，如 f/2.8 -> 280 (0x0118) 需按 16.16 编码为 2.8*65536 */
    fun rational1632(numerator: Int, denominator: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt((numerator.toLong() * 65536 / denominator).toInt()).array()

    fun toUInt16(raw: ByteArray?): Int = if (raw != null && raw.size >= 2)
        (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8) else 0

    fun toUInt32(raw: ByteArray?): Int = if (raw != null && raw.size >= 4)
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).int else 0

    /** 光圈 16.16 -> 浮点显示 */
    fun fnumberText(raw: ByteArray?): String {
        if (raw == null || raw.size < 4) return "—"
        val fixed = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).int
        val f = fixed / 65536.0
        return if (f > 0) "f/%.1f".format(f) else "—"
    }

    /** 曝光时间：PTP 可能是 u32 毫秒，也可能是字符串（如 "1/250"） */
    fun exposureText(raw: ByteArray?, dataType: Int): String {
        if (raw == null || raw.isEmpty()) return "—"
        if (dataType == DT_STRING) {
            val sb = StringBuilder()
            var i = 0
            while (i + 1 < raw.size) {
                val c = (raw[i].toInt() and 0xFF) or ((raw[i + 1].toInt() and 0xFF) shl 8)
                if (c != 0) sb.append(c.toChar())
                i += 2
            }
            return sb.toString().ifBlank { "—" }
        }
        val v = toUInt32(raw)
        return when {
            // 尼康机身常把 0xFFFFFFFF/-1 当作"当前值未就绪/不支持"返回，不是真的 B 门。
            // 真机实测 shoot 前读到该值会误导用户，统一按"无数据"处理。
            v == 0xFFFFFFFF.toInt() || v == -1 -> "—"
            v <= 0 -> "—"
            v < 1000 -> "%dms".format(v)
            else -> "%.1fs".format(v / 1000.0)
        }
    }

    /** 尼康 0xD100 快门属性：高 16 位分子，低 16 位分母 */
    fun nikonShutterText(raw: ByteArray?): String {
        val v = toUInt32(raw)
        // 同上：0xFFFFFFFF 多为"无数据/未就绪"，按 — 处理，不再误显示 B 门
        if (v == 0 || v == -1 || v == 0xFFFFFFFF.toInt()) return "—"
        val n = (v ushr 16) and 0xFFFF
        val d = v and 0xFFFF
        if (d == 0) return "—"
        return if (n == 1) "1/%ds".format(d) else "%d/%ds".format(n, d)
    }

    // ---- 能力查询：快门范围 / ISO 列表（供 UI 防呆与选择） ----

    /** 把属性原始值换算成秒。支持尼康 0xD100 分子/分母、标准 0x500D 毫秒、以及 "1/8000" 字符串。 */
    private fun shutterRawToSeconds(raw: ByteArray?, code: Int, dataType: Int): Double? {
        if (raw == null || raw.isEmpty()) return null
        if (dataType == DT_STRING) {
            val s = StringBuilder()
            var i = 0
            while (i + 1 < raw.size) {
                val c = (raw[i].toInt() and 0xFF) or ((raw[i + 1].toInt() and 0xFF) shl 8)
                if (c != 0) s.append(c.toChar())
                i += 2
            }
            val txt = s.toString().trim()
            if (txt.contains("/")) {
                val p = txt.split("/")
                val num = p[0].toDoubleOrNull() ?: return null
                val den = p.getOrNull(1)?.toDoubleOrNull() ?: return null
                return if (den > 0) num / den else null
            }
            return txt.toDoubleOrNull()?.let { if (it > 1000) it / 1000.0 else it }
        }
        val v = toUInt32(raw)
        if (v == 0 || v == -1 || v == 0xFFFFFFFF.toInt()) return null // B 门/无效，不参与最小快门比较
        return if (code == DP_NIKON_SHUTTER) {
            val n = (v ushr 16) and 0xFFFF
            val d = v and 0xFFFF
            if (n > 0 && d > 0) n.toDouble() / d else null
        } else {
            // 标准 0x500D：单位毫秒
            v.toDouble() / 1000.0
        }
    }

    /**
     * 读取相机支持的最小/最大快门（秒）。
     * 尼康机身常拒绝 Desc，读不到时用 D610 机型默认值 1/8000s 兜底，source 会标明来源。
     */
    @Synchronized
    fun shutterRangeSeconds(): ShutterRange {
        cachedShutterRange?.let { return it }
        val candidates = ArrayList<Double>()
        var source = "相机属性"
        val d100 = runCatching { getDevicePropDesc(DP_NIKON_SHUTTER) }.getOrNull()
        if (d100 != null) {
            d100.enumValues.mapNotNull { shutterRawToSeconds(it, DP_NIKON_SHUTTER, d100.dataType) }
                .forEach { candidates += it }
            shutterRawToSeconds(d100.rangeMin, DP_NIKON_SHUTTER, d100.dataType)?.let { candidates += it }
            shutterRawToSeconds(d100.rangeMax, DP_NIKON_SHUTTER, d100.dataType)?.let { candidates += it }
        }
        val std = runCatching { getDevicePropDesc(DPC_EXPOSURE_TIME) }.getOrNull()
        if (std != null) {
            std.enumValues.mapNotNull { shutterRawToSeconds(it, DPC_EXPOSURE_TIME, std.dataType) }
                .forEach { candidates += it }
            shutterRawToSeconds(std.rangeMin, DPC_EXPOSURE_TIME, std.dataType)?.let { candidates += it }
            shutterRawToSeconds(std.rangeMax, DPC_EXPOSURE_TIME, std.dataType)?.let { candidates += it }
        }
        val valid = candidates.filter { it > 0 && it < 100.0 }.distinct().sorted()
        val result = if (valid.isNotEmpty()) {
            ShutterRange(valid.first(), valid.last(), source)
        } else {
            // 兜底：D610 最快 1/8000s、最慢 30s。明确标注非相机读取，避免误判。
            ShutterRange(1.0 / 8000.0, 30.0, if (isNikonCamera) "机型默认(D610 1/8000s)" else "通用默认")
        }
        cachedShutterRange = result
        return result
    }

    /** ISO 支持列表；读不到时给 D610 常用档位兜底。 */
    @Synchronized
    fun isoValues(): List<Int> {
        cachedIsoValues?.let { return it }
        val out = LinkedHashSet<Int>()
        val std = runCatching { getDevicePropDesc(DPC_EXPOSURE_INDEX, 3000) }.getOrNull()
        if (std != null && std.enumValues.isNotEmpty()) {
            std.enumValues.forEach { raw ->
                val v = if (std.dataType == DT_UINT16) toUInt16(raw) else toUInt32(raw)
                if (v in 25..1024000) out += v
            }
        }
        // 0xD11F 在 D610 上实测返回 0x2005，不在 vendor 表里就别再空等一个超时
        if (DP_NIKON_ISO in vendorPropCodes) {
            val nikon = runCatching { getDevicePropDesc(DP_NIKON_ISO, 3000) }.getOrNull()
            if (nikon != null && nikon.enumValues.isNotEmpty()) {
                nikon.enumValues.forEach { raw ->
                    val v = if (nikon.dataType == DT_UINT16) toUInt16(raw) else toUInt32(raw)
                    if (v in 25..1024000) out += v
                }
            }
        }
        val cur = getDevicePropValue(DPC_EXPOSURE_INDEX)?.let {
            if (it.size >= 4) toUInt32(it) else toUInt16(it)
        }
        if (cur != null && cur in 25..1024000) out += cur
        val result = if (out.isNotEmpty()) out.sorted() else {
            // D610 原生 ISO 100–6400，扩展至 25600
            listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200)
        }
        cachedIsoValues = result
        return result
    }

    /** 用户输入的秒数 -> 尼康 0xD100 原始值（分子<<16|分母），用有理数近似，避免 0.000125 这种浮点失真 */
    private fun secondsToNikonShutterRaw(sec: Double): Int {
        if (sec <= 0) return -1 // B 门
        var num = 1.0
        var den = 1.0 / sec
        // 限制到 16 位可表示范围，并取最接近的整数
        if (den > 65535.0) {
            val scale = den / 65535.0
            num = (num * scale).let { if (it < 1.0) 1.0 else kotlin.math.round(it) }
            den = 65535.0
        } else {
            den = kotlin.math.round(den)
        }
        val n = num.toInt().coerceIn(1, 65535)
        val d = den.toInt().coerceIn(1, 65535)
        return ((n and 0xFFFF) shl 16) or (d and 0xFFFF)
    }

    /** 用户输入的秒数 -> 标准 0x500D 毫秒值 */
    private fun secondsToPtpShutterRaw(sec: Double): Int {
        if (sec <= 0) return -1
        return kotlin.math.round(sec * 1000.0).toInt().coerceIn(1, Int.MAX_VALUE)
    }

    /** 从 GetDevicePropDesc 读取快门/ISO 的合法枚举值并缓存（尼康只接受列表里的值）。 */
    @Synchronized
    fun loadEnumValues() {
        if (!isNikonCamera) return
        val sd = runCatching { getDevicePropDesc(DP_NIKON_SHUTTER) }.getOrNull()
        if (sd != null) {
            shutterEnumValues = sd.enumValues.map { toUInt32(it) }.filter { it != 0 && it != -1 }
            // Range(0x01) 属性不能把 min/max 当成「只有两个合法值」——Range 允许中间任意值，
            // 这样塞进去会让快门只能选最快/最慢两档。范围交给 shutterRangeSeconds() 处理。
        }
        if (shutterEnumValues.isEmpty()) {
            val sd2 = runCatching { getDevicePropDesc(DPC_EXPOSURE_TIME) }.getOrNull()
            if (sd2 != null) shutterEnumValues = sd2.enumValues.map { toUInt32(it) }.filter { it > 0 }
        }
        val id = runCatching { getDevicePropDesc(DPC_EXPOSURE_INDEX) }.getOrNull()
        if (id != null) {
            isoEnumValues = id.enumValues.map {
                if (id.dataType == DT_UINT16) toUInt16(it) else toUInt32(it)
            }.filter { it in 25..1024000 }
        }
        Log.i(TAG, "Nikon enums: shutter=${shutterEnumValues.size} iso=${isoEnumValues.size}")
    }

    /** 尼康快门原始值 (num<<16)|den -> 秒 */
    private fun shutterRawToSec(v: Int): Double {
        val n = (v ushr 16) and 0xFFFF
        val d = v and 0xFFFF
        return if (n > 0 && d > 0) n.toDouble() / d else (v.toDouble() / 1000.0)
    }

    /** 用户秒数 -> 缓存枚举里最接近的合法快门原始值；无枚举时用有理数编码兜底。 */
    private fun shutterValueFor(sec: Double): Int {
        val raw = secondsToNikonShutterRaw(sec)
        if (shutterEnumValues.isEmpty()) return raw
        return shutterEnumValues.minByOrNull { kotlin.math.abs(shutterRawToSec(it) - sec) } ?: raw
    }

    /** 按 PTP DataType 编码属性值。尼康对长度极敏感：类型不符会直接 STALL bulk OUT。 */
    private fun encodePropValue(dataType: Int, value: Int): ByteArray = when (dataType) {
        DT_INT8, DT_UINT8 -> byteArrayOf(value.toByte())
        DT_INT16, DT_UINT16 -> uint16(value)
        DT_INT64, DT_UINT64 -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(value.toLong()).array()
        else -> uint32(value)
    }

    private fun decodePropValue(dataType: Int, raw: ByteArray?): Int = when (dataType) {
        DT_INT8, DT_UINT8 -> if (raw != null && raw.isNotEmpty()) raw[0].toInt() and 0xFF else 0
        DT_INT16, DT_UINT16 -> toUInt16(raw)
        else -> toUInt32(raw)
    }

    /**
     * 安全写属性：先读 DevicePropDesc 拿机身真实 DataType 和合法枚举，
     * 从枚举里挑评分最低的值，按 DataType 编码，**只发一次** SetDevicePropValue。
     *
     * 之前把任意整数硬塞进只接受枚举的属性，机身会拒收并 STALL bulk OUT 端点；
     * 端点一 halt，后面所有命令（包括实时预览）都写不进去。
     */
    @Synchronized
    private fun writePropSmart(code: Int, desiredRaw: Int, score: (Int) -> Double): Boolean {
        val desc = runCatching { getDevicePropDesc(code, 3000) }.getOrNull()
        val dt = desc?.dataType ?: guessDataType(code)
        val enums = desc?.enumValues?.map { decodePropValue(dt, it) }
            ?.filter { it != 0 && it != -1 } ?: emptyList()
        val target = if (enums.isNotEmpty()) enums.minByOrNull { score(it) } ?: desiredRaw else desiredRaw
        val bytes = encodePropValue(dt, target)
        val r = transaction(OC_SET_DEVICE_PROP_VALUE, intArrayOf(code), dataOut = bytes)
        lastWriteInfo = "0x%04X 期望=$desiredRaw → 写入=$target dt=0x%04X bytes=${bytes.size} 枚举=${enums.size} resp=0x%04X %s".format(
            code, dt, r.code and 0xFFFF, rcName(r.code)
        )
        note("1016-set-${codeHex(code)}", r)
        Log.i(TAG, "writePropSmart: $lastWriteInfo")
        return r.ok
    }

    /** 写入快门（秒）。0xD100 用机身枚举里的合法有理数；不支持时退回标准 0x500D。 */
    @Synchronized
    fun setShutterSeconds(sec: Double): Boolean {
        val wanted = shutterValueFor(sec)
        if (isNikonCamera && writePropSmart(DP_NIKON_SHUTTER, wanted) { v ->
                kotlin.math.abs(shutterRawToSec(v) - sec)
            }) return true
        val ms = secondsToPtpShutterRaw(sec)
        return writePropSmart(DPC_EXPOSURE_TIME, ms) { v -> kotlin.math.abs(v / 1000.0 - sec) }
    }

    /** 写入 ISO。标准 0x500F 优先；0xD11F 在 D610 上实测 0x2005，只在 vendor 表确认存在时才试。 */
    @Synchronized
    fun setIso(iso: Int): Boolean {
        if (writePropSmart(DPC_EXPOSURE_INDEX, iso) { v -> kotlin.math.abs(v - iso).toDouble() }) return true
        if (isNikonCamera && DP_NIKON_ISO in vendorPropCodes) {
            return writePropSmart(DP_NIKON_ISO, iso) { v -> kotlin.math.abs(v - iso).toDouble() }
        }
        return false
    }

    /**
     * 曝光模式：仅在机身确认支持对应属性时才写，值 1=Manual（PTP 标准里 2 是程序自动）。
     * 不再作为写入快门/ISO 的前置动作——盲目写 0xD120 是之前 STALL 端点的主要来源。
     */
    @Synchronized
    fun setManualExposure(): Boolean {
        if (!isNikonCamera) return false
        val code = if (DP_NIKON_EXPOSURE_PROGRAM in vendorPropCodes)
            DP_NIKON_EXPOSURE_PROGRAM else DPC_EXPOSURE_PROGRAM_MODE
        return writePropSmart(code, 1) { v -> kotlin.math.abs(v - 1).toDouble() }
    }

    // ---- 存储位置：相机 SD 卡 / 传手机 ----

    enum class StorageTarget { CAMERA_SD, PHONE }

    /**
     * 按要求拍摄。CAMERA_SD：存相机卡；PHONE：先拍到相机 SDRAM，稍后用 downloadNewObjects 取回。
     * param1 = 0xFFFFFFFF 不预对焦；param2 = 0 存卡 / 1 存 SDRAM。
     */
    @Synchronized
    fun captureTo(target: StorageTarget): Response {
        // 对照 DSLR Control+ 实测：普通拍照发标准 0x100E InitiateCapture，不发 0x90C2。
        // 只在「存手机」时才切记录介质到 SDRAM；存相机卡时完全不写 0xD10B——
        // 那是一条 data-out 写命令，失败会 STALL bulk OUT，反而把拍照搞坏。
        if (isNikonCamera && target == StorageTarget.PHONE) {
            setDevicePropValue(DP_NIKON_RECORDING_MEDIA, uint16(2))
        }
        val attempts = ArrayList<Response>(4)
        attempts.add(transaction(OC_INITIATE_CAPTURE, intArrayOf()))
        if (!attempts.last().ok) {
            attempts.add(transaction(OC_NIKON_CAPTURE_REC_MEDIA,
                intArrayOf(0xFFFFFFFF.toInt(), if (target == StorageTarget.PHONE) 1 else 0)))
        }
        if (!attempts.last().ok) {
            attempts.add(transaction(OC_NIKON_CAPTURE, intArrayOf(0)))
        }
        if (attempts.last().ok) {
            // 机身写卡需要一点时间，稍等后轮询事件把新照片句柄记下来，供拍后预览直接用
            runCatching { Thread.sleep(300) }
            runCatching { pollNewObjectHandles() }
            return attempts.last()
        }
        val last = attempts.last()
        return Response(last.code, IntArray(attempts.size) { attempts[it].code }, last.data, last.tid)
    }

    /** 列出相机里的图片对象句柄（0x1007）。先试「全部存储」，失败再按具体 StorageID 查。 */
    @Synchronized
    fun listObjectHandles(): List<Int> {
        val all = queryObjectHandles(0xFFFFFFFF.toInt())
        if (all.isNotEmpty()) return all
        // 有些机身不接受 0xFFFFFFFF 作为 StorageID，需先 0x1004 枚举再逐个查
        for (sid in storageIds()) {
            val h = queryObjectHandles(sid)
            if (h.isNotEmpty()) return h
        }
        return emptyList()
    }

    private fun storageIds(): List<Int> {
        val r = transaction(OC_GET_STORAGE_IDS, expectDataIn = true, timeoutMs = 5000)
        val d = r.data ?: return emptyList()
        if (d.size < 4) return emptyList()
        val n = toUInt32(d.copyOfRange(0, 4)).coerceIn(0, 64)
        return (0 until minOf(n, (d.size - 4) / 4)).map {
            ByteBuffer.wrap(d, 4 + it * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
    }

    private fun queryObjectHandles(storageId: Int): List<Int> {
        // 参数：StorageID, ObjectFormatCode(0=全部), AssociationHandle(0xFFFFFFFF=全部)
        val r = transaction(
            OC_GET_OBJECT_HANDLES,
            intArrayOf(storageId, 0, 0xFFFFFFFF.toInt()),
            expectDataIn = true, timeoutMs = 5000
        )
        if (!r.ok || r.data == null || r.data!!.size < 4) return emptyList()
        val d = r.data!!
        val n = toUInt32(d.copyOfRange(0, 4))
        if (n <= 0 || n > 10000) return emptyList()
        val out = ArrayList<Int>(n)
        for (i in 0 until minOf(n, (d.size - 4) / 4)) {
            out += ByteBuffer.wrap(d, 4 + i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
        return out
    }

    /**
     * 0x90C7 GetEvent：尼康拍照后靠 ObjectAdded 事件报告新照片句柄。
     * 对照 DSLR Control+ 的 NikonEventCheckCommand.decodeData：
     *   u16 count，随后 count 组 { u16 eventCode, u32 value }；
     *   0x4002=ObjectAdded / 0x400D=CaptureComplete，value 就是对象句柄。
     * 在 D610 的 PC 模式下 GetObjectHandles 常常返回空，事件才是可靠路径。
     */
    @Synchronized
    fun pollNewObjectHandles(): List<Int> {
        val r = transaction(OC_NIKON_GET_EVENT, expectDataIn = true, timeoutMs = 2500)
        val d = r.data ?: return emptyList()
        if (d.size < 2) return emptyList()
        val bb = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.short.toInt() and 0xFFFF
        if (count <= 0 || count > 256) return emptyList()
        val out = ArrayList<Int>()
        var i = 0
        while (i < count && bb.remaining() >= 6) {
            val ev = bb.short.toInt() and 0xFFFF
            val value = bb.int
            if (ev == 0x4002 || ev == 0x400D || ev == 0xC101 || ev == 0xC102) {
                if (value > 0) out += value
            }
            i++
        }
        if (out.isNotEmpty()) {
            recentObjectHandles.addAll(out)
            while (recentObjectHandles.size > 16) recentObjectHandles.removeAt(0)
        }
        return out
    }

    /** 候选句柄：事件上报的新照片优先，其次相机对象枚举（都是最新在前） */
    private fun candidateHandles(): List<Int> {
        runCatching { pollNewObjectHandles() }
        val all = LinkedHashSet<Int>()
        all.addAll(recentObjectHandles.reversed())
        all.addAll(listObjectHandles().reversed())
        return all.toList()
    }

    /** 单个句柄取图：全图 → 尼康 0x90C4 大缩略图 → 标准 0x100A，多级回退保证至少出图 */
    private fun bytesForHandle(h: Int, full: Boolean): ByteArray? {
        if (full) {
            val b = getObject(h)
            if (b != null && b.size > 1024) {
                val isJpeg = b.size > 2 &&
                    (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xFF) == 0xD8
                return if (isJpeg) b else extractJpeg(b) ?: b
            }
        }
        if (isNikonCamera) {
            val big = transaction(OC_NIKON_GET_LARGE_THUMB, intArrayOf(h), expectDataIn = true, timeoutMs = 5000)
            val bd = big.data
            if (big.ok && bd != null && bd.size > 256) return extractJpeg(bd) ?: bd
        }
        val std = transaction(OC_GET_THUMB, intArrayOf(h), expectDataIn = true, timeoutMs = 5000)
        val sd = std.data
        if (std.ok && sd != null && sd.size > 256) return extractJpeg(sd) ?: sd
        return null
    }

    /** 取相机里最新一张照片的 JPEG 字节，用于「拍后预览」 */
    @Synchronized
    fun latestPhotoBytes(): ByteArray? {
        for (h in candidateHandles().take(8)) {
            val b = bytesForHandle(h, full = true)
            if (b != null && b.size > 1024) return b
        }
        return null
    }

    /** 读取一个对象（JPEG）的原始字节（0x1009 GetObject）。全尺寸照片较大，给足超时。 */
    @Synchronized
    fun getObject(handle: Int): ByteArray? {
        val r = transaction(OC_GET_OBJECT, intArrayOf(handle), expectDataIn = true, timeoutMs = 25000)
        return if (r.ok) r.data else null
    }

    /** 快速取一张缩略图（先出图，再后台换全图） */
    @Synchronized
    fun latestThumbBytes(): ByteArray? {
        for (h in candidateHandles().take(8)) {
            val b = bytesForHandle(h, full = false)
            if (b != null && b.size > 256) return b
        }
        return null
    }

    /**
     * 取回 newestCount 张新照片到指定目录（用于"存手机"）。
     * 返回保存的文件绝对路径列表。
     */
    @Synchronized
    fun downloadNewObjects(dir: java.io.File, newestCount: Int): List<String> {
        val handles = candidateHandles()
        if (handles.isEmpty()) return emptyList()
        val take = handles.take(newestCount.coerceAtLeast(1).coerceAtMost(handles.size))
        val saved = ArrayList<String>()
        dir.mkdirs()
        for (h in take) {
            val jpg = getObject(h) ?: continue
            if (jpg.size < 64) continue
            val name = "DSC_%04d_%d.jpg".format(h and 0xFFFF, System.currentTimeMillis() / 1000)
            val f = java.io.File(dir, name)
            runCatching { f.writeBytes(jpg) }.onSuccess { saved += f.absolutePath }
        }
        return saved
    }

    // ---- 相机操作 ----

    /** 0x90C2(1)=电脑控制模式，0x90C2(0)=交还相机。实测尼康机身进入后快门/参数指令才可用。 */
    @Synchronized
    fun setNikonPcMode(enable: Boolean): Response {
        if (!isNikonCamera) return Response(RC_OK, intArrayOf(), null)
        val r = transaction(OC_NIKON_CHANGE_CAMERA_MODE, intArrayOf(if (enable) 1 else 0))
        note("90C2-mode-${if (enable) 1 else 0}", r)
        if (r.ok) nikonControlMode = if (enable) 1 else 0
        return r
    }

    /**
     * 真机 D610 必须在电脑控制模式下才接受快门/属性指令。
     * 每次拍摄/参数操作前确保已发 0x90C2(1)（用 nikonControlMode 去重，避免重复发）。
     * 断开连接时发 0x90C2(0) 交还相机。
     */
    @Synchronized
    private fun ensureNikonPc() {
        if (isNikonCamera && nikonControlMode != 1) setNikonPcMode(true)
    }

    @Synchronized
    fun getDeviceReady(): Response = transaction(OC_NIKON_GET_DEVICE_READY)

    /**
     * 触发快门。按真机兼容性依次尝试：
     * 1) 尼康 0x9207(0xFFFFFFFF, 0)：不预对焦、存卡 —— DSLR Control+ 用的同类路径
     * 2) 标准 0x100E InitiateCapture
     * 3) 尼康 0x90C0(0) 拍到 SDRAM
     * 4) 尼康 0x90CB 自动对焦后拍到 SDRAM
     * 全部失败时把每次的响应码放进 params，便于诊断。
     */
    @Synchronized
    fun initiateCapture(): Response {
        ensureNikonPc()
        val attempts = ArrayList<Response>(4)
        attempts.add(transaction(OC_NIKON_CAPTURE_REC_MEDIA, intArrayOf(0xFFFFFFFF.toInt(), 0)))
        if (attempts.last().ok) return attempts.last()
        attempts.add(transaction(OC_INITIATE_CAPTURE, intArrayOf()))
        if (attempts.last().ok) return attempts.last()
        attempts.add(transaction(OC_NIKON_CAPTURE, intArrayOf(0)))
        if (attempts.last().ok) return attempts.last()
        attempts.add(transaction(OC_NIKON_AF_CAPTURE_SDRAM, intArrayOf()))
        if (attempts.last().ok) return attempts.last()
        val last = attempts.last()
        return Response(last.code, IntArray(attempts.size) { attempts[it].code }, last.data, last.tid)
    }

    /** 直接走尼康存卡拍摄（不预对焦） */
    @Synchronized
    fun captureToCard(): Response {
        ensureNikonPc()
        return transaction(OC_NIKON_CAPTURE_REC_MEDIA, intArrayOf(0xFFFFFFFF.toInt(), 0))
    }

    @Synchronized
    fun autoFocus(): Response {
        ensureNikonPc()
        return transaction(OC_NIKON_AF_DRIVE)
    }

    @Synchronized
    fun startLiveView(): Response {
        ensureNikonPc()
        return transaction(OC_NIKON_START_LIVE_VIEW)
    }

    @Synchronized
    fun endLiveView(): Response = transaction(OC_NIKON_END_LIVE_VIEW)

    /** 取一帧实时取景 JPEG（去掉 12 字节数据容器头） */
    @Synchronized
    fun getLiveViewFrame(): ByteArray? {
        val r = transaction(OC_NIKON_GET_LIVE_VIEW_IMG, expectDataIn = true)
        return if (r.ok) r.data else null
    }

    /** 轮询尼康事件（0x90C7），返回事件数据 */
    @Synchronized
    fun pollEvents(): ByteArray? {
        val r = transaction(OC_NIKON_GET_EVENT, expectDataIn = true)
        return if (r.ok) r.data else null
    }

    /** 汇总一屏可读状态（在后台线程调用） */
    @Synchronized
    fun cameraStatus(): CameraStatus {
        if (!isConnected) {
            return CameraStatus(false, "", info, 0, "—", "—", "—", lastError.ifBlank { "未连接" })
        }
        ensureNikonPc()
        // 尼康机身对 GetDevicePropDesc 基本都拒绝，直接读 Value，省掉一半无效等待。
        // 非尼康机型仍走 Desc（能拿到数据类型，解析更准）。
        val batteryRaw = getDevicePropValue(DPC_BATTERY_LEVEL)
        val battery = batteryRaw?.let { if (it.size >= 4) toUInt32(it) else toUInt16(it) } ?: 0

        val shutterRaw: ByteArray?
        val apertureRaw: ByteArray?
        val isoRaw: ByteArray?
        if (isNikonCamera) {
            shutterRaw = getDevicePropValue(DPC_EXPOSURE_TIME)
            apertureRaw = getDevicePropValue(DPC_FNUMBER)
            isoRaw = getDevicePropValue(DPC_EXPOSURE_INDEX)
        } else {
            shutterRaw = getDeviceProp(DPC_EXPOSURE_TIME)?.currentRaw
            apertureRaw = getDeviceProp(DPC_FNUMBER)?.currentRaw
            isoRaw = getDeviceProp(DPC_EXPOSURE_INDEX)?.currentRaw
        }
        var shutter = exposureText(shutterRaw, DT_UINT32)
        if (shutter == "—") {
            val vendorShutter = getDevicePropValue(DP_NIKON_SHUTTER)
            val vendorText = nikonShutterText(vendorShutter)
            if (vendorText != "—") shutter = vendorText
        }
        val aperture = fnumberText(apertureRaw)
        val iso = if (isNikonCamera) {
            isoRaw?.let { toUInt16(it).takeIf { v -> v > 0 }?.toString() } ?: "—"
        } else {
            isoRaw?.let { toUInt16(it).takeIf { v -> v > 0 }?.toString() } ?: "—"
        }
        val name = info?.let { "${it.manufacturer} ${it.model}".trim() }.takeUnless { it.isNullOrBlank() }
            ?: "相机（%04X）".format(device?.vendorId ?: 0)
        val msg = if (infoReadOk) {
            if (isNikonCamera && nikonControlMode == 1) "已连接 · 尼康电脑控制" else "已连接"
        } else "已连接 · 设备信息未返回"
        return CameraStatus(true, name, info, battery, shutter, aperture, iso, msg)
    }

    /**
     * 原子快照：在一个同步块里串行读完参数、快门范围、ISO 列表。
     * UI 层必须用这个方法一次性刷新，不能把 cameraStatus()/shutterRangeSeconds()/isoValues()
     * 拆成多个并发协程——PTP 事务一旦交错，命令和响应错配，就会读到 B门/空参数等错乱值。
     */
    @Synchronized
    fun snapshot(): CameraSnapshot {
        // 枚举合法值第一次刷新时懒加载：连接握手阶段命令越少越稳，避免重蹈 15 秒轮询覆辙。
        if (!enumsLoaded) {
            enumsLoaded = true
            if (isNikonCamera) loadEnumValues()
        }
        val status = cameraStatus()
        val range = shutterRangeSeconds()
        val isos = isoValues()
        return CameraSnapshot(status, range, isos)
    }

    // ---- 诊断 ----

    /**
     * 不触发快门的协议探测。放在诊断报告里执行，用来确认相机到底支持哪些命令。
     * 每项都单独限时 1.2 秒，避免机身不回包时卡很久。
     */
    @Synchronized
    fun probe(): List<String> {
        val out = ArrayList<String>()
        if (!isConnected) return listOf("未连接，无法探测")
        fun run(label: String, block: () -> Response) {
            val r = block()
            note(label, r)
            out.add("%s -> 0x%04X %s payload=%dB".format(
                label, r.code and 0xFFFF, rcName(r.code), r.data?.size ?: 0
            ))
        }
        run("1001-deviceinfo") { transaction(OC_GET_DEVICE_INFO, expectDataIn = true, timeoutMs = 2000) }
        run("1004-storageids") { transaction(OC_GET_STORAGE_IDS, expectDataIn = true, timeoutMs = 2000) }
        // 不再重复写 90C2(1)：相机已在 PC 模式时重复发这条写命令既无信息量又有 STALL 风险
        run("90C8-ready") { transaction(OC_NIKON_GET_DEVICE_READY, timeoutMs = 2000) }
        run("1007-objecthandles") {
            transaction(OC_GET_OBJECT_HANDLES,
                intArrayOf(0xFFFFFFFF.toInt(), 0, 0xFFFFFFFF.toInt()),
                expectDataIn = true, timeoutMs = 2000)
        }
        run("90CA-vendorprops") { transaction(OC_NIKON_GET_VENDOR_PROPS, expectDataIn = true, timeoutMs = 2000) }
        run("1014-desc-D100") {
            transaction(OC_GET_DEVICE_PROP_DESC, intArrayOf(DP_NIKON_SHUTTER), expectDataIn = true, timeoutMs = 2000)
        }
        run("1014-desc-500F") {
            transaction(OC_GET_DEVICE_PROP_DESC, intArrayOf(DPC_EXPOSURE_INDEX), expectDataIn = true, timeoutMs = 2000)
        }
        run("1014-desc-fnumber") {
            transaction(OC_GET_DEVICE_PROP_DESC, intArrayOf(DPC_FNUMBER), expectDataIn = true, timeoutMs = 2000)
        }
        run("1015-value-fnumber") {
            transaction(OC_GET_DEVICE_PROP_VALUE, intArrayOf(DPC_FNUMBER), expectDataIn = true, timeoutMs = 2000)
        }
        run("1015-value-iso") {
            transaction(OC_GET_DEVICE_PROP_VALUE, intArrayOf(DPC_EXPOSURE_INDEX), expectDataIn = true, timeoutMs = 2000)
        }
        run("1015-value-battery") {
            transaction(OC_GET_DEVICE_PROP_VALUE, intArrayOf(DPC_BATTERY_LEVEL), expectDataIn = true, timeoutMs = 2000)
        }
        run("D100-nikon-shutter") {
            transaction(OC_GET_DEVICE_PROP_VALUE, intArrayOf(DP_NIKON_SHUTTER), expectDataIn = true, timeoutMs = 2000)
        }
        run("90C7-getevent") { transaction(OC_NIKON_GET_EVENT, expectDataIn = true, timeoutMs = 2000) }
        return out
    }

    fun diagnosticText(): String = buildString {
        appendLine("PTP 相机诊断")
        appendLine("连接：" + if (isConnected) "已连接" else "未连接")
        appendLine("会话：${if (sessionId != 0) "0x%04X".format(sessionId) else "未打开"} · 下一个事务 TID=${transactionId.get()}")
        appendLine("设备信息：${if (infoReadOk) "已读取" else "未返回（不影响拍照尝试）"}")
        if (isNikonCamera) {
            appendLine("尼康电脑控制模式(90C2)：${if (nikonControlMode == 1) "已开启" else "未开启/未确认"}")
        }
        if (isNikonCamera) {
            appendLine("尼康 vendor 属性码(${vendorPropCodes.size})：${vendorPropCodes.take(30).joinToString(" ") { "0x%04X".format(it) }}")
            appendLine("快门枚举合法值(${shutterEnumValues.size})，ISO 枚举合法值(${isoEnumValues.size})")
        }
        connectedDevice?.let {
            appendLine("当前设备：VID %04X PID %04X 类${it.deviceClass} 子类${it.deviceSubclass}".format(it.vendorId, it.productId))
        }
        deviceInfo?.let {
            appendLine("厂商：${it.manufacturer}")
            appendLine("型号：${it.model}")
            appendLine("固件：${it.deviceVersion}")
            appendLine("序列号：${it.serialNumber}")
            appendLine("VendorExtensionID：${it.vendorExtensionId}  (${if (it.isNikon) "尼康" else "其他"})")
            appendLine("支持操作：${it.operations.size} 项，实时取景：${if (it.supportLiveView) "支持" else "不支持"}")
            appendLine("支持事件：${it.events.size} 项")
        }
        if (lastError.isNotBlank()) appendLine("最近错误：$lastError")
        appendLine("bulk IN 读取块：$packetInSize 字节（≥ 1 个 USB packet）")
        appendLine("最近读容器：$lastReadInfo")
        appendLine("最近 bulk 原始返回：$lastBulkError")
        appendLine("端点 halt 恢复次数：$haltRecoveries")
        if (lastWriteInfo.isNotBlank()) appendLine("最近一次写入：$lastWriteInfo")
        val descs = synchronized(propDescInfo) { propDescInfo.toList() }
        if (descs.isNotEmpty()) {
            appendLine("--- 属性描述（dt / form: 1=Range 2=Enum / 枚举数）---")
            descs.forEach { (c, s) -> appendLine("  ${codeHex(c)} $s") }
        }
        appendLine("事件上报的照片句柄(${recentObjectHandles.size})：" +
            recentObjectHandles.takeLast(5).joinToString(" ") { "0x%08X".format(it) })
        appendLine("--- 协议探测（不会触发快门）---")
        probe().forEach { appendLine(it) }
        appendLine("--- 最近握手 ---")
        synchronized(handshakeLog) {
            handshakeLog.takeLast(20).forEach { appendLine(it) }
        }
        val all = scan()
        appendLine("总线候选设备：${all.size} 个")
        all.forEach { d ->
            appendLine("  VID %04X PID %04X 类${d.deviceClass} 子类${d.deviceSubclass} 接口${d.interfaceCount}".format(d.vendorId, d.productId))
        }
    }.trimEnd()

    private fun codeHex(code: Int) = "0x%04X".format(code and 0xFFFF)

    private fun rcName(code: Int): String = when (code) {
        RC_OK -> "OK"
        RC_GENERAL_ERROR -> "GeneralError"
        RC_LOCAL_IO -> "USB传输失败(本地IO)"
        RC_SESSION_NOT_OPEN -> "SessionNotOpen"
        RC_INVALID_TRANSACTION -> "InvalidTransactionID"
        RC_OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
        RC_PARAMETER_NOT_SUPPORTED -> "ParameterNotSupported"
        RC_DEVICE_BUSY -> "DeviceBusy"
        RC_SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
        RC_INVALID_PARAMETER -> "InvalidParameter"
        RC_NIKON_SHUTTER_OPEN -> "NikonShutterOpen"
        RC_NIKON_NOT_READY -> "NikonNotReady"
        else -> codeHex(code)
    }
}
