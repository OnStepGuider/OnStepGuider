package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Sony Alpha USB PC Remote. 操作码与尼康部分重叠，必须在确认厂商和遥控能力后调用。 */
internal class SonyRemote(
    private val operations: Set<Int>,
    private val exchange: (Int, IntArray, ByteArray?) -> Response,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = System::nanoTime,
) {
    companion object {
        const val VID = 0x054C
        const val CONNECT = 0x9201
        const val EXT_INFO = 0x9202
        const val PROP_DESC = 0x9203
        const val SET = 0x9205
        const val CONTROL = 0x9207
        const val PROPS = 0x9209
        const val PREVIEW = -16382 // 0xFFFFC002
        const val SHUTTER = 0xD20D
        const val ISO = 0xD21E
        const val ISO2 = 0xD226
        const val BATTERY = 0xD218
        const val STORE = 0xD222
        const val PRIORITY = 0xD25A
        const val HALF = 0xD2C1
        const val FULL = 0xD2C2
        const val MODE_HINT = "请在索尼相机上选择 USB 遥控拍摄（PC Remote），退出回放后重新连接"
        const val STORE_HINT = "请在索尼遥控拍摄设置中将静态影像保存目的地设为「仅拍摄装置」，并插入存储卡"
        const val ISO_MASK = 0xFFFFFF

        fun supported(ops: Set<Int>) = CONNECT in ops && EXT_INFO in ops &&
            (PROPS in ops || CONTROL in ops)

        fun result(code: Int) = Response(code, intArrayOf(), null)

        fun seconds(raw: Int): Double? {
            val divisor = raw and 0xffff
            val numerator = raw ushr 16
            return if (divisor == 0 || numerator == 0) null else numerator.toDouble() / divisor
        }

        private fun ByteBuffer.u16() = short.toInt() and 0xffff
        private fun ByteBuffer.u8() = get().toInt() and 0xff
        private fun ByteBuffer.skipBytes(size: Int) {
            require(size in 0..remaining())
            position(position() + size)
        }

        // 遇到字符串、数组或宽整数时也要完整跳过，保持后续描述符的边界。
        private fun ByteBuffer.value(type: Int): Int? {
            if (type == 0xffff) {
                skipBytes(u8() * 2)
                return null
            }
            val scalar = type and 0x3fff
            require(scalar in 1..10)
            val width = 1 shl ((scalar - 1) / 2)
            if (type and 0x4000 != 0) {
                val count = int
                require(count in 0..remaining() / width)
                skipBytes(count * width)
                return null
            }
            return when (width) {
                1 -> u8()
                2 -> u16()
                4 -> int
                else -> { skipBytes(width); null }
            }
        }

        /** Sony 比标准 PTP 多一个 enabled 字节，新机还可能附带第二组当前可用枚举。 */
        fun parseProperties(payload: ByteArray, single: Boolean = false): Map<Int, Property>? = runCatching {
            val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
            val count = if (single) 1 else b.int.also { b.int }
            require(count in 1..4096)
            val props = mutableMapOf<Int, Property>()
            repeat(count) {
                val code = b.u16()
                val type = b.u16()
                val access = b.u8()
                val enabled = b.u8()
                b.value(type)
                val current = b.value(type)
                fun options(): List<Int> {
                    val n = b.u16()
                    require(n <= b.remaining())
                    return List(n) { b.value(type) }.filterNotNull()
                }
                val choices = when (b.u8()) {
                    0 -> emptyList()
                    1 -> { repeat(3) { b.value(type) }; emptyList() }
                    2 -> {
                        val all = options()
                        if (b.remaining() >= 2 && (b.getShort(b.position()).toInt() and 0xffff) < 512)
                            options() else all
                    }
                    else -> error("Sony 属性格式未知")
                }
                if (current != null) {
                    props[code] = Property(code, type, current, enabled == 1 && access == 1, choices)
                }
            }
            props.toMap()
        }.getOrNull()
    }

    data class Property(val code: Int, val type: Int, val value: Int, val writable: Boolean, val choices: List<Int>)
    var version = 0
        private set
    private var codes = emptySet<Int>()
    @Volatile var properties = emptyMap<Int, Property>()
        private set
    val description get() = "索尼 PC Remote · SDIO ${version / 100}.${version % 100}"
    val previewSupported get() = PtpCameraLink.OC_GET_OBJECT in operations || PtpCameraLink.OC_GET_OBJECT in codes
    val canTrigger get() = CONTROL in operations || CONTROL in codes
    val shutter get() = properties[SHUTTER]
    val iso get() = properties[ISO2] ?: properties[ISO]
    val cardOnly get() = properties[STORE]?.value == 0x10
    private var readyAt = 0L
    @Volatile private var holding = false
    val shutterRange: PtpCameraLink.ShutterRange get() {
        val times = shutter?.choices.orEmpty().mapNotNull(::seconds)
        return PtpCameraLink.ShutterRange(times.minOrNull(), times.maxOrNull(), description,
            canTrigger && (shutter?.value == 0 || 0 in shutter?.choices.orEmpty()))
    }
    val isoValues get() = iso?.choices.orEmpty().filter { it in 1 until ISO_MASK }.distinct().sorted()

    private fun negotiate(bytes: ByteArray): Boolean = runCatching {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val reported = b.u16()
        require(reported in 200..399)
        val items = mutableSetOf<Int>()
        repeat(2) {
            if (b.hasRemaining()) {
                val count = b.int
                require(count in 0..b.remaining() / 2)
                repeat(count) { items.add(b.u16()) }
            }
        }
        require(items.isNotEmpty())
        codes = items
        version = reported
        true
    }.getOrDefault(false)

    /** 只在三阶段连接均成功并得到扩展能力后对上层报告已连接。 */
    fun open(): String? {
        if (!supported(operations)) return MODE_HINT
        fun phase(step: Int): String? {
            val r = exchange(CONNECT, intArrayOf(step, 0, 0), null)
            return if (r.ok) null else "索尼握手第 $step 步失败（0x%04X），$MODE_HINT".format(r.code)
        }
        phase(1)?.let { return it }
        phase(2)?.let { return it }
        var requested = 300
        for (attempt in 1..10) {
            val r = exchange(EXT_INFO, if (requested == 300) intArrayOf(300, 1) else intArrayOf(200), null)
            if (r.ok && r.data != null && negotiate(r.data)) break
            when (r.code) {
                PtpCameraLink.RC_INVALID_PARAMETER, PtpCameraLink.RC_PARAMETER_NOT_SUPPORTED -> requested = 200
                PtpCameraLink.RC_OK, PtpCameraLink.RC_DEVICE_BUSY -> Unit
                else -> return "索尼读取遥控能力失败（0x%04X），$MODE_HINT".format(r.code)
            }
            pause(100)
        }
        if (version == 0) return "索尼未返回有效遥控能力，$MODE_HINT"
        phase(3)?.let { return it }
        if (PRIORITY in codes && (SET in operations || SET in codes)) {
            exchange(SET, intArrayOf(PRIORITY), byteArrayOf(1))
        }
        readyAt = now() + 3_000_000_000L
        return null
    }

    fun refresh(): Boolean {
        if (PROPS !in operations && PROPS !in codes) return refreshIndividually()
        var r = exchange(PROPS, intArrayOf(), null)
        for (retry in 1..3) {
            if (r.code != PtpCameraLink.RC_DEVICE_BUSY) break
            pause(150)
            r = exchange(PROPS, intArrayOf(), null)
        }
        if (r.code == PtpCameraLink.RC_OPERATION_NOT_SUPPORTED) return refreshIndividually()
        if (!r.ok) return false
        properties = r.data?.let { parseProperties(it) } ?: return refreshIndividually()
        return true
    }

    // 部分机身没有批量接口，或新增了未知格式的描述符。只逐项读取已声明的属性。
    private fun refreshIndividually(): Boolean {
        if (PROP_DESC !in operations && PROP_DESC !in codes) return false
        val result = mutableMapOf<Int, Property>()
        for (code in listOf(SHUTTER, ISO2, ISO, BATTERY, PtpCameraLink.DPC_FNUMBER, STORE)) {
            if (code !in codes) continue
            val r = exchange(PROP_DESC, intArrayOf(code), null)
            if (r.code == PtpCameraLink.RC_LOCAL_IO || r.code == PtpCameraLink.RC_SESSION_NOT_OPEN) return false
            if (!r.ok || r.data == null) continue
            result[code] = parseProperties(r.data, single = true)?.get(code) ?: continue
        }
        properties = result
        return result.isNotEmpty()
    }

    private fun set(prop: Property, raw: Int): Boolean {
        if (prop.value == raw) return true
        if ((SET !in operations && SET !in codes) || !prop.writable || prop.type != PtpCameraLink.DT_UINT32) return false
        if (prop.choices.isNotEmpty() && raw !in prop.choices) return false
        if (!exchange(SET, intArrayOf(prop.code), PtpCameraLink.uint32(raw)).ok) return false
        repeat(4) {
            pause(100)
            if (refresh() && properties[prop.code]?.value == raw) return true
        }
        return false
    }

    fun setIso(value: Int): Boolean {
        if (value !in 1 until ISO_MASK || !refresh()) return false
        val p = iso ?: return false
        if (version < 300 && p.code != ISO2) return p.value == value
        return set(p, value)
    }

    fun setShutter(sec: Double, bulb: Boolean): Boolean {
        if (!refresh()) return false
        val p = shutter ?: return false
        if (bulb && p.value == 0) return true
        if (version < 300) return !bulb && seconds(p.value)?.let { abs(it - sec) < sec * 0.01 } == true
        if (bulb) return set(p, 0)
        if (!sec.isFinite() || sec <= 0.0) return false
        val raw = p.choices.filter { seconds(it) != null }.minByOrNull { abs(seconds(it)!! - sec) }
            ?: if (sec >= 1) (kotlin.math.round(sec * 10).toInt() shl 16) or 10
            else (1 shl 16) or kotlin.math.round(1.0 / sec).toInt().coerceIn(1, 65535)
        if (abs((seconds(raw) ?: return false) - sec) > sec * 0.12) return false
        return set(p, raw)
    }

    fun liveFrame(): Response {
        if (!previewSupported) return result(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED)
        val args = intArrayOf(PREVIEW)
        if (PtpCameraLink.OC_GET_OBJECT_INFO in operations) {
            val info = exchange(PtpCameraLink.OC_GET_OBJECT_INFO, args, null)
            if (!info.ok) return info
        }
        val r = exchange(PtpCameraLink.OC_GET_OBJECT, args, null)
        val data = r.data ?: return r
        val offset = PtpCameraLink.toUInt32(data)
        return if (offset in 4..data.size - 2 && data[offset] == 0xff.toByte() && data[offset + 1] == 0xd8.toByte())
            r.copy(data = data.copyOfRange(offset, data.size)) else r
    }

    fun capture(
        duration: Double, bulb: Boolean, progress: (Double, Double) -> Unit,
        closing: () -> Unit, cancelled: () -> Boolean,
    ): Response {
        // 部分 Alpha 机身刚完成 USB 握手还不能立即触发快门。
        while (now() < readyAt && !cancelled()) pause(100)
        if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
        if (!refresh()) return result(PtpCameraLink.RC_DEVICE_PROP_NOT_SUPPORTED)
        if (!cardOnly) return result(PtpCameraLink.RC_ACCESS_DENIED)
        if (bulb && shutter?.value != 0 && !setShutter(0.0, true)) return result(PtpCameraLink.RC_ACCESS_DENIED)
        val raw = shutter?.value ?: return result(PtpCameraLink.RC_DEVICE_PROP_NOT_SUPPORTED)
        if ((raw == 0) != bulb) return result(PtpCameraLink.RC_INVALID_PARAMETER)
        val exposure = if (bulb) duration else seconds(raw) ?: return result(PtpCameraLink.RC_INVALID_PARAMETER)
        if (!bulb && abs(duration - exposure) > exposure * 0.12) return result(PtpCameraLink.RC_INVALID_PARAMETER)
        if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
        val start = now()
        val r = press(full = true, cancelled = cancelled) {
            if (bulb) {
                val opened = now()
                while (!cancelled()) {
                    val elapsed = (now() - opened) / 1e9
                    if (elapsed >= exposure) break
                    progress(elapsed, exposure)
                    pause(((exposure - elapsed) * 1000).toLong().coerceIn(1, 100))
                }
                closing()
            } else pause(120)
        }
        if (!r.ok) return r
        // 单张按机身实际快门等待，不将遥控按键的回包当作写卡完成事件。
        val until = if (bulb) now() else start + (exposure * 1e9).toLong()
        while (!cancelled() && now() < until + 500_000_000L) pause(100)
        return if (cancelled()) result(PtpCameraLink.RC_TRANSACTION_CANCELLED) else r
    }

    private fun button(code: Int, down: Boolean) =
        exchange(CONTROL, intArrayOf(code), PtpCameraLink.uint16(if (down) 2 else 1))

    fun releaseIfHeld() {
        if (!holding) return
        try { button(FULL, false) } finally { button(HALF, false) }
    }

    // 0x9207 使用 UINT16 按下/释放。即使全按失败、任务取消，也要按相反顺序释放。
    fun press(full: Boolean, cancelled: () -> Boolean = { false }, hold: () -> Unit): Response {
        if (!canTrigger) return result(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED)
        holding = true
        var response: Response
        var fullAttempted = false
        try {
            response = button(HALF, true)
            if (response.ok && full) {
                pause(100)
                if (cancelled()) {
                    response = result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
                } else {
                    fullAttempted = true
                    response = button(FULL, true)
                }
            }
            if (response.ok) hold()
        } finally {
            try {
                if (fullAttempted) {
                    val release = button(FULL, false)
                    if (!release.ok) response = release
                }
            } finally {
                val release = button(HALF, false)
                if (!release.ok) response = release
                holding = false
            }
        }
        return response
    }
}
