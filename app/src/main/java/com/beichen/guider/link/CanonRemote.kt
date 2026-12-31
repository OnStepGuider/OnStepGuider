package com.beichen.guider.link

import com.beichen.guider.link.CanonEosCodec as Codec
import com.beichen.guider.link.PtpCameraLink.Response
import kotlin.math.abs

/**
 * Canon EOS USB PTP. 原始命令和属性表参照 libgphoto2 的 ptp2/config.c、library.c 和 ptp.h：
 * https://github.com/gphoto/libgphoto2/tree/303aa8e991d3e99e89b329206d9247918ebcdf0d/camlibs/ptp2
 * EOS 扩展的 GetEvent 同时承载属性变化与照片通知，曝光期间必须只有拍摄任务消费事件。
 * 相机保留卡内原片。PHONE 表示额外读取 JPEG，绝不把拍摄目标改成仅传输至电脑。
 */
internal class CanonRemote(
    private val ops: Set<Int>,
    private val exchange: (Int, IntArray, ByteArray?) -> Response,
    private val listHandles: () -> List<Int>?,
    private val monitor: Any = Any(),
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : TetherRemote {
    companion object {
        const val VID = 0x04a9
        const val MODE_HINT = "请检查佳能机身是否支持 USB 遥控。选择照片导入/遥控，退出无线连接、录像和回放，再重新连接。"
        private const val RELEASE = 0x910f
        private const val SET = 0x9110
        private const val REMOTE = 0x9114
        private const val EVENT_MODE = 0x9115
        private const val EVENTS = 0x9116
        private const val KEEP_ON = 0x911d
        private const val BULB_START = 0x9125
        private const val BULB_END = 0x9126
        private const val REQUEST = 0x9127
        private const val PRESS = 0x9128
        private const val UP = 0x9129
        private const val REQUEST_OLC = 0x913d
        private const val VIEW = 0x9153
        private const val TV = 0xd102
        private const val ISO = 0xd103
        private const val AE = 0xd105
        private const val DRIVE = 0xd106
        private const val BATTERY = 0xd111
        private const val DEST = 0xd11c
        private const val OUTPUT = 0xd1b0
        private const val EVF = 0xd1b1
        private const val OLC_VERSION = 0xd199
        private const val HOST_ONLY = 4
        private val nonSingleDrive = setOf(1, 2, 4, 5, 7, 0x10, 0x11, 0x12, 0x14, 0x15, 0x16)
        private val emptyEvent = byteArrayOf(8, 0, 0, 0, 0, 0, 0, 0)

        private val skipClose = setOf(0x3281, 0x3294, 0x3295, 0x32af, 0x32da, 0x32e1, 0x32e2)
        fun skipCloseSession(pid: Int) = pid in skipClose
        fun supported(ops: Set<Int>) = REMOTE in ops && EVENT_MODE in ops && EVENTS in ops &&
            ((PRESS in ops && UP in ops) || RELEASE in ops)
        fun supportsPreview(ops: Set<Int>) = supported(ops) && VIEW in ops && SET in ops
        fun readsData(op: Int) = when (op) {
            EVENTS, VIEW, PtpCameraLink.OC_GET_OBJECT_INFO, PtpCameraLink.OC_GET_PARTIAL_OBJECT,
            PtpCameraLink.OC_GET_OBJECT, PtpCameraLink.OC_GET_THUMB -> true
            else -> false
        }
        fun logCommand(op: Int) = when (op) {
            REMOTE, EVENT_MODE, SET, PRESS, UP, RELEASE, BULB_START, BULB_END -> true
            else -> false
        }
        fun isOtherFamily(model: String) = model.contains("PowerShot", true) ||
            model.contains("EOS M", true) || model.contains("IXUS", true)
        private fun result(code: Int) = Response(code, intArrayOf(), null)
    }

    private val paired = PRESS in ops && UP in ops
    private val dedicatedBulb = BULB_START in ops && BULB_END in ops
    private val card = CanonCard(ops) { op, args -> exchange(op, args, null) }
    // 当前 EOS 流程只读取已经写卡的对象，不把卡上唯一的原片删除来模拟仅手机。
    val storageModes get() = if (card.readable) setOf(PhotoDestination.CARD, PhotoDestination.BOTH)
        else setOf(PhotoDestination.CARD)
    private val props = mutableMapOf<Int, Int>()
    // 老机身可能不报告 D11C。明确报告无目标或需要主机接收时，禁止按当前配置触发。
    private val needsCardTarget get() = props[DEST]?.let { it == 0 || it and HOST_ONLY != 0 } == true
    private val options = mutableMapOf<Int, List<Int>>()
    private var remoteMode = false
    private var eventMode = false
    private var busy = false
    private var drained = false
    private var keepAt = 0L
    private var savedEvf: Int? = null
    private var savedOutput: Int? = null
    private var viewing = false
    private var restoreDestination: Int? = null
    private var releasePending = 0
    private var halfPending = false
    private var uncertain = false
    private var photo: CanonCard.Photo? = null
    private val recentHandles = linkedSetOf<Int>()

    /** 目录可能晚于事件更新，且松开全按时就可能收到新图。两侧的通知不能混用。 */
    private class Shot(handles: List<Int>?) {
        val canCompare = handles != null
        val exclude = handles.orEmpty().toMutableSet()
        var early: List<Codec.Event>? = emptyList()
    }

    override var sequence = 0L
        private set
    @Volatile override var error = ""
        private set

    override val description get() = if (paired) "佳能 EOS · USB 遥控" else "佳能 EOS · 单次触发"
    override val previewSupported get() = supportsPreview(ops)
    override val inBulb get() = props[AE] == 4 || Codec.isBulb(props[TV])
    override val seconds get() = if (inBulb) null else props[TV]?.let(Codec::seconds)
    override val iso get() = props[ISO]?.let(Codec::iso)
    override val isoAuto get() = props[ISO] == 0 || props[ISO] == 1
    override val battery get() = when (props[BATTERY]) { 1 -> 50; 2 -> 100; 4 -> 75; 5 -> 25; else -> 0 }
    override val isoValues get() = options[ISO].orEmpty().mapNotNull(Codec::iso).distinct().sorted()
    override val timedShutters get() = options[TV].orEmpty().mapNotNull(Codec::seconds).distinct().sorted()
    override val shutterRange: PtpCameraLink.ShutterRange get() {
        val times = timedShutters
        val canSetBulb = SET in ops && options[TV].orEmpty().any(Codec::isBulb)
        return PtpCameraLink.ShutterRange(times.firstOrNull(), times.lastOrNull(), description,
            (dedicatedBulb || paired) && (inBulb || canSetBulb))
    }
    override val diagnostic get() = "$description · 取景 $previewSupported · B 门 ${shutterRange.supportsBulb} · " +
        "模式 ${props[AE]} · 驱动 ${props[DRIVE]} · 快门 ${props[TV]} (${timedShutters.size} 档) · ISO ${props[ISO]} (${isoValues.size} 档) · " +
        "D11C ${props[DEST]} · 分块读取 ${PtpCameraLink.OC_GET_PARTIAL_OBJECT in ops} · 已确认 ${photo?.format}"

    private fun send(op: Int, vararg args: Int) = exchange(op, args, null)
    private fun fail(code: Int, why: String): Response {
        error = why
        return result(code)
    }

    /** 未解析的通知不代表队列已空。仅在等待写卡时允许机身短暂返回 DeviceBusy。 */
    private fun poll(writing: Boolean = false): List<Codec.Event>? {
        drained = false
        val r = send(EVENTS)
        if (writing && r.code == PtpCameraLink.RC_DEVICE_BUSY) return emptyList()
        if (!r.ok) {
            error = "佳能读取事件失败（0x%04X），请等机身就绪后刷新".format(r.code)
            return null
        }
        val data = r.data ?: byteArrayOf()
        val batch = Codec.parseEvents(data, props[OLC_VERSION] ?: 0)
        if (batch == null || Codec.Lost in batch) {
            props.clear()
            options.clear()
            error = "佳能事件缺失或不完整，请重新连接后核对参数"
            return null
        }
        drained = data.isEmpty() || data.contentEquals(emptyEvent)
        for (e in batch) when (e) {
            is Codec.Property -> props[e.code] = e.value
            is Codec.Options -> options[e.code] = e.values
            is Codec.State -> busy = e.value == 1
            is Codec.ObjectAdded -> {
                recentHandles.add(e.handle)
                if (recentHandles.size > 64) recentHandles.remove(recentHandles.first())
            }
            else -> Unit
        }
        return batch
    }

    override fun open(): String? {
        if (!supported(ops)) return MODE_HINT
        if (!send(REMOTE, 1).ok) return MODE_HINT
        remoteMode = true
        if (!send(EVENT_MODE, 1).ok) return "佳能无法开启事件通道。$MODE_HINT"
        eventMode = true
        if (REQUEST_OLC in ops) send(REQUEST_OLC, 0x1fff)
        repeat(10) { i ->
            if (poll() == null) return error
            if (TV in props && DEST in props && ISO in props && (!previewSupported || OUTPUT in props)) return null
            if (i == 2 && REQUEST in ops) {
                for (code in listOf(TV, ISO, AE, DEST, DRIVE)) if (code !in props) send(REQUEST, code)
                if (previewSupported && OUTPUT !in props) send(REQUEST, OUTPUT)
            }
            pause(50)
        }
        return null // 老机型可能只上报部分参数，允许在机身上设置。
    }

    override fun refresh(): Boolean {
        if (!eventMode || poll() == null) return false
        if (KEEP_ON in ops && now() >= keepAt) {
            keepAt = now() + 10000
            send(KEEP_ON)
        }
        return true
    }

    private fun write(code: Int, value: Int) =
        exchange(SET, intArrayOf(), Codec.propertyPayload(code, value))

    private fun verified(code: Int, raw: Int?, label: String): Boolean {
        if (raw != null && props[code] == raw) return true
        if (raw == null || SET !in ops) {
            error = "佳能未声明该${label}档位，请在机身设好后刷新"
            return false
        }
        val r = write(code, raw)
        if (!r.ok) {
            error = "佳能拒绝修改$label（0x%04X），请检查拍摄模式".format(r.code)
            return false
        }
        if (REQUEST in ops) send(REQUEST, code)
        repeat(10) {
            if (poll() == null) return false
            if (props[code] == raw) return true
            pause(60)
        }
        error = "佳能未确认$label，请在机身核对后刷新"
        return false
    }

    override fun setIso(value: Int): Boolean {
        error = ""
        if (!refresh()) return false
        if (value > 0 && iso == value) return true
        return verified(ISO, Codec.isoCode(value, options[ISO].orEmpty()), "ISO")
    }

    private fun matches(value: Double) = seconds?.let { abs(value - it) <= it * 0.01 } == true

    override fun setShutter(value: Double, bulb: Boolean): Boolean {
        error = ""
        if (!refresh()) return false
        if (bulb) {
            if (!shutterRange.supportsBulb) {
                error = "当前机身未声明可控 B 门，请检查 B 档或 M 档快门设置"
                return false
            }
            return inBulb || verified(TV, options[TV].orEmpty().firstOrNull(Codec::isBulb), "B 门")
        }
        if (props[AE] == 4) {
            error = "请将佳能机身从 B 档切换至 M 档，再刷新快门"
            return false
        }
        return matches(value) || verified(TV, Codec.shutterCode(value, options[TV].orEmpty()), "快门")
    }

    override fun startView(): Response {
        error = ""
        if (!previewSupported) return fail(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED, "机身未声明 USB 实时取景")
        if (viewing) return result(PtpCameraLink.RC_OK)
        if (!refresh()) return result(PtpCameraLink.RC_GENERAL_ERROR)
        val mode = props[EVF]
        val output = props[OUTPUT]
        if (mode == 0) {
            savedEvf = mode
            val r = write(EVF, 1)
            if (!r.ok) { endView(); return fail(r.code, "请在佳能机身启用实时取景") }
        }
        if (output == 0 || output == 1) {
            savedOutput = output
            val r = write(OUTPUT, 2)
            if (!r.ok) { endView(); return fail(r.code, "佳能无法将取景画面输出至手机") }
        }
        viewing = true
        return result(PtpCameraLink.RC_OK)
    }

    override fun endView(): Response {
        viewing = false
        var status = result(PtpCameraLink.RC_OK)
        savedOutput?.let { val r = write(OUTPUT, it); if (r.ok) savedOutput = null else status = r }
        savedEvf?.let { val r = write(EVF, it); if (r.ok) savedEvf = null else status = r }
        return status
    }

    override fun liveFrame(): Response {
        if (!viewing) return result(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED)
        val r = send(VIEW, 0x00200000, 0, 0)
        if (!r.ok) return if (r.code == 0xa102) result(PtpCameraLink.RC_DEVICE_BUSY) else r
        return r.copy(data = r.data?.let(Codec::previewJpeg))
    }

    private fun prepare(seconds: Double, bulb: Boolean, jpeg: Boolean): Response? {
        error = ""
        if (!seconds.isFinite() || seconds <= 0 || seconds > PtpCameraLink.MAX_BULB_EXPOSURE_SEC)
            return fail(PtpCameraLink.RC_INVALID_PARAMETER, "佳能曝光时间无效")
        if (uncertain || releasePending != 0 || halfPending)
            return fail(PtpCameraLink.RC_DEVICE_BUSY, "上一张拍摄状态不明，请确认快门已关闭后重新连接")
        if (jpeg && !card.readable)
            return fail(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED, "佳能未声明 USB 照片读取，请改用机身存卡")
        if (!endView().ok) return fail(PtpCameraLink.RC_DEVICE_BUSY, "取景状态未恢复，请重新连接")
        if (!refresh()) return result(PtpCameraLink.RC_GENERAL_ERROR)
        if (needsCardTarget) {
            val storage = options[DEST]?.firstOrNull { it in 1..3 }
            if (storage == null)
                return fail(PtpCameraLink.RC_STORE_NOT_AVAILABLE, "无法确认佳能存卡目标，请插入可写存储卡后重连")
            // 即使写入应答丢失，也要在正常断开时尝试还原。
            restoreDestination = props[DEST]
            if (!verified(DEST, storage, "存卡目标")) return result(PtpCameraLink.RC_STORE_NOT_AVAILABLE)
        }
        if (bulb) {
            if (!setShutter(seconds, true)) return result(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED)
        } else if (inBulb || (this.seconds != null && !matches(seconds))) {
            return fail(PtpCameraLink.RC_INVALID_PARAMETER, "快门与机身不一致，请刷新佳能参数后重新设置")
        }
        return null
    }

    // 扫描卡内列表可能耗时。最后一次读回放在扫描之后，避免期间用户拨动快门或切换至 B 档。
    private fun beforePressEvents(shot: Shot): Boolean {
        val events = poll() ?: return false
        for (event in events) when (event) {
            is Codec.ObjectAdded -> shot.exclude.add(event.handle)
            is Codec.Transfer -> {
                error = "佳能仍在请求传输上次拍摄的照片，请确认机身存卡并重连"
                return false
            }
            is Codec.CaptureError -> {
                error = "佳能机身报错（0x%04X），请核对机身提示".format(event.code)
                return false
            }
            else -> Unit
        }
        return true
    }

    private fun checkBeforePress(shot: Shot, seconds: Double, bulb: Boolean): Response? {
        repeat(12) {
            if (!beforePressEvents(shot)) return result(PtpCameraLink.RC_GENERAL_ERROR)
            if (drained) {
                if (busy) return fail(PtpCameraLink.RC_DEVICE_BUSY, "佳能机身忙，请等待写卡完成")
                if (props[DRIVE] in nonSingleDrive)
                    return fail(PtpCameraLink.RC_INVALID_PARAMETER, "请将佳能机身设为单拍，关闭自拍倒计时。连拍由应用控制")
                if (needsCardTarget)
                    return fail(PtpCameraLink.RC_STORE_NOT_AVAILABLE, "请检查佳能机身存储卡")
                val manualOnBody = TV !in props && props[AE] == 3
                if (inBulb != bulb || (!bulb && !matches(seconds) && !manualOnBody))
                    return fail(PtpCameraLink.RC_INVALID_PARAMETER, "未确认佳能快门，请切换至 M 档并刷新")
                return null
            }
        }
        return fail(PtpCameraLink.RC_DEVICE_BUSY, "佳能事件队列未清空，请等待机身空闲后再试")
    }

    private fun bulbCommand(op: Int): Response {
        val r = send(op)
        val inner = r.param(0)
        return if (r.ok && inner and 0x7000 == 0x2000) result(inner) else r
    }

    // 先记下需要释放的动作，即使 USB 在发送后超时，也必须尝试收尾，不再触发第二次快门。
    private fun press(shot: Shot, bulb: Boolean, cancelled: () -> Boolean): Response {
        if (bulb && dedicatedBulb) {
            releasePending = BULB_END
            return bulbCommand(BULB_START)
        }
        if (paired) {
            if (!bulb) {
                halfPending = true
                val half = send(PRESS, 1, 1) // 禁用自动对焦
                if (!half.ok) return half
                // 手动对焦时等待机身响应半按，至多等待 100 ms，不要求镜头合焦。
                val deadline = now() + 100
                do {
                    if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
                    if (!beforePressEvents(shot)) return result(PtpCameraLink.RC_GENERAL_ERROR)
                    if (!drained || now() >= deadline) break
                    pause(20)
                } while (true)
                if (needsCardTarget)
                    return fail(PtpCameraLink.RC_STORE_NOT_AVAILABLE, "半按后佳能存卡目标已变化，未触发快门，请检查存储卡")
                if (inBulb || props[DRIVE] in nonSingleDrive)
                    return fail(PtpCameraLink.RC_INVALID_PARAMETER, "半按后机身模式改变，请切换至 M 档单拍并刷新")
                if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
            }
            releasePending = if (bulb) 3 else 2
            return send(PRESS, releasePending, 1)
        }
        if (bulb) return result(PtpCameraLink.RC_OPERATION_NOT_SUPPORTED)
        val r = send(RELEASE)
        if (!r.ok || r.param(0) == 0) return r
        return fail(PtpCameraLink.RC_GENERAL_ERROR, when (r.param(0)) {
            1 -> "佳能对焦失败，请改用手动对焦"
            3 -> "请关闭反光板预升后重试"
            7, 8 -> "佳能存储卡已满或写保护"
            else -> "佳能机身拒绝拍摄（${r.param(0)}）"
        })
    }

    private fun release(shot: Shot? = null): Boolean {
        try {
            if (releasePending != 0) {
                val r = if (releasePending == BULB_END) bulbCommand(BULB_END) else send(UP, releasePending)
                if (r.ok) {
                    val pollBetween = releasePending == 2 && halfPending
                    releasePending = 0
                    if (pollBetween && shot != null) shot.early = poll(writing = true)
                }
            }
        } finally {
            if (halfPending && send(UP, 1).ok) halfPending = false
        }
        return releasePending == 0 && !halfPending
    }

    override fun close() {
        if (!remoteMode) return
        release()
        endView()
        restoreDestination?.let { write(DEST, it) }
        if (eventMode) send(EVENT_MODE, 0)
        send(REMOTE, 0)
        eventMode = false
        remoteMode = false
    }

    override fun capture(
        seconds: Double, bulb: Boolean, jpeg: Boolean,
        progress: (Double, Double) -> Unit, closing: () -> Unit, cancelled: () -> Boolean,
    ): Response {
        val shot: Shot
        synchronized(monitor) {
            if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
            photo = null
            sequence++
            prepare(seconds, bulb, jpeg)?.let { return it }
            shot = Shot(if (PtpCameraLink.OC_GET_OBJECT_HANDLES in ops) listHandles() else null)
            shot.exclude.addAll(recentHandles)
        }
        if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
        var released: Boolean
        var triggered = false
        var keepFailed = false
        val response: Response
        try {
            response = synchronized(monitor) {
                if (!eventMode || cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
                checkBeforePress(shot, seconds, bulb)?.let { return it }
                if (cancelled()) return result(PtpCameraLink.RC_TRANSACTION_CANCELLED)
                press(shot, bulb, cancelled)
            }
            triggered = response.ok
            if (response.ok && bulb) {
                val started = now()
                val total = (seconds * 1000).toLong()
                var nextKeep = 10000L
                while (!cancelled()) {
                    val elapsed = now() - started
                    if (elapsed >= total) break
                    progress(elapsed / 1000.0, seconds)
                    if (elapsed >= nextKeep && total - elapsed > 1500 && KEEP_ON in ops) {
                        if (!send(KEEP_ON).ok) {
                            keepFailed = true
                            break
                        }
                        nextKeep = elapsed + 10000
                    }
                    pause(minOf(100L, total - elapsed))
                }
                closing()
            }
        } catch (e: Exception) {
            uncertain = true
            throw e
        } finally {
            released = synchronized(monitor) { release(if (triggered) shot else null) }
        }
        if (!released) {
            uncertain = true
            return fail(PtpCameraLink.RC_GENERAL_ERROR, "无法确认佳能快门已释放，请立即检查机身并重新连接")
        }
        if (keepFailed) {
            uncertain = true
            return fail(PtpCameraLink.RC_GENERAL_ERROR, "佳能 B 门保活失败，已提前释放快门，请检查机身并重连")
        }
        if (!response.ok) {
            uncertain = response.code == PtpCameraLink.RC_LOCAL_IO
            return fail(response.code, error.ifBlank { "佳能快门未确认（0x%04X），请检查机身和存储卡".format(response.code) })
        }
        if (cancelled()) {
            uncertain = true
            return fail(PtpCameraLink.RC_TRANSACTION_CANCELLED, "已发送释放指令，请确认写卡完成后重连")
        }
        // 部分机身会在曝光后拍摄等时长的降噪暗场。取消等待不代表机身已停止写卡。
        return waitForPhoto(shot, jpeg, if (bulb) 0.0 else this.seconds ?: 30.0, seconds, cancelled)
    }

    private fun waitForPhoto(
        shot: Shot, jpeg: Boolean, exposure: Double, seconds: Double, cancelled: () -> Boolean,
    ): Response {
        val start = now()
        var checkCardAt = start + (exposure * 1000).toLong() + 500
        var deadline = checkCardAt + 15000 + (seconds * 1000).toLong()
        var other = false
        uncertain = true
        while (now() < deadline && !cancelled()) {
            val early = shot.early ?: return result(PtpCameraLink.RC_GENERAL_ERROR)
            val batch = if (early.isNotEmpty()) early.also { shot.early = emptyList() }
                else synchronized(monitor) { poll(writing = true) } ?: return result(PtpCameraLink.RC_GENERAL_ERROR)
            val additions = mutableListOf<CanonCard.Photo>()
            for (e in batch) when (e) {
                is Codec.ObjectAdded -> additions += CanonCard.Photo(e.handle, e.format, e.size, e.name)
                is Codec.Transfer -> {
                    uncertain = true
                    return fail(PtpCameraLink.RC_STORE_NOT_AVAILABLE, "佳能请求电脑接收，无法确认机身存卡，请检查存储卡并重新连接")
                }
                is Codec.CaptureError -> return fail(PtpCameraLink.RC_GENERAL_ERROR,
                    "佳能机身报错（0x%04X），请核对机身提示".format(e.code))
                else -> Unit
            }
            if (shot.canCompare && now() >= checkCardAt && additions.isEmpty()) {
                // 旧机身有时只有卡内列表更新，不发 ObjectAdded。基线读取失败时禁止猜测最近一张。
                checkCardAt = now() + 1000
                listHandles()?.asReversed()?.asSequence()?.filter { it !in shot.exclude }
                    ?.take(8)?.forEach { handle ->
                        card.info(handle)?.let { additions += it }
                    }
            }
            val images = additions.filter { it.image && it.handle !in shot.exclude }
            for (item in additions) shot.exclude.add(item.handle)
            val match = images.firstOrNull { it.jpeg } ?: images.firstOrNull()?.takeUnless { jpeg }
            if (match != null) {
                photo = match
                uncertain = false
                return result(PtpCameraLink.RC_OK)
            }
            if (!other && images.isNotEmpty()) {
                other = true
                deadline = minOf(deadline, now() + 5000)
            }
            pause(if (now() - start < 1000) 100 else 250)
        }
        uncertain = cancelled() || !other
        return when {
            cancelled() -> fail(PtpCameraLink.RC_TRANSACTION_CANCELLED, "已停止等待，请确认机身写卡完成后重连")
            other -> fail(PtpCameraLink.RC_GENERAL_ERROR, "佳能已存卡，未发现本次 JPEG，请将机身画质设为 JPEG 大（L）或 RAW + JPEG")
            else -> fail(PtpCameraLink.RC_GENERAL_ERROR, "未确认佳能存卡完成，请检查机身和存储卡，确认拍摄结束后重连")
        }
    }

    override fun jpeg(active: () -> Boolean): ByteArray? {
        val current = photo ?: return null
        return card.jpeg(current, active).also {
            if (it == null) error = "读取佳能新照片失败，请确认存卡完成、USB 连接正常且 JPEG 小于 32 MB"
        }
    }

    override fun thumbnail(): ByteArray? {
        val current = photo ?: return null
        if (PtpCameraLink.OC_GET_THUMB !in ops) return null
        val r = send(PtpCameraLink.OC_GET_THUMB, current.handle)
        return r.data?.takeIf { r.ok && CanonCard.complete(it) }
    }
}
