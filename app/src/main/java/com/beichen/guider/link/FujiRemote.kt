package com.beichen.guider.link

import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.CameraPhase
import com.beichen.guider.diagnostics.ConnectionDiagnostics.PtpBrand
import com.beichen.guider.link.FujiCodec as Codec
import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.PropDesc
import com.beichen.guider.link.PtpCameraLink.Response
import java.io.File
import com.beichen.guider.storage.PhonePhoto
import kotlin.math.abs

/**
 * FUJIFILM X / GFX USB 联机拍摄。协议参考 libgphoto2 的 ptp2/library.c、config.c
 * 以及 https://github.com/mikefsq/ptp/blob/main/fuji/capture.go 的 X-T5 半按时序。
 * 仅按用户选择切换附加写卡。用曝光前后的句柄差集绑定本次照片。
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
        private const val MEDIA = 0xd20c
        private const val EVENTS = 0xd212
        private const val OLD_SHUTTER = 0xd219
        private const val HALF = 0x0200
        private const val HALF_SETTLE_MS = 300L
        private const val HALF_UP = 0x0004
        private const val FULL = 0x0304
        private const val BULB_ON = 0x0500
        private const val BULB_OFF = 0x000c
        private const val PREVIEW = -2147483647 // 0x80000001，OpenCapture 固定的实时取景队列
        private const val STILL_STORE = 0x10000001
        private const val LIVE_STORE = 0x10000002 // 富士 Live RAM，独立于 Still RAM 和存储卡
        private val objects = setOf(Ptp.OC_GET_OBJECT_HANDLES, Ptp.OC_GET_OBJECT_INFO, Ptp.OC_GET_OBJECT)

        fun supportsPreview(ops: Set<Int>) = ops.containsAll(objects) &&
            Ptp.OC_INITIATE_OPEN_CAPTURE in ops && Ptp.OC_TERMINATE_OPEN_CAPTURE in ops &&
            Ptp.OC_DELETE_OBJECT in ops

        fun readsData(op: Int) = op in objects || op == EXTENDED_INFO ||
            op == Ptp.OC_GET_STORAGE_IDS || op == Ptp.OC_GET_STORAGE_INFO ||
            op == Ptp.OC_GET_DEVICE_PROP_DESC || op == Ptp.OC_GET_DEVICE_PROP_VALUE
    }

    private val properties = props.toMutableSet()
    private var restorePriority = false
    private var gestures = emptySet<Int>()
    @Volatile private var opened = false
    private var previewTid = 0
    private var endedOurView = false
    private var discardQueuedFrame = false
    private var pendingRelease = 0
    private var uncertain = false
    private var shutter: PropDesc? = null
    private var sensitivity: PropDesc? = null
    private var media: PropDesc? = null
    private var cardFormat: Int? = null
    private var savedFormat: Int? = null
    private var restoreMedia: Int? = null
    private var writtenMedia: Int? = null
    private var cards: Set<Int> = emptySet()
    private var cardOnly = false
    private var photo: ByteArray? = null
    private class Still(val handle: Int, val info: ByteArray) {
        var saved: PhonePhoto? = null

        // 只在取景恢复受阻时回读。避免文件被移走、被覆盖或磁盘写入异常时释放唯一副本。
        fun matchesFile(jpeg: ByteArray) = saved?.let { PtpPhotoFiles.matches(it, jpeg) } == true
    }
    private var still: Still? = null
    var releasingStill: Int? = null
        private set
    val framePending get() = !opened || uncertain || pendingRelease != 0 || still?.let { it.saved == null } == true
    private var viewStatus = "未开启"
    private var transferStatus = "无待确认照片"
    private var pendingRaf = false
    private var photoSinceView = false

    private class ViewRequest(val afterShot: Boolean) {
        var rejected = 0
        var busyBeforeOpen = 0
        var code = Ptp.RC_DEVICE_BUSY
        var operation = Ptp.OC_GET_OBJECT_HANDLES
        val stage get() = when (operation) {
            Ptp.OC_GET_OBJECT_HANDLES -> "读取对象列表"
            Ptp.OC_GET_STORAGE_INFO -> "读取存储区"
            Ptp.OC_GET_OBJECT_INFO -> "核对照片或取景帧"
            Ptp.OC_GET_OBJECT -> "复核临时 JPEG"
            else -> "开启取景"
        }
        var checkBuffer = true
        var justReleased = false
    }
    @Volatile private var opening: ViewRequest? = null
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
        " · 对焦 500A=${focusMode?.let { hex(it) } ?: "未知"} · D209=$focusStatus · 取景状态 $viewStatus" +
        " · 传输 $transferStatus · 存储 D20C=${media?.current() ?: "未知"} · 可验证存储卡 ${cards.size}"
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
        refreshMedia()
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

    // X-T3 的 D20C 只管联机时是否另外写卡。PHONE / BOTH 仍由应用下载 JPEG。
    // CARD 还要求机身提供可核对的独立存储卡，不能根据 D20C 回显断言已存卡。
    private fun cardStores(): Set<Int> {
        if (Ptp.OC_GET_STORAGE_IDS !in ops || Ptp.OC_GET_STORAGE_INFO !in ops) return emptySet()
        val ids = Codec.handles(send(Ptp.OC_GET_STORAGE_IDS).bytes()) ?: return emptySet()
        if (ids.size > 16) return emptySet()
        return ids.filterTo(mutableSetOf()) { id ->
            id != STILL_STORE && id != LIVE_STORE && (id and 0xffff) != 0 &&
                Codec.isWritableCard(send(Ptp.OC_GET_STORAGE_INFO, id).bytes())
        }
    }

    private fun mediaDescriptor(): PropDesc? = descriptor(MEDIA)?.takeIf { d ->
        d.dataType == Ptp.DT_UINT16 && d.current() in 1..4 &&
            (d.options().isEmpty() || d.current() in d.options())
    }

    private fun refreshMedia() {
        media = mediaDescriptor()
        val current = media?.current()
        if (current in 1..3) savedFormat = current
        cardFormat = if (current == null) null else savedFormat ?: Codec.cardFormat(read16(QUALITY))
        cards = if (cardFormat != null) cardStores() else emptySet()
        if (current !in 1..3) cardOnly = false
    }

    // 只供主相机的手动刷新，不放到取景或 ISO 轮询中。
    fun refreshStorage() = synchronized(monitor) {
        if (opened && !uncertain && pendingRelease == 0) refreshMedia()
    }

    val storageMode: PhotoDestination? get() = when (media?.current()) {
        Codec.CARD_OFF -> PhotoDestination.PHONE
        in 1..3 -> if (cardOnly) PhotoDestination.CARD else PhotoDestination.BOTH
        else -> null
    }

    val storageModes: Set<PhotoDestination> get() = buildSet {
        val d = media ?: return@buildSet
        val supported = d.options() + d.current()
        if (Codec.CARD_OFF in supported) add(PhotoDestination.PHONE)
        if (cardFormat != null && cardFormat in supported) {
            if (cards.isNotEmpty()) add(PhotoDestination.CARD)
            add(PhotoDestination.BOTH)
        }
    }

    fun setStorageMode(mode: PhotoDestination): Boolean = synchronized(monitor) {
        if (!opened || uncertain || pendingRelease != 0) {
            error = "请先确认富士机身已停止曝光"
            return false
        }
        refreshMedia()
        val d = media
        if (d == null || mode !in storageModes) {
            error = "富士机身未开放该存储方式，请检查存储卡、画质和联机设置"
            return false
        }
        if (read16(MEDIA) != d.current()) {
            error = "无法确认富士当前写卡设置，未切换保存位置"
            return false
        }
        val target = if (mode == PhotoDestination.PHONE) Codec.CARD_OFF else cardFormat
        if (d.current() != target) {
            val updated = apply(d, target, "联机存储设置")
            if (updated != null) media = updated else refreshMedia()
            // 写入响应丢失时，仅在机身也报告了目标值后保留断开时恢复的依据。
            if (media?.current() == target) {
                if (writtenMedia != d.current()) restoreMedia = d.current()
                writtenMedia = target
            }
            if (updated == null) return false
        }
        cardOnly = mode == PhotoDestination.CARD
        error = ""
        true
    }

    internal fun verifyStorageMode(expected: PhotoDestination): Boolean = synchronized(monitor) {
        if (!opened || storageMode != expected || read16(MEDIA) != media?.current()) {
            error = "富士联机存储设置已改变或无法确认，请重新选择存储方式"
            return false
        }
        true
    }

    private fun restoreStorage() {
        val original = restoreMedia ?: return
        if (original == writtenMedia) return
        val current = mediaDescriptor() ?: return
        if (current.current() == writtenMedia) apply(current, original, "原联机存储设置")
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


    fun confirmSaved(shot: Long, jpeg: ByteArray, file: File) = confirmSaved(shot, jpeg, PhonePhoto.local(file))

    fun confirmSaved(shot: Long, jpeg: ByteArray, file: PhonePhoto) = synchronized(monitor) {
        if (opened && !uncertain && shot == sequence && jpeg === photo) still?.let {
            it.saved = file
            transferStatus = "手机已保存 · 待核对 Still"
        }
    }

    // 只有拿到本次手机存档，且机身反复拒绝取景，才尝试确认 Still RAM 传输。
    // X-T3 存储布局见 libgphoto2 #496，联机缓冲阻塞取景见 #1241、PR #1363。
    private fun releaseBlockedStill(req: ViewRequest, list: Set<Int>, active: () -> Boolean): Response? {
        val image = still ?: return null
        val jpeg = photo ?: return null
        if (!req.checkBuffer || image.saved == null || image.handle !in list || !active()) return null
        req.checkBuffer = false
        fun keep(reason: String): Response? {
            transferStatus = "保留临时照片 · $reason"
            return null
        }
        fun readFailure(operation: Int, response: Response): Response? {
            // 只允许重试只读核对，不能把检查失败当成删除授权。
            req.operation = operation
            req.code = response.code
            req.checkBuffer = response.code == Ptp.RC_DEVICE_BUSY
            if (req.checkBuffer || response.code == Ptp.RC_INVALID_OBJECT_HANDLE)
                return keep("${req.stage} ${hex(response.code)}")
            return fail(response.code, "富士${req.stage}失败（${hex(response.code)}），已保留临时照片")
        }
        if (Ptp.OC_GET_STORAGE_INFO !in ops) return keep("无法核对存储区")
        val storage = send(Ptp.OC_GET_STORAGE_INFO, STILL_STORE)
        if (!storage.ok) return readFailure(Ptp.OC_GET_STORAGE_INFO, storage)
        if (!Codec.isStillRam(storage.data)) return keep("存储区不是可确认的 Still RAM")
        if (!active()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        val current = send(Ptp.OC_GET_OBJECT_INFO, image.handle)
        if (!current.ok) return readFailure(Ptp.OC_GET_OBJECT_INFO, current)
        if (!current.data.contentEquals(image.info)) return keep("照片信息已变化")
        if (!image.matchesFile(jpeg)) return keep("手机文件未通过核对")
        if (!active()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        // 即使文件名和大小没变，机身也可能复用句柄。再核对一次实际内容。
        val check = send(Ptp.OC_GET_OBJECT, image.handle)
        if (!check.ok) return readFailure(Ptp.OC_GET_OBJECT, check)
        if (!check.data.contentEquals(jpeg)) return keep("照片内容已变化")
        if (!active()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        // 一次性授权。即使应答丢失也不再释放该句柄。禁止扫库、删除存储卡照片或 RAF。
        still = null
        releasingStill = image.handle
        val ack = try {
            send(Ptp.OC_DELETE_OBJECT, image.handle, 0)
        } finally {
            releasingStill = null
        }
        transferStatus = if (ack.ok) "已确认临时 JPEG" else "释放应答 ${hex(ack.code)}"
        if (!ack.ok) return fail(ack.code, "富士临时 JPEG 释放未确认（${hex(ack.code)}），未重发")
        req.justReleased = true
        return null
    }

    override fun startView(): Response = startView { true }

    fun startView(active: () -> Boolean): Response {
        val req = synchronized(monitor) {
            if (!opened || uncertain) return fail(Ptp.RC_SESSION_NOT_OPEN, "请先重新连接富士机身")
            if (!previewSupported) return fail(Ptp.RC_OPERATION_NOT_SUPPORTED, "当前富士机身未提供 USB 实时取景")
            if (previewTid != 0) return result(Ptp.RC_OK)
            if (opening != null) return result(Ptp.RC_DEVICE_BUSY)
            ViewRequest(endedOurView && photoSinceView && !framePending).also { opening = it }
        }
        fun current() = opening === req && opened && active()
        val startTime = now()
        try {
            // 仅拍后 Busy 延长到约 8 秒。首次开启或其他拒绝保持原来的 6 次上限。
            var attempt = 0
            while (true) {
                if (attempt > 0) {
                    var wait = minOf(100L * attempt, 600L)
                    while (wait > 0 && current()) {
                        val slice = minOf(100L, wait)
                        pause(slice)
                        wait -= slice
                    }
                }
                synchronized(monitor) {
                    if (!current()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                    req.justReleased = false
                    tryStartView(req, attempt, ::current)?.let { return it }
                    if (!current()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                    attempt++
                    val longWait = req.afterShot && req.code == Ptp.RC_DEVICE_BUSY
                    // 大图回读可能耗尽等待时间。确认成功后仍要试一次取景，不能直接沿用释放前的忙状态。
                    val exhausted = attempt >= (if (longWait) 16 else 6) || now() - startTime >= 8_000L
                    if (exhausted && !req.justReleased) {
                        viewStatus = "${req.stage} ${hex(req.code)} · $attempt 次"
                        if (req.afterShot) ConnectionDiagnostics.ptpLiveResumeFailure(
                            PtpBrand.FUJI, req.operation, req.code, attempt)
                        val hint = if (pendingRaf) "机身还有未传输的 RAF，请先保留原片，下次用单张 JPEG 试拍"
                            else "请检查机身传输状态，稍后点取景重试"
                        return fail(req.code, "富士取景未就绪（$viewStatus）· $transferStatus。$hint")
                    }
                }
            }
        } finally {
            synchronized(monitor) { if (opening === req) opening = null }
        }
    }

    // 返回 null 仅表示可以等待后重试取景，不会再次触发快门。
    private fun tryStartView(req: ViewRequest, attempt: Int, active: () -> Boolean): Response? {
        req.operation = Ptp.OC_GET_OBJECT_HANDLES
        val list = send(Ptp.OC_GET_OBJECT_HANDLES, -1, 0, 0)
        req.code = list.code
        if (list.code == Ptp.RC_DEVICE_BUSY) {
            // 写卡时整机列表可能忙，限定到 Still RAM 的只读枚举仍可能可用。
            // 这份列表只可用于复核手机已有的临时副本，不能据此判断 Live 队列为空。
            if (!req.afterShot || ++req.busyBeforeOpen < 2 || !req.checkBuffer ||
                still?.saved == null || Ptp.OC_GET_STORAGE_INFO !in ops || !active()) return null
            val ram = send(Ptp.OC_GET_OBJECT_HANDLES, STILL_STORE, 0, 0)
            if (ram.code == Ptp.RC_LOCAL_IO || ram.code == Ptp.RC_SESSION_NOT_OPEN)
                return fail(ram.code, "富士读取临时照片列表失败（${hex(ram.code)}），请检查连接")
            val handles = Codec.handles(ram.bytes())?.toSet() ?: return null
            return releaseBlockedStill(req, handles, active)
        }
        val before = Codec.handles(list.bytes())?.toSet()
            ?: return fail(if (list.ok) Ptp.RC_GENERAL_ERROR else list.code, "未读到富士取景前的对象列表")
        val queued = PREVIEW in before
        if (queued) {
            req.operation = Ptp.OC_GET_OBJECT_INFO
            req.code = Ptp.RC_DEVICE_BUSY
            if (endedOurView && attempt < 2) return null
            // 只允许本次连接曾正常停止的 Live 队列。重开前既不下载也不释放遗留帧。
            if (!endedOurView) return fail(Ptp.RC_ACCESS_DENIED, "机身已有同名取景对象，为保护照片已停止取景")
            if (!active()) return result(Ptp.RC_TRANSACTION_CANCELLED)
            val info = send(Ptp.OC_GET_OBJECT_INFO, PREVIEW)
            when {
                info.code == Ptp.RC_DEVICE_BUSY -> {
                    if (req.afterShot && ++req.busyBeforeOpen >= 2) return releaseBlockedStill(req, before, active)
                    return null
                }
                // 旧句柄可能还在列表中，实际已失效。重开后 liveFrame 仍须验证 Live RAM，并丢弃首帧。
                info.code == Ptp.RC_INVALID_OBJECT_HANDLE && req.afterShot -> Unit
                info.code == Ptp.RC_INVALID_OBJECT_HANDLE -> return null
                !info.ok || Ptp.toUInt32(info.data) != LIVE_STORE || Codec.jpegSize(info.data) == null -> {
                    val reason = if (info.ok) Ptp.RC_ACCESS_DENIED else info.code
                    return fail(reason, "富士旧取景对象未通过核对（${hex(reason)}），已保留机身文件")
                }
            }
        }
        if (!active()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        req.busyBeforeOpen = 0
        req.operation = Ptp.OC_INITIATE_OPEN_CAPTURE
        val start = send(Ptp.OC_INITIATE_OPEN_CAPTURE, 0, 0)
        req.code = start.code
        if (start.ok && start.tid > 0) {
            error = ""
            previewTid = start.tid
            endedOurView = false
            photoSinceView = false
            pendingRaf = false
            discardQueuedFrame = queued
            still = null
            viewStatus = "已开启 · 尝试 ${attempt + 1} 次"
            return start
        }
        viewStatus = "启动返回 ${hex(start.code)}"
        if (start.code != Ptp.RC_DEVICE_BUSY && start.code != Ptp.RC_ACCESS_DENIED && start.code != Ptp.RC_GENERAL_ERROR) {
            uncertain = start.ok || start.code == Ptp.RC_LOCAL_IO
            return fail(if (start.ok) Ptp.RC_INVALID_TRANSACTION else start.code, "富士取景启动未确认（${hex(start.code)}），请检查连接")
        }
        if (++req.rejected >= 2) return releaseBlockedStill(req, before, active)
        return null
    }

    override fun endView(): Response = synchronized(monitor) {
        opening = null
        if (previewTid == 0) return result(Ptp.RC_OK)
        val r = send(Ptp.OC_TERMINATE_OPEN_CAPTURE, previewTid)
        if (r.ok) {
            previewTid = 0
            endedOurView = true
            viewStatus = "已关闭"
        } else error = "富士取景未退出，已暂停拍摄"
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
        // 此处仅消费当前 OpenCapture 中已验证属于 Live RAM 的固定虚拟帧。
        val ack = send(Ptp.OC_DELETE_OBJECT, PREVIEW, 0)
        if (!ack.ok) return fail(ack.code, "富士取景帧释放失败，请停止取景后重试")
        if (discardQueuedFrame) {
            discardQueuedFrame = false
            return result(Ptp.RC_DEVICE_BUSY)
        }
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
        if (!jpeg) {
            if (!verifyStorageMode(PhotoDestination.CARD)) return result(Ptp.RC_OPERATION_NOT_SUPPORTED)
            cards = cardStores()
            if (cards.isEmpty()) return fail(Ptp.RC_STORE_NOT_AVAILABLE, "无法确认富士存储卡可写，未触发快门")
        }
        if (!duration.isFinite() || duration <= 0 || duration > Ptp.MAX_BULB_EXPOSURE_SEC ||
            (bulb && duration <= 30.0)) return fail(Ptp.RC_INVALID_PARAMETER, "富士曝光时间超出当前模式范围")
        val stop = endView()
        if (!stop.ok) return stop
        if (DRIVE in properties && !singleFrame())
            return fail(Ptp.RC_INVALID_PARAMETER, "请将富士机身切到照片单拍，关闭连拍和自拍")
        if (jpeg && QUALITY in properties && read16(QUALITY) !in 2..5)
            return fail(Ptp.RC_INVALID_PARAMETER, "请在富士机身启用 JPEG 或 RAW + JPEG")
        if (!setShutter(duration, bulb)) return result(Ptp.RC_INVALID_PARAMETER)
        return null
    }

    /** D208 只设置动作，随后一次 InitiateCapture 才执行。回包不明时不重发快门。 */
    private fun press(action: Int, cancelled: () -> Boolean): Response = synchronized(monitor) {
        fun rejected(code: Int, reason: String): Response {
            val phase = when (action) {
                HALF -> CameraPhase.HALF_PRESS
                FULL -> CameraPhase.FULL_PRESS
                else -> CameraPhase.BULB
            }
            ConnectionDiagnostics.ptpFailure(PtpBrand.FUJI, phase, code)
            return fail(code, reason)
        }
        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        val set = write(RELEASE, action)
        if (!set.ok) return rejected(set.code, "机身未接受富士快门动作 0x${action.toString(16)}")
        if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
        if (action != HALF) uncertain = true // 只在确定取得本次照片后解除，避免迟到的 JPEG 归到下一次
        pendingRelease = if (action == BULB_ON) BULB_OFF else HALF_UP
        val trigger = send(Ptp.OC_INITIATE_CAPTURE, 0, 0)
        if (!trigger.ok) return rejected(trigger.code, "富士快门响应异常，已停止重试，请检查机身")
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
            opening = null
            photo = null
            still = null
            pendingRaf = false
            photoSinceView = false
            transferStatus = "等待本次拍摄"
            prepare(seconds, bulb, jpeg)?.let { return it }
            handles() ?: return fail(Ptp.RC_GENERAL_ERROR, "拍摄前未能读取富士照片列表，未触发快门")
        }
        val started: Long
        try {
            focus(cancelled)?.let {
                ConnectionDiagnostics.ptpFailure(PtpBrand.FUJI, CameraPhase.FOCUS, it.code)
                return it
            }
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
        return receive(before, deadline, jpeg, cancelled)
    }

    private fun receive(before: Set<Int>, deadline: Long, jpeg: Boolean, cancelled: () -> Boolean): Response {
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
            var candidate: Still? = null
            var size = 0
            var pending = false
            var jpegStorage = 0
            var paired = false
            var ramRaf = false
            val cardImages = mutableSetOf<Int>()
            for (id in fresh) {
                if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                val info = send(Ptp.OC_GET_OBJECT_INFO, id)
                if (!info.ok) {
                    pending = true
                    break
                }
                val store = Ptp.toUInt32(info.data)
                if (store == LIVE_STORE) continue
                if (!jpeg) {
                    if (id <= 0 || store !in cards) continue
                    val format = Codec.cardImage(info.data) ?: continue
                    if (!cardImages.add(format))
                        return fail(Ptp.RC_GENERAL_ERROR, "富士存储卡新增多张同格式照片，无法确认本次写卡")
                    continue
                }
                if (Codec.isRaf(info.data)) {
                    rawOnly = true
                    if (store == STILL_STORE) ramRaf = true
                }
                if (Codec.oversizedJpeg(info.data)) return fail(Ptp.RC_GENERAL_ERROR,
                    "富士 JPEG 超过传输上限，请调低 JPEG 尺寸或画质，使单张小于 32 MiB，再重新连接")
                val length = Codec.jpegSize(info.data) ?: continue
                if (handle != null) {
                    // 双存时同一张 JPEG 可能同时出现在 Still RAM 与卡上。只下载 RAM 这一份。
                    val separate = (jpegStorage == STILL_STORE && store in cards) ||
                        (store == STILL_STORE && jpegStorage in cards)
                    if (paired || !separate || size != length ||
                        media?.current() !in setOf(Codec.CARD_JPEG, Codec.CARD_RAW_JPEG))
                        return fail(Ptp.RC_GENERAL_ERROR, "富士新增多张 JPEG，无法确定本次照片")
                    paired = true
                    if (store != STILL_STORE) continue
                }
                handle = id
                jpegStorage = store
                size = length
                // 先记录候选，整张对象表检查完才能判断双存。卡上副本的枚举顺序不固定。
                if (id > 0 && store == STILL_STORE)
                    candidate = Still(id, requireNotNull(info.data).clone())
            }
            if (!pending && !jpeg) {
                val saved = when (media?.current()) {
                    Codec.CARD_RAW_JPEG -> Codec.CARD_JPEG in cardImages && Codec.CARD_RAW in cardImages
                    Codec.CARD_RAW -> Codec.CARD_RAW in cardImages
                    Codec.CARD_JPEG -> Codec.CARD_JPEG in cardImages
                    else -> false
                }
                if (saved) return synchronized(monitor) {
                    if (!opened || cancelled()) return result(Ptp.RC_TRANSACTION_CANCELLED)
                    photoSinceView = true
                    transferStatus = "仅机身存卡"
                    uncertain = false
                    result(Ptp.RC_OK)
                }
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
                        photoSinceView = true
                        // 双存只接受已验证的可移动卡 + Still RAM 等长 JPEG 对。
                        // 含 RAF、第三份对象、未知存储区时不授权释放任何实拍对象。
                        still = candidate?.takeIf { it.handle == handle &&
                            (fresh.size == 1 || (paired && fresh.size == 2)) }
                        pendingRaf = ramRaf
                        transferStatus = when {
                            ramRaf -> "Still 含 RAF，保留"
                            still == null -> "新增 ${fresh.size} 项，无法唯一确认临时 JPEG"
                            paired -> "双存 · 等待手机保存"
                            else -> "Still · 等待手机保存"
                        }
                        uncertain = false
                        return result(Ptp.RC_OK)
                    }
                }
            }
            pause(150)
        }
        if (!opened || cancelled()) return fail(Ptp.RC_TRANSACTION_CANCELLED, "已中止富士拍摄，请确认机身已停止曝光后重连")
        if (!jpeg) return fail(Ptp.RC_GENERAL_ERROR, "未能确认富士存储卡新增本次照片，请检查机身后重连，未补拍")
        return fail(Ptp.RC_GENERAL_ERROR, if (rawOnly) "富士只回传了 RAF，请在机身选择 JPEG 后重连"
            else "未收到本次富士 JPEG，请检查机身画质和 USB 联机设置后重连")
    }

    override fun jpeg(active: () -> Boolean) = synchronized(monitor) { if (opened && active()) photo else null }
    override fun thumbnail() = synchronized(monitor) { photo }

    override fun close() = synchronized(monitor) {
        opened = false
        photoSinceView = false
        photo = null
        still = null
        release()
        runCatching { endView() }
        runCatching { restoreStorage() }
        restoreMedia = null
        writtenMedia = null
        savedFormat = null
        media = null
        cards = emptySet()
        cardOnly = false
        if (!restorePriority) return@synchronized
        restorePriority = false
        runCatching { write(PRIORITY, 1) }
        Unit
    }
}
