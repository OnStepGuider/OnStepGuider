package com.beichen.guider.link

import com.beichen.guider.link.FujiCodec as Codec
import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.PropDesc
import com.beichen.guider.link.PtpCameraLink.Response
import kotlin.math.abs

/**
 * FUJIFILM X / GFX USB 联机拍摄。协议参考 libgphoto2 的 ptp2/library.c、config.c
 * 以及 https://github.com/mikefsq/ptp/blob/main/fuji/capture.go 的 X-T5 半按时序。
 * 不切换机身存储目的地，不清理拍照对象。用曝光前后的句柄差集绑定本次 JPEG。
 */
internal class FujiRemote(
    private val ops: Set<Int>,
    props: Set<Int>,
    private val exchange: (Int, IntArray, ByteArray?) -> Response,
    private val monitor: Any = Any(),
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : TetherRemote {
    companion object {
        const val VID = 0x04cb
        const val MODE_HINT = "请在富士机身选择 USB 联机拍摄（自动或固定），切到照片单拍、手动对焦和 JPEG 后重连"
        private const val EXTENDED_INFO = 0x902b
        private const val FOCUS_MODE = 0x500a
        private const val MANUAL_FOCUS = 0x0001
        private const val QUALITY = 0xd018
        private const val DRIVE = 0xd201
        private const val PRIORITY = 0xd207
        private const val RELEASE = 0xd208
        private const val AF_STATUS = 0xd209
        private const val EVENTS = 0xd212
        private const val OLD_SHUTTER = 0xd219
        private const val HALF = 0x0200
        private const val HALF_SETTLE_MS = 300L
        private const val HALF_UP = 0x0004
        private const val FULL = 0x0304
        private const val BULB_ON = 0x0500
        private const val BULB_OFF = 0x000c
        private const val PREVIEW = -2147483647 // 0x80000001，OpenCapture 固定的实时取景队列
        private const val LIVE_STORE = 0x10000002 // 富士 Live RAM，独立于 Still RAM 和存储卡
        private val objects = setOf(Ptp.OC_GET_OBJECT_HANDLES, Ptp.OC_GET_OBJECT_INFO, Ptp.OC_GET_OBJECT)

        fun supportsPreview(ops: Set<Int>) = ops.containsAll(objects) &&
            Ptp.OC_INITIATE_OPEN_CAPTURE in ops && Ptp.OC_TERMINATE_OPEN_CAPTURE in ops &&
            Ptp.OC_DELETE_OBJECT in ops

        fun readsData(op: Int) = op in objects || op == EXTENDED_INFO ||
            op == Ptp.OC_GET_DEVICE_PROP_DESC || op == Ptp.OC_GET_DEVICE_PROP_VALUE
    }

    private val properties = props.toMutableSet()
    private var restorePriority = false
    private var gestures = emptySet<Int>()
    @Volatile private var opened = false
    private var previewTid = 0
    private var pendingRelease = 0
    private var uncertain = false
    private var shutter: PropDesc? = null
    private var sensitivity: PropDesc? = null
    private var photo: ByteArray? = null
    private var focusMode: Int? = null
    private var focusStatus = "未检查"

    @Volatile override var sequence = 0L
        private set
    @Volatile override var error = ""
        private set
    override var battery = 0
        private set
    override val description get() = "富士 X / GFX · USB 联机拍摄"
    override val diagnostic get() = "$description · 取景 $previewSupported · B 门 ${shutterRange.supportsBulb} · " +
        "快门 ${shutter?.code?.toString(16)} = ${shutter?.current()} · ISO ${sensitivity?.current()} · D208 ${gestures.size} 档" +
        " · 对焦 500A=${focusMode?.let { hex(it) } ?: "未知"} · D209=$focusStatus"
    override val previewSupported get() = supportsPreview(ops)
    override val iso get() = sensitivity?.current()?.let(Codec::iso)
    override val isoAuto get() = sensitivity?.current()?.let(Codec::isAutoIso) == true
    override val isoValues get() = sensitivity?.options().orEmpty().mapNotNull(Codec::iso).distinct().sorted()
    override val inBulb get() = shutter?.let { d -> d.current()?.let { Codec.isBulb(it, d.code) } } == true
    override val seconds get() = shutter?.let { d -> d.current()?.let { Codec.shutterSeconds(it, d.code) } }
    override val timedShutters get() = if (inBulb) emptyList() else shutter?.let { d ->
        (d.options().mapNotNull { Codec.shutterSeconds(it, d.code) } + listOfNotNull(seconds)).distinct().sorted()
    }.orEmpty()
    override val shutterRange: Ptp.ShutterRange get() {
        val times = timedShutters
        val bulb = inBulb && BULB_ON in gestures && BULB_OFF in gestures
        return Ptp.ShutterRange(times.firstOrNull(), if (bulb) 30.0 else times.lastOrNull(), description, bulb)
    }

    private fun PropDesc.current() = Codec.value(dataType, currentRaw)
    private fun PropDesc.options() = if (readOnly) emptyList() else enumValues.mapNotNull { Codec.value(dataType, it) }
    private fun result(code: Int, bytes: ByteArray? = null) = Response(code, intArrayOf(), bytes)
    private fun fail(code: Int, reason: String): Response {
        error = reason
        return result(code)
    }
    private fun send(op: Int, vararg args: Int) = exchange(op, args, null)
    private fun Response.bytes() = data.takeIf { ok }
    private fun read(code: Int) = send(Ptp.OC_GET_DEVICE_PROP_VALUE, code).bytes()
    private fun read16(code: Int) = Codec.value(Ptp.DT_UINT16, read(code))
    private fun hex(value: Int) = "0x%04X".format(value)
    private fun write(code: Int, value: Int, type: Int = Ptp.DT_UINT16) =
        exchange(Ptp.OC_SET_DEVICE_PROP_VALUE, intArrayOf(code), Codec.encode(type, value))
    private fun descriptor(code: Int): PropDesc? {
        if (Ptp.OC_GET_DEVICE_PROP_DESC !in ops) return null
        return Codec.propDesc(send(Ptp.OC_GET_DEVICE_PROP_DESC, code).bytes())?.takeIf { it.code == code }
    }
    private fun handles() = Codec.handles(send(Ptp.OC_GET_OBJECT_HANDLES, -1, 0, 0).bytes())?.toSet()

    override fun open(): String? = synchronized(monitor) {
        if (opened) return null
        if (!ops.containsAll(objects) || Ptp.OC_INITIATE_CAPTURE !in ops ||
            Ptp.OC_GET_DEVICE_PROP_VALUE !in ops || Ptp.OC_SET_DEVICE_PROP_VALUE !in ops) return MODE_HINT
        if (EXTENDED_INFO in ops) properties += Codec.extendedProps(send(EXTENDED_INFO).bytes())

        // 读卡器、RAW 转换等模式也会报告富士 VID。先查遥控能力，未确定前不写入。
        val commands = descriptor(RELEASE)
        val priority = read16(PRIORITY)
        val explicit = commands != null || RELEASE in properties
        if (!explicit && priority !in 1..2) return MODE_HINT
        if (commands != null && (commands.dataType != Ptp.DT_UINT16 || commands.readOnly)) return MODE_HINT
        gestures = commands?.options().orEmpty().toSet()
        if (gestures.isNotEmpty() && !gestures.containsAll(setOf(HALF, HALF_UP, FULL))) return MODE_HINT
        refreshFocusMode()?.let { return error }
        // X-T3 的 D209 枚举包含 4，连接时不能据此拒绝机身，也不能据此推断 MF。
        // 只有明确提供遥控快门的 MF 机身可以不报告 AF 状态。
        if ((!explicit || focusMode != MANUAL_FOCUS) && read16(AF_STATUS) !in 0..4) return MODE_HINT
        if (priority == 1) {
            restorePriority = true
            if (!write(PRIORITY, 2).ok || read16(PRIORITY) != 2) {
                close()
                return "无法取得富士 USB 控制权。$MODE_HINT"
            }
        } else if (priority != 2 && (priority != null || PRIORITY in properties)) return MODE_HINT

        opened = true
        if (!refresh()) {
            close()
            return error
        }
        null
    }

    // 部分机身只返回当前值。可按当前档拍摄，但不能据此推断可写档位。
    private fun parameter(code: Int, type: Int): PropDesc? {
        val d = descriptor(code)
        if (d != null) return d.takeIf {
            it.dataType == type || (code == Ptp.DPC_EXPOSURE_INDEX &&
                it.dataType in setOf(Ptp.DT_UINT32, Ptp.DT_INT16, Ptp.DT_UINT16))
        }
        val raw = read(code) ?: return null
        if (Codec.value(type, raw) == null) return null
        return PropDesc(code, type, true, raw, raw)
    }

    override fun refresh(): Boolean = synchronized(monitor) {
        if (!opened || uncertain) {
            error = "请确认富士机身已停止曝光并重新连接"
            return false
        }
        error = ""
        shutter = parameter(Ptp.DPC_EXPOSURE_TIME, Ptp.DT_UINT32)
            ?: parameter(OLD_SHUTTER, Ptp.DT_INT16)
        if (shutter == null) {
            error = "未读到富士快门。$MODE_HINT"
            return false
        }
        sensitivity = parameter(Ptp.DPC_EXPOSURE_INDEX, Ptp.DT_INT32)
        if (Ptp.DPC_BATTERY_LEVEL in properties) battery = Ptp.batteryPercent(read(Ptp.DPC_BATTERY_LEVEL))
        true
    }

    private fun apply(d: PropDesc?, raw: Int?, label: String): PropDesc? {
        if (raw == null || d == null || d.readOnly || raw !in d.options()) {
            error = "机身未开放该$label，请在机身设置后刷新"
            return null
        }
        if (write(d.code, raw, d.dataType).ok) {
            repeat(5) {
                val actual = read(d.code)
                if (actual != null && Codec.value(d.dataType, actual) == raw) return d.copy(currentRaw = actual)
                pause(60)
            }
        }
        error = "富士未确认$label，请检查机身拨盘后刷新"
        return null
    }

    override fun setIso(value: Int): Boolean = synchronized(monitor) {
        if (!refresh()) return false
        if (iso == value) return true
        val raw = sensitivity?.options()?.firstOrNull { Codec.iso(it) == value }
        sensitivity = apply(sensitivity, raw, "ISO") ?: return false
        true
    }

    private fun matches(target: Double, actual: Double?) = actual != null && abs(actual - target) <= actual * 0.01

    override fun setShutter(value: Double, bulb: Boolean): Boolean = synchronized(monitor) {
        if (!refresh()) return false
        if (bulb || inBulb) {
            if (bulb && shutterRange.supportsBulb) return true
            error = if (bulb) "请在机身选择 B 档并重连，需机身支持 USB 启停 B 门"
                else "请将富士机身切换到 M/T 定时快门后重连"
            return false
        }
        if (matches(value, seconds)) return true
        val raw = shutter?.let { d -> d.options().firstOrNull { matches(value, Codec.shutterSeconds(it, d.code)) } }
        shutter = apply(shutter, raw, "快门档位") ?: return false
        true
    }


    override fun startView(): Response = synchronized(monitor) {
        if (!opened || uncertain) return fail(Ptp.RC_SESSION_NOT_OPEN, "请先重新连接富士机身")
        if (!previewSupported) return fail(Ptp.RC_OPERATION_NOT_SUPPORTED, "当前富士机身未提供 USB 实时取景")
        if (previewTid != 0) return result(Ptp.RC_OK)
        val before = handles() ?: return fail(Ptp.RC_GENERAL_ERROR, "未读到取景前的对象列表")
        if (PREVIEW in before) return fail(Ptp.RC_ACCESS_DENIED, "机身已有同名取景对象，为保护照片已停止取景")
        val start = send(Ptp.OC_INITIATE_OPEN_CAPTURE, 0, 0)
        if (!start.ok || start.tid <= 0) {
            uncertain = start.ok || start.code == Ptp.RC_LOCAL_IO
            return fail(if (start.ok) Ptp.RC_INVALID_TRANSACTION else start.code, "富士取景启动未确认，请检查连接")
        }
        error = ""
        previewTid = start.tid
        start
    }

    override fun endView(): Response = synchronized(monitor) {
        if (previewTid == 0) return result(Ptp.RC_OK)
        val r = send(Ptp.OC_TERMINATE_OPEN_CAPTURE, previewTid)
        if (r.ok) previewTid = 0 else error = "富士取景未退出，已暂停拍摄"
        r
    }

    private fun previewError(r: Response): Response = when (r.code) {
        Ptp.RC_INVALID_OBJECT_HANDLE, Ptp.RC_DEVICE_BUSY, Ptp.RC_ACCESS_DENIED -> result(Ptp.RC_DEVICE_BUSY)
        else -> fail(r.code, "富士取景读取失败")
    }

    override fun liveFrame(): Response = synchronized(monitor) {
        val tid = previewTid
        if (!opened || tid == 0) return result(Ptp.RC_SESSION_NOT_OPEN)
        val info = send(Ptp.OC_GET_OBJECT_INFO, PREVIEW)
        if (!info.ok) return previewError(info)
        // 不能仅凭句柄判断。只有独立的 Live 存储区允许释放缓冲帧。
        if (Ptp.toUInt32(info.data) != LIVE_STORE)
            return fail(Ptp.RC_ACCESS_DENIED, "无法确认富士独立取景缓冲区，请改用拍照回传")
        val size = Codec.jpegSize(info.data) ?: return fail(Ptp.RC_GENERAL_ERROR, "富士取景对象不是可读取的 JPEG")
        val frame = send(Ptp.OC_GET_OBJECT, PREVIEW)
        if (!frame.ok) return previewError(frame)
        if (Codec.jpeg(frame.data, size) == null) return fail(Ptp.RC_GENERAL_ERROR, "富士取景帧不完整")
        if (!opened || previewTid != tid) return result(Ptp.RC_SESSION_NOT_OPEN)
        // 仅消费本 OpenCapture 的固定虚拟帧；实拍路径从不发 DeleteObject。
        val ack = send(Ptp.OC_DELETE_OBJECT, PREVIEW, 0)
        if (!ack.ok) return fail(ack.code, "富士取景帧释放失败，请停止取景后重试")
        frame
    }

    // 老版 D201 的 1 是单拍，4 是自拍。X-T4 枚举 4 / 8，X-T5 有 4 / 6 / 16，
    // 4 才是单拍。参见 gphoto/libgphoto2 #505、#899，必须结合本机描述符。
    private fun singleFrame(): Boolean {
        val d = descriptor(DRIVE) ?: return read16(DRIVE) == 1
        val modes = d.enumValues.mapNotNull { Codec.value(d.dataType, it) }
        val modern = 1 !in modes && 4 in modes && (5 in modes || 8 in modes || 16 in modes)
        return when (d.current()) {
            1 -> modes.isEmpty() || 1 in modes
            4 -> modern
            else -> false
        }
    }

    private fun prepare(duration: Double, bulb: Boolean, jpeg: Boolean): Response? {
        if (!opened || uncertain) return fail(Ptp.RC_SESSION_NOT_OPEN, "请确认富士机身已停止曝光并重新连接")
        if (!jpeg) return fail(Ptp.RC_OPERATION_NOT_SUPPORTED, "富士联机拍摄请选保存到手机")
        if (!duration.isFinite() || duration <= 0 || duration > Ptp.MAX_BULB_EXPOSURE_SEC ||
            (bulb && duration <= 30.0)) return fail(Ptp.RC_INVALID_PARAMETER, "富士曝光时间超出当前模式范围")
        val stop = endView()
        if (!stop.ok) return stop
        if (DRIVE in properties && !singleFrame())
            return fail(Ptp.RC_INVALID_PARAMETER, "请将富士机身切到照片单拍，关闭连拍和自拍")
        if (QUALITY in properties && read16(QUALITY) !in 2..5)
            return fail(Ptp.RC_INVALID_PARAMETER, "请在富士机身启用 JPEG 或 RAW + JPEG")
        if (!setShutter(duration, bulb)) return result(Ptp.RC_INVALID_PARAMETER)
        return null
    }

    /** D208 只设置动作，随后一次 InitiateCapture 才执行。回包不明时不重发快门。 */
    private fun press(action: Int, cancelled: () -> Boolean): Response = synchronized(monitor) {
        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        val set = write(RELEASE, action)
        if (!set.ok) return fail(set.code, "机身未接受富士快门动作 0x${action.toString(16)}")
        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        if (action != HALF) uncertain = true // 只在确定取得本次照片后解除，避免迟到的 JPEG 归到下一次
        pendingRelease = if (action == BULB_ON) BULB_OFF else HALF_UP
        val trigger = send(Ptp.OC_INITIATE_CAPTURE, 0, 0)
        if (!trigger.ok) return fail(trigger.code, "富士快门响应异常，已停止重试，请检查机身")
        if (action == FULL) pendingRelease = 0 // 0x0304 已包含松开半按
        trigger
    }

    private fun release(): Boolean = synchronized(monitor) {
        if (pendingRelease == 0) return true
        val ok = runCatching {
            write(RELEASE, pendingRelease).ok && send(Ptp.OC_INITIATE_CAPTURE, 0, 0).ok
        }.getOrDefault(false)
        if (ok) pendingRelease = 0 else {
            uncertain = true
            error = "无法确认富士快门已释放，请立即检查机身并重连"
        }
        ok
    }

    // X-T3 的 500A 记录见 https://github.com/gphoto/libgphoto2/issues/496 。
    // 每张只读当前值。曝光 M 档、AF 失败或未知状态均不能当作 MF。
    private fun refreshFocusMode(): Response? {
        fun Response.unsupported() = code == Ptp.RC_DEVICE_PROP_NOT_SUPPORTED ||
            code == Ptp.RC_OPERATION_NOT_SUPPORTED || code == Ptp.RC_PARAMETER_NOT_SUPPORTED
        var mode = send(Ptp.OC_GET_DEVICE_PROP_VALUE, FOCUS_MODE)
        // 仅在机身声明了该属性时尝试读取描述符的当前值。旧机身仍走 AF 检查。
        val useDesc = mode.unsupported() && FOCUS_MODE in properties && Ptp.OC_GET_DEVICE_PROP_DESC in ops
        if (useDesc) mode = send(Ptp.OC_GET_DEVICE_PROP_DESC, FOCUS_MODE)
        focusStatus = "未检查"
        focusMode = if (useDesc) {
            Codec.propDesc(mode.bytes())?.takeIf { it.code == FOCUS_MODE && it.dataType == Ptp.DT_UINT16 }?.current()
        } else {
            Codec.value(Ptp.DT_UINT16, mode.bytes())
        }
        if (!mode.ok && !mode.unsupported())
            return fail(mode.code, "读取富士对焦模式失败（500A，${hex(mode.code)}），未触发快门")
        return null
    }

    private fun focus(cancelled: () -> Boolean): Response? {
        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        refreshFocusMode()?.let { return it }
        val manual = focusMode == MANUAL_FOCUS
        val half = press(HALF, cancelled)
        if (!half.ok) return half
        val start = now()
        // MF 也需要 S1 及稳定时间，但 D209 是自动对焦进度，不能用来确认半按是否生效。
        if (manual) {
            focusStatus = "MF 跳过"
            while (now() - start < HALF_SETTLE_MS) {
                if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                pause(50)
            }
            return null // press 会在全按前再次确认连接及取消状态
        }
        pause(50)
        while (opened && !cancelled() && now() - start < 5000) {
            val state = send(Ptp.OC_GET_DEVICE_PROP_VALUE, AF_STATUS)
            val value = Codec.value(Ptp.DT_UINT16, state.bytes())
            focusStatus = if (state.ok) value?.let { hex(it) } ?: "数据异常" else "响应 ${hex(state.code)}"
            if (!state.ok && state.code != Ptp.RC_DEVICE_BUSY)
                return fail(state.code, "读取富士自动对焦状态失败（D209，$focusStatus）")
            when (if (state.code == Ptp.RC_DEVICE_BUSY) 1 else value) {
                0, 2 -> if (now() - start >= HALF_SETTLE_MS) return null
                1 -> Unit
                3 -> return fail(Ptp.RC_GENERAL_ERROR, "富士自动对焦失败，请切至 MF。转接望远镜请开启「无镜头拍摄」")
                else -> return fail(Ptp.RC_GENERAL_ERROR, "富士对焦状态未知（D209=$focusStatus），请核对机身对焦拨杆")
            }
            pause(50)
        }
        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        return fail(Ptp.RC_DEVICE_BUSY, "富士对焦超时，请切换至手动对焦 MF")
    }

    override fun capture(
        seconds: Double, bulb: Boolean, jpeg: Boolean,
        progress: (Double, Double) -> Unit, closing: () -> Unit, cancelled: () -> Boolean,
    ): Response {
        val before = synchronized(monitor) {
            if (cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
            sequence++
            photo = null
            prepare(seconds, bulb, jpeg)?.let { return it }
            handles() ?: return fail(Ptp.RC_GENERAL_ERROR, "拍摄前未能读取富士照片列表，未触发快门")
        }
        val started: Long
        try {
            focus(cancelled)?.let { return it }
            val shot = press(if (bulb) BULB_ON else FULL, cancelled)
            if (!shot.ok) return shot
            started = now()
            val duration = (seconds * 1000).toLong()
            while (opened && !cancelled()) {
                val elapsed = now() - started
                if (elapsed >= duration) break
                if (bulb) progress(elapsed / 1000.0, seconds)
                pause(minOf(100L, duration - elapsed))
            }
            if (bulb) closing()
        } finally {
            release()
        }
        if (pendingRelease != 0) return result(Ptp.RC_GENERAL_ERROR)
        // 机内长曝降噪有可能再用一个曝光周期。
        val deadline = started + (seconds * 2000).toLong() + 30000
        return receive(before, deadline, cancelled)
    }

    private fun receive(before: Set<Int>, deadline: Long, cancelled: () -> Boolean): Response {
        var rawOnly = false
        while (opened && !cancelled() && now() < deadline) {
            if (EVENTS in properties) read(EVENTS) // 只排空事件，不能依赖每张图都有 ObjectAdded
            val list = send(Ptp.OC_GET_OBJECT_HANDLES, -1, 0, 0)
            if (list.code == Ptp.RC_DEVICE_BUSY) {
                pause(150)
                continue
            }
            val fresh = Codec.handles(list.bytes())?.toSet()?.minus(before)?.minus(PREVIEW)
                ?: return fail(Ptp.RC_GENERAL_ERROR, "富士拍后照片列表读取失败，请检查机身后重连")
            if (fresh.size > 16) return fail(Ptp.RC_GENERAL_ERROR, "机身对象列表异常，无法确认本次照片")
            var handle: Int? = null
            var size = 0
            var pending = false
            for (id in fresh) {
                if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                val info = send(Ptp.OC_GET_OBJECT_INFO, id)
                if (!info.ok) {
                    pending = true
                    break
                }
                if (Ptp.toUInt32(info.data) == LIVE_STORE) continue
                if (Codec.isRaf(info.data)) rawOnly = true
                if (Codec.oversizedJpeg(info.data)) return fail(Ptp.RC_GENERAL_ERROR,
                    "富士 JPEG 超过传输上限，请调低 JPEG 尺寸或画质，使单张小于 32 MiB，再重新连接")
                val length = Codec.jpegSize(info.data) ?: continue
                if (handle != null) return fail(Ptp.RC_GENERAL_ERROR, "富士新增多张 JPEG，无法确定本次照片")
                handle = id
                size = length
            }
            if (!pending && handle != null) {
                if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                val file = send(Ptp.OC_GET_OBJECT, handle)
                if (file.code != Ptp.RC_DEVICE_BUSY) {
                    val bytes = Codec.jpeg(file.bytes(), size)
                        ?: return fail(Ptp.RC_GENERAL_ERROR, "富士 JPEG 传输失败或不完整，未使用旧照片")
                    synchronized(monitor) {
                        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                        photo = bytes
                        uncertain = false
                        return result(Ptp.RC_OK)
                    }
                }
            }
            pause(150)
        }
        if (!opened || cancelled()) return fail(Ptp.RC_TRANSACTION_CANCELLED, "已中止富士拍摄，请确认机身已停止曝光后重连")
        return fail(Ptp.RC_GENERAL_ERROR, if (rawOnly) "富士只回传了 RAF，请在机身选择 JPEG 后重连"
            else "未收到本次富士 JPEG，请检查机身画质和 USB 联机设置后重连")
    }

    override fun jpeg(active: () -> Boolean) = synchronized(monitor) { if (opened && active()) photo else null }
    override fun thumbnail() = synchronized(monitor) { photo }

    override fun close() = synchronized(monitor) {
        opened = false
        photo = null
        release()
        runCatching { endView() }
        if (!restorePriority) return@synchronized
        restorePriority = false
        runCatching { write(PRIORITY, 1) }
        Unit
    }
}
