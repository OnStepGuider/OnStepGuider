package com.beichen.guider.link

import com.beichen.guider.storage.PhonePhoto

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraPhase
import com.beichen.guider.diagnostics.ConnectionDiagnostics.PtpBrand
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraState
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * PTP (Picture Transfer Protocol) over Android USB Host.
 *
 * 面向尼康（D610 等）、索尼 Alpha（USB PC Remote）及标准 PTP 相机：
 * - 严格按 PTP/USB 规范处理事务号（OpenSession TID=0）、ZLP 包边界与残余缓冲清理；
 * - 超时绝不盲目 CLEAR_FEATURE(ENDPOINT_HALT)：先经 EP0 GET_STATUS 确认端点确已 STALL 再清，避免破坏 USB DATA0/DATA1 翻转位；
 * - 针对尼康 0xD10B（DT_UINT8 1 字节）、0xD100（分子<<16|分母，支持 >1s 长曝光）、0x500D（0.1ms 单位）、
 *   0x5007（UINT16 光圈×100）、0x5001（UINT8 电量）做精确编解码，并在写属性前校验 readOnly；
 * - 拍照后轮询 0x90C8 DeviceReady + 0x90C7 GetEvent 等待长曝光与写卡完成，且通过心跳与 EP0 探测及时上报断联。
 *
 * 所有 I/O 方法均为阻塞式且 @Synchronized，调用方必须在后台线程（Dispatchers.IO）调用。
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
        const val OC_TERMINATE_OPEN_CAPTURE = 0x1018
        const val OC_GET_PARTIAL_OBJECT = 0x101B
        const val OC_INITIATE_OPEN_CAPTURE = 0x101C

        // ---- 尼康厂商扩展操作码 ----
        const val OC_NIKON_CAPTURE = 0x90C0              // 拍到 SDRAM，1 个参数
        const val OC_NIKON_AF_DRIVE = 0x90C1             // 自动对焦
        const val OC_NIKON_CHANGE_CAMERA_MODE = 0x90C2   // 1=进入电脑控制，0=退出
        const val OC_NIKON_DEL_IMAGE_SDRAM = 0x90C3      // 删除/取消 SDRAM 中的图像（1 个参数：句柄，0=全部）
        const val OC_NIKON_GET_DEVICE_READY = 0x90C8     // 查询拍摄就绪，用响应码报告
        const val OC_NIKON_GET_VENDOR_PROPS = 0x90CA     // 枚举厂商属性码
        const val OC_NIKON_AF_CAPTURE_SDRAM = 0x90CB     // 对焦后拍到 SDRAM
        const val OC_NIKON_GET_EVENT = 0x90C7            // 轮询事件（data in）
        const val OC_NIKON_START_LIVE_VIEW = 0x9201
        const val OC_NIKON_END_LIVE_VIEW = 0x9202
        const val OC_NIKON_GET_LIVE_VIEW_IMG = 0x9203    // 取一帧 JPEG（data in）
        // 2 个参数：param1=0xFFFFFFFF 不预对焦 / 0xFFFFFFFE 先对焦；param2=0 存卡 / 1 存 SDRAM
        const val OC_NIKON_CAPTURE_REC_MEDIA = 0x9207
        // 2 个参数：(0, 0)，结束当前开放拍摄 / B 门曝光（关闭快门）
        const val OC_NIKON_TERMINATE_CAPTURE = 0x920C
        const val OC_NIKON_GET_LARGE_THUMB = 0x90C4

        // ---- 尼康特殊快门编码（0xD100 / 0x500D）----
        const val NIKON_SHUTTER_BULB = 0xFFFFFFFF.toInt()
        const val NIKON_SHUTTER_TIME = 0xFFFFFFFD.toInt()
        const val NIKON_SHUTTER_X250 = 0xFFFFFFFE.toInt()
        const val DEFAULT_MAX_TIMED_SHUTTER_SEC = 30.0
        const val MAX_BULB_EXPOSURE_SEC = 3600.0

        // ---- PTP 事件码 ----
        const val EV_OBJECT_ADDED = 0x4002
        const val EV_CAPTURE_COMPLETE = 0x400D
        const val EV_NIKON_OBJECT_ADDED_SDRAM = 0xC101
        const val EV_NIKON_CAPTURE_COMPLETE_SDRAM = 0xC102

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
        const val DP_NIKON_EXPOSURE_INDEX = 0x500F     // ISO（标准）
        const val DP_NIKON_RECORDING_MEDIA = 0xD10B    // DT_UINT8(1B): 0=SD卡 1=SDRAM 2=卡+SDRAM
        const val DP_NIKON_EXPOSURE_PROGRAM = 0xD120   // 曝光模式（P/A/S/M 等）

        // ---- 数据类型 ----
        const val DT_INT8 = 0x0001
        const val DT_UINT8 = 0x0002
        const val DT_INT16 = 0x0003
        const val DT_UINT16 = 0x0004
        const val DT_INT32 = 0x0005
        const val DT_UINT32 = 0x0006
        const val DT_INT64 = 0x0007
        const val DT_UINT64 = 0x0008
        const val DT_STRING = 0xFFFF

        // ---- 响应码 ----
        const val RC_OK = 0x2001
        const val RC_GENERAL_ERROR = 0x2002
        /** 本地 USB 传输失败（bulk OUT 写不进 / bulk IN 读不到），不是相机返回的响应码 */
        const val RC_LOCAL_IO = 0xFFFF
        const val RC_SESSION_NOT_OPEN = 0x2003
        const val RC_INVALID_TRANSACTION = 0x2004
        const val RC_OPERATION_NOT_SUPPORTED = 0x2005
        const val RC_PARAMETER_NOT_SUPPORTED = 0x2006
        const val RC_ACCESS_DENIED = 0x200F
        const val RC_DEVICE_PROP_NOT_SUPPORTED = 0x200A
        const val RC_INVALID_OBJECT_HANDLE = 0x2009
        const val RC_STORE_NOT_AVAILABLE = 0x2013
        const val RC_DEVICE_BUSY = 0x2019
        const val RC_INVALID_PARAMETER = 0x201D
        const val RC_SESSION_ALREADY_OPEN = 0x201E
        const val RC_TRANSACTION_CANCELLED = 0x201F
        const val RC_NIKON_SHUTTER_OPEN = 0xA200
        const val RC_NIKON_NOT_READY = 0xA004
        const val RC_NIKON_SHUTTER_SPEED_BULB = 0xA008
        /** 尼康 D850 等机身拍摄触发偶发返回 0xA207，按 libgphoto2 语义可短暂重试 */
        const val RC_NIKON_WAITING_2ND_RELEASE = 0xA207

        /** 尼康 SDRAM 中未取走图像的标准对象句柄（libgphoto2 在未收到 0xC101 事件时也默认使用它） */
        const val SDRAM_OBJECT_HANDLE = 0xFFFF0001.toInt()

        const val VID_NIKON = 0x04B0
        const val VID_CANON = CanonRemote.VID
        const val VID_FUJI = FujiRemote.VID
        const val VID_SONY = SonyRemote.VID
        private val KNOWN_CAMERA_VIDS = setOf(
            0x04B0, // Nikon
            0x07B4, // Olympus / OM System
            0x04DA, // Panasonic
            0x25FB, // Pentax / Ricoh
        )
        private val USB_SERIAL_VIDS = setOf(
            0x1A86, // CH340 / CH341
            0x10C4, // CP210x
            0x0403, // FTDI
            0x067B, // Prolific PL2303
            0x303A, // Espressif USB-JTAG/Serial
            0x2341, // Arduino
        )
        private val NON_CAMERA_IFACE_CLASSES = setOf(
            UsbConstants.USB_CLASS_AUDIO,      // 1
            UsbConstants.USB_CLASS_COMM,       // 2 (CDC)
            UsbConstants.USB_CLASS_HID,        // 3
            UsbConstants.USB_CLASS_PRINTER,    // 7
            UsbConstants.USB_CLASS_MASS_STORAGE, // 8
            UsbConstants.USB_CLASS_HUB,        // 9
            UsbConstants.USB_CLASS_CDC_DATA,   // 10
            UsbConstants.USB_CLASS_VIDEO,      // 14 (UVC)
        )

        private const val TIMEOUT_CMD = 5000
        private const val TIMEOUT_DATA = 15000
        /** 属性读取超时：给 2.5s 避免尼康机身短暂忙碌误判超时 */
        const val PROP_TIMEOUT = 2500
        private const val USB_CLASS_STILL_IMAGE = 6
        private const val USB_SUBCLASS_PTP = 1
        private const val MAX_BULK_CHUNK = 16384
        private const val MAX_CONSECUTIVE_IO_ERRORS = 3

        // ---- 纯算法编解码工具（便于单元测试直接验证） ----

        fun uint8(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte())

        fun uint16(value: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(value.toShort()).array()

        fun uint32(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(value).array()

        fun toUInt8(raw: ByteArray?): Int = if (raw != null && raw.isNotEmpty()) raw[0].toInt() and 0xFF else 0

        fun toUInt16(raw: ByteArray?): Int = if (raw != null && raw.size >= 2)
            (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8) else 0

        fun toUInt32(raw: ByteArray?): Int = if (raw != null && raw.size >= 4)
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).int else 0

        /** 按 PTP DataType 编码属性值（严格匹配字节长度，避免 STALL bulk OUT）。 */
        fun encodePropValue(dataType: Int, value: Int): ByteArray = when (dataType) {
            DT_INT8, DT_UINT8 -> uint8(value)
            DT_INT16, DT_UINT16 -> uint16(value)
            DT_INT64, DT_UINT64 -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(value.toLong()).array()
            else -> uint32(value)
        }

        fun decodePropValue(dataType: Int, raw: ByteArray?): Int = when (dataType) {
            DT_INT8, DT_UINT8 -> toUInt8(raw)
            DT_INT16, DT_UINT16 -> toUInt16(raw)
            else -> toUInt32(raw)
        }

        /** 电量解析：PTP 标准 0x5001 是 1 字节 UINT8 (0..100)，兼容 2/4 字节扩展格式 */
        fun batteryPercent(raw: ByteArray?): Int {
            if (raw == null || raw.isEmpty()) return 0
            val v = when {
                raw.size == 1 -> toUInt8(raw)
                raw.size == 2 -> toUInt16(raw)
                else -> toUInt32(raw)
            }
            return v.coerceIn(0, 100)
        }

        /** 光圈解析：PTP 标准 0x5007 是 UINT16（f值×100，如 f/2.8 = 280）；兼容 4 字节 16.16 定点 */
        fun fnumberText(raw: ByteArray?): String {
            if (raw == null || raw.size < 2) return "—"
            val f = if (raw.size == 2) {
                toUInt16(raw) / 100.0
            } else {
                val u32 = toUInt32(raw)
                when {
                    u32 <= 0 || u32 == -1 -> 0.0
                    u32 >= 65536 -> u32 / 65536.0
                    else -> u32 / 100.0
                }
            }
            return if (f in 0.5..128.0) "f/%.1f".format(java.util.Locale.US, f) else "—"
        }

        /**
         * 标准 0x500D ExposureTime：PTP (PIMA 15740) 单位为 0.1ms（1/10000 秒，1s = 10000）。
         */
        fun secondsToPtpShutterRaw(sec: Double): Int {
            if (sec <= 0) return -1
            return (sec * 10000.0).roundToInt().coerceIn(1, Int.MAX_VALUE)
        }

        /** 是否需要走 B 门（Bulb）长曝光：超过机身常规最大快门（通常 30s）即自动切换 B 门 */
        fun needsBulbMode(sec: Double, maxTimedSec: Double = DEFAULT_MAX_TIMED_SHUTTER_SEC): Boolean =
            sec > maxTimedSec.coerceAtLeast(1.0) + 0.001

        /** 原始快门值是否为 Bulb（0xFFFFFFFF） */
        fun isBulbShutterRaw(v: Int): Boolean = v == NIKON_SHUTTER_BULB

        /** 原始快门值是否为非定时特殊挡位（Bulb / Time / X250） */
        fun isSpecialNikonShutterRaw(v: Int): Boolean =
            v == NIKON_SHUTTER_BULB || v == NIKON_SHUTTER_TIME || v == NIKON_SHUTTER_X250

        /** PropDesc 枚举表中是否包含 Bulb (0xFFFFFFFF) */
        fun hasBulbInPropDesc(desc: PropDesc?): Boolean {
            if (desc == null) return false
            if (toUInt32(desc.currentRaw) == NIKON_SHUTTER_BULB) return true
            return desc.enumValues.any { toUInt32(it) == NIKON_SHUTTER_BULB }
        }

        /** 曝光计时格式化（用于 B 门实时倒计时/进度显示） */
        fun formatDurationClock(sec: Double): String {
            val total = sec.coerceAtLeast(0.0).toLong()
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
        }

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
            if (v == NIKON_SHUTTER_BULB) return "Bulb"
            if (v <= 0) return "—"
            val sec = v / 10000.0
            return formatShutterSeconds(sec)
        }

        /**
         * 用户输入的秒数 -> 尼康 0xD100 原始值（高 16 位分子 << 16 | 低 16 位分母）。
         * 正确支持 <1s（1/8000s..1/2s）与 >=1s（1s、1.3s、5s、15s、30s）的长曝光。
         */
        fun secondsToNikonShutterRaw(sec: Double): Int {
            if (sec <= 0) return -1 // Bulb
            val n: Int
            val d: Int
            if (sec >= 1.0) {
                val nearestInt = kotlin.math.round(sec)
                if (abs(sec - nearestInt) < 0.01) {
                    n = nearestInt.toInt().coerceIn(1, 65535)
                    d = 1
                } else {
                    val n10 = (sec * 10.0).roundToInt().coerceIn(1, 65535)
                    val g = gcd(n10, 10)
                    n = (n10 / g).coerceIn(1, 65535)
                    d = (10 / g).coerceIn(1, 65535)
                }
            } else {
                val den = kotlin.math.round(1.0 / sec)
                if (den > 65535.0) {
                    n = 1
                    d = 65535
                } else {
                    n = 1
                    d = den.toInt().coerceIn(1, 65535)
                }
            }
            return ((n and 0xFFFF) shl 16) or (d and 0xFFFF)
        }

        private fun gcd(a: Int, b: Int): Int {
            var x = abs(a)
            var y = abs(b)
            while (y != 0) {
                val t = x % y
                x = y
                y = t
            }
            return if (x == 0) 1 else x
        }

        /** 尼康快门原始值 (num<<16)|den -> 秒 */
        fun shutterRawToSec(v: Int): Double {
            if (v == 0 || isSpecialNikonShutterRaw(v)) return 0.0
            val n = (v ushr 16) and 0xFFFF
            val d = v and 0xFFFF
            return if (n > 0 && d > 0) n.toDouble() / d else (v.toDouble() / 10000.0)
        }

        /** 尼康 0xD100 快门属性显示 */
        fun nikonShutterText(raw: ByteArray?): String {
            if (raw == null || raw.size < 4) return "—"
            val v = toUInt32(raw)
            return when (v) {
                0 -> "—"
                NIKON_SHUTTER_BULB -> "Bulb"
                NIKON_SHUTTER_TIME -> "Time"
                NIKON_SHUTTER_X250 -> "X250"
                else -> {
                    val n = (v ushr 16) and 0xFFFF
                    val d = v and 0xFFFF
                    if (n == 0 || d == 0) return "—"
                    when {
                        d == 1 -> "${n}s"
                        n == 1 -> "1/${d}s"
                        n >= d -> formatShutterSeconds(n.toDouble() / d)
                        else -> "$n/${d}s"
                    }
                }
            }
        }

        fun formatShutterSeconds(sec: Double): String = when {
            sec <= 0 -> "—"
            sec == 0.3 || sec == 0.4 -> "${sec}s" // EOS 十进制档位，0.4s 不等于 1/2s
            sec < 0.5 -> "1/${kotlin.math.round(1.0 / sec).toLong().coerceAtLeast(1)}s"
            abs(sec - kotlin.math.round(sec)) < 0.02 -> "${kotlin.math.round(sec).toLong()}s"
            else -> "%.1fs".format(java.util.Locale.US, sec)
        }

        /** 尼康 0x90C7 GetEvent 数据集解析结果 */
        data class NikonEventBatch(
            val objectHandles: List<Int>,
            val captureCompleted: Boolean,
            val events: List<Pair<Int, Int>>,
        )

        /** 是否为尼康 SDRAM 虚拟对象句柄（0xFFFFxxxx；卡上文件句柄不会落在此区间） */
        fun isSdramHandle(handle: Int): Boolean = (handle ushr 16) == 0xFFFF

        /** 尼康 0x9207 拍摄触发后是否值得短重试（对齐 libgphoto2：DeviceBusy / InvalidStatus / Waiting2ndRelease） */
        fun isNikonCaptureRetryable(code: Int): Boolean =
            code == RC_DEVICE_BUSY || code == RC_NIKON_NOT_READY || code == RC_NIKON_WAITING_2ND_RELEASE

        /**
         * 解析尼康 0x90C7 GetEvent 数据集：u16 count + count * { u16 eventCode, u32 param }。
         * 仅 0x4002(ObjectAdded) 与 0xC101(ObjectAddedInSDRAM) 携带真实照片句柄；
         * 0x400D(CaptureComplete) 与 0xC102 仅标志拍摄完成（参数是 TransactionID，绝不能当照片句柄）。
         */
        fun parseNikonEvents(d: ByteArray?): NikonEventBatch {
            if (d == null || d.size < 2) return NikonEventBatch(emptyList(), false, emptyList())
            val bb = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
            val count = bb.short.toInt() and 0xFFFF
            if (count <= 0 || count > 256) return NikonEventBatch(emptyList(), false, emptyList())
            val handles = ArrayList<Int>()
            val all = ArrayList<Pair<Int, Int>>()
            var captureDone = false
            var i = 0
            while (i < count && bb.remaining() >= 6) {
                val ev = bb.short.toInt() and 0xFFFF
                val value = bb.int
                all += ev to value
                when (ev) {
                    EV_OBJECT_ADDED -> if (value != 0) handles += value
                    // 与 libgphoto2 一致，仅在收到尼康内存新片事件时补全缺失的编号。
                    EV_NIKON_OBJECT_ADDED_SDRAM -> handles += if (value == 0) 0xFFFF0001.toInt() else value
                    EV_CAPTURE_COMPLETE, EV_NIKON_CAPTURE_COMPLETE_SDRAM -> {
                        captureDone = true
                    }
                }
                i++
            }
            return NikonEventBatch(handles, captureDone, all)
        }

        /**
         * 从 PTP 数据集里剥出完整 JPEG：
         * - 从前往后找第一个 SOI (FF D8)
         * - 从后往前找最后一个 EOI (FF D9)，避免在 EXIF 内嵌缩略图的 FF D9 处把主图截断！
         */
        fun extractJpegStatic(payload: ByteArray?): ByteArray? {
            if (payload == null || payload.size < 4) return null
            var start = -1
            for (i in 0 until payload.size - 1) {
                if ((payload[i].toInt() and 0xFF) == 0xFF && (payload[i + 1].toInt() and 0xFF) == 0xD8) {
                    start = i; break
                }
            }
            if (start < 0) return null
            var end = payload.size
            for (i in payload.size - 2 downTo start + 2) {
                if ((payload[i].toInt() and 0xFF) == 0xFF && (payload[i + 1].toInt() and 0xFF) == 0xD9) {
                    end = i + 2; break
                }
            }
            return if (end > start + 2) payload.copyOfRange(start, end) else null
        }

        /** 解析 GetDevicePropDesc 数据集（FormFlag: 0x01=Range, 0x02=Enumeration） */
        fun parsePropDescStatic(d: ByteArray): PropDesc? {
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
            when (formFlag) {
                0x01 -> {
                    rmin = cur.value(dataType)
                    rmax = cur.value(dataType)
                    rstep = cur.value(dataType)
                }
                0x02 -> {
                    val n = cur.u16()
                    enums = (0 until minOf(n, 256)).map { cur.value(dataType) }
                }
            }
            return PropDesc(prop, dataType, getSet == 0x00, defaultRaw, currentRaw, enums, rmin, rmax, rstep,
                allowManual = formFlag == 0 && getSet == 1)
        }

        fun isLikelyPtpDevice(dev: UsbDevice): Boolean {
            if (dev.vendorId in USB_SERIAL_VIDS) return false
            // 部分复合设备还会列出非相机接口。先识别机身，授权后严格筛选可用的 PTP 接口。
            if (NikonZ30.matches(dev.vendorId, dev.productId)) return true
            if (dev.deviceClass == USB_CLASS_STILL_IMAGE) return true
            var hasStillImage = false
            var hasNonCamera = false
            var hasPtpTriplet = false
            for (i in 0 until dev.interfaceCount) {
                val intf = runCatching { dev.getInterface(i) }.getOrNull() ?: continue
                if (intf.interfaceClass == USB_CLASS_STILL_IMAGE) {
                    hasStillImage = true
                    break
                }
                if (intf.interfaceClass in NON_CAMERA_IFACE_CLASSES) {
                    hasNonCamera = true
                }
                var hasBulkIn = false
                var hasBulkOut = false
                var hasIntIn = false
                for (j in 0 until intf.endpointCount) {
                    val ep = runCatching { intf.getEndpoint(j) }.getOrNull() ?: continue
                    when (ep.type) {
                        UsbConstants.USB_ENDPOINT_XFER_BULK -> {
                            if (ep.direction == UsbConstants.USB_DIR_IN) hasBulkIn = true
                            if (ep.direction == UsbConstants.USB_DIR_OUT) hasBulkOut = true
                        }
                        UsbConstants.USB_ENDPOINT_XFER_INT -> {
                            if (ep.direction == UsbConstants.USB_DIR_IN) hasIntIn = true
                        }
                    }
                }
                if (hasBulkIn && hasBulkOut && hasIntIn) {
                    if ((dev.vendorId == VID_SONY || dev.vendorId == VID_FUJI) && intf.interfaceClass == 255) return true
                    if (dev.vendorId == VID_CANON && intf.interfaceClass == 255 &&
                        runCatching { dev.productName?.contains("EOS", true) }.getOrNull() == true) return true
                    hasPtpTriplet = true
                }
            }
            if (hasStillImage) return true
            if (dev.vendorId == VID_CANON || dev.vendorId == VID_FUJI) return false // 共享 VID 的打印机、扫描仪和网络摄像头
            if (hasNonCamera) return false
            if (dev.vendorId in KNOWN_CAMERA_VIDS) return true
            return hasPtpTriplet
        }

        // 明确的 USB 厂商优先，避免相同的扩展操作码被另一品牌的驱动解释。
        internal fun useFujiProtocol(vid: Int, info: DeviceInfo?): Boolean = when (vid) {
            VID_FUJI -> true
            VID_CANON, VID_NIKON, VID_SONY -> false
            else -> info?.isFuji == true
        }

        // 常规路径只允许消费虚拟取景帧。恢复取景时另有一次性的 Still RAM 精确句柄授权。
        internal fun allowFujiCommand(op: Int, args: IntArray, remote: FujiRemote? = null): Boolean =
            op != OC_DELETE_OBJECT || (args.size == 2 && args[1] == 0 &&
                (args[0] == 0x80000001.toInt() || args[0] > 0 && remote?.releasingStill == args[0]))

        // 大尺寸 JPEG 只分配一个完整载荷，避免扩容和重复复制。尾部可能紧跟下一条响应。
        internal fun readPayload(head: ByteArray, length: Int, next: () -> ByteArray?): Pair<ByteArray, ByteArray>? {
            if (head.size < 12 || length !in 12..(32 * 1024 * 1024)) return null
            val payload = ByteArray(length - 12)
            var packet = head
            var offset = 12
            var written = 0
            var empty = 0
            while (true) {
                val count = minOf(payload.size - written, packet.size - offset)
                packet.copyInto(payload, written, offset, offset + count)
                written += count
                if (written == payload.size) return payload to packet.copyOfRange(offset + count, packet.size)
                packet = next() ?: return null
                if (packet.isEmpty()) {
                    if (++empty > 3) return null
                } else empty = 0
                offset = 0
            }
        }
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
        val properties: Set<Int> = emptySet(),
    ) {
        val isSony: Boolean get() = vendorExtensionId == 0x11L ||
            manufacturer.contains("SONY", ignoreCase = true)
        val isCanon: Boolean get() = !isSony && (vendorExtensionId == 0x0bL ||
            manufacturer.contains("Canon", true) || model.startsWith("Canon EOS", true))
        val isFuji: Boolean get() = !isSony && !isCanon && (vendorExtensionId == 0x0eL ||
            manufacturer.contains("FUJIFILM", true) || model.startsWith("FUJIFILM ", true))
        // 0x06 是 Microsoft MTP。以 MTP 身份上报的尼康还需核对厂商或型号。
        val isNikon: Boolean get() = !isSony && !isCanon && !isFuji && (vendorExtensionId == 0x0aL ||
            manufacturer.contains("NIKON", ignoreCase = true) || model.startsWith("NIKON ", true))
        val supportLiveView: Boolean get() = when {
            isCanon -> CanonRemote.supportsPreview(operations)
            isFuji -> FujiRemote.supportsPreview(operations)
            isSony -> SonyRemote.supported(operations) && OC_GET_OBJECT in operations
            else -> isNikon && OC_NIKON_START_LIVE_VIEW in operations
        }
        val supportNikonCapture: Boolean get() = isNikon && (OC_NIKON_CAPTURE in operations ||
            OC_NIKON_AF_CAPTURE_SDRAM in operations ||
            OC_NIKON_CAPTURE_REC_MEDIA in operations)
        val supportNikonBulbTerminate: Boolean get() = isNikon && OC_NIKON_TERMINATE_CAPTURE in operations
        val supportOpenCaptureTerminate: Boolean get() = OC_TERMINATE_OPEN_CAPTURE in operations

        companion object {
            internal fun parse(raw: ByteArray): DeviceInfo {
                val u16Parsed = parseDeviceInfoWith(raw, sixteenBitItems = true)
                if (looksLikeText(u16Parsed.manufacturer) || looksLikeText(u16Parsed.model)) return u16Parsed
                val u32Parsed = parseDeviceInfoWith(raw, sixteenBitItems = false)
                if (looksLikeText(u32Parsed.manufacturer) || looksLikeText(u32Parsed.model)) return u32Parsed
                return u16Parsed
            }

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
                cur.u16() // standardVersion
                val vendorExt = cur.u32()
                cur.u16() // vendorExtVer
                cur.string() // vendorDesc
                cur.u16() // functionalMode
                val ops = cur.array(sixteenBitItems)
                val events = cur.array(sixteenBitItems)
                val props = cur.array(sixteenBitItems)
                cur.array(sixteenBitItems) // captureFormats
                cur.array(sixteenBitItems) // imageFormats
                val manufacturer = cur.string()
                val model = cur.string()
                val deviceVersion = cur.string()
                val serial = cur.string()
                return DeviceInfo(
                    manufacturer = manufacturer,
                    model = model,
                    deviceVersion = deviceVersion,
                    serialNumber = serial,
                    vendorExtensionId = vendorExt,
                    operations = ops.map { it and 0xFFFF }.toSet(),
                    events = events.map { it and 0xFFFF }.toSet(),
                    properties = props.map { it and 0xFFFF }.toSet(),
                )
            }
        }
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
        val enumValues: List<ByteArray> = emptyList(),
        val rangeMin: ByteArray? = null,
        val rangeMax: ByteArray? = null,
        val rangeStep: ByteArray? = null,
        val allowManual: Boolean = false,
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

    /** 相机支持的快门范围（单位：秒）。 */
    data class ShutterRange(
        val minSec: Double?,
        val maxSec: Double?,
        val source: String,
        val supportsBulb: Boolean = true,
    ) {
        val available: Boolean get() = minSec != null && minSec > 0
    }

    /** 一次性快照：参数 + 快门范围 + ISO 列表，全部串行读完且不重复查询同一 PropDesc */
    data class CameraSnapshot(
        val status: CameraStatus,
        val shutterRange: ShutterRange,
        val isoValues: List<Int>,
    )

    /** 实时取景单帧结果：保留响应码以区分 DeviceBusy/NotReady 与 USB 掉线 */
    data class LiveViewFrameResult(
        val code: Int,
        val data: ByteArray?,
    ) {
        val ok: Boolean get() = code == RC_OK && data != null
        val isBusyOrNotReady: Boolean get() = code == RC_DEVICE_BUSY || code == RC_NIKON_NOT_READY
        val isTransportError: Boolean get() = code == RC_LOCAL_IO || code == RC_SESSION_NOT_OPEN
    }

    // ---- 断联通知回调 ----

    /** 当底层探测到 USB 物理断开或连续传输失败导致链路失效时触发 */
    @Volatile
    var onConnectionLost: ((String) -> Unit)? = null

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
    @Volatile private var sony: SonyRemote? = null
    @Volatile private var tether: TetherRemote? = null
    val isCanonCamera: Boolean get() = tether is CanonRemote
    private fun diagnosticBrand() = when (device?.vendorId) {
        VID_NIKON -> PtpBrand.NIKON
        VID_CANON -> PtpBrand.CANON
        VID_SONY -> PtpBrand.SONY
        VID_FUJI -> PtpBrand.FUJI
        else -> PtpBrand.PTP
    }
    val isFujiCamera: Boolean get() = tether is FujiRemote
    internal val fujiFramePending get() = isCaptureActive || (tether as? FujiRemote)?.framePending == true
    val isTetherCamera: Boolean get() = tether != null
    val tetherBrand: String get() = if (isFujiCamera) "富士" else "佳能 EOS"
    val tetherDescription: String? get() = tether?.description
    val tetherShutterSeconds: Double? get() = tether?.seconds
    val tetherTimedShutters: List<Double> get() = tether?.timedShutters.orEmpty()
    val tetherInBulb: Boolean get() = tether?.inBulb == true
    val tetherLiveViewSupported: Boolean get() = tether?.previewSupported == true
    val isSonyCamera: Boolean get() = sony != null
    val sonyDescription: String? get() = sony?.description
    internal val sonyDestination get() = sony?.destination ?: SonyRemote.Destination.UNKNOWN
    internal val sonyLastPhoto get() = sony?.lastPhoto
    internal val sonyTransferMessage get() = sony?.transferMessage
    val sonyShutterSeconds: Double? get() = sony?.shutter?.value?.let(SonyRemote::seconds)
    private var lastError: String = ""
    private var lastBulkError: String = ""
    private var lastReadInfo: String = ""
    /** 最近一次取图流程的逐步记录（拍摄/事件/对象信息/下载/释放），用于诊断面板定位 D610 等机身的取图失败环节 */
    private val transferLog = ArrayDeque<String>()
    @Volatile private var lastTransfer: String = ""
    private var packetInSize: Int = 512
    private var pendingIn: ByteArray = ByteArray(0)
    private var nikonControlMode: Int = 0
    private var infoReadOk: Boolean = false
    private val handshakeLog = ArrayList<String>()
    private var cachedShutterRange: ShutterRange? = null
    private var cachedIsoValues: List<Int>? = null
    private var vendorPropCodes: IntArray = intArrayOf()
    private var shutterEnumValues: List<Int> = emptyList()
    private var isoEnumValues: List<Int> = emptyList()
    private var enumsLoaded: Boolean = false
    private val propDescCache = LinkedHashMap<Int, PropDesc>()
    private val propDescFailed = HashSet<Int>()
    private val propDescInfo = LinkedHashMap<Int, String>()
    private var lastWriteInfo: String = ""
    @Volatile private var apertureInfo: String = ""
    private val ptpAperture = CameraAperture(
        describe = {
            val desc = getDevicePropDesc(DPC_FNUMBER, forceRefresh = true)
            val ops = deviceInfo?.operations.orEmpty()
            // 只有明确支持标准写操作、缺少描述符接口且读到有效数值时才允许手动输入。
            if (desc == null && OC_GET_DEVICE_PROP_DESC !in ops && OC_SET_DEVICE_PROP_VALUE in ops) {
                getDevicePropValue(DPC_FNUMBER)?.takeIf { it.size == 2 }?.let {
                    PropDesc(DPC_FNUMBER, DT_UINT16, false, it, it, allowManual = true)
                }
            } else desc
        },
        read = { getDevicePropValue(DPC_FNUMBER) },
        write = { raw ->
            val r = transaction(OC_SET_DEVICE_PROP_VALUE, intArrayOf(DPC_FNUMBER), dataOut = raw)
            note("1016-fnumber", r)
            r.code
        },
    )
    private val recentObjectHandles = linkedMapOf<Int, Long>()
    @Volatile private var objectEventCount = 0L
    private var haltRecoveries: Int = 0
    private var consecutiveIoErrors: Int = 0
    private var recordingMediaSwitchedToSdram: Boolean = false
    private var getEventSupported: Boolean = true
    private var bulbEnumSupported: Boolean = false
    private val captureActive = AtomicBoolean(false)

    val isConnected: Boolean get() = connection != null && sessionId != 0
    val info: DeviceInfo? get() = deviceInfo
    val connectedDevice: UsbDevice? get() = device
    val isNikonCamera: Boolean get() = device?.vendorId != VID_SONY && device?.vendorId != VID_CANON &&
        device?.vendorId != VID_FUJI &&
        (device?.vendorId == VID_NIKON || deviceInfo?.isNikon == true)
    val isCaptureActive: Boolean get() = captureActive.get()
    fun lastError(): String = tether?.error?.takeIf { it.isNotBlank() } ?: lastError
    fun lastWriteInfo(): String = lastWriteInfo

    // ---- USB 枚举 ----

    /** 扫描总线上 PTP 相机设备（排除串口芯片 CH340/CP210x/FTDI 与 UVC 视频类，避免误抢赤道仪串口） */
    fun scan(): List<UsbDevice> {
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        usbManager = mgr
        return mgr.deviceList.values.filter { isLikelyPtpDevice(it) }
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
        // 若旧连接存在，先快速断开（不阻塞 10s 等待已失效连接）
        disconnect(graceful = isConnected && consecutiveIoErrors == 0)
        val z30 = NikonZ30.matches(dev.vendorId, dev.productId)
        synchronized(handshakeLog) { handshakeLog.clear() }
        lastBulkError = ""
        ConnectionDiagnostics.ptp(CameraState.OPENING, dev.vendorId, dev.productId)
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return "取不到 USB 服务".also {
                ConnectionDiagnostics.ptp(CameraState.USB_FAILED)
                lastError = it
            }
        usbManager = mgr
        if (!mgr.hasPermission(dev)) {
            ConnectionDiagnostics.ptp(CameraState.PERMISSION_DENIED)
            return "未授权：请先点授权按钮".also { lastError = it }
        }
        val conn = runCatching { mgr.openDevice(dev) }.getOrNull()
            ?: return "openDevice 失败：可能被其他 App 占用".also {
                ConnectionDiagnostics.ptp(CameraState.USB_FAILED)
                lastError = it
            }

        var picked: UsbInterface? = null
        var out: UsbEndpoint? = null
        var input: UsbEndpoint? = null
        var intr: UsbEndpoint? = null
        var bestRank = 0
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
            if (o == null || inEp == null) continue
            val ptpClass = intf.interfaceClass == USB_CLASS_STILL_IMAGE
            if ((dev.vendorId == VID_SONY || dev.vendorId == VID_CANON || dev.vendorId == VID_FUJI) &&
                !ptpClass && (intf.interfaceClass != 255 || it == null)) continue
            val rank = when {
                z30 -> NikonZ30.interfaceRank(intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol, it != null)
                ptpClass -> 2
                else -> 1
            }
            if (rank > bestRank) {
                bestRank = rank
                picked = intf; out = o; input = inEp; intr = it
                if (ptpClass && !z30) break
            }
        }
        if (picked == null || out == null || input == null) {
            ConnectionDiagnostics.ptp(CameraState.INTERFACE_FAILED)
            conn.close()
            lastError = if (z30) "已识别尼康 Z30，未找到拍摄接口。${NikonZ30.USB_HINT}"
                else "找不到 PTP 接口（需要 bulk in/out 端点）"
            return lastError
        }
        if (!runCatching { conn.claimInterface(picked, true) }.getOrDefault(false)) {
            ConnectionDiagnostics.ptp(CameraState.INTERFACE_FAILED)
            conn.close()
            return "claimInterface 失败：接口被占用".also { lastError = it }
        }
        connection = conn
        claimInterface = picked
        bulkOut = out
        bulkIn = input
        interruptIn = intr
        packetInSize = maxOf(input.maxPacketSize, 8192).coerceIn(512, 65535)
        pendingIn = ByteArray(0)
        lastReadInfo = ""
        consecutiveIoErrors = 0
        recordingMediaSwitchedToSdram = false
        bulbEnumSupported = false
        getEventSupported = true
        lastError = ""
        if (z30) synchronized(handshakeLog) {
            handshakeLog.add("Nikon Z30 04B0:0452 · USB 接口 ${picked.id} " +
                "(${picked.interfaceClass}/${picked.interfaceSubclass}/${picked.interfaceProtocol}) " +
                "IN %02X OUT %02X".format(input.address, out.address))
        }
        synchronized(transferLog) { transferLog.clear() }
        lastTransfer = ""
        device = dev
        sessionId = 0
        nikonControlMode = 0
        infoReadOk = false
        transactionId.set(1)

        return try {
            // 1) 若端点处于上次异常遗留的 HALT 态，先经 EP0 GET_STATUS 精准核实后再清
            clearEndpointIfHalted(out)
            clearEndpointIfHalted(input)
            if (dev.vendorId == VID_CANON) drainResidualBulkIn()

            // 2) 打开 PTP 会话（规范要求 OpenSession 使用 TID=0）
            val opened = openSessionRobust(z30)
            if (!opened.first) {
                ConnectionDiagnostics.ptp(CameraState.SESSION_FAILED)
                disconnect(graceful = false)
                lastError = if (z30) "尼康 Z30 打开会话失败（$lastError）。请退出其他相机应用并检查 USB → MTP/PTP"
                    else "OpenSession 失败（可关闭系统 MTP/相册占用后重试）"
                return lastError
            }
            sessionId = opened.second
            transactionId.set(1)

            // 3) 读取 DeviceInfo，确认操作支持集（部分机身在进入 PC 模式后才返回，若为空则在 0x90C2 后再读一次）
            deviceInfo = if (z30) {
                var status = ""
                NikonZ30.identify(read = {
                    transaction(OC_GET_DEVICE_INFO, expectDataIn = true, timeoutMs = 3000).also {
                        note("1001-Z30", it)
                        status = if (it.ok) "数据不完整" else codeHex(it.code)
                    }
                }, pause = { Thread.sleep(250) }) ?: run {
                    ConnectionDiagnostics.ptp(CameraState.SESSION_FAILED)
                    disconnect(graceful = false)
                    lastError = "尼康 Z30 读取设备信息失败（$status）。${NikonZ30.USB_HINT}"
                    return lastError
                }
            } else getDeviceInfoInternal()?.let { parseDeviceInfo(it) }
            infoReadOk = deviceInfo != null

            if (useFujiProtocol(dev.vendorId, deviceInfo)) {
                val remote = FujiRemote(deviceInfo?.operations.orEmpty(), deviceInfo?.properties.orEmpty(),
                    exchange = { op, args, payload ->
                        synchronized(this) {
                            when {
                                connection !== conn -> Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
                                !allowFujiCommand(op, args, tether as? FujiRemote) -> Response(RC_ACCESS_DENIED, intArrayOf(), null)
                                else -> transaction(op, args, dataOut = payload, expectDataIn = FujiRemote.readsData(op),
                                    timeoutMs = if (op == OC_GET_OBJECT) 25000 else 3500).also {
                                    if (op == OC_DELETE_OBJECT && args.firstOrNull() != 0x80000001.toInt())
                                        transferNote("富士确认已保存的临时 JPEG · ${rcName(it.code)}")
                                    if (payload != null || op == OC_INITIATE_CAPTURE || op == OC_INITIATE_OPEN_CAPTURE ||
                                        op == OC_TERMINATE_OPEN_CAPTURE || !it.ok && it.code != RC_DEVICE_BUSY)
                                        note("Fuji ${codeHex(op)}", it)
                                }
                            }
                        }
                    }, monitor = this)
                tether = remote
                val failure = remote.open()
                if (failure != null || !isConnected) {
                    ConnectionDiagnostics.ptp(CameraState.SESSION_FAILED)
                    disconnect(graceful = true)
                    return (failure ?: "富士 USB 连接已断开").also { lastError = it }
                }
            } else if (dev.vendorId == VID_CANON ||
                (dev.vendorId != VID_SONY && dev.vendorId != VID_NIKON && deviceInfo?.isCanon == true)) {
                val ops = deviceInfo?.operations.orEmpty()
                val remote = CanonRemote(ops, exchange = { op, args, payload ->
                    synchronized(this) {
                        if (connection !== conn) Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
                        else transaction(op, args, dataOut = payload, expectDataIn = CanonRemote.readsData(op),
                            timeoutMs = when (op) {
                                OC_GET_OBJECT -> 25000
                                OC_GET_PARTIAL_OBJECT -> 10000
                                else -> 3500
                            }).also {
                            if (CanonRemote.logCommand(op) || !it.ok && it.code != RC_DEVICE_BUSY && it.code != 0xa102)
                                note("EOS ${codeHex(op)}", it)
                        }
                    }
                }, listHandles = {
                    synchronized(this) { if (connection === conn) captureHandles() else null }
                }, monitor = this)
                tether = remote
                val failure = if (CanonRemote.isOtherFamily(deviceInfo?.model.orEmpty()))
                    "当前仅支持 EOS 单反和 EOS R 系列 USB 遥控" else remote.open()
                if (failure != null || !isConnected) {
                    ConnectionDiagnostics.ptp(CameraState.SESSION_FAILED)
                    disconnect(graceful = true)
                    return (failure ?: "佳能 USB 连接已断开").also { lastError = it }
                }
            } else if (dev.vendorId == VID_SONY || (dev.vendorId != VID_NIKON && deviceInfo?.isSony == true)) {
                val storage = SonyPhoneStorage(ctx.applicationContext) { output, size ->
                    synchronized(this) {
                        if (connection !== conn) false
                        else transaction(OC_GET_OBJECT, intArrayOf(SonyRemote.PHOTO), expectDataIn = true,
                            timeoutMs = 15000, objectOutput = output, objectSize = size).let {
                            note("Sony 原片", it)
                            it.ok && it.data != null
                        }
                    }
                }
                val remote = SonyRemote(deviceInfo?.operations.orEmpty(), receiver = storage, exchange = { op, args, payload ->
                    synchronized(this) {
                        // 旧曝光任务不得把释放指令发给重新接入的另一台相机。
                        if (connection !== conn) SonyRemote.result(RC_SESSION_NOT_OPEN)
                        else transaction(op, args, dataOut = payload, expectDataIn = payload == null,
                            timeoutMs = 3500).also {
                            if (op == SonyRemote.CONNECT || op == SonyRemote.EXT_INFO || payload != null)
                                note("Sony ${codeHex(op)} ${args.firstOrNull()?.let(::codeHex)}", it)
                        }
                    }
                })
                val failure = remote.open()
                if (failure != null || !isConnected) {
                    ConnectionDiagnostics.ptp(CameraState.SESSION_FAILED)
                    disconnect(graceful = true)
                    return (failure ?: "索尼 USB 连接已断开").also { lastError = it }
                }
                sony = remote
            } else if (isNikonCamera) {
                // 4) 尼康进入电脑控制模式（0x90C2(1)）
                val ops = deviceInfo?.operations.orEmpty()
                if (ops.isEmpty() || OC_NIKON_CHANGE_CAMERA_MODE in ops) {
                    val mode = setNikonPcMode(true)
                    Log.i(TAG, "Nikon PC mode(1) -> ${rcName(mode.code)}")
                    runCatching { Thread.sleep(150) }
                }

                // 若进 PC 模式前未拿到 DeviceInfo，补读一次
                if (!infoReadOk) {
                    deviceInfo = getDeviceInfoInternal()?.let { parseDeviceInfo(it) }
                    infoReadOk = deviceInfo != null
                }

                // 5) 枚举尼康真实支持的 vendor 属性码（0x90CA）
                val opsAfter = deviceInfo?.operations.orEmpty()
                if (opsAfter.isEmpty() || OC_NIKON_GET_VENDOR_PROPS in opsAfter) {
                    vendorPropCodes = getVendorPropCodes()
                }
            }

            if (!isConnected || connection !== conn) {
                ConnectionDiagnostics.ptp(CameraState.SESSION_FAILED)
                return lastError.ifBlank { "读取相机参数时 PTP 会话已断开，请重新连接" }
            }
            val name = if (z30) NikonZ30.NAME else deviceInfo?.let { "${it.manufacturer} ${it.model}".trim() }.takeUnless { it.isNullOrBlank() }
                ?: runCatching { dev.productName }.getOrNull()?.takeUnless { it.isBlank() }
                ?: "USB 相机"
            ConnectionDiagnostics.ptp(CameraState.CONNECTED, dev.vendorId, dev.productId)
            "OK:已连接 $name (VID %04X PID %04X)".format(dev.vendorId, dev.productId)
        } catch (t: Throwable) {
            ConnectionDiagnostics.ptp(CameraState.OPEN_FAILED, error = t)
            Log.e(TAG, "connect failed", t)
            disconnect(graceful = isTetherCamera)
            "连接异常：${t.message ?: t.javaClass.simpleName}".also { lastError = it }
        }
    }

    private fun transferNote(line: String) {
        synchronized(transferLog) {
            transferLog.addLast(line)
            while (transferLog.size > 40) transferLog.removeFirst()
        }
        lastTransfer = line
        Log.i(TAG, "PTP transfer: $line")
    }

    /** 最近取图流程摘要（失败时附在界面提示与诊断报告里） */
    fun lastTransferSummary(): String = lastTransfer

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

    private fun openSessionRobust(z30: Boolean): Pair<Boolean, Int> {
        repeat(3) { attempt ->
            val candidate = attempt + 1
            val r = transaction(
                OC_OPEN_SESSION,
                intArrayOf(candidate),
                timeoutMs = 10000,
                forcedTid = 0,
            )
            note("1002-open#$candidate", r)
            if (z30) {
                val id = NikonZ30.sessionId(r, candidate)
                if (id != 0) {
                    lastError = ""
                    return true to id
                }
                lastError = "${codeHex(r.code)} ${rcName(r.code)}"
                if (r.code == RC_ACCESS_DENIED) return false to 0
            } else if (r.ok) return true to candidate
            if (r.code == RC_SESSION_ALREADY_OPEN) {
                val existing = r.param(0)
                if (existing != 0) return true to existing
                if (device?.vendorId == VID_CANON) return true to candidate
                runCatching { transaction(OC_CLOSE_SESSION, timeoutMs = 2000) }
            } else if (r.code == RC_DEVICE_BUSY || (z30 && r.code == RC_NIKON_NOT_READY)) {
                runCatching { Thread.sleep(300) }
            } else if (r.code == RC_LOCAL_IO) {
                if (!isDeviceAliveOnControlPipe()) return false to 0
                runCatching { Thread.sleep(200) }
            }
        }
        return false to 0
    }

    /** 断开连接；[graceful]=false 时直接关闭本地句柄，避免在死连接上卡住 10 秒。 */
    @Synchronized
    fun disconnect(graceful: Boolean = true) {
        if (graceful) runCatching { tether?.close() }
        if (graceful) runCatching { sony?.releaseIfHeld() }
        if (graceful && sessionId != 0 && connection != null && consecutiveIoErrors == 0) {
            if (recordingMediaSwitchedToSdram && isNikonCamera) {
                runCatching { setNikonRecordingMedia(toSdram = false) }
            }
            if (nikonControlMode == 1) {
                runCatching { transaction(OC_NIKON_CHANGE_CAMERA_MODE, intArrayOf(0), timeoutMs = 1500) }
            }
            if (device?.vendorId != VID_CANON || !CanonRemote.skipCloseSession(device?.productId ?: 0))
                runCatching { transaction(OC_CLOSE_SESSION, intArrayOf(), timeoutMs = 1500) }
        }
        closeLocalResources()
    }

    /** USB 物理拔出或确认掉线时立刻释放本地句柄（绝不再向已拔出设备写 USB 指令） */
    @Synchronized
    fun forceCloseLocal() {
        closeLocalResources()
    }

    private fun closeLocalResources() {
        tether = null
        sony = null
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
        propDescCache.clear()
        propDescFailed.clear()
        synchronized(propDescInfo) { propDescInfo.clear() }
        recentObjectHandles.clear()
        lastWriteInfo = ""
        apertureInfo = ""
        haltRecoveries = 0
        consecutiveIoErrors = 0
        recordingMediaSwitchedToSdram = false
        bulbEnumSupported = false
        val conn = connection
        claimInterface?.let { runCatching { conn?.releaseInterface(it) } }
        runCatching { conn?.close() }
        connection = null
        if (conn != null) ConnectionDiagnostics.ptp(CameraState.CLOSED)
        claimInterface = null
        bulkOut = null
        bulkIn = null
        interruptIn = null
        pendingIn = ByteArray(0)
        lastReadInfo = ""
        device = null
    }

    // ---- USB EP0 控制管道探测与精准 HALT 恢复 ----

    /**
     * 通过 USB 2.0 标准 GET_STATUS(Endpoint) 查询端点是否真的处于 HALT(STALL) 状态：
     * - 返回  1：确认 STALL（此时才允许发 CLEAR_FEATURE(ENDPOINT_HALT)）
     * - 返回  0：端点健康（说明只是普通超时/相机忙碌，严禁清 HALT 以免搞乱 DATA0/DATA1 翻转位）
     * - 返回 -1：EP0 控制传输失败（设备已物理拔出或 USB 链路断开）
     */
    private fun queryEndpointHalted(ep: UsbEndpoint): Int {
        val conn = connection ?: return -1
        val status = ByteArray(2)
        val n = runCatching {
            conn.controlTransfer(0x82, 0x00, 0x00, ep.address, status, 2, 500)
        }.getOrDefault(-1)
        if (n < 2) return -1
        return status[0].toInt() and 0x01
    }

    /** 探测设备在 EP0 控制管道上是否仍然存活 */
    private fun isDeviceAliveOnControlPipe(): Boolean {
        val ep = bulkIn ?: bulkOut ?: return false
        return queryEndpointHalted(ep) >= 0
    }

    /** 仅当端点经 EP0 证实处于 HALT 时才发 CLEAR_FEATURE(ENDPOINT_HALT) */
    private fun clearEndpointIfHalted(ep: UsbEndpoint): Int {
        val halted = queryEndpointHalted(ep)
        if (halted <= 0) return halted
        val cleared = clearHalt(ep)
        haltRecoveries++
        Log.w(TAG, "USB ep=0x%02X confirmed HALTED -> CLEAR_FEATURE=$cleared".format(ep.address))
        return if (cleared >= 0) 1 else -1
    }

    /** PTP USB 类请求 GetDeviceStatus (0x67)：用于诊断设备是忙碌(0x2019)还是端点 STALL */
    private fun ptpGetDeviceStatus(): Int? {
        val conn = connection ?: return null
        val intf = claimInterface ?: return null
        val buf = ByteArray(64)
        val n = runCatching {
            conn.controlTransfer(0xA1, 0x67, 0x00, intf.id, buf, buf.size, 500)
        }.getOrDefault(-1)
        if (n < 4) return null
        return (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
    }

    /** PTP USB 类请求 CancelRequest (0x64)：取消卡死的事务，再短读排空残留字节 */
    private fun ptpCancelTransaction(tid: Int) {
        val conn = connection ?: return
        val intf = claimInterface ?: return
        val cancelPayload = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x4001.toShort()) // Cancellation Code
            .putInt(tid)
            .array()
        runCatching {
            conn.controlTransfer(0x21, 0x64, 0x00, intf.id, cancelPayload, cancelPayload.size, 500)
        }
        bulkIn?.let { clearEndpointIfHalted(it) }
        bulkOut?.let { clearEndpointIfHalted(it) }
        drainResidualBulkIn()
    }

    /** 短超时排空 bulk IN 上一次未读完的大帧残余字节，防止后续事务解析出非法容器长度 */
    private fun drainResidualBulkIn() {
        val conn = connection ?: return
        val ep = bulkIn ?: return
        pendingIn = ByteArray(0)
        val buf = ByteArray(packetInSize)
        repeat(16) {
            val n = conn.bulkTransfer(ep, buf, buf.size, 30)
            if (n <= 0) return
        }
    }

    private fun clearHalt(ep: UsbEndpoint): Int {
        val conn = connection ?: return -1
        return runCatching {
            conn.controlTransfer(0x02, 0x01, 0x00, ep.address, null, 0, 1000)
        }.getOrDefault(-1)
    }

    /** 记录传输失败并在确认物理掉线 / 连续失败时触发断联通知 */
    private fun recordIoFailure(reason: String, deviceGone: Boolean) {
        consecutiveIoErrors++
        val state = when {
            deviceGone -> CameraState.UNPLUGGED
            consecutiveIoErrors >= MAX_CONSECUTIVE_IO_ERRORS -> CameraState.SESSION_LOST
            else -> CameraState.IO_ERROR
        }
        ConnectionDiagnostics.ptp(state, failures = consecutiveIoErrors)
        lastError = reason
        if (deviceGone || consecutiveIoErrors >= MAX_CONSECUTIVE_IO_ERRORS) {
            val wasConnected = isConnected
            closeLocalResources()
            if (wasConnected) {
                Log.w(TAG, "PTP link lost ($reason), notifying UI")
                onConnectionLost?.invoke(reason)
            }
        }
    }

    // ---- PTP 事务核心 ----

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

    private enum class WriteResult { OK, STALLED_ABORTED, IO_ERROR, DEVICE_GONE }

    /**
     * 写一个 PTP 容器到 bulk OUT：
     * - 仅在 EP0 GET_STATUS 证实 bulk OUT STALL 时才清 OUT HALT；
     * - 若处于 DATA_OUT 阶段 STALL（说明相机拒收参数并已在 bulk IN 排队错误响应），绝不重发 DATA_OUT 且绝不清 bulk IN！
     * - 长度恰为 maxPacketSize 整数倍时补发 0 字节 ZLP（PTP/USB 规范要求）。
     */
    private fun bulkWrite(data: ByteArray, timeout: Int, isDataOutPhase: Boolean): WriteResult {
        val conn = connection ?: return WriteResult.IO_ERROR.also { lastBulkError = "OUT: no connection" }
        val ep = bulkOut ?: return WriteResult.IO_ERROR.also { lastBulkError = "OUT: no endpoint" }
        var off = 0
        while (off < data.size) {
            val chunk = minOf(data.size - off, MAX_BULK_CHUNK)
            val slice = if (off == 0 && chunk == data.size) data else data.copyOfRange(off, off + chunk)
            var n = conn.bulkTransfer(ep, slice, slice.size, timeout)
            if (n < 0) {
                val halted = queryEndpointHalted(ep)
                if (halted < 0) {
                    lastBulkError = "OUT n=$n EP0无响应(设备已断开) ep=0x%02X".format(ep.address)
                    return WriteResult.DEVICE_GONE
                }
                if (halted == 1) {
                    clearHalt(ep)
                    haltRecoveries++
                    if (isDataOutPhase) {
                        // DATA_OUT 阶段被相机 STALL：相机已拒收本次写入，并会在 bulk IN 返回错误响应
                        lastBulkError = "OUT DATA STALL(已清 OUT HALT，改读相机错误响应) ep=0x%02X".format(ep.address)
                        Log.w(TAG, "bulkWrite: $lastBulkError")
                        return WriteResult.STALLED_ABORTED
                    }
                    // 命令阶段遇残留 STALL：清 OUT 后重试一次
                    n = conn.bulkTransfer(ep, slice, slice.size, timeout)
                    if (n < 0) {
                        lastBulkError = "OUT n=$n(清 OUT HALT 后仍失败) want=$chunk ep=0x%02X".format(ep.address)
                        return WriteResult.IO_ERROR
                    }
                } else {
                    // halted == 0：端点健康，只是超时；严禁清 HALT
                    lastBulkError = "OUT n=$n 超时(端点未 STALL) want=$chunk timeout=$timeout"
                    Log.w(TAG, "bulkWrite: $lastBulkError")
                    return WriteResult.IO_ERROR
                }
            }
            if (n != chunk) {
                lastBulkError = "OUT n=$n want=$chunk off=$off ep=0x%02X timeout=%d".format(ep.address, timeout)
                Log.w(TAG, "bulkWrite: $lastBulkError")
                return WriteResult.IO_ERROR
            }
            off += n
        }
        // PTP/USB 规范：发送总长度恰为 maxPacketSize 整数倍时补发 ZLP 结束容器
        val maxPkt = ep.maxPacketSize.coerceAtLeast(64)
        if (data.isNotEmpty() && data.size % maxPkt == 0) {
            conn.bulkTransfer(ep, ByteArray(0), 0, timeout)
        }
        return WriteResult.OK
    }

    /**
     * 读一个完整 USB packet：
     * - 返回 ByteArray(0) 表示 ZLP；
     * - 返回 null 表示超时/错误，绝不在未确认 STALL 时盲目发 CLEAR_FEATURE(HALT)。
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
            val halted = queryEndpointHalted(ep)
            when (halted) {
                -1 -> {
                    lastBulkError = "IN n=$n EP0无响应(设备已断开) ep=0x%02X".format(ep.address)
                    Log.w(TAG, "readPacket: $lastBulkError")
                    recordIoFailure("USB 设备已断开", deviceGone = true)
                }
                1 -> {
                    val cleared = clearHalt(ep)
                    haltRecoveries++
                    lastBulkError = "IN n=$n 确认 STALL 已清 HALT=$cleared ep=0x%02X".format(ep.address)
                    Log.w(TAG, "readPacket: $lastBulkError")
                }
                else -> {
                    val st = ptpGetDeviceStatus()
                    lastBulkError = "IN n=$n 超时(端点健康, status=%s) timeout=%d".format(
                        st?.let { rcName(it) } ?: "无", timeout
                    )
                    Log.w(TAG, "readPacket: $lastBulkError")
                }
            }
            return null
        }
        if (n == 0) return ByteArray(0)
        return buf.copyOf(n)
    }

    private fun readContainer(timeout: Int, tidForCancel: Int,
        objectOutput: java.io.OutputStream? = null, objectSize: Int = 0): Response? {
        val acc = ByteArrayOutputStream()
        var zeros = 0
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
        if (objectOutput != null && type == CT_DATA && (tid == tidForCancel || tid == 0)) {
            if (code != OC_GET_OBJECT) {
                lastBulkError = "原片传输操作码不匹配"
                if (connection != null) ptpCancelTransaction(tidForCancel)
                return null
            }
            // RAW 可超过普通容器的 32MB 上限。只有本次请求的原片允许按 ObjectInfo 长度流式写出。
            val leftover = try {
                streamSonyObject(head, length, objectSize, objectOutput) { readPacket(timeout) }
            } catch (e: java.io.IOException) {
                lastBulkError = "原片写入失败：${e.message}"
                null
            }
            if (leftover == null) {
                if (connection != null) ptpCancelTransaction(tidForCancel)
                return null
            }
            pendingIn = leftover
            lastReadInfo = "Sony 原片 len=$objectSize tid=$tid"
            return Response(code, intArrayOf(), ByteArray(0), tid, type)
        }
        if (length < 12 || length > 32 * 1024 * 1024 ||
            (type != CT_RESPONSE && type != CT_DATA && type != CT_EVENT)
        ) {
            lastBulkError = "IN: 非法容器 length=$length type=$type head=" +
                head.take(12).joinToString(" ") { "%02X".format(it) }
            Log.w(TAG, "bad container $lastBulkError -> cancel & drain")
            ptpCancelTransaction(tidForCancel)
            return null
        }
        val (rest, leftover) = readPayload(head, length) { readPacket(timeout) } ?: run {
            lastBulkError = "IN: 容器读取中断，长度=$length $lastBulkError"
            if (connection != null) ptpCancelTransaction(tidForCancel)
            return null
        }
        pendingIn = leftover
        lastReadInfo = "len=$length type=$type code=0x%04X tid=$tid got=${length + leftover.size} leftover=${pendingIn.size} pkt=$packetInSize".format(code)
        val data = if (type == CT_DATA) rest else null
        // DATA 的载荷是图像或协议数据，只有响应和事件带有 32 位参数。
        val count = if (type == CT_DATA) 0 else rest.size / 4
        val params = IntArray(count) { i ->
            ByteBuffer.wrap(rest, i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
        return Response(code, params, data, tid, type)
    }

    /**
     * 执行一个 PTP 事务。
     */
    @Synchronized
    fun transaction(
        opCode: Int,
        params: IntArray = intArrayOf(),
        dataOut: ByteArray? = null,
        expectDataIn: Boolean = false,
        timeoutMs: Int = TIMEOUT_CMD,
        forcedTid: Int? = null,
        objectOutput: java.io.OutputStream? = null,
        objectSize: Int = 0,
    ): Response {
        if (connection == null) return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        val brand = diagnosticBrand()
        return transferLocked(opCode, params, dataOut, expectDataIn, timeoutMs, forcedTid, objectOutput, objectSize)
            .also { if (!it.ok && it.type == CT_RESPONSE) ConnectionDiagnostics.ptpResponse(brand, opCode, it.code) }
    }

    private fun transferLocked(
        opCode: Int, params: IntArray, dataOut: ByteArray?, expectDataIn: Boolean, timeoutMs: Int,
        forcedTid: Int?, objectOutput: java.io.OutputStream?, objectSize: Int,
    ): Response {
        val tid = forcedTid ?: transactionId.getAndIncrement().let { if (it <= 0) 1 else it }
        val dataTimeout = if (timeoutMs == TIMEOUT_CMD) TIMEOUT_DATA else timeoutMs

        when (bulkWrite(container(CT_COMMAND, opCode, tid, params), timeoutMs, isDataOutPhase = false)) {
            WriteResult.OK -> Unit
            WriteResult.DEVICE_GONE -> {
                recordIoFailure("命令发送失败：USB 设备已断开", deviceGone = true)
                return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
            }
            else -> {
                recordIoFailure("命令发送失败：$lastBulkError", deviceGone = false)
                return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
            }
        }

        if (dataOut != null) {
            val framed = ByteBuffer.allocate(12 + dataOut.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(12 + dataOut.size).putShort(CT_DATA.toShort())
                .putShort(opCode.toShort()).putInt(tid).put(dataOut).array()
            when (bulkWrite(framed, dataTimeout, isDataOutPhase = true)) {
                WriteResult.OK -> Unit
                WriteResult.STALLED_ABORTED -> {
                    // 相机拒收数据阶段但可能仍在 bulk IN 发回了具体错误响应码，继续往下读响应阶段！
                }
                WriteResult.DEVICE_GONE -> {
                    recordIoFailure("数据发送失败：USB 设备已断开", deviceGone = true)
                    return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
                }
                WriteResult.IO_ERROR -> {
                    recordIoFailure("数据发送超时：$lastBulkError", deviceGone = false)
                    return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
                }
            }
        }

        var dataContainer: Response? = null
        if (expectDataIn) {
            for (i in 0 until 4) {
                val c = readContainer(dataTimeout, tid, objectOutput, objectSize)
                if (c == null) {
                    if (connection != null) recordIoFailure("读数据阶段失败：$lastBulkError", deviceGone = false)
                    return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
                }
                if (c.tid != tid && c.tid != 0) {
                    Log.w(TAG, "跳过旧数据容器 tid=${c.tid} 期望=$tid")
                    continue
                }
                if (isFujiCamera && (c.type == CT_EVENT || c.type == CT_DATA && c.code != opCode)) continue
                if (c.type == CT_RESPONSE || c.type == CT_EVENT) {
                    consecutiveIoErrors = 0
                    return c.copy(tid = tid)
                }
                dataContainer = c
                break
            }
            if (dataContainer == null) {
                if (connection != null) recordIoFailure("未收到匹配 TID=$tid 的数据容器", deviceGone = false)
                return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
            }
        }

        var response: Response? = null
        for (i in 0 until 5) {
            val c = readContainer(timeoutMs, tid)
            if (c == null) {
                if (connection != null) recordIoFailure("读响应阶段失败：$lastBulkError", deviceGone = false)
                return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
            }
            if (isFujiCamera && c.type != CT_RESPONSE) continue
            if (c.tid == tid || c.tid == 0) {
                response = c
                break
            }
            Log.w(TAG, "跳过旧响应 tid=${c.tid} 期望=$tid code=0x%04X".format(c.code))
        }
        val resp = response ?: run {
            if (connection != null) recordIoFailure("未收到匹配 TID=$tid 的响应容器", deviceGone = false)
            return Response(RC_LOCAL_IO, intArrayOf(), null, tid)
        }

        consecutiveIoErrors = 0
        // 若相机回报会话已失效，及时通知上层（避免假连接）
        if (resp.code == RC_SESSION_NOT_OPEN && opCode != OC_OPEN_SESSION) {
            ConnectionDiagnostics.ptp(CameraState.SESSION_LOST)
            val wasConnected = isConnected
            closeLocalResources()
            if (wasConnected) onConnectionLost?.invoke("相机已关闭 PTP 会话 (0x2003)")
            return resp.copy(tid = tid)
        }
        return if (dataContainer != null) {
            Response(resp.code, resp.params, dataContainer.data, tid)
        } else resp.copy(tid = tid)
    }

    private fun getDeviceInfoInternal(): ByteArray? {
        val r = transaction(OC_GET_DEVICE_INFO, expectDataIn = true)
        note("1001-deviceinfo", r)
        return if (r.code == RC_OK) r.data else null
    }

    // ---- 设备信息解析 ----

    private fun parseDeviceInfo(raw: ByteArray): DeviceInfo = DeviceInfo.parse(raw).also {
        Log.i(TAG, "DeviceInfo vendorExt=${it.vendorExtensionId} model=${it.model} " +
            "ops=${it.operations.size} events=${it.events.size} props=${it.properties.size}")
    }

    fun extractJpeg(payload: ByteArray?): ByteArray? = extractJpegStatic(payload)

    internal class Cursor(private val b: ByteArray) {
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
            return (u16().toLong()) or ((u16().toLong()) shl 16)
        }
        fun array(sixteenBitItems: Boolean): List<Int> {
            val n = u32().toInt()
            val itemSize = if (sixteenBitItems) 2 else 4
            if (n !in 0..4096 || n > remaining() / itemSize) {
                pos = b.size
                return emptyList()
            }
            return (0 until n).map { if (sixteenBitItems) u16() else u32().toInt() }
        }
        fun string(): String {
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
        fun value(type: Int): ByteArray {
            val size = when (type) {
                DT_INT8, DT_UINT8 -> 1
                DT_INT16, DT_UINT16 -> 2
                DT_INT32, DT_UINT32 -> 4
                DT_INT64, DT_UINT64 -> 8
                DT_STRING -> {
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

    @Synchronized
    fun getVendorPropCodes(): IntArray {
        if (!isNikonCamera) return intArrayOf()
        val r = transaction(OC_NIKON_GET_VENDOR_PROPS, expectDataIn = true, timeoutMs = 5000)
        note("90CA-vendorProps", r)
        if (!r.ok || r.data == null || r.data.isEmpty()) return intArrayOf()
        val d = r.data
        val out = ArrayList<Int>()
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

    /** 读属性描述（支持按连接期缓存，避免同一次刷新重复查同一个 Desc） */
    @Synchronized
    fun getDevicePropDesc(code: Int, timeoutMs: Int = PROP_TIMEOUT, forceRefresh: Boolean = false): PropDesc? {
        if (!forceRefresh) {
            propDescCache[code]?.let { return it }
            if (code in propDescFailed) return null
        }
        val r = transaction(OC_GET_DEVICE_PROP_DESC, intArrayOf(code), expectDataIn = true, timeoutMs = timeoutMs)
        note("1014-desc-${codeHex(code)}", r)
        if (!r.ok || r.data == null) {
            if (r.code == RC_OPERATION_NOT_SUPPORTED || r.code == RC_DEVICE_PROP_NOT_SUPPORTED ||
                r.code == RC_PARAMETER_NOT_SUPPORTED
            ) {
                propDescFailed += code
            }
            Log.w(TAG, "GetDevicePropDesc ${codeHex(code)} -> ${rcName(r.code)}")
            return null
        }
        val parsed = parsePropDescStatic(r.data) ?: return null
        propDescCache[code] = parsed
        propDescFailed.remove(code)
        synchronized(propDescInfo) {
            propDescInfo[code] = "dt=0x%04X ro=%s enums=%d cur=%s".format(
                parsed.dataType,
                if (parsed.readOnly) "Y" else "N",
                parsed.enumValues.size,
                parsed.currentRaw.joinToString("") { "%02X".format(it) }
            )
        }
        return parsed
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

    @Synchronized
    fun getDeviceProp(code: Int, timeoutMs: Int = PROP_TIMEOUT): PropDesc? {
        getDevicePropDesc(code, timeoutMs)?.let { return it }
        val raw = getDevicePropValue(code, timeoutMs) ?: return null
        val type = guessDataType(code)
        return PropDesc(code, type, false, raw, raw)
    }

    private fun guessDataType(code: Int): Int = when (code) {
        DPC_BATTERY_LEVEL, DP_NIKON_RECORDING_MEDIA -> DT_UINT8
        DPC_EXPOSURE_INDEX, DPC_FNUMBER -> DT_UINT16
        DPC_EXPOSURE_TIME, DPC_EXPOSURE_BIAS, DP_NIKON_SHUTTER -> DT_UINT32
        else -> DT_UINT32
    }

    /** 按机身真实属性类型切换尼康记录介质（0xD10B 为 1 字节 DT_UINT8：0=SD卡，1=SDRAM） */
    @Synchronized
    private fun setNikonRecordingMedia(toSdram: Boolean): Boolean {
        if (!isNikonCamera) return false
        if (vendorPropCodes.isNotEmpty() && DP_NIKON_RECORDING_MEDIA !in vendorPropCodes) return false
        val target = if (toSdram) 1 else 0
        val ok = writePropSmart(DP_NIKON_RECORDING_MEDIA, target) { v -> abs(v - target).toDouble() }
        if (ok) recordingMediaSwitchedToSdram = toSdram
        return ok
    }

    // ---- 能力查询：快门范围 / ISO 列表 ----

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
            return txt.toDoubleOrNull()?.let { if (it > 1000) it / 10000.0 else it }
        }
        val v = toUInt32(raw)
        if (v == 0 || isSpecialNikonShutterRaw(v)) return null
        return if (code == DP_NIKON_SHUTTER) {
            val n = (v ushr 16) and 0xFFFF
            val d = v and 0xFFFF
            if (n > 0 && d > 0) n.toDouble() / d else null
        } else {
            // PTP 标准 0x500D：单位 0.1ms (1/10000s)
            v.toDouble() / 10000.0
        }
    }

    @Synchronized
    fun shutterRangeSeconds(): ShutterRange {
        tether?.let { return it.shutterRange }
        sony?.let { return it.shutterRange }
        cachedShutterRange?.let { return it }
        val candidates = ArrayList<Double>()
        val source = "相机属性"
        var hasBulbInDesc = false
        val d100 = runCatching { getDevicePropDesc(DP_NIKON_SHUTTER) }.getOrNull()
        if (d100 != null) {
            if (hasBulbInPropDesc(d100)) hasBulbInDesc = true
            d100.enumValues.mapNotNull { shutterRawToSeconds(it, DP_NIKON_SHUTTER, d100.dataType) }
                .forEach { candidates += it }
            shutterRawToSeconds(d100.rangeMin, DP_NIKON_SHUTTER, d100.dataType)?.let { candidates += it }
            shutterRawToSeconds(d100.rangeMax, DP_NIKON_SHUTTER, d100.dataType)?.let { candidates += it }
        }
        if (candidates.isEmpty()) {
            val std = runCatching { getDevicePropDesc(DPC_EXPOSURE_TIME) }.getOrNull()
            if (std != null) {
                if (hasBulbInPropDesc(std)) hasBulbInDesc = true
                std.enumValues.mapNotNull { shutterRawToSeconds(it, DPC_EXPOSURE_TIME, std.dataType) }
                    .forEach { candidates += it }
                shutterRawToSeconds(std.rangeMin, DPC_EXPOSURE_TIME, std.dataType)?.let { candidates += it }
                shutterRawToSeconds(std.rangeMax, DPC_EXPOSURE_TIME, std.dataType)?.let { candidates += it }
            }
        }
        if (hasBulbInDesc) bulbEnumSupported = true
        val ops = deviceInfo?.operations.orEmpty()
        val bulbCapable = hasBulbInDesc ||
            ops.isEmpty() ||
            OC_NIKON_TERMINATE_CAPTURE in ops ||
            OC_TERMINATE_OPEN_CAPTURE in ops
        val valid = candidates.filter { it > 0 && it < 100.0 }.distinct().sorted()
        val result = if (valid.isNotEmpty()) {
            ShutterRange(valid.first(), valid.last(), source, supportsBulb = bulbCapable)
        } else {
            ShutterRange(
                1.0 / 8000.0,
                DEFAULT_MAX_TIMED_SHUTTER_SEC,
                if (isNikonCamera) "机型默认(D610 1/8000s)" else "通用默认",
                supportsBulb = bulbCapable,
            )
        }
        cachedShutterRange = result
        return result
    }

    @Synchronized
    fun isoValues(): List<Int> {
        tether?.let { return it.isoValues }
        sony?.let { return it.isoValues }
        cachedIsoValues?.let { return it }
        val out = LinkedHashSet<Int>()
        val std = runCatching { getDevicePropDesc(DPC_EXPOSURE_INDEX, 3000) }.getOrNull()
        if (std != null && std.enumValues.isNotEmpty()) {
            std.enumValues.forEach { raw ->
                val v = decodePropValue(std.dataType, raw)
                if (v in 25..1024000) out += v
            }
        }
        if (out.isEmpty() && DP_NIKON_ISO in vendorPropCodes) {
            val nikon = runCatching { getDevicePropDesc(DP_NIKON_ISO, 3000) }.getOrNull()
            if (nikon != null && nikon.enumValues.isNotEmpty()) {
                nikon.enumValues.forEach { raw ->
                    val v = decodePropValue(nikon.dataType, raw)
                    if (v in 25..1024000) out += v
                }
            }
        }
        if (out.isEmpty()) {
            val cur = getDevicePropValue(DPC_EXPOSURE_INDEX)?.let {
                if (it.size >= 4) toUInt32(it) else toUInt16(it)
            }
            if (cur != null && cur in 25..1024000) out += cur
        }
        val result = if (out.isNotEmpty()) out.sorted() else {
            listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200)
        }
        cachedIsoValues = result
        return result
    }

    @Synchronized
    fun loadEnumValues() {
        if (!isNikonCamera) return
        val sd = runCatching { getDevicePropDesc(DP_NIKON_SHUTTER) }.getOrNull()
        if (sd != null) {
            bulbEnumSupported = hasBulbInPropDesc(sd)
            shutterEnumValues = sd.enumValues.map { toUInt32(it) }
                .filter { it != 0 && !isSpecialNikonShutterRaw(it) }
        }
        if (shutterEnumValues.isEmpty()) {
            val sd2 = runCatching { getDevicePropDesc(DPC_EXPOSURE_TIME) }.getOrNull()
            if (sd2 != null) {
                if (hasBulbInPropDesc(sd2)) bulbEnumSupported = true
                shutterEnumValues = sd2.enumValues.map { toUInt32(it) }
                    .filter { it > 0 && !isSpecialNikonShutterRaw(it) }
            }
        }
        val id = runCatching { getDevicePropDesc(DPC_EXPOSURE_INDEX) }.getOrNull()
        if (id != null) {
            isoEnumValues = id.enumValues.map { decodePropValue(id.dataType, it) }
                .filter { it in 25..1024000 }
        }
        Log.i(TAG, "Nikon enums: shutter=${shutterEnumValues.size} bulb=$bulbEnumSupported iso=${isoEnumValues.size}")
    }

    private fun shutterValueFor(sec: Double): Int {
        val raw = secondsToNikonShutterRaw(sec)
        if (shutterEnumValues.isEmpty()) return raw
        return shutterEnumValues.minByOrNull { abs(shutterRawToSec(it) - sec) } ?: raw
    }

    private fun maxTimedShutterSec(): Double =
        (tether?.shutterRange ?: sony?.shutterRange ?: cachedShutterRange)?.maxSec?.takeIf { it > 0 } ?: DEFAULT_MAX_TIMED_SHUTTER_SEC

    /**
     * 安全写属性：
     * - 先查 PropDesc（实时刷新以拿到当前拨盘模式下的最新 readOnly 状态）；
     * - 若机身标明 readOnly（例如转盘不在 M/S 档或开启自动 ISO），直接拒绝写入而不向机身硬发导致 STALL；
     * - 从枚举里挑最接近合法值，按真实 DataType 编码。
     */
    @Synchronized
    private fun writePropSmart(
        code: Int,
        desiredRaw: Int,
        excludeValues: Set<Int> = setOf(-1),
        score: (Int) -> Double,
    ): Boolean {
        val desc = runCatching { getDevicePropDesc(code, 3000, forceRefresh = true) }.getOrNull()
        if (desc?.readOnly == true) {
            lastWriteInfo = "0x%04X 只读(请确认相机转盘处于 M 档 / 关闭自动 ISO)，已拦截写入".format(code)
            Log.w(TAG, "writePropSmart: $lastWriteInfo")
            return false
        }
        val dt = desc?.dataType ?: guessDataType(code)
        val enums = desc?.enumValues?.map { decodePropValue(dt, it) }
            ?.filter { it !in excludeValues } ?: emptyList()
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

    /** 查询机身当前快门是否已处于 Bulb (0xFFFFFFFF) */
    @Synchronized
    fun isCurrentShutterBulb(): Boolean {
        tether?.let { return !isCaptureActive && it.refresh() && it.inBulb }
        sony?.let { return it.refresh() && it.shutter?.value == 0 }
        if (!isConnected) return false
        if (isNikonCamera) {
            val raw = getDevicePropValue(DP_NIKON_SHUTTER)
            if (raw != null && raw.size >= 4) return isBulbShutterRaw(toUInt32(raw))
        }
        val std = getDevicePropValue(DPC_EXPOSURE_TIME)
        return std != null && std.size >= 4 && isBulbShutterRaw(toUInt32(std))
    }

    @Synchronized
    private fun writeBulbProp(code: Int): Boolean {
        val desc = runCatching { getDevicePropDesc(code, 3000, forceRefresh = true) }.getOrNull()
        if (desc?.readOnly == true) {
            lastWriteInfo = "0x%04X 只读(B门需将相机模式转盘旋至 M 档)，已拦截写入".format(code)
            Log.w(TAG, "writeBulbProp: $lastWriteInfo")
            return false
        }
        if (desc != null && desc.currentRaw.size >= 4 && isBulbShutterRaw(toUInt32(desc.currentRaw))) {
            lastWriteInfo = "0x%04X 当前已为 Bulb(0xFFFFFFFF)".format(code)
            return true
        }
        val dt = desc?.dataType ?: guessDataType(code)
        val bytes = encodePropValue(dt, NIKON_SHUTTER_BULB)
        val r = transaction(OC_SET_DEVICE_PROP_VALUE, intArrayOf(code), dataOut = bytes)
        lastWriteInfo = "0x%04X 写入 Bulb(0xFFFFFFFF) dt=0x%04X bytes=${bytes.size} resp=0x%04X %s".format(
            code, dt, r.code and 0xFFFF, rcName(r.code)
        )
        note("1016-bulb-${codeHex(code)}", r)
        Log.i(TAG, "writeBulbProp: $lastWriteInfo")
        return r.ok
    }

    /**
     * 将机身快门切换为 B 门（Bulb = 0xFFFFFFFF）。
     * 尼康单反（D610 等）在 M 档下支持 0xD100 = 0xFFFFFFFF，常规快门上限（30s）以上曝光均须先切至 Bulb。
     */
    @Synchronized
    fun setBulbShutter(): Boolean {
        tether?.let { return writeTether(it) { setShutter(0.0, bulb = true) } }
        sony?.let { return !isCaptureActive && it.setShutter(0.0, bulb = true) }
        if (!isConnected) return false
        ensureNikonPc()
        if (isNikonCamera && writeBulbProp(DP_NIKON_SHUTTER)) return true
        return writeBulbProp(DPC_EXPOSURE_TIME)
    }

    @Synchronized
    fun setShutterSeconds(sec: Double): Boolean {
        tether?.let { return writeTether(it) { setShutter(sec, needsBulbMode(sec, maxTimedShutterSec())) } }
        sony?.let { return !isCaptureActive && it.setShutter(sec, needsBulbMode(sec, maxTimedShutterSec())) }
        if (!isConnected) return false
        ensureNikonPc()
        // 超过机身常规快门上限（通常 30s）：自动切换机身快门至 Bulb (0xFFFFFFFF)，拍摄时由 captureBulb 精准定时收尾
        if (needsBulbMode(sec, maxTimedShutterSec())) {
            return setBulbShutter()
        }
        val specialSet = setOf(0, NIKON_SHUTTER_BULB, NIKON_SHUTTER_TIME, NIKON_SHUTTER_X250)
        val wanted = shutterValueFor(sec)
        if (isNikonCamera && writePropSmart(DP_NIKON_SHUTTER, wanted, excludeValues = specialSet) { v ->
                abs(shutterRawToSec(v) - sec)
            }) return true
        val rawStd = secondsToPtpShutterRaw(sec)
        return writePropSmart(DPC_EXPOSURE_TIME, rawStd, excludeValues = specialSet) { v ->
            abs(v / 10000.0 - sec)
        }
    }

    /** 某些机身允许触发快门但不允许改快门值。必须重新读取，不能使用缓存的曝光。 */
    @Synchronized
    internal fun currentTimedShutterSeconds(): Double? {
        if (!isConnected) return null
        sony?.let { return if (it.refresh()) sonyShutterSeconds else null }
        tether?.let { return if (!isCaptureActive && it.refresh()) it.seconds else null }
        if (isNikonCamera) {
            val raw = getDevicePropValue(DP_NIKON_SHUTTER)
            if (raw != null && raw.size == 4) return shutterRawToSeconds(raw, DP_NIKON_SHUTTER, DT_UINT32)
        }
        val raw = getDevicePropValue(DPC_EXPOSURE_TIME) ?: return null
        if (raw.size != 4) return null
        return shutterRawToSeconds(raw, DPC_EXPOSURE_TIME, DT_UINT32)
    }

    private fun apertureBlocked(): String? = when {
        !isConnected -> "请先连接相机"
        isTetherCamera -> "请在${tetherBrand}机身调节光圈"
        isCaptureActive -> "曝光中，请结束后再调光圈"
        else -> null
    }

    @Synchronized
    internal fun apertureOptions(): CameraAperture.Options {
        apertureBlocked()?.let { return CameraAperture.Options(null, emptyList(), it) }
        if (isNikonCamera) ensureNikonPc()
        val options = sony?.apertureOptions() ?: ptpAperture.options()
        apertureInfo = "0x5007 当前=${options.current} 档位数=${options.values.size} ${options.hint}"
        return options
    }

    @Synchronized
    internal fun setAperture(target: Int, relative: Boolean = false): CameraAperture.Result {
        apertureBlocked()?.let { return CameraAperture.Result(null, it, it) }
        if (isNikonCamera) ensureNikonPc()
        val result = if (relative) {
            sony?.stepAperture(target) ?: CameraAperture.Result(null, "请重新读取光圈", "当前相机不支持步进")
        } else sony?.setAperture(target) ?: ptpAperture.set(target)
        apertureInfo = "${result.detail} · ${result.message}"
        lastWriteInfo = apertureInfo
        return result
    }

    @Synchronized
    fun setIso(iso: Int): Boolean {
        tether?.let { return writeTether(it) { setIso(iso) } }
        sony?.let { return !isCaptureActive && it.setIso(iso) }
        ensureNikonPc()
        if (writePropSmart(DPC_EXPOSURE_INDEX, iso) { v -> abs(v - iso).toDouble() }) return true
        if (isNikonCamera && DP_NIKON_ISO in vendorPropCodes) {
            return writePropSmart(DP_NIKON_ISO, iso) { v -> abs(v - iso).toDouble() }
        }
        return false
    }

    @Synchronized
    fun setManualExposure(): Boolean {
        if (isSonyCamera) return false // 机身模式转盘切换
        if (!isNikonCamera) return false
        val code = if (DP_NIKON_EXPOSURE_PROGRAM in vendorPropCodes)
            DP_NIKON_EXPOSURE_PROGRAM else DPC_EXPOSURE_PROGRAM_MODE
        return writePropSmart(code, 1) { v -> abs(v - 1).toDouble() }
    }

    // ---- 存储位置与拍摄 ----

    /** PHONE 为解算等旧流程请求回传，PHONE_ONLY 明确禁止改存卡。 */
    enum class StorageTarget { CAMERA_SD, PHONE, BOTH, PHONE_ONLY }

    @Synchronized
    internal fun refreshStorage() {
        if (isConnected && !isCaptureActive) (tether as? FujiRemote)?.refreshStorage()
    }

    @Synchronized
    internal fun photoStorage(saved: String?, legacyDownload: Boolean): PhotoStorage {
        if (!isConnected) return PhotoStorage.offline
        sony?.let { return PhotoStorage(PhotoStorage.Driver.SONY, it.storageMode, it.storageModes) }
        return when (val remote = tether) {
            is FujiRemote -> PhotoStorage(PhotoStorage.Driver.FUJI, remote.storageMode, remote.storageModes)
            is CanonRemote -> PhotoStorage.local(PhotoStorage.Driver.CANON, remote.storageModes, saved, legacyDownload)
            else -> PhotoStorage.local(if (isNikonCamera) PhotoStorage.Driver.NIKON else PhotoStorage.Driver.PTP,
                nikonStorageModes, saved, legacyDownload)
        }
    }

    /** 只改变支持读回的机身属性。其他机型的选择随每次快门下发，无需预写机身。 */
    @Synchronized
    internal fun setBodyStorage(session: UsbDevice, mode: PhotoDestination): String? {
        if (!isConnected || device !== session) return "相机连接已变更，请重新选择"
        if (isCaptureActive) return "正在拍摄，请稍后再切换存储位置"
        val fuji = tether as? FujiRemote
        val alpha = sony
        val failure = when {
            fuji != null -> if (fuji.setStorageMode(mode)) null else fuji.error
            alpha != null -> if (alpha.setStorageMode(mode)) null else alpha.storageError
            else -> "该机身不支持写入存储位置"
        }?.ifBlank { "机身未确认存储位置，请刷新后重试" }
        lastWriteInfo = "存储位置 $mode · " + (failure ?: "已读回")
        return failure
    }

    /**
     * 触发拍摄并等待曝光与写卡完成：
     * - 当 [exposureSec] 超过机身常规快门上限（通常 30s），或机身当前快门已处于 Bulb 时，
     *   自动走 [captureBulb]（置 B 门 → 0x9207 开快门 → 精准计时 + 0x90C7 保活 → 0x920C 关快门 → 等待写卡就绪）；
     * - 常规快门（<=30s）优先用 0x9207(0xFFFFFFFF, media)（不预对焦，夜间对星点不会因 AF 失焦卡死）；
     * - 仅在相机明确回复「不支持该操作/参数」时才回退备选快门指令，超时/Busy 绝不重复砸快门；
     * - 触发成功后轮询 0x90C8 DeviceReady + 0x90C7 GetEvent 直到本次拍摄完成。
     */
    fun captureTo(
        target: StorageTarget,
        exposureSec: Double = 1.0,
        onBulbProgress: (elapsedSec: Double, totalSec: Double) -> Unit = { _, _ -> },
        onBulbClosing: () -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): Response {
        val brand = diagnosticBrand()
        if (!isConnected) {
            ConnectionDiagnostics.ptpFailure(brand, CameraPhase.CAPTURE, RC_SESSION_NOT_OPEN)
            return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        }
        val needBulb = needsBulbMode(exposureSec, maxTimedShutterSec()) ||
            (isNikonCamera && isCurrentShutterBulb())
        return performCapture(target, exposureSec, needBulb, onBulbProgress, onBulbClosing, isCancelled)
            .also { if (!it.ok) ConnectionDiagnostics.ptpFailure(brand,
                if (needBulb) CameraPhase.BULB else CameraPhase.CAPTURE, it.code) }
    }

    private fun performCapture(
        target: StorageTarget, exposureSec: Double, needBulb: Boolean,
        onBulbProgress: (Double, Double) -> Unit, onBulbClosing: () -> Unit, isCancelled: () -> Boolean,
    ): Response {
        tether?.let {
            return captureTether(it, target, exposureSec, needBulb, onBulbProgress, onBulbClosing, isCancelled)
        }
        sony?.let {
            return captureSony(it, target, exposureSec, needBulb, onBulbProgress, onBulbClosing, isCancelled)
        }
        if (needBulb) {
            return captureBulb(
                target = target,
                durationSec = exposureSec.coerceIn(0.5, MAX_BULB_EXPOSURE_SEC),
                onProgress = onBulbProgress,
                onClosing = onBulbClosing,
                isCancelled = isCancelled,
            )
        }
        if (!captureActive.compareAndSet(false, true)) {
            return Response(RC_DEVICE_BUSY, intArrayOf(), null)
        }
        return try {
            val triggerResp = triggerTimedCaptureLocked(target)
            if (triggerResp.ok) {
                waitCaptureComplete(exposureSec, isCancelled)
            }
            triggerResp
        } finally {
            captureActive.set(false)
        }
    }

    private inline fun writeTether(remote: TetherRemote, change: TetherRemote.() -> Boolean): Boolean {
        if (isCaptureActive) return false
        val ok = remote.change()
        lastWriteInfo = if (ok) remote.diagnostic else remote.error
        return ok
    }

    private fun captureTether(
        remote: TetherRemote, target: StorageTarget, duration: Double, bulb: Boolean,
        progress: (Double, Double) -> Unit, closing: () -> Unit, cancelled: () -> Boolean,
    ): Response {
        if (!captureActive.compareAndSet(false, true)) return Response(RC_DEVICE_BUSY, intArrayOf(), null)
        return try {
            val expected = target.expectedDestination
            if (remote is FujiRemote && expected != null && !remote.verifyStorageMode(expected)) {
                lastError = remote.error
                return Response(RC_STORE_NOT_AVAILABLE, intArrayOf(), null)
            }
            if (remote is CanonRemote && expected != null && expected !in remote.storageModes) {
                lastError = "佳能当前不支持该存储位置，未触发快门"
                return Response(RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null)
            }
            val r = remote.capture(duration, bulb, target != StorageTarget.CAMERA_SD, progress, closing) {
                tether !== remote || cancelled()
            }
            if (!r.ok) lastError = remote.error
            transferNote(when {
                !r.ok -> remote.error.ifBlank { rcName(r.code) }
                remote is FujiRemote && target == StorageTarget.CAMERA_SD -> "富士已确认存储卡新增照片"
                remote is FujiRemote -> "富士已收到本次拍摄的 JPEG"
                else -> "佳能已确认新照片存卡"
            })
            r
        } finally {
            captureActive.set(false)
        }
    }

    private fun captureSony(
        remote: SonyRemote, target: StorageTarget, duration: Double, bulb: Boolean,
        progress: (Double, Double) -> Unit, closing: () -> Unit, cancelled: () -> Boolean,
    ): Response {
        // Sony 以机身实时返回的保存方式为准，不能像尼康一样用拍摄参数改变目的地。
        if (!duration.isFinite() || duration <= 0) return SonyRemote.result(RC_INVALID_PARAMETER)
        if (!captureActive.compareAndSet(false, true)) return SonyRemote.result(RC_DEVICE_BUSY)
        return try {
            remote.capture(duration.coerceAtMost(MAX_BULB_EXPOSURE_SEC), bulb, progress, closing, target.expectedDestination) {
                sony !== remote || cancelled()
            }
        } finally {
            captureActive.set(false)
        }
    }

    /** 不在 UI 线程操作 USB。标准 PTP 仅根据标准命令判断写卡和双存。 */
    internal val nikonStorageModes: Set<PhotoDestination>
        get() = NikonStorage.modes(deviceInfo?.operations.orEmpty(), isNikonCamera)

    /**
     * 仅供临时解算回传。尼康 0x9207 按 libgphoto2 对 DeviceBusy / InvalidStatus / 0xA207 短暂重试；
     * 若机身只接受 1 参数形式（如 D3x 返回 ParameterNotSupported）则退回 1 参数形式。
     */
    private fun nikonCaptureRecMedia(target: StorageTarget): Response {
        val media = if (target == StorageTarget.PHONE) 1 else 0
        var last = Response(RC_GENERAL_ERROR, intArrayOf(), null)
        var useOneArg = false
        for (attempt in 0 until 10) {
            last = if (useOneArg) {
                transaction(OC_NIKON_CAPTURE_REC_MEDIA, intArrayOf(0xFFFFFFFF.toInt()), timeoutMs = 10000)
            } else {
                transaction(
                    OC_NIKON_CAPTURE_REC_MEDIA,
                    intArrayOf(0xFFFFFFFF.toInt(), media),
                    timeoutMs = 10000,
                )
            }
            if (last.ok) return last
            if (last.code == RC_PARAMETER_NOT_SUPPORTED && !useOneArg) {
                useOneArg = true
                continue
            }
            if (!isNikonCaptureRetryable(last.code)) return last
            runCatching { Thread.sleep(200L + attempt * 40L) }
        }
        return last
    }

    /**
     * 尼康拍摄触发：优先按目标介质走 0x9207；若目标是手机(SDRAM)但机身拒绝
     * （例如 SDRAM 中仍有未取走图像或机身繁忙），自动回退为存卡拍摄，
     * 至少保证照片落地，再由取图流程从卡上取回。
     */
    private fun nikonCaptureWithMediaFallback(target: StorageTarget): Response {
        val first = nikonCaptureRecMedia(target)
        if (first.ok || target != StorageTarget.PHONE) return first
        if (first.code == RC_LOCAL_IO || first.code == RC_SESSION_NOT_OPEN ||
            first.code == RC_TRANSACTION_CANCELLED
        ) return first
        transferNote("SDRAM 拍摄被拒(0x%04X)，回退存卡拍摄".format(first.code))
        val card = nikonCaptureRecMedia(StorageTarget.CAMERA_SD)
        return if (card.ok) card else Response(card.code, intArrayOf(first.code, card.code), card.data, card.tid)
    }

    @Synchronized
    private fun triggerTimedCaptureLocked(target: StorageTarget): Response {
        val result = triggerPtpLocked(target, bulb = false)
        note("capture-${target.name}", result)
        transferNote("拍摄触发 ${target.name} -> 0x%04X %s".format(result.code and 0xFFFF, rcName(result.code)))
        return result
    }

    private fun triggerPtpLocked(target: StorageTarget, bulb: Boolean): Response {
        if (!isConnected) return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        val ticket = photoTicket
        photoTicket = null
        if (target == StorageTarget.BOTH || target == StorageTarget.PHONE_ONLY) {
            if (ticket == null || ticket.target != target || ticket.session !== connection || ticket.accepted) {
                lastError = "未能确认本次照片的拍摄基线，请重试"
                return Response(RC_ACCESS_DENIED, intArrayOf(), null)
            }
        }
        ensureNikonPc()
        val ops = deviceInfo?.operations.orEmpty()
        if (target == StorageTarget.PHONE) return triggerTemporaryPhoto(ops, bulb)

        val result = NikonStorage.trigger(ops, isNikonCamera, target, bulb,
            prepareCard = {
                // 仅恢复解算时曾切到内存的旧机身，0x9207 的显式介质无需改属性。
                if (!recordingMediaSwitchedToSdram) true else {
                    val ok = setNikonRecordingMedia(false) &&
                        getDevicePropValue(DP_NIKON_RECORDING_MEDIA)?.firstOrNull() == 0.toByte()
                    if (!ok) recordingMediaSwitchedToSdram = true
                    ok
                }
            },
            send = { op, args -> transaction(op, args, timeoutMs = 10000) })
        if (result.ok && (target == StorageTarget.BOTH || target == StorageTarget.PHONE_ONLY)) {
            ticket?.accepted = true
            photoTicket = ticket
        } else if (!result.ok && result.code == RC_OPERATION_NOT_SUPPORTED) {
            lastError = if (bulb) "机身不支持在该存储位置使用 B 门，请改用常规快门或其他位置"
                else "机身不支持所选存储位置，请重新选择"
        }
        return result
    }

    /** 极轴解算仍允许 SDRAM 失败后从本次写卡结果取图。用户的明确存储选择不走这里。 */
    private fun triggerTemporaryPhoto(ops: Set<Int>, bulb: Boolean): Response {
        val attempts = ArrayList<Response>(3)
        fun fallback() = attempts.isEmpty() || when (attempts.last().code) {
            RC_OPERATION_NOT_SUPPORTED, RC_PARAMETER_NOT_SUPPORTED, RC_INVALID_PARAMETER -> true
            else -> false
        }
        if (isNikonCamera && (ops.isEmpty() || OC_NIKON_CAPTURE_REC_MEDIA in ops)) {
            attempts.add(nikonCaptureWithMediaFallback(StorageTarget.PHONE))
        }
        if (bulb && fallback() && (ops.isEmpty() || OC_INITIATE_OPEN_CAPTURE in ops)) {
            attempts.add(transaction(OC_INITIATE_OPEN_CAPTURE, intArrayOf(0, 0), timeoutMs = 10000))
        }
        if (fallback()) {
            if (isNikonCamera) setNikonRecordingMedia(toSdram = true)
            attempts.add(transaction(OC_INITIATE_CAPTURE, intArrayOf(0, 0), timeoutMs = 10000))
        }
        if (!bulb && isNikonCamera && fallback() && (ops.isEmpty() || OC_NIKON_CAPTURE in ops)) {
            attempts.add(transaction(OC_NIKON_CAPTURE, intArrayOf(0), timeoutMs = 10000))
        }
        val last = attempts.last()
        return if (last.ok) last else Response(last.code, IntArray(attempts.size) { attempts[it].code }, last.data, last.tid)
    }

    /**
     * B 门（Bulb）超长曝光（>30s 天文深空拍摄）：
     * 1) 确保相机处于 PC 控制模式并将快门设为 Bulb (0xFFFFFFFF，需机身物理转盘在 M 档)；
     * 2) 用 0x9207(0xFFFFFFFF, media) 打开快门（不预对焦）；
     * 3) 使用单调时钟 System.nanoTime() 精准等待 [durationSec] 秒，期间每 2 秒轮询 0x90C7 保活防 USB 休眠断联；
     * 4) 无论正常到期还是用户中途取消，finally 块均强制发送 0x920C TerminateCapture(0, 0)（回退 0x1018）关闭快门，
     *    绝不让快门卡在常开状态；
     * 5) 关快门后轮询 0x90C8 DeviceReady + 0x90C7 等待写卡/降噪完成再返回。
     *
     * 注意：本方法不在整个曝光等待期间持有对象监视器锁，仅单次 PTP 事务加锁，
     * 因此中途拔线时 forceCloseLocal() 可立即生效而不会卡死。
     */
    fun captureBulb(
        target: StorageTarget,
        durationSec: Double,
        onProgress: (elapsedSec: Double, totalSec: Double) -> Unit = { _, _ -> },
        onClosing: () -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): Response {
        if (!isConnected) return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        tether?.let { return captureTether(it, target, durationSec, true, onProgress, onClosing, isCancelled) }
        sony?.let { return captureSony(it, target, durationSec, true, onProgress, onClosing, isCancelled) }
        if (target == StorageTarget.PHONE_ONLY && OC_NIKON_CAPTURE_REC_MEDIA !in deviceInfo?.operations.orEmpty()) {
            lastError = "该机身不支持仅手机 B 门，未触发快门"
            return Response(RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null)
        }
        if (!captureActive.compareAndSet(false, true)) {
            return Response(RC_DEVICE_BUSY, intArrayOf(), null)
        }
        return try {
            val safeDuration = durationSec.coerceIn(0.5, MAX_BULB_EXPOSURE_SEC)
            // 1) 确保快门切到 Bulb (0xFFFFFFFF)
            val bulbReady = setBulbShutter() || isCurrentShutterBulb()
            if (!bulbReady) {
                lastError = lastWriteInfo.ifBlank { "无法切至 B 门，请确认相机模式转盘处于 M 档" }
                return Response(RC_ACCESS_DENIED, intArrayOf(), null)
            }
            // 给机身留一点状态稳定时间再开快门
            runCatching { Thread.sleep(120) }
            if (!isConnected || isCancelled()) {
                return Response(RC_TRANSACTION_CANCELLED, intArrayOf(), null)
            }

            // 2) 开启 B 门曝光
            val startResp = startBulbCaptureLocked(target)
            note("bulb-start-${target.name}", startResp)
            if (!startResp.ok) {
                return startResp
            }

            var shutterOpen = true
            var terminateResp: Response? = null
            var userCancelled = false
            try {
                // 3) 精准计时等待 + 每 2s 保活心跳
                val startNanos = System.nanoTime()
                val targetNanos = startNanos + (safeDuration * 1_000_000_000.0).toLong()
                var lastKeepAliveNanos = startNanos
                onProgress(0.0, safeDuration)

                while (isConnected) {
                    if (isCancelled()) {
                        userCancelled = true
                        break
                    }
                    val now = System.nanoTime()
                    val elapsedSec = (now - startNanos) / 1_000_000_000.0
                    onProgress(minOf(elapsedSec, safeDuration), safeDuration)
                    val remainingNanos = targetNanos - now
                    if (remainingNanos <= 0L) break

                    // 距离结束 > 600ms 且距上次心跳 >= 2s 时拉一次 0x90C7，防止长曝光期间 USB 休眠断联
                    if (remainingNanos > 600_000_000L && now - lastKeepAliveNanos >= 2_000_000_000L) {
                        lastKeepAliveNanos = now
                        val aliveAndOpen = pollBulbKeepAliveLocked(elapsedSec)
                        if (!aliveAndOpen) {
                            // 若机身已自行结束曝光（如物理按下相机快门/电量耗尽）则退出等待
                            if (isConnected) shutterOpen = false
                            break
                        }
                    }

                    val sleepMs = minOf(200L, (remainingNanos / 1_000_000L).coerceAtLeast(1L))
                    runCatching { Thread.sleep(sleepMs) }
                }
            } finally {
                // 4) 无论正常结束还是取消，只要快门仍开且链路在线，必须立刻关闭快门！
                if (shutterOpen && isConnected) {
                    onClosing()
                    terminateResp = terminateBulbCaptureLocked(startResp.tid)
                    shutterOpen = false
                }
            }

            // 5) 关快门后等待写卡 / 长曝光降噪完成（即使中途取消也短等最多 8s 让机身恢复就绪）
            if (isConnected) {
                if (userCancelled) {
                    waitCaptureComplete(
                        exposureSec = 0.0,
                        isCancelled = { false },
                        minBudgetMs = 8_000L,
                        maxBudgetMs = 8_000L,
                    )
                } else {
                    val postBudget = maxOf(30_000L, minOf(240_000L, (safeDuration * 2000.0).toLong() + 30_000L))
                    waitCaptureComplete(
                        exposureSec = 0.0,
                        isCancelled = isCancelled,
                        minBudgetMs = postBudget,
                        maxBudgetMs = postBudget,
                    )
                }
            }

            val term = terminateResp
            if (term != null && !term.ok && term.code == RC_OPERATION_NOT_SUPPORTED) {
                return term
            }
            if (!isConnected) {
                return Response(RC_LOCAL_IO, intArrayOf(), null, startResp.tid)
            }
            if (userCancelled) {
                return Response(RC_TRANSACTION_CANCELLED, intArrayOf(), null, startResp.tid)
            }
            startResp
        } finally {
            captureActive.set(false)
        }
    }

    @Synchronized
    private fun startBulbCaptureLocked(target: StorageTarget): Response = triggerPtpLocked(target, bulb = true)

    /**
     * B 门曝光期间保活：拉取 0x90C7 事件防止 USB 休眠断联。
     * 返回 true 表示链路在线且快门仍在正常曝光中；返回 false 表示断联或机身已自行结束拍摄。
     */
    @Synchronized
    private fun pollBulbKeepAliveLocked(elapsedSec: Double): Boolean {
        if (!isConnected) return false
        if (isNikonCamera && getEventSupported) {
            val r = transaction(OC_NIKON_GET_EVENT, expectDataIn = true, timeoutMs = 2000)
            if (r.code == RC_OPERATION_NOT_SUPPORTED) {
                getEventSupported = false
                return isDeviceAliveOnControlPipe()
            }
            if (r.code == RC_LOCAL_IO || r.code == RC_SESSION_NOT_OPEN) {
                return false
            }
            if (r.ok && r.data != null) {
                val batch = parseNikonEvents(r.data)
                appendRecentHandles(batch.objectHandles)
                // 注意：D600/D610 拍到 SD 卡时前一张滞后事件可能偶发到达，仅在已曝光 >1.5s 且明确收到 CaptureComplete 时才认为机身提前关了快门
                if (batch.captureCompleted && elapsedSec > 1.5) {
                    Log.w(TAG, "Bulb exposure ended early by camera event at ${"%.1f".format(elapsedSec)}s")
                    return false
                }
            }
            return isConnected
        }
        return isDeviceAliveOnControlPipe()
    }

    /**
     * 结束 B 门曝光（关闭快门）：
     * - 尼康首选 0x920C TerminateCapture(0, 0)（按 libgphoto2 ptp_nikon_terminatecapture）；
     * - 遇 DeviceBusy 自动短重试 3 次，绝不轻易放弃导致快门常开；
     * - 若遇 InvalidParameter 尝试传入开启快门时的 captureTid；
     * - 若不支持 0x920C 则回退标准 PTP 0x1018 TerminateOpenCapture(captureTid)。
     */
    @Synchronized
    private fun terminateBulbCaptureLocked(captureTid: Int): Response {
        if (!isConnected) return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        var last = Response(RC_GENERAL_ERROR, intArrayOf(), null)
        repeat(3) { attempt ->
            last = if (isNikonCamera) {
                var r = transaction(OC_NIKON_TERMINATE_CAPTURE, intArrayOf(0, 0), timeoutMs = 6000)
                if (r.code == RC_INVALID_PARAMETER && captureTid != 0) {
                    r = transaction(OC_NIKON_TERMINATE_CAPTURE, intArrayOf(captureTid, 0), timeoutMs = 6000)
                }
                if (r.code == RC_OPERATION_NOT_SUPPORTED || r.code == RC_PARAMETER_NOT_SUPPORTED) {
                    r = transaction(OC_TERMINATE_OPEN_CAPTURE, intArrayOf(captureTid), timeoutMs = 6000)
                }
                r
            } else {
                transaction(OC_TERMINATE_OPEN_CAPTURE, intArrayOf(captureTid), timeoutMs = 6000)
            }
            note("bulb-term#${attempt + 1}", last)
            if (last.ok || last.code == RC_LOCAL_IO || last.code == RC_SESSION_NOT_OPEN ||
                last.code == RC_OPERATION_NOT_SUPPORTED
            ) {
                return last
            }
            if (last.code == RC_DEVICE_BUSY || last.code == RC_NIKON_NOT_READY) {
                runCatching { Thread.sleep(200) }
            } else {
                return last
            }
        }
        return last
    }

    /**
     * 拍后等待相机曝光 + 写卡/传回 SDRAM 就绪：
     * 防止长曝光（5s/15s/30s 及 B 门写卡/降噪）尚未结束时 UI 提前发 GetObjectHandles 或下一张连拍把相机打成 Busy/断联。
     */
    private fun waitCaptureComplete(
        exposureSec: Double,
        isCancelled: () -> Boolean,
        minBudgetMs: Long = 12_000L,
        maxBudgetMs: Long = 180_000L,
    ) {
        // 长曝光降噪开启时机身耗时会翻倍（曝光 + 等时降噪），预算按 2 倍曝光 + 余量计算
        val rawBudget = maxOf(minBudgetMs, (exposureSec.coerceAtLeast(0.0) * 2000.0).toLong() + 12_000L)
        val waitBudgetMs = rawBudget.coerceAtMost(maxBudgetMs)
        val deadline = System.currentTimeMillis() + waitBudgetMs
        // 先稍等反光板/快门启动或收尾
        runCatching { Thread.sleep(300) }
        var gotEventDone = false
        while (System.currentTimeMillis() < deadline && isConnected && !isCancelled()) {
            if (isNikonCamera) {
                val batch = pollNikonEventsInternal()
                if (batch.captureCompleted || batch.objectHandles.isNotEmpty()) {
                    gotEventDone = true
                }
                val ready = transaction(OC_NIKON_GET_DEVICE_READY, timeoutMs = 2000)
                if (ready.code == RC_LOCAL_IO || ready.code == RC_SESSION_NOT_OPEN) break
                if (ready.ok) {
                    // 机身就绪后再拉一次事件确保新句柄入队
                    if (!gotEventDone) pollNikonEventsInternal()
                    return
                }
                // 0x2019 DeviceBusy / 0xA200 ShutterOpen：正常曝光/写卡中，耐心等
                if (ready.code != RC_DEVICE_BUSY && ready.code != RC_NIKON_SHUTTER_OPEN &&
                    ready.code != RC_NIKON_NOT_READY
                ) {
                    // 机型不支持 0x90C8 时退回按事件/曝光时长等待
                    if (gotEventDone) return
                }
            } else {
                // 非尼康：至少等满曝光时间
                val left = (exposureSec * 1000.0).toLong() - 300L
                if (left > 0) runCatching { Thread.sleep(minOf(left, 30000L)) }
                return
            }
            runCatching { Thread.sleep(250) }
        }
    }

    /**
     * 空闲保活心跳：定时拉取尼康 0x90C7 事件队列（清缓存、收新照片句柄、防止机身进待机断联），
     * 同时检测 EP0 存活状态。返回 false 表示链路已断。
     */
    @Synchronized
    fun keepAliveTick(): Boolean {
        if (!isConnected) return false
        tether?.let {
            if (!isCaptureActive) it.refresh()
            return isConnected
        }
        if (isNikonCamera && getEventSupported) {
            val r = transaction(OC_NIKON_GET_EVENT, expectDataIn = true, timeoutMs = 2500)
            if (r.code == RC_OPERATION_NOT_SUPPORTED) {
                getEventSupported = false
            } else if (r.code == RC_LOCAL_IO || r.code == RC_SESSION_NOT_OPEN) {
                return isConnected
            } else if (r.ok && r.data != null) {
                val batch = parseNikonEvents(r.data)
                appendRecentHandles(batch.objectHandles)
                return true
            }
        }
        val alive = isDeviceAliveOnControlPipe()
        if (!alive) {
            recordIoFailure("保活检测失败：USB 设备无响应", deviceGone = true)
            return false
        }
        return isConnected
    }

    private fun appendRecentHandles(handles: List<Int>) {
        if (handles.isEmpty()) return
        for (h in handles) {
            recentObjectHandles.remove(h)
            recentObjectHandles[h] = ++objectEventCount
        }
        while (recentObjectHandles.size > 16) recentObjectHandles.remove(recentObjectHandles.keys.first())
    }

    @Synchronized
    private fun pollNikonEventsInternal(): NikonEventBatch {
        if (!isNikonCamera || !getEventSupported) return NikonEventBatch(emptyList(), false, emptyList())
        val r = transaction(OC_NIKON_GET_EVENT, expectDataIn = true, timeoutMs = 2500)
        if (r.code == RC_OPERATION_NOT_SUPPORTED) {
            getEventSupported = false
            return NikonEventBatch(emptyList(), false, emptyList())
        }
        val batch = parseNikonEvents(r.data)
        appendRecentHandles(batch.objectHandles)
        return batch
    }

    @Synchronized
    fun pollNewObjectHandles(): List<Int> = pollNikonEventsInternal().objectHandles

    @Synchronized
    fun listObjectHandles(): List<Int> {
        val all = queryObjectHandles(0xFFFFFFFF.toInt()).orEmpty()
        if (all.isNotEmpty()) return all
        for (sid in storageIds()) {
            val h = queryObjectHandles(sid).orEmpty()
            if (h.isNotEmpty()) return h
        }
        return emptyList()
    }

    private fun storageIds(): List<Int> {
        val r = transaction(OC_GET_STORAGE_IDS, expectDataIn = true, timeoutMs = 5000)
        val d = r.data ?: return emptyList()
        if (!r.ok || d.size < 4) return emptyList()
        val n = toUInt32(d.copyOfRange(0, 4))
        // 部分卡槽列表不能当作完整基线，否则稍后恢复的卡槽内每张旧片都会被视为新增。
        if (n !in 0..64 || n > (d.size - 4) / 4) return emptyList()
        return (0 until n).map {
            ByteBuffer.wrap(d, 4 + it * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
    }

    private fun queryObjectHandles(storageId: Int, association: Int = -1): List<Int>? {
        val r = transaction(
            OC_GET_OBJECT_HANDLES,
            intArrayOf(storageId, 0, association),
            expectDataIn = true, timeoutMs = 5000
        )
        if (!r.ok || r.data == null || r.data.size < 4) return null
        val d = r.data
        val n = toUInt32(d.copyOfRange(0, 4))
        if (n !in 0..100000 || n > (d.size - 4) / 4) return null
        val out = ArrayList<Int>(n)
        for (i in 0 until minOf(n, (d.size - 4) / 4)) {
            out += ByteBuffer.wrap(d, 4 + i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
        return out
    }

    private fun candidateHandles(): List<Int> {
        runCatching { pollNewObjectHandles() }
        val all = LinkedHashSet<Int>()
        all.addAll(recentObjectHandles.keys.toList().asReversed())
        all.addAll(listObjectHandles().reversed())
        return all.toList()
    }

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

    /** 一次基线只供同一 USB 连接的一次快门使用。不要让连接长期持有下载的原图。 */
    internal class PhotoTicket(val target: StorageTarget, val session: UsbDeviceConnection) {
        var accepted = false
    }

    private var photoTicket: PhotoTicket? = null
    private var protectedSdram: UsbDeviceConnection? = null

    internal class CaptureBaseline(
        val lookup: PtpJpegLookup,
        var eventCount: Long,
        val tether: TetherRemote? = null,
        val ticket: PhotoTicket? = null,
    ) {
        var memoryHandle = 0
        var memoryInfo: ByteArray? = null
        var memoryPhoto: ByteArray? = null
    }

    /** 只有「仅手机」在确认落地后释放本次临时对象。卡片及双存永远不发删除指令。 */
    @Synchronized
    internal fun confirmNikonSaved(before: CaptureBaseline, jpeg: ByteArray, file: PhonePhoto) {
        val ticket = before.ticket ?: return
        val handle = before.memoryHandle
        if (!isNikonCamera || !isConnected || isCaptureActive || photoTicket !== ticket ||
            ticket.session !== connection || ticket.target != StorageTarget.PHONE_ONLY || !ticket.accepted ||
            !NikonStorage.memoryObject(handle) || before.memoryPhoto !== jpeg ||
            !PtpPhotoFiles.matches(file, jpeg)) return
        val info = transaction(OC_GET_OBJECT_INFO, intArrayOf(handle), expectDataIn = true, timeoutMs = 2500)
        if (info.ok && info.data != null && info.data.contentEquals(before.memoryInfo)) {
            protectedSdram = null
            releaseSdramObject(handle)
        } else if (info.code == RC_INVALID_OBJECT_HANDLE) {
            protectedSdram = null
        } else {
            transferNote("SDRAM 对象已变化或无法确认，保留机身数据")
        }
        photoTicket = null
        before.memoryPhoto = null
    }

    /** 只有主相机已写入手机的本次 JPEG 可用于恢复取景。极轴采样和缩略图不走这里。 */
    @Synchronized
    internal fun confirmFujiSaved(before: CaptureBaseline, jpeg: ByteArray, file: PhonePhoto) {
        val remote = before.tether as? FujiRemote ?: return
        if (tether === remote && isConnected && !isCaptureActive)
            remote.confirmSaved(before.eventCount + 1, jpeg, file)
    }

    /**
     * 释放尼康 SDRAM 中的对象（对齐 libgphoto2）：取走后必须删除，否则残留图像会阻塞
     * 实时取景与下一次 SDRAM 拍摄，也可能被误当成本次新片。
     * 1) 首选标准 DeleteObject(0x100B)；2) 失败再试 DelImageSDRAM(0x90C3)；
     * 3) 仍失败用 GetObjectInfo 确认是否还在。返回 true 表示 SDRAM 中已无该对象。
     */
    @Synchronized
    private fun releaseSdramObject(handle: Int): Boolean {
        if (!isNikonCamera || !NikonStorage.memoryObject(handle)) return false
        // 取景恢复、解算及“最近照片”等路径也不能删除尚未落地的唯一副本。
        if (protectedSdram != null && protectedSdram === connection) return false
        val del = transaction(OC_DELETE_OBJECT, intArrayOf(handle), timeoutMs = 3000)
        if (del.ok) {
            transferNote("SDRAM 已释放 0x%08X (DeleteObject)".format(handle))
            return true
        }
        if (del.code == RC_INVALID_OBJECT_HANDLE || del.code == RC_STORE_NOT_AVAILABLE) return true
        val alt = transaction(OC_NIKON_DEL_IMAGE_SDRAM, intArrayOf(handle), timeoutMs = 3000)
        if (alt.ok) {
            transferNote("SDRAM 已释放 0x%08X (DelImageSDRAM)".format(handle))
            return true
        }
        if (alt.code == RC_INVALID_OBJECT_HANDLE || alt.code == RC_STORE_NOT_AVAILABLE) return true
        val info = transaction(OC_GET_OBJECT_INFO, intArrayOf(handle), expectDataIn = true, timeoutMs = 1500)
        val stillThere = info.ok
        transferNote(
            "SDRAM 释放失败 0x%08X (DeleteObject=0x%04X DelImageSDRAM=0x%04X 仍在=%s)".format(
                handle, del.code and 0xFFFF, alt.code and 0xFFFF, stillThere
            )
        )
        return !stillThere
    }

    // PTP 的 association=0 查询所有目录（包括 DCIM），-1 只列根目录。
    // 查询失败与有效的空卡要分开，否则重试成功时会误取卡内旧片。
    @Synchronized
    internal fun captureHandles(): List<Int>? {
        queryObjectHandles(-1, association = 0)?.let { return it }
        val ids = storageIds()
        if (ids.isEmpty()) return null
        return ids.flatMap { queryObjectHandles(it, association = 0) ?: return null }
    }

    @Synchronized
    internal fun captureBaseline(target: StorageTarget = StorageTarget.PHONE): CaptureBaseline {
        tether?.let { return CaptureBaseline(PtpJpegLookup(null), it.sequence, it) }
        check(target != StorageTarget.CAMERA_SD) { "仅存机身无需建立手机回传基线" }
        check(!isCaptureActive) { "相机正在拍摄，请稍后重试" }
        photoTicket = null
        if (target == StorageTarget.BOTH || target == StorageTarget.PHONE_ONLY) {
            fun abort(message: String): Nothing {
                lastError = message
                transferNote(message)
                error(message)
            }
            val session = connection ?: abort("相机连接已断开")
            if (!isConnected) abort("相机未就绪，请稍后重试")
            if (target.expectedDestination !in nikonStorageModes) abort("机身不支持所选存储位置")
            pollNewObjectHandles()
            val lookup = if (target == StorageTarget.BOTH) {
                val old = captureHandles() ?: abort("无法读取存储卡文件列表，未触发快门。请检查存储卡或改为仅机身")
                PtpJpegLookup(old.toSet(), source = PtpJpegLookup.Source.NEW_CARD)
            } else {
                // 先确认默认内存句柄为空。只有这样，拍摄后事件缺失时才能安全地探测固定编号。
                protectedSdram = session
                val r = transaction(OC_GET_OBJECT_INFO, intArrayOf(SDRAM_OBJECT_HANDLE),
                    expectDataIn = true, timeoutMs = 2500)
                if (r.ok) abort("机身内存还有未取走的照片，请先备份或改为写卡")
                if (r.code != RC_INVALID_OBJECT_HANDLE && r.code != RC_STORE_NOT_AVAILABLE) {
                    abort("无法确认尼康内存是否为空，未触发快门。请检查连接或改为写卡")
                }
                PtpJpegLookup(null, SDRAM_OBJECT_HANDLE, PtpJpegLookup.Source.SDRAM)
            }
            val ticket = PhotoTicket(target, session)
            photoTicket = ticket
            return CaptureBaseline(lookup, objectEventCount, ticket = ticket)
        }
        val handles = captureHandles()
        pollNewObjectHandles()
        // 先清掉上一次遗留在 SDRAM 的旧图：既避免阻塞实时取景/下一次拍摄，也防止旧片被当成本次新片
        val sdramClear = if (isNikonCamera) releaseSdramObject(SDRAM_OBJECT_HANDLE) else false
        val fallback = if (sdramClear) SDRAM_OBJECT_HANDLE else null
        return CaptureBaseline(PtpJpegLookup(handles?.toSet(), fallback), objectEventCount)
    }

    private fun describeObjectInfo(handle: Int, r: Response, d: ByteArray?): String {
        if (!r.ok || d == null || d.size < 12) return ""
        val fmt = toUInt16(d.copyOfRange(4, 6))
        val size = toUInt32(d.copyOfRange(8, 12))
        val name = if (d.size >= 53) {
            val len = (d[52].toInt() and 0xFF) * 2
            if (len > 0 && 53 + len <= d.size) String(d, 53, len, Charsets.UTF_16LE).trimEnd('\u0000') else ""
        } else ""
        return "Info 0x%08X fmt=0x%04X size=%d name=%s".format(handle, fmt, size, name)
    }

    @Synchronized
    private fun pollCapturedJpeg(before: CaptureBaseline, active: () -> Boolean): ByteArray? {
        if (!active()) return null
        val ticket = before.ticket
        if (ticket != null && (photoTicket !== ticket || ticket.session !== connection ||
            !ticket.accepted || isCaptureActive)) return null
        val batch = pollNikonEventsInternal()
        if (batch.events.isNotEmpty()) {
            transferNote("事件 " + batch.events.joinToString(" ") { "%04X:%08X".format(it.first, it.second) })
        }
        val events = recentObjectHandles.filterValues { it > before.eventCount }.keys.toList().asReversed()
        before.eventCount = objectEventCount
        var fetchedHandle = 0
        var fetchedInfo: ByteArray? = null
        val found = before.lookup.find(events,
            handles = { if (active()) captureHandles() else null },
            info = { handle ->
                if (!active()) null else {
                    val r = transaction(OC_GET_OBJECT_INFO, intArrayOf(handle),
                        expectDataIn = true, timeoutMs = 2500)
                    val d = r.takeIf { it.ok }?.data
                    fetchedInfo = d
                    describeObjectInfo(handle, r, d).takeIf { it.isNotEmpty() }?.let { transferNote(it) }
                    d
                }
            },
            read = { handle -> if (active()) getObject(handle)?.also { fetchedHandle = handle } else null })
        if (found != null) {
            if (ticket?.target == StorageTarget.PHONE_ONLY) {
                before.memoryHandle = fetchedHandle
                before.memoryInfo = fetchedInfo
                before.memoryPhoto = found
            } else if (ticket == null && isNikonCamera && isSdramHandle(fetchedHandle)) {
                releaseSdramObject(fetchedHandle)
            }
            return found
        }
        return null
    }

    /** 机身返回就绪时文件可能仍在写入。只等待同一次曝光，释放 USB 锁后再延迟。 */
    internal suspend fun capturedJpegAfter(before: CaptureBaseline, waitMs: Long, connected: () -> Boolean): ByteArray? {
        val task = currentCoroutineContext()
        // 只读取驱动确认过的同一次连接、同一次曝光绑定的照片。
        before.tether?.let { remote ->
            return synchronized(this) {
                val active = { task.isActive && connected() && tether === remote &&
                    !isCaptureActive && remote.sequence == before.eventCount + 1 }
                if (!active()) return null
                remote.jpeg(active).also {
                    transferNote(if (it != null) "${tetherBrand}已读取本次 JPEG (${it.size} B)" else remote.error)
                }
            }
        }
        if (isTetherCamera) return null
        val deadline = System.nanoTime() + waitMs * 1_000_000L
        do {
            task.ensureActive()
            if (!connected()) return null
            pollCapturedJpeg(before) { task.isActive && connected() }?.let { return it }
            if (!connected() || System.nanoTime() >= deadline) break
            delay(400)
        } while (System.nanoTime() < deadline)
        // 超时放弃：清掉可能残留的 SDRAM 图像，避免卡住实时取景和下一次拍摄
        if (before.ticket == null && isNikonCamera && connected()) releaseSdramObject(SDRAM_OBJECT_HANDLE)
        return null
    }
    @Synchronized
    fun latestPhotoBytes(): ByteArray? {
        tether?.let { remote -> return remote.jpeg { tether === remote && !isCaptureActive } }
        for (h in candidateHandles().take(8)) {
            val b = bytesForHandle(h, full = true)
            if (b != null && b.size > 1024) {
                if (isNikonCamera && isSdramHandle(h)) releaseSdramObject(h)
                return b
            }
        }
        return null
    }

    @Synchronized
    fun getObject(handle: Int): ByteArray? {
        val t0 = System.currentTimeMillis()
        val r = transaction(OC_GET_OBJECT, intArrayOf(handle), expectDataIn = true, timeoutMs = 25000)
        val d = if (r.ok) r.data else null
        if (d != null) {
            transferNote("GetObject 0x%08X ${d.size / 1024}KB ${System.currentTimeMillis() - t0}ms".format(handle))
        } else {
            transferNote("GetObject 0x%08X 失败 0x%04X".format(handle, r.code and 0xFFFF))
        }
        return d
    }

    @Synchronized
    fun latestThumbBytes(): ByteArray? {
        tether?.let { return if (isCaptureActive) null else it.thumbnail() }
        for (h in candidateHandles().take(8)) {
            val b = bytesForHandle(h, full = false)
            if (b != null && b.size > 256) return b
        }
        return null
    }

    @Synchronized
    fun downloadNewObjects(dir: java.io.File, newestCount: Int): List<String> {
        if (isTetherCamera) return emptyList() // 只允许通过本次拍摄的句柄读取
        val handles = candidateHandles()
        if (handles.isEmpty()) return emptyList()
        val take = handles.take(newestCount.coerceAtLeast(1).coerceAtMost(handles.size))
        val saved = ArrayList<String>()
        dir.mkdirs()
        for (h in take) {
            val raw = getObject(h) ?: continue
            val jpg = if (raw.size > 2 && (raw[0].toInt() and 0xFF) == 0xFF && (raw[1].toInt() and 0xFF) == 0xD8) {
                raw
            } else extractJpeg(raw) ?: raw
            if (jpg.size < 64) continue
            val name = "DSC_%04d_%d.jpg".format(h and 0xFFFF, System.currentTimeMillis() / 1000)
            val f = java.io.File(dir, name)
            runCatching { f.writeBytes(jpg) }.onSuccess {
                saved += f.absolutePath
                if (isNikonCamera && isSdramHandle(h)) releaseSdramObject(h)
            }
        }
        return saved
    }

    // ---- 相机操作 ----

    @Synchronized
    fun setNikonPcMode(enable: Boolean): Response {
        if (!isNikonCamera) return Response(RC_OK, intArrayOf(), null)
        val r = transaction(OC_NIKON_CHANGE_CAMERA_MODE, intArrayOf(if (enable) 1 else 0))
        note("90C2-mode-${if (enable) 1 else 0}", r)
        if (r.ok) nikonControlMode = if (enable) 1 else 0
        return r
    }

    @Synchronized
    private fun ensureNikonPc() {
        if (isNikonCamera && nikonControlMode != 1) setNikonPcMode(true)
    }

    @Synchronized
    fun getDeviceReady(): Response = if (isNikonCamera) transaction(OC_NIKON_GET_DEVICE_READY)
        else Response(RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null)

    @Synchronized
    fun autoFocus(): Response {
        if (isCaptureActive) return SonyRemote.result(RC_DEVICE_BUSY)
        sony?.let { return it.press(full = false) { Thread.sleep(600) } }
        if (!isNikonCamera) return Response(RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null)
        ensureNikonPc()
        return transaction(OC_NIKON_AF_DRIVE, timeoutMs = 8000)
    }

    /** 轮询尼康 0x90C8 DeviceReady 直到机身就绪（用于 StartLiveView / EndLiveView 反光板动作后） */
    @Synchronized
    fun waitDeviceReady(maxWaitMs: Long = 3000L): Boolean {
        if (!isConnected) return false
        if (!isNikonCamera) return true
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline && isConnected) {
            val r = transaction(OC_NIKON_GET_DEVICE_READY, timeoutMs = 2000)
            if (r.ok) return true
            if (r.code == RC_LOCAL_IO || r.code == RC_SESSION_NOT_OPEN) return false
            if (r.code != RC_DEVICE_BUSY && r.code != RC_NIKON_NOT_READY && r.code != RC_NIKON_SHUTTER_OPEN) {
                return true
            }
            runCatching { Thread.sleep(150) }
        }
        return isConnected
    }

    fun startLiveView(active: () -> Boolean = { true }): Response {
        val remote = tether
        // 富士逐轮持有同一把 USB 锁，写卡等待期间允许停止、断开或切换任务。
        if (remote is FujiRemote) {
            if (isCaptureActive) return Response(RC_DEVICE_BUSY, intArrayOf(), null)
            return remote.startView { active() && tether === remote && isConnected && !isCaptureActive }
        }
        return synchronized(this) {
            if (!active() || remote !== tether) return Response(RC_TRANSACTION_CANCELLED, intArrayOf(), null)
            startOtherLiveView()
        }
    }

    private fun startOtherLiveView(): Response {
        tether?.let {
            if (isCaptureActive) return Response(RC_DEVICE_BUSY, intArrayOf(), null)
            return it.startView()
        }
        sony?.let { return SonyRemote.result(if (it.previewSupported) RC_OK else RC_OPERATION_NOT_SUPPORTED) }
        ensureNikonPc()
        var r = transaction(OC_NIKON_START_LIVE_VIEW, timeoutMs = 5000)
        if (!r.ok && isNikonCamera && r.code != RC_LOCAL_IO && r.code != RC_SESSION_NOT_OPEN) {
            // 尼康存在未取走的 SDRAM 图像时会拒绝开启实时取景，先清掉再重试一次
            if (!releaseSdramObject(SDRAM_OBJECT_HANDLE)) {
                transferNote("实时取景启动失败，且 SDRAM 仍有残留图像")
            } else {
                r = transaction(OC_NIKON_START_LIVE_VIEW, timeoutMs = 5000)
            }
        }
        if (r.ok && isNikonCamera) waitDeviceReady(3000L)
        return r
    }

    @Synchronized
    fun endLiveView(): Response {
        if (!isConnected) return Response(RC_SESSION_NOT_OPEN, intArrayOf(), null)
        tether?.let { return if (isCaptureActive) Response(RC_DEVICE_BUSY, intArrayOf(), null) else it.endView() }
        if (isSonyCamera) return SonyRemote.result(RC_OK)
        val r = transaction(OC_NIKON_END_LIVE_VIEW, timeoutMs = 3000)
        if (r.ok && isNikonCamera) waitDeviceReady(2000L)
        return r
    }

    /** 取一帧实时取景数据，保留响应码供上层区分 DeviceBusy/NotReady 与 USB 掉线 */
    @Synchronized
    fun getLiveViewFrameResult(): LiveViewFrameResult {
        tether?.let {
            if (isCaptureActive) return LiveViewFrameResult(RC_DEVICE_BUSY, null)
            val r = it.liveFrame()
            return LiveViewFrameResult(r.code, if (r.ok) r.data else null)
        }
        sony?.let {
            val r = it.liveFrame()
            val code = if (r.code == 0x2009 || r.code == RC_ACCESS_DENIED) RC_DEVICE_BUSY else r.code
            return LiveViewFrameResult(code, if (r.ok) r.data else null)
        }
        val r = transaction(OC_NIKON_GET_LIVE_VIEW_IMG, expectDataIn = true, timeoutMs = 5000)
        return LiveViewFrameResult(r.code, if (r.ok) r.data else null)
    }

    @Synchronized
    fun getLiveViewFrame(): ByteArray? = getLiveViewFrameResult().data

    @Synchronized
    fun pollEvents(): ByteArray? {
        tether?.let {
            if (!isCaptureActive) it.refresh()
            return null
        }
        if (!isNikonCamera) return null
        val r = transaction(OC_NIKON_GET_EVENT, expectDataIn = true)
        return if (r.ok) r.data else null
    }

    @Synchronized
    fun cameraStatus(): CameraStatus {
        if (!isConnected) {
            return CameraStatus(false, "", info, 0, "—", "—", "—", lastError.ifBlank { "未连接" })
        }
        tether?.let { remote ->
            val ok = isCaptureActive || remote.refresh()
            return CameraStatus(isConnected, info?.model.orEmpty(), info, remote.battery,
                if (remote.inBulb) "Bulb" else remote.seconds?.let(::formatShutterSeconds) ?: "—", "—",
                if (remote.isoAuto) "自动" else remote.iso?.toString() ?: "—",
                if (ok) remote.description else remote.error)
        }
        sony?.let { remote ->
            val ok = remote.refresh()
            val props = if (ok) remote.properties else emptyMap()
            val raw = props[SonyRemote.SHUTTER]?.value
            val iso = if (ok) remote.iso?.value?.and(SonyRemote.ISO_MASK) else null
            val battery = (props[SonyRemote.BATTERY] ?: props[DPC_BATTERY_LEVEL])?.value
            return CameraStatus(isConnected, info?.model.orEmpty(), info,
                battery?.takeIf { it in 0..100 } ?: 0,
                if (raw == 0) "Bulb" else raw?.let(SonyRemote::seconds)?.let(::formatShutterSeconds) ?: "—",
                if (ok) remote.aperture?.value?.let(CameraAperture::label) ?: "—" else "—",
                if (iso == SonyRemote.ISO_MASK) "自动" else iso?.toString() ?: "—",
                if (ok) remote.description else "索尼已连接，参数未返回，请稍后刷新")
        }
        ensureNikonPc()
        val batteryRaw = getDevicePropValue(DPC_BATTERY_LEVEL)
        val battery = batteryPercent(batteryRaw)

        // 优先读尼康 0xD100 快门，读不到才按标准 0x500D（0.1ms 单位）解析，绝不把 0x500D 当 0xD100 分子/分母
        var shutter = "—"
        if (isNikonCamera) {
            val nikonRaw = getDevicePropValue(DP_NIKON_SHUTTER)
            shutter = nikonShutterText(nikonRaw)
            if (shutter == "—") {
                shutter = exposureText(getDevicePropValue(DPC_EXPOSURE_TIME), DT_UINT32)
            }
        } else {
            val desc = getDeviceProp(DPC_EXPOSURE_TIME)
            shutter = exposureText(desc?.currentRaw, desc?.dataType ?: DT_UINT32)
        }
        val apertureRaw = if (isNikonCamera) {
            getDevicePropValue(DPC_FNUMBER)
        } else {
            getDevicePropDesc(DPC_FNUMBER, forceRefresh = true)?.currentRaw ?: getDevicePropValue(DPC_FNUMBER)
        }
        val isoRaw = if (isNikonCamera) {
            getDevicePropValue(DPC_EXPOSURE_INDEX)
        } else {
            getDeviceProp(DPC_EXPOSURE_INDEX)?.currentRaw
        }

        val aperture = fnumberText(apertureRaw)
        val iso = isoRaw?.let {
            val v = if (it.size >= 4) toUInt32(it) else toUInt16(it)
            v.takeIf { n -> n > 0 }?.toString()
        } ?: "—"

        val name = info?.let { "${it.manufacturer} ${it.model}".trim() }.takeUnless { it.isNullOrBlank() }
            ?: "相机（%04X）".format(device?.vendorId ?: 0)
        val msg = if (infoReadOk) {
            if (isNikonCamera && nikonControlMode == 1) "已连接 · 尼康电脑控制" else "已连接"
        } else "已连接 · 设备信息未返回"
        return CameraStatus(isConnected, name, info, battery, shutter, aperture, iso, msg)
    }

    @Synchronized
    fun snapshot(): CameraSnapshot {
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
        if (isTetherCamera && isCaptureActive) return listOf("${tetherBrand}拍摄中，完成后再探测")
        run("1001-deviceinfo") { transaction(OC_GET_DEVICE_INFO, expectDataIn = true, timeoutMs = 2000) }
        tether?.let { remote ->
            if (!remote.refresh()) out.add(remote.error)
            out.add(remote.diagnostic)
            return out
        }
        sony?.let { remote ->
            out.add(remote.description + " · 读取参数 " + if (remote.refresh()) "成功" else "失败")
            out.add("属性数 ${remote.properties.size} · 快门控制 ${remote.canTrigger} · ${remote.storageSummary}")
            return out
        }
        run("1004-storageids") { transaction(OC_GET_STORAGE_IDS, expectDataIn = true, timeoutMs = 2000) }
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
            appendLine("尼康 vendor 属性码(${vendorPropCodes.size})：${vendorPropCodes.take(30).joinToString(" ") { "0x%04X".format(it) }}")
            appendLine("快门枚举合法值(${shutterEnumValues.size})，B门枚举=${if (bulbEnumSupported) "支持" else "未声明"}，ISO 枚举合法值(${isoEnumValues.size})")
        }
        connectedDevice?.let {
            appendLine("当前设备：VID %04X PID %04X 类${it.deviceClass} 子类${it.deviceSubclass}".format(it.vendorId, it.productId))
        }
        deviceInfo?.let {
            appendLine("厂商：${it.manufacturer}")
            appendLine("型号：${it.model}")
            appendLine("固件：${it.deviceVersion}")
            appendLine("序列号：${it.serialNumber}")
            appendLine("VendorExtensionID：${it.vendorExtensionId}  (${tetherDescription ?: sonyDescription ?: if (it.isNikon) "尼康" else "其他"})")
            sony?.let { appendLine("索尼存储：${it.storageSummary} · ${it.transferMessage.orEmpty()}") }
            sony?.let { appendLine("索尼光圈：${it.apertureSummary}") }
            if (isTetherCamera) appendLine(tether?.diagnostic)
            else if (isSonyCamera) appendLine("索尼实时取景：${sony?.previewSupported} · 快门控制：${sony?.canTrigger}")
            else appendLine(
                "支持操作：${it.operations.size} 项，实时取景：${if (it.supportLiveView) "支持" else "不支持"}，" +
                    "USB B门终止(920C/1018)：${if (it.supportNikonBulbTerminate || it.supportOpenCaptureTerminate) "支持" else "未声明"}"
            )
            appendLine("支持事件：${it.events.size} 项")
        }
        if (lastError.isNotBlank()) appendLine("最近错误：$lastError")
        appendLine("bulk IN 读取块：$packetInSize 字节（≥ 1 个 USB packet）")
        appendLine("最近读容器：$lastReadInfo")
        appendLine("最近 bulk 原始返回：$lastBulkError")
        appendLine("端点 halt 恢复次数：$haltRecoveries · 连续 IO 错误：$consecutiveIoErrors")
        if (apertureInfo.isNotBlank()) appendLine("光圈：$apertureInfo")
        if (lastWriteInfo.isNotBlank() && lastWriteInfo != apertureInfo) appendLine("最近一次写入：$lastWriteInfo")
        val descs = synchronized(propDescInfo) { propDescInfo.toList() }
        if (descs.isNotEmpty()) {
            appendLine("--- 属性描述（dt / ro / 枚举数）---")
            descs.forEach { (c, s) -> appendLine("  ${codeHex(c)} $s") }
        }
        appendLine("事件上报的照片句柄(${recentObjectHandles.size})：" +
            recentObjectHandles.keys.toList().takeLast(5).joinToString(" ") { "0x%08X".format(it) })
        appendLine("--- 协议探测（不会触发快门）---")
        probe().forEach { appendLine(it) }
        appendLine("--- 最近握手 ---")
        synchronized(handshakeLog) {
            handshakeLog.takeLast(20).forEach { appendLine(it) }
        }
        val tlog = synchronized(transferLog) { transferLog.toList() }
        if (tlog.isNotEmpty()) {
            appendLine("--- 最近取图 ---")
            tlog.takeLast(16).forEach { appendLine(it) }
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
        RC_DEVICE_PROP_NOT_SUPPORTED -> "DevicePropNotSupported"
        RC_ACCESS_DENIED -> "AccessDenied"
        RC_DEVICE_BUSY -> "DeviceBusy"
        RC_SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
        RC_INVALID_PARAMETER -> "InvalidParameter"
        RC_TRANSACTION_CANCELLED -> "TransactionCancelled"
        RC_NIKON_SHUTTER_OPEN -> "NikonShutterOpen"
        RC_NIKON_NOT_READY -> "NikonNotReady"
        RC_NIKON_SHUTTER_SPEED_BULB -> "NikonShutterSpeedBulb"
        else -> codeHex(code)
    }
}
