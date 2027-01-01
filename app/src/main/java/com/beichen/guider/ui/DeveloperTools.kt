package com.beichen.guider.ui

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.GuideDetectionSettings
import com.beichen.guider.camera.GuideFrameRecorder
import com.beichen.guider.diagnostics.BugReportLog
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.DiagnosticJournal
import com.beichen.guider.diagnostics.JournalSnapshot
import com.beichen.guider.diagnostics.VersionTaps
import com.beichen.guider.guide.GuideDiagnostics
import com.beichen.guider.util.Prefs
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 开发者开关持久化，现场记录只驻留在本次主界面的内存中。 */
internal class DeveloperTools(
    private val host: MainActivity,
    private val prefs: Prefs,
    private val version: String,
    private val sample: () -> DeveloperSnapshot,
    private val createDocument: (String) -> Unit,
) {
    var enabled by mutableStateOf(prefs.developerMode)
        private set
    var visible by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var exporting by mutableStateOf(false)
        private set
    var current by mutableStateOf<DeveloperSnapshot?>(null)
        private set
    var review by mutableStateOf<JournalSnapshot?>(null)
        private set
    var page by mutableIntStateOf(0)
        private set
    var count by mutableIntStateOf(0)
        private set
    var captured by mutableIntStateOf(0)
        private set
    var pending by mutableIntStateOf(0)
        private set
    var frameInfo by mutableStateOf("")
        private set
    var notice by mutableStateOf("")
        private set
    private val taps = VersionTaps()
    private var progress: Toast? = null
    private var singleTap: Job? = null
    private var ticker: Job? = null
    private var journal: DiagnosticJournal? = null
    private val recorder = GuideFrameRecorder()
    private var previousConfig = ""
    private var lastConfigAt = 0L
    private var firstConfig = ""
    private var lastHealth = ""
    private var nextMark = 1

    fun tapVersion(single: (() -> Unit)? = null) {
        singleTap?.cancel()
        val n = taps.tap(SystemClock.uptimeMillis())
        if (n == 1 && single != null) {
            singleTap = host.lifecycleScope.launch {
                delay(VersionTaps.GAP_MS)
                taps.reset()
                single()
            }
        }
        if (n < 5) return
        if (n == VersionTaps.REQUIRED) {
            toggle()
        } else {
            hint("再点 ${VersionTaps.REQUIRED - n} 次${if (enabled) "关闭" else "开启"}开发者模式")
        }
    }

    private fun hint(message: String) {
        progress?.cancel()
        progress = Toast.makeText(host, message, Toast.LENGTH_SHORT).also { it.show() }
    }

    fun cancelTaps() {
        singleTap?.cancel()
        progress?.cancel()
        taps.reset()
    }

    fun toggle() {
        if (exporting) return hint("请等待导出完成")
        enabled = !enabled
        prefs.developerMode = enabled
        if (!enabled) dispose()
        hint(if (enabled) "开发者模式已开启，请进入工具中心 → 开发者工具" else "开发者模式已关闭，临时记录已清空")
    }

    fun open() {
        if (!enabled) return
        visible = true
        showPage(0)
        updateTicker()
    }

    fun close() {
        visible = false
        review = null
        updateTicker()
    }

    fun showPage(index: Int) {
        page = index
        refreshUi()
    }

    private fun updateTicker() {
        if (!recording && !visible) {
            ticker?.cancel()
            ticker = null
            return
        }
        if (ticker?.isActive == true) return
        ticker = host.lifecycleScope.launch {
            while (visible || recording) {
                tick()
                delay(1000)
            }
        }
    }

    // 复用主界面现有刷新节奏，不启动后台轮询，不读 USB 列表或请求抓帧。
    fun sampleForReport() {
        if (recording || visible) return
        val report = BugReportLog.current ?: return
        runCatching { sample().let { report.sample(it.config, it.health) } }
    }

    private fun tick() {
        val snapshot = sample()
        BugReportLog.current?.sample(snapshot.config, snapshot.health)
        if (visible) current = snapshot
        if (recording) {
            val now = SystemClock.elapsedRealtime()
            if (previousConfig != snapshot.config || now - lastConfigAt >= 30000) {
                journal?.record("app", "settings", snapshot.config)
                previousConfig = snapshot.config
                lastConfigAt = now
                if (firstConfig.isEmpty()) firstConfig = previousConfig
            }
            lastHealth = snapshot.health
            journal?.record("app", "health", lastHealth)
        }
        if (visible) refreshUi()
    }

    private fun refreshUi() {
        count = journal?.size() ?: 0
        review = if (visible && page == 2) journal?.snapshot() else null
        val frames = recorder.snapshot()
        captured = frames.size
        pending = recorder.pending
        frameInfo = recorder.issue ?: buildString {
            append("图像 $captured / 5  ·  ${"%.1f".format(recorder.bytes / 1048576.0)} / 24 MiB")
            if (pending > 0) append("  ·  等待 $pending 帧")
            else if (frames.isNotEmpty()) append("  ·  " + frames.joinToString { "#${it.seq}" })
        }
    }

    fun start() {
        if (!enabled || recording || exporting) return
        val log = journal ?: DiagnosticJournal(SystemClock::elapsedRealtime).also { journal = it }
        log.resume()
        log.record("app", "start")
        recording = true
        previousConfig = ""
        GuideDiagnostics.sink = log.guide
        com.beichen.guider.observing.PhoneThermals.logCurrent()
        ConnectionDiagnostics.sink = log.link
        FrameHub.recorder = recorder
        notice = "记录中，可以关闭面板去复现问题。"
        tick()
        // 仅读取 VID/PID 和已有授权，不申请权限或打开设备。
        runCatching {
            val manager = host.getSystemService(UsbManager::class.java) ?: return@runCatching
            manager.deviceList.values.forEach { usb("present", it, manager.hasPermission(it)) }
        }.onFailure { log.record("app", "usb_unavailable") }
        updateTicker()
    }

    fun usb(action: String, device: UsbDevice?, granted: Boolean? = null) {
        if (action != "present") BugReportLog.current?.record("usb", "action=$action\tgranted=$granted")
        if (!recording) return
        journal?.record("app", "usb",
            "action=$action\tvid=${device?.vendorId}\tpid=${device?.productId}\tgranted=$granted")
    }

    fun camera2(open: Boolean) {
        BugReportLog.current?.record("camera2", "open=$open")
        if (recording) journal?.record("app", "camera2", "open=$open")
    }

    fun mark() {
        if (!recording) return
        journal?.record("app", "marker", "id=$nextMark")
        notice = "已标记 #${nextMark++}，复现问题后可再次标记。"
        tick()
    }

    fun capture(n: Int) {
        if (!recording || exporting) return
        if (n > 0 && !FrameHub.canCapture(recorder)) {
            notice = "请先等待导星相机出帧。"
            return
        }
        val sat = prefs.starSaturation
        recorder.request(n, GuideDetectionSettings(
            prefs.detectBin, prefs.minStarSnr, prefs.minStarHfd, prefs.maxStarHfd,
            sat.limitPercent, sat.preferredPercent, sat.detectFlatTop,
        ))
        journal?.record("app", "capture", "requested=$n\tpending=${recorder.pending}")
        notice = if (n == 0) "已取消等待，保留已抓图像。" else "抓取接下来发布的导星帧，停止记录会取消等待。"
        refreshUi()
    }

    fun clearFrames() {
        if (exporting) return
        recorder.clear()
        refreshUi()
    }

    fun stop() {
        if (!recording) return
        val log = journal ?: return
        if (GuideDiagnostics.sink === log.guide) GuideDiagnostics.sink = null
        if (ConnectionDiagnostics.sink === log.link) ConnectionDiagnostics.sink = null
        if (FrameHub.recorder === recorder) FrameHub.recorder = null
        recorder.cancel()
        tick()
        log.record("app", "stop")
        log.close()
        recording = false
        notice = "已停止，导出前请勿关闭开发者模式或退出应用。"
        refreshUi()
        updateTicker()
    }

    fun clear() {
        if (exporting) return
        stop()
        recorder.clear()
        journal = null
        current = null
        firstConfig = ""
        previousConfig = ""
        lastHealth = ""
        nextMark = 1
        notice = ""
        refreshUi()
    }

    fun dispose() {
        cancelTaps()
        visible = false
        exporting = false
        clear()
        updateTicker()
    }

    fun export() {
        if (exporting || !enabled || journal == null || recording) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        exporting = true
        try {
            createDocument("OnStepGuider-$stamp.zip")
        } catch (_: Exception) {
            exporting = false
            notice = "无法打开系统文件选择器，记录已保留。"
        }
    }

    fun save(uri: Uri?) {
        if (!exporting) return
        if (uri == null) {
            exporting = false
            notice = "已取消导出，记录已保留。"
            return
        }
        val snapshot = journal?.snapshot() ?: return
        val frames = recorder.snapshot()
        val meta = listOf(
            "version=$version", "androidApi=${Build.VERSION.SDK_INT}",
            "model=${Build.MANUFACTURER} ${Build.MODEL}", "frames=${frames.size}",
            "sequences=" + frames.joinToString(",") { it.seq.toString() },
            "initialSettings=$firstConfig", "lastSettings=$previousConfig", "lastHealth=$lastHealth",
            "导星亮度帧可能包含现场画面。分享前请确认内容。采样说明见 docs/DEVELOPER_MODE.md。",
        ).joinToString("\n")
        host.lifecycleScope.launch {
            notice = "正在写入诊断包…"
            try {
                withContext(Dispatchers.IO) {
                    val out = host.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    snapshot.writeZip(out, meta) { zip -> frames.forEach { it.writeTo(zip) } }
                }
                notice = "已导出 ${snapshot.events.size} 条事件和 ${frames.size} 帧图像。"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice = "写入失败，请检查保存位置和剩余空间后重试。记录已保留。"
            } finally {
                exporting = false
            }
        }
    }
}
