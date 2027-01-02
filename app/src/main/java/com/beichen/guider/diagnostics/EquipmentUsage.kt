package com.beichen.guider.diagnostics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import com.beichen.guider.R
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** 与开发者日志分离。设备回调不访问磁盘、不发请求，也不等待上传。 */
internal object EquipmentUsage {
    private const val MIN_BACKOFF = 60_000L
    enum class Stage(val title: String) {
        OPEN("尝试连接"), CONNECTED("已连接"), FAILED("连接失败"),
        CAPTURED("已拍照"), CAPTURE_FAILED("拍照失败"), LOST("异常断联")
    }

    data class Status(
        val ready: Boolean = false,
        val enabled: Boolean = false,
        val devices: DeviceStages = emptyMap(),
        val pending: Int = 0,
        val message: String = "",
    ) {
        fun needsPrompt(origin: String?, answered: String?) =
            ready && !enabled && message.isEmpty() && !origin.isNullOrBlank() &&
                answered != UsageJournal.promptKey(origin)
    }

    private val mutable = MutableStateFlow(Status())
    val status = mutable.asStateFlow()
    private val worker = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { action ->
        Thread(action, "DeviceFeedback")
    }.asCoroutineDispatcher())
    private lateinit var file: AtomicFile
    private lateinit var prefs: Prefs
    private var initialized = false
    private var client: FeedbackClient? = null
    private var version = ""
    private val api get() = Build.VERSION.SDK_INT
    @Volatile private var journal: UsageJournal? = null
    @Volatile private var paused = false
    private var sending = false
    private var nextAttempt = 0L
    private var retryDelay = MIN_BACKOFF
    val origin get() = client?.origin

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        prefs = Prefs(app)
        client = runCatching { FeedbackClient(app.getString(R.string.feedback_origin)) }.getOrNull()
        version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "unknown"
        enqueue {
            (app as? GuiderApplication)?.crashes?.read() // 清理过期或未能完整写入的上次闪退记录。
            file = AtomicFile(File(app.noBackupFilesDir, "device-usage.json"))
            val saved = origin?.let { target ->
                // 旧版只有已同意的用户才有队列文件。继续尊重之前的拒绝，旧同意不能自动升级。
                if (prefs.usagePromptAnswered == "1:$target") {
                    prefs.usagePromptAnswered = if (file.baseFile.exists()) null else UsageJournal.promptKey(target)
                }
                runCatching {
                    val data = file.openRead().use {
                        require(it.channel.size() <= UsageJournal.MAX_BYTES)
                        it.readBytes()
                    }
                    UsageJournal.restore(target, version, api, data, System.currentTimeMillis())
                }.getOrNull()
            }
            journal = saved
            if (saved == null) {
                if (file.baseFile.exists()) runCatching { UsageSigning.clear() }
                file.delete()
            } else persist(saved)
            publish()
        }
    }

    fun enable(enabled: Boolean) {
        val target = origin ?: return
        // 首次询问与反馈页共用同一个选择。真正的授权仍须成功写入本机的 UsageJournal。
        prefs.usagePromptAnswered = UsageJournal.promptKey(target)
        if (!enabled) paused = true
        enqueue {
            if (enabled && journal == null) {
                val fresh = UsageJournal(target, version, api)
                if (runCatching { UsageSigning.clear(); UsageSigning.create(fresh.install) }.isFailure) {
                    publish("无法创建统计签名密钥，未开启统计")
                    return@enqueue
                }
                fresh.foreground(System.currentTimeMillis())
                persist(fresh)
                journal = fresh
                paused = false
            } else if (!enabled) {
                journal = null
                file.delete()
                check(!file.baseFile.exists())
                if (runCatching { UsageSigning.clear() }.isFailure) {
                    publish("已关闭统计，系统密钥清理失败")
                    return@enqueue
                }
            }
            retryDelay = MIN_BACKOFF
            nextAttempt = 0
            publish()
        }
    }

    fun usb(driver: String, main: Boolean, vid: Int, pid: Int, stage: Stage) =
        record(driver, if (main) "MAIN" else "GUIDE", vid, pid, stage)

    fun dslr(vid: Int, pid: Int, frelit: Boolean, stage: Stage) =
        record(if (frelit) "FRELIT" else "PTP", "MAIN", vid, pid, stage)

    fun mount(transport: String, stage: Stage) = record(transport, "MOUNT", 0, 0, stage)
    fun systemCamera(stage: Stage) = record("CAMERA2", "GUIDE", 0, 0, stage)

    fun fujiLiveResume(vid: Int, pid: Int, restored: Boolean) {
        val metric = if (restored) UsageMetric.LIVE_RESUMED else UsageMetric.LIVE_RESUME_FAILED
        track(EquipmentKey("PTP", "MAIN", vid, pid), metric)
    }

    // 在 init 后排队，防止冷启动时 onResume 早于本机授权恢复。跨夜检查不会重复写盘。
    fun foreground() {
        if (!initialized || origin == null || paused) return
        enqueue {
            val current = journal ?: return@enqueue
            if (!paused && current.foreground(System.currentTimeMillis())) {
                persist(current)
                publish()
            }
        }
    }

    private fun record(driver: String, role: String, vid: Int, pid: Int, stage: Stage) {
        // 即使没有参加统计，手动报错仍可附上内存中的阶段变化，不附型号编号。
        val key = EquipmentKey(driver, role, vid, pid)
        BugReportLog.current?.device(key, stage)
        track(key, UsageMetric.valueOf(stage.name))
    }

    private fun track(key: EquipmentKey, metric: UsageMetric) {
        if (paused) return
        val current = journal ?: return
        enqueue {
            if (journal !== current) return@enqueue
            if (current.record(key, metric, System.currentTimeMillis())) {
                persist(current)
                publish()
            }
        }
    }

    // 由前台空闲检查触发。一次一批，失败退避，保留原 ID，关闭后回执不再写回。
    fun flushIfIdle() {
        val current = journal ?: return
        val service = client ?: return
        enqueue {
            if (journal !== current || sending || SystemClock.elapsedRealtime() < nextAttempt) return@enqueue
            val packet = current.next(System.currentTimeMillis())
            if (packet == null) {
                persist(current)
                publish()
                return@enqueue
            }
            sending = true
            val delivery = try {
                val signed = runCatching { UsageSigning.sign(packet) }.getOrNull()
                if (signed == null) {
                    nextAttempt = SystemClock.elapsedRealtime() + MIN_BACKOFF
                    publish("本机统计签名不可用，未上传。若持续失败，可关闭后重新开启")
                    return@enqueue
                }
                withContext(Dispatchers.IO) { service.deliver(signed) { !paused && journal === current } }
            } finally {
                sending = false
            }
            if (journal !== current) return@enqueue
            if (delivery == FeedbackClient.Delivery.ACCEPTED || delivery == FeedbackClient.Delivery.REJECTED) {
                current.acknowledge(packet.id)
                persist(current)
                retryDelay = MIN_BACKOFF
                publish(if (delivery == FeedbackClient.Delivery.ACCEPTED) "最近一批已送达" else "服务拒收，已跳过这批统计")
            } else {
                nextAttempt = SystemClock.elapsedRealtime() + retryDelay
                retryDelay = (retryDelay * 2).coerceAtMost(15 * MIN_BACKOFF)
                publish("暂未收到回执，空闲时重试")
            }
        }
    }

    fun report(context: Context, category: BugCategory, description: String, devices: DeviceStages, includeLog: Boolean): FeedbackPacket {
        val withExit = includeLog && category == BugCategory.CRASH
        val saved = if (withExit) (context.applicationContext as? GuiderApplication)?.crashes?.read() else null
        val exit = if (withExit && saved == null) PreviousExit.read(context) else null
        return FeedbackPacket.report(version, api, devices, category, description,
            if (includeLog) BugReportLog.current else null, exit, saved)
    }

    fun canSubmit(report: FeedbackPacket): Boolean {
        if (report.category == null) return false
        if (report.devices.isEmpty()) return true
        val current = status.value
        return !paused && current.enabled && report.devices.all { (device, stages) ->
            current.devices[device]?.containsAll(stages) == true
        }
    }

    // 仅在预览页确认时调用。正文不写盘，也不进入自动重试。
    suspend fun submit(report: FeedbackPacket, crashes: CrashArchive?): FeedbackClient.Delivery = withContext(Dispatchers.IO) {
        if (!canSubmit(report)) return@withContext FeedbackClient.Delivery.REJECTED
        val delivery = client?.deliver(report) { canSubmit(report) } ?: FeedbackClient.Delivery.RETRY
        if (delivery == FeedbackClient.Delivery.ACCEPTED && report.crashId != null) {
            crashes?.discard(report.crashId)
        }
        delivery
    }

    private fun persist(current: UsageJournal) {
        val stream = file.startWrite()
        try {
            stream.write(current.encode())
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private fun publish(message: String = "") {
        val current = journal
        mutable.value = Status(true, current != null, current?.seen.orEmpty(), current?.pending ?: 0, message)
    }

    private fun enqueue(action: suspend () -> Unit) {
        worker.launch {
            try {
                action()
            } catch (_: Exception) {
                journal = null
                if (::file.isInitialized) runCatching { file.delete() }
                runCatching { UsageSigning.clear() }
                publish("本机存储异常，已停止统计，请检查存储空间")
            }
        }
    }
}
