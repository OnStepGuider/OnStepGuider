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
    private val receiver: SonyPhotoReceiver? = null,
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
        const val MEMORY = 0xD215
        const val PHOTO = -16383 // 0xFFFFC001，必须等 D215 就绪，不能用取景句柄。
        const val PRIORITY = 0xD25A
        const val HALF = 0xD2C1
        const val FULL = 0xD2C2
        const val MODE_HINT = "请在索尼相机上选择 USB「电脑遥控」或「遥控拍摄」（PC Remote），退出回放后重新连接"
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
                val form = b.u8()
                var range = emptyList<Int>()
                val choices = when (form) {
                    0 -> emptyList()
                    1 -> { range = List(3) { b.value(type) }.filterNotNull(); emptyList() }
                    2 -> {
                        val all = options()
                        if (b.remaining() >= 2 && (b.getShort(b.position()).toInt() and 0xffff) < 512)
                            options() else all
                    }
                    else -> error("Sony 属性格式未知")
                }
                if (current != null) {
                    props[code] = Property(code, type, current, enabled == 1 && access == 1, choices,
                        enabled == 1, form, range)
                }
            }
            props.toMap()
        }.getOrNull()
    }

    data class Property(
        val code: Int, val type: Int, val value: Int, val writable: Boolean, val choices: List<Int>,
        val enabled: Boolean = writable, val form: Int = 0, val range: List<Int> = emptyList(),
    )
    var version = 0
        private set
    private var codes = emptySet<Int>()
    @Volatile private var seenStore = false
    @Volatile var properties = emptyMap<Int, Property>()
        private set(value) {
            if (STORE in value) seenStore = true
            field = value
        }
    val description get() = "索尼 PC Remote · SDIO ${version / 100}.${version % 100}"
    val previewSupported get() = PtpCameraLink.OC_GET_OBJECT in operations || PtpCameraLink.OC_GET_OBJECT in codes
    val canTrigger get() = CONTROL in operations || CONTROL in codes
    val shutter get() = properties[SHUTTER]
    val iso get() = properties[ISO2] ?: properties[ISO]
    enum class Destination(val label: String, val hint: String) {
        CARD("SD", "照片由机身存卡，请检查存储卡"),
        PHONE("手机", "电脑遥控模式下由手机接收原片，请等保存完成再拔线"),
        BOTH("双存", "机身存卡并回传手机，回传格式由机身决定"),
        UNKNOWN("待确认", "未确认保存方式，请刷新参数或查看诊断"),
    }

    // Sony D222 Still Image Save Destination，参见 libgphoto2/camlibs/ptp2/config.c 的 sony_capturetarget。
    private val PhotoDestination.raw: Int get() = when (this) {
        PhotoDestination.PHONE -> 0x01
        PhotoDestination.CARD -> 0x10
        PhotoDestination.BOTH -> 0x11
    }
    val storageMode: PhotoDestination? get() {
        val p = properties[STORE]?.takeIf { it.type == PtpCameraLink.DT_UINT16 } ?: return null
        return PhotoDestination.entries.firstOrNull { it.raw == p.value }
    }
    val destination: Destination get() = when (storageMode) {
        PhotoDestination.CARD -> Destination.CARD
        PhotoDestination.PHONE -> Destination.PHONE
        PhotoDestination.BOTH -> Destination.BOTH
        // A7 II 等从未提供 D222 的旧机仍接收照片。已见过 D222 后，缺项不能当成仅手机。
        null -> if (!seenStore && STORE !in codes && memory != null) Destination.PHONE else Destination.UNKNOWN
    }
    private val memory get() = properties[MEMORY]?.takeIf { it.type == PtpCameraLink.DT_UINT16 }?.value
    private val canReadPhotos get() = PtpCameraLink.OC_GET_OBJECT_INFO in operations &&
        PtpCameraLink.OC_GET_OBJECT in operations
    val storageModes: Set<PhotoDestination> get() {
        val p = properties[STORE] ?: return emptySet()
        if (!p.writable || p.form != 2 || storageMode == null || (SET !in operations && SET !in codes))
            return emptySet()
        // 切换涉及手机时，须能判断是否有尚未接收的照片。
        if (memory == null) return emptySet()
        return PhotoDestination.entries.filterTo(linkedSetOf()) {
            it.raw in p.choices && (!it.phone || (receiver != null && canReadPhotos))
        }
    }
    @Volatile var storageError = ""
        private set

    fun setStorageMode(mode: PhotoDestination): Boolean {
        storageError = ""
        fun fail(reason: String): Boolean {
            storageError = reason
            return false
        }
        if (holding) return fail("快门操作中，请稍后再切换保存位置")
        if (!refresh() || storageMode == null) return fail("未读到索尼保存位置，请在机身检查电脑遥控设置")
        if (storageMode == mode) return true
        if (mode !in storageModes) return fail("当前机身未开放此保存方式，或无法确认照片回传能力")
        if (memory != 0) return fail("还有照片在处理或等待回传，请接收完成后再切换")
        if (mode.phone && receiver?.canSave() != true) return fail("手机无法保存原片，请检查照片目录授权和剩余空间")
        val reply = exchange(SET, intArrayOf(STORE), PtpCameraLink.uint16(mode.raw))
        if (!reply.ok) return fail("索尼未确认保存设置（0x%04X），请在机身检查".format(reply.code))
        // 仅写一次，等待属性生效。不把成功回包或上次缓存当作新保存位置。
        properties = properties - STORE
        repeat(4) {
            pause(100)
            if (refresh() && storageMode == mode) return true
        }
        return fail("未确认索尼保存位置已切换，请刷新并核对机身设置")
    }
    @Volatile var transferMessage: String? = null
        private set
    @Volatile var lastPhoto: SonyPhoto? = null
        private set
    val storageSummary get() = "保存=${destination.label} D222=${properties[STORE]?.value?.let { "0x%04X".format(it) } ?: "未返回"} D215=${memory?.let { "0x%04X".format(it) } ?: "未返回"}"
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
        val batch = r.data?.let { parseProperties(it) } ?: return refreshIndividually()
        // 部分机身声明了存储属性，但批量读取时缺项。仅补读这些缺项。
        if ((STORE in codes && STORE !in batch || MEMORY in codes && MEMORY !in batch ||
                PtpCameraLink.DPC_FNUMBER in codes && PtpCameraLink.DPC_FNUMBER !in batch) &&
            (PROP_DESC in operations || PROP_DESC in codes)) {
            return refreshIndividually(batch)
        }
        properties = batch
        return true
    }

    // 部分机身没有批量接口，或新增了未知格式的描述符。只逐项读取已声明的属性。
    private fun refreshIndividually(batch: Map<Int, Property>? = null): Boolean {
        if (PROP_DESC !in operations && PROP_DESC !in codes) return false
        val result = batch.orEmpty().toMutableMap()
        val requested = if (batch != null) listOf(STORE, MEMORY, PtpCameraLink.DPC_FNUMBER)
            else listOf(SHUTTER, ISO2, ISO, BATTERY, PtpCameraLink.DPC_FNUMBER, STORE, MEMORY)
        for (code in requested) {
            if (code !in codes || code in result) continue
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

    private val apertureCode get() = PtpCameraLink.DPC_FNUMBER
    val aperture get() = properties[apertureCode]?.takeIf {
        it.type == PtpCameraLink.DT_UINT16 && it.value in 50..12800
    }
    val apertureSummary get() = properties[apertureCode]?.let {
        "0x5007 当前=${it.value} 类型=${it.type} enabled=${it.enabled} writable=${it.writable} 档位=${it.choices.size} 范围=${it.range}"
    } ?: "未返回 0x5007"

    // SDIO 3 读取的是 UINT16 百分之一 f 数，0x9205 的光圈参数却是 UINT32。
    private val directAperture = CameraAperture(
        describe = {
            val p = if (refresh()) aperture else null
            p?.let {
                val current = PtpCameraLink.uint16(it.value)
                val blocked = !it.writable || (SET !in operations && SET !in codes) ||
                    (it.form == 2 && it.choices.isEmpty()) || (it.form == 1 && it.range.size != 3)
                PtpCameraLink.PropDesc(apertureCode, it.type, blocked, current, current,
                    it.choices.map(PtpCameraLink::uint16),
                    it.range.getOrNull(0)?.let(PtpCameraLink::uint16),
                    it.range.getOrNull(1)?.let(PtpCameraLink::uint16),
                    it.range.getOrNull(2)?.let(PtpCameraLink::uint16), allowManual = it.form == 0)
            }
        },
        read = { if (refresh()) aperture?.value?.let(PtpCameraLink::uint16) else null },
        write = { raw ->
            exchange(SET, intArrayOf(apertureCode), PtpCameraLink.uint32(PtpCameraLink.toUInt16(raw))).code
        },
        pause = pause,
    )

    fun apertureOptions(): CameraAperture.Options {
        if (version >= 300) return directAperture.options()
        val p = if (refresh()) aperture else null
        if (p == null) return CameraAperture.Options(null, emptyList(), CameraAperture.NO_LENS)
        // 旧协议的 GetSet=0 仍可能允许拨轮操作，不能把它当作直接写入能力。
        if (!p.enabled || !canTrigger || (p.form == 2 && p.choices.filter { it in 50..12800 }.all { it == p.value }))
            return CameraAperture.Options(p.value, emptyList(), "光圈不可调，${CameraAperture.MODE_HINT}")
        return CameraAperture.Options(p.value, emptyList(), relative = true)
    }

    fun setAperture(target: Int): CameraAperture.Result {
        if (version >= 300) return directAperture.set(target)
        return CameraAperture.Result(aperture?.value, "当前机身仅支持逐档调节", "SDIO 2")
    }

    // 每次按键只走一档，忙或回读延迟时绝不重发相对位移。
    fun stepAperture(direction: Int): CameraAperture.Result {
        val state = apertureOptions()
        val before = state.current
        val trace = "0x5007 原值=$before 步进=$direction"
        if (!state.relative || before == null || (direction != -1 && direction != 1))
            return CameraAperture.Result(before, state.hint.ifEmpty { "当前机身不支持逐档调节" }, trace)
        val r = exchange(CONTROL, intArrayOf(apertureCode), byteArrayOf(direction.toByte()))
        if (!r.ok) return CameraAperture.Result(before, "光圈调节被拒绝，请检查 A/M 档和镜头",
            "$trace 响应=0x%04X".format(r.code))
        repeat(8) {
            pause(125)
            val after = if (refresh()) aperture?.value else null
            if (after == null) return CameraAperture.Result(null, "未能确认光圈，请刷新", "$trace 回读失败")
            if (after != before) return CameraAperture.Result(after, "当前光圈 ${CameraAperture.label(after)}",
                "$trace 回读=$after")
        }
        return CameraAperture.Result(before, "光圈未变化，可能已到镜头限位或当前模式不可调", "$trace 回读=$before")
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
        closing: () -> Unit, expected: PhotoDestination? = null, cancelled: () -> Boolean,
    ): Response {
        transferMessage = null
        // 部分 Alpha 机身刚完成 USB 握手还不能立即触发快门。
        while (now() < readyAt && !cancelled()) pause(100)
        if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
        if (!refresh()) return result(PtpCameraLink.RC_DEVICE_PROP_NOT_SUPPORTED)
        val checkedDestination = destination
        if (expected != null && storageMode != expected)
            return transferFailure("索尼实际保存位置与所选档位不符或未确认，未触发快门，请刷新设置")
        val receive = checkedDestination != Destination.CARD
        if (receive) {
            if (checkedDestination == Destination.UNKNOWN || memory == null)
                return transferFailure("无法确认索尼回传状态，未触发快门。请刷新后查看诊断")
            if (receiver == null || !canReadPhotos)
                return transferFailure("当前连接不支持照片回传，请检查 USB 电脑遥控模式")
            if (!receiver.canSave()) return transferFailure("手机无法保存原片，未触发快门。请检查照片目录授权和剩余空间")
            if (memory != 0) {
                if (!photoReady()) return transferFailure("机身正在处理上一张照片，请稍后重试")
                val previous = receivePhotos()
                if (!previous.ok) return previous
                return transferFailure("已接收之前的照片，本次未触发快门，请重新拍摄")
            }
        }
        if (bulb && shutter?.value != 0 && !setShutter(0.0, true)) return result(PtpCameraLink.RC_ACCESS_DENIED)
        // 设置 B 门也会刷新属性，不能沿用切换前确认的传输路径。
        if (destination != checkedDestination) return transferFailure("索尼保存位置已变化，未触发快门，请刷新设置")
        val raw = shutter?.value ?: return result(PtpCameraLink.RC_DEVICE_PROP_NOT_SUPPORTED)
        if ((raw == 0) != bulb) return result(PtpCameraLink.RC_INVALID_PARAMETER)
        val exposure = if (bulb) duration else seconds(raw) ?: return result(PtpCameraLink.RC_INVALID_PARAMETER)
        if (!bulb && abs(duration - exposure) > exposure * 0.12) return result(PtpCameraLink.RC_INVALID_PARAMETER)
        if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
        val start = now()
        var triggered = false
        val r = press(full = true, cancelled = cancelled) {
            triggered = true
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
        if (!r.ok && !triggered) return r
        // 单张按机身实际快门等待，不将遥控按键的回包当作写卡完成事件。
        val until = if (bulb) now() else start + (exposure * 1e9).toLong()
        while ((receive || !cancelled()) && now() < until + 500_000_000L) pause(100)
        // 释放快门后即使用户停止连拍也要接收已经拍下的文件。
        if (receive) {
            val saved = receivePhotos()
            if (!saved.ok) return saved
            if (!r.ok) transferMessage = "原片已接收，但机身未确认释放快门，请检查机身"
        }
        return if (cancelled()) result(PtpCameraLink.RC_TRANSACTION_CANCELLED) else r
    }

    private fun transferFailure(reason: String): Response {
        transferMessage = reason
        return result(PtpCameraLink.RC_GENERAL_ERROR)
    }

    private fun photoReady() = memory in 0x8001..0x80ff

    private fun receivePhotos(): Response {
        val sink = receiver ?: return transferFailure("手机接收未就绪")
        var count = 0
        var preview: SonyPhoto? = null
        val deadline = now() + 35_000_000_000L
        var idleSince = 0L
        do {
            if (!refresh() || memory == null) return transferFailure("未读到照片回传状态，请保持连接并刷新")
            if (photoReady()) {
                // 0x0001 仍在处理。仅对明确就绪的对象读取元数据及原始文件。
                val info = exchange(PtpCameraLink.OC_GET_OBJECT_INFO, intArrayOf(PHOTO), null)
                if (!info.ok || info.data == null) return transferFailure("读取原片信息失败，请保持连接并重试")
                val file = sink.receive(info.data) ?: return transferFailure("手机接收原片失败，请检查照片目录授权、剩余空间和 USB 连接")
                if (preview == null || file.jpeg) preview = file
                lastPhoto = preview
                count++
                idleSince = 0L
                if (count >= 8) return transferFailure("已接收 8 个文件，请将机身设为单张拍摄")
            } else if (count > 0 && memory == 0) {
                if (idleSince == 0L) idleSince = now()
                if (now() - idleSince >= 400_000_000L) {
                    transferMessage = "已接收 $count 个文件 · ${preview?.path}"
                    return result(PtpCameraLink.RC_OK)
                }
            } else idleSince = 0L
            pause(150)
        } while (now() < deadline)
        return transferFailure("等待原片超时，已接收 $count 个文件，请检查对焦与长曝光降噪")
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
